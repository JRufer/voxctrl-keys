package ai.voxctrl.keys.core

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509CRL
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.Date

/** Why a TDX quote is not trusted, in words for the person. */
class TdxException(message: String) : Exception(message)

/**
 * Checking an Intel TDX quote from a Vox AI (voxagent) server, as the desktop
 * app's `voxagent_client::tdx` does (docs/protocol.md "Hardware attestation").
 * A quote is trusted when all of these hold:
 *
 * 1. Intel's signature chain verifies to Intel's root certificate (pinned
 *    here), with CRLs, TCB info and QE identity from Intel's PCS
 *    ([Collateral]). The rules follow Intel's quote verification library as
 *    dcap-qvl implements it.
 * 2. The platform's TCB status is one the policy accepts (only `UpToDate` by
 *    default).
 * 3. The TD is not a debug TD.
 * 4. MRTD and RTMR0-2 (and RTMR3 when the entry names it) match one of the
 *    published images: the list in this app ([published]) or a signed
 *    approval ([Approvals]), never one the server hands out.
 * 5. On dstack, when that entry names a compose hash: the event log the
 *    server sends replays to the quote's RTMR3 (each digest recomputed from
 *    the event's name and payload), and the `compose-hash` event logged before
 *    `system-ready` is the published one.
 * 6. Its report data is this session's: SHA-256(nonce ‖ enclave key ‖ build
 *    id), so the key the phone releases its keys to was made inside that TD.
 */
object Tdx {
    /** One published image: hex of its registers (96 hex characters each). */
    data class Measurement(
        val name: String,
        val mrtd: String,
        val rtmr0: String,
        val rtmr1: String,
        val rtmr2: String,
        /** RTMR3; null = any. */
        val rtmr3: String? = null,
        /** On dstack: SHA-256 of the app's compose document (64 hex characters); null = any. */
        val composeHash: String? = null,
    )

    /** How to judge a quote. */
    class Policy(
        val measurements: List<Measurement> = published(),
        val acceptedTcb: Set<String> = setOf("UpToDate"),
    )

    /**
     * What Intel publishes to check a quote against, as fetched from its PCS.
     * [tcbInfo] and [qeIdentity] are the exact text Intel signed.
     */
    class Collateral(
        val pckCrlIssuerChain: String,
        val rootCaCrl: ByteArray,
        val pckCrl: ByteArray,
        val tcbInfoIssuerChain: String,
        val tcbInfo: String,
        val tcbInfoSignature: ByteArray,
        val qeIdentityIssuerChain: String,
        val qeIdentity: String,
        val qeIdentitySignature: ByteArray,
    ) {
        /** The earliest time any part of it runs out (Unix seconds): how long a cached copy is good for. */
        fun expiresAt(): Long {
            val dates = listOfNotNull(
                (Json.parseObject(tcbInfo)?.get("nextUpdate") as? String)?.let(::seconds),
                (Json.parseObject(qeIdentity)?.get("nextUpdate") as? String)?.let(::seconds),
                runCatching { crl(rootCaCrl).nextUpdate?.time?.div(1000) }.getOrNull(),
                runCatching { crl(pckCrl).nextUpdate?.time?.div(1000) }.getOrNull(),
            )
            return dates.minOrNull() ?: 0
        }
    }

    /** The parts of a TD report this app looks at. */
    class Report internal constructor(body: ByteArray) {
        val teeTcbSvn: ByteArray = body.copyOfRange(0, 16)
        val mrSignerSeam: ByteArray = body.copyOfRange(64, 112)
        val seamAttributes: ByteArray = body.copyOfRange(112, 120)
        val tdAttributes: ByteArray = body.copyOfRange(120, 128)
        val mrtd: ByteArray = body.copyOfRange(136, 184)
        val rtmr0: ByteArray = body.copyOfRange(328, 376)
        val rtmr1: ByteArray = body.copyOfRange(376, 424)
        val rtmr2: ByteArray = body.copyOfRange(424, 472)
        val rtmr3: ByteArray = body.copyOfRange(472, 520)
        val reportData: ByteArray = body.copyOfRange(520, 584)
    }

    /** A quote whose signatures checked out: its report and the platform's TCB status. */
    class Verified(val report: Report, val status: String, val advisoryIds: List<String>)

    /** Where its collateral comes from: the platform's FMSPC (upper-case hex) and PCK CA (`platform` or `processor`). */
    class CollateralRequest(val fmspc: String, val ca: String)

    /** Intel's Provisioning Certification Service. */
    const val INTEL_PCS = "https://api.trustedservices.intel.com"

    /** The revocation list of Intel's SGX/TDX root CA. */
    const val INTEL_ROOT_CRL = "https://certificates.trustedservices.intel.com/IntelSGXRootCA.der"

    /** dstack's runtime event type: the events extended into RTMR3. */
    private const val DSTACK_RUNTIME_EVENT = 0x08000001L

