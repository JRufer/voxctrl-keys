package ai.voxctrl.keys.core

/**
 * What a hands-free dictation shows in the field while it goes on.
 *
 * A hands-free recording is sent in parts: each "send", and each pause when
 * "End my turn after a pause" is on, cuts one ([HandsFree]). A part that
 * isn't delivered is carried and only typed with a later one, so until then
 * it exists nowhere but in memory. The field shows the dictation as
 * composing (live) text, and each new part's live text starts from nothing:
 * shown alone, it replaced the earlier parts' words on screen, as if the
 * dictation had forgotten them after every pause.
 *
 * This keeps the earlier words in front of the live text: the carried text,
 * then each part that was cut but whose transcript hasn't been handled yet
 * (shown by the live text it had when it was cut), then the current part.
 *
 * One per recording; the keyboard calls it on the main thread.
 */
class PartsOnScreen {
    /** Parts cut and still being transcribed, by index: the live text each had when cut. */
    private val waiting = sortedMapOf<Int, String>()

    /** Part [index] was cut while its live text read [live]. */
    fun cut(index: Int, live: String) {
        waiting[index] = live
    }

    /** Part [index]'s transcript was handled: typed, sent to the agent, or now in the carried text. */
    fun handled(index: Int) {
        waiting.remove(index)
    }

    /** The text to show: [carried], the parts still being transcribed, then [live], the current part. */
    fun shown(carried: String, live: String): String =
        (waiting.values + live).fold(carried) { text, part -> HandsFree.joinParts(text, part) }

    fun clear() = waiting.clear()
}
