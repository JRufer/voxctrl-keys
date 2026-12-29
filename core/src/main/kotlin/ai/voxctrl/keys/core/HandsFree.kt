package ai.voxctrl.keys.core

import java.io.Closeable

/**
 * Hands-free mode (Settings → Dictation, "Keep listening after "send""):
 * during a tap recording, saying "send" on its own after a finished thought
 * delivers what was said so far while the microphone stays on. The same
 * rules as the desktop app, from VoxCtrl's `voxctrl-segments` and
 * `voxctrl-commands` crates behind the JNI library (VoxCommands.kt); nothing
 * here decides anything itself. See docs/voice-commands.md "Hands-free mode".
 *
 * One per recording. The keyboard feeds it the recorder's chunks ([push]);
 * a [Event.Candidate]'s island is transcribed on the phone and answered with
 * [islandHeard]; an [Event.Cut] means "send everything recorded since the last
 * cut as one dictation". Parts' transcripts come back through [ready] in the
 * order they were said, and [end] says whether one is sent or carried.
 *
 * Calls may come from any thread; the native side locks. [close] frees it.
 */
class HandsFree private constructor(
    private var segmenter: Long,
    private var order: Long,
    /** The end phrases, "send" unless the settings say otherwise. */
    val phrases: List<String>,
) : Closeable {

    sealed class Event {
        /** Transcribe samples [islandStart] until [islandEnd] (since the recording began) on the phone. */
        data class Candidate(val id: Long, val islandStart: Int, val islandEnd: Int) : Event()

        /** Speech resumed inside the pause after candidate [id]: it was mid-sentence. */
        data class Withdrawn(val id: Long) : Event()

        /** Candidate [id] was the end phrase and the pause after it lasted: send the part. */
        data class Cut(val id: Long, val partEnd: Int) : Event()

        /** No speech for the idle time: stop the recording. */
        object Idle : Event()

        /** A pause ended the turn: send the part up to [partEnd] if [afterPause] says so, else carry it. */
        data class Paused(val partEnd: Int) : Event()

        /** The user talked over the agent's echo-cancelled reply: stop it. */
        object Interrupt : Event()
    }

    /** What a conversation turn said without the agent's name means besides a message. */
    enum class ConversationTurn {
        /** "We're done", "goodbye": end the conversation and the recording. */
        END,

        /** "Stop", "be quiet": stop the reply being spoken. */
        STOP,
    }

    /** What a part's transcript means. */
    sealed class PartEnd {
        /** Deliver [text]: the carried text and this part, "send" taken off. */
        data class Send(val text: String) : PartEnd()

        /** Not a send: keep [carry] and put it before the next part. */
        data class Carry(val carry: String) : PartEnd()
    }

    /** Feeds 16 kHz 16-bit samples; the events they caused. */
    fun push(samples: ShortArray): List<Event> {
        val handle = segmenter
        if (handle == 0L) return emptyList()
        val parsed = try {
            Json.parse(VoxCommands.segmenterPush(handle, samples)) as? List<*>
        } catch (_: Json.ParseException) {
            null
        } ?: return emptyList()
        return parsed.mapNotNull { (it as? Map<*, *>)?.let(::event) }
    }

    /** Candidate [id]'s island did (or didn't) say the end phrase; a [Event.Cut] when it is time. */
    fun islandHeard(id: Long, heard: Boolean): Event? {
        val handle = segmenter
        if (handle == 0L) return null
        return VoxCommands.segmenterIslandHeard(handle, id, heard)?.let(Json::parseObject)?.let(::event)
    }

    /** A reply is being read aloud: it must not be heard as the user. */
    fun mute(on: Boolean) {
        val handle = segmenter
        if (handle != 0L) VoxCommands.segmenterMute(handle, on)
    }

    /**
     * A reply is being read aloud and the phone's echo canceller takes it out
     * of the microphone: keep listening, and send [Event.Interrupt] when the
     * user talks over it. Use [mute] instead without an echo canceller.
     */
    fun hearOverReply(on: Boolean) {
        val handle = segmenter
        if (handle != 0L) VoxCommands.segmenterHearOverReply(handle, on)
    }

    /** A pause of [ms] ends a turn ([Event.Paused], see [afterPause]); 0 leaves only "send". */
    fun setPauseEnd(ms: Int) {
        val handle = segmenter
        if (handle != 0L) VoxCommands.segmenterSetPauseEnd(handle, ms.coerceAtLeast(0))
    }

    /** Where the current part started, in samples since the recording began. */
    val partStart: Int get() = segmenter.let { if (it == 0L) 0 else VoxCommands.segmenterPartStart(it).toInt() }

    /** Part [index] (from 0) has its transcript: the indexes now ready to handle, in order. */
    fun ready(index: Int): List<Int> {
        val handle = order
        if (handle == 0L) return listOf(index)
        return VoxCommands.inOrderPut(handle, index.toLong())?.map { it.toInt() } ?: emptyList()
    }

    /** Whether [transcript], after [carried] text, ends with "send" said as the command. */
    fun end(carried: String, transcript: String): PartEnd = endPart(carried, transcript, phrases)

    @Synchronized
    override fun close() {
        if (segmenter != 0L) VoxCommands.segmenterFree(segmenter)
        if (order != 0L) VoxCommands.inOrderFree(order)
        segmenter = 0
        order = 0
    }

    companion object {
        /** The end phrase when none is set. Only "send" is offered for now. */
        const val DEFAULT_PHRASE = "send"

        /** A hands-free recording stops after this long without speech, by default. */
        const val DEFAULT_IDLE_SECS = 180

        /** The pause that ends a conversation turn, when that is on, by default (ms). */
        const val DEFAULT_PAUSE_MS = 1500

        /** [text], a whole conversation turn, ends it or stops the reply; null when it is a message. */
        fun conversationTurn(text: String): ConversationTurn? = when (VoxCommands.conversationTurn(text)) {
            1 -> ConversationTurn.END
            2 -> ConversationTurn.STOP
            else -> null
        }

        /**
         * How long (samples at 16 kHz) the start of each reply stays muted
         * even with the echo canceller: it needs a moment to learn the reply,
         * and until it has, the reply's own first words could pass for the
         * user talking over it.
         */
        const val ECHO_SETTLE_SAMPLES = 16_000

        /**
         * A part a pause ended ([Event.Paused]): what to deliver, or null to
         * carry it. In a conversation, or said to the agent by its wake
         * phrase ([addressed]), the turn goes whatever it ends with, a "send"
         * taken off. Plain dictation still waits for "send".
         */
        fun afterPause(end: PartEnd, conversing: Boolean, addressed: (String) -> Boolean): String? = when (end) {
            is PartEnd.Send -> end.text
            is PartEnd.Carry -> end.carry.takeIf { conversing || addressed(it) }
        }

        /** A new recording's, or null when the rules can't be loaded (then dictation is not hands-free). */
        fun start(idleSecs: Int = DEFAULT_IDLE_SECS, phrases: List<String> = listOf(DEFAULT_PHRASE)): HandsFree? {
            if (!VoxCommands.available) return null
            val segmenter = VoxCommands.segmenterNew(idleSecs)
            val order = VoxCommands.inOrderNew()
            if (segmenter == 0L || order == 0L) {
                if (segmenter != 0L) VoxCommands.segmenterFree(segmenter)
                if (order != 0L) VoxCommands.inOrderFree(order)
                return null
            }
            return HandsFree(segmenter, order, phrases)
        }

        /** Gate 2: an island's transcript is exactly one of [phrases]. */
        fun isIsland(text: String, phrases: List<String> = listOf(DEFAULT_PHRASE)): Boolean =
            VoxCommands.isIsland(text, phrases)

        /** Gates 3 to 6; without the library, always [PartEnd.Carry]. */
        fun endPart(carried: String, transcript: String, phrases: List<String> = listOf(DEFAULT_PHRASE)): PartEnd {
            // "that send" reads as a dangling word to the shared rules; after "scratch" it is not one.
            if (carried.isBlank() && phrases.any { ScratchThat.saidThen(it, transcript) }) return PartEnd.Send("Scratch that.")
            val json = VoxCommands.endPart(carried, transcript, phrases)
            return when (json?.get("type")) {
                "send" -> PartEnd.Send(json["text"] as? String ?: "")
                else -> PartEnd.Carry(json?.get("carry") as? String ?: joinParts(carried, transcript))
            }
        }

        /** [carried] text and a part's [transcript], joined as dictation joins them. */
        fun joinParts(carried: String, transcript: String): String = VoxCommands.joinParts(carried, transcript)

        private fun number(value: Any?): Long = (value as? Number)?.toLong() ?: 0L

        private fun pair(value: Any?): Pair<Int, Int> {
            val list = value as? List<*> ?: return 0 to 0
            return number(list.getOrNull(0)).toInt() to number(list.getOrNull(1)).toInt()
        }

        private fun event(json: Map<*, *>): Event? = when (json["type"]) {
            "candidate" -> pair(json["island"]).let { (start, end) -> Event.Candidate(number(json["id"]), start, end) }
            "withdrawn" -> Event.Withdrawn(number(json["id"]))
            "cut" -> Event.Cut(number(json["id"]), pair(json["part"]).second)
            "idle" -> Event.Idle
            "paused" -> Event.Paused(pair(json["part"]).second)
            "interrupt" -> Event.Interrupt
            else -> null
        }
    }
}

/**
 * Whether the user can be heard over the reply being read aloud: only once
 * it has played for [HandsFree.ECHO_SETTLE_SAMPLES], so the echo canceller
 * has learned it. Fed every chunk.
 */
class ReplySettle {
    private var heard = 0

    /** [samples] more were recorded, [speaking] or not; true once the reply has played long enough. */
    fun push(speaking: Boolean, samples: Int): Boolean {
        heard = if (speaking) (heard + samples).coerceAtMost(Int.MAX_VALUE / 2) else 0
        return heard > HandsFree.ECHO_SETTLE_SAMPLES
    }
}
