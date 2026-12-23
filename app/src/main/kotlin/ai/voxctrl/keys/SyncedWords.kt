package ai.voxctrl.keys

import ai.voxctrl.keys.core.TooManyWordsException
import ai.voxctrl.keys.core.WordSync
import android.content.Context
import android.os.SystemClock
import java.util.concurrent.Executors

/**
 * Keeps names and jargon the same on the user's devices through their account
 * (docs/synced-words.md), with "Sync with my account" on. Synced when the
 * keyboard or Settings opens, at most every few minutes, and at once after a
 * change made here.
 */
object SyncedWords {
    private const val EVERY_MS = 5L * 60 * 1000
    private const val RETRY_MS = 60L * 1000

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "voxctrl-words") }

    /** Held to change the list, so that a sync and the user never overwrite each other. */
    private val changing = Any()

    /** When the next sync is due, on the clock that only goes forward. 0 is now. */
    @Volatile private var nextAt = 0L

    fun on(prefs: Prefs): Boolean = prefs.syncVocabulary && prefs.wordsOffered

    fun turn(context: Context, on: Boolean) {
        val prefs = Prefs(context)
        synchronized(changing) {
            // Turned on again, the lists are combined as the first time.
            prefs.forgetSyncedWords()
            prefs.syncVocabulary = on
        }
        if (on) soon(context)
    }

    /**
     * Saves what the user made of the list they were [shown]. A word that
     * arrived from another device meanwhile is kept.
     */
    fun save(context: Context, shown: String, typed: String) {
        val prefs = Prefs(context)
        synchronized(changing) {
            val now = prefs.vocabulary
            if (typed.trim() == shown) return
            prefs.vocabulary = if (now == shown) {
                typed
            } else {
                text(WordSync.merge(WordSync.words(shown), WordSync.words(typed), WordSync.words(now)))
            }
        }
        soon(context)
    }

    private fun soon(context: Context) {
        nextAt = 0
        syncIfDue(context)
    }

    fun syncIfDue(context: Context) {
        val app = context.applicationContext
        if (SystemClock.elapsedRealtime() < nextAt || !on(Prefs(app))) return
        nextAt = SystemClock.elapsedRealtime() + RETRY_MS
        worker.execute { sync(app) }
    }

    private fun sync(context: Context) {
        val prefs = Prefs(context)
        // Turned off or signed out while this waited.
        if (!on(prefs)) return
        val client = prefs.hostedClient() ?: return
        val before = prefs.vocabulary
        val account = prefs.wordsAccount
        val problem = try {
            val words = WordSync.words(before)
            val synced = WordSync.sync(words, prefs.syncedWords(account), client::words, client::saveWords)
            synchronized(changing) {
                // Changed here meanwhile: that change has its own sync, which starts from what was agreed before.
                if (!on(prefs) || prefs.vocabulary != before || prefs.wordsAccount != account) return
                prefs.keepSyncedWords(if (synced.words == words) before else text(synced.words), account, synced.base)
            }
            nextAt = SystemClock.elapsedRealtime() + EVERY_MS
            ""
        } catch (e: TooManyWordsException) {
            context.getString(R.string.words_too_many, e.count, e.max)
        } catch (e: Exception) {
            e.message?.ifBlank { null } ?: context.getString(R.string.skills_failed)
        }
        if (prefs.syncProblem != problem) prefs.syncProblem = problem
    }

    private fun text(words: List<String>) = words.joinToString(", ")
}
