package com.alan.ripdpi.core

import android.os.Build
import android.os.SystemClock
import android.util.Base64
import com.alan.ripdpi.ui.ProCleanIpScanOptions
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.abs

/**
 * Multi-CDN Clean IP Verification Pipeline:
 * - Automatically performs TCP + TLS on TLS ports (recording both TCP RTT & TLS RTT + deep X509/cipher info)
 *   and plain HTTP only on known non-TLS ports (80, 8080, 8880, 2052, 2082, 2086, 2095).
 * - Silently ignores incompatible settings per-CDN in the background so scans never break across CDNs.
 * - Strictly enforces user-configured maxDownloadKb & maxUploadKb caps for both Direct Edge and Config SpeedTest.
 */
object ProCleanIpPipeline {

    private val PLAIN_HTTP_PORTS = setOf(80, 8080, 8880, 2052, 2082, 2086, 2095)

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
    private val httpStatusRegex = Regex("""^HTTP/\d\.\d\s+(\d{3})""")

    data class EffectiveCdnPlan(
        val isPlainHttpPort: Boolean,
        val requireCertMatch: Boolean,
        val requireColo: Boolean,
        val requireWs: Boolean,
        val supportsDirectUpload: Boolean,
        val effectiveMasks: List<FinalMaskFragmentEngine.FragCfg>,
        val ignoredNotes: List<String>
    )

    data class Stage1Result(
        val ok: Boolean,
        val latencyMs: Int,
        val tcpMs: Int,
        val tlsMs: Int,
        val jitterMs: Int,
        val certMatched: Boolean = false,
        val tlsVersion: String = "",
        val cipherSuite: String = "",
        val certSubject: String = "",
        val certIssuer: String = "",
        val certSans: String = "",
        val certExpiry: String = "",
        val httpStatus: Int = 0,
        val detectedColo: String = "",
        val detectedPlatform: String = "",
        val ignoredGuards: String = "",
        val note: String = ""
    )

    data class Stage2Result(
        val ok: Boolean,
        val certMatched: Boolean,
        val wsSupported: Boolean,
        val colo: String,
        val detectedPlatform: String,
        val latencyMs: Int,
        val httpStatus: Int,
        val ignoredGuards: String,
        val note: String
    )

    data class SpeedFlowResult(
        val ok: Boolean,
        val downloadKbps: Double,
        val uploadKbps: Double,
        val dlBytes: Long,
        val ulBytes: Long,
        val note: String
    )

    /**
     * Resolves CDN-specific & port-specific compatibility rules silently in the background.
     * Any setting that conflicts with the target CDN (or plain HTTP port) is neutralized automatically.
     */
    fun resolveCdnPlan(
        dcTagRaw: String,
        port: Int,
        customSni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        detectedPlatformOverride: String = ""
    ): EffectiveCdnPlan {
        val tag = normalizeCdnKey(detectedPlatformOverride.ifBlank { dcTagRaw })
        val isPlainHttp = port in PLAIN_HTTP_PORTS
        val hasCustomSni = customSni.trim().isNotEmpty()
        val ignored = ArrayList<String>()

        var effCert = options.requireCertMatch
        var effColo = options.requireColo
        var effWs = options.requireWs
        var effMasks = masks

        // 1. Plain HTTP port guards
        if (isPlainHttp) {
            if (effCert) {
                effCert = false
                ignored.add("Cert (پورت HTTP)")
            }
            if (effMasks.any { it.hello }) {
                effMasks = effMasks.filterNot { it.hello }
                ignored.add("TLS-Hello Frag (پورت HTTP)")
            }
        }

        // 2. Colo guard: only Cloudflare, Arvan (when hunting CF colo), ALL, CUSTOM support /cdn-cgi/trace colo
        val coloCapable = tag in setOf("CLOUDFLARE", "ARVAN", "ALL", "CUSTOM")
        if (effColo && !coloCapable) {
            effColo = false
            ignored.add("Colo (ناسازگار با $tag)")
        }

        // 3. Certificate/SNI guard on multi-tenant CDNs when user didn't specify a custom SNI
        val autoCertSafeCdns = setOf("CLOUDFLARE", "AKAMAI", "GOOGLE_GCP")
        if (effCert && !hasCustomSni && tag !in autoCertSafeCdns) {
            effCert = false
            ignored.add("Cert (نیازمند SNI روی $tag)")
        }

        // 4. WebSocket guard: static/enterprise edges (GCP, Azure) reject unauthenticated root WS unless custom SNI host is given
        val rootWsIncompatible = tag in setOf("GOOGLE_GCP", "AZURE")
        if (effWs && !hasCustomSni && rootWsIncompatible) {
            effWs = false
            ignored.add("WS (ناسازگار با $tag بدون هاست)")
        }

        // 5. Direct Upload endpoint (/ __up) only exists natively on Cloudflare edge
        val supportsDirectUl = (tag == "CLOUDFLARE")

        return EffectiveCdnPlan(
            isPlainHttpPort = isPlainHttp,
            requireCertMatch = effCert,
            requireColo = effColo,
            requireWs = effWs,
            supportsDirectUpload = supportsDirectUl,
            effectiveMasks = effMasks,
            ignoredNotes = ignored
        )
    }

