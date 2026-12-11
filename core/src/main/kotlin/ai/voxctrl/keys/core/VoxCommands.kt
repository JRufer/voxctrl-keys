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

    internal fun typeLastAfterWakeWord(text: String, name: String, alsoHeard: List<String>): Boolean =
        available && nTypeLastAfterWakeWord(text, name, lines(alsoHeard))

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

    // The JNI functions: Java_ai_voxctrl_keys_core_VoxCommands_<name> in
    // native/voxcommands/src/lib.rs.
    @JvmStatic private external fun nWakeName(name: String): String?
    @JvmStatic private external fun nAfterWakeWord(text: String, name: String, alsoHeard: String): String?
    @JvmStatic private external fun nAgentCommand(text: String, name: String, alsoHeard: String): String?
    @JvmStatic private external fun nFieldCommand(text: String, name: String, hasTyped: Boolean, canRewrite: Boolean): String?
    @JvmStatic private external fun nTypeLastAfterWakeWord(text: String, name: String, alsoHeard: String): Boolean
    @JvmStatic private external fun nYesNo(text: String): Int
    @JvmStatic private external fun nRecognitionOpening(name: String): String?
    @JvmStatic private external fun nIdentity(name: String): String?
}
