package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The TDX check against Intel's sample quote and its collateral (from
 * dcap-qvl, as the desktop's `voxagent-client` tests use them) and dstack's
 * sample event log. tests/resources/tdx/README.md says where they come from.
 */
class TdxTest {
    private fun resource(name: String): ByteArray =
        TdxTest::class.java.getResourceAsStream("/tdx/$name")!!.use { it.readBytes() }

    internal val quote = resource("tdx_quote")

    internal fun collateral(): Tdx.Collateral {
        val c = Json.parseObject(resource("tdx_quote_collateral.json").toString(Charsets.UTF_8))!!
        fun s(k: String) = c[k] as String
        fun b(k: String) = Tdx.unhex(s(k))!!
        return Tdx.Collateral(
            pckCrlIssuerChain = s("pck_crl_issuer_chain"),
            rootCaCrl = b("root_ca_crl"),
            pckCrl = b("pck_crl"),
            tcbInfoIssuerChain = s("tcb_info_issuer_chain"),
            tcbInfo = s("tcb_info"),
            tcbInfoSignature = b("tcb_info_signature"),
            qeIdentityIssuerChain = s("qe_identity_issuer_chain"),
            qeIdentity = s("qe_identity"),
            qeIdentitySignature = b("qe_identity_signature"),
        )
    }

    /** Just after the QE identity was issued: inside every piece's validity. */
    internal val now = java.time.OffsetDateTime.parse("2025-06-19T10:33:27Z").toEpochSecond()

    /** The sample quote's own image. */
    internal fun sampleImage(): Tdx.Measurement {
        val td = Tdx.verify(quote, collateral(), now).report
        return Tdx.Measurement("sample", Tdx.hex(td.mrtd), Tdx.hex(td.rtmr0), Tdx.hex(td.rtmr1), Tdx.hex(td.rtmr2))
    }

    private fun refused(block: () -> Unit): String {
        try {
            block()
        } catch (e: TdxException) {
            return e.message ?: ""
        }
        fail("accepted")
        return ""
    }

    @Test
    fun intelsSampleQuoteVerifiesAsDcapQvlSays() {
        val v = Tdx.verify(quote, collateral(), now)
        // dcap-qvl 0.7.1 gives UpToDate with no advisories for this quote at this time.
        assertEquals("UpToDate", v.status)
        assertEquals(emptyList<String>(), v.advisoryIds)
        val req = Tdx.collateralRequest(quote)
        assertEquals(6 * 2, req.fmspc.length)
        assertTrue(req.ca == "platform" || req.ca == "processor")
    }

    @Test
    fun aTamperedQuoteOrStaleCollateralIsRefused() {
        val bad = quote.copyOf().also { it[48 + 520] = (it[48 + 520].toInt() xor 1).toByte() }
        assertTrue(refused { Tdx.verify(bad, collateral(), now) }.contains("quote signature"))
        val later = java.time.OffsetDateTime.parse("2030-01-01T00:00:00Z").toEpochSecond()
        refused { Tdx.verify(quote, collateral(), later) }
        val c = collateral()
        val forged = Tdx.Collateral(
            c.pckCrlIssuerChain, c.rootCaCrl, c.pckCrl, c.tcbInfoIssuerChain,
            c.tcbInfo.replace("\"UpToDate\"", "\"OutOfDate\""), c.tcbInfoSignature,
            c.qeIdentityIssuerChain, c.qeIdentity, c.qeIdentitySignature,
        )
        assertTrue(refused { Tdx.verify(quote, forged, now) }.contains("TCB info"))
    }

