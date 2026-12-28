package ai.voxctrl.keys

import ai.voxctrl.keys.core.NameFixer
import ai.voxctrl.keys.core.NameWords
import ai.voxctrl.keys.core.WordSync
import android.content.Context

/** Names and jargon on what the phone's own model heard ([NameFixer]). Not for the main thread: it reads the word list once. */
object PhoneNames {
    /** The typing keyboard's words, most common first. */
    const val WORD_LIST = "words_en.txt"

    @Volatile private var ordinary: Set<String>? = null

    fun fix(context: Context, text: String, vocabulary: String): String {
        if (text.isEmpty() || vocabulary.isBlank()) return text
        val words = ordinary ?: load(context) ?: return text
        return NameFixer.fix(text, WordSync.words(vocabulary)) { it in words }
    }

    @Synchronized
    private fun load(context: Context): Set<String>? = ordinary ?: try {
        context.assets.open(WORD_LIST).bufferedReader().use { NameWords.read(it) }.also { ordinary = it }
    } catch (_: java.io.IOException) {
        null // the transcript stays as the model wrote it
    }
}