    /** The measurements published with this app (`measurements.json`, as in the `voxagent-client` crate). */
    fun published(): List<Measurement> {
        val text = Tdx::class.java.getResourceAsStream("/voxagent/measurements.json")
            ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return emptyList()
        val list = Json.parseObject(text)?.get("tdx") as? List<*> ?: return emptyList()
        return list.mapNotNull { item ->
            val m = item as? Map<*, *> ?: return@mapNotNull null
            Measurement(
                name = m["name"] as? String ?: return@mapNotNull null,
                mrtd = m["mrtd"] as? String ?: return@mapNotNull null,
                rtmr0 = m["rtmr0"] as? String ?: return@mapNotNull null,
                rtmr1 = m["rtmr1"] as? String ?: return@mapNotNull null,
                rtmr2 = m["rtmr2"] as? String ?: return@mapNotNull null,
                rtmr3 = m["rtmr3"] as? String,
                composeHash = m["compose_hash"] as? String,
            )
        }
    }

    /**
     * Checks [raw] (a TDX quote) against [policy] and this session's
     * [reportData] (32 bytes), with [collateral] for it, at [nowSecs].
     */
    fun check(
        policy: Policy,
        raw: ByteArray,
        eventLog: String?,
        reportData: ByteArray,
        collateral: Collateral,
        nowSecs: Long,
    ) {
        val verified = verify(raw, collateral, nowSecs)
        if (verified.status !in policy.acceptedTcb) {
            throw TdxException("the server's platform is not up to date (TCB status ${verified.status})")
        }
        checkReport(policy, verified.report, eventLog, reportData)
    }

    /**
     * [check], also trusting what [approvals] approves and refusing what it
     * withdraws. [fetch] gets the published list; it is asked when the kept
     * one is old, and when the quote fails, which is then checked again if
     * that brought a newer list.
     */
    fun check(
        policy: Policy,
        approvals: Approvals,
        fetch: () -> String?,
        raw: ByteArray,
        eventLog: String?,
        reportData: ByteArray,
        collateral: Collateral,
        nowSecs: Long,
    ) {
        fun judge() = check(
            Policy(approvals.apply(policy.measurements), policy.acceptedTcb), raw, eventLog, reportData, collateral, nowSecs,
        )
        approvals.refresh(unknown = false, fetch)
        try {
            judge()
        } catch (e: TdxException) {
            if (!approvals.refresh(unknown = true, fetch)) throw e
            judge()
        }
    }

    /** Steps 4 to 6 on a verified report. */
    internal fun checkReport(policy: Policy, td: Report, eventLog: String?, reportData: ByteArray) {
        fun same(want: String, got: ByteArray) = want.trim().equals(hex(got), ignoreCase = true)
        val images = policy.measurements.filter { m ->
            same(m.mrtd, td.mrtd) && same(m.rtmr0, td.rtmr0) && same(m.rtmr1, td.rtmr1) &&
                same(m.rtmr2, td.rtmr2) && (m.rtmr3 == null || same(m.rtmr3, td.rtmr3))
        }
        if (images.isEmpty()) {
            throw TdxException("it runs an image that is not on the published list (MRTD ${hex(td.mrtd).take(16)}…)")
        }
        val compose = eventLog?.let { replayRtmr3(it, td.rtmr3) }
        val appKnown = images.any { m ->
            m.composeHash == null || (compose != null && compose.equals(m.composeHash.trim(), ignoreCase = true))
        }
        if (!appKnown) {
            throw TdxException(
                if (compose != null) {
                    "it runs an app that is not on the published list (compose hash ${compose.take(16)}…)"
                } else {
                    "it did not prove which app it runs (no dstack event log)"
                },
            )
        }
        if (reportData.size != 32 || !MessageDigest.isEqual(td.reportData, reportData + ByteArray(32))) {
            throw TdxException("the quote does not bind this session")
        }
    }

    /**
     * Replays the runtime events of a dstack event log (a JSON array) and
     * checks they give [rtmr3]. Each digest is recomputed from the event's
     * name and payload, never taken from the log. Returns the compose hash
     * (hex) dstack logged before `system-ready`, if any.
     */
    fun replayRtmr3(eventLog: String, rtmr3: ByteArray): String? {
        val events = runCatching { Json.parse(eventLog) }.getOrNull() as? List<*>
            ?: throw TdxException("the server's event log could not be read")
        var mr = ByteArray(48)
        var compose: String? = null
        var ready = false
        for (item in events) {
            val e = item as? Map<*, *> ?: throw TdxException("the server's event log could not be read")
            val type = (e["event_type"] as? Double)?.toLong()
            if (type != DSTACK_RUNTIME_EVENT) continue
            if ((e["imr"] as? Double)?.toLong() != 3L) {
                throw TdxException("the server's event log has a runtime event outside RTMR3")
            }
            val name = e["event"] as? String ?: ""
            val payload = unhex(e["event_payload"] as? String ?: "")
                ?: throw TdxException("the server's event log has a malformed payload")
            val digest = when (val version = (e["version"] as? Double)?.toLong() ?: 1L) {
                1L -> {
                    if (':' in name) throw TdxException("the server's event log has an ambiguous event name")
                    val d = MessageDigest.getInstance("SHA-384")
                    d.update(le32(DSTACK_RUNTIME_EVENT))
                    d.update(':'.code.toByte())
                    d.update(name.toByteArray(Charsets.UTF_8))
                    d.update(':'.code.toByte())
                    d.update(payload)
                    d.digest()
                }
                2L -> MessageDigest.getInstance("SHA-384").digest(canonicalV2(name, payload).toByteArray(Charsets.UTF_8))
                else -> throw TdxException("the server's event log has unknown version $version")
            }
            mr = MessageDigest.getInstance("SHA-384").digest(mr + digest)
            if (!ready) {
                when (name) {
                    "compose-hash" -> if (compose == null) compose = hex(payload)
                    "system-ready" -> ready = true
                }
            }
        }
        if (!MessageDigest.isEqual(mr, rtmr3)) {
            throw TdxException("the server's event log does not match its quote (RTMR3)")
        }
        return compose
    }

