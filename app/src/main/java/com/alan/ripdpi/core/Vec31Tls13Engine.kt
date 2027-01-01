package com.alan.ripdpi.core

import android.os.Build
import com.alan.ripdpi.model.BypassVector
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.LockSupport
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random

/**
 * High-Speed Pure-Kotlin RFC 8446 TLS 1.3 1-RTT Client Engine:
 *  - Constant-time primitive LongArray(16) RFC 7748 X25519 (<1ms per handshake, zero BigInteger)
 *  - 64KB buffered duplex I/O with coalesced record flushing for high-throughput video/file streams
 *  - Chrome-Mimic Padding-Before-SNI (VEC-31 / VEC-31B / VEC-31H)
 */
object Vec31Tls13Engine {

    data class BridgeTlsTarget(
        val sni: String,
        val alpn: List<String>
    )

    class TlsAlertException(val level: Int, val desc: Int) :
        IOException("TLS_ALERT_$desc")

    private val bridgeTargets = ConcurrentHashMap<Int, BridgeTlsTarget>()
    private val secureRng = SecureRandom()

    private val GREASE_VALUES = intArrayOf(
        0x0A0A, 0x1A1A, 0x2A2A, 0x3A3A, 0x4A4A, 0x5A5A, 0x6A6A, 0x7A7A,
        0x8A8A, 0x9A9A, 0xAAAA, 0xBABA, 0xCACA, 0xDADA, 0xEAEA, 0xFAFA
    )

    private val HRR_MAGIC = byteArrayOf(
        0xCF.toByte(), 0x21, 0xAD.toByte(), 0x74, 0xE5.toByte(), 0x9A.toByte(), 0x61, 0x11,
        0xBE.toByte(), 0x1D, 0x8C.toByte(), 0x02, 0x1E, 0x65, 0xB8.toByte(), 0x91.toByte(),
        0xC2.toByte(), 0xA2.toByte(), 0x11, 0x16, 0x7A, 0xBB.toByte(), 0x8C.toByte(), 0x5E,
        0x07, 0x9E.toByte(), 0x09, 0xE2.toByte(), 0xC8.toByte(), 0xA8.toByte(), 0x33, 0x9C.toByte()
    )

    private val BASEPOINT_U = ByteArray(32).apply { this[0] = 9 }
    private val GF_121665 = LongArray(16).apply { this[0] = 0xDB41L; this[1] = 1L }

    private val chachaSupported: Boolean by lazy {
        if (Build.VERSION.SDK_INT < 28) false
        else try {
            Cipher.getInstance("ChaCha20-Poly1305")
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isVec31VectorId(vecId: String?): Boolean {
        val u = vecId?.trim()?.uppercase().orEmpty()
        return u == "VEC-31" || u == "VEC-31B" || u == "VEC-31H"
    }

    fun isVec31HybridMode(hybridMode: String?): Boolean =
        hybridMode?.startsWith("vec31_") == true

    fun registerBridgeTarget(port: Int, sni: String, alpn: List<String>) {
        if (port > 0) {
            bridgeTargets[port] = BridgeTlsTarget(
                sni = sni.trim(),
                alpn = alpn.filter { it.isNotBlank() }.ifEmpty { listOf("http/1.1") }
            )
        }
    }

    fun unregisterBridgeTarget(port: Int) {
        if (port > 0) bridgeTargets.remove(port)
    }

    fun getBridgeTarget(port: Int): BridgeTlsTarget? =
        if (port > 0) bridgeTargets[port] else null

    // --------------------------------------------------------------------------
    // Fast Constant-Time RFC 7748 X25519 (TweetNaCl radix-2^16 LongArray(16))
    // --------------------------------------------------------------------------
    private fun car25519(o: LongArray) {
        for (i in 0 until 16) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) {
                o[i + 1] += c - 1L
            } else {
                o[0] += 38L * (c - 1L)
            }
            o[i] -= c shl 16
        }
    }

