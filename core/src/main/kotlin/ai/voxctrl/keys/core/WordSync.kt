package ai.voxctrl.keys.core

import java.util.Locale

/** A word list and its version, as the service keeps it (`/v1/me/words`) or as this phone last agreed on it. */
data class SyncedList(val words: List<String> = emptyList(), val version: Long = 0, val max: Int = WordSync.MAX_WORDS) {
    fun toJson(): String = Json.write(mapOf("words" to words, "version" to version))

    companion object {
        fun parse(body: String?): SyncedList? {
            val fields = body?.let { Json.parseObject(it) } ?: return null
            return SyncedList(
                (fields["words"] as? List<*>)?.filterIsInstance<String>() ?: return null,
                (fields["version"] as? Double)?.toLong() ?: return null,
                (fields["max_words"] as? Double)?.toInt() ?: WordSync.MAX_WORDS,
            )
        }
    }
}

/** The two lists cannot become one: together they hold [count] words, and [max] can be synced. */
class TooManyWordsException(val count: Int, val max: Int) : Exception("$count words, at most $max")

/** Another device saved first, every time it was tried. */
class WordsBusyException : Exception("Another device keeps changing the word list.")

/**
 * Names and jargon that are the same on all the user's devices
 * (docs/synced-words.md). The desktop app does the same in
 * `crates/voxctrl-agent/src/words.rs`; both are tested with `word-merge.json`.
 */
object WordSync {
    /** The most words the service takes, when it does not say. */
    const val MAX_WORDS = 500

    /** The longest word or phrase it takes. A longer one stays on this phone. */
    const val MAX_WORD_CHARS = 60

    private const val TRIES = 4

    /** What a sync came to: the list for this phone, and what was agreed. */
    data class Synced(val words: List<String>, val base: SyncedList)

    private fun key(word: String) = word.lowercase(Locale.ROOT)

    /** The words of [text], as typed: separated by commas or lines, spaces tidied, each once whatever its capitals. */
    fun words(text: String): List<String> = tidy(listOf(text))

    private fun tidy(words: List<String>): List<String> =
        words.flatMap { it.split(',', '\n') }
            .map { word -> word.split(SPACES).filter { it.isNotEmpty() }.joinToString(" ") }
            .filter { it.isNotEmpty() }
            .distinctBy(::key)

    /** Combines what changed here ([local]) and elsewhere ([remote]) since [base]. */
    fun merge(base: List<String>, local: List<String>, remote: List<String>): List<String> {
        val was = tidy(base)
        val here = tidy(local)
        val there = tidy(remote)
        if (there == was) return here
        if (here == was) return there
        val wasBy = was.associateBy(::key)
        val hereBy = here.associateBy(::key)
        val thereKeys = there.map(::key).toSet()
        val merged = there.mapNotNull { word ->
            val old = wasBy[key(word)]
            val new = hereBy[key(word)]
            when {
                old != null && new == null -> null // removed here
                old != null && new != old -> new // respelled here
                else -> word
            }
        }
        // Added here. One that was in the base was removed elsewhere.
        return merged + here.filter { key(it) !in thereKeys && key(it) !in wasBy }
    }

    /**
     * Brings this phone's list and the service's together. [read] and [save]
     * are the two calls; [save] gives null when another device saved first.
     */
    fun sync(local: List<String>, base: SyncedList, read: () -> SyncedList, save: (List<String>, Long) -> SyncedList?): Synced {
        val (fits, tooLong) = tidy(local).partition { it.codePointCount(0, it.length) <= MAX_WORD_CHARS }
        repeat(TRIES) {
            val remote = read()
            // An older version than this phone has seen is another list: the
            // account was emptied or restored. Nothing was removed then.
            val known = if (remote.version == 0L || remote.version < base.version) emptyList() else base.words
            val merged = merge(known, fits, remote.words)
            if (merged.size > remote.max) throw TooManyWordsException(merged.size, remote.max)
            val saved = if (merged == remote.words) remote else save(merged, remote.version)
            if (saved != null) return Synced(saved.words + tooLong, saved)
        }
        throw WordsBusyException()
    }

    private val SPACES = Regex("\\s+")
}