    /** The V2 digest input: RFC 8785 canonical JSON (keys sorted, JSON string escaping). */
    internal fun canonicalV2(name: String, payload: ByteArray): String =
        "{\"name\":${jcsString(name)},\"payload\":\"${hex(payload)}\",\"type\":$DSTACK_RUNTIME_EVENT}"

    private fun jcsString(text: String): String {
        val out = StringBuilder("\"")
        for (c in text) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        return out.append('"').toString()
    }

    // --- Quote verification ---------------------------------------------------------------

    private val INTEL_QE_VENDOR_ID = unhex("939a7233f79c4ca9940a0db3957f0607")!!
    private const val HEADER_LEN = 48
    private const val TD10_BODY_LEN = 584
    private const val SIGNED_LEN = HEADER_LEN + TD10_BODY_LEN
    private const val QE_REPORT_LEN = 384

    private val TCB_INFO_STATUSES = setOf(
        "UpToDate", "OutOfDate", "ConfigurationNeeded", "Revoked", "OutOfDateConfigurationNeeded",
        "SWHardeningNeeded", "ConfigurationAndSWHardeningNeeded",
    )
    private val TDX_MODULE_STATUSES = setOf("UpToDate", "OutOfDate", "Revoked")
    private val QE_IDENTITY_STATUSES = setOf(
        "UpToDate", "OutOfDate", "ConfigurationNeeded", "Revoked", "OutOfDateConfigurationNeeded",
    )

    /** Intel's SGX/TDX root CA certificate (Intel SGX Root CA), the only trust anchor. */
    private val INTEL_ROOT_CA: X509Certificate by lazy {
        certificates(Base64.getDecoder().decode(INTEL_ROOT_CA_DER)).single()
    }

    private class Parsed(
        val signed: ByteArray,
        val report: Report,
        val signature: ByteArray,
        val attestationKey: ByteArray,
        val qeReport: ByteArray,
        val qeReportSignature: ByteArray,
        val qeAuthData: ByteArray,
        val pckChain: List<X509Certificate>,
    )

    private class Reader(val b: ByteArray, var at: Int = 0) {
        fun take(n: Int): ByteArray {
            if (n < 0 || b.size - at < n) throw TdxException("the quote is cut short")
            return b.copyOfRange(at, at + n).also { at += n }
        }
        fun u16(): Int = take(2).let { (it[0].toInt() and 0xff) or ((it[1].toInt() and 0xff) shl 8) }
        fun u32(): Long = take(4).let { le -> (0..3).fold(0L) { acc, i -> acc or ((le[i].toLong() and 0xff) shl (8 * i)) } }
    }

    private fun parse(raw: ByteArray): Parsed {
        val r = Reader(raw)
        val header = r.take(HEADER_LEN)
        val h = Reader(header)
        val version = h.u16()
        val keyType = h.u16()
        val teeType = h.u32()
        if (version != 4) throw TdxException("unsupported quote version $version")
        if (teeType != 0x81L) throw TdxException("not a TDX quote")
        if (keyType != 2) throw TdxException("unsupported attestation key type")
        if (!header.copyOfRange(12, 28).contentEquals(INTEL_QE_VENDOR_ID)) throw TdxException("unknown quoting enclave vendor")
        val body = r.take(TD10_BODY_LEN)
        val authLen = r.u32()
        if (authLen > raw.size - r.at) throw TdxException("the quote is cut short")
        val signature = r.take(64)
        val key = r.take(64)
        if (r.u16() != 6) throw TdxException("unsupported quote certification data")
        val inner = Reader(r.take(r.u32().toInt()))
        val qeReport = inner.take(QE_REPORT_LEN)
        val qeSignature = inner.take(64)
        val qeAuth = inner.take(inner.u16())
        if (inner.u16() != 5) throw TdxException("the quote does not carry its PCK certificate chain")
        val pem = inner.take(inner.u32().toInt())
        return Parsed(
            signed = raw.copyOfRange(0, SIGNED_LEN),
            report = Report(body),
            signature = signature,
            attestationKey = key,
            qeReport = qeReport,
            qeReportSignature = qeSignature,
            qeAuthData = qeAuth,
            pckChain = certificates(pem),
        )
    }