    private fun normalizeCdnKey(raw: String): String {
        val up = raw.trim().uppercase(Locale.US)
        return when {
            up.contains("CLOUDFLARE") || up == "CF" -> "CLOUDFLARE"
            up.contains("AKAMAI") -> "AKAMAI"
            up.contains("FASTLY") || up.contains("RAILWAY") -> "FASTLY_RAILWAY"
            up.contains("CLOUDFRONT") || up.contains("AWS") -> "CLOUDFRONT"
            up.contains("GCORE") -> "GCORE"
            up.contains("ARVAN") || up.startsWith("IR_") -> "ARVAN"
            up.contains("EDGIO") -> "EDGIO"
            up.contains("BUNNY") -> "BUNNY"
            up.contains("GOOGLE") || up.contains("GCP") -> "GOOGLE_GCP"
            up.contains("AZURE") -> "AZURE"
            up == "ALL" -> "ALL"
            up == "CUSTOM" -> "CUSTOM"
            else -> up.ifBlank { "CUSTOM" }
        }
    }

    private fun openTransportSocket(
        ip: String,
        port: Int,
        timeoutMs: Int,
        masks: List<FinalMaskFragmentEngine.FragCfg>
    ): Pair<Socket, Int> {
        val t0 = SystemClock.elapsedRealtime()
        val raw = CleanIpScannerEngine.createProtectedRawSocket()
        raw.tcpNoDelay = true
        raw.soTimeout = timeoutMs
        raw.connect(InetSocketAddress(java.net.InetAddress.getByName(ip.removeSurrounding("[", "]")), port), timeoutMs)
        val tcpMs = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        val wrapped = if (masks.isNotEmpty()) FinalMaskFragmentEngine.wrapSocket(raw, masks) else raw
        return wrapped to tcpMs
    }

