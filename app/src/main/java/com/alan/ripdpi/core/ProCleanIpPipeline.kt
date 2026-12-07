package com.alan.ripdpi.core

import android.os.Build
import android.os.SystemClock
import android.util.Base64
import com.alan.ripdpi.ui.CleanIpHit
import com.alan.ripdpi.ui.ProCleanIpScanOptions
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.abs

/**
 * 3-Stage Clean IP Validation Pipeline (Senpai + AshaScanner + MahsaNG + PattN Finalmask):
 * - Stage 1: Fast TCP / TLS / HTTP discovery (with OPTIONAL Finalmask fragment when explicitly enabled)
 * - Stage 2: Deep Edge verification on Stage 1 survivors:
 *     * Check Certificate / SNI Match (X509 SAN wildcard + CN matching)
 *     * Require Colo (/cdn-cgi/trace & cf-ray POP check)
 *     * Require WebSocket (real HTTP Upgrade: websocket handshake probe)
 * - Stage 3: Real Data Flow (Download + Upload KB/s) directly on edge OR via user's Xray config in engine.
 */
object ProCleanIpPipeline {

    private val permissiveSslContext: SSLContext by lazy {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }
    }

    private val coloBodyRegex = Regex("""(?m)^colo=([A-Z]{3})\b""")
    private val cfRayHeaderRegex = Regex("""(?im)^cf-ray:\s*[^\r\n-]+-([A-Z]{3})\b""")

    data class Stage1Result(
        val ok: Boolean,
        val latencyMs: Int,
        val jitterMs: Int,
        val certMatched: Boolean = false,
        val detectedColo: String = "",
        val detectedPlatform: String = "",
        val note: String = ""
    )

    data class Stage2Result(
        val ok: Boolean,
        val certMatched: Boolean,
        val wsSupported: Boolean,
        val colo: String,
        val detectedPlatform: String,
        val latencyMs: Int,
        val note: String
    )

    data class DirectSpeedResult(
        val ok: Boolean,
        val downloadKbps: Double,
        val uploadKbps: Double,
        val note: String
    )

    /** Open raw VPN-protected TCP socket and optionally wrap with Finalmask fragment writers. */
    private fun openTransportSocket(
        ip: String,
        port: Int,
        timeoutMs: Int,
        masks: List<FinalMaskFragmentEngine.FragCfg>
    ): Socket {
        val raw = CleanIpScannerEngine.createProtectedRawSocket()
        raw.tcpNoDelay = true
        raw.soTimeout = timeoutMs
        raw.connect(InetSocketAddress(ip, port), timeoutMs)
        return if (masks.isNotEmpty()) FinalMaskFragmentEngine.wrapSocket(raw, masks) else raw
    }

    /** Wrap connected transport socket in TLS with explicit SNI (Android Conscrypt + SSLParameters). */
    private fun upgradeToTls(transport: Socket, sni: String, timeoutMs: Int): SSLSocket {
        val ssl = permissiveSslContext.socketFactory.createSocket(
            transport,
            sni.ifBlank { "speed.cloudflare.com" },
            transport.port,
            true
        ) as SSLSocket
        ssl.soTimeout = timeoutMs
        val cleanSni = sni.trim()
        if (cleanSni.isNotEmpty() && !cleanSni.all { it.isDigit() || it == '.' || it == ':' }) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try {
                    val params = ssl.sslParameters
                    params.serverNames = listOf(SNIHostName(cleanSni))
                    ssl.sslParameters = params
                } catch (_: Throwable) {
                }
            }
            try {
                ssl.javaClass.getMethod("setHostname", String::class.java).invoke(ssl, cleanSni)
            } catch (_: Throwable) {
            }
        }
        ssl.startHandshake()
        return ssl
    }

    /** RFC 6125 / MahsaNG-style X509 Certificate SAN + CN matching against user's SNI (supports wildcards like *.e.akamai.net). */
    fun verifyCertificateSniMatch(cert: X509Certificate, targetSni: String): Boolean {
        val want = targetSni.trim().lowercase(Locale.US).trimEnd('.')
        if (want.isEmpty()) return false
        try {
            if (cert.notAfter != null && cert.notAfter.time < System.currentTimeMillis()) {
                return false
            }
        } catch (_: Throwable) {
        }

        val dnsNames = ArrayList<String>()
        try {
            cert.subjectAlternativeNames?.forEach { entry ->
                if (entry.size >= 2 && (entry[0] as? Int) == 2) {
                    val name = (entry[1] as? String)?.trim()?.lowercase(Locale.US)?.trimEnd('.')
                    if (!name.isNullOrEmpty()) dnsNames.add(name)
                }
            }
        } catch (_: Throwable) {
        }

        if (dnsNames.isNotEmpty()) {
            return dnsNames.any { pattern -> matchesDnsPattern(pattern, want) }
        }

        // Fallback to CN in Subject DN when SAN is absent
        val dn = cert.subjectX500Principal?.name.orEmpty()
        val cnMatch = Regex("""(?:^|,)\s*CN=([^,]+)""", RegexOption.IGNORE_CASE).find(dn)
        val cn = cnMatch?.groupValues?.getOrNull(1)?.trim()?.lowercase(Locale.US)?.trimEnd('.').orEmpty()
        return cn.isNotEmpty() && matchesDnsPattern(cn, want)
    }

    private fun matchesDnsPattern(pattern: String, host: String): Boolean {
        if (pattern == host) return true
        if (pattern.startsWith("*.")) {
            val suffix = pattern.substring(1) // ".e.akamai.net"
            if (host.endsWith(suffix) && host.length > suffix.length) {
                val left = host.substring(0, host.length - suffix.length)
                return left.isNotEmpty() && !left.contains('.')
            }
        }
        return false
    }

    /** Stage 1: Fast Transport Probe (TCP | TLS | HTTP) with multi-probe RTT + Jitter & optional Finalmask. */
    fun probeStage1(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        defaultPlatformLabel: String
    ): Stage1Result {
        val mode = options.stage1Mode.trim().uppercase(Locale.US).ifBlank { "TLS" }
        val timeoutMs = options.timeoutMs.coerceIn(500, 6000)
        val probes = options.probeCount.coerceIn(1, 5)
        val effSni = sni.trim().ifBlank { defaultSniForPlatform(options.platform) }

        val rtts = ArrayList<Int>(probes)
        var lastCertMatched = false
        var detectedColo = ""
        var detectedPlat = defaultPlatformLabel

        for (pIdx in 0 until probes) {
            val t0 = SystemClock.elapsedRealtime()
            var sock: Socket? = null
            try {
                when (mode) {
                    "TCP" -> {
                        sock = openTransportSocket(ip, port, timeoutMs, emptyList())
                        val dt = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                        rtts.add(dt)
                    }
                    "HTTP" -> {
                        sock = openTransportSocket(ip, port, timeoutMs, masks)
                        val req = "HEAD / HTTP/1.1\r\nHost: $effSni\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
                        sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                        sock.getOutputStream().flush()
                        val respText = readHttpHead(sock.getInputStream(), 2048)
                        if (!respText.startsWith("HTTP/")) return Stage1Result(false, 0, 0, note = "No HTTP")
                        val dt = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                        rtts.add(dt)
                        val c = extractColo(respText)
                        if (c.isNotEmpty()) detectedColo = c
                        val dp = detectCdnFromHeaders(respText)
                        if (dp.isNotEmpty()) detectedPlat = dp
                    }
                    else -> { // TLS
                        val raw = openTransportSocket(ip, port, timeoutMs, masks)
                        val ssl = upgradeToTls(raw, effSni, timeoutMs)
                        sock = ssl
                        val dt = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                        rtts.add(dt)
                        if (pIdx == 0) {
                            val peerCert = ssl.session.peerCertificates?.firstOrNull() as? X509Certificate
                            if (peerCert != null) {
                                lastCertMatched = verifyCertificateSniMatch(peerCert, effSni)
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                if (pIdx == 0) return Stage1Result(false, 0, 0, note = t.javaClass.simpleName)
            } finally {
                try { sock?.close() } catch (_: Throwable) {}
            }
            if (options.delayMs > 0 && pIdx + 1 < probes) {
                try { Thread.sleep(options.delayMs.coerceIn(10, 1500).toLong()) } catch (_: Throwable) {}
            }
        }

        if (rtts.isEmpty()) return Stage1Result(false, 0, 0)
        val avg = rtts.sum() / rtts.size
        val jitter = if (rtts.size >= 2) {
            rtts.zipWithNext { a, b -> abs(a - b) }.average().toInt()
        } else 0
        return Stage1Result(
            ok = true,
            latencyMs = avg,
            jitterMs = jitter,
            certMatched = lastCertMatched,
            detectedColo = detectedColo,
            detectedPlatform = detectedPlat,
            note = mode
        )
    }

    /** Stage 2: Deep Validation on Stage 1 survivors (Cert/SNI Match + Require Colo + Require WS). */
    fun probeStage2(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        stage1: Stage1Result
    ): Stage2Result {
        val timeoutMs = (options.timeoutMs + 600).coerceIn(1000, 6500)
        val effSni = sni.trim().ifBlank { defaultSniForPlatform(options.platform) }
        val isHttpOnly = options.stage1Mode.equals("HTTP", ignoreCase = true)

        var certMatched = stage1.certMatched
        var colo = stage1.detectedColo
        var detectedPlat = stage1.detectedPlatform
        var wsSupported = false
        var latMs = stage1.latencyMs
        val notes = ArrayList<String>()

        // 2A. Check Certificate / SNI Match (MahsaNG-style)
        if (options.requireCertMatch) {
            if (isHttpOnly) {
                return Stage2Result(false, false, false, colo, detectedPlat, latMs, "Cert requires TLS")
            }
            if (!certMatched) {
                var ssl: SSLSocket? = null
                try {
                    val t0 = SystemClock.elapsedRealtime()
                    val raw = openTransportSocket(ip, port, timeoutMs, masks)
                    ssl = upgradeToTls(raw, effSni, timeoutMs)
                    val peerCert = ssl.session.peerCertificates?.firstOrNull() as? X509Certificate
                    certMatched = peerCert != null && verifyCertificateSniMatch(peerCert, effSni)
                    latMs = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                } catch (_: Throwable) {
                    certMatched = false
                } finally {
                    try { ssl?.close() } catch (_: Throwable) {}
                }
            }
            if (!certMatched) {
                return Stage2Result(false, false, false, colo, detectedPlat, latMs, "Cert/SNI Mismatch")
            }
            notes.add("Cert✓")
        }

        // 2B. Colo / Trace Probe (Senpai-style — mandatory if requireColo, opportunistic otherwise for CF)
        val shouldProbeColo = options.requireColo ||
            (colo.isEmpty() && options.platform.uppercase(Locale.US) in setOf("CLOUDFLARE", "ALL", "ARVAN", "CUSTOM"))
        if (shouldProbeColo) {
            val traceHost = if (options.customSni.isNotBlank() && options.platform.equals("CLOUDFLARE", true)) {
                options.customSni.trim()
            } else {
                "speed.cloudflare.com"
            }
            var sock: Socket? = null
            try {
                val raw = openTransportSocket(ip, port, timeoutMs, masks)
                sock = if (isHttpOnly) raw else upgradeToTls(raw, traceHost, timeoutMs)
                val req = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: $traceHost\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val respText = readHttpHead(sock.getInputStream(), 4096)
                val c = extractColo(respText)
                if (c.isNotEmpty()) {
                    colo = c
                    detectedPlat = "Cloudflare"
                } else {
                    val dp = detectCdnFromHeaders(respText)
                    if (dp.isNotEmpty()) detectedPlat = dp
                }
            } catch (_: Throwable) {
            } finally {
                try { sock?.close() } catch (_: Throwable) {}
            }

            if (options.requireColo && colo.isEmpty()) {
                return Stage2Result(false, certMatched, false, "", detectedPlat, latMs, "No Colo")
            }
            if (colo.isNotEmpty()) notes.add("Colo:$colo")
        }

        // 2C. Require WebSocket Upgrade Probe (Senpai-style)
        if (options.requireWs) {
            var sock: Socket? = null
            try {
                val raw = openTransportSocket(ip, port, timeoutMs, masks)
                sock = if (isHttpOnly) raw else upgradeToTls(raw, effSni, timeoutMs)
                val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
                val req = buildString {
                    append("GET / HTTP/1.1\r\n")
                    append("Host: ").append(effSni).append("\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
                    append("Sec-WebSocket-Version: 13\r\n")
                    append("User-Agent: Mozilla/5.0\r\n\r\n")
                }
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val respHead = readHttpHead(sock.getInputStream(), 2048)
                val statusCode = Regex("""^HTTP/\d\.\d\s+(\d{3})""").find(respHead)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                // Edge responded cleanly to Upgrade: websocket without DPI RST/drop/5xx
                wsSupported = statusCode in listOf(101, 200, 301, 302, 400, 403, 404, 426)
                if (colo.isEmpty()) {
                    val c = extractColo(respHead)
                    if (c.isNotEmpty()) colo = c
                }
            } catch (_: Throwable) {
                wsSupported = false
            } finally {
                try { sock?.close() } catch (_: Throwable) {}
            }

            if (!wsSupported) {
                return Stage2Result(false, certMatched, false, colo, detectedPlat, latMs, "WS Blocked")
            }
            notes.add("WS✓")
        }

        return Stage2Result(
            ok = true,
            certMatched = certMatched,
            wsSupported = wsSupported,
            colo = colo,
            detectedPlatform = detectedPlat,
            latencyMs = latMs,
            note = notes.joinToString(" • ")
        )
    }

    /** Stage 3A: Direct Edge Data-Flow Test (Download + Upload KB/s) to eliminate ~80% zombie IPs without needing a profile. */
    fun probeDirectEdgeSpeed(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>
    ): DirectSpeedResult {
        val isHttpOnly = options.stage1Mode.equals("HTTP", ignoreCase = true)
        val host = if (options.customSni.isNotBlank() && !options.platform.equals("CLOUDFLARE", true)) {
            options.customSni.trim()
        } else {
            "speed.cloudflare.com"
        }
        val dlPath = if (host.equals("speed.cloudflare.com", true)) "/__down?bytes=262144" else "/"
        val timeoutMs = 3500

        // 1) Sustained Download
        var dlKbps = 0.0
        var dlBytes = 0L
        var sockDl: Socket? = null
        try {
            val raw = openTransportSocket(ip, port, timeoutMs, masks)
            sockDl = if (isHttpOnly) raw else upgradeToTls(raw, host, timeoutMs)
            val req = "GET $dlPath HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
            val tStart = SystemClock.elapsedRealtime()
            sockDl.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            sockDl.getOutputStream().flush()
            val inp = sockDl.getInputStream()
            val buf = ByteArray(16 * 1024)
            var headerEnded = false
            val hdrAccum = ByteArrayOutputStream(1024)
            val deadline = tStart + 3200L
            while (SystemClock.elapsedRealtime() < deadline) {
                val n = try { inp.read(buf) } catch (_: Throwable) { -1 }
                if (n <= 0) break
                if (!headerEnded) {
                    hdrAccum.write(buf, 0, n)
                    val cur = hdrAccum.toByteArray()
                    val split = findHeaderEnd(cur)
                    if (split >= 0) {
                        headerEnded = true
                        dlBytes += (cur.size - split).toLong()
                    }
                } else {
                    dlBytes += n.toLong()
                }
            }
            val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(50L)) / 1000.0
            if (dlBytes >= 1024L) {
                dlKbps = (dlBytes / 1024.0) / elapsedSec
            }
        } catch (_: Throwable) {
        } finally {
            try { sockDl?.close() } catch (_: Throwable) {}
        }

        if (dlKbps <= 0.5) {
            return DirectSpeedResult(false, 0.0, 0.0, "Zero DL Flow")
        }

        // 2) Upload Test (64KB POST to /__up on CF edge, or HEAD/POST check on generic edge)
        var ulKbps = 0.0
        var sockUl: Socket? = null
        try {
            val payloadSize = 65536
            val payload = ByteArray(payloadSize) { 0x41 }
            val ulPath = if (host.equals("speed.cloudflare.com", true)) "/__up" else "/"
            val raw = openTransportSocket(ip, port, timeoutMs, masks)
            sockUl = if (isHttpOnly) raw else upgradeToTls(raw, host, timeoutMs)
            val hdr = "POST $ulPath HTTP/1.1\r\nHost: $host\r\nContent-Length: $payloadSize\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n"
            val tStart = SystemClock.elapsedRealtime()
            val out = sockUl.getOutputStream()
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            var sent = 0
            while (sent < payloadSize) {
                val chunk = minOf(8192, payloadSize - sent)
                out.write(payload, sent, chunk)
                sent += chunk
            }
            out.flush()
            val resp = readHttpHead(sockUl.getInputStream(), 1024)
            if (resp.startsWith("HTTP/")) {
                val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(50L)) / 1000.0
                ulKbps = (payloadSize / 1024.0) / elapsedSec
            }
        } catch (_: Throwable) {
        } finally {
            try { sockUl?.close() } catch (_: Throwable) {}
        }

        return DirectSpeedResult(
            ok = true,
            downloadKbps = dlKbps,
            uploadKbps = ulKbps,
            note = "↓${"%.0f".format(Locale.US, dlKbps)} ↑${"%.0f".format(Locale.US, ulKbps)} KB/s"
        )
    }

    private fun defaultSniForPlatform(platform: String): String = when (platform.trim().uppercase(Locale.US)) {
        "AKAMAI" -> "a248.e.akamai.net"
        "FASTLY_RAILWAY", "FASTLY" -> "global.ssl.fastly.net"
        "CLOUDFRONT" -> "d111111abcdef8.cloudfront.net"
        "GCORE" -> "gcore.com"
        "ARVAN" -> "arvancloud.ir"
        "BUNNY" -> "bunny.net"
        "GOOGLE_GCP" -> "www.google.com"
        "AZURE" -> "azure.microsoft.com"
        else -> "speed.cloudflare.com"
    }

    private fun readHttpHead(inp: java.io.InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream(minOf(maxBytes, 2048))
        val buf = ByteArray(1024)
        var total = 0
        while (total < maxBytes) {
            val n = try { inp.read(buf, 0, minOf(buf.size, maxBytes - total)) } catch (_: Throwable) { -1 }
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
            val cur = out.toString("ISO-8859-1")
            if (cur.contains("\r\n\r\n") && (cur.contains("colo=") || total >= 1536)) break
        }
        return out.toString("ISO-8859-1")
    }

    private fun findHeaderEnd(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 13.toByte() && bytes[i + 1] == 10.toByte() &&
                bytes[i + 2] == 13.toByte() && bytes[i + 3] == 10.toByte()
            ) return i + 4
        }
        return -1
    }

    private fun extractColo(text: String): String {
        coloBodyRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it }
        cfRayHeaderRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it }
        return ""
    }

    private fun detectCdnFromHeaders(text: String): String {
        val low = text.lowercase(Locale.US)
        return when {
            low.contains("cf-ray:") || low.contains("server: cloudflare") -> "Cloudflare"
            low.contains("akamaighost") || low.contains("x-akamai") -> "Akamai"
            low.contains("x-served-by: cache-") || low.contains("fastly") -> "Fastly"
            low.contains("cloudfront") || low.contains("x-amz-cf-id") -> "CloudFront"
            low.contains("arvancloud") || low.contains("ar-sid") -> "ArvanCloud"
            low.contains("gcore") -> "Gcore"
            low.contains("bunnycdn") -> "BunnyCDN"
            low.contains("ecacc") || low.contains("edgio") -> "Edgio"
            else -> ""
        }
    }
}
