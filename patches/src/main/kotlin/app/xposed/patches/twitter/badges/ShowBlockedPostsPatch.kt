package app.xposed.patches.twitter.badges

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.matchSingle
import app.morphe.patcher.util.smali.ExternalLabel
import app.xposed.patches.twitter.Constants.BRIDGE_CLASS
import app.xposed.patches.twitter.Constants.COMPATIBILITY_NEW_X
import app.xposed.patches.twitter.Constants.HOOKS_CLASS
import app.xposed.patches.twitter.Constants.MODEL_BRIDGE_CLASS
import app.xposed.patches.twitter.util.argumentRegisters
import app.xposed.patches.twitter.util.descriptor
import app.xposed.patches.twitter.util.field
import app.xposed.patches.twitter.util.fieldRef
import app.xposed.patches.twitter.util.instructionList
import app.xposed.patches.twitter.util.methodRef
import app.xposed.patches.twitter.util.parameterRegister
import app.xposed.patches.twitter.util.replaceStub
import app.xposed.patches.twitter.util.requireLocals
import app.xposed.patches.twitter.util.single
import app.xposed.patches.twitter.util.toStringFields
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction

/** A post's part of a GraphQL answer: its id, and the post or tombstone when there is one. */
private object PostResultsToStringFingerprint : Fingerprint(
    name = "toString",
    strings = listOf("PostResultsFragment(id="),
)

private object TimelineTweetToStringFingerprint : Fingerprint(
    name = "toString",
    strings = listOf("TimelineTweetFragment(tweet_results="),
)

private object TombstonedPostToStringFingerprint : Fingerprint(
    name = "toString",
    strings = listOf("TombstonedPost(id="),
)

/** `AndroidView(factory, modifier, update, composer, changed, default)`. */
private object AndroidViewFingerprint : Fingerprint(
    isStatic = true,
    returnType = "V",
    parameters = listOf(FUNCTION1, MODIFIER, FUNCTION1, COMPOSER, "I", "I"),
    custom = { _, classDef -> classDef.type.startsWith("Landroidx/compose/ui/viewinterop/") },
)

/**
 * X's servers replace posts they withhold in a country with a notice that still carries the
 * post's id. UnavailablePost ties the two together, and every screen draws its message with
 * the same notice composable, which draws our view instead for the messages we know. Rows that
 * come with only an id, which X's app skips, are kept as such posts.
 */
@Suppress("unused")
val showBlockedPostsPatch = bytecodePatch(
    name = "Show posts blocked by local regulations",
    description = "Shows posts X hides in your country inside the timeline, with their pictures, videos and GIFs. " +
        "Each blocked post you scroll to is loaded from VxTwitter, a third-party service that then sees the " +
        "post's ID and your IP address. Works with X in English.",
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

        writeAndroidView()
        // (message, cta, onLink, modifier, onClick, composer, changed)
        noticeMatch.method.apply {
            requireLocals(3)
            addInstructionsWithLabels(
                0,
                """
                move-object/16 v0, ${parameterRegister(0)}
                move-object/16 v1, ${parameterRegister(3)}
                move-object/16 v2, ${parameterRegister(5)}
                invoke-static { v0, v1, v2 }, $HOOKS_CLASS->onNotice(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Z
                move-result v0
                if-eqz v0, :xposed_original
                return-void
                """,
                ExternalLabel("xposed_original", getInstruction(0)),
            )
        }

        keepMissingPosts(idType, richText)
    }
}

private fun BytecodePatchContext.writeAndroidView() {
    val androidView = AndroidViewFingerprint.matchSingle().originalMethod
    requirePublic(androidView)
    // $changed 0: every argument is compared with the last composition. $default 0: all are given.
    replaceStub(
        BRIDGE_CLASS, "androidView", 6,
        """
        move-object v0, p0
        move-object v1, p1
        check-cast v1, $MODIFIER
        move-object v2, p2
        move-object v3, p3
        check-cast v3, $COMPOSER
        const/4 v4, 0x0
        const/4 v5, 0x0
        invoke-static/range { v0 .. v5 }, ${androidView.descriptor}
        return-void
        """,
    )
}

/**
 * The timeline mapper turns a row's PostResultsFragment into a post, and skips the row when that
 * gives null. Its call goes through [MODEL_BRIDGE_CLASS], which makes a TombstonedPost instead.
 */