    /** The FMSPC and PCK CA of [raw]'s platform, to fetch its collateral. */
    fun collateralRequest(raw: ByteArray): CollateralRequest {
        val leaf = parse(raw).pckChain.firstOrNull() ?: throw TdxException("the quote has no PCK certificate")
        val ext = PckExtension.of(leaf)
        val issuer = leaf.issuerX500Principal.name
        val ca = when {
            "Platform" in issuer -> "platform"
            "Processor" in issuer -> "processor"
            else -> throw TdxException("unknown PCK certificate issuer")
        }
        return CollateralRequest(hex(ext.fmspc).uppercase(), ca)
    }

    /**
     * Intel's signatures on [raw], with [collateral], at [nowSecs]: the
     * report and the platform's TCB status. Refuses a revoked platform and a
     * debug TD whatever the policy.
     */
    fun verify(raw: ByteArray, collateral: Collateral, nowSecs: Long): Verified {
        val q = parse(raw)
        val now = Date(nowSecs * 1000)
        val rootCrl = crl(collateral.rootCaCrl)
        if (!verifies(rootCrl, INTEL_ROOT_CA.publicKey)) throw TdxException("Intel's root CRL is not signed by Intel's root")
        val crls = listOf(rootCrl, crl(collateral.pckCrl))
        if (rootCrl.isRevoked(INTEL_ROOT_CA)) throw TdxException("Intel's root certificate is revoked")

        // 1. TCB info: signed by a certificate Intel's root issued directly.
        val tcbChain = certificates(collateral.tcbInfoIssuerChain.toByteArray())
        val tcbPath = verifyChain(tcbChain, crls, now)
        if (tcbPath.size != 1) throw TdxException("the TCB info signer is not issued by Intel's root")
        if (!verifiesRaw(tcbChain[0].publicKey, collateral.tcbInfo.toByteArray(Charsets.UTF_8), collateral.tcbInfoSignature)) {
            throw TdxException("Intel's signature on the TCB info did not verify")
        }
        val tcbInfo = Json.parseObject(collateral.tcbInfo) ?: throw TdxException("the TCB info could not be read")
        window(tcbInfo, nowSecs, "TCB info")

        // 2. QE identity.
        val qeChain = certificates(collateral.qeIdentityIssuerChain.toByteArray())
        if (!sameChain(qeChain, tcbChain)) {
            val path = verifyChain(qeChain, crls, now)
            if (path.size != 1) throw TdxException("the QE identity signer is not issued by Intel's root")
        }
        if (!verifiesRaw(qeChain[0].publicKey, collateral.qeIdentity.toByteArray(Charsets.UTF_8), collateral.qeIdentitySignature)) {
            throw TdxException("Intel's signature on the QE identity did not verify")
        }
        val qeIdentity = Json.parseObject(collateral.qeIdentity) ?: throw TdxException("the QE identity could not be read")
        window(qeIdentity, nowSecs, "QE identity")
        val qeVersion = (qeIdentity["version"] as? Double)?.toInt()
        if (qeIdentity["id"] != "TD_QE" || qeVersion !in setOf(2, 3)) throw TdxException("unsupported QE identity")

        // 3. PCK chain, and the platform's values from its leaf.
        verifyChain(q.pckChain, crls, now)
        val pck = q.pckChain[0]
        val ext = PckExtension.of(pck)

        // 4. The QE report is signed by the PCK key.
        if (!verifiesRaw(pck.publicKey, q.qeReport, q.qeReportSignature)) throw TdxException("the QE report signature did not verify")
        // 5. The QE report vouches for the attestation key.
        if (q.qeAuthData.size != 32) throw TdxException("unexpected QE authentication data")
        val qeHash = MessageDigest.getInstance("SHA-256").digest(q.attestationKey + q.qeAuthData)
        if (!MessageDigest.isEqual(qeHash, q.qeReport.copyOfRange(320, 352))) throw TdxException("the QE report does not vouch for the quote's key")
        // 6. The QE is Intel's TD quoting enclave, at a known level.
        val qeLevel = qeTcbLevel(q.qeReport, qeIdentity)
        // 7. The attestation key signed the header and TD report.
        if (!verifiesRaw(ecKey(q.attestationKey), q.signed, q.signature)) throw TdxException("the quote signature did not verify")

        // 8. The platform's TCB level.
        val fmspc = unhex(tcbInfo["fmspc"] as? String ?: "") ?: throw TdxException("the TCB info has no FMSPC")
        if (!fmspc.contentEquals(ext.fmspc)) throw TdxException("the TCB info is for another platform")
        if (((tcbInfo["version"] as? Double)?.toInt() ?: 0) < 3 || tcbInfo["id"] != "TDX") {
            throw TdxException("the TCB info is not for TDX")
        }
        val (platformStatus, platformAdvisories) = tdxTcbLevel(tcbInfo, ext, q.report.teeTcbSvn)
        verifyModuleIdentity(tcbInfo, q.report)

        // 9, 10. Converge the platform's and the QE's statuses.
        val status = converge(platformStatus, qeLevel.first)
        val advisories = (platformAdvisories + qeLevel.second).distinct()
        if (status == "Revoked") throw TdxException("the server's platform is revoked")
        validateTdAttributes(q.report.tdAttributes)
        return Verified(q.report, status, advisories)
    }

