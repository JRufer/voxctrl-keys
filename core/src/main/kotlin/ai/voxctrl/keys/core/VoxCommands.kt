package ai.voxctrl.keys.core

/**
 * VoxCtrl's voice command rules, the same code the desktop app runs: the
 * `voxctrl-commands` Rust crate from the VoxCtrl repository, built for this
 * device behind a small JNI layer (`native/voxcommands`). [AgentCommand],
 * [FieldCommand] and [RecognitionPrompt] are its Kotlin face; nothing here
 * decides anything itself. See docs/voice-commands.md.
 *
 * On the phone the library is `libvoxcommands.so` in the APK; for the core
 * tests, a build for the computer running them (core/build.gradle.kts). When
 * it cannot be loaded, every command is "none": dictation is typed, and
 * nothing is sent to the agent without the user holding the mic.
 */
object VoxCommands {
    /** True once the library is loaded. */
    val available: Boolean = try {
        System.loadLibrary("voxcommands")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /** The other spellings of the name, as the library takes them: one per line. */
    internal fun lines(alsoHeard: List<String>) =
        alsoHeard.map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }.joinToString("\n")

    /** The agent's name as it is said: [name], or "Vox" when it is blank. */
    fun wakeName(name: String): String = if (available) nWakeName(name) ?: DEFAULT_NAME else name.trim().ifEmpty { DEFAULT_NAME }

    internal fun afterWakeWord(text: String, name: String, alsoHeard: List<String>): Map<String, Any?>? =
        if (available) nAfterWakeWord(text, name, lines(alsoHeard))?.let(Json::parseObject) else null

    internal fun agentCommand(text: String, name: String, alsoHeard: List<String>): Map<String, Any?>? =
        if (available) nAgentCommand(text, name, lines(alsoHeard))?.let(Json::parseObject) else null

    internal fun fieldCommand(text: String, name: String, hasTyped: Boolean, canRewrite: Boolean): Map<String, Any?>? =
        if (available) nFieldCommand(text, name, hasTyped, canRewrite)?.let(Json::parseObject) else null

    internal fun fieldCommandAfterWakeWord(text: String, name: String, alsoHeard: List<String>): Map<String, Any?>? =
        if (available) nFieldCommandAfterWakeWord(text, name, lines(alsoHeard))?.let(Json::parseObject) else null

    internal fun selectionEdit(text: String, name: String): Boolean = available && nSelectionEdit(text, name)

    internal fun yesNo(text: String): Boolean? =
        if (!available) null else when (nYesNo(text)) {
            1 -> true
            0 -> false
            else -> null
        }

    /** The recognition prompt's opening, naming the wake phrases for an agent called [name]. */
    fun recognitionOpening(name: String): String? = if (available) nRecognitionOpening(name) else null

    /** The sentence that tells the agent its name, sent ahead of its instructions on every turn. */
    fun identity(name: String): String =
        (if (available) nIdentity(name) else null) ?: "Your name is ${wakeName(name)}."

    /** The name of an agent that has none. */
    const val DEFAULT_NAME = "Vox"

    // Hands-free mode (HandsFree.kt): the shared end-phrase rules.

    /** Gate 2: [text], an island's transcript, is exactly one of [phrases]. */
    internal fun isIsland(text: String, phrases: List<String>): Boolean = available && nIsIsland(text, lines(phrases))

    /** Gates 3 to 6 on a part's [transcript] after [carried] text; null without the library. */
    internal fun endPart(carried: String, transcript: String, phrases: List<String>): Map<String, Any?>? =
        if (available) Json.parseObject(nEndPart(carried, transcript, lines(phrases))) else null

    /** [carried] text and a part's [transcript], joined as dictation joins them. */
    internal fun joinParts(carried: String, transcript: String): String =
        if (available) nJoinParts(carried, transcript) else listOf(carried.trim(), transcript.trim()).filter { it.isNotEmpty() }.joinToString(" ")

    // Handles for HandsFree.kt, which owns and frees them. (External functions
    // can't be internal: Kotlin would rename them for the JVM.)
    internal fun segmenterNew(idleSecs: Int): Long = nSegmenterNew(idleSecs)
    internal fun segmenterPush(handle: Long, samples: ShortArray): String = nSegmenterPush(handle, samples)
    internal fun segmenterIslandHeard(handle: Long, id: Long, heard: Boolean): String? = nSegmenterIslandHeard(handle, id, heard)
    internal fun segmenterMute(handle: Long, on: Boolean) = nSegmenterMute(handle, on)
    internal fun segmenterPartStart(handle: Long): Long = nSegmenterPartStart(handle)
    internal fun segmenterSetPauseEnd(handle: Long, ms: Int) = nSegmenterSetPauseEnd(handle, ms)
    internal fun segmenterHearOverReply(handle: Long, on: Boolean) = nSegmenterHearOverReply(handle, on)

    /** A conversation turn without the agent's name: 1 ends it, 2 stops the reply, 0 is a message; 0 without the library. */
    internal fun conversationTurn(text: String): Int = if (available) nConversationTurn(text) else 0
    internal fun segmenterFree(handle: Long) = nSegmenterFree(handle)
    internal fun inOrderNew(): Long = nInOrderNew()
    internal fun inOrderPut(handle: Long, index: Long): LongArray? = nInOrderPut(handle, index)
    internal fun inOrderFree(handle: Long) = nInOrderFree(handle)

    // The JNI functions: Java_ai_voxctrl_keys_core_VoxCommands_<name> in
    // native/voxcommands/src/lib.rs.
    @JvmStatic private external fun nWakeName(name: String): String?
    @JvmStatic private external fun nAfterWakeWord(text: String, name: String, alsoHeard: String): String?
    @JvmStatic private external fun nAgentCommand(text: String, name: String, alsoHeard: String): String?
    @JvmStatic private external fun nFieldCommand(text: String, name: String, hasTyped: Boolean, canRewrite: Boolean): String?
    @JvmStatic private external fun nFieldCommandAfterWakeWord(text: String, name: String, alsoHeard: String): String?
    @JvmStatic private external fun nSelectionEdit(text: String, name: String): Boolean
    @JvmStatic private external fun nYesNo(text: String): Int
    @JvmStatic private external fun nRecognitionOpening(name: String): String?
    @JvmStatic private external fun nIdentity(name: String): String?

    // native/voxcommands/src/hands_free.rs
    @JvmStatic private external fun nIsIsland(text: String, phrases: String): Boolean
    @JvmStatic private external fun nEndPart(carried: String, transcript: String, phrases: String): String
    @JvmStatic private external fun nJoinParts(carried: String, transcript: String): String
    @JvmStatic private external fun nSegmenterNew(idleSecs: Int): Long
    @JvmStatic private external fun nSegmenterPush(handle: Long, samples: ShortArray): String
    @JvmStatic private external fun nSegmenterIslandHeard(handle: Long, id: Long, heard: Boolean): String?
    @JvmStatic private external fun nSegmenterMute(handle: Long, on: Boolean)
    @JvmStatic private external fun nSegmenterPartStart(handle: Long): Long
    @JvmStatic private external fun nSegmenterSetPauseEnd(handle: Long, ms: Int)
    @JvmStatic private external fun nSegmenterHearOverReply(handle: Long, on: Boolean)
    @JvmStatic private external fun nConversationTurn(text: String): Int
    @JvmStatic private external fun nSegmenterFree(handle: Long)
    @JvmStatic private external fun nInOrderNew(): Long
    @JvmStatic private external fun nInOrderPut(handle: Long, index: Long): LongArray?
    @JvmStatic private external fun nInOrderFree(handle: Long)
}