private fun BytecodePatchContext.keepMissingPosts(idType: String, richText: String) {
    val results = PostResultsToStringFingerprint.matchSingle()
    val resultsType = results.originalClassDef.type
    val restId = toStringFields(results.originalMethod).field("PostResultsFragment", "rest_id", STRING)
    val row = toStringFields(TimelineTweetToStringFingerprint.matchSingle().originalMethod)
        .field("TimelineTweetFragment", "tweet_results")

    val tombstone = TombstonedPostToStringFingerprint.matchSingle()
    val tombstoneFields = toStringFields(tombstone.originalMethod)
    tombstoneFields.field("TombstonedPost", "id", idType)
    tombstoneFields.field("TombstonedPost", "reason", richText)
    val tombstoneClass = tombstone.originalClassDef
    val newTombstone = tombstoneClass.methods.filter {
        it.name == "<init>" && it.parameterTypes.map(CharSequence::toString) == listOf(idType, richText)
    }.single("TombstonedPost(id, reason)")
    val newId = classDefBy(idType).methods.filter {
        it.name == "<init>" && it.parameterTypes.map(CharSequence::toString) == listOf("J")
    }.single("$idType(long)")

    fun mapperCalls(method: Method) = method.instructionList.withIndex().filter { (_, instruction) ->
        val reference = instruction.methodRef
        reference != null && (instruction.opcode == Opcode.INVOKE_STATIC || instruction.opcode == Opcode.INVOKE_STATIC_RANGE) &&
            reference.parameterTypes.map(CharSequence::toString) == listOf(resultsType, "Z") &&
            reference.returnType in tombstoneClass.interfaces
    }

    val rowMappers = mutableListOf<Method>()
    classDefForEach { classDef ->
        classDef.methods.forEach { method ->
            val reads = AccessFlags.STATIC.isSet(method.accessFlags) &&
                method.implementation?.instructions?.any { it.fieldRef?.descriptor == row.descriptor } == true
            if (reads && mapperCalls(method).isNotEmpty()) rowMappers += method
        }
    }
    val rowMapper = rowMappers.single("timeline row mapper")
    val (index, call) = mapperCalls(rowMapper).single("post mapper call in ${rowMapper.definingClass}->${rowMapper.name}")
    val mapper = call.methodRef!!
    requirePublic(mapper, resultsType, restId, idType, newId, tombstoneClass.type, newTombstone)

    replaceStub(
        MODEL_BRIDGE_CLASS, "timelinePost", 5,
        """
        check-cast p0, $resultsType
        invoke-static { p0, p1 }, ${mapper.descriptor}
        move-result-object v0
        if-nez v0, :done
        iget-object v1, p0, ${restId.descriptor}
        invoke-static { v1 }, $HOOKS_CLASS->onMissingPost(Ljava/lang/String;)Z
        move-result v2
        if-eqz v2, :done
        invoke-static { v1 }, Ljava/lang/Long;->parseLong(Ljava/lang/String;)J
        move-result-wide v2
        new-instance v1, $idType
        invoke-direct { v1, v2, v3 }, ${newId.descriptor}
        invoke-static {}, $HOOKS_CLASS->missingPostMessage()Ljava/lang/String;
        move-result-object v2
        invoke-static { v2 }, $BRIDGE_CLASS->richText(Ljava/lang/String;)Ljava/lang/Object;
        move-result-object v2
        check-cast v2, $richText
        new-instance v0, ${tombstoneClass.type}
        invoke-direct { v0, v1, v2 }, ${newTombstone.descriptor}
        :done
        return-object v0
        """,
    )

    mutableMethodOf(rowMapper).apply {
        val result = getInstruction(index + 1)
        if (result.opcode != Opcode.MOVE_RESULT_OBJECT) throw PatchException("The timeline row mapper ignores its post")
        val register = (result as OneRegisterInstruction).registerA
        val (fragment, flag) = call.argumentRegisters()
        if (fragment > 15 || flag > 15) throw PatchException("The post mapper call uses high registers")
        addInstructions(index + 2, "check-cast v$register, ${mapper.returnType}")
        replaceInstruction(
            index,
            "invoke-static { v$fragment, v$flag }, $MODEL_BRIDGE_CLASS->timelinePost(Ljava/lang/Object;Z)Ljava/lang/Object;",
        )
    }
}
