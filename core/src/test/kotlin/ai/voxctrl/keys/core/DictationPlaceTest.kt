package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationPlaceTest {
    private val pin = "ab".repeat(32)

    @Test
    fun thePhoneWinsWhenChosenAndAble() {
        assertEquals(DictationPlace.PHONE, DictationPlace.of(onDevice = true, canRunHere = true, accountSpeech = true))
        assertEquals(DictationPlace.SERVICE, DictationPlace.of(onDevice = true, canRunHere = false, accountSpeech = true))
        assertEquals(DictationPlace.SERVICE, DictationPlace.of(onDevice = false, canRunHere = true, accountSpeech = true))
        assertEquals(DictationPlace.SERVER, DictationPlace.of(onDevice = false, canRunHere = true, accountSpeech = false))
        assertEquals(DictationPlace.SERVER, DictationPlace.of(onDevice = true, canRunHere = false, accountSpeech = false))
    }

    @Test
    fun readyWithoutAServerOnceTheModelIsHere() {
        assertTrue(DictationPlace.ready(DictationPlace.PHONE, modelReady = true, serverOk = false))
        assertFalse(DictationPlace.ready(DictationPlace.PHONE, modelReady = false, serverOk = false))
        assertTrue(DictationPlace.ready(DictationPlace.PHONE, modelReady = false, serverOk = true))
        // A downloaded model does nothing for dictation that goes to a server.
        assertFalse(DictationPlace.ready(DictationPlace.SERVER, modelReady = true, serverOk = false))
        assertTrue(DictationPlace.ready(DictationPlace.SERVICE, modelReady = false, serverOk = true))
    }

    @Test
    fun aCodeForAnotherAddressLeavesTheChoice() {
        val code = PairingCode("192.168.1.50", 9000, "vx_k", pin)
        assertEquals(listOf("https://192.168.1.50:9000/v1"), ServerBox.addresses(code, ""))
        assertEquals(listOf("https://192.168.1.50:9000/v1"), ServerBox.addresses(code, "http://192.168.1.50:8787/v1"))
        assertEquals(
            listOf("https://box.tail1.ts.net:9000/v1", "https://192.168.1.50:9000/v1"),
            ServerBox.addresses(code, "http://box.tail1.ts.net:8787/v1"),
        )
        val noHost = PairingCode(null, 9000, null, null)
        assertEquals(listOf("http://box:9000/v1"), ServerBox.addresses(noHost, "box"))
    }

    @Test(expected = PairingException::class)
    fun aCodeWithNoAddressNeedsOne() {
        ServerBox.addresses(PairingCode(null, 9000, null, null), "")
    }

    @Test
    fun aPairedServersNewNameKeepsItsPort() {
        val saved = "https://192.168.1.50:9000/v1"
        assertEquals("https://box:9000/v1", ServerBox.address("box", saved, paired = true))
        assertEquals("https://box:1234/v1", ServerBox.address("box:1234", saved, paired = true))
        assertEquals("https://box:8787/v1", ServerBox.address("box", "", paired = true))
        assertEquals("http://box:8787/v1", ServerBox.address("box", saved, paired = false))
        assertEquals(saved, ServerBox.address(saved, saved, paired = true))
        assertEquals("", ServerBox.address(" ", saved, paired = true))
    }
}