    private fun upgradeToTls(transport: Socket, sni: String, timeoutMs: Int): Pair<SSLSocket, Int> {
        val t0 = SystemClock.elapsedRealtime()
        val ssl = permissiveSslContext.socketFactory.createSocket(
            transport,
            sni.ifBlank { "speed.cloudflare.com" },
            transport.port,
            true
        ) as SSLSocket
        ssl.soTimeout = maxOf(timeoutMs, 2000)
        try {
            val avail = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }
            if (avail.isNotEmpty()) ssl.enabledProtocols = avail.toTypedArray()
        } catch (_: Throwable) {
        }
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
        val tlsMs = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        return ssl to tlsMs
    }

    fun verifyCertificateSniMatch(cert: X509Certificate, targetSni: String): Boolean {
        val want = targetSni.trim().lowercase(Locale.US).trimEnd('.')
        if (want.isEmpty()) return false
        try {
            if (cert.notAfter != null && cert.notAfter.time < System.currentTimeMillis()) return false
        } catch (_: Throwable) {
        }
        val dnsNames = extractSanList(cert)
        if (dnsNames.isNotEmpty()) {
            return dnsNames.any { pattern -> matchesDnsPattern(pattern, want) }
        }
        val cn = extractCn(cert.subjectX500Principal?.name.orEmpty()).lowercase(Locale.US).trimEnd('.')
        return cn.isNotEmpty() && matchesDnsPattern(cn, want)
    }

    private fun extractSanList(cert: X509Certificate): List<String> {
        val out = ArrayList<String>()
        try {
            cert.subjectAlternativeNames?.forEach { entry ->
                if (entry.size >= 2 && (entry[0] as? Int) == 2) {
                    val name = (entry[1] as? String)?.trim()?.lowercase(Locale.US)?.trimEnd('.')
                    if (!name.isNullOrEmpty()) out.add(name)
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    private fun extractCn(dn: String): String {
        return Regex("""(?:^|,)\s*CN=([^,]+)""", RegexOption.IGNORE_CASE).find(dn)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun formatCertDate(cert: X509Certificate): String {
        return try {
            val d = cert.notAfter ?: return ""
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            fmt.format(d)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun matchesDnsPattern(pattern: String, host: String): Boolean {
        if (pattern == host) return true
        if (pattern.startsWith("*.")) {
            val suffix = pattern.substring(1)
            if (host.endsWith(suffix) && host.length > suffix.length) {
                val left = host.substring(0, host.length - suffix.length)
                return left.isNotEmpty() && !left.contains('.')
            }
        }
        return false
    }

    /** Stage 1: Unified TCP+TLS (or TCP+HTTP on plain-HTTP ports) probe with deep cert/TLS telemetry. */
    fun probeStage1(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        defaultPlatformLabel: String
    ): Stage1Result {
        val plan = resolveCdnPlan(options.platform, port, sni, options, masks)
        val timeoutMs = options.timeoutMs.coerceIn(500, 6000)
        val probes = options.probeCount.coerceIn(1, 5)
        val effSni = sni.trim().ifBlank { defaultSniForPlatform(options.platform) }

        val rtts = ArrayList<Int>(probes)
        var bestTcpMs = 0
        var bestTlsMs = 0
        var certMatched = false
        var tlsVersion = ""
        var cipherSuite = ""
        var certSubject = ""
        var certIssuer = ""
        var certSans = ""
        var certExpiry = ""
        var httpStatus = 0
        var detectedColo = ""
        var detectedPlat = defaultPlatformLabel

        for (pIdx in 0 until probes) {
            val t0 = SystemClock.elapsedRealtime()
            var sock: Socket? = null
            try {
                if (plan.isPlainHttpPort) {
                    val (raw, tcpMs) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                    sock = raw
                    val req = "HEAD / HTTP/1.1\r\nHost: $effSni\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
                    raw.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                    raw.getOutputStream().flush()
                    val respText = readHttpHead(raw.getInputStream(), 2048)
                    val code = httpStatusRegex.find(respText)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                    if (code <= 0) return Stage1Result(false, 0, 0, 0, 0, note = "No HTTP")
                    val dt = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                    rtts.add(dt)
                    if (pIdx == 0) {
                        bestTcpMs = tcpMs
                        httpStatus = code
                        tlsVersion = "HTTP"
                        val c = extractColo(respText)
                        if (c.isNotEmpty()) detectedColo = c
                        val dp = detectCdnFromHeaders(respText)
                        if (dp.isNotEmpty()) detectedPlat = dp
                    }
                } else {
                    val (raw, tcpMs) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                    val (ssl, tlsMs) = try {
                        upgradeToTls(raw, effSni, timeoutMs)
                    } catch (firstErr: Throwable) {
                        if (sni.isBlank() && normalizeCdnKey(options.platform) == "AKAMAI" && effSni != "www.akamai.com") {
                            try { raw.close() } catch (_: Throwable) {}
                            val (raw2, _) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                            upgradeToTls(raw2, "www.akamai.com", timeoutMs)
                        } else {
                            throw firstErr
                        }
                    }
                    sock = ssl
                    val dt = (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
                    rtts.add(dt)
                    if (pIdx == 0) {
                        bestTcpMs = tcpMs
                        bestTlsMs = tlsMs
                        val session = ssl.session
                        tlsVersion = session.protocol.orEmpty()
                        cipherSuite = session.cipherSuite.orEmpty()
                        val peerCert = session.peerCertificates?.firstOrNull() as? X509Certificate
                        if (peerCert != null) {
                            certMatched = verifyCertificateSniMatch(peerCert, effSni)
                            certSubject = extractCn(peerCert.subjectX500Principal?.name.orEmpty())
                            certIssuer = extractCn(peerCert.issuerX500Principal?.name.orEmpty())
                            val sans = extractSanList(peerCert)
                            certSans = sans.take(4).joinToString(", ") + if (sans.size > 4) " (+${sans.size - 4})" else ""
                            certExpiry = formatCertDate(peerCert)
                        }
                    }
                }
            } catch (t: Throwable) {
                if (pIdx == 0) return Stage1Result(false, 0, 0, 0, 0, note = t.javaClass.simpleName)
            } finally {
                try { sock?.close() } catch (_: Throwable) {}
            }
            if (options.delayMs > 0 && pIdx + 1 < probes) {
                try { Thread.sleep(options.delayMs.coerceIn(10, 1500).toLong()) } catch (_: Throwable) {}
            }
        }

        if (rtts.isEmpty()) return Stage1Result(false, 0, 0, 0, 0)
        val avg = rtts.sum() / rtts.size
        val jitter = if (rtts.size >= 2) {
            rtts.zipWithNext { a, b -> abs(a - b) }.average().toInt()
        } else 0

        return Stage1Result(
            ok = true,
            latencyMs = avg,
            tcpMs = bestTcpMs,
            tlsMs = bestTlsMs,
            jitterMs = jitter,
            certMatched = certMatched,
            tlsVersion = tlsVersion,
            cipherSuite = cipherSuite,
            certSubject = certSubject,
            certIssuer = certIssuer,
            certSans = certSans,
            certExpiry = certExpiry,
            httpStatus = httpStatus,
            detectedColo = detectedColo,
            detectedPlatform = detectedPlat,
            ignoredGuards = plan.ignoredNotes.joinToString("، "),
            note = if (plan.isPlainHttpPort) "HTTP" else tlsVersion.ifBlank { "TLS" }
        )
    }

    /** Stage 2: Deep Edge Verification (Cert/SNI + Colo + WS) with silent per-CDN compatibility filtering. */
    fun probeStage2(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        stage1: Stage1Result
    ): Stage2Result {
        val plan = resolveCdnPlan(options.platform, port, sni, options, masks, stage1.detectedPlatform)
        val timeoutMs = (options.timeoutMs + 600).coerceIn(1000, 6500)
        val effSni = sni.trim().ifBlank { defaultSniForPlatform(options.platform) }

        var certMatched = stage1.certMatched
        var colo = stage1.detectedColo
        var detectedPlat = stage1.detectedPlatform
        var wsSupported = false
        var httpStatus = stage1.httpStatus
        val latMs = stage1.latencyMs
        val notes = ArrayList<String>()

        // 2A. Certificate / SNI Match (honoring CDN compatibility plan)
        if (plan.requireCertMatch) {
            if (!certMatched) {
                return Stage2Result(false, false, false, colo, detectedPlat, latMs, httpStatus, plan.ignoredNotes.joinToString("، "), "Cert/SNI Mismatch")
            }
            notes.add("Cert✓")
        }

        // 2B. Colo / Trace Check (only on colo-capable CDNs; silently ignored on Fastly/Akamai/CloudFront/etc.)
        val shouldProbeColo = plan.requireColo ||
            (colo.isEmpty() && normalizeCdnKey(options.platform) in setOf("CLOUDFLARE", "ARVAN", "ALL", "CUSTOM"))
        if (shouldProbeColo) {
            val traceHost = if (options.customSni.isNotBlank() && normalizeCdnKey(options.platform) == "CLOUDFLARE") {
                options.customSni.trim()
            } else {
                "speed.cloudflare.com"
            }
            var sock: Socket? = null
            try {
                val (raw, _) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                sock = if (plan.isPlainHttpPort) raw else upgradeToTls(raw, traceHost, timeoutMs).first
                val req = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: $traceHost\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
                sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
                sock.getOutputStream().flush()
                val respText = readHttpHead(sock.getInputStream(), 4096)
                val code = httpStatusRegex.find(respText)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (code > 0) httpStatus = code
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

            if (plan.requireColo && colo.isEmpty()) {
                return Stage2Result(false, certMatched, false, "", detectedPlat, latMs, httpStatus, plan.ignoredNotes.joinToString("، "), "No Colo")
            }
            if (colo.isNotEmpty()) notes.add("Colo:$colo")
        }

        // 2C. WebSocket Upgrade Probe (honoring CDN compatibility plan)
        if (plan.requireWs) {
            var sock: Socket? = null
            try {
                val (raw, _) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                sock = if (plan.isPlainHttpPort) raw else upgradeToTls(raw, effSni, timeoutMs).first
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
                val code = httpStatusRegex.find(respHead)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
                if (code > 0) httpStatus = code
                wsSupported = code in listOf(101, 200, 301, 302, 400, 403, 404, 426)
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
                return Stage2Result(false, certMatched, false, colo, detectedPlat, latMs, httpStatus, plan.ignoredNotes.joinToString("، "), "WS Blocked")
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
            httpStatus = httpStatus,
            ignoredGuards = plan.ignoredNotes.joinToString("، "),
            note = notes.joinToString(" • ")
        )
    }

    /** Stage 3A: Direct Edge SpeedTest strictly bounded by user's maxDownloadKb & maxUploadKb. */
    fun probeDirectEdgeSpeed(
        ip: String,
        port: Int,
        sni: String,
        options: ProCleanIpScanOptions,
        masks: List<FinalMaskFragmentEngine.FragCfg>,
        detectedPlatform: String = "",
        detectedColo: String = ""
    ): SpeedFlowResult {
        val isCfEdge = detectedColo.isNotBlank() || normalizeCdnKey(detectedPlatform.ifBlank { options.platform }) == "CLOUDFLARE"
        val plan = resolveCdnPlan(options.platform, port, sni, options, masks, if (isCfEdge) "CLOUDFLARE" else detectedPlatform)

        val maxDlBytes = (options.maxDownloadKb.coerceIn(16, 16384)).toLong() * 1024L
        val maxUlBytes = (options.maxUploadKb.coerceIn(0, 8192)).toLong() * 1024L
        val host = if (isCfEdge) {
            "speed.cloudflare.com"
        } else {
            sni.trim().ifBlank { defaultSniForPlatform(options.platform) }
        }
        val dlPath = if (isCfEdge) "/__down?bytes=$maxDlBytes" else "/"
        val timeoutMs = 4200

        var dlKbps = 0.0
        var dlBytes = 0L
        var sockDl: Socket? = null
        try {
            val (raw, _) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
            sockDl = if (plan.isPlainHttpPort) raw else upgradeToTls(raw, host, timeoutMs).first
            val req = "GET $dlPath HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
            val tStart = SystemClock.elapsedRealtime()
            sockDl.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            sockDl.getOutputStream().flush()
            val inp = sockDl.getInputStream()
            val buf = ByteArray(16 * 1024)
            var headerEnded = false
            val hdrAccum = ByteArrayOutputStream(1024)
            val deadline = tStart + 4000L
            while (SystemClock.elapsedRealtime() < deadline && dlBytes < maxDlBytes) {
                val remain = (maxDlBytes - dlBytes).coerceAtMost(buf.size.toLong()).toInt()
                val n = try { inp.read(buf, 0, if (headerEnded) remain else buf.size) } catch (_: Throwable) { -1 }
                if (n <= 0) break
                if (!headerEnded) {
                    hdrAccum.write(buf, 0, n)
                    val cur = hdrAccum.toByteArray()
                    val split = findHeaderEnd(cur)
                    if (split >= 0) {
                        headerEnded = true
                        dlBytes += (cur.size - split).toLong().coerceAtMost(maxDlBytes)
                    }
                } else {
                    dlBytes += n.toLong()
                }
            }
            val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(40L)) / 1000.0
            if (dlBytes >= 512L) {
                dlKbps = (dlBytes / 1024.0) / elapsedSec
            }
        } catch (_: Throwable) {
        } finally {
            try { sockDl?.close() } catch (_: Throwable) {}
        }

        if (dlKbps <= 0.4) {
            return SpeedFlowResult(false, 0.0, 0.0, dlBytes, 0L, "Zero DL Flow")
        }

        // Upload test ONLY when user requested maxUploadKb > 0 AND CDN supports direct upload (Cloudflare edge);
        // silently skipped on Akamai/Fastly/CloudFront/etc. so valid IPs aren't rejected by 405 Method Not Allowed!
        var ulKbps = 0.0
        var ulBytes = 0L
        if (maxUlBytes > 0L && plan.supportsDirectUpload) {
            var sockUl: Socket? = null
            try {
                val payloadSize = maxUlBytes.toInt()
                val chunkBuf = ByteArray(8192) { 0x41 }
                val (raw, _) = openTransportSocket(ip, port, timeoutMs, plan.effectiveMasks)
                sockUl = if (plan.isPlainHttpPort) raw else upgradeToTls(raw, host, timeoutMs).first
                val hdr = "POST /__up HTTP/1.1\r\nHost: $host\r\nContent-Length: $payloadSize\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n"
                val tStart = SystemClock.elapsedRealtime()
                val out = sockUl.getOutputStream()
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                var sent = 0
                while (sent < payloadSize) {
                    val toSend = minOf(chunkBuf.size, payloadSize - sent)
                    out.write(chunkBuf, 0, toSend)
                    sent += toSend
                }
                out.flush()
                val resp = readHttpHead(sockUl.getInputStream(), 1024)
                if (resp.startsWith("HTTP/")) {
                    ulBytes = sent.toLong()
                    val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(40L)) / 1000.0
                    ulKbps = (ulBytes / 1024.0) / elapsedSec
                }
            } catch (_: Throwable) {
            } finally {
                try { sockUl?.close() } catch (_: Throwable) {}
            }
        }

        return SpeedFlowResult(
            ok = true,
            downloadKbps = dlKbps,
            uploadKbps = ulKbps,
            dlBytes = dlBytes,
            ulBytes = ulBytes,
            note = "↓${"%.0f".format(Locale.US, dlKbps)} ↑${"%.0f".format(Locale.US, ulKbps)} KB/s"
        )
    }

    /** Stage 3B: Bounded Download + Upload through local Xray HTTP proxy (respects user's exact maxDownloadKb & maxUploadKb). */
    fun measureProxySpeedBounded(
        httpPort: Int,
        maxDownloadKb: Int,
        maxUploadKb: Int,
        timeoutMs: Int = 4500
    ): SpeedFlowResult {
        val maxDlBytes = (maxDownloadKb.coerceIn(16, 16384)).toLong() * 1024L
        val maxUlBytes = (maxUploadKb.coerceIn(0, 8192)).toLong() * 1024L

        // 1. Download via HTTP CONNECT -> speed.cloudflare.com:443/__down?bytes=...
        var dlKbps = 0.0
        var dlBytes = 0L
        var dlSock: Socket? = null
        try {
            val tunnel = openHttpConnectTunnel(httpPort, "speed.cloudflare.com", 443, timeoutMs)
            val (ssl, _) = upgradeToTls(tunnel, "speed.cloudflare.com", timeoutMs)
            dlSock = ssl
            val req = "GET /__down?bytes=$maxDlBytes HTTP/1.1\r\nHost: speed.cloudflare.com\r\nUser-Agent: Mozilla/5.0\r\nConnection: close\r\n\r\n"
            val tStart = SystemClock.elapsedRealtime()
            ssl.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            ssl.getOutputStream().flush()
            val inp = ssl.getInputStream()
            val buf = ByteArray(16 * 1024)
            var headerEnded = false
            val hdrAccum = ByteArrayOutputStream(1024)
            val deadline = tStart + timeoutMs.toLong()
            while (SystemClock.elapsedRealtime() < deadline && dlBytes < maxDlBytes) {
                val remain = (maxDlBytes - dlBytes).coerceAtMost(buf.size.toLong()).toInt()
                val n = try { inp.read(buf, 0, if (headerEnded) remain else buf.size) } catch (_: Throwable) { -1 }
                if (n <= 0) break
                if (!headerEnded) {
                    hdrAccum.write(buf, 0, n)
                    val cur = hdrAccum.toByteArray()
                    val split = findHeaderEnd(cur)
                    if (split >= 0) {
                        headerEnded = true
                        dlBytes += (cur.size - split).toLong().coerceAtMost(maxDlBytes)
                    }
                } else {
                    dlBytes += n.toLong()
                }
            }
            val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(40L)) / 1000.0
            if (dlBytes >= 1024L) {
                dlKbps = (dlBytes / 1024.0) / elapsedSec
            }
        } catch (_: Throwable) {
        } finally {
            try { dlSock?.close() } catch (_: Throwable) {}
        }

        if (dlKbps <= 0.5) {
            return SpeedFlowResult(false, 0.0, 0.0, dlBytes, 0L, "Zero Config DL")
        }

        // 2. Upload via HTTP CONNECT -> speed.cloudflare.com:443/__up
        var ulKbps = 0.0
        var ulBytes = 0L
        if (maxUlBytes > 0L) {
            var ulSock: Socket? = null
            try {
                val payloadSize = maxUlBytes.toInt()
                val chunkBuf = ByteArray(8192) { 0x42 }
                val tunnel = openHttpConnectTunnel(httpPort, "speed.cloudflare.com", 443, timeoutMs)
                val (ssl, _) = upgradeToTls(tunnel, "speed.cloudflare.com", timeoutMs)
                ulSock = ssl
                val hdr = "POST /__up HTTP/1.1\r\nHost: speed.cloudflare.com\r\nContent-Length: $payloadSize\r\nContent-Type: application/octet-stream\r\nConnection: close\r\n\r\n"
                val tStart = SystemClock.elapsedRealtime()
                val out = ssl.getOutputStream()
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                var sent = 0
                while (sent < payloadSize) {
                    val toSend = minOf(chunkBuf.size, payloadSize - sent)
                    out.write(chunkBuf, 0, toSend)
                    sent += toSend
                }
                out.flush()
                val resp = readHttpHead(ssl.getInputStream(), 1024)
                if (resp.startsWith("HTTP/")) {
                    ulBytes = sent.toLong()
                    val elapsedSec = ((SystemClock.elapsedRealtime() - tStart).coerceAtLeast(40L)) / 1000.0
                    ulKbps = (ulBytes / 1024.0) / elapsedSec
                }
            } catch (_: Throwable) {
            } finally {
                try { ulSock?.close() } catch (_: Throwable) {}
            }
        }

        return SpeedFlowResult(
            ok = true,
            downloadKbps = dlKbps,
            uploadKbps = ulKbps,
            dlBytes = dlBytes,
            ulBytes = ulBytes,
            note = "Config ↓${"%.0f".format(Locale.US, dlKbps)} ↑${"%.0f".format(Locale.US, ulKbps)} KB/s"
        )
    }

    private fun openHttpConnectTunnel(httpPort: Int, targetHost: String, targetPort: Int, timeoutMs: Int): Socket {
        val s = Socket()
        s.tcpNoDelay = true
        s.soTimeout = timeoutMs
        s.connect(InetSocketAddress("127.0.0.1", httpPort), timeoutMs)
        val req = "CONNECT $targetHost:$targetPort HTTP/1.1\r\nHost: $targetHost:$targetPort\r\n\r\n"
        s.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
        s.getOutputStream().flush()
        val resp = readHttpHead(s.getInputStream(), 1024)
        if (!resp.contains(" 200")) {
            try { s.close() } catch (_: Throwable) {}
            throw IllegalStateException("CONNECT failed")
        }
        return s
    }

    private fun defaultSniForPlatform(platform: String): String = when (normalizeCdnKey(platform)) {
        "AKAMAI" -> "a248.e.akamai.net"
        "FASTLY_RAILWAY" -> "global.ssl.fastly.net"
        "CLOUDFRONT" -> "d111111abcdef8.cloudfront.net"
        "GCORE" -> "gcore.com"
        "ARVAN" -> "arvancloud.ir"
        "BUNNY" -> "bunny.net"
        "GOOGLE_GCP" -> "www.google.com"
        "AZURE" -> "azure.microsoft.com"
        else -> "speed.cloudflare.com"
    }

    private fun readHttpHead(inp: InputStream, maxBytes: Int): String {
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
