package ai.voxctrl.keys.core

/**
 * Requests to put the agent's words into the text field instead of speaking
 * them: "type that", "type a shorter version", "make it more formal".
 *
 * These are parsed only from what is already going to the agent (agent mode,
 * the reply window, or the payload of "Hey Vox, tell Hermes …"), plus a few
 * exact phrases right after the wake word ("Hey Vox, type that"). They are
 * the same rules as `crates/voxctrl-routing/src/field_command.rs` in the
 * VoxCtrl repository, and the tests hold the same cases: change both
 * together (docs/sync-with-voxctrl.md).
 */
sealed class FieldCommand {
    /** Type the agent's last reply as it is. Nothing is sent to the agent. */
    object TypeLast : FieldCommand()

    /** Ask the agent for text to type ("type a shorter version"): [request] as said. */
    data class Type(val request: String) : FieldCommand()

    /**
     * Ask the agent to rewrite text already in the field. [whole] is the
     * entire field; otherwise just what the agent typed last. The rewrite is
     * spoken and only goes into the field after a yes.
     */
    data class Rewrite(val request: String, val whole: Boolean) : FieldCommand()

    companion object {
        private val FILLERS = setOf(
            "okay", "ok", "so", "now", "and", "then", "please", "alright", "right", "hey", "oh", "um", "uh", "well",
            "actually", "just",
        )
        private val MODALS = setOf("can", "could", "would", "will")
        private val TRAILERS = setOf("please", "thanks", "now")

        private val TYPE_VERBS = setOf("type", "paste", "insert", "enter")
        private val LAST_OBJECTS = listOf(
            listOf("that"), listOf("it"), listOf("this"), listOf("that", "answer"), listOf("that", "reply"),
            listOf("your", "answer"), listOf("the", "answer"), listOf("your", "reply"), listOf("the", "reply"),
            listOf("what", "you", "said"), listOf("what", "you", "just", "said"),
        )
        /** Words that may follow "type that" without changing what is typed. */
        private val PLACE_WORDS = setOf(
            "out", "in", "into", "down", "here", "there", "the", "field", "text", "box", "for", "me", "up", "my",
        )
        private val FIELD_WORDS = setOf("field", "box", "here", "there")

        private val EDIT_VERBS = setOf(
            "change", "rewrite", "reword", "rephrase", "edit", "fix", "shorten", "lengthen", "simplify", "expand",
            "redo", "correct", "tidy", "clean", "replace", "make", "add", "remove", "delete", "cut", "trim",
            "translate", "proofread", "polish", "capitalize", "swap",
        )
        /** Edit verbs that, after the agent has typed something, can only mean that text. */
        private val TEXT_ONLY_VERBS = setOf(
            "rewrite", "reword", "rephrase", "shorten", "lengthen", "simplify", "proofread", "polish", "capitalize",
        )
        private val POINTING_WORDS = setOf("it", "that", "this", "them")
        /** Phrases that point at the field as a whole. */
        private val WHOLE_FIELD = listOf(
            "my text", "the field", "text field", "text box", "what i wrote", "what i typed", "what i said",
            "my message", "my sentence", "my draft", "my note", "my email", "everything", "whole thing", "the whole",
            "all of it", "all the text", "entire",
        )
        /** Phrases that point at text, but not necessarily all of it. */
        private val TEXT_WORDS = listOf(
            "the text", "what you wrote", "what you typed", "the message", "the sentence", "the draft", "the note",
            "the email", "spelling", "grammar", "punctuation", "wording",
        )

        private fun words(text: String): List<String> =
            text.lowercase().split(Regex("\\s+")).map { w -> w.trim { !it.isLetterOrDigit() && it != '\'' && it != '’' } }
                .map { it.replace('’', '\'').trim('\'') }.filter { it.isNotEmpty() }

        private fun nameWords(agentName: String) = words(agentName)

        /** [w] without leading fillers, "can you", the agent's name, and trailing courtesies. */
        private fun core(w: List<String>, agentName: String): List<String> {
            val name = nameWords(agentName)
            var start = 0
            var end = w.size
            var moved = true
            while (moved && start < end) {
                moved = false
                if (w[start] in FILLERS) { start++; moved = true; continue }
                if (w[start] in MODALS && w.getOrNull(start + 1) == "you") { start += 2; moved = true; continue }
                if (name.isNotEmpty() && start + name.size <= end && w.subList(start, start + name.size) == name) {
                    start += name.size; moved = true; continue
                }
                if (w[start] == "to") { start++; moved = true; continue }
            }
            moved = true
            while (moved && end > start) {
                moved = false
                if (w[end - 1] in TRAILERS) { end--; moved = true; continue }
                if (end - 2 >= start && w[end - 2] == "for" && w[end - 1] == "me" &&
                    !(end - 3 >= start && w[end - 3] in PLACE_WORDS)
                ) { end -= 2; moved = true; continue }
                if (end - 2 >= start && w[end - 2] == "thank" && w[end - 1] == "you") { end -= 2; moved = true }
            }
            return w.subList(start, end)
        }

        /** "that", "your answer", "Hermes's answer", "what Hermes said": how many words, or 0. */
        private fun lastObject(w: List<String>, at: Int, agentName: String): Int {
            val name = nameWords(agentName)
            for (o in LAST_OBJECTS.sortedByDescending { it.size }) {
                if (at + o.size <= w.size && w.subList(at, at + o.size) == o) return o.size
            }
            if (name.isNotEmpty()) {
                val possessive = name.dropLast(1) + (name.last() + "'s")
                for (noun in listOf("answer", "reply")) {
                    val o = possessive + noun
                    if (at + o.size <= w.size && w.subList(at, at + o.size) == o) return o.size
                }
                val said = listOf("what") + name + listOf("said")
                if (at + said.size <= w.size && w.subList(at, at + said.size) == said) return said.size
            }
            return 0
        }

        /** "type that", "paste it in the field", "write that down", "put that in here". */
        private fun isTypeLast(w: List<String>, agentName: String): Boolean {
            if (w.isEmpty()) return false
            val verb = w[0]
            val obj = lastObject(w, 1, agentName)
            if (obj == 0) return false
            val tail = w.subList(1 + obj, w.size)
            if (!tail.all { it in PLACE_WORDS }) return false
            return when (verb) {
                in TYPE_VERBS -> true
                "write" -> "down" in tail || "out" in tail
                "put" -> tail.any { it == "in" || it == "into" } || tail.any { it in FIELD_WORDS }
                else -> false
            }
        }

        private fun has(text: String, phrases: List<String>): Boolean {
            val padded = " $text "
            return phrases.any { padded.contains(" $it ") }
        }

        /**
         * What [text] asks of the text field, or null when it is an ordinary
         * message for the agent. [hasTyped] says the agent has typed into the
         * field in this conversation; [canRewrite] is false where the field
         * cannot be read (the desktop app), so no rewrite is recognised.
         */
        fun parse(text: String, agentName: String, hasTyped: Boolean, canRewrite: Boolean): FieldCommand? {
            val w = core(words(text), agentName)
            if (w.isEmpty()) return null
            if (isTypeLast(w, agentName)) return TypeLast
            val request = text.trim()
            val joined = w.joinToString(" ")
            val verb = w[0]
            if (verb in TYPE_VERBS && w.size > 1) return Type(request)
            if (verb == "put" && w.any { it in FIELD_WORDS }) return Type(request)
            if (!canRewrite || verb !in EDIT_VERBS) return null
            val whole = has(joined, WHOLE_FIELD)
            val aboutText = whole || has(joined, TEXT_WORDS)
            val pointing = w.drop(1).any { it in POINTING_WORDS }
            if (verb == "make" && !(aboutText || (hasTyped && w.getOrNull(1) in POINTING_WORDS))) return null
            val rewrite = aboutText || (hasTyped && (verb in TEXT_ONLY_VERBS || pointing))
            if (!rewrite) return null
            return Rewrite(request, whole = whole || !hasTyped)
        }

        /** "Hey Vox, type that": only the exact type-it-as-it-is phrases, right after the wake word. */
        fun parseAfterWakeWord(text: String, agentName: String): FieldCommand? {
            val after = AgentCommand.afterWakeWord(text) ?: return null
            return if (isTypeLast(core(words(after), agentName), agentName)) TypeLast else null
        }
    }
}
