package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Hands-free mode's rules are VoxCtrl's `voxctrl-segments` and
 * `voxctrl-commands` crates, which have their own tests; these check that the
 * keyboard reaches that code through JNI and reads its answers right. The
 * whole corpus of the desktop's tests runs here too, so a sentence that must
 * never send doesn't on the phone either.
 */
class HandsFreeTest {
    private val corpus = File(System.getProperty("voxkeys.handsfreecorpus") ?: "")

    @Test
    fun theWholeCorpusAgrees() {
        assertTrue("corpus not found at $corpus", corpus.isFile)
        var never = 0
        var sends = 0
        corpus.readLines().forEachIndexed { i, line ->
            if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
            val cols = line.split('\t')
            val said = cols[1]
            val carried = said.substringBefore(" || ", "")
            val transcript = if (said.contains(" || ")) said.substringAfter(" || ") else said
            val end = HandsFree.endPart(carried, transcript)
            if (cols[0] == "N") {
                never++
                assertTrue("line ${i + 1}: a false send: $said -> $end", end is HandsFree.PartEnd.Carry)
            } else {
                sends++
                assertEquals("line ${i + 1}", HandsFree.PartEnd.Send(cols[2]), end)
            }
        }
        assertTrue(never >= 300)
        assertTrue(sends >= 50)
    }

    @Test
    fun aSampleOfTheRules() {
        assertTrue(HandsFree.isIsland("Send."))
        assertFalse(HandsFree.isIsland("sent"))
        assertFalse(HandsFree.isIsland("send it"))
        assertEquals(HandsFree.PartEnd.Send("On my way."), HandsFree.endPart("", "On my way. Send."))
        assertEquals(HandsFree.PartEnd.Carry("Tell him I'll send"), HandsFree.endPart("Tell him I'll", "send"))
        assertEquals(HandsFree.PartEnd.Carry("Hit \"send\""), HandsFree.endPart("", "Hit \"send\""))
        assertEquals("Running late. Be there at six.", HandsFree.joinParts("Running late.", " Be there at six."))
    }

    /** `secs` of a voiced tone, or quiet. */
    private fun tone(secs: Double) = ShortArray((secs * Wav.SAMPLE_RATE).toInt()) { i ->
        val t = i.toDouble() / Wav.SAMPLE_RATE
        (6000 * (0.6 + 0.4 * abs(sin(t * 4 * 2 * PI))) * sin(t * 180 * 2 * PI)).toInt().toShort()
    }

    private fun quiet(secs: Double) = ShortArray((secs * Wav.SAMPLE_RATE).toInt()) { i -> ((i * 7919) % 30 - 15).toShort() }

    @Test
    fun theSegmenterCutsAfterALoneSend() {
        HandsFree.start()!!.use { hf ->
            val audio = quiet(0.5) + tone(2.0) + quiet(0.5) + tone(0.4) + quiet(1.2)
            val events = mutableListOf<HandsFree.Event>()
            audio.asList().chunked(Wav.SAMPLE_RATE / 10).forEach { chunk ->
                for (event in hf.push(chunk.toShortArray())) {
                    events += event
                    if (event is HandsFree.Event.Candidate) hf.islandHeard(event.id, true)?.let { events += it }
                }
            }
            val candidate = events.filterIsInstance<HandsFree.Event.Candidate>().single()
            assertTrue(candidate.islandEnd > candidate.islandStart)
            val cut = events.filterIsInstance<HandsFree.Event.Cut>().single()
            assertEquals(cut.partEnd, hf.partStart)
            assertTrue(cut.partEnd in candidate.islandStart..audio.size)
        }
    }

    @Test
    fun aPauseEndsAConversationTurn() {
        HandsFree.start()!!.use { hf ->
            hf.setPauseEnd(1500)
            val audio = quiet(0.5) + tone(1.5) + quiet(2.0)
            val events = audio.asList().chunked(Wav.SAMPLE_RATE / 10).flatMap { hf.push(it.toShortArray()) }
            val paused = events.filterIsInstance<HandsFree.Event.Paused>().single()
            assertEquals(paused.partEnd, hf.partStart)
        }
    }

    @Test
    fun talkingOverAnEchoCancelledReplyInterrupts() {
        HandsFree.start()!!.use { hf ->
            hf.push(quiet(1.0))
            hf.hearOverReply(true)
            val events = tone(1.0).asList().chunked(Wav.SAMPLE_RATE / 10).flatMap { hf.push(it.toShortArray()) }
            assertEquals(1, events.count { it == HandsFree.Event.Interrupt })
        }
    }

    @Test
    fun conversationEndingsAndStops() {
        assertEquals(HandsFree.ConversationTurn.END, HandsFree.conversationTurn("Thanks, that's all."))
        assertEquals(HandsFree.ConversationTurn.END, HandsFree.conversationTurn("Goodbye!"))
        assertEquals(HandsFree.ConversationTurn.STOP, HandsFree.conversationTurn("Stop."))
        assertEquals(null, HandsFree.conversationTurn("I'm done with the report, what's next?"))
    }

    @Test
    fun partsComeBackInOrder() {
        HandsFree.start()!!.use { hf ->
            assertEquals(emptyList<Int>(), hf.ready(1))
            assertEquals(listOf(0, 1), hf.ready(0))
            assertEquals(listOf(2), hf.ready(2))
        }
    }

    @Test
    fun aClosedOneDoesNothing() {
        val hf = HandsFree.start()!!
        hf.close()
        hf.close()
        assertEquals(emptyList<HandsFree.Event>(), hf.push(tone(1.0)))
        assertEquals(null, hf.islandHeard(1, true))
    }

    @Test
    fun aPauseEndsATurnSaidToTheAgentButNotDictation() {
        val toAgent = { text: String -> AgentCommand.afterWakeWord(text, "Carl") != null }
        val plain = HandsFree.PartEnd.Carry("Dear Sam thanks for the notes")
        assertEquals(null, HandsFree.afterPause(plain, conversing = false, addressed = toAgent))
        assertEquals("Dear Sam thanks for the notes", HandsFree.afterPause(plain, conversing = true, addressed = toAgent))
        val asked = HandsFree.PartEnd.Carry("Hey Carl, what's on tomorrow")
        assertEquals("Hey Carl, what's on tomorrow", HandsFree.afterPause(asked, conversing = false, addressed = toAgent))
        assertEquals("Done.", HandsFree.afterPause(HandsFree.PartEnd.Send("Done."), conversing = false, addressed = toAgent))
    }

    @Test
    fun aReplysFirstSecondIsNeverHeardOver() {
        val settle = ReplySettle()
        assertFalse(settle.push(false, 320))
        var chunks = 0
        while (!settle.push(true, 320)) chunks++
        assertTrue(chunks * 320 >= HandsFree.ECHO_SETTLE_SAMPLES)
        // The next reply starts again.
        assertFalse(settle.push(false, 320))
        assertFalse(settle.push(true, 320))
    }
}
