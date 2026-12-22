package ai.voxctrl.keys.core

/**
 * What kind of field the keyboard is typing into, and in which app, told to a
 * hosted agent with each turn when Settings → Vox AI Agent → What it can use →
 * **App and field type** is on (docs/agent.md, "Phone info"). Never the
 * field's text (that goes only with "finish this" and rewrites, as before),
 * and nothing at all for a password field.
 *
 * The numbers are Android's `InputType` and `EditorInfo` constants, copied
 * here because `core` does not use `android.*`.
 */
data class FieldInfo(
    /** The app's package, such as `com.google.android.gm`. */
    val app: String,
    /** The app's name as the phone shows it ("Gmail"); null when unknown. */
    val label: String?,
    /** "a search box", "a chat message", …. */
    val kind: String,
    /** "Send", "Search", …; null when the action key is plain Enter. */
    val action: String?,
) {
    /** The sentence added to the turn's instructions. */
    fun line(): String {
        val where = if (label.isNullOrBlank() || label == app) app else "$label ($app)"
        val key = action?.let { "; its action key is $it" } ?: ""
        return "The user is typing in $where, in $kind$key. When a reply is meant for the field, fit it to that."
    }

    companion object {
        private const val CLASS_MASK = 0x0f
        private const val CLASS_TEXT = 1
        private const val CLASS_NUMBER = 2
        private const val CLASS_PHONE = 3
        private const val CLASS_DATETIME = 4
        private const val VARIATION_MASK = 0xff0
        private const val FLAG_MULTI_LINE = 0x20000
        private const val ACTION_MASK = 0xff

        private val PASSWORDS = setOf(0x80, 0x90, 0xe0)

        /** The field's kind, or null for a password field (nothing is said about those). */
        fun of(app: String, label: String?, inputType: Int, imeOptions: Int): FieldInfo? {
            val pkg = app.trim().take(120)
            if (pkg.isEmpty() || pkg.any { !(it.isLetterOrDigit() || it == '.' || it == '_') }) return null
            val variation = inputType and VARIATION_MASK
            val action = when (imeOptions and ACTION_MASK) {
                2 -> "Go"
                3 -> "Search"
                4 -> "Send"
                5 -> "Next"
                6 -> "Done"
                else -> null
            }
            val kind = when (inputType and CLASS_MASK) {
                CLASS_TEXT -> when {
                    variation in PASSWORDS -> return null
                    variation == 0x10 -> "a web address field"
                    variation == 0x20 || variation == 0xd0 -> "an email address field"
                    variation == 0x30 -> "an email subject line"
                    variation == 0x40 -> "a chat message"
                    variation == 0x50 -> "a long message, such as an email body"
                    variation == 0x60 -> "a name field"
                    variation == 0x70 -> "a postal address field"
                    variation == 0xb0 -> "a filter box"
                    action == "Search" -> "a search box"
                    inputType and FLAG_MULTI_LINE != 0 -> "a text field of several lines"
                    else -> "a one-line text field"
                }
                CLASS_NUMBER -> if (variation == 0x10) return null else "a number field"
                CLASS_PHONE -> "a phone number field"
                CLASS_DATETIME -> "a date or time field"
                else -> "a text field"
            }
            val name = label?.trim()?.take(60)?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            return FieldInfo(pkg, name, kind, action)
        }
    }
}
