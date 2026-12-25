package app.xposed.patches.twitter.badges

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.matchSingle
import app.morphe.patcher.util.smali.ExternalLabel
import app.xposed.patches.twitter.Constants.COMPATIBILITY_NEW_X
import app.xposed.patches.twitter.Constants.HOOKS_CLASS
import app.xposed.patches.twitter.util.clearBitsSmali
import app.xposed.patches.twitter.util.composableParameter
import app.xposed.patches.twitter.util.field
import app.xposed.patches.twitter.util.parameterRegister
import app.xposed.patches.twitter.util.requireLocals
import app.xposed.patches.twitter.util.single
import app.xposed.patches.twitter.util.toStringFields

/**
 * X's servers replace posts they withhold in a country with a notice that still carries the
 * post's id. UnavailablePost ties the two together, and every screen draws its message with
 * the same notice composable, which gets a call to action for the messages we know.
 */
@Suppress("unused")
val showBlockedPostsPatch = bytecodePatch(
    name = "Show posts blocked by local regulations",
    description = "Adds \"Show\" to posts X hides in your country with a \"local regulations\" notice. Tapping it " +
        "loads that post from VxTwitter, a third-party service that then sees the post's ID and your IP " +
        "address. Nothing is sent before you tap. Works with X in English.",
    default = false,
) {
    compatibleWith(COMPATIBILITY_NEW_X)

    // Its extension, start-up hook and RichText bridge.
    dependsOn(accountBadgesPatch)

    execute {
        val noticeMatch = NoticeFingerprint.matchSingle()
        val richText = noticeMatch.originalMethod.parameterTypes[0].toString()

        val unavailable = UnavailablePostToStringFingerprint.matchSingle()
        val fields = toStringFields(unavailable.originalMethod)
        val idType = fields.field("UnavailablePost", "postId").type
        fields.field("UnavailablePost", "displayMessage", richText)
        unavailable.classDef.methods.filter { it.name == "<init>" }.single("UnavailablePost constructor").apply {
            val types = parameterTypes.map { it.toString() }
            if (types.count { it == idType } != 1 || types.count { it == richText } != 1) {
                throw PatchException("Unexpected UnavailablePost constructor: $types")
            }
            // The constructor has no free registers, so its own parameters are passed on.
            addInstructions(
                0,
                "invoke-static { ${parameterRegister(types.indexOf(idType))}, ${parameterRegister(types.indexOf(richText))} }, " +
                    "$HOOKS_CLASS->onUnavailablePost(Ljava/lang/Object;Ljava/lang/Object;)V",
            )
        }

        // (message, cta, onLink, modifier, onClick, composer, changed). Callers without a call to
        // action mark it and onClick as never changing, so those bits are cleared with them.
        val cta = noticeMatch.originalMethod.composableParameter(1)
        val onClick = noticeMatch.originalMethod.composableParameter(4)
        if (cta.default != null || onClick.default != null) throw PatchException("The notice has default arguments")
        noticeMatch.method.apply {
            requireLocals(3)
            addInstructionsWithLabels(
                0,
                """
                move-object/16 v0, ${parameterRegister(0)}
                move-object/16 v1, ${parameterRegister(1)}
                invoke-static { v0, v1 }, $HOOKS_CLASS->onNotice(Ljava/lang/Object;Ljava/lang/Object;)$FUNCTION0
                move-result-object v2
                if-eqz v2, :xposed_original
                move-object/16 ${parameterRegister(4)}, v2
                invoke-static {}, $HOOKS_CLASS->noticeLabel()Ljava/lang/Object;
                move-result-object v2
                check-cast v2, $richText
                move-object/16 ${parameterRegister(1)}, v2
                ${clearBitsSmali(cta.changed, "v0", "v1")}
                ${clearBitsSmali(onClick.changed, "v0", "v1")}
                """,
                ExternalLabel("xposed_original", getInstruction(0)),
            )
        }
    }
}