    @Test
    fun theQuoteMustMatchThePublishedListAndTheSession() {
        val td = Tdx.verify(quote, collateral(), now).report
        val m = sampleImage()
        val session = td.reportData.copyOfRange(0, 32)
        val policy = Tdx.Policy(listOf(m), setOf("UpToDate"))
        if (td.reportData.copyOfRange(32, 64).all { it.toInt() == 0 }) {
            Tdx.check(policy, quote, null, session, collateral(), now)
        } else {
            // The sample's report data uses all 64 bytes, so it never binds a voxagent session.
            assertTrue(refused { Tdx.check(policy, quote, null, session, collateral(), now) }.contains("bind"))
        }
        assertTrue(refused { Tdx.check(Tdx.Policy(emptyList()), quote, null, session, collateral(), now) }.contains("published list"))
        assertTrue(
            refused { Tdx.check(Tdx.Policy(listOf(m.copy(rtmr1 = "00".repeat(48)))), quote, null, session, collateral(), now) }
                .contains("published list"),
        )
        val pinned = m.copy(composeHash = "11".repeat(32))
        assertTrue(refused { Tdx.check(Tdx.Policy(listOf(pinned)), quote, null, session, collateral(), now) }.contains("which app"))
        assertTrue(refused { Tdx.checkReport(policy, td, null, ByteArray(32)) }.contains("bind"))
    }

    private fun dstack(): Pair<String, ByteArray> {
        val v = Json.parseObject(resource("dstack_quote_report.json").toString(Charsets.UTF_8))!!
        val q = Tdx.unhex(v["quote"] as String)!!
        return (v["event_log"] as String) to q.copyOfRange(48 + 472, 48 + 520)
    }

    @Test
    fun dstacksEventLogReplaysToRtmr3AndNamesTheComposeHash() {
        val (log, rtmr3) = dstack()
        assertEquals("3763bc34552cf3a27ff71ad5f7a90471562a1a2df552dfc1998cba2d60da27e7", Tdx.replayRtmr3(log, rtmr3))
        val forged = log.replace("3763bc34552cf3a27ff71ad5f7a90471562a1a2df552dfc1998cba2d60da27e7", "00".repeat(32))
        assertTrue(forged != log)
        assertTrue(refused { Tdx.replayRtmr3(forged, rtmr3) }.contains("RTMR3"))
        refused { Tdx.replayRtmr3("not json", rtmr3) }
    }

    @Test
    fun v2EventsHashDstacksCanonicalJson() {
        // The exact strings from dstack's own tests (cc-eventlog runtime_events.rs).
        assertEquals(
            "{\"name\":\"compose-hash\",\"payload\":\"abcd\",\"type\":134217729}",
            Tdx.canonicalV2("compose-hash", byteArrayOf(0xab.toByte(), 0xcd.toByte())),
        )
        assertEquals(
            "{\"name\":\"event\\\"with\\\\special\\nchars\",\"payload\":\"ff\",\"type\":134217729}",
            Tdx.canonicalV2("event\"with\\special\nchars", byteArrayOf(0xff.toByte())),
        )
    }

    @Test
    fun signedJsonIsKeptAsServed() {
        val text = "{ \"signature\": \"ab\", \"tcbInfo\" : {\"id\":\"TDX\", \"x\":[1,{\"y\":\"}\"}]} }"
        assertEquals("{\"id\":\"TDX\", \"x\":[1,{\"y\":\"}\"}]}", Tdx.rawField(text, "tcbInfo"))
        assertEquals("\"ab\"", Tdx.rawField(text, "signature"))
        assertEquals(null, Tdx.rawField(text, "id"))
    }

    @Test
    fun thePublishedListParses() {
        val raw = Json.parseObject(
            Tdx::class.java.getResourceAsStream("/voxagent/measurements.json")!!
                .use { it.readBytes().toString(Charsets.UTF_8) },
        )!!["tdx"] as List<*>
        val list = Tdx.published()
        // An entry that fails to parse would be dropped quietly.
        assertEquals(raw.size, list.size)
        val hex = Regex("[0-9a-f]+")
        for (m in list) {
            for (v in listOf(m.mrtd, m.rtmr0, m.rtmr1, m.rtmr2) + listOfNotNull(m.rtmr3)) {
                assertTrue(m.name, v.length == 96 && hex.matches(v))
            }
            m.composeHash?.let { assertTrue(m.name, it.length == 64 && hex.matches(it)) }
        }
    }
}
