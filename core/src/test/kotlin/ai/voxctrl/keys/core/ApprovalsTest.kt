package ai.voxctrl.keys.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.OffsetDateTime

/**
 * Signed approvals, against the same signed lists as the desktop's
 * `voxagent-client` tests (its tests/data/README.md says how they were made).
 */
class ApprovalsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun resource(name: String): String =
        ApprovalsTest::class.java.getResourceAsStream("/approvals/$name.txt")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    private val keys = resource("keys").trim().lines()
    private val list = resource("list") // serial 2
    private val newer = resource("security-key") // serial 3

    private fun ms(time: String) = OffsetDateTime.parse(time).toEpochSecond() * 1000

    /** While the test lists are good. */
    private var now = ms("2026-12-15T00:00:00Z")

    private fun approvals(name: String = "kept.txt", keys: List<String> = this.keys) =
        Approvals(File(folder.root, name), keys) { now }

    private fun build(c: Char) = Tdx.Measurement(
        "$c", "a".repeat(96), "b".repeat(96), "c".repeat(96), "d".repeat(96), composeHash = "$c".repeat(64),
    )

    private fun refused(text: String, why: String, keys: List<String> = this.keys) {
        try {
            Approvals.read(text, keys)
        } catch (e: TdxException) {
            assertTrue("${e.message} (wanted: $why)", why in e.message!!)
            return
        }
        fail("accepted (wanted: $why)")
    }

    @Test
    fun listsSignedByAKnownKeyAreRead() {
        val a = Approvals.read(list, keys)
        assertEquals(2L to listOf("two"), a.serial to a.builds.map { it.name })
        assertEquals("2".repeat(64), a.builds.single().composeHash)
        val b = Approvals.read(newer, keys)
        assertEquals(3L to listOf("two", "three"), b.serial to b.builds.map { it.name })
    }

    @Test
    fun anythingElseIsRefused() {
        refused(list.replace("\"serial\": 2", "\"serial\": 9"), "match")
        refused(" $list", "match")
        refused("{}", "no signature")
        refused(list.dropLast(40), "could not be read")
        refused(resource("stranger-list"), "does not know")
        refused(resource("other-namespace"), "something else")
        refused(resource("untouched"), "without touching")
        refused(resource("too-long"), "within 120 days")
        refused(resource("no-compose-hash"), "incomplete")
        refused(list, "does not know", emptyList())
        val begin = "-----BEGIN SSH SIGNATURE-----"
        refused(list.substringBefore(begin) + begin + newer.substringAfter(begin), "match")
    }

    @Test
    fun aListApprovesUntilItExpiresAndWithdrawsForGood() {
        val builtIn = listOf(build('0'), build('1'))
        fun names(a: Approvals) = a.apply(builtIn).map { it.name }
        val a = approvals()
        assertEquals(listOf("0", "1"), names(a))
        assertTrue(a.refresh(false) { list })
        assertEquals(listOf("0", "two"), names(a))
        // Kept over a restart; not by an app that no longer has the key.
        assertEquals(listOf("0", "two"), names(approvals()))
        assertEquals(listOf("0", "1"), names(approvals(keys = emptyList())))
        now = ms("2027-06-01T00:00:00Z")
        assertEquals(listOf("0"), names(a))
    }

    @Test
    fun anOlderListNeverReplacesANewerOne() {
        fun keep(a: Approvals, text: String) = a.refresh(true) { text }.also { now += 60_000 }
        val a = approvals()
        assertTrue(keep(a, newer))
        assertFalse(keep(a, newer))
        assertFalse(keep(a, list))
        assertFalse(keep(a, "garbage"))
        assertEquals(3L, a.kept()!!.serial)
        // Issued in the future: not kept.
        now = ms("2026-11-01T00:00:00Z")
        val b = approvals("other.txt")
        assertFalse(keep(b, list))
        assertNull(b.kept())
    }

    @Test
    fun theListIsAskedForWhenDue() {
        var asked = 0
        var answer: String? = null
        val fetch = { asked++; answer }
        val a = approvals()
        a.refresh(false, fetch)
        assertEquals(1, asked)
        // No answer: again after an hour, or after half a minute for an unknown build.
        a.refresh(false, fetch)
        a.refresh(true, fetch)
        assertEquals(1, asked)
        now += 31_000
        a.refresh(false, fetch)
        assertEquals(1, asked)
        answer = list
        assertTrue(a.refresh(true, fetch))
        assertEquals(2, asked)
        // Kept: again after 12 hours. The same list counts as fresh.
        now += 11 * 3_600_000L
        a.refresh(false, fetch)
        assertEquals(2, asked)
        now += 2 * 3_600_000L
        assertFalse(a.refresh(false, fetch))
        a.refresh(false, fetch)
        now += 2 * 3_600_000L
        a.refresh(false, fetch)
        assertEquals(3, asked)
        // An app without keys asks nothing.
        approvals("none.txt", emptyList()).refresh(true) { fail("asked"); null }
    }

    @Test
    fun aFailedQuoteIsCheckedAgainWithANewerList() {
        val tdx = TdxTest()
        val m = tdx.sampleImage().copy(composeHash = "1".repeat(64))
        fun check(a: Approvals, fetch: () -> String?): String = try {
            Tdx.check(Tdx.Policy(listOf(m)), a, fetch, tdx.quote, null, ByteArray(32), tdx.collateral(), tdx.now)
            fail("accepted")
            ""
        } catch (e: TdxException) {
            e.message!!
        }
        // The image is known, so without a list the check goes on to its app.
        assertTrue("which app" in check(approvals()) { null })
        // A fresh file with nothing usable in it: only the failure asks for the list, which withdraws the build.
        File(folder.root, "stale.txt").apply { writeText("{}"); setLastModified(now) }
        var asked = 0
        assertTrue("published list" in check(approvals("stale.txt")) { asked++; list })
        assertEquals(1, asked)
    }

    @Test
    fun thePublishedKeysAreWellFormed() {
        for (line in Approvals.publishedKeys()) {
            val (kind, blob) = line.split(' ')
            assertTrue(line, kind == "ssh-ed25519" || kind == "sk-ssh-ed25519@openssh.com")
            assertTrue(line, java.util.Base64.getDecoder().decode(blob).size > 50)
        }
    }
}