    private fun window(doc: Map<String, Any?>, nowSecs: Long, what: String) {
        val issue = (doc["issueDate"] as? String)?.let(::seconds) ?: throw TdxException("the $what has no issue date")
        val next = (doc["nextUpdate"] as? String)?.let(::seconds) ?: throw TdxException("the $what has no next update")
        if (nowSecs < issue) throw TdxException("the $what is dated in the future")
        if (nowSecs > next) throw TdxException("the $what has expired")
    }

    /**
     * Verifies [chain] (leaf first; the root may or may not be included) to
     * Intel's root, with revocation checked at every step and a CRL required
     * for each certificate. Returns the path below the root, leaf first.
     */
    private fun verifyChain(chain: List<X509Certificate>, crls: List<X509CRL>, now: Date): List<X509Certificate> {
        if (chain.isEmpty()) throw TdxException("a certificate chain is empty")
        val root = INTEL_ROOT_CA
        val pool = chain.drop(1).filterNot { it.encoded.contentEquals(root.encoded) }
        if (pool.size > 4) throw TdxException("a certificate chain is too long")
        val path = mutableListOf(chain[0])
        while (true) {
            val current = path.last()
            if (current.issuerX500Principal == root.subjectX500Principal && verifies(current, root.publicKey)) break
            val issuer = pool.firstOrNull {
                it.subjectX500Principal == current.issuerX500Principal && it.basicConstraints >= 0 &&
                    it !in path && verifies(current, it.publicKey)
            } ?: throw TdxException("a certificate does not chain to Intel's root")
            path.add(issuer)
            if (path.size > 5) throw TdxException("a certificate chain is too long")
        }
        try {
            root.checkValidity(now)
            path.forEach { it.checkValidity(now) }
        } catch (_: Exception) {
            throw TdxException("a certificate in Intel's chain is expired or not yet valid")
        }
        for ((i, cert) in path.withIndex()) {
            val issuerKey = (path.getOrNull(i + 1) ?: root).publicKey
            val list = crls.firstOrNull { it.issuerX500Principal == cert.issuerX500Principal && verifies(it, issuerKey) }
                ?: throw TdxException("no revocation list for a certificate in Intel's chain")
            val next = list.nextUpdate ?: throw TdxException("a revocation list has no next update")
            if (now.after(next)) throw TdxException("a revocation list has expired")
            if (list.isRevoked(cert)) throw TdxException("a certificate in Intel's chain is revoked")
        }
        return path
    }

    private fun sameChain(a: List<X509Certificate>, b: List<X509Certificate>) =
        a.size == b.size && a.indices.all { a[it].encoded.contentEquals(b[it].encoded) }

    /** The QE report's identity checks, and its TCB level (status, advisories). */
    private fun qeTcbLevel(report: ByteArray, identity: Map<String, Any?>): Pair<String, List<String>> {
        fun field(name: String, size: Int): ByteArray =
            unhex(identity[name] as? String ?: "")?.takeIf { it.size == size }
                ?: throw TdxException("the QE identity's $name could not be read")
        if (!report.copyOfRange(128, 160).contentEquals(field("mrsigner", 32))) throw TdxException("the quoting enclave is not Intel's")
        if (report[48].toInt() and 0x02 != 0) throw TdxException("the quoting enclave is a debug enclave")
        val prodId = (report[256].toInt() and 0xff) or ((report[257].toInt() and 0xff) shl 8)
        if (prodId != (identity["isvprodid"] as? Double)?.toInt()) throw TdxException("unexpected quoting enclave product")
        val misc = field("miscselect", 4)
        val miscMask = field("miscselectMask", 4)
        for (i in 0 until 4) {
            if ((report[16 + i].toInt() and miscMask[i].toInt()) != (misc[i].toInt() and miscMask[i].toInt())) {
                throw TdxException("unexpected quoting enclave MISCSELECT")
            }
        }
        val attrs = field("attributes", 16)
        val attrsMask = field("attributesMask", 16)
        for (i in 0 until 16) {
            if ((report[48 + i].toInt() and attrsMask[i].toInt()) != (attrs[i].toInt() and attrsMask[i].toInt())) {
                throw TdxException("unexpected quoting enclave attributes")
            }
        }
        val isvSvn = (report[258].toInt() and 0xff) or ((report[259].toInt() and 0xff) shl 8)
        val levels = identity["tcbLevels"] as? List<*> ?: throw TdxException("the QE identity has no TCB levels")
        for (item in levels) {
            val level = item as? Map<*, *> ?: continue
            val need = ((level["tcb"] as? Map<*, *>)?.get("isvsvn") as? Double)?.toInt() ?: continue
            if (isvSvn >= need) {
                val status = level["tcbStatus"] as? String ?: ""
                if (status !in QE_IDENTITY_STATUSES) throw TdxException("unrecognised TCB status $status in the QE identity")
                return status to advisories(level)
            }
        }
        throw TdxException("the quoting enclave is older than any level Intel lists")
    }

