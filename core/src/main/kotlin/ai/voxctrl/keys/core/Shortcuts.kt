package ai.voxctrl.keys.core

/** Something typed in full when its name is said after "insert": "insert my address". */
data class Shortcut(val name: String, val text: String)

/**
 * Voice shortcuts. The name alone is ordinary words, so "send it to my
 * address" types just that; only "insert my address" types the address.
 * See docs/voice-commands.md.
 */
object Shortcuts {
    private const val WORD = "insert"
    private val WORDS = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*")

    /** A pause heard as a comma may come between the words; the end of a sentence or of a line may not. */
    private const val GAP = "(?:[^\\S\\r\\n]|[,;:\"“”‘\\-])+"

    private fun words(name: String) = WORDS.findAll(name).map { it.value }.toList()

    /** What makes two names the same when said. */
    private fun key(name: String) = words(name).joinToString(" ") { word -> word.lowercase().filter { it.isLetterOrDigit() } }

    /** [name] as it is kept: spaces tidied, and without the "insert" it is said after. */
    fun tidyName(name: String): String =
        name.trim().replace(Regex("\\s+"), " ").replace(Regex("^$WORD (?=\\S)", RegexOption.IGNORE_CASE), "")

    /** True when [name] has something that can be said. */
    fun sayable(name: String): Boolean = key(tidyName(name)).isNotEmpty()

    fun same(a: String, b: String): Boolean = key(a) == key(b)

    /** [transcript] with each "insert <name>" replaced by that shortcut's text, exactly as it was saved. */
    fun expand(transcript: String, shortcuts: List<Shortcut>): String {
        val byKey = shortcuts.filter { key(it.name).isNotEmpty() }.associateBy { key(it.name) }
        if (byKey.isEmpty()) return transcript
        // Longest first: "my address at work" before "my address".
        val names = byKey.values.sortedByDescending { key(it.name).length }.joinToString("|") { shortcut ->
            words(shortcut.name).joinToString(GAP) { word -> word.split('\'', '’').joinToString("['’]?") { Regex.escape(it) } }
        }
        val said = Regex("(?<![\\p{L}\\p{N}])$WORD$GAP($names)(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        val out = StringBuilder()
        var copied = 0
        for (match in said.findAll(transcript)) {
            val text = byKey[key(match.groupValues[1])]?.text ?: continue
            out.append(transcript, copied, match.range.first).append(text)
            copied = match.range.last + 1
            val rest = transcript.substring(copied)
            when {
                // Nothing else was said: not the punctuation speech recognition ends a sentence with,
                // but a line break stays.
                transcript.substring(0, match.range.first).isBlank() && rest.none { it.isLetterOrDigit() } ->
                    copied += rest.indexOfFirst { it in "\r\n" }.let { if (it < 0) rest.length else it }
                // "…Kind regards." is not followed by another full stop.
                text.lastOrNull()?.let { it in ".!?" } == true && rest.startsWith(".") -> copied++
            }
        }
        return if (copied == 0) transcript else out.append(transcript, copied, transcript.length).toString()
    }

    fun toJson(shortcuts: List<Shortcut>): String =
        Json.write(mapOf("shortcuts" to shortcuts.map { mapOf("name" to it.name, "text" to it.text) }))

    fun parse(json: String?): List<Shortcut> =
        (json?.let { Json.parseObject(it) }?.get("shortcuts") as? List<*>).orEmpty().mapNotNull {
            val fields = it as? Map<*, *> ?: return@mapNotNull null
            Shortcut(fields["name"] as? String ?: return@mapNotNull null, fields["text"] as? String ?: return@mapNotNull null)
        }
}
