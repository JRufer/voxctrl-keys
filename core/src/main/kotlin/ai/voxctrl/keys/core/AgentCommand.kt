package ai.voxctrl.keys.core

/**
 * Voice commands for an AI agent: "Hey Vox, send this to Hermes …", "Hey Vox,
 * reply to Hermes …", "Hey Vox, new Hermes conversation …", "Hey Vox, done
 * with Hermes", "Hey Vox, stop".
 *
 * Nothing here matches without the wake word, so ordinary dictation that
 * happens to mention the agent is typed, not sent. These are the same rules as
 * `crates/voxctrl-routing/src/agent_command.rs` in the VoxCtrl repository, and
 * the tests hold the same cases: change both together
 * (docs/sync-with-voxctrl.md).
 */
sealed class AgentCommand {
    /** Send [text], continuing the conversation unless [newConversation]. */
    data class Send(val text: String, val newConversation: Boolean) : AgentCommand()

    /** Continue the last conversation, whenever it was. */
    data class Reply(val text: String) : AgentCommand()

    /** Close the reply window and end the conversation. */
    object End : AgentCommand()

    /** Stop the reply being spoken; a second one stops the agent's run. */
    object Stop : AgentCommand()

    companion object {
        /** How far into what follows the wake word the agent's name may start. */
        private const val MAX_WORDS_BEFORE_NAME = 9

        /** How many lead-in words ("Okay, so …") may come before a misheard wake word. */
        private const val MAX_LEAD_IN_WORDS = 3

        private val SEND_WORDS = setOf(
            "send", "tell", "ask", "message", "text", "ping", "pass", "forward", "give", "say", "this", "that", "it",
            "to", "over", "on", "for", "the", "a", "my", "please", "can", "could", "would", "you", "just", "hey", "ok",
            "okay", "and", "let", "know", "have", "get",
        )
        /** The [SEND_WORDS] that on their own say "this is for the agent". */
        private val VERB_WORDS = setOf("send", "tell", "ask", "message", "ping", "forward")
        private val REPLY_WORDS = setOf("reply", "respond", "answer", "back")
        private val NEW_WORDS = setOf("new", "fresh", "start", "begin", "another")
        private val END_WORDS = setOf("done", "finished", "finish", "end", "close", "goodbye", "bye", "through")
        private val CONVERSATION_WORDS = setOf("conversation", "chat", "thread", "session")
        private val STOP_PHRASES = setOf(
            "stop", "stop talking", "stop speaking", "be quiet", "quiet", "shut up", "cancel", "cancel that", "stop that",
        )
        private val EXACT_WAKE_WORDS =
            listOf("voxctrl", "vox ctrl", "vox-ctrl", "vox control", "hey vox", "hey, vox", "hey-vox", "hey_vox")
        private val HERMES_MISHEARD =
            listOf("her mess", "her miss", "hermies", "hermis", "hermez", "hermès", "hermees", "herms", "hermy's")
        private val YES = setOf(
            "yes", "yeah", "yep", "yup", "approve", "approved", "go ahead", "do it", "ok", "okay", "sure", "confirm",
            "yes please", "yes go ahead", "yes do it", "allow", "allow it", "run it",
        )
        private val NO = setOf(
            "no", "nope", "deny", "denied", "don't", "do not", "cancel", "stop", "no thanks", "no don't", "don't do it",
            "do not do it", "reject", "never mind", "nevermind",
        )

        private class Word(val start: Int, val end: Int, val bare: String)

        private fun wordsOf(text: String): List<Word> {
            val words = ArrayList<Word>()
            var i = 0
            while (i < text.length) {
                while (i < text.length && text[i].isWhitespace()) i++
                if (i >= text.length) break
                val start = i
                while (i < text.length && !text[i].isWhitespace()) i++
                val bare = text.substring(start, i).lowercase().trim { !it.isLetterOrDigit() }
                words.add(Word(start, i, bare))
            }
            return words
        }

        private fun boundary(c: Char?) = c == null || c.isWhitespace() || (!c.isLetterOrDigit() && c.code < 128)

        /** "box", "fox", "walks", "locks": how "vox" is misheard. */
        private fun soundsLikeVox(word: String) =
            word.length <= 6 && (word.endsWith("x") || word.endsWith("ks") || word.endsWith("cs"))

        /** How "hey" comes back when the engine does not know the phrase. */
        private val HEY_WORDS = setOf("hey", "hay", "hei", "heya")

        /** Shorter stand-ins for "hey": only trusted in front of a word that sounds like "vox". */
        private val WEAK_HEY_WORDS = setOf("a", "eh", "he", "hi", "they", "pay", "okay")
        private val CONTROL_WORDS = setOf("control", "controls", "controlled", "controller", "ctrl", "ctl", "kontrol")
        private val VOX_MISHEARD = setOf("vaux", "vogue", "volks", "vaults", "vocs", "vax", "vos", "voss", "boss")

        /** [soundsLikeVox], and words a letter away from "vox" or known to be written for it. */
        private fun looselyVox(word: String) =
            word.isNotEmpty() && (soundsLikeVox(word) || levenshtein(word, "vox") <= 1 || word in VOX_MISHEARD)

        /**
         * What follows a wake word too garbled for [afterWakeWord], near the
         * start of [text]: "Hey Vaughn", "Hayvox", "A box", "Vogue control",
         * "Boxcontrol". Null when there is none.
         *
         * This is far looser than [afterWakeWord], which is safe only because
         * [parse] goes on to demand a sending word and the agent's name right
         * after it. It must not be used to decide anything on its own.
         */
        private fun afterGarbledWakeWord(text: String): String? {
            val words = wordsOf(text)
            for (i in 0 until minOf(words.size, MAX_LEAD_IN_WORDS + 1)) {
                val first = words[i].bare
                val second = words.getOrNull(i + 1)?.bare
                val one = when {
                    // "Heyvox", "Haybox".
                    HEY_WORDS.any { first.length > it.length && first.startsWith(it) && looselyVox(first.substring(it.length)) } -> true
                    // "Voxcontrol", "Boxcontrol", "Vox-control".
                    CONTROL_WORDS.any {
                        first.length > it.length && first.endsWith(it) &&
                            looselyVox(first.substring(0, first.length - it.length).trimEnd('-', '_'))
                    } -> true
                    // "Voxctl", "Voxcontrl".
                    first.length >= 6 && levenshtein(first, "voxctrl") <= 2 -> true
                    else -> false
                }
                if (one) return text.substring(words[i].end)
                if (second.isNullOrEmpty()) continue
                val two = (first in HEY_WORDS) ||
                    (first in WEAK_HEY_WORDS && looselyVox(second)) ||
                    (looselyVox(first) && second in CONTROL_WORDS)
                if (two) return text.substring(words[i + 1].end)
            }
            return null
        }

        /**
         * What follows the wake word ("VoxCtrl", "Vox Control", "Hey Vox", or
         * a common mishearing near the start) in [text]; null when there is
         * none and the text is ordinary dictation.
         */
        fun afterWakeWord(text: String): String? {
            val lower = text.lowercase()
            // Lowercasing can change a string's length for a few characters;
            // offsets are only carried over when it did not.
            val sameLength = lower.length == text.length
            var best = -1
            var bestEnd = -1
            for (trigger in EXACT_WAKE_WORDS) {
                var from = 0
                while (true) {
                    val at = lower.indexOf(trigger, from)
                    if (at < 0) break
                    val end = at + trigger.length
                    if (boundary(lower.getOrNull(at - 1)) && boundary(lower.getOrNull(end))) {
                        if (best < 0 || at < best) {
                            best = at
                            bestEnd = end
                        }
                        break
                    }
                    from = at + 1
                }
            }
            if (best < 0) {
                // A misheard wake word, only near the start of the transcript.
                val words = wordsOf(lower)
                for (i in 0 until minOf(words.size, MAX_LEAD_IN_WORDS + 1)) {
                    val next = words.getOrNull(i + 1) ?: break
                    val heyVox = words[i].bare == "hey" && soundsLikeVox(next.bare)
                    val voxControl = soundsLikeVox(words[i].bare) && (next.bare == "control" || next.bare == "ctrl")
                    if (heyVox || voxControl) {
                        best = words[i].start
                        bestEnd = next.end
                        break
                    }
                }
            }
            if (best < 0) return null
            return if (sameLength) text.substring(bestEnd) else lower.substring(bestEnd)
        }

        private fun levenshtein(a: String, b: String): Int {
            var previous = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val current = IntArray(b.length + 1)
                current[0] = i
                for (j in 1..b.length) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                }
                previous = current
            }
            return previous[b.length]
        }

        private fun wordIsName(word: String, name: String): Boolean {
            val bare = word.removeSuffix("'s").removeSuffix("’s")
            return bare == name || (name.length >= 5 && levenshtein(bare, name) <= 1)
        }

        /** Where the agent's name sits in [words]: first word and one past the last. */
        private fun findName(words: List<Word>, agentName: String): Pair<Int, Int>? {
            val name = agentName.lowercase().split(Regex("\\s+")).map { w -> w.trim { !it.isLetterOrDigit() } }
                .filter { it.isNotEmpty() }
            if (name.isEmpty()) return null
            val variants = ArrayList<List<String>>()
            variants.add(name)
            if (name == listOf("hermes")) HERMES_MISHEARD.forEach { variants.add(it.split(' ')) }
            for (start in 0 until minOf(words.size, MAX_WORDS_BEFORE_NAME + 1)) {
                for (variant in variants) {
                    val end = start + variant.size
                    if (end > words.size) continue
                    val matches = if (variant.size == 1) {
                        wordIsName(words[start].bare, variant[0])
                    } else {
                        variant.indices.all { words[start + it].bare == variant[it] }
                    }
                    if (matches) return start to end
                }
            }
            return null
        }

        private fun cleanPayload(rest: String): String {
            val opening = charArrayOf(':', ',', '.', ';', '-', '!', '?', '"', '\'')
            val trimmed = rest.trim().trimStart { it.isWhitespace() || it in opening }.trim()
            val lower = trimmed.lowercase()
            for (connector in listOf("saying that", "saying", "that says", "that", "with text", "with content", "with")) {
                if (lower.startsWith(connector) && boundary(lower.getOrNull(connector.length))) {
                    val after = trimmed.substring(connector.length).trimStart { it.isWhitespace() || it in opening }.trim()
                    if (after.isNotEmpty()) return after
                }
            }
            return trimmed
        }

        /**
         * Parses [text] as a command for the agent called [agentName]; null
         * when it has no wake word or is about something else, so it is typed
         * as usual.
         */
        fun parse(text: String, agentName: String): AgentCommand? {
            val after = afterWakeWord(text)
            if (after != null) return parseAfter(after, agentName, garbled = false)
            // A speech engine that has never heard of "Vox" writes something
            // else for it. Accept a much looser opening, but only when what
            // follows is unmistakably a message for the agent.
            return parseAfter(afterGarbledWakeWord(text) ?: return null, agentName, garbled = true)
        }

        private fun parseAfter(after: String, agentName: String, garbled: Boolean): AgentCommand? {
            val words = wordsOf(after)
            val spoken = words.map { it.bare }.filter { it.isNotEmpty() }
            // "Stop" after a garbled wake word could be anything: it is typed.
            if (spoken.joinToString(" ") in STOP_PHRASES) return if (garbled) null else Stop

            val (nameStart, nameEndFound) = findName(words, agentName) ?: return null
            var nameEnd = nameEndFound
            val before = words.subList(0, nameStart).map { it.bare }.filter { it.isNotEmpty() }
            fun has(set: Set<String>) = before.any { it in set }
            val known = before.all {
                it in SEND_WORDS || it in REPLY_WORDS || it in NEW_WORDS || it in END_WORDS ||
                    it in CONVERSATION_WORDS || it == "with" || it == "talking"
            }
            // An unexpected word before the name: this sentence is about something else.
            if (!known) return null
            // After a garbled wake word the name alone is not enough ("Hey Sam,
            // Hermes is down"): a word that says what to do must come first.
            if (garbled && !(has(VERB_WORDS) || has(REPLY_WORDS) || has(NEW_WORDS) || has(END_WORDS))) return null
            if (words.getOrNull(nameEnd)?.bare in CONVERSATION_WORDS && (has(NEW_WORDS) || has(END_WORDS))) nameEnd++
            val restStart = words.getOrNull(nameEnd)?.start ?: after.length
            val payload = cleanPayload(after.substring(restStart))

            if (has(END_WORDS)) return if (payload.isEmpty()) End else null
            if (payload.isEmpty()) return null
            if (has(NEW_WORDS)) return Send(payload, newConversation = true)
            if (has(REPLY_WORDS)) return Reply(payload)
            return Send(payload, newConversation = false)
        }

        /** A yes or no to an approval; null when [text] is neither. */
        fun parseYesNo(text: String): Boolean? {
            val said = wordsOf(text).map { it.bare }.filter { it.isNotEmpty() }.joinToString(" ")
            return when (said) {
                in YES -> true
                in NO -> false
                else -> null
            }
        }
    }
}