    private fun advisories(level: Map<*, *>): List<String> =
        (level["advisoryIDs"] as? List<*>)?.filterIsInstance<String>() ?: emptyList()

    private fun svns(list: Any?): List<Int> =
        (list as? List<*>)?.map { ((it as? Map<*, *>)?.get("svn") as? Double)?.toInt() ?: -1 } ?: emptyList()

    private fun compareLists(a: List<Int>, b: List<Int>): Int {
        for (i in 0 until minOf(a.size, b.size)) if (a[i] != b[i]) return a[i].compareTo(b[i])
        return a.size.compareTo(b.size)
    }

    /** The platform's TDX TCB level (status, advisories), converged with the TDX module's level as Intel QVL does. */
    private fun tdxTcbLevel(tcbInfo: Map<String, Any?>, ext: PckExtension, teeTcbSvn: ByteArray): Pair<String, List<String>> {
        class Level(val sgx: List<Int>, val pce: Int, val tdx: List<Int>, val status: String, val date: String, val advisories: List<String>)
        val levels = (tcbInfo["tcbLevels"] as? List<*> ?: emptyList<Any>()).mapNotNull { item ->
            val l = item as? Map<*, *> ?: return@mapNotNull null
            val tcb = l["tcb"] as? Map<*, *> ?: return@mapNotNull null
            Level(
                svns(tcb["sgxtcbcomponents"]),
                (tcb["pcesvn"] as? Double)?.toInt() ?: return@mapNotNull null,
                svns(tcb["tdxtcbcomponents"]),
                l["tcbStatus"] as? String ?: "",
                l["tcbDate"] as? String ?: "",
                advisories(l),
            )
        }.sortedWith { a, b ->
            // Intel QVL's order: highest SGX components first, then PCE SVN, then TDX components.
            compareLists(b.sgx, a.sgx).takeIf { it != 0 } ?: b.pce.compareTo(a.pce).takeIf { it != 0 } ?: compareLists(b.tdx, a.tdx)
        }
        val tee = teeTcbSvn.map { it.toInt() and 0xff }
        val cpu = ext.cpuSvn.map { it.toInt() and 0xff }
        val skip = if (tee[1] > 0) 2 else 0
        val level = levels.firstOrNull { l ->
            if (l.sgx.size != 16 || l.tdx.size != 16) throw TdxException("the TCB info's component counts are wrong")
            (0 until 16).all { cpu[it] >= l.sgx[it] } && ext.pceSvn >= l.pce &&
                (skip until 16).all { tee[it] >= l.tdx[it] }
        } ?: throw TdxException("the server's platform is older than any level Intel lists")
        if (level.status !in TCB_INFO_STATUSES) throw TdxException("unrecognised TCB status ${level.status} in the TCB info")
        val identity = moduleIdentity(tcbInfo, teeTcbSvn) ?: return level.status to level.advisories
        val moduleLevel = (identity["tcbLevels"] as? List<*> ?: emptyList<Any>()).mapNotNull { it as? Map<*, *> }
            .firstOrNull { tee[0] >= (((it["tcb"] as? Map<*, *>)?.get("isvsvn") as? Double)?.toInt() ?: Int.MAX_VALUE) }
            ?: throw TdxException("the server's TDX module is older than any level Intel lists")
        val moduleStatus = moduleLevel["tcbStatus"] as? String ?: ""
        if (moduleStatus !in TDX_MODULE_STATUSES) throw TdxException("unrecognised TCB status $moduleStatus for the TDX module")
        return converge(level.status, moduleStatus) to (level.advisories + advisories(moduleLevel)).distinct()
    }

    /** The TDX module identity for the module version (`tee_tcb_svn[1]`), or null for version 0. */
    private fun moduleIdentity(tcbInfo: Map<String, Any?>, teeTcbSvn: ByteArray): Map<*, *>? {
        val version = teeTcbSvn[1].toInt() and 0xff
        if (version == 0) return null
        val wanted = "TDX_%02X".format(version)
        return (tcbInfo["tdxModuleIdentities"] as? List<*> ?: emptyList<Any>()).mapNotNull { it as? Map<*, *> }
            .firstOrNull { (it["id"] as? String)?.equals(wanted, ignoreCase = true) == true }
            ?: throw TdxException("Intel lists no TDX module $wanted")
    }

