package com.alan.ripdpi.core

import kotlinx.coroutines.delay
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Protocol
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.random.Random

data class ProbeVerdict(
    val ok: Boolean,
    val latencyMs: Long,
    val httpCode: Int = 0,
    val fatalUpstreamError: Boolean = false,
    val reason: String = ""
)

data class QualificationVerdict(
    val fullyQualified: Boolean,
    val softReachable: Boolean,
    val latencyMs: Long,
    val uploadPassed: Boolean,
    val endurancePassed: Boolean,
    val reason: String = ""
) {
        val ok: Boolean get() = fullyQualified
    }

data class EgressGeoInfo(
    val ip: String,
    val countryCode: String
)

// ALAN_V300:full_ip_details_model
data class FullIpDetails(
    val ok: Boolean = false,
    val ip: String = "—",
    val countryCode: String = "UN",
    val countryNameEn: String = "Unknown",
    val countryNameFa: String = "نامشخص",
    val flagEmoji: String = "🌐",
    val region: String = "—",
    val city: String = "—",
    val continent: String = "—",
    val isp: String = "—",
    val org: String = "—",
    val asn: String = "—",
    val timezone: String = "—",
    val coordinates: String = "—",
    val source: String = "—",
    val viaProxy: Boolean = false,
    val error: String = ""
)

data class LaneGeoPingResult(
    val ok: Boolean,
    val latencyMs: Int,
    val egressIp: String = "",
    val countryCode: String = "UN",
    val detail: String = ""
)

object TunnelStreamVerifier {
    // ALAN_V290_HOTFIX:error_classifier_v2
    fun classifyNetworkError(t: Throwable): String {
        val msg = (t.message ?: "").lowercase()
        val cls = t.javaClass.simpleName
        return when {
            t is java.net.SocketTimeoutException || msg.contains("timeout") || msg.contains("timed out") -> "TIMEOUT"
            t is javax.net.ssl.SSLHandshakeException ||
                t is javax.net.ssl.SSLException ||
                msg.contains("alert") ||
                msg.contains("decode_error") ||
                msg.contains("protocol_version") -> "TLS_ALERT($cls)"
            t is java.io.EOFException || msg.contains("reset") || msg.contains("econnreset") || msg.contains("broken pipe") -> "RST"
            else -> cls
        }
    }

