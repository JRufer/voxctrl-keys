package ai.voxctrl.keys.core

/**
 * The little DER reading [Tdx] needs: Intel's SGX extension in a PCK
 * certificate, and ECDSA signatures. Not a general ASN.1 library.
 */
internal class Der private constructor(
    /** The element's tag byte (0x30 SEQUENCE, 0x06 OID, 0x04 OCTET STRING, 0x02 INTEGER, ...). */
    val tag: Int,
    /** Its content octets. */
    val content: ByteArray,
) {
    /** The elements inside a SEQUENCE or SET. */
    fun children(): List<Der> = readAll(content)

    /** An OBJECT IDENTIFIER's dotted form. */
    fun oid(): String {
        if (tag != 0x06 || content.isEmpty()) throw IllegalArgumentException("not an OID")
        val parts = ArrayList<Long>()
        var value = 0L
        for (b in content) {
            value = (value shl 7) or (b.toLong() and 0x7f)
            if (b.toInt() and 0x80 == 0) {
                parts.add(value)
                value = 0
            }
        }
        val first = parts.removeAt(0)
        val head = if (first < 80) listOf(first / 40, first % 40) else listOf(2L, first - 80)
        return (head + parts).joinToString(".")
    }

    /** A non-negative INTEGER or ENUMERATED as a number. */
    fun unsigned(): Long {
        if ((tag != 0x02 && tag != 0x0a) || content.isEmpty() || content.size > 8) {
            throw IllegalArgumentException("not a small integer")
        }
        if (content[0].toInt() and 0x80 != 0) throw IllegalArgumentException("negative integer")
        return content.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }
    }

    companion object {
        /** One element that fills [bytes] exactly. */
        fun read(bytes: ByteArray): Der {
            val all = readAll(bytes)
            if (all.size != 1) throw IllegalArgumentException("expected one DER element")
            return all[0]
        }

        private fun readAll(bytes: ByteArray): List<Der> {
            val out = ArrayList<Der>()
            var i = 0
            while (i < bytes.size) {
                if (bytes.size - i < 2) throw IllegalArgumentException("truncated DER")
                val tag = bytes[i].toInt() and 0xff
                if (tag and 0x1f == 0x1f) throw IllegalArgumentException("multi-byte DER tags are not used here")
                var len = bytes[i + 1].toInt() and 0xff
                i += 2
                if (len and 0x80 != 0) {
                    val n = len and 0x7f
                    if (n == 0 || n > 3 || bytes.size - i < n) throw IllegalArgumentException("bad DER length")
                    len = 0
                    repeat(n) { len = (len shl 8) or (bytes[i++].toInt() and 0xff) }
                }
                if (len < 0 || bytes.size - i < len) throw IllegalArgumentException("truncated DER")
                out.add(Der(tag, bytes.copyOfRange(i, i + len)))
                i += len
            }
            return out
        }

        /** A raw `r ‖ s` ECDSA signature (32 + 32 bytes) as the DER SEQUENCE Java's verifier takes. */
        fun ecdsaSignature(raw: ByteArray): ByteArray {
            if (raw.size != 64) throw IllegalArgumentException("ECDSA P-256 signatures are 64 bytes")
            fun integer(part: ByteArray): ByteArray {
                var start = 0
                while (start < part.size - 1 && part[start].toInt() == 0) start++
                var v = part.copyOfRange(start, part.size)
                if (v[0].toInt() and 0x80 != 0) v = byteArrayOf(0) + v
                return byteArrayOf(0x02, v.size.toByte()) + v
            }
            val body = integer(raw.copyOfRange(0, 32)) + integer(raw.copyOfRange(32, 64))
            return byteArrayOf(0x30, body.size.toByte()) + body
        }
    }
}