    private fun verifyModuleIdentity(tcbInfo: Map<String, Any?>, td: Report) {
        val source = moduleIdentity(tcbInfo, td.teeTcbSvn) ?: tcbInfo["tdxModule"] as? Map<*, *>
            ?: throw TdxException("the TCB info has no TDX module")
        fun field(name: String, size: Int): ByteArray =
            unhex(source[name] as? String ?: "")?.takeIf { it.size == size }
                ?: throw TdxException("the TDX module's $name could not be read")
        if (!td.mrSignerSeam.contentEquals(field("mrsigner", 48))) throw TdxException("the TDX module is not signed by Intel")
        val attrs = field("attributes", 8)
        val mask = field("attributesMask", 8)
        for (i in 0 until 8) {
            val actual = td.seamAttributes[i].toInt() and 0xff
            val m = mask[i].toInt() and 0xff
            if ((actual and m) != (attrs[i].toInt() and m) || (actual and m.inv() and 0xff) != 0) {
                throw TdxException("unexpected TDX module attributes")
            }
        }
    }

    /** Intel QVL's convergence: only an `OutOfDate` or `Revoked` component changes the platform's status. */
    private fun converge(platform: String, component: String): String = when {
        component == "Revoked" -> "Revoked"
        component == "OutOfDate" && platform in setOf("UpToDate", "SWHardeningNeeded") -> "OutOfDate"
        component == "OutOfDate" && platform in setOf("ConfigurationNeeded", "ConfigurationAndSWHardeningNeeded") ->
            "OutOfDateConfigurationNeeded"
        else -> platform
    }

    /** A TD must not be debuggable or migratable, and must have SEPT_VE_DISABLE. */
    private fun validateTdAttributes(attributes: ByteArray) {
        val a = (0 until 8).fold(0L) { acc, i -> acc or ((attributes[i].toLong() and 0xff) shl (8 * i)) }
        fun bit(n: Int) = a and (1L shl n) != 0L
        val tud = attributes[0].toInt() and 0xff
        if (tud and 0x01 != 0) throw TdxException("the server's TD is in debug mode")
        if (tud and 0x70 != 0) throw TdxException("the server's TD has profiling on")
        val reserved = ones(1, 3) or ones(7, 15) or ones(23, 26) or ones(32, 61)
        if (a and reserved != 0L) throw TdxException("the server's TD has reserved attributes set")
        if (bit(29)) throw TdxException("the server's TD can be migrated")
        if (bit(17)) throw TdxException("the server's TD allows service TDs")
        if (!bit(28)) throw TdxException("the server's TD does not set SEPT_VE_DISABLE")
    }

    private fun ones(from: Int, to: Int): Long = (from..to).fold(0L) { acc, i -> acc or (1L shl i) }

    // --- Intel's SGX extension in a PCK certificate ----------------------------------------

    private class PckExtension(val cpuSvn: ByteArray, val pceSvn: Int, val fmspc: ByteArray) {
        companion object {
            private const val SGX = "1.2.840.113741.1.13.1"

            fun of(cert: X509Certificate): PckExtension {
                try {
                    val wrapped = cert.getExtensionValue(SGX) ?: throw TdxException("the PCK certificate has no SGX extension")
                    val entries = Der.read(Der.read(wrapped).content).children()
                    fun find(list: List<Der>, oid: String): Der? =
                        list.firstOrNull { it.children().firstOrNull()?.oid() == oid }?.children()?.getOrNull(1)
                    val tcb = find(entries, "$SGX.2")?.children() ?: throw TdxException("the PCK certificate has no TCB")
                    val cpu = find(tcb, "$SGX.2.18")?.content?.takeIf { it.size == 16 }
                        ?: throw TdxException("the PCK certificate has no CPU SVN")
                    val pce = find(tcb, "$SGX.2.17")?.unsigned()?.toInt() ?: throw TdxException("the PCK certificate has no PCE SVN")
                    val fmspc = find(entries, "$SGX.4")?.content?.takeIf { it.size == 6 }
                        ?: throw TdxException("the PCK certificate has no FMSPC")
                    return PckExtension(cpu, pce, fmspc)
                } catch (e: IllegalArgumentException) {
                    throw TdxException("the PCK certificate's SGX extension could not be read")
                }
            }
        }
    }

    // --- Helpers -------------------------------------------------------------------------