    private val sharedBaseClient: OkHttpClient by lazy {
        val disp = Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 64
        }
        OkHttpClient.Builder()
            .dispatcher(disp)
            .retryOnConnectionFailure(false)
            .build()
    }

    private const val URL_GSTATIC_204 = "https://www.gstatic.com/generate_204"
    private const val URL_YOUTUBE_204 = "https://www.youtube.com/generate_204"
    private const val URL_CF_HTTP_204 = "http://cp.cloudflare.com/generate_204"
    private const val URL_CF_TRACE = "https://cloudflare.com/cdn-cgi/trace"
    private const val URL_IPWHO = "https://ipwho.is/"
    private const val URL_IPIFY_JSON = "http://api.ipify.org?format=json"

    fun tcpReachabilityCheck(
        host: String,
        port: Int,
        timeoutMs: Int = 1800,
        protectSocket: ((Socket) -> Boolean)? = null
    ): Long {
        val sock = Socket()
        val t0 = System.nanoTime()
        return try {
            protectSocket?.invoke(sock)
            sock.connect(InetSocketAddress(host, port), timeoutMs)
            ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
        } catch (_: Throwable) {
            -1L
        } finally {
            try {
                sock.close()
            } catch (_: Throwable) {
            }
        }
    }

    fun multiSampleTcpPreflight(
        host: String,
        port: Int,
        attempts: Int = 2,
        timeoutMs: Int = 1100,
        protectSocket: ((Socket) -> Boolean)? = null
    ): Long {
        var bestRtt = Long.MAX_VALUE
        val count = attempts.coerceIn(1, 3)
        for (i in 0 until count) {
            val rtt = tcpReachabilityCheck(host, port, timeoutMs, protectSocket)
            if (rtt in 1 until bestRtt) {
                bestRtt = rtt
                if (rtt < 220L) break
            }
        }
        return if (bestRtt == Long.MAX_VALUE) -1L else bestRtt
    }

    private fun buildIsolatedProxyClient(
        httpPort: Int,
        timeoutMs: Long,
        keepAliveConnections: Int = 2,
        forceHttp1: Boolean = false
    ): OkHttpClient {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", httpPort))
        val b = sharedBaseClient.newBuilder()
            .proxy(proxy)
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1200L, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionPool(ConnectionPool(keepAliveConnections, 15, TimeUnit.SECONDS))
        if (forceHttp1) {
            b.protocols(listOf(Protocol.HTTP_1_1))
        }
        return b.build()
    }

    private fun shutdownClient(client: OkHttpClient) {
        try {
            // ONLY evict this isolated client's dedicated ConnectionPool; NEVER cancel or shutdown the shared Dispatcher!
            client.connectionPool.evictAll()
        } catch (_: Throwable) {
        }
    }

    fun fastProbe(httpPort: Int, timeoutMs: Long = 2400L): ProbeVerdict {
        val client = buildIsolatedProxyClient(httpPort, timeoutMs, keepAliveConnections = 1)
        try {
            for (u in listOf("http://cp.cloudflare.com/generate_204", "http://connectivitycheck.gstatic.com/generate_204", "https://www.gstatic.com/generate_204")) {
                val t0 = System.nanoTime()
                try {
                    val req = Request.Builder().url(u).header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0").get().build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.code == 204 || resp.code == 200) {
                            return ProbeVerdict(true, ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L), resp.code)
                        }
                    }
                } catch (_: Throwable) {}
            }
            return ProbeVerdict(false, -1L, 0)
        } finally {
            shutdownClient(client)
        }
    }


    fun checkGeminiAccess(httpPort: Int, timeoutMs: Long = 4500L): Pair<Boolean, String> {
        val client = sharedBaseClient.newBuilder()
            .proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", httpPort)))
            .connectTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
        return try {
            val apiReq = okhttp3.Request.Builder()
                .url("https://generativelanguage.googleapis.com/\$discovery/rest?version=v1beta")
                .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                .get()
                .build()
            var apiCode = 0
            var blocked = false
            client.newCall(apiReq).execute().use { resp ->
                apiCode = resp.code
                val bodyLow = resp.body?.string().orEmpty().take(800).lowercase(java.util.Locale.US)
                if (bodyLow.contains("user location is not supported") || apiCode == 403 || apiCode == 451) {
                    blocked = true
                }
            }
            if (blocked) return false to "BLOCKED_REGION"

            val webReq = okhttp3.Request.Builder()
                .url("https://gemini.google.com/app")
                .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                .get()
                .build()
            client.newCall(webReq).execute().use { resp ->
                val loc = resp.header("Location").orEmpty().lowercase(java.util.Locale.US)
                if (loc.contains("faq") || loc.contains("unsupported") || resp.code == 451) {
                    return false to "BLOCKED_REGION"
                }
                if (apiCode == 200) return true to "OK"
                false to "HTTP_${resp.code}"
            }
        } catch (_: Throwable) {
            false to "UNREACHABLE"
        }
    }

    suspend fun runFullQualification(
        httpPort: Int,
        verifyUploadStream: Boolean,
        requireYoutube6s: Boolean,
        isCancelled: () -> Boolean = { false }
    ): QualificationVerdict {
        val client = buildIsolatedProxyClient(httpPort, timeoutMs = 4200L, keepAliveConnections = 4)
        try {
            if (isCancelled()) {
                return QualificationVerdict(false, false, -1L, false, false, "Cancelled")
            }

            var initial = singleGet(client, URL_YOUTUBE_204)
            if (!initial.ok && !initial.fatalUpstreamError && !requireYoutube6s) {
                initial = singleGet(client, URL_GSTATIC_204)
            }
            if (!initial.ok) {
                return QualificationVerdict(
                    fullyQualified = false,
                    softReachable = false,
                    latencyMs = -1L,
                    uploadPassed = false,
                    endurancePassed = false,
                    reason = initial.reason.ifBlank { "Initial TLS handshake failed" }
                )
            }

            val baseLatency = initial.latencyMs
            var uploadOk = true

            if (verifyUploadStream) {
                for (round in 1..3) {
                    if (isCancelled()) {
                        return QualificationVerdict(false, true, baseLatency, false, false, "Cancelled")
                    }
                    val pad4k = generateRandomHex4KB()
                    val upRes = singleGet(
                        client = client,
                        url = URL_GSTATIC_204,
                        extraHeaders = mapOf(
                            "X-Stream-Pad" to pad4k,
                            "X-Stream-Round" to round.toString()
                        )
                    )
                    if (!upRes.ok) {
                        uploadOk = false
                        return QualificationVerdict(
                            fullyQualified = false,
                            softReachable = true,
                            latencyMs = baseLatency,
                            uploadPassed = false,
                            endurancePassed = false,
                            reason = "Upload stream stalled at round $round"
                        )
                    }
                }
            }

            var enduranceOk = true
            if (requireYoutube6s) {
                val startMark = System.currentTimeMillis()
                val waitTo25 = (2500L - (System.currentTimeMillis() - startMark)).coerceAtLeast(100L)
                delay(waitTo25)
                if (isCancelled()) {
                    return QualificationVerdict(false, true, baseLatency, uploadOk, false, "Cancelled")
                }

                val midCheck = singleGet(client, URL_YOUTUBE_204)
                if (!midCheck.ok) {
                    enduranceOk = false
                    return QualificationVerdict(
                        fullyQualified = false,
                        softReachable = true,
                        latencyMs = baseLatency,
                        uploadPassed = uploadOk,
                        endurancePassed = false,
                        reason = "Mid-stream reset at 2.5s"
                    )
                }

                val waitTo54 = (5400L - (System.currentTimeMillis() - startMark)).coerceAtLeast(100L)
                delay(waitTo54)
                if (isCancelled()) {
                    return QualificationVerdict(false, true, baseLatency, uploadOk, false, "Cancelled")
                }

                val endCheck = singleGet(client, URL_YOUTUBE_204)
                if (!endCheck.ok) {
                    enduranceOk = false
                    return QualificationVerdict(
                        fullyQualified = false,
                        softReachable = true,
                        latencyMs = baseLatency,
                        uploadPassed = uploadOk,
                        endurancePassed = false,
                        reason = "Secondary DPI reset at 5.4s"
                    )
                }
            }

            return QualificationVerdict(
                fullyQualified = true,
                softReachable = true,
                latencyMs = baseLatency,
                uploadPassed = uploadOk,
                endurancePassed = enduranceOk,
                reason = "Verified"
            )
        } finally {
            shutdownClient(client)
        }
    }

    fun resolveEgressEndpoint(httpPort: Int): EgressGeoInfo {
        val client = sharedBaseClient.newBuilder()
            .proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", httpPort)))
            .connectTimeout(4000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(4000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()

        fun buildGeo(ipRaw: String, ccRaw: String): EgressGeoInfo {
            val ipClean = ipRaw.trim().ifBlank { "—" }
            var cc = ccRaw.trim().uppercase(java.util.Locale.US)
            if (cc == "UK") cc = "GB"
            if (cc.length != 2 || cc == "XX") cc = "UN"
            val spec = com.alan.ripdpi.model.CountryPaletteRegistry.resolveByCode(cc)
            return EgressGeoInfo(ip = ipClean, countryCode = cc)
        }

        // 1. api.country.is
        try {
            val r1 = okhttp3.Request.Builder().url("https://api.country.is/").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r1).execute().use { resp ->
                if (resp.isSuccessful) {
                    val j = org.json.JSONObject(resp.body?.string().orEmpty())
                    val ip = j.optString("ip", "").trim()
                    val cc = j.optString("country", "").trim()
                    if (ip.isNotEmpty() && cc.isNotEmpty()) return buildGeo(ip, cc)
                }
            }
        } catch (_: Throwable) {}

        // 2. ipwho.is
        try {
            val r2 = okhttp3.Request.Builder().url("https://ipwho.is/").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r2).execute().use { resp ->
                if (resp.isSuccessful) {
                    val j = org.json.JSONObject(resp.body?.string().orEmpty())
                    val ip = j.optString("ip", "").trim()
                    if (j.optBoolean("success", true) && ip.isNotEmpty()) {
                        return buildGeo(ip, j.optString("country_code", ""))
                    }
                }
            }
        } catch (_: Throwable) {}

        // 3. ipinfo.io
        try {
            val r3 = okhttp3.Request.Builder().url("https://ipinfo.io/json").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r3).execute().use { resp ->
                if (resp.isSuccessful) {
                    val j = org.json.JSONObject(resp.body?.string().orEmpty())
                    val ip = j.optString("ip", "").trim()
                    if (ip.isNotEmpty()) return buildGeo(ip, j.optString("country", ""))
                }
            }
        } catch (_: Throwable) {}

        // 4. ip-api.com
        try {
            val r4 = okhttp3.Request.Builder().url("http://ip-api.com/json/?fields=status,country,countryCode,query").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r4).execute().use { resp ->
                if (resp.isSuccessful) {
                    val j = org.json.JSONObject(resp.body?.string().orEmpty())
                    val ip = j.optString("query", "").trim()
                    if (ip.isNotEmpty()) return buildGeo(ip, j.optString("countryCode", ""))
                }
            }
        } catch (_: Throwable) {}

        // 5. cloudflare cdn-cgi/trace
        try {
            val r5 = okhttp3.Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r5).execute().use { resp ->
                if (resp.isSuccessful) {
                    val kv = HashMap<String, String>()
                    resp.body?.string().orEmpty().lineSequence().forEach { ln ->
                        if (ln.contains("=")) {
                            val k = ln.substringBefore("=").trim()
                            val v = ln.substringAfter("=").trim()
                            kv[k] = v
                        }
                    }
                    val ip = kv["ip"].orEmpty()
                    if (ip.isNotEmpty()) return buildGeo(ip, kv["loc"].orEmpty())
                }
            }
        } catch (_: Throwable) {}

        // 6. api.ipify.org
        try {
            val r6 = okhttp3.Request.Builder().url("https://api.ipify.org?format=json").header("User-Agent", "Mozilla/5.0").get().build()
            client.newCall(r6).execute().use { resp ->
                if (resp.isSuccessful) {
                    val ip = org.json.JSONObject(resp.body?.string().orEmpty()).optString("ip", "").trim()
                    if (ip.isNotEmpty()) return buildGeo(ip, "UN")
                }
            }
        } catch (_: Throwable) {}

        return EgressGeoInfo(ip = "—", countryCode = "UN")
    }

    fun resolveEgressIp(httpPort: Int): String = resolveEgressEndpoint(httpPort).ip

    // ALAN_V300:fetch_full_ip_details
    fun fetchFullIpDetails(httpPort: Int, useProxy: Boolean, timeoutMs: Long = 5200L): FullIpDetails {
        val builder = sharedBaseClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 1500L, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .connectionPool(ConnectionPool(1, 10, TimeUnit.SECONDS))
        if (useProxy && httpPort > 0) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", httpPort)))
        }
        val client = builder.build()

        fun normCode(raw: String): String {
            val c = raw.trim().uppercase(java.util.Locale.US)
            return when {
                c == "UK" -> "GB"
                c.length == 2 && c != "XX" -> c
                else -> "UN"
            }
        }

        try {
            // 1. ipwho.is (rich JSON over HTTPS)
            try {
                val r = Request.Builder().url("https://ipwho.is/").header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0").get().build()
                client.newCall(r).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string().orEmpty())
                        val ip = j.optString("ip", "").trim()
                        if (j.optBoolean("success", true) && ip.isNotEmpty()) {
                            val cc = normCode(j.optString("country_code", ""))
                            val spec = com.alan.ripdpi.model.CountryPaletteRegistry.resolveByCode(cc)
                            val conn = j.optJSONObject("connection")
                            val tz = j.optJSONObject("timezone")
                            val lat = j.optDouble("latitude", Double.NaN)
                            val lon = j.optDouble("longitude", Double.NaN)
                            val coords = if (!lat.isNaN() && !lon.isNaN()) {
                                String.format(java.util.Locale.US, "%.3f, %.3f", lat, lon)
                            } else "—"
                            val asnNum = conn?.optInt("asn", 0) ?: 0
                            val tzId = tz?.optString("id", "").orEmpty()
                            val tzUtc = tz?.optString("utc", "").orEmpty()
                            return FullIpDetails(
                                ok = true,
                                ip = ip,
                                countryCode = cc,
                                countryNameEn = j.optString("country", spec.nameFa).ifBlank { spec.nameFa },
                                countryNameFa = spec.nameFa,
                                flagEmoji = spec.flagEmoji,
                                region = j.optString("region", "—").ifBlank { "—" },
                                city = j.optString("city", "—").ifBlank { "—" },
                                continent = j.optString("continent", "—").ifBlank { "—" },
                                isp = conn?.optString("isp", "—").orEmpty().ifBlank { "—" },
                                org = conn?.optString("org", "—").orEmpty().ifBlank { "—" },
                                asn = if (asnNum > 0) "AS$asnNum" else "—",
                                timezone = if (tzId.isNotBlank()) "$tzId ($tzUtc)".trim() else "—",
                                coordinates = coords,
                                source = "ipwho.is",
                                viaProxy = useProxy
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}

            // 2. ip-api.com (rich JSON fallback)
            try {
                val r = Request.Builder()
                    .url("http://ip-api.com/json/?fields=status,country,countryCode,regionName,city,lat,lon,timezone,isp,org,as,query")
                    .header("User-Agent", "Mozilla/5.0").get().build()
                client.newCall(r).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string().orEmpty())
                        val ip = j.optString("query", "").trim()
                        if (ip.isNotEmpty()) {
                            val cc = normCode(j.optString("countryCode", ""))
                            val spec = com.alan.ripdpi.model.CountryPaletteRegistry.resolveByCode(cc)
                            val lat = j.optDouble("lat", Double.NaN)
                            val lon = j.optDouble("lon", Double.NaN)
                            val coords = if (!lat.isNaN() && !lon.isNaN()) {
                                String.format(java.util.Locale.US, "%.3f, %.3f", lat, lon)
                            } else "—"
                            return FullIpDetails(
                                ok = true,
                                ip = ip,
                                countryCode = cc,
                                countryNameEn = j.optString("country", spec.nameFa).ifBlank { spec.nameFa },
                                countryNameFa = spec.nameFa,
                                flagEmoji = spec.flagEmoji,
                                region = j.optString("regionName", "—").ifBlank { "—" },
                                city = j.optString("city", "—").ifBlank { "—" },
                                isp = j.optString("isp", "—").ifBlank { "—" },
                                org = j.optString("org", "—").ifBlank { "—" },
                                asn = j.optString("as", "—").substringBefore(" ").ifBlank { "—" },
                                timezone = j.optString("timezone", "—").ifBlank { "—" },
                                coordinates = coords,
                                source = "ip-api.com",
                                viaProxy = useProxy
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}

            // 3. ipinfo.io
            try {
                val r = Request.Builder().url("https://ipinfo.io/json").header("User-Agent", "Mozilla/5.0").get().build()
                client.newCall(r).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string().orEmpty())
                        val ip = j.optString("ip", "").trim()
                        if (ip.isNotEmpty()) {
                            val cc = normCode(j.optString("country", ""))
                            val spec = com.alan.ripdpi.model.CountryPaletteRegistry.resolveByCode(cc)
                            val orgFull = j.optString("org", "—")
                            val asnTok = if (orgFull.startsWith("AS")) orgFull.substringBefore(" ") else "—"
                            return FullIpDetails(
                                ok = true,
                                ip = ip,
                                countryCode = cc,
                                countryNameEn = cc,
                                countryNameFa = spec.nameFa,
                                flagEmoji = spec.flagEmoji,
                                region = j.optString("region", "—").ifBlank { "—" },
                                city = j.optString("city", "—").ifBlank { "—" },
                                isp = orgFull.substringAfter(" ", orgFull).ifBlank { "—" },
                                org = orgFull.ifBlank { "—" },
                                asn = asnTok,
                                timezone = j.optString("timezone", "—").ifBlank { "—" },
                                coordinates = j.optString("loc", "—").ifBlank { "—" },
                                source = "ipinfo.io",
                                viaProxy = useProxy
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}

            // 4. Cloudflare trace fallback
            try {
                val r = Request.Builder().url(URL_CF_TRACE).header("User-Agent", "Mozilla/5.0").get().build()
                client.newCall(r).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val kv = HashMap<String, String>()
                        resp.body?.string().orEmpty().lineSequence().forEach { ln ->
                            if (ln.contains("=")) kv[ln.substringBefore("=").trim()] = ln.substringAfter("=").trim()
                        }
                        val ip = kv["ip"].orEmpty()
                        if (ip.isNotEmpty()) {
                            val cc = normCode(kv["loc"].orEmpty())
                            val spec = com.alan.ripdpi.model.CountryPaletteRegistry.resolveByCode(cc)
                            return FullIpDetails(
                                ok = true,
                                ip = ip,
                                countryCode = cc,
                                countryNameEn = cc,
                                countryNameFa = spec.nameFa,
                                flagEmoji = spec.flagEmoji,
                                city = kv["colo"].orEmpty().ifBlank { "—" },
                                source = "cloudflare-trace",
                                viaProxy = useProxy
                            )
                        }
                    }
                }
            } catch (_: Throwable) {}

            return FullIpDetails(ok = false, viaProxy = useProxy, error = "عدم دریافت پاسخ از سرویس‌های استعلام IP")
        } finally {
            shutdownClient(client)
        }
    }

    private fun singleGet(
        client: OkHttpClient,
        url: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): ProbeVerdict {
        val t0 = System.nanoTime()
        return try {
            val rb = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .header("Cache-Control", "no-cache")
                .get()
            for ((k, v) in extraHeaders) {
                rb.header(k, v)
            }
            client.newCall(rb.build()).execute().use { resp ->
                val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                val code = resp.code
                if (false) {
                    return ProbeVerdict(
                        ok = false,
                        latencyMs = ms,
                        httpCode = code,
                        fatalUpstreamError = false,
                        reason = "HTTP $code upstream error"
                    )
                }
                val valid = code in 200..299
                ProbeVerdict(
                    ok = valid,
                    latencyMs = ms,
                    httpCode = code,
                    fatalUpstreamError = false,
                    reason = if (valid) "HTTP $code" else "Unexpected HTTP $code"
                )
            }
        } catch (e: Throwable) {
            val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            ProbeVerdict(
                ok = false,
                latencyMs = ms,
                httpCode = 0,
                fatalUpstreamError = false,
                reason = e.javaClass.simpleName
            )
        }
    }

    private fun generateRandomHex4KB(): String {
        val raw = Random.nextBytes(2048)
        val hexChars = "0123456789abcdef"
        val out = CharArray(4096)
        for (i in raw.indices) {
            val b = raw[i].toInt() and 0xFF
            out[i * 2] = hexChars[b ushr 4]
            out[i * 2 + 1] = hexChars[b and 0x0F]
        }
        return String(out)
    }

    fun quickUploadCheck(httpPort: Int, timeoutMs: Long = 1800L): Pair<Boolean, Double> {
        val client = sharedBaseClient.newBuilder()
            .proxy(java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", httpPort)))
            .connectTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs + 500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
        return try {
            val payload = ByteArray(4096).also { kotlin.random.Random.nextBytes(it) }
            val req = okhttp3.Request.Builder()
                .url("https://www.gstatic.com/generate_204")
                .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                .header("Content-Type", "application/octet-stream")
                .post(okhttp3.RequestBody.create(null, payload))
                .build()
            val t0 = System.nanoTime()
            client.newCall(req).execute().use { resp ->
                val ok = resp.code in listOf(200, 204, 405)
                val dt = (((System.nanoTime() - t0) / 1_000_000_000.0)).coerceAtLeast(0.02)
                ok to if (ok) ((payload.size / 1024.0) / dt) else 0.0
            }
        } catch (_: Throwable) {
            false to 0.0
        }
    }

    fun probeTunnelAndGeo(httpPort: Int, timeoutMs: Long = 2600L, fetchGeo: Boolean = true): LaneGeoPingResult {
        val client = buildIsolatedProxyClient(httpPort, timeoutMs, keepAliveConnections = 2, forceHttp1 = true)
        val probeUrls = listOf(
            URL_GSTATIC_204,
            "http://connectivitycheck.gstatic.com/generate_204",
            URL_CF_HTTP_204,
            URL_YOUTUBE_204
        )
        var firstRtt = -1
        var warmedRtt = -1
        var hitUrl = ""
        var lastErr = "Timeout"
        try {
            for (u in probeUrls) {
                val t0 = System.nanoTime()
                try {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                        .header("Cache-Control", "no-cache")
                        .get()
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                        if (resp.code == 204 || resp.code == 200) {
                            firstRtt = ms
                            hitUrl = u
                        } else {
                            lastErr = "HTTP ${resp.code}"
                        }
                    }
                    if (firstRtt > 0) break
                } catch (t: Throwable) { // ALAN_V290_P3:probe_err_cls
                    lastErr = classifyNetworkError(t)
                }
            }
            if (firstRtt <= 0) {
                return LaneGeoPingResult(ok = false, latencyMs = 0, detail = lastErr)
            }

            try {
                val confirmUrl = if (hitUrl.startsWith("http://")) URL_GSTATIC_204 else hitUrl
                val t1 = System.nanoTime()
                val req2 = Request.Builder()
                    .url(confirmUrl)
                    .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()
                client.newCall(req2).execute().use { resp ->
                    val ms2 = ((System.nanoTime() - t1) / 1_000_000L).toInt().coerceAtLeast(1)
                    if (resp.code == 204 || resp.code == 200) {
                        warmedRtt = ms2
                    }
                }
            } catch (_: Throwable) {
            }

            val realisticPing = if (warmedRtt > 0) {
                ((warmedRtt * 0.65) + (firstRtt * 0.35)).toInt().coerceAtLeast(warmedRtt.coerceAtLeast(1))
            } else {
                firstRtt
            }

            var egressIp = ""
            var cc = "UN"
            if (fetchGeo) {
                try {
                    val traceReq = Request.Builder()
                        .url(URL_CF_TRACE)
                        .header("User-Agent", "Mozilla/5.0")
                        .get()
                        .build()
                    client.newCall(traceReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val txt = resp.body?.string().orEmpty()
                            for (ln in txt.lineSequence()) {
                                val k = ln.substringBefore("=").trim()
                                val v = ln.substringAfter("=").trim()
                                if (k == "ip" && v.isNotEmpty()) egressIp = v
                                if (k == "loc" && v.length == 2) cc = v.uppercase(java.util.Locale.US)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                if (cc == "UN" || cc.isBlank()) {
                    try {
                        val geoReq = Request.Builder()
                            .url("https://api.country.is/")
                            .header("User-Agent", "Mozilla/5.0")
                            .get()
                            .build()
                        client.newCall(geoReq).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val j = JSONObject(resp.body?.string().orEmpty())
                                val ipVal = j.optString("ip", "").trim()
                                val cVal = j.optString("country", "").trim()
                                if (ipVal.isNotEmpty()) egressIp = ipVal
                                if (cVal.length == 2) cc = cVal.uppercase(java.util.Locale.US)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            }

            return LaneGeoPingResult(
                ok = true,
                latencyMs = realisticPing,
                egressIp = egressIp,
                countryCode = cc,
                detail = if (warmedRtt > 0) "OK (${warmedRtt}ms/${firstRtt}ms)" else "OK (${firstRtt}ms)"
            )
        } finally {
            shutdownClient(client)
        }
    }

    data class DownloadCheckResult(
        val ok: Boolean,
        val bytesRead: Int,
        val kbps: Float,
        val reason: String
    )

    data class UploadCheckResult(
        val ok: Boolean,
        val bytesSent: Int,
        val kbps: Float,
        val reason: String
    )

    fun measureSustainedDownloadKbps(httpPort: Int, timeoutMs: Long = 5200L): DownloadCheckResult {
        val urls = listOf(
            "https://ajax.googleapis.com/ajax/libs/jquery/3.7.1/jquery.min.js",
            "https://cdn.jsdelivr.net/npm/bootstrap@5.3.3/dist/css/bootstrap.min.css",
            "https://speed.cloudflare.com/__down?bytes=163840",
            "https://www.gstatic.com/webp/gallery/1.jpg"
        )
        val client = buildIsolatedProxyClient(httpPort, timeoutMs, keepAliveConnections = 1, forceHttp1 = true)
        var lastErr = "Download Stalled"
        try {
            for (u in urls) {
                try {
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                        .header("Accept-Encoding", "identity")
                        .header("Connection", "close")
                        .get()
                        .build()
                    val t0 = System.nanoTime()
                    var total = 0
                    val targetBytes = 163840
                    client.newCall(req).execute().use { resp ->
                        if (resp.code !in 200..299) {
                            lastErr = "HTTP ${resp.code}"
                            return@use
                        }
                        val bodyStream = resp.body?.byteStream() ?: return@use
                        val buf = ByteArray(16384)
                        while (total < targetBytes) {
                            val n = bodyStream.read(buf)
                            if (n <= 0) break
                            total += n
                        }
                    }
                    if (total >= 24576) {
                        val elapsedSec = ((System.nanoTime() - t0) / 1_000_000_000.0).coerceAtLeast(0.04)
                        val kbps = ((total / 1024.0) / elapsedSec).toFloat()
                        val kbRead = total / 1024
                        return DownloadCheckResult(
                            ok = true,
                            bytesRead = total,
                            kbps = kbps,
                            reason = "DL ${kbRead}KB @ ${String.format(java.util.Locale.US, "%.1f", kbps)}KB/s"
                        )
                    } else if (total > 0) { // ALAN_V290_P3:dl_err_cls
                        lastErr = "STALL_AT_${total / 1024}KB"
                    }
                } catch (t: Throwable) {
                    lastErr = "DL_${classifyNetworkError(t)}"
                }
            }
            return DownloadCheckResult(false, 0, 0f, lastErr)
        } finally {
            shutdownClient(client)
        }
    }

    fun measureAccurateUploadKbps(httpPort: Int, timeoutMs: Long = 5200L): UploadCheckResult {
        val targets = listOf(
            "https://speed.cloudflare.com/__up" to 131072,
            "https://postman-echo.com/post" to 65536,
            "https://httpbin.org/post" to 65536,
            "https://www.gstatic.com/generate_204" to 32768
        )
        val mediaType = "application/octet-stream".toMediaType()
        val client = buildIsolatedProxyClient(httpPort, timeoutMs, keepAliveConnections = 1, forceHttp1 = true)
        var lastErr = "Upload failed"
        try {
            for ((u, sz) in targets) {
                try {
                    val payload = ByteArray(sz).also { Random.nextBytes(it) }
                    val reqBody = payload.toRequestBody(mediaType)
                    val req = Request.Builder()
                        .url(u)
                        .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                        .header("Connection", "close")
                        .post(reqBody)
                        .build()
                    val t0 = System.nanoTime()
                    client.newCall(req).execute().use { resp ->
                        if (resp.code in 200..299 || resp.code == 405) {
                            val elapsedSec = ((System.nanoTime() - t0) / 1_000_000_000.0).coerceAtLeast(0.04)
                            val kbps = ((payload.size / 1024.0) / elapsedSec).toFloat()
                            return UploadCheckResult(
                                ok = true,
                                bytesSent = payload.size,
                                kbps = kbps,
                                reason = "UL ${payload.size / 1024}KB @ ${String.format(java.util.Locale.US, "%.1f", kbps)}KB/s"
                            )
                        } else {
                            lastErr = "Upload HTTP ${resp.code}"
                        }
                    }
                } catch (t: Throwable) { // ALAN_V290_P3:ul_err_cls
                    lastErr = "UL_${classifyNetworkError(t)}"
                }
            }
            return UploadCheckResult(false, 0, 0f, lastErr)
        } finally {
            shutdownClient(client)
        }
    }

}