    private fun sel25519(p: LongArray, q: LongArray, b: Int) {
        val c = -(b.toLong())
        for (i in 0 until 16) {
            val t = c and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun unpack25519(o: LongArray, n: ByteArray) {
        for (i in 0 until 16) {
            o[i] = (n[2 * i].toLong() and 0xFFL) + ((n[2 * i + 1].toLong() and 0xFFL) shl 8)
        }
        o[15] = o[15] and 0x7FFFL
    }

    private fun pack25519(o: ByteArray, n: LongArray) {
        val m = LongArray(16)
        val t = n.copyOf(16)
        car25519(t)
        car25519(t)
        car25519(t)
        for (j in 0 until 2) {
            m[0] = t[0] - 0xFFEDL
            for (i in 1 until 15) {
                m[i] = t[i] - 0xFFFFL - ((m[i - 1] ushr 16) and 1L)
                m[i - 1] = m[i - 1] and 0xFFFFL
            }
            m[15] = t[15] - 0x7FFFL - ((m[14] ushr 16) and 1L)
            val b = ((m[15] ushr 16) and 1L).toInt()
            m[14] = m[14] and 0xFFFFL
            sel25519(t, m, 1 - b)
        }
        for (i in 0 until 16) {
            o[2 * i] = (t[i] and 0xFFL).toByte()
            o[2 * i + 1] = ((t[i] ushr 8) and 0xFFL).toByte()
        }
    }

    private fun gfAdd(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] + b[i]
    }

    private fun gfSub(o: LongArray, a: LongArray, b: LongArray) {
        for (i in 0 until 16) o[i] = a[i] - b[i]
    }

    private fun gfMul(o: LongArray, a: LongArray, b: LongArray, scratch: LongArray) {
        scratch.fill(0L)
        for (i in 0 until 16) {
            val ai = a[i]
            for (j in 0 until 16) {
                scratch[i + j] += ai * b[j]
            }
        }
        for (i in 0 until 15) {
            scratch[i] += 38L * scratch[i + 16]
        }
        for (i in 0 until 16) o[i] = scratch[i]
        car25519(o)
        car25519(o)
    }

    private fun inv25519(o: LongArray, i: LongArray, scratch: LongArray) {
        val c = i.copyOf(16)
        for (a in 253 downTo 0) {
            gfMul(c, c, c, scratch)
            if (a != 2 && a != 4) gfMul(c, c, i, scratch)
        }
        System.arraycopy(c, 0, o, 0, 16)
    }

    private fun x25519Mul(scalarRaw: ByteArray, uCoordRaw: ByteArray): ByteArray {
        val z = scalarRaw.copyOf(32)
        z[0] = (z[0].toInt() and 248).toByte()
        z[31] = ((z[31].toInt() and 127) or 64).toByte()

        val x = LongArray(16)
        unpack25519(x, uCoordRaw)

        val a = LongArray(16).apply { this[0] = 1L }
        val b = x.copyOf(16)
        val c = LongArray(16)
        val d = LongArray(16).apply { this[0] = 1L }
        val e = LongArray(16)
        val f = LongArray(16)
        val scratch = LongArray(31)

        for (i in 254 downTo 0) {
            val r = ((z[i ushr 3].toInt() and 0xFF) ushr (i and 7)) and 1
            sel25519(a, b, r)
            sel25519(c, d, r)
            gfAdd(e, a, c)
            gfSub(a, a, c)
            gfAdd(c, b, d)
            gfSub(b, b, d)
            gfMul(d, e, e, scratch)
            gfMul(f, a, a, scratch)
            gfMul(a, c, a, scratch)
            gfMul(c, b, e, scratch)
            gfAdd(e, a, c)
            gfSub(a, a, c)
            gfMul(b, a, a, scratch)
            gfSub(c, d, f)
            gfMul(a, c, GF_121665, scratch)
            gfAdd(a, a, d)
            gfMul(c, c, a, scratch)
            gfMul(a, d, f, scratch)
            gfMul(d, b, x, scratch)
            gfMul(b, e, e, scratch)
            sel25519(a, b, r)
            sel25519(c, d, r)
        }
        inv25519(c, c, scratch)
        gfMul(a, a, c, scratch)
        val out = ByteArray(32)
        pack25519(out, a)
        return out
    }

    // --------------------------------------------------------------------------
    // RFC 5869 / RFC 8446 HKDF Helpers
    // --------------------------------------------------------------------------
    private fun hmac(macAlgo: String, key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance(macAlgo)
        m.init(SecretKeySpec(key, macAlgo))
        return m.doFinal(data)
    }

    private fun hkdfExtract(macAlgo: String, hashLen: Int, salt: ByteArray, ikm: ByteArray): ByteArray {
        val s = if (salt.isEmpty()) ByteArray(hashLen) else salt
        return hmac(macAlgo, s, ikm)
    }

    private fun hkdfExpand(macAlgo: String, hashLen: Int, prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val n = (length + hashLen - 1) / hashLen
        val okm = ByteArrayOutputStream(n * hashLen)
        var t = ByteArray(0)
        for (i in 1..n) {
            val m = Mac.getInstance(macAlgo)
            m.init(SecretKeySpec(prk, macAlgo))
            if (t.isNotEmpty()) m.update(t)
            m.update(info)
            m.update(i.toByte())
            t = m.doFinal()
            okm.write(t)
        }
        return okm.toByteArray().copyOf(length)
    }

    private fun hkdfExpandLabel(
        macAlgo: String,
        hashLen: Int,
        secret: ByteArray,
        label: String,
        context: ByteArray,
        length: Int
    ): ByteArray {
        val fullLabel = ("tls13 $label").toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream(3 + fullLabel.size + 1 + context.size)
        out.write((length ushr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(fullLabel.size and 0xFF)
        out.write(fullLabel)
        out.write(context.size and 0xFF)
        out.write(context)
        return hkdfExpand(macAlgo, hashLen, secret, out.toByteArray(), length)
    }

    private fun deriveSecret(
        macAlgo: String,
        hashLen: Int,
        secret: ByteArray,
        label: String,
        transcriptHash: ByteArray
    ): ByteArray = hkdfExpandLabel(macAlgo, hashLen, secret, label, transcriptHash, hashLen)

    private fun fillNonce(iv: ByteArray, seq: Long, outNonce: ByteArray) {
        System.arraycopy(iv, 0, outNonce, 0, 12)
        for (i in 0 until 8) {
            val shift = (7 - i) * 8
            val sb = ((seq ushr shift) and 0xFFL).toInt()
            outNonce[4 + i] = ((outNonce[4 + i].toInt() and 0xFF) xor sb).toByte()
        }
    }

    private fun putU16(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun putExt(out: ByteArrayOutputStream, extType: Int, body: ByteArray) {
        putU16(out, extType)
        putU16(out, body.size)
        out.write(body)
    }

    private fun makeExtBytes(extType: Int, body: ByteArray): ByteArray {
        val b = ByteArrayOutputStream(4 + body.size)
        putExt(b, extType, body)
        return b.toByteArray()
    }

    private fun isIpLiteral(host: String): Boolean {
        val h = host.trim()
        if (h.isEmpty()) return true
        if (h.contains(":")) return true
        return h.all { it.isDigit() || it == '.' }
    }

    private fun pickPaddingAndFraming(vector: BypassVector): Pair<Int, Boolean> {
        return when (vector.hybridMode) {
            "vec31_chrome_pad_rand" -> Random.nextInt(3100, 4353) to false
            "vec31_chrome_pad_deep" -> Random.nextInt(5200, 7601) to false
            "vec31_chrome_pad_tear7" -> Random.nextInt(3100, 4353) to true
            "hs_header_tear_v1" -> 0 to true
            else -> if (vector.family == "DIRECT") (0 to false) else (Random.nextInt(3100, 4353) to false)
        }
    }

    private data class BuiltClientHello(
        val hsBytes: ByteArray,
        val sniOffsetInHs: Int,
        val x25519PrivateKey: ByteArray,
        val paddingBytes: Int
    )

    private fun buildChromeClientHello(
        sni: String,
        alpnList: List<String>,
        paddingBytes: Int
    ): BuiltClientHello {
        val shuffledGrease = GREASE_VALUES.toMutableList().apply { shuffle() }
        val gCipher = shuffledGrease[0]
        val gGroup = shuffledGrease[1]
        val gVer = shuffledGrease[2]
        val gExt1 = shuffledGrease[3]
        val gExt2 = shuffledGrease[4]

        val privRaw = ByteArray(32).also { secureRng.nextBytes(it) }
        val pubBytes = x25519Mul(privRaw, BASEPOINT_U)

        val extGrease1 = makeExtBytes(gExt1, ByteArray(0))
        val extGrease2 = makeExtBytes(gExt2, byteArrayOf(0))
        val extPad = if (paddingBytes > 0) makeExtBytes(0x0015, ByteArray(paddingBytes)) else ByteArray(0)

        val sniBytes = sni.trim().toByteArray(Charsets.US_ASCII)
        val extSni = if (!isIpLiteral(sni) && sniBytes.isNotEmpty()) {
            val sniBody = ByteArrayOutputStream(5 + sniBytes.size).apply {
                putU16(this, 3 + sniBytes.size)
                write(0x00)
                putU16(this, sniBytes.size)
                write(sniBytes)
            }.toByteArray()
            makeExtBytes(0x0000, sniBody)
        } else ByteArray(0)

        val extEms = makeExtBytes(0x0017, ByteArray(0))
        val extReneg = makeExtBytes(0xFF01, byteArrayOf(0x00))
        val extTicket = makeExtBytes(0x0023, ByteArray(0))
        val extSct = makeExtBytes(0x0012, ByteArray(0))
        val extStatus = makeExtBytes(0x0005, byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00))
        val extEcFmt = makeExtBytes(0x000B, byteArrayOf(0x01, 0x00))

        val groupsBody = ByteArrayOutputStream(10).apply {
            putU16(this, 8)
            putU16(this, gGroup)
            putU16(this, 0x001D)
            putU16(this, 0x0017)
            putU16(this, 0x0018)
        }.toByteArray()
        val extGroups = makeExtBytes(0x000A, groupsBody)

        val sigAlgs = intArrayOf(0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501, 0x0806, 0x0601)
        val sigBody = ByteArrayOutputStream(2 + sigAlgs.size * 2).apply {
            putU16(this, sigAlgs.size * 2)
            for (sa in sigAlgs) putU16(this, sa)
        }.toByteArray()
        val extSig = makeExtBytes(0x000D, sigBody)

        val alpnItems = ByteArrayOutputStream()
        for (proto in alpnList.ifEmpty { listOf("http/1.1") }) {
            val pb = proto.trim().toByteArray(Charsets.US_ASCII)
            if (pb.isNotEmpty() && pb.size < 255) {
                alpnItems.write(pb.size)
                alpnItems.write(pb)
            }
        }
        val alpnRaw = alpnItems.toByteArray()
        val alpnBody = ByteArrayOutputStream(2 + alpnRaw.size).apply {
            putU16(this, alpnRaw.size)
            write(alpnRaw)
        }.toByteArray()
        val extAlpn = makeExtBytes(0x0010, alpnBody)

        val svBody = ByteArrayOutputStream(7).apply {
            write(6)
            putU16(this, gVer)
            putU16(this, 0x0304)
            putU16(this, 0x0303)
        }.toByteArray()
        val extSupVer = makeExtBytes(0x002B, svBody)

        val extPskModes = makeExtBytes(0x002D, byteArrayOf(0x01, 0x01))

        val ksEntries = ByteArrayOutputStream(42).apply {
            putU16(this, gGroup)
            putU16(this, 1)
            write(0)
            putU16(this, 0x001D)
            putU16(this, 32)
            write(pubBytes)
        }.toByteArray()
        val ksBody = ByteArrayOutputStream(2 + ksEntries.size).apply {
            putU16(this, ksEntries.size)
            write(ksEntries)
        }.toByteArray()
        val extKeyShare = makeExtBytes(0x0033, ksBody)

        val tailExts = mutableListOf(
            extSni, extEms, extReneg, extGroups, extEcFmt, extTicket,
            extAlpn, extStatus, extSig, extSct, extKeyShare, extPskModes, extSupVer
        ).filter { it.isNotEmpty() }.toMutableList()
        tailExts.shuffle()

        val extsOut = ByteArrayOutputStream(paddingBytes + 512)
        extsOut.write(extGrease1)
        if (extPad.isNotEmpty()) extsOut.write(extPad)
        for (e in tailExts) extsOut.write(e)
        extsOut.write(extGrease2)
        val extsBytes = extsOut.toByteArray()

        val ciphers = if (chachaSupported) {
            intArrayOf(gCipher, 0x1301, 0x1302, 0x1303, 0xC02B, 0xC02F, 0xC02C, 0xC030)
        } else {
            intArrayOf(gCipher, 0x1301, 0x1302, 0xC02B, 0xC02F, 0xC02C, 0xC030)
        }

        val chBody = ByteArrayOutputStream(128 + extsBytes.size).apply {
            write(0x03); write(0x03)
            val rnd = ByteArray(32).also { secureRng.nextBytes(it) }
            write(rnd)
            val sid = ByteArray(32).also { secureRng.nextBytes(it) }
            write(32); write(sid)
            putU16(this, ciphers.size * 2)
            for (cs in ciphers) putU16(this, cs)
            write(0x01); write(0x00)
            putU16(this, extsBytes.size)
            write(extsBytes)
        }.toByteArray()

        val hsOut = ByteArrayOutputStream(4 + chBody.size).apply {
            write(0x01)
            write((chBody.size ushr 16) and 0xFF)
            write((chBody.size ushr 8) and 0xFF)
            write(chBody.size and 0xFF)
            write(chBody)
        }.toByteArray()

        val sniOff = if (sniBytes.isNotEmpty()) indexOfBytes(hsOut, sniBytes) else -1
        return BuiltClientHello(hsOut, sniOff, privRaw, paddingBytes)
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun readExactInto(ins: InputStream, buf: ByteArray, n: Int) {
        var off = 0
        while (off < n) {
            val r = ins.read(buf, off, n - off)
            if (r <= 0) throw EOFException("EOF_READING_TLS")
            off += r
        }
    }

    private fun readExact(ins: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        readExactInto(ins, buf, n)
        return buf
    }

    private fun sendClientHelloFramed(
        out: OutputStream,
        hsBytes: ByteArray,
        sniOff: Int,
        tear7: Boolean
    ): Int {
        val maxRec = 16384
        if (tear7 && hsBytes.size >= 48) {
            val rec1 = byteArrayOf(0x16, 0x03, 0x01, 0x00, 0x02, hsBytes[0], hsBytes[1])
            out.write(rec1)
            out.flush()
            LockSupport.parkNanos(2_000_000L)

            val rem = hsBytes.copyOfRange(2, hsBytes.size)
            val sniRel = sniOff - 2
            val parts = if (sniRel > 4 && sniRel + 6 < rem.size) {
                val splitPt = sniRel + 4
                listOf(rem.copyOfRange(0, splitPt), rem.copyOfRange(splitPt, rem.size))
            } else {
                listOf(rem)
            }
            var total = rec1.size
            val vers = intArrayOf(0x0303, 0x0301)
            var idx = 0
            for (part in parts) {
                var off = 0
                while (off < part.size) {
                    val len = minOf(maxRec, part.size - off)
                    val ver = vers[idx % vers.size]
                    val hdr = byteArrayOf(
                        0x16,
                        ((ver ushr 8) and 0xFF).toByte(),
                        (ver and 0xFF).toByte(),
                        ((len ushr 8) and 0xFF).toByte(),
                        (len and 0xFF).toByte()
                    )
                    out.write(hdr)
                    out.write(part, off, len)
                    out.flush()
                    total += 5 + len
                    off += len
                    idx++
                    if (off < part.size || idx < parts.size) {
                        LockSupport.parkNanos(1_000_000L)
                    }
                }
            }
            return total
        }

        var total = 0
        var off = 0
        while (off < hsBytes.size) {
            val len = minOf(maxRec, hsBytes.size - off)
            val hdr = byteArrayOf(
                0x16, 0x03, 0x01,
                ((len ushr 8) and 0xFF).toByte(),
                (len and 0xFF).toByte()
            )
            out.write(hdr)
            out.write(hsBytes, off, len)
            total += 5 + len
            off += len
        }
        out.flush()
        return total
    }

    internal class TrafficCipher(
        val cipherSuite: Int,
        val macAlgo: String,
        val hashLen: Int,
        var trafficSecret: ByteArray
    ) {
        private var keySpec: SecretKeySpec = SecretKeySpec(ByteArray(16), "AES")
        private var iv: ByteArray = ByteArray(12)
        private var seq: Long = 0L
        private val cipherInst: Cipher = Cipher.getInstance(
            if (cipherSuite == 0x1303) "ChaCha20-Poly1305" else "AES/GCM/NoPadding"
        )
        private val nonceBuf = ByteArray(12)
        private val hdr5Buf = ByteArray(5)
        private val encInnerBuf = ByteArray(16385)
        private val encOutBuf = ByteArray(16420)
        private val decOutBuf = ByteArray(18464)

        init {
            deriveKeys()
        }

        private fun deriveKeys() {
            val keyLen = if (cipherSuite == 0x1301) 16 else 32
            val keyBytes = hkdfExpandLabel(macAlgo, hashLen, trafficSecret, "key", ByteArray(0), keyLen)
            iv = hkdfExpandLabel(macAlgo, hashLen, trafficSecret, "iv", ByteArray(0), 12)
            keySpec = SecretKeySpec(keyBytes, if (cipherSuite == 0x1303) "ChaCha20" else "AES")
            seq = 0L
        }

        fun updateTrafficKey() {
            trafficSecret = hkdfExpandLabel(macAlgo, hashLen, trafficSecret, "traffic upd", ByteArray(0), hashLen)
            deriveKeys()
        }

        fun encryptRecordTo(out: OutputStream, innerType: Int, data: ByteArray, off: Int, len: Int): Int {
            if (len > 0) System.arraycopy(data, off, encInnerBuf, 0, len)
            encInnerBuf[len] = innerType.toByte()
            val innerLen = len + 1
            val ctLen = innerLen + 16
            hdr5Buf[0] = 0x17
            hdr5Buf[1] = 0x03
            hdr5Buf[2] = 0x03
            hdr5Buf[3] = ((ctLen ushr 8) and 0xFF).toByte()
            hdr5Buf[4] = (ctLen and 0xFF).toByte()

            fillNonce(iv, seq++, nonceBuf)
            if (cipherSuite == 0x1303) {
                cipherInst.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(nonceBuf))
            } else {
                cipherInst.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, nonceBuf))
            }
            cipherInst.updateAAD(hdr5Buf)
            val written = cipherInst.doFinal(encInnerBuf, 0, innerLen, encOutBuf, 0)
            out.write(hdr5Buf, 0, 5)
            out.write(encOutBuf, 0, written)
            return 5 + written
        }

        fun decryptRecordInto(hdr5: ByteArray, payload: ByteArray, payloadLen: Int): Pair<Int, Int> {
            fillNonce(iv, seq++, nonceBuf)
            if (cipherSuite == 0x1303) {
                cipherInst.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(nonceBuf))
            } else {
                cipherInst.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, nonceBuf))
            }
            cipherInst.updateAAD(hdr5, 0, 5)
            val ptLen = cipherInst.doFinal(payload, 0, payloadLen, decOutBuf, 0)
            var idx = ptLen - 1
            while (idx >= 0 && decOutBuf[idx].toInt() == 0) idx--
            if (idx < 0) throw IOException("TLS13_EMPTY_INNER")
            return (decOutBuf[idx].toInt() and 0xFF) to idx
        }

        fun decryptedBuffer(): ByteArray = decOutBuf
    }

    class Tls13Session internal constructor(
        val socket: Socket,
        private val bIn: BufferedInputStream,
        private val bOut: BufferedOutputStream,
        private val cApp: TrafficCipher,
        private val sApp: TrafficCipher,
        val traceSummary: String,
        val chWireBytes: Int
    ) {
        private val writeLock = Any()
        private val rxHdr5 = ByteArray(5)
        private val rxPayload = ByteArray(18432)

        fun hasBufferedInput(): Boolean = try {
            bIn.available() > 0
        } catch (_: Throwable) {
            false
        }

        fun sendAppData(data: ByteArray, off: Int, len: Int, flush: Boolean = true): Int {
            var pos = off
            val end = off + len
            var wireSent = 0
            synchronized(writeLock) {
                while (pos < end) {
                    val step = minOf(16000, end - pos) // ALAN_V303:step_16000
                    wireSent += cApp.encryptRecordTo(bOut, 0x17, data, pos, step)
                    pos += step
                }
                if (flush) bOut.flush()
            }
            return wireSent
        }

        /**
         * Reads the next TLS 1.3 application record and writes plaintext directly to [destOut].
         * Returns number of plaintext bytes written, or -1 on clean EOF/close_notify.
         */
        fun pumpAppRecordTo(destOut: OutputStream): Int {
            while (true) {
                try {
                    readExactInto(bIn, rxHdr5, 5)
                } catch (_: EOFException) {
                    return -1
                }
                val rtype = rxHdr5[0].toInt() and 0xFF
                val rlen = ((rxHdr5[3].toInt() and 0xFF) shl 8) or (rxHdr5[4].toInt() and 0xFF)
                if (rlen > 18432) throw IOException("TLS13_REC_TOO_LARGE($rlen)")
                readExactInto(bIn, rxPayload, rlen)

                if (rtype == 0x14) continue
                if (rtype == 0x15) {
                    val lvl = if (rlen >= 1) rxPayload[0].toInt() and 0xFF else -1
                    val dsc = if (rlen >= 2) rxPayload[1].toInt() and 0xFF else -1
                    if (dsc == 0) return -1
                    throw TlsAlertException(lvl, dsc)
                }
                if (rtype != 0x17) continue

                val (innerType, plainLen) = sApp.decryptRecordInto(rxHdr5, rxPayload, rlen)
                val decBuf = sApp.decryptedBuffer()
                when (innerType) {
                    0x17 -> {
                        if (plainLen > 0) {
                            destOut.write(decBuf, 0, plainLen)
                        }
                        return plainLen
                    }
                    0x15 -> {
                        val lvl = if (plainLen >= 1) decBuf[0].toInt() and 0xFF else -1
                        val dsc = if (plainLen >= 2) decBuf[1].toInt() and 0xFF else -1
                        if (dsc == 0) return -1
                        throw TlsAlertException(lvl, dsc)
                    }
                    0x16 -> {
                        if (plainLen >= 5 && (decBuf[0].toInt() and 0xFF) == 0x18) {
                            val req = decBuf[4].toInt() and 0xFF
                            sApp.updateTrafficKey()
                            if (req == 1) {
                                synchronized(writeLock) {
                                    val kuResp = byteArrayOf(0x18, 0x00, 0x00, 0x01, 0x00)
                                    cApp.encryptRecordTo(bOut, 0x16, kuResp, 0, kuResp.size)
                                    bOut.flush()
                                    cApp.updateTrafficKey()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun performHandshake(
        sock: Socket,
        sni: String,
        alpnList: List<String>,
        vector: BypassVector,
        handshakeTimeoutMs: Int
    ): Tls13Session {
        sock.tcpNoDelay = true
        sock.soTimeout = handshakeTimeoutMs.coerceIn(1800, 6000)

        val bIn = BufferedInputStream(sock.getInputStream(), 65536)
        val bOut = BufferedOutputStream(sock.getOutputStream(), 65536)

        val (padBytes, tear7) = pickPaddingAndFraming(vector)
        val built = buildChromeClientHello(sni, alpnList, padBytes)
        val chWire = sendClientHelloFramed(bOut, built.hsBytes, built.sniOffsetInHs, tear7)

        // 1. Read ServerHello
        val shAccum = ByteArrayOutputStream(256)
        var shRaw: ByteArray? = null
        val hdr5 = ByteArray(5)
        while (shRaw == null) {
            readExactInto(bIn, hdr5, 5)
            val rtype = hdr5[0].toInt() and 0xFF
            val rlen = ((hdr5[3].toInt() and 0xFF) shl 8) or (hdr5[4].toInt() and 0xFF)
            if (rlen > 18432) throw IOException("TLS13_SH_TOO_LARGE($rlen)")
            val payload = readExact(bIn, rlen)
            when (rtype) {
                0x14 -> continue
                0x15 -> {
                    val lvl = if (payload.isNotEmpty()) payload[0].toInt() and 0xFF else -1
                    val dsc = if (payload.size >= 2) payload[1].toInt() and 0xFF else -1
                    throw TlsAlertException(lvl, dsc)
                }
                0x16 -> {
                    shAccum.write(payload)
                    val cur = shAccum.toByteArray()
                    if (cur.size >= 4) {
                        if ((cur[0].toInt() and 0xFF) != 0x02) {
                            throw IOException("NOT_SERVER_HELLO(0x${(cur[0].toInt() and 0xFF).toString(16)})")
                        }
                        val mlen = ((cur[1].toInt() and 0xFF) shl 16) or
                            ((cur[2].toInt() and 0xFF) shl 8) or
                            (cur[3].toInt() and 0xFF)
                        if (cur.size >= 4 + mlen) {
                            shRaw = cur.copyOfRange(0, 4 + mlen)
                        }
                    }
                }
                else -> throw IOException("DPI_INJECT_0x${rtype.toString(16)}")
            }
        }

        val shBody = shRaw.copyOfRange(4, shRaw.size)
        if (shBody.size < 40) throw IOException("SHORT_SERVER_HELLO")
        if (shBody.copyOfRange(2, 34).contentEquals(HRR_MAGIC)) throw IOException("TLS13_HRR")

        val sidLen = shBody[34].toInt() and 0xFF
        var pos = 35 + sidLen
        if (pos + 5 > shBody.size) throw IOException("MALFORMED_SH")
        val cipher = ((shBody[pos].toInt() and 0xFF) shl 8) or (shBody[pos + 1].toInt() and 0xFF)
        pos += 3
        val extTotal = ((shBody[pos].toInt() and 0xFF) shl 8) or (shBody[pos + 1].toInt() and 0xFF)
        pos += 2
        val extEnd = minOf(pos + extTotal, shBody.size)

        var tls13Ok = false
        var srvPub: ByteArray? = null
        while (pos + 4 <= extEnd) {
            val et = ((shBody[pos].toInt() and 0xFF) shl 8) or (shBody[pos + 1].toInt() and 0xFF)
            val el = ((shBody[pos + 2].toInt() and 0xFF) shl 8) or (shBody[pos + 3].toInt() and 0xFF)
            pos += 4
            if (pos + el > extEnd) break
            if (et == 0x002B && el == 2 && shBody[pos].toInt() == 0x03 && shBody[pos + 1].toInt() == 0x04) {
                tls13Ok = true
            } else if (et == 0x0033 && el >= 36) {
                val grp = ((shBody[pos].toInt() and 0xFF) shl 8) or (shBody[pos + 1].toInt() and 0xFF)
                val klen = ((shBody[pos + 2].toInt() and 0xFF) shl 8) or (shBody[pos + 3].toInt() and 0xFF)
                if (grp == 0x001D && klen == 32) {
                    srvPub = shBody.copyOfRange(pos + 4, pos + 36)
                }
            }
            pos += el
        }

        if (!tls13Ok || srvPub == null) throw IOException("NO_TLS13_X25519")
        if (cipher != 0x1301 && cipher != 0x1302 && !(cipher == 0x1303 && chachaSupported)) {
            throw IOException("UNSUPPORTED_CIPHER_0x${cipher.toString(16)}")
        }

        val isSha384 = cipher == 0x1302
        val digestAlgo = if (isSha384) "SHA-384" else "SHA-256"
        val macAlgo = if (isSha384) "HmacSHA384" else "HmacSHA256"
        val hashLen = if (isSha384) 48 else 32
        val emptyHash = MessageDigest.getInstance(digestAlgo).digest(ByteArray(0))

        val transcript = MessageDigest.getInstance(digestAlgo)
        transcript.update(built.hsBytes)
        transcript.update(shRaw)
        val thChSh = (transcript.clone() as MessageDigest).digest()

        val shared = x25519Mul(built.x25519PrivateKey, srvPub)
        if (shared.all { it.toInt() == 0 }) throw IOException("X25519_ZERO_SHARED")

        val zeros = ByteArray(hashLen)
        val earlySecret = hkdfExtract(macAlgo, hashLen, zeros, zeros)
        val derivedEarly = deriveSecret(macAlgo, hashLen, earlySecret, "derived", emptyHash)
        val hsSecret = hkdfExtract(macAlgo, hashLen, derivedEarly, shared)
        val cHsSecret = deriveSecret(macAlgo, hashLen, hsSecret, "c hs traffic", thChSh)
        val sHsSecret = deriveSecret(macAlgo, hashLen, hsSecret, "s hs traffic", thChSh)
        val derivedHs = deriveSecret(macAlgo, hashLen, hsSecret, "derived", emptyHash)
        val masterSecret = hkdfExtract(macAlgo, hashLen, derivedHs, zeros)

        val cHsCipher = TrafficCipher(cipher, macAlgo, hashLen, cHsSecret)
        val sHsCipher = TrafficCipher(cipher, macAlgo, hashLen, sHsSecret)

        // 2. Receive encrypted server handshake flight
        val hsBuf = ByteArrayOutputStream(4096)
        var cAppCipher: TrafficCipher? = null
        var sAppCipher: TrafficCipher? = null
        val hsPayloadBuf = ByteArray(18432)

        while (cAppCipher == null) {
            readExactInto(bIn, hdr5, 5)
            val rtype = hdr5[0].toInt() and 0xFF
            val rlen = ((hdr5[3].toInt() and 0xFF) shl 8) or (hdr5[4].toInt() and 0xFF)
            if (rlen > 18432) throw IOException("TLS13_HS_REC_TOO_LARGE($rlen)")
            readExactInto(bIn, hsPayloadBuf, rlen)
            if (rtype == 0x14) continue
            if (rtype == 0x15) {
                val lvl = if (rlen >= 1) hsPayloadBuf[0].toInt() and 0xFF else -1
                val dsc = if (rlen >= 2) hsPayloadBuf[1].toInt() and 0xFF else -1
                throw TlsAlertException(lvl, dsc)
            }
            if (rtype != 0x17) throw IOException("UNEXPECTED_HS_REC_0x${rtype.toString(16)}")

            val (innerType, innerLen) = sHsCipher.decryptRecordInto(hdr5, hsPayloadBuf, rlen)
            val innerBuf = sHsCipher.decryptedBuffer()
            if (innerType == 0x15) {
                val lvl = if (innerLen >= 1) innerBuf[0].toInt() and 0xFF else -1
                val dsc = if (innerLen >= 2) innerBuf[1].toInt() and 0xFF else -1
                throw TlsAlertException(lvl, dsc)
            }
            if (innerType != 0x16) continue

            hsBuf.write(innerBuf, 0, innerLen)
            val all = hsBuf.toByteArray()
            var cursor = 0
            while (cursor + 4 <= all.size) {
                val mtype = all[cursor].toInt() and 0xFF
                val mlen = ((all[cursor + 1].toInt() and 0xFF) shl 16) or
                    ((all[cursor + 2].toInt() and 0xFF) shl 8) or
                    (all[cursor + 3].toInt() and 0xFF)
                if (cursor + 4 + mlen > all.size) break
                val rawMsg = all.copyOfRange(cursor, cursor + 4 + mlen)
                cursor += 4 + mlen

                if (mtype == 0x14) { // Server Finished
                    val thBefore = (transcript.clone() as MessageDigest).digest()
                    val sFinKey = hkdfExpandLabel(macAlgo, hashLen, sHsSecret, "finished", ByteArray(0), hashLen)
                    val expectedSFin = hmac(macAlgo, sFinKey, thBefore)
                    val gotSFin = rawMsg.copyOfRange(4, rawMsg.size)
                    if (!MessageDigest.isEqual(expectedSFin, gotSFin)) {
                        throw IOException("TLS13_SFIN_MISMATCH")
                    }
                    transcript.update(rawMsg)
                    val thAfter = (transcript.clone() as MessageDigest).digest()

                    // Send Middlebox CCS + Client Finished in one flush
                    val cFinKey = hkdfExpandLabel(macAlgo, hashLen, cHsSecret, "finished", ByteArray(0), hashLen)
                    val cVerify = hmac(macAlgo, cFinKey, thAfter)
                    val cFinMsg = ByteArray(4 + cVerify.size).apply {
                        this[0] = 0x14
                        this[1] = 0
                        this[2] = 0
                        this[3] = cVerify.size.toByte()
                        System.arraycopy(cVerify, 0, this, 4, cVerify.size)
                    }
                    bOut.write(byteArrayOf(0x14, 0x03, 0x03, 0x00, 0x01, 0x01))
                    cHsCipher.encryptRecordTo(bOut, 0x16, cFinMsg, 0, cFinMsg.size)
                    bOut.flush()

                    val cAppSecret = deriveSecret(macAlgo, hashLen, masterSecret, "c ap traffic", thAfter)
                    val sAppSecret = deriveSecret(macAlgo, hashLen, masterSecret, "s ap traffic", thAfter)
                    cAppCipher = TrafficCipher(cipher, macAlgo, hashLen, cAppSecret)
                    sAppCipher = TrafficCipher(cipher, macAlgo, hashLen, sAppSecret)
                    break
                } else {
                    transcript.update(rawMsg)
                }
            }
            hsBuf.reset()
            if (cursor < all.size) {
                hsBuf.write(all, cursor, all.size - cursor)
            }
        }

        sock.soTimeout = 0
        val modeTag = if (tear7) "Pad+Tear7" else "PadRand"
        val trace = "TLS13-$modeTag(pad=${padBytes}B, CH=${chWire}B, 0x${cipher.toString(16)})"
        return Tls13Session(sock, bIn, bOut, cAppCipher!!, sAppCipher!!, trace, chWire)
    }
}