    private fun certificates(bytes: ByteArray): List<X509Certificate> = try {
        CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes)).map { it as X509Certificate }
    } catch (_: Exception) {
        throw TdxException("a certificate could not be read")
    }

    private fun crl(der: ByteArray): X509CRL = try {
        CertificateFactory.getInstance("X.509").generateCRL(ByteArrayInputStream(der)) as X509CRL
    } catch (_: Exception) {
        throw TdxException("a revocation list could not be read")
    }

    private fun verifies(cert: X509Certificate, key: PublicKey) = runCatching { cert.verify(key) }.isSuccess

    private fun verifies(list: X509CRL, key: PublicKey) = runCatching { list.verify(key) }.isSuccess

    private fun verifiesRaw(key: PublicKey, data: ByteArray, raw: ByteArray): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(Der.ecdsaSignature(raw))
        }
    }.getOrDefault(false)

    private fun ecKey(xy: ByteArray): PublicKey {
        val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
        val point = ECPoint(BigInteger(1, xy.copyOfRange(0, 32)), BigInteger(1, xy.copyOfRange(32, 64)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, params))
    }

    private fun seconds(rfc3339: String): Long? = runCatching { java.time.OffsetDateTime.parse(rfc3339).toEpochSecond() }.getOrNull()

    private fun le32(v: Long) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** `%XX` escapes decoded, and nothing else (Intel's PEM chains in headers have literal `+`). */
    fun percentDecode(s: String): String {
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val v = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (v != null) {
                    out.write(v)
                    i += 3
                    continue
                }
            }
            out.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return out.toString("UTF-8")
    }

    internal fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    internal fun unhex(s: String): ByteArray? {
        val t = s.trim()
        if (t.length % 2 != 0) return null
        return ByteArray(t.length / 2) { i ->
            val hi = Character.digit(t[2 * i], 16)
            val lo = Character.digit(t[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            ((hi shl 4) or lo).toByte()
        }
    }

    /**
     * The exact text of top-level [key]'s value in the JSON object [text]:
     * Intel signs `tcbInfo` and `enclaveIdentity` as served, so they must not
     * be parsed and written out again.
     */
    fun rawField(text: String, key: String): String? {
        var i = text.indexOfFirst { !it.isWhitespace() }
        if (i < 0 || text[i] != '{') return null
        i++
        var depth = 1
        var expectKey = true
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> {
                    val end = stringEnd(text, i)
                    if (depth == 1 && expectKey) {
                        val name = text.substring(i + 1, end)
                        var j = end + 1
                        while (j < text.length && text[j].isWhitespace()) j++
                        if (j >= text.length || text[j] != ':') return null
                        j++
                        while (j < text.length && text[j].isWhitespace()) j++
                        val valueEnd = valueEnd(text, j) ?: return null
                        if (name == key) return text.substring(j, valueEnd)
                        i = valueEnd
                        expectKey = false
                        continue
                    }
                    i = end + 1
                    continue
                }
                c == ',' && depth == 1 -> expectKey = true
                c == '{' || c == '[' -> depth++
                c == '}' || c == ']' -> depth--
            }
            i++
        }
        return null
    }

    private fun stringEnd(text: String, start: Int): Int {
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                '"' -> return i
                else -> i++
            }
        }
        throw TdxException("unreadable collateral")
    }

    private fun valueEnd(text: String, start: Int): Int? {
        if (start >= text.length) return null
        return when (text[start]) {
            '"' -> stringEnd(text, start) + 1
            '{', '[' -> {
                var depth = 0
                var i = start
                while (i < text.length) {
                    when (text[i]) {
                        '"' -> { i = stringEnd(text, i) + 1; continue }
                        '{', '[' -> depth++
                        '}', ']' -> { depth--; if (depth == 0) return i + 1 }
                    }
                    i++
                }
                null
            }
            else -> {
                var i = start
                while (i < text.length && text[i] !in ",}] \n\r\t") i++
                i
            }
        }
    }

    /** Intel SGX Root CA (DER, base64), from Intel's DCAP trust chain as dcap-qvl ships it. */
    private const val INTEL_ROOT_CA_DER =
        "MIICjzCCAjSgAwIBAgIUImUM1lqdNInzg7SVUr9QGzknBqwwCgYIKoZIzj0EAwIwaDEaMBgGA1UEAwwRSW50ZWwgU0dYIFJvb3QgQ0ExGjAYBgNVBAoMEUludGVsIENvcnBvcmF0aW9uMRQwEgYDVQQHDAtTYW50YSBDbGFyYTELMAkGA1UECAwCQ0ExCzAJBgNVBAYTAlVTMB4XDTE4MDUyMTEwNDUxMFoXDTQ5MTIzMTIzNTk1OVowaDEaMBgGA1UEAwwRSW50ZWwgU0dYIFJvb3QgQ0ExGjAYBgNVBAoMEUludGVsIENvcnBvcmF0aW9uMRQwEgYDVQQHDAtTYW50YSBDbGFyYTELMAkGA1UECAwCQ0ExCzAJBgNVBAYTAlVTMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEC6nEwMDIYZOj/iPWsCzaEKi71OiOSLRFhWGjbnBVJfVnkY4u3IjkDYYL0MxO4mqsyYjlBalTVYxFP2sJBK5zlKOBuzCBuDAfBgNVHSMEGDAWgBQiZQzWWp00ifODtJVSv1AbOScGrDBSBgNVHR8ESzBJMEegRaBDhkFodHRwczovL2NlcnRpZmljYXRlcy50cnVzdGVkc2VydmljZXMuaW50ZWwuY29tL0ludGVsU0dYUm9vdENBLmRlcjAdBgNVHQ4EFgQUImUM1lqdNInzg7SVUr9QGzknBqwwDgYDVR0PAQH/BAQDAgEGMBIGA1UdEwEB/wQIMAYBAf8CAQEwCgYIKoZIzj0EAwIDSQAwRgIhAOW/5QkR+S9CiSDcNoowLuPRLsWGf/Yi7GSX94BgwTwgAiEA4J0lrHoMs+Xo5o/sX6O9QWxHRAvZUGOdRQ7cvqRXaqI="
}
