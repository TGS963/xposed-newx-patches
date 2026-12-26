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
import app.xposed.patches.twitter.util.typeRef
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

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

/** Apollo's HTTP call: awaits the okhttp3.Response, then wraps its body for the JSON reader. */
private object GraphqlCallFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    strings = listOf("Failed to execute GraphQL http network request"),
)

/** The class that reads and writes X's saved posts, made with the database (Room) they are in. */
private object PostDaoFingerprint : Fingerprint(
    parameters = listOf("Ljava/util/List;"),
    strings = listOf("SELECT * FROM posts WHERE id IN ("),
)

private const val RESPONSE = "Lokhttp3/Response;"

/** `AndroidView(factory, modifier, update, composer, changed, default)`. */
private object AndroidViewFingerprint : Fingerprint(
    isStatic = true,
    returnType = "V",
    parameters = listOf(FUNCTION1, MODIFIER, FUNCTION1, COMPOSER, "I", "I"),
    custom = { _, classDef -> classDef.type.startsWith("Landroidx/compose/ui/viewinterop/") },
)

/**
 * Two layers. X's GraphQL answers go through the extension before X reads them, which puts
 * withheld posts back in X's own format, so X draws them itself. Posts that couldn't be loaded
 * in time are drawn by the extension where their notice would be:
 *
 * X's servers replace posts they withhold in a country with a notice that still carries the
 * post's id. UnavailablePost ties the two together, and every screen draws its message with
 * the same notice composable, which draws our view instead for the messages we know. Rows that
 * come with only an id, which X's app skips, are kept as such posts.
 */
@Suppress("unused")
val showBlockedPostsPatch = bytecodePatch(
    name = "Show posts blocked by local regulations",
    description = "Shows posts X hides in your country like any other post, with X's own media viewer and downloads. " +
        "Blocked posts, and profiles that seem to miss posts, are loaded from FxTwitter or VxTwitter. These " +
        "third-party services then see the post's or profile's ID and your IP address. Works with X in English.",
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

        hookAnswers()
        hookPostsDatabase()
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

/** Gives the extension X's post database, to change a row there: that makes X read it again. */
private fun BytecodePatchContext.hookPostsDatabase() {
    val constructor = PostDaoFingerprint.matchSingle().classDef.methods.filter { it.name == "<init>" }.single("post DAO constructor")
    val database = constructor.parameterTypes.map { it.toString() }.single("post DAO constructor parameter")
    fun method(name: String, parameters: List<String> = emptyList()): Method =
        classDefBy(database).methods.filter { it.name == name && it.parameterTypes.map(CharSequence::toString) == parameters }
            .single("$database->$name")
    val begin = method("beginTransaction")
    val commit = method("setTransactionSuccessful")
    val end = method("endTransaction")
    val compile = method("compileStatement", listOf(STRING))
    val run = classDefBy(compile.returnType).methods.filter { it.name == "executeUpdateDelete" && it.parameterTypes.isEmpty() }
        .single("executeUpdateDelete")
    requirePublic(database, begin, commit, end, compile, compile.returnType, run)

    mapOf("databaseBegin" to begin, "databaseCommit" to commit, "databaseEnd" to end).forEach { (stub, method) ->
        replaceStub(
            MODEL_BRIDGE_CLASS, stub, 0,
            """
            check-cast p0, $database
            invoke-virtual { p0 }, ${method.descriptor}
            return-void
            """,
        )
    }
    replaceStub(
        MODEL_BRIDGE_CLASS, "databaseRun", 1,
        """
        check-cast p0, $database
        invoke-virtual { p0, p1 }, ${compile.descriptor}
        move-result-object v0
        invoke-interface { v0 }, ${run.descriptor}
        check-cast v0, Ljava/io/Closeable;
        invoke-interface { v0 }, Ljava/io/Closeable;->close()V
        return-void
        """,
    )
    constructor.addInstructions(0, "invoke-static { ${constructor.parameterRegister(0)} }, $HOOKS_CLASS->onPostsDatabase(Ljava/lang/Object;)V")
}

/**
 * X draws timelines from its database, where posts can be saved as unavailable. The method that
 * reads a saved post, (posts by id, row, depth, seen) -> post, has its result replaced where it
 * is called.
 */
private fun BytecodePatchContext.restoreSavedPosts(
    resultsType: String,
    tombstoneType: String,
    tombstoneFields: Map<String, FieldReference>,
    idType: String,
    richText: String,
) {
    val apollo = "Lcom/apollographql/apollo/api/"
    val postType = classDefBy(tombstoneType).interfaces
    val readers = mutableListOf<Method>()
    val mappers = mutableListOf<Method>()
    val saved = mutableListOf<Method>()
    classDefForEach { classDef ->
        classDef.methods.forEach { method ->
            if (!AccessFlags.STATIC.isSet(method.accessFlags)) return@forEach
            val parameters = method.parameterTypes.map { it.toString() }
            when {
                method.returnType == resultsType && parameters.size == 2 && parameters.all { it.startsWith(apollo) } -> readers += method
                method.returnType !in postType -> {}
                parameters == listOf(resultsType, "Z") -> mappers += method
                parameters.size == 4 && parameters[0] == "Ljava/util/Map;" && parameters[2] == "I" && parameters[3] == "Ljava/util/Set;" -> saved += method
            }
        }
    }
    val reader = readers.single("PostResultsFragment reader")
    val mapper = mappers.single("PostResultsFragment mapper")
    val load = saved.single("saved post reader")
    val jsonReader = reader.parameterTypes[0].toString()
    val scalars = reader.parameterTypes[1].toString()

    // Apollo's object adapter enters the object before it reads the fields: beginObject().
    val objectAdapter = reader.instructionList.filter { it.opcode == Opcode.NEW_INSTANCE }.mapNotNull { it.typeRef }
        .filter { it.startsWith(apollo) }.distinct().single("Apollo object adapter")
    val begin = classDefBy(objectAdapter).methods.filter {
        it.returnType == "Ljava/lang/Object;" && it.parameterTypes.map(CharSequence::toString) == listOf(jsonReader, scalars)
    }.single("read method in $objectAdapter").instructionList.mapNotNull { it.methodRef }.first {
        it.definingClass == jsonReader && it.returnType == jsonReader && it.parameterTypes.isEmpty()
    }
    val source = classDefBy("Lokhttp3/ResponseBody;").methods.filter { it.name == "source" && it.parameterTypes.isEmpty() }
        .single("ResponseBody.source()")
    var streamReader: Method? = null
    classDefForEach { classDef ->
        if (classDef.type.startsWith("${apollo}json/") && jsonReader in classDef.interfaces) {
            classDef.methods.firstOrNull {
                it.name == "<init>" && it.parameterTypes.map(CharSequence::toString) == listOf(source.returnType)
            }?.let { streamReader = it }
        }
    }
    val newReader = streamReader ?: throw PatchException("Apollo's stream reader not found")
    // CustomScalarAdapters.Empty: plain types only, which is all a post made here has.
    val noScalars = classDefBy(scalars).fields.filter { AccessFlags.STATIC.isSet(it.accessFlags) && it.type == scalars }
        .single("empty scalar adapters")
    val id = tombstoneFields.field("TombstonedPost", "id", idType)
    val reason = tombstoneFields.field("TombstonedPost", "reason", richText)
    requirePublic(reader, mapper, newReader, newReader.definingClass, jsonReader, begin, noScalars, scalars, tombstoneType, id, reason)

    replaceStub(
        MODEL_BRIDGE_CLASS, "postFromAnswer", 3,
        """
        const/4 v0, 0x0
        invoke-static { p0, v0 }, Lokhttp3/ResponseBody;->create(Ljava/lang/String;Lokhttp3/MediaType;)Lokhttp3/ResponseBody;
        move-result-object v0
        invoke-virtual { v0 }, ${source.descriptor}
        move-result-object v0
        new-instance v1, ${newReader.definingClass}
        invoke-direct { v1, v0 }, ${newReader.descriptor}
        invoke-interface { v1 }, ${begin.descriptor}
        sget-object v2, ${noScalars.descriptor}
        invoke-static { v1, v2 }, ${reader.descriptor}
        move-result-object v0
        const/4 v1, 0x0
        invoke-static { v0, v1 }, ${mapper.descriptor}
        move-result-object v0
        return-object v0
        """,
    )
    replaceStub(
        MODEL_BRIDGE_CLASS, "tombstoneId", 1,
        """
        instance-of v0, p0, $tombstoneType
        if-eqz v0, :none
        check-cast p0, $tombstoneType
        iget-object v0, p0, ${id.descriptor}
        return-object v0
        :none
        const/4 v0, 0x0
        return-object v0
        """,
    )
    replaceStub(
        MODEL_BRIDGE_CLASS, "tombstoneReason", 1,
        """
        check-cast p0, $tombstoneType
        iget-object v0, p0, ${reason.descriptor}
        return-object v0
        """,
    )

    val callers = mutableListOf<Method>()
    fun calls(method: Method) = method.instructionList.indices.filter { method.instructionList[it].methodRef?.descriptor == load.descriptor }
    classDefForEach { classDef ->
        classDef.methods.forEach { method ->
            if (method.implementation?.instructions?.any { it.methodRef?.descriptor == load.descriptor } == true) callers += method
        }
    }
    if (callers.isEmpty()) throw PatchException("Nothing reads saved posts")
    callers.forEach { caller ->
        mutableMethodOf(caller).apply {
            calls(caller).reversed().forEach { index ->
                val result = getInstruction(index + 1)
                if (result.opcode != Opcode.MOVE_RESULT_OBJECT) return@forEach
                val register = (result as OneRegisterInstruction).registerA
                addInstructions(
                    index + 2,
                    """
                    invoke-static/range { v$register .. v$register }, $HOOKS_CLASS->onSavedPost(Ljava/lang/Object;)Ljava/lang/Object;
                    move-result-object v$register
                    check-cast v$register, ${load.returnType}
                    """,
                )
            }
        }
    }
}

private fun BytecodePatchContext.hookAnswers() {
    val body = "Lokhttp3/ResponseBody;"
    fun method(type: String, name: String, parameters: String, returns: String): String {
        classDefBy(type).methods.filter {
            it.name == name && it.parameterTypes.joinToString("") == parameters && it.returnType == returns
        }.single("$type->$name($parameters)$returns")
        return "$type->$name($parameters)$returns"
    }
    replaceStub(
        MODEL_BRIDGE_CLASS, "answerPath", 2,
        """
        check-cast p0, $RESPONSE
        invoke-virtual { p0 }, ${method(RESPONSE, "code", "", "I")}
        move-result v0
        const/16 v1, 0xc8
        if-ne v0, v1, :none
        invoke-virtual { p0 }, ${method(RESPONSE, "request", "", "Lokhttp3/Request;")}
        move-result-object v0
        invoke-virtual { v0 }, ${method("Lokhttp3/Request;", "url", "", "Lokhttp3/HttpUrl;")}
        move-result-object v0
        invoke-virtual { v0 }, ${method("Lokhttp3/HttpUrl;", "encodedPath", "", STRING)}
        move-result-object v0
        return-object v0
        :none
        const/4 v0, 0x0
        return-object v0
        """,
    )
    replaceStub(
        MODEL_BRIDGE_CLASS, "answerText", 1,
        """
        check-cast p0, $RESPONSE
        invoke-virtual { p0 }, ${method(RESPONSE, "body", "", body)}
        move-result-object v0
        invoke-virtual { v0 }, ${method(body, "string", "", STRING)}
        move-result-object v0
        return-object v0
        """,
    )
    replaceStub(
        MODEL_BRIDGE_CLASS, "answerWith", 2,
        """
        check-cast p0, $RESPONSE
        invoke-virtual { p0 }, ${method(RESPONSE, "body", "", body)}
        move-result-object v0
        invoke-virtual { v0 }, ${method(body, "contentType", "", "Lokhttp3/MediaType;")}
        move-result-object v0
        invoke-static { p1, v0 }, ${method(body, "create", "${STRING}Lokhttp3/MediaType;", body)}
        move-result-object v0
        invoke-virtual { p0 }, ${method(RESPONSE, "newBuilder", "", "Lokhttp3/Response\$Builder;")}
        move-result-object v1
        invoke-virtual { v1, v0 }, ${method("Lokhttp3/Response\$Builder;", "body", body, "Lokhttp3/Response\$Builder;")}
        move-result-object v1
        invoke-virtual { v1 }, ${method("Lokhttp3/Response\$Builder;", "build", "", RESPONSE)}
        move-result-object v0
        return-object v0
        """,
    )

    GraphqlCallFingerprint.matchSingle().method.apply {
        val (index, cast) = instructionList.withIndex()
            .filter { (_, it) -> it.opcode == Opcode.CHECK_CAST && it.typeRef == RESPONSE }.single("Response cast in $name")
        val register = (cast as OneRegisterInstruction).registerA
        addInstructions(
            index + 1,
            """
            invoke-static/range { v$register .. v$register }, $HOOKS_CLASS->onAnswer(Ljava/lang/Object;)Ljava/lang/Object;
            move-result-object v$register
            check-cast v$register, $RESPONSE
            """,
        )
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

    restoreSavedPosts(resultsType, tombstoneClass.type, tombstoneFields, idType, richText)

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
