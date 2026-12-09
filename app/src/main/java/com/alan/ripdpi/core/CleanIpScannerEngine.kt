package com.alan.ripdpi.core
import java.net.Inet6Address
import java.math.BigInteger

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.alan.ripdpi.model.CountryPaletteRegistry
import com.alan.ripdpi.ui.CleanIpHit
import com.alan.ripdpi.ui.ProfileItem
import com.alan.ripdpi.vpn.AlanVpnService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import kotlin.math.abs
import kotlin.random.Random

class CleanIpScannerEngine(context: Context) {

    companion object {
        fun isSubscriptionAnnouncementOrFakeNode(item: com.alan.ripdpi.ui.ProfileItem): Boolean {
            val n = item.name.lowercase(java.util.Locale.ROOT)
            val h = item.host.lowercase(java.util.Locale.ROOT).trim()
            if (item.port <= 1 || h in setOf("0.0.0.0", "127.0.0.1", "localhost", "1.1.1.1", "::")) return true
            return (n.contains("اطلاعیه") || n.contains("نود اتصال نیست")) && item.name.contains("[")
        }
        const val DEFAULT_GITHUB_SUBNETS_URL =
            "https://raw.githubusercontent.com/DrAlanK/Alan-RIP-Dpi-Android/main/subnets.txt"

        // Updated 12 SEED_CLEAN_IPS from clean_ip_3.py
        val SEED_CLEAN_IPS: List<String> = listOf(
            "172.64.154.159",
            "172.64.155.88",
            "172.66.40.212",
            "172.66.43.118",
            "172.66.44.110",
            "104.18.32.47",
            "104.18.40.122",
            "104.19.144.33",
            "162.159.135.42",
            "162.159.140.98",
            "188.114.96.3",
            "188.114.97.3"
        )

        // Updated 23 ACTIVE_EDGE_SUBNETS (/24) from clean_ip_3.py
        
        
        const val DEFAULT_CATEGORIZED_SUBNETS_RAW: String = """# Alan-RIP-Dpi v2.3.0 Categorized Global Edge & CDN IPv4 Database
# Each [TAG] block is parsed automatically by the app from GitHub Raw into the Datacenter Dropdown.

[CLOUDFLARE]
173.245.48.0/20
103.21.244.0/22
103.22.200.0/22
103.31.4.0/22
141.101.64.0/18
108.162.192.0/18
190.93.240.0/20
188.114.96.0/20
197.234.240.0/22
198.41.128.0/17
162.158.0.0/15
162.159.0.0/16
104.16.0.0/13
104.24.0.0/14
172.64.0.0/13
172.64.148.0/24
172.64.150.0/24
172.64.152.0/24
172.64.154.0/24
172.64.155.0/24
172.64.156.0/24
172.64.158.0/24
172.66.40.0/24
172.66.43.0/24
172.67.0.0/16
131.0.72.0/22

[AKAMAI]
23.32.0.0/11
23.64.0.0/14
23.192.0.0/11
104.64.0.0/10
184.24.0.0/13
184.50.0.0/15
184.84.0.0/14
2.16.0.0/13
95.100.0.0/15
96.6.0.0/15
96.16.0.0/15
173.222.0.0/15
172.224.0.0/12
69.192.0.0/16
72.246.0.0/15
88.221.0.0/16
92.122.0.0/15
118.214.0.0/16
23.0.0.0/12

[FASTLY_RAILWAY]
66.33.22.0/24
151.101.0.0/16
199.232.0.0/16
146.75.0.0/17
23.235.32.0/20
43.249.72.0/22
103.244.50.0/24
103.245.222.0/23
103.245.224.0/24
104.156.80.0/20
140.248.64.0/18
140.248.128.0/17
157.52.64.0/18
167.82.0.0/17
167.82.128.0/20
172.111.64.0/18
185.31.16.0/22
199.27.72.0/21

[CLOUDFRONT]
13.32.0.0/15
13.35.0.0/16
13.224.0.0/14
13.249.0.0/16
18.64.0.0/14
18.154.0.0/15
18.160.0.0/15
18.172.0.0/15
18.238.0.0/15
52.84.0.0/15
52.222.128.0/17
54.182.0.0/16
54.192.0.0/16
54.230.0.0/16
64.252.64.0/18
65.8.0.0/16
70.132.0.0/18
99.84.0.0/16
99.86.0.0/16
108.138.0.0/15
108.156.0.0/14
130.176.0.0/16
143.204.0.0/16
144.220.0.0/16
204.246.164.0/22
205.251.192.0/19

[GCORE]
92.223.64.0/18
92.223.96.0/20
92.223.112.0/20
5.188.184.0/22
92.38.128.0/17
199.247.0.0/19
95.85.0.0/20
185.158.112.0/22
193.142.146.0/24

[ARVAN]
185.143.232.0/22
185.143.233.0/24
185.143.234.0/24
185.143.235.0/24
92.114.16.80/28
2.146.0.0/28
46.102.128.0/28
185.228.238.0/28
94.182.182.0/28
185.17.115.0/28
5.213.255.0/28

[EDGIO]
72.21.80.0/20
93.184.216.0/24
93.184.220.0/24
117.18.232.0/21
152.195.0.0/16
152.199.0.0/16
192.229.128.0/17
68.232.32.0/20

[BUNNY]
89.187.160.0/19
185.93.1.0/24
185.93.2.0/24
185.152.64.0/22
143.244.32.0/19
169.150.196.0/22
195.181.160.0/20
37.19.192.0/19

[GOOGLE_GCP]
34.64.0.0/10
34.128.0.0/10
35.184.0.0/13
35.192.0.0/12
35.224.0.0/12
35.240.0.0/13
142.250.0.0/15
172.217.0.0/16
216.58.192.0/19

[AZURE]
13.107.213.0/24
13.107.246.0/24
20.36.0.0/14
20.40.0.0/13
20.64.0.0/10
40.90.23.0/24
52.168.0.0/13
147.243.0.0/16"""

        fun parseCategorizedSubnetsText(raw: String): LinkedHashMap<String, MutableList<String>> {
            val map = LinkedHashMap<String, MutableList<String>>()
            var currentTag = "CLOUDFLARE"
            val cidrRegex = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}/\d{1,2})$""")
            val tagRegex = Regex("""^\[([A-Za-z0-9_\-]+)\]$""")

            raw.lineSequence().forEach { rawLine ->
                val clean = rawLine.substringBefore("#").substringBefore("//").trim()
                if (clean.isEmpty()) return@forEach
                val tm = tagRegex.matchEntire(clean)
                if (tm != null) {
                    currentTag = tm.groupValues[1].trim().uppercase(Locale.US)
                    map.getOrPut(currentTag) { ArrayList() }
                    return@forEach
                }
                val token = clean.split(" ", "\t", ",").firstOrNull()?.trim().orEmpty()
                if (cidrRegex.matches(token)) {
                    map.getOrPut(currentTag) { ArrayList() }.add(token)
                }
            }
            return map
        }

        fun datacenterDisplayName(tag: String): String = when (tag.trim().uppercase(Locale.US)) {
            "ALL" -> "همه دیتاسنترها (ترکیبی)"
            "CLOUDFLARE", "CF" -> "Cloudflare"
            "AKAMAI" -> "Akamai"
            "FASTLY_RAILWAY", "RAILWAY", "FASTLY" -> "Fastly / Railway"
            "CLOUDFRONT", "AWS" -> "AWS CloudFront"
            "GCORE" -> "Gcore"
            "ARVAN" -> "ArvanCloud"
            "EDGIO" -> "Edgio / Edgecast"
            "BUNNY" -> "BunnyCDN"
            "GOOGLE_GCP", "GCP" -> "Google Cloud / GCP"
            "AZURE" -> "Microsoft Azure"
            "CUSTOM" -> "دلخواه / هر IP"
            else -> tag.trim().uppercase(Locale.US)
        }

        fun defaultSniForPlatformV2(platform: String): String = when (platform.trim().uppercase(Locale.US)) {
            "AKAMAI" -> "www.akamai.com"
            "FASTLY_RAILWAY", "RAILWAY", "FASTLY" -> "railway.app"
            "GCORE" -> "gcore.com"
            "CLOUDFRONT", "AWS" -> "aws.amazon.com"
            "ARVAN" -> "arvancloud.ir"
            "EDGIO" -> "www.edg.io"
            "BUNNY" -> "bunny.net"
            "GOOGLE_GCP", "GCP" -> "www.google.com"
            "AZURE" -> "www.microsoft.com"
            else -> "speed.cloudflare.com"
        }

        val RAILWAY_FASTLY_SUBNETS: List<String> = listOf(
            "66.33.22.0/24",
            "151.101.0.0/20",
            "151.101.64.0/20",
            "151.101.128.0/20",
            "151.101.192.0/20",
            "199.232.0.0/20",
            "199.232.64.0/20",
            "146.75.0.0/19",
            "146.75.32.0/19"
        )

        val GCORE_SUBNETS: List<String> = listOf(
            "92.223.64.0/20",
            "92.223.96.0/20",
            "92.223.112.0/20",
            "5.188.184.0/22",
            "199.247.0.0/20",
            "95.85.0.0/20"
        )

        val CLOUDFRONT_SUBNETS: List<String> = listOf(
            "13.32.0.0/20",
            "13.35.0.0/20",
            "13.224.0.0/20",
            "18.64.0.0/20",
            "18.160.0.0/20",
            "52.84.0.0/20",
            "54.192.0.0/20",
            "99.84.0.0/20",
            "108.138.0.0/20",
            "143.204.0.0/20"
        )

        val ARVAN_SUBNETS: List<String> = listOf(
            "185.143.232.0/22",
            "92.114.16.80/28",
            "2.146.0.0/28",
            "46.102.128.0/28",
            "185.228.238.0/28",
            "94.182.182.0/28",
            "185.17.115.0/28",
            "5.213.255.0/28"
        )

        fun defaultSubnetsForPlatform(platform: String): List<String> = when (platform.trim().lowercase(Locale.US)) {
            "railway", "fastly" -> RAILWAY_FASTLY_SUBNETS
            "gcore" -> GCORE_SUBNETS
            "cloudfront", "aws" -> CLOUDFRONT_SUBNETS
            "arvan" -> ARVAN_SUBNETS
            "all" -> (DEFAULT_CF_SUBNETS.take(12) + RAILWAY_FASTLY_SUBNETS.take(5) + GCORE_SUBNETS.take(3) + CLOUDFRONT_SUBNETS.take(4)).distinct()
            else -> DEFAULT_CF_SUBNETS
        }

        fun defaultSniForPlatform(platform: String): String = when (platform.trim().lowercase(Locale.US)) {
            "railway", "fastly" -> "railway.app"
            "gcore" -> "gcore.com"
            "cloudfront", "aws" -> "aws.amazon.com"
            "arvan" -> "arvancloud.ir"
            else -> "speed.cloudflare.com"
        }

        fun shortBadgeForPlatform(platform: String): String = when (platform.trim().lowercase(Locale.US)) {
            "railway", "fastly" -> "RW/FST"
            "gcore" -> "GCORE"
            "cloudfront", "aws" -> "AWS-CF"
            "arvan" -> "ARVAN"
            "custom" -> "EDGE"
            "all" -> "MULTI"
            else -> "CF"
        }

        fun parsePortList(portsCsv: String): List<Int> {
            val out = LinkedHashSet<Int>()
            portsCsv.split(",", ";", " ", "\n", "\t", "|").forEach { rawTok ->
                val tok = rawTok.trim()
                if (tok.isEmpty()) return@forEach
                if (tok.contains("-")) {
                    val parts = tok.split("-", limit = 2)
                    val a = parts.getOrNull(0)?.trim()?.toIntOrNull()
                    val b = parts.getOrNull(1)?.trim()?.toIntOrNull()
                    if (a != null && b != null && a in 1..65535 && b in 1..65535) {
                        val lo = minOf(a, b)
                        val hi = maxOf(a, b)
                        for (p in lo..hi) out.add(p)
                    }
                } else {
                    val v = tok.toIntOrNull()
                    if (v != null && v in 1..65535) out.add(v)
                }
            }
            return if (out.isEmpty()) listOf(443) else out.toList()
        }

        val DEFAULT_CF_SUBNETS: List<String> = listOf(
            "172.64.148.0/24",
            "172.64.150.0/24",
            "172.64.152.0/24",
            "172.64.154.0/24",
            "172.64.155.0/24",
            "172.66.40.0/24",
            "172.66.43.0/24",
            "172.66.44.0/24",
            "172.66.47.0/24",
            "104.16.132.0/24",
            "104.17.147.0/24",
            "104.18.32.0/24",
            "104.18.38.0/24",
            "104.18.40.0/24",
            "104.19.144.0/24",
            "104.21.48.0/24",
            "104.24.112.0/24",
            "162.159.135.0/24",
            "162.159.137.0/24",
            "162.159.140.0/24",
            "188.114.96.0/24",
            "188.114.97.0/24",
            "188.114.98.0/24"
        )

        val CLOUDFLARE_HTTP_PORTS: Set<Int> = setOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
        val CLOUDFLARE_HTTPS_PORTS: Set<Int> = setOf(443, 2053, 2083, 2087, 2096, 8443)
        val CF_COMPATIBLE_PORTS: Set<Int> = CLOUDFLARE_HTTPS_PORTS + CLOUDFLARE_HTTP_PORTS

        private val CDN_DOMAIN_SUFFIXES = listOf(
            ".pages.dev",
            ".workers.dev",
            ".trycloudflare.com",
            ".cfargotunnel.com"
        )

        fun isPoisonedIranIp(ip: String): Boolean {
            val v = ip.trim()
            return v.isEmpty() ||
                v.startsWith("10.10.34.") ||
                v.startsWith("10.10.") ||
                v == "0.0.0.0" ||
                v.startsWith("127.") ||
                v.startsWith("198.18.") ||
                v == "::" ||
                v == "::1"
        }

        fun isCloudflareIpv4Static(ip: String): Boolean {
            val parts = ip.trim().split(".")
            if (parts.size != 4) return false
            val b0 = parts[0].toIntOrNull() ?: return false
            val b1 = parts[1].toIntOrNull() ?: return false
            val b2 = parts[2].toIntOrNull() ?: return false
            val b3 = parts[3].toIntOrNull() ?: return false
            if (b0 !in 0..255 || b1 !in 0..255 || b2 !in 0..255 || b3 !in 0..255) return false
            val v = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3

            fun inCidr(a: Int, b: Int, c: Int, d: Int, prefix: Int): Boolean {
                val base = (a shl 24) or (b shl 16) or (c shl 8) or d
                val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
                return (v and mask) == (base and mask)
            }

            return inCidr(172, 64, 0, 0, 13) ||
                inCidr(104, 16, 0, 0, 13) ||
                inCidr(104, 24, 0, 0, 14) ||
                inCidr(162, 159, 0, 0, 16) ||
                inCidr(162, 158, 0, 0, 15) ||
                inCidr(188, 114, 96, 0, 20) ||
                inCidr(108, 162, 192, 0, 18) ||
                inCidr(141, 101, 64, 0, 18) ||
                inCidr(198, 41, 128, 0, 17) ||
                inCidr(190, 93, 240, 0, 20)
        }

        fun createProtectedRawSocket(): Socket {
            val sock = Socket()
            try { sock.bind(InetSocketAddress(0)) } catch (_: Throwable) {}
            AlanVpnService.protectRawSocket(sock)
            try { sock.tcpNoDelay = true } catch (_: Throwable) {}
            return sock
        }

        private val sharedTlsContext: SSLContext by lazy { SSLContext.getDefault() }
    }

    private val appContext = context.applicationContext
    private val githubCacheFile = File(appContext.filesDir, "github_subnets_v120.txt")
    private val verifiedHitsCacheFile = File(appContext.filesDir, "clean_ips_v120.json")
    private val dohCache = ConcurrentHashMap<String, String>()
    private val verifiedPool = Collections.synchronizedList(ArrayList<CleanIpHit>())

    private val protectedSocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = createProtectedRawSocket()
        override fun createSocket(host: String?, port: Int): Socket =
            createProtectedRawSocket().apply { connect(InetSocketAddress(host, port), 2500) }
        override fun createSocket(host: String?, port: Int, lh: InetAddress?, lp: Int): Socket =
            createProtectedRawSocket().apply { connect(InetSocketAddress(host, port), 2500) }
        override fun createSocket(host: InetAddress?, port: Int): Socket =
            createProtectedRawSocket().apply { connect(InetSocketAddress(host, port), 2500) }
        override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket =
            createProtectedRawSocket().apply { connect(InetSocketAddress(a, p), 2500) }
    }

    private val httpClient = OkHttpClient.Builder()
        .socketFactory(protectedSocketFactory)
        .connectTimeout(2600, TimeUnit.MILLISECONDS)
        .readTimeout(2800, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    init {
        loadCachedCleanHits()
    }

    fun getCachedHits(): List<CleanIpHit> = synchronized(verifiedPool) { verifiedPool.toList() }

    fun loadCachedOrDefaultSubnets(): List<String> {
        if (githubCacheFile.exists()) {
            try {
                val parsed = parseSubnetsText(githubCacheFile.readText(Charsets.UTF_8))
                if (parsed.isNotEmpty()) return parsed
            } catch (_: Throwable) {
            }
        }
        return SEED_CLEAN_IPS + DEFAULT_CF_SUBNETS
    }

    suspend fun fetchSubnetsFromGithub(repoUrl: String = DEFAULT_GITHUB_SUBNETS_URL): List<String> =
        withContext(Dispatchers.IO) {
            val cleanUrl = repoUrl.trim().ifBlank { DEFAULT_GITHUB_SUBNETS_URL }
            try {
                val req = Request.Builder()
                    .url(cleanUrl)
                    .header("User-Agent", "Alan-RIP-DPI-Android/1.2.0")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val parsed = parseSubnetsText(body)
                        if (parsed.isNotEmpty()) {
                            githubCacheFile.writeText(parsed.joinToString("\n"), Charsets.UTF_8)
                            return@withContext parsed
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            loadCachedOrDefaultSubnets()
        }

    fun parseSubnetsText(raw: String): List<String> {
        return raw.lineSequence()
            .flatMap { it.split(",", ";", " ").asSequence() }
            .map { it.trim() }
            .filter { token ->
                token.isNotEmpty() &&
                    !token.startsWith("#") &&
                    !token.startsWith("//") &&
                    token.any { ch -> ch.isDigit() } &&
                    token.contains(".")
            }
            .distinct()
            .toList()
    }

    fun isDomesticOrDirectTunnel(profile: ProfileItem): Boolean {
        val proto = profile.protocol.uppercase(Locale.US)
        if (proto == "SHADOWSOCKS" || proto == "SS" || proto == "SOCKS") return true
        val h = profile.originalHost.ifBlank { profile.host }.lowercase(Locale.US).trim()
        return h.endsWith(".ir")
    }

    fun isCloudflareEdgeProfile(profile: ProfileItem): Boolean {
        val proto = profile.protocol.uppercase(Locale.US)
        val uriLower = profile.uri.lowercase(Locale.US)
        if (proto == "SHADOWSOCKS" || proto == "SS" || proto == "SOCKS") return false
        if (uriLower.contains("security=reality")) return false
        if (uriLower.contains("headertype=http") && uriLower.contains("type=tcp")) return false
        if (profile.port !in CF_COMPATIBLE_PORTS) return false

        val hostLower = profile.originalHost.ifBlank { profile.host }.lowercase(Locale.US).trim()
        val sniLower = profile.sni.lowercase(Locale.US).trim()
        if (hostLower.endsWith(".ir")) return false

        // Explicitly exclude non-Cloudflare PaaS / cloud providers (e.g. Railway, Render, Fly, Vercel, Fastly, AWS)
        val nonCfSuffixes = listOf(
            ".railway.app", ".onrender.com", ".fly.dev", ".vercel.app",
            ".netlify.app", ".herokuapp.com", ".koyeb.app", ".hf.space",
            ".cloudfront.net", ".fastly.net", ".googleapis.com", ".azurewebsites.net"
        )
        if (nonCfSuffixes.any { hostLower.endsWith(it) || sniLower.endsWith(it) }) {
            return false
        }

        for (sfx in CDN_DOMAIN_SUFFIXES) {
            if (sniLower.endsWith(sfx) || hostLower.endsWith(sfx)) return true
        }

        if (isCloudflareIpv4Static(hostLower) || isCloudflareIpv4Static(profile.host)) {
            return true
        }

        val resolved = resolveUnpoisonedIpv4Blocking(hostLower, 1300)
        if (resolved.isNotEmpty() && isCloudflareIpv4Static(resolved)) {
            return true
        }
        return false
    }

    fun resolveUnpoisonedIpv4Blocking(host: String, timeoutMs: Int = 1800): String {
        val ch = host.trim()
        if (ch.isNotEmpty() && !ch.any { it.isLetter() } && !isPoisonedIranIp(ch)) return ch
        val dIp = AlanDohEngine.resolveDomainViaVerifiedDohBlocking(ch, timeoutMs)
        if (dIp.isNotEmpty() && !isPoisonedIranIp(dIp)) return dIp
        val clean = host.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.US)
        if (clean.isEmpty()) return ""
        if (clean.all { it.isDigit() || it == '.' }) {
            return if (isPoisonedIranIp(clean)) "" else clean
        }
        dohCache[clean]?.let { return it }

        try {
            val all = InetAddress.getAllByName(clean)
            val v4 = all.firstOrNull { it is Inet4Address && !isPoisonedIranIp(it.hostAddress.orEmpty()) }
            if (v4 != null) {
                val ip = v4.hostAddress.orEmpty().trim()
                if (ip.isNotEmpty()) {
                    dohCache[clean] = ip
                    return ip
                }
            }
        } catch (_: Throwable) {
        }

        val dohUrls = listOf(
            "https://1.1.1.1/dns-query?name=$clean&type=A",
            "https://8.8.8.8/resolve?name=$clean&type=A",
            "https://9.9.9.9:5053/dns-query?name=$clean&type=A"
        )
        for (url in dohUrls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val ans = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Answer") ?: return@use
                    for (i in 0 until ans.length()) {
                        val rec = ans.getJSONObject(i)
                        if (rec.optInt("type") == 1) {
                            val ip = rec.optString("data", "").trim()
                            if (ip.isNotEmpty() && !isPoisonedIranIp(ip)) {
                                dohCache[clean] = ip
                                return ip
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return ""
    }

    suspend fun resolveDomainViaDoh(domain: String): String? = withContext(Dispatchers.IO) {
        resolveUnpoisonedIpv4Blocking(domain, 1800).ifEmpty { null }
    }

    fun fastTcpPingBlocking(ipOrHost: String, port: Int = 443, timeoutMs: Int = 950): Int {
        val resolved = resolveUnpoisonedIpv4Blocking(ipOrHost, 1200)
        if (resolved.isEmpty()) return -1
        val sock = createProtectedRawSocket()
        return try {
            val t0 = System.nanoTime()
            sock.connect(InetSocketAddress(resolved, port), timeoutMs)
            ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        } catch (_: Throwable) {
            -1
        } finally {
            try { sock.close() } catch (_: Throwable) {}
        }
    }

    fun sampleCandidateIps(ranges: List<String>, totalCount: Int): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val inputRanges = if (ranges.isEmpty()) (SEED_CLEAN_IPS + DEFAULT_CF_SUBNETS) else ranges

        val cidrEntries = ArrayList<String>()
        for (raw in inputRanges) {
            val r = raw.trim()
            if (r.isEmpty()) continue
            if (!r.contains("/") && !r.contains("-")) {
                if (r.count { it == '.' } == 3) {
                    out[r] = r.substringBeforeLast(".") + ".0/24"
                } else if (r.contains(":")) {
                    val clean6 = r.removeSurrounding("[", "]")
                    if (isValidIpv6Literal(clean6)) out[clean6] = "$clean6/128"
                }
            } else {
                cidrEntries.add(r)
            }
        }
        if (ranges === DEFAULT_CF_SUBNETS) {
            for (seed in SEED_CLEAN_IPS) {
                out[seed] = seed.substringBeforeLast(".") + ".0/24"
            }
        }

        if (cidrEntries.isEmpty() || out.size >= totalCount) {
            return out.entries.take(totalCount).map { it.key to it.value }
        }

        // Prepare balanced per-range samplers so 10x /24 CIDRs are scanned EVENLY in Round-Robin order!
        val samplers = ArrayList<Pair<String, () -> String?>>(cidrEntries.size)
        for (entry in cidrEntries.shuffled()) {
            // Case 1: IPv6 CIDR (e.g. 2606:4700::/32 or 2a06:98c1::/29)
            if (entry.contains(":") && entry.contains("/")) {
                val ipPart = entry.substringBefore("/").trim().removeSurrounding("[", "]")
                val prefix = entry.substringAfter("/", "64").toIntOrNull()?.coerceIn(16, 128) ?: 64
                val baseBig = ipv6ToBigInt(ipPart) ?: continue
                if (prefix == 128) {
                    var emitted = false
                    samplers.add(entry to {
                        if (emitted) null else { emitted = true; ipPart }
                    })
                } else {
                    val hostBits = 128 - prefix
                    val netMask = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
                        .xor(BigInteger.ONE.shiftLeft(hostBits).subtract(BigInteger.ONE))
                    val netBase = baseBig.and(netMask)
                    val jRand = java.util.Random()
                    samplers.add(entry to {
                        val randHost = BigInteger(hostBits, jRand)
                        val picked = netBase.or(randHost)
                        bigIntToIpv6(picked)
                    })
                }
                continue
            }

            // Case 2: IPv4 explicit range (a.b.c.d-e.f.g.h)
            if (entry.contains("-") && !entry.contains("/")) {
                val left = entry.substringBefore("-").trim()
                val right = entry.substringAfter("-").trim()
                val startLong = ipv4ToLong(left)
                val endLong = if (right.contains(".")) ipv4ToLong(right)
                else ipv4ToLong("${left.substringBeforeLast(".")}.$right")
                if (startLong != null && endLong != null && endLong >= startLong) {
                    val span = (endLong - startLong + 1L).coerceAtLeast(1L)
                    if (span <= 512L) {
                        val pool = (0 until span.toInt()).map { startLong + it }.shuffled().iterator()
                        samplers.add(entry to { if (pool.hasNext()) longToIpv4(pool.next()) else null })
                    } else {
                        samplers.add(entry to { longToIpv4(startLong + Random.nextLong(span)) })
                    }
                }
                continue
            }

            // Case 3: IPv4 CIDR (/8 .. /32)
            val ipPart = entry.substringBefore("/").trim()
            val prefix = entry.substringAfter("/", "24").toIntOrNull()?.coerceIn(8, 32) ?: 24
            val baseLong = ipv4ToLong(ipPart) ?: continue
            if (prefix == 32) {
                var emitted = false
                samplers.add(entry to { if (emitted) null else { emitted = true; ipPart } })
                continue
            }
            val hostBits = 32 - prefix
            val mask = if (prefix == 0) 0L else (-1L shl hostBits) and 0xFFFFFFFFL
            val netBase = baseLong and mask
            val totalHosts = (1L shl hostBits)
            if (totalHosts <= 512L) {
                val lo = if (totalHosts > 2L) 1L else 0L
                val hi = if (totalHosts > 2L) totalHosts - 2L else totalHosts - 1L
                val offsets = (lo..hi).toList().shuffled().iterator()
                samplers.add(entry to {
                    if (offsets.hasNext()) longToIpv4(netBase + offsets.next()) else null
                })
            } else {
                val usable = (totalHosts - 2L).coerceAtLeast(1L)
                samplers.add(entry to {
                    val off = 1L + Random.nextLong(usable)
                    longToIpv4(netBase + off)
                })
            }
        }

        if (samplers.isEmpty()) {
            return out.entries.take(totalCount).map { it.key to it.value }
        }

        // True Round-Robin loop: pull 1 fresh IP from every CIDR in turn so ALL CIDRs are covered evenly
        var stagnantRounds = 0
        while (out.size < totalCount && stagnantRounds < 3) {
            val sizeBefore = out.size
            for ((label, nextFn) in samplers) {
                if (out.size >= totalCount) break
                var tries = 0
                while (tries < 4) {
                    val cand = nextFn() ?: break
                    tries++
                    if (!isPoisonedIranIp(cand) && !out.containsKey(cand)) {
                        out[cand] = label
                        break
                    }
                }
            }
            if (out.size == sizeBefore) stagnantRounds++ else stagnantRounds = 0
        }

        return out.entries.take(totalCount).map { it.key to it.value }
    }

    private fun isValidIpv6Literal(s: String): Boolean {
        if (!s.contains(":") || s.count { it == ':' } < 2) return false
        if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        return try { InetAddress.getByName(s) is Inet6Address } catch (_: Throwable) { false }
    }

    private fun ipv6ToBigInt(s: String): BigInteger? {
        if (!isValidIpv6Literal(s)) return null
        return try {
            val bytes = InetAddress.getByName(s).address
            if (bytes.size != 16) null else BigInteger(1, bytes)
        } catch (_: Throwable) {
            null
        }
    }

    private fun bigIntToIpv6(v: BigInteger): String {
        val raw = v.toByteArray()
        val fixed = ByteArray(16)
        if (raw.size >= 16) {
            System.arraycopy(raw, raw.size - 16, fixed, 0, 16)
        } else {
            System.arraycopy(raw, 0, fixed, 16 - raw.size, raw.size)
        }
        return InetAddress.getByAddress(fixed).hostAddress ?: "::1"
    }

    // Exact Android equivalent of _tls_bio_trace_probe from clean_ip_3.py using SSLEngine + [37, 24, 32] record reframing!
    private fun tlsBioTraceProbe(
        rawSock: Socket,
        probeSni: String,
        port: Int,
        reqBytes: ByteArray
    ): ByteArray {
        val engine: SSLEngine = sharedTlsContext.createSSLEngine(probeSni, port)
        engine.useClientMode = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val params = engine.sslParameters
                params.serverNames = listOf(SNIHostName(probeSni))
                engine.sslParameters = params
            } catch (_: Throwable) {
            }
        }

        var netBufCap = maxOf(16384, engine.session.packetBufferSize)
        var appBufCap = maxOf(16384, engine.session.applicationBufferSize)
        var netOut = ByteBuffer.allocate(netBufCap * 2)
        var netIn = ByteBuffer.allocate(netBufCap * 2).apply { flip() }
        var appIn = ByteBuffer.allocate(appBufCap * 2)

        val sockOut = rawSock.getOutputStream()
        val sockIn = rawSock.getInputStream()
        val wireTmp = ByteArray(16384)
        val emptyBuf = ByteBuffer.allocate(0)
        var firstFlight = true

        fun flushPendingNetOut() {
            netOut.flip()
            val rem = netOut.remaining()
            if (rem > 0) {
                val outBytes = ByteArray(rem)
                netOut.get(outBytes)
                if (firstFlight && outBytes.size > 48 && (outBytes[0].toInt() and 0xFF) == 0x16) {
                    firstFlight = false
                    val recLen = ((outBytes[3].toInt() and 0xFF) shl 8) or (outBytes[4].toInt() and 0xFF)
                    val hsBody = if (5 + recLen <= outBytes.size) {
                        outBytes.copyOfRange(5, 5 + recLen)
                    } else {
                        outBytes.copyOfRange(5, outBytes.size)
                    }
                    val frames = TlsByteMutator.reframeHandshakeChunks(hsBody, listOf(37, 24, 32), 0x0303)
                    val splitAt = minOf(2, frames.size)
                    val burst1 = ByteArrayOutputStream()
                    for (i in 0 until splitAt) burst1.write(frames[i])
                    sockOut.write(burst1.toByteArray())
                    sockOut.flush()

                    if (splitAt < frames.size) {
                        val burst2 = ByteArrayOutputStream()
                        for (i in splitAt until frames.size) burst2.write(frames[i])
                        if (5 + recLen < outBytes.size) {
                            burst2.write(outBytes, 5 + recLen, outBytes.size - (5 + recLen))
                        }
                        sockOut.write(burst2.toByteArray())
                        sockOut.flush()
                    }
                } else {
                    sockOut.write(outBytes)
                    sockOut.flush()
                }
            }
            netOut.clear()
        }

        engine.beginHandshake()
        var hs = engine.handshakeStatus
        var guard = 0
        while (hs != SSLEngineResult.HandshakeStatus.FINISHED &&
            hs != SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
            guard++ < 48
        ) {
            when (hs) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    val res = engine.wrap(emptyBuf, netOut)
                    hs = res.handshakeStatus
                    if (res.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                        netBufCap *= 2
                        val bigger = ByteBuffer.allocate(netBufCap * 2)
                        netOut.flip()
                        bigger.put(netOut)
                        netOut = bigger
                    } else {
                        flushPendingNetOut()
                    }
                }
                SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    if (!netIn.hasRemaining()) {
                        netIn.clear()
                        val n = sockIn.read(wireTmp)
                        if (n <= 0) return ByteArray(0)
                        netIn.put(wireTmp, 0, n)
                        netIn.flip()
                    }
                    val res = engine.unwrap(netIn, appIn)
                    hs = res.handshakeStatus
                    when (res.status) {
                        SSLEngineResult.Status.BUFFER_UNDERFLOW -> {
                            netIn.compact()
                            val n = sockIn.read(wireTmp)
                            if (n <= 0) return ByteArray(0)
                            if (netIn.remaining() < n) {
                                val bigger = ByteBuffer.allocate(netIn.capacity() + n + 8192)
                                netIn.flip()
                                bigger.put(netIn)
                                netIn = bigger
                            }
                            netIn.put(wireTmp, 0, n)
                            netIn.flip()
                        }
                        SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                            appBufCap *= 2
                            appIn = ByteBuffer.allocate(appBufCap * 2)
                        }
                        SSLEngineResult.Status.CLOSED -> return ByteArray(0)
                        else -> {}
                    }
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    var task = engine.delegatedTask
                    while (task != null) {
                        task.run()
                        task = engine.delegatedTask
                    }
                    hs = engine.handshakeStatus
                }
                else -> break
            }
        }

        val reqBuf = ByteBuffer.wrap(reqBytes)
        while (reqBuf.hasRemaining()) {
            netOut.clear()
            val res = engine.wrap(reqBuf, netOut)
            if (res.status == SSLEngineResult.Status.BUFFER_OVERFLOW) {
                netOut = ByteBuffer.allocate(netOut.capacity() * 2)
                continue
            }
            flushPendingNetOut()
        }

        val plainBuf = ByteArrayOutputStream(1024)
        for (round in 0 until 4) {
            if (!netIn.hasRemaining()) {
                netIn.clear()
                val n = try { sockIn.read(wireTmp) } catch (_: Throwable) { -1 }
                if (n <= 0) break
                netIn.put(wireTmp, 0, n)
                netIn.flip()
            }
            while (netIn.hasRemaining()) {
                appIn.clear()
                val res = engine.unwrap(netIn, appIn)
                appIn.flip()
                if (appIn.remaining() > 0) {
                    val dec = ByteArray(appIn.remaining())
                    appIn.get(dec)
                    plainBuf.write(dec)
                }
                if (res.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) {
                    netIn.compact()
                    val n = try { sockIn.read(wireTmp) } catch (_: Throwable) { -1 }
                    if (n <= 0) {
                        netIn.flip()
                        break
                    }
                    if (netIn.remaining() < n) {
                        val bigger = ByteBuffer.allocate(netIn.capacity() + n + 8192)
                        netIn.flip()
                        bigger.put(netIn)
                        netIn = bigger
                    }
                    netIn.put(wireTmp, 0, n)
                    netIn.flip()
                } else if (res.status == SSLEngineResult.Status.CLOSED) {
                    break
                }
            }
            if (plainBuf.toString("ISO-8859-1").contains("fl=")) break
        }
        return plainBuf.toByteArray()
    }

    private data class EdgeVerifyOutcome(
        val score: Int,
        val avgRttMs: Int,
        val jitterMs: Int,
        val colo: String
    )

    private fun deepEdgeVerify(
        ip: String,
        port: Int = 443,
        probeSni: String = "speed.cloudflare.com",
        timeoutMs: Int = 2400
    ): EdgeVerifyOutcome? {
        val isPlainHttp = port in CLOUDFLARE_HTTP_PORTS
        val sniHost = probeSni.ifBlank { "speed.cloudflare.com" }
        val crlf = "\r\n"
        val traceReq = (
            "GET /cdn-cgi/trace HTTP/1.1" + crlf +
                "Host: " + sniHost + crlf +
                "User-Agent: Mozilla/5.0" + crlf +
                "Connection: close" + crlf + crlf
            ).toByteArray(Charsets.US_ASCII)

        val samples = ArrayList<Int>(2)
        var detectedColo = "CF"

        for (attempt in 0 until 2) {
            val rawSock = createProtectedRawSocket()
            rawSock.soTimeout = timeoutMs
            try {
                val t0 = System.nanoTime()
                rawSock.connect(InetSocketAddress(ip, port), timeoutMs)
                val rxBytes: ByteArray = if (isPlainHttp) {
                    val out = rawSock.getOutputStream()
                    out.write(traceReq)
                    out.flush()
                    val buf = ByteArray(1024)
                    val n = rawSock.getInputStream().read(buf)
                    if (n > 0) buf.copyOf(n) else ByteArray(0)
                } else {
                    tlsBioTraceProbe(rawSock, sniHost, port, traceReq)
                }

                if (rxBytes.isEmpty()) return null
                val text = String(rxBytes, Charsets.ISO_8859_1)
                if (!text.contains("fl=")) return null

                detectedColo = extractColo(text)
                val elapsed = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                samples.add(elapsed)
            } catch (_: Throwable) {
                return null
            } finally {
                try { rawSock.close() } catch (_: Throwable) {}
            }
        }

        if (samples.size < 2) return null
        val avg = (samples[0] + samples[1]) / 2
        val jitter = abs(samples[1] - samples[0])
        return EdgeVerifyOutcome(avg + jitter * 2, avg, jitter, detectedColo)
    }

    suspend fun scanCleanIps(
        subnets: List<String>,
        port: Int = 443,
        maxResults: Int = 20,
        totalCandidates: Int = 64,
        onProgress: (percent: Int, tested: Int, total: Int, hitsCount: Int) -> Unit,
        onHitUpdate: (List<CleanIpHit>) -> Unit
    ): List<CleanIpHit> = withContext(Dispatchers.IO) {
        val checkPort = if (port in CF_COMPATIBLE_PORTS) port else 443
        val candidates = sampleCandidateIps(subnets, totalCandidates.coerceIn(28, 220))
        if (candidates.isEmpty()) return@withContext emptyList()

        val tcpSem = Semaphore(22)
        val tcpWinners = Collections.synchronizedList(ArrayList<Triple<Int, String, String>>())
        var tcpDone = 0
        val totalPool = candidates.size

        try {
            coroutineScope {
                candidates.map { (ip, cidr) ->
                    async {
                        if (!isActive) return@async
                        tcpSem.withPermit {
                            if (!isActive) return@withPermit
                            val rtt = fastTcpPingBlocking(ip, checkPort, 1300)
                            synchronized(tcpWinners) {
                                tcpDone++
                                if (rtt >= 0) {
                                    tcpWinners.add(Triple(rtt, ip, cidr))
                                }
                                val pct = (10 + ((tcpDone * 50) / totalPool)).coerceIn(10, 60)
                                onProgress(pct, tcpDone, totalPool, tcpWinners.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            if (tcpWinners.isEmpty()) {
                return@withContext emptyList()
            }

            val shortlist = synchronized(tcpWinners) {
                tcpWinners.sortedBy { it.first }.take(minOf(18, maxResults + 6))
            }
            val verifySem = Semaphore(8)
            val verifiedHits = Collections.synchronizedList(ArrayList<Pair<Int, CleanIpHit>>())
            var vDone = 0

            coroutineScope {
                shortlist.map { (_, ip, cidr) ->
                    async {
                        if (!isActive) return@async
                        verifySem.withPermit {
                            if (!isActive) return@withPermit
                            val v = deepEdgeVerify(ip, checkPort, "speed.cloudflare.com", 2400)
                            synchronized(verifiedHits) {
                                vDone++
                                if (v != null) {
                                    val hit = CleanIpHit(
                                        ip = ip,
                                        port = checkPort,
                                        latencyMs = v.avgRttMs,
                                        subnet = cidr,
                                        colo = v.colo
                                    )
                                    verifiedHits.add(v.score to hit)
                                    val live = verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                                    onHitUpdate(live)
                                }
                                val pct = (60 + ((vDone * 40) / shortlist.size.coerceAtLeast(1))).coerceIn(60, 100)
                                onProgress(pct, vDone, shortlist.size, verifiedHits.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            val finalResults: List<CleanIpHit> = synchronized(verifiedHits) {
                if (verifiedHits.isNotEmpty()) {
                    verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                } else {
                    shortlist.take(maxResults).map { (tcpMs, ip, cidr) ->
                        CleanIpHit(ip = ip, port = checkPort, latencyMs = tcpMs, subnet = cidr, colo = "CF")
                    }
                }
            }
            onHitUpdate(finalResults)

            if (finalResults.isNotEmpty()) {
                synchronized(verifiedPool) {
                    for (h in finalResults) {
                        verifiedPool.removeAll { it.ip == h.ip }
                        verifiedPool.add(h)
                    }
                    verifiedPool.sortBy { it.latencyMs }
                    while (verifiedPool.size > 40) verifiedPool.removeAt(verifiedPool.lastIndex)
                }
                saveCachedCleanHits()
            }
            return@withContext finalResults
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return@withContext emptyList()
        }
    }

    suspend fun quickFindBestCleanIps(port: Int = 443, neededCount: Int = 3, sampleCount: Int = 64): List<CleanIpHit> =
        withContext(Dispatchers.IO) {
        val seedIps = listOf(
            "172.64.154.14", "172.64.154.88", "172.64.155.42", "172.64.148.65",
            "104.18.32.47", "104.18.38.112", "162.159.135.42", "104.16.132.229"
        )
        val fastHits = ArrayList<com.alan.ripdpi.ui.CleanIpHit>()
        for (sip in seedIps.shuffled()) {
            val rtt = fastTcpPingBlocking(sip, port, 950)
            if (rtt in 1..900) {
                fastHits.add(com.alan.ripdpi.ui.CleanIpHit(ip = sip, port = port, latencyMs = rtt, colo = "CF-Edge", subnet = sip.substringBeforeLast(".") + ".0/24"))
                if (fastHits.size >= neededCount) break
            }
        }
        if (fastHits.isNotEmpty()) return@withContext fastHits.sortedBy { it.latencyMs }
            val safePort = if (port in CF_COMPATIBLE_PORTS) port else 443
            val cachedSnapshot = synchronized(verifiedPool) { verifiedPool.take(8) }
            val aliveCached = ArrayList<CleanIpHit>()

            if (cachedSnapshot.isNotEmpty()) {
                coroutineScope {
                    cachedSnapshot.map { c ->
                        async {
                            val rtt = fastTcpPingBlocking(c.ip, safePort, 1000)
                            if (rtt > 0) c.copy(port = safePort, latencyMs = rtt) else null
                        }
                    }.awaitAll().filterNotNull().sortedBy { it.latencyMs }.forEach { aliveCached.add(it) }
                }
                if (aliveCached.size >= neededCount) {
                    return@withContext aliveCached.take(neededCount)
                }
            }

            val subnets = loadCachedOrDefaultSubnets()
            val fresh = scanCleanIps(
                subnets = subnets,
                port = safePort,
                maxResults = neededCount.coerceAtLeast(4),
                totalCandidates = sampleCount.coerceAtLeast(32),
                onProgress = { _, _, _, _ -> },
                onHitUpdate = {}
            )
            (aliveCached + fresh).distinctBy { it.ip }.sortedBy { it.latencyMs }.take(neededCount)
        }

    fun buildProfileWithCleanIp(
        base: ProfileItem,
        hit: CleanIpHit,
        cloneIndex: Int = 0
    ): ProfileItem? {
        val rawUri = base.uri.trim()
        if (rawUri.isBlank()) return null
        val cleanIp = hit.ip.trim()
        if (cleanIp.isBlank()) return null
        val origHost = base.originalHost.ifBlank { base.host }.trim()
        val targetPort = hit.port.takeIf { it in 1..65535 } ?: base.port.takeIf { it in 1..65535 } ?: 443
        val suffix = if (cloneIndex > 0) " • CF#$cloneIndex (${hit.latencyMs}ms)" else " • CF (${hit.latencyMs}ms)"
        val cleanBaseName = base.name.replace(Regex("""\s*•\s*CF(?:#\d+)?\s*\([^)]*\)"""), "").trim()
        val newName = "$cleanBaseName$suffix"

        return try {
            val newUri: String = when {
                rawUri.startsWith("vmess://", ignoreCase = true) -> {
                    val b64 = rawUri.substring(8).trim()
                    val decoded = String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), Charsets.UTF_8)
                    val j = JSONObject(decoded)
                    val prevAdd = j.optString("add", origHost).trim()
                    val prevHost = j.optString("host", "").trim()
                    val prevSni = j.optString("sni", "").trim()
                    // Preserve original domain in host/sni before replacing add with Clean IP (critical for Nova/custom CDN!)
                    if (prevHost.isBlank() && prevAdd.isNotBlank() && !prevAdd.all { it.isDigit() || it == '.' }) {
                        j.put("host", prevAdd)
                    }
                    if (prevSni.isBlank() && (prevHost.isNotBlank() || (prevAdd.isNotBlank() && !prevAdd.all { it.isDigit() || it == '.' }))) {
                        j.put("sni", prevHost.ifBlank { prevAdd })
                    }
                    j.put("add", cleanIp)
                    j.put("port", targetPort)
                    j.put("ps", newName)
                    "vmess://" + android.util.Base64.encodeToString(j.toString().toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
                }
                rawUri.contains("://") && rawUri.contains("@") -> {
                    val scheme = rawUri.substringBefore("://")
                    val afterScheme = rawUri.substringAfter("://")
                    val userInfo = afterScheme.substringBefore("@")
                    val hostAndRest = afterScheme.substringAfter("@")
                    val hostPortPart = hostAndRest.substringBefore("?").substringBefore("#")
                    val queryPart = if (hostAndRest.contains("?")) hostAndRest.substringAfter("?").substringBefore("#") else ""
                    val oldHostOnly = hostPortPart.substringBeforeLast(":").removePrefix("[").removeSuffix("]").trim().ifBlank { origHost }

                    val params = LinkedHashMap<String, String>()
                    if (queryPart.isNotBlank()) {
                        queryPart.split("&").forEach { kv ->
                            if (kv.isNotBlank()) {
                                val k = kv.substringBefore("=").trim()
                                val v = kv.substringAfter("=", "")
                                if (k.isNotEmpty()) params[k] = v
                            }
                        }
                    }
                    // Preserve original domain in sni and host if missing (fixes Nova & custom CDN configs!)
                    val isOldDomain = oldHostOnly.isNotBlank() && !oldHostOnly.all { it.isDigit() || it == '.' } && !oldHostOnly.contains(":")
                    val existingHost = params["host"].orEmpty().trim()
                    val existingSni = params["sni"].orEmpty().trim()
                    if (existingHost.isBlank() && isOldDomain) {
                        params["host"] = oldHostOnly
                    }
                    if (existingSni.isBlank() && (existingHost.isNotBlank() || isOldDomain)) {
                        params["sni"] = existingHost.ifBlank { oldHostOnly }
                    }

                    val newQuery = params.entries.joinToString("&") { (k, v) -> "$k=$v" }
                    val encodedName = java.net.URLEncoder.encode(newName, "UTF-8").replace("+", "%20")
                    val ipFormatted = if (cleanIp.contains(":")) "[$cleanIp]" else cleanIp
                    buildString {
                        append(scheme).append("://").append(userInfo).append("@")
                        append(ipFormatted).append(":").append(targetPort)
                        if (newQuery.isNotBlank()) append("?").append(newQuery)
                        append("#").append(encodedName)
                    }
                }
                else -> return null
            }

            val newUid = if (cloneIndex > 0) {
                "${base.uid.take(18)}_cf_${cleanIp.replace('.', '_')}_${cloneIndex}_${System.nanoTime() and 0xFFFF}"
            } else {
                base.uid
            }

            base.copy(
                uid = newUid,
                name = newName,
                uri = newUri,
                host = cleanIp,
                originalHost = origHost.ifBlank { base.host },
                port = targetPort,
                sni = base.sni.ifBlank { origHost },
                pingMs = hit.latencyMs,
                status = "ONLINE",
                isSelected = false
            )
        } catch (_: Throwable) {
            null
        }
    }


    data class ParsedUniversalTargets(
        val explicitEndpoints: List<Pair<String, Int?>>,
        val cidrs: List<String>,
        val inferredSni: String = ""
    )

    /**
     * Parses ANY user input (inline text or imported .txt/.csv file):
     * - Single IPv4 ("1.2.3.4")
     * - IP:Port ("66.33.22.11:443")
     * - CIDR ("151.101.0.0/20")
     * - Dash Range ("104.16.0.1-104.16.0.50")
     * - Hostname/Domain ("myapp.up.railway.app" -> resolves via unpoisoned DNS/DoH & infers SNI)
     */
    fun parseUniversalTargets(raw: String): ParsedUniversalTargets {
        val explicit = ArrayList<Pair<String, Int?>>()
        val seenExplicit = HashSet<String>()
        val cidrs = LinkedHashSet<String>()
        var inferredSni = ""

        val ip4Regex = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})$""")
        val ipPortRegex = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}):(\d{1,5})$""")
        val cidr4Regex = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})/(\d{1,2})$""")
        val range4Regex = Regex("""^(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})\s*-\s*(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})$""")
        val ip6BracketPortRegex = Regex("""^\[([0-9a-fA-F:]+)\]:(\d{1,5})$""")
        val cidr6Regex = Regex("""^\[?([0-9a-fA-F:]+)\]?/(\d{1,3})$""")

        raw.lineSequence().forEach { rawLine ->
            val noComment = rawLine.substringBefore("#").substringBefore("//").trim()
            if (noComment.isEmpty()) return@forEach
            val tokens = if (range4Regex.matches(noComment)) listOf(noComment) else noComment.split(",", ";", "\t", " ")
            for (tRaw in tokens) {
                val tokWithSlash = tRaw.trim()
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .trim()
                if (tokWithSlash.isEmpty()) continue

                // 1. IPv6 CIDR (e.g. 2606:4700::/32)
                val mCidr6 = cidr6Regex.matchEntire(tokWithSlash)
                if (mCidr6 != null && mCidr6.groupValues[1].contains(":")) {
                    val addr6 = mCidr6.groupValues[1]
                    val pref = mCidr6.groupValues[2].toIntOrNull()
                    if (pref != null && pref in 16..128 && isValidIpv6Literal(addr6)) {
                        cidrs.add("$addr6/$pref")
                        continue
                    }
                }

                // 2. [IPv6]:Port
                val mIp6Port = ip6BracketPortRegex.matchEntire(tokWithSlash.substringBefore("/"))
                if (mIp6Port != null) {
                    val addr6 = mIp6Port.groupValues[1]
                    val prt = mIp6Port.groupValues[2].toIntOrNull()
                    if (prt != null && prt in 1..65535 && isValidIpv6Literal(addr6) && seenExplicit.add("[$addr6]:$prt")) {
                        explicit.add(addr6 to prt)
                        continue
                    }
                }

                // 3. Bare IPv6 address (with or without brackets)
                val maybeIp6 = tokWithSlash.substringBefore("/").removeSurrounding("[", "]")
                if (maybeIp6.contains(":") && isValidIpv6Literal(maybeIp6)) {
                    if (seenExplicit.add("[$maybeIp6]:0")) {
                        explicit.add(maybeIp6 to null)
                    }
                    continue
                }

                // 4. IPv4 CIDR
                val mCidr4 = cidr4Regex.matchEntire(tokWithSlash)
                if (mCidr4 != null) {
                    val pref = mCidr4.groupValues[2].toIntOrNull() ?: continue
                    if (pref in 8..32) cidrs.add(tokWithSlash)
                    continue
                }

                // 5. IPv4 Range (a-b)
                val mRange = range4Regex.matchEntire(tRaw.trim())
                if (mRange != null) {
                    val sLong = ipv4ToLong(mRange.groupValues[1])
                    val eLong = ipv4ToLong(mRange.groupValues[2])
                    if (sLong != null && eLong != null && eLong >= sLong) {
                        cidrs.add("${mRange.groupValues[1]}-${mRange.groupValues[2]}")
                    }
                    continue
                }

                val t = tokWithSlash.substringBefore("/").trim()
                val mIpPort = ipPortRegex.matchEntire(t)
                if (mIpPort != null) {
                    val ip = mIpPort.groupValues[1]
                    val prt = mIpPort.groupValues[2].toIntOrNull()
                    if (!isPoisonedIranIp(ip) && prt != null && prt in 1..65535 && seenExplicit.add("$ip:$prt")) {
                        explicit.add(ip to prt)
                    }
                    continue
                }

                if (ip4Regex.matches(t)) {
                    if (!isPoisonedIranIp(t) && seenExplicit.add("$t:0")) {
                        explicit.add(t to null)
                    }
                    continue
                }

                // 6. Domain name (resolve IPv4)
                val hostPart = t.substringBefore(":")
                val portPart = t.substringAfter(":", "").toIntOrNull()?.takeIf { it in 1..65535 }
                if (hostPart.contains(".") && hostPart.all { it.isLetterOrDigit() || it == '.' || it == '-' }) {
                    if (inferredSni.isBlank()) inferredSni = hostPart
                    val resolved = resolveUnpoisonedIpv4Blocking(hostPart, 1500)
                    if (resolved.isNotBlank() && !isPoisonedIranIp(resolved) && seenExplicit.add("$resolved:${portPart ?: 0}")) {
                        explicit.add(resolved to portPart)
                    }
                }
            }
        }
        return ParsedUniversalTargets(explicit, cidrs.toList(), inferredSni)
    }

    private fun deepUniversalVerify(
        ip: String,
        port: Int,
        platform: String,
        probeSni: String,
        timeoutMs: Int = 2200
    ): EdgeVerifyOutcome? {
        val platLow = platform.trim().lowercase(Locale.US)
        if (platLow == "cloudflare") {
            return deepEdgeVerify(ip, port, probeSni.ifBlank { "speed.cloudflare.com" }, timeoutMs)
        }

        val isPlainHttp = port in setOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
        val sniHost = probeSni.ifBlank { defaultSniForPlatform(platLow) }
        val crlf = "\r\n"
        val headReq = (
            "HEAD / HTTP/1.1" + crlf +
                "Host: " + sniHost + crlf +
                "User-Agent: Mozilla/5.0" + crlf +
                "Connection: close" + crlf + crlf
            ).toByteArray(Charsets.US_ASCII)

        val samples = ArrayList<Int>(2)
        var tag = shortBadgeForPlatform(platLow)

        for (attempt in 0 until 2) {
            val rawSock = createProtectedRawSocket()
            rawSock.soTimeout = timeoutMs
            try {
                val t0 = System.nanoTime()
                rawSock.connect(InetSocketAddress(ip, port), timeoutMs)
                val rxBytes: ByteArray = if (isPlainHttp) {
                    val out = rawSock.getOutputStream()
                    out.write(headReq)
                    out.flush()
                    val buf = ByteArray(1024)
                    val n = rawSock.getInputStream().read(buf)
                    if (n > 0) buf.copyOf(n) else ByteArray(0)
                } else {
                    tlsBioTraceProbe(rawSock, sniHost, port, headReq)
                }

                val elapsed = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                if (rxBytes.isEmpty()) {
                    // For non-HTTP custom ports, reject if even TCP/TLS returned zero bytes
                    return null
                }
                val text = String(rxBytes, Charsets.ISO_8859_1)
                if (!text.contains("HTTP/", ignoreCase = true) && !text.contains("fl=")) {
                    return null
                }
                val low = text.lowercase(Locale.US)
                tag = when {
                    low.contains("cf-ray:") -> {
                        val ray = Regex("""cf-ray:\s*[^\r\n-]+-([A-Za-z]{3})""", RegexOption.IGNORE_CASE)
                            .find(text)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
                        if (ray != null) "CF-$ray" else "CF"
                    }
                    low.contains("railway") -> "RAILWAY"
                    low.contains("fastly") || low.contains("x-served-by: cache-") -> {
                        val pop = Regex("""cache-([a-z0-9]+)""", RegexOption.IGNORE_CASE)
                            .find(text)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
                        if (pop != null) "FST-$pop" else "FASTLY"
                    }
                    low.contains("cloudfront") -> "AWS-CF"
                    low.contains("gcore") || low.contains("x-id:") -> "GCORE"
                    low.contains("arvan") -> "ARVAN"
                    else -> tag
                }
                samples.add(elapsed)
            } catch (_: Throwable) {
                return null
            } finally {
                try { rawSock.close() } catch (_: Throwable) {}
            }
        }

        if (samples.size < 2) return null
        val avg = (samples[0] + samples[1]) / 2
        val jitter = abs(samples[1] - samples[0])
        return EdgeVerifyOutcome(avg + jitter * 2, avg, jitter, tag)
    }

    /**
     * Universal Multi-Platform, Multi-Port IP Scanner (Cloudflare, Railway/Fastly, Gcore, CloudFront, Arvan, Custom).
     */
    suspend fun scanUniversalIps(
        platform: String,
        subnets: List<String>,
        explicitTargets: List<Pair<String, Int?>> = emptyList(),
        ports: List<Int> = listOf(443),
        customSni: String = "",
        maxResults: Int = 25,
        totalCandidates: Int = 180,
        onProgress: (percent: Int, tested: Int, total: Int, hitsCount: Int) -> Unit,
        onHitUpdate: (List<CleanIpHit>) -> Unit
    ): List<CleanIpHit> = withContext(Dispatchers.IO) {
        val portList = ports.filter { it in 1..65535 }.distinct().ifEmpty { listOf(443) }
        val platLow = platform.trim().lowercase(Locale.US)
        val probeSni = customSni.trim().ifBlank { defaultSniForPlatform(platLow) }

        // Build (ip, port, sourceLabel) candidate list
        val candidates = ArrayList<Triple<String, Int, String>>()
        val seenCand = HashSet<String>()

        for ((ip, fixedPort) in explicitTargets) {
            val targetPorts = if (fixedPort != null) listOf(fixedPort) else portList
            for (p in targetPorts) {
                if (seenCand.add("$ip:$p")) {
                    candidates.add(Triple(ip, p, "custom"))
                }
            }
        }

        val remainingBudget = (totalCandidates - candidates.size).coerceAtLeast(if (subnets.isNotEmpty() && candidates.isEmpty()) 120 else 0)
        if (subnets.isNotEmpty() && remainingBudget > 0) {
            val perPortCount = (remainingBudget / portList.size).coerceIn(20, 220)
            val sampled = sampleCandidateIps(subnets, perPortCount)
            for ((ip, cidr) in sampled) {
                for (p in portList) {
                    if (seenCand.add("$ip:$p")) {
                        candidates.add(Triple(ip, p, cidr))
                    }
                }
            }
        }

        if (candidates.isEmpty()) return@withContext emptyList()

        val tcpSem = Semaphore(20)
        data class TcpCandidateWin(val tcpMs: Int, val ip: String, val port: Int, val cidr: String)
        val tcpWinners = Collections.synchronizedList(ArrayList<TcpCandidateWin>())
        var tcpDone = 0
        val totalPool = candidates.size

        try {
            coroutineScope {
                candidates.map { (ip, port, cidr) ->
                    async {
                        if (!isActive) return@async
                        tcpSem.withPermit {
                            if (!isActive) return@withPermit
                            val rtt = fastTcpPingBlocking(ip, port, 950)
                            synchronized(tcpWinners) {
                                tcpDone++
                                if (rtt >= 0) {
                                    tcpWinners.add(TcpCandidateWin(rtt, ip, port, cidr))
                                }
                                val pct = (8 + ((tcpDone * 52) / totalPool)).coerceIn(8, 60)
                                onProgress(pct, tcpDone, totalPool, tcpWinners.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            if (tcpWinners.isEmpty()) return@withContext emptyList()

            val shortlist = synchronized(tcpWinners) {
                tcpWinners.sortedBy { it.tcpMs }.take(minOf(32, maxResults + 10))
            }

            val verifySem = Semaphore(8)
            val verifiedHits = Collections.synchronizedList(ArrayList<Pair<Int, CleanIpHit>>())
            var vDone = 0

            coroutineScope {
                shortlist.map { item ->
                    async {
                        if (!isActive) return@async
                        verifySem.withPermit {
                            if (!isActive) return@withPermit
                            val v = deepUniversalVerify(item.ip, item.port, platLow, probeSni, 2200)
                            synchronized(verifiedHits) {
                                vDone++
                                if (v != null) {
                                    val hit = CleanIpHit(
                                        ip = item.ip,
                                        port = item.port,
                                        latencyMs = v.avgRttMs,
                                        subnet = item.cidr,
                                        colo = v.colo,
                                        jitterMs = v.jitterMs,
                                        platform = shortBadgeForPlatform(platLow)
                                    )
                                    verifiedHits.add(v.score to hit)
                                    val live = verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                                    onHitUpdate(live)
                                }
                                val pct = (60 + ((vDone * 40) / shortlist.size.coerceAtLeast(1))).coerceIn(60, 100)
                                onProgress(pct, vDone, shortlist.size, verifiedHits.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            val finalResults: List<CleanIpHit> = synchronized(verifiedHits) {
                if (verifiedHits.isNotEmpty()) {
                    verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                } else {
                    // Fallback to TCP-reachable targets (useful for non-HTTP custom ports / raw proxies!)
                    shortlist.take(maxResults).map { w ->
                        CleanIpHit(
                            ip = w.ip,
                            port = w.port,
                            latencyMs = w.tcpMs,
                            subnet = w.cidr,
                            colo = "TCP",
                            jitterMs = 0,
                            platform = shortBadgeForPlatform(platLow)
                        )
                    }
                }
            }
            onHitUpdate(finalResults)

            if (finalResults.isNotEmpty() && platLow == "cloudflare") {
                synchronized(verifiedPool) {
                    for (h in finalResults) {
                        verifiedPool.removeAll { it.ip == h.ip && it.port == h.port }
                        verifiedPool.add(h)
                    }
                    verifiedPool.sortBy { it.latencyMs }
                    while (verifiedPool.size > 40) verifiedPool.removeAt(verifiedPool.lastIndex)
                }
                saveCachedCleanHits()
            }
            finalResults
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }


    @Volatile
    private var categorizedSubnetsCache: LinkedHashMap<String, List<String>> = buildDefaultCategorizedMap()

    private fun buildDefaultCategorizedMap(): LinkedHashMap<String, List<String>> {
        val parsed = parseCategorizedSubnetsText(DEFAULT_CATEGORIZED_SUBNETS_RAW)
        val out = LinkedHashMap<String, List<String>>()
        parsed.forEach { (k, v) -> if (v.isNotEmpty()) out[k] = v.distinct() }

        // Verified working ArvanCloud ranges (30 CIDRs)
        out["ARVAN"] = listOf(
            "128.0.105.0/24", "185.206.92.0/22", "185.220.224.0/23", "185.220.227.0/24",
            "185.226.116.0/22", "185.228.236.0/23", "185.228.238.0/24", "185.231.180.0/22",
            "185.239.104.0/22", "185.74.165.0/24", "185.97.116.0/22", "188.121.96.0/19",
            "188.213.196.0/22", "193.176.242.0/23", "37.152.176.0/20", "37.32.1.0/24",
            "37.32.16.0/20", "37.32.2.0/24", "37.32.4.0/22", "37.32.8.0/21",
            "45.156.180.0/22", "45.156.192.0/22", "45.82.136.0/22", "5.253.24.0/22",
            "5.253.27.0/24", "94.101.176.0/20", "95.38.112.0/21", "95.38.160.0/21",
            "95.38.176.0/20", "95.38.232.0/21"
        )

        // Ensure Akamai has healthy edge subnets
        val akamaiCore = listOf(
            "23.32.0.0/16", "23.36.0.0/16", "23.44.0.0/16", "23.48.0.0/16",
            "23.52.0.0/16", "23.64.0.0/16", "23.72.0.0/16", "23.192.0.0/16",
            "23.200.0.0/16", "23.212.0.0/16", "104.64.0.0/16", "104.80.0.0/16",
            "104.96.0.0/16", "104.112.0.0/16", "184.24.0.0/16", "184.50.0.0/16",
            "2.16.0.0/16", "2.20.0.0/16"
        )
        out["AKAMAI"] = (akamaiCore + (out["AKAMAI"] ?: emptyList())).distinct()

        // IPv6 CDN Ranges
        out["CLOUDFLARE_IPV6"] = listOf(
            "2606:4700::/32", "2400:cb00::/32", "2606:4700:4700::/48",
            "2803:f800::/32", "2405:b500::/32", "2405:8100::/32",
            "2a06:98c0::/29", "2c0f:f248::/32"
        )
        out["AKAMAI_IPV6"] = listOf(
            "2600:1400::/24", "2600:1406::/32", "2600:1408::/32",
            "2a02:26f0::/32", "2600:1417::/32"
        )
        out["FASTLY_IPV6"] = listOf(
            "2a04:4e40::/32", "2a04:4e42::/32"
        )

        // Iranian Datacenter Categories
        out["IR_DERAK"] = listOf("5.145.112.0/22", "185.110.188.0/22", "185.143.232.0/22")
        out["IR_ASIATECH"] = listOf("185.4.28.0/22", "185.126.200.0/22", "194.5.176.0/22", "79.175.132.0/22", "185.94.96.0/22")
        out["IR_SHATEL"] = listOf("185.8.172.0/22", "85.15.0.0/18", "185.164.72.0/22", "94.182.128.0/18")
        out["IR_PARSPACK"] = listOf("185.105.236.0/22", "185.141.104.0/22", "185.190.20.0/22", "194.33.104.0/22")
        out["IR_AFRANET"] = listOf("79.127.0.0/17", "185.112.32.0/22", "217.219.0.0/18")
        out["IR_MOBINNET"] = listOf("5.200.64.0/18", "185.55.224.0/22", "37.255.128.0/18")

        return out
    }

    fun getAvailableDatacenterTags(): List<String> {
        val tags = ArrayList<String>()
        tags.add("ALL")
        categorizedSubnetsCache.keys.forEach { if (it !in tags) tags.add(it) }
        if ("CUSTOM" !in tags) tags.add("CUSTOM")
        return tags
    }

    fun getSubnetsForDatacenterTag(tag: String): List<String> {
        val key = tag.trim().uppercase(Locale.US)
        if (key == "ALL") {
            val mixed = ArrayList<String>()
            categorizedSubnetsCache.values.forEach { list ->
                mixed.addAll(list.take(8))
            }
            return mixed.distinct()
        }
        categorizedSubnetsCache[key]?.takeIf { it.isNotEmpty() }?.let { return it }
        return when (key) {
            "RAILWAY", "FASTLY" -> categorizedSubnetsCache["FASTLY_RAILWAY"] ?: RAILWAY_FASTLY_SUBNETS
            "AWS" -> categorizedSubnetsCache["CLOUDFRONT"] ?: CLOUDFRONT_SUBNETS
            else -> defaultSubnetsForPlatform(key)
        }
    }


    private val repoFetchClient: OkHttpClient by lazy {
        val sf = object : SocketFactory() {
            override fun createSocket() = createProtectedRawSocket()
            override fun createSocket(h: String?, p: Int) = createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 3500) }
            override fun createSocket(h: String?, p: Int, lh: java.net.InetAddress?, lp: Int) = createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 3500) }
            override fun createSocket(h: java.net.InetAddress?, p: Int) = createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 3500) }
            override fun createSocket(a: java.net.InetAddress?, p: Int, la: java.net.InetAddress?, lp: Int) = createProtectedRawSocket().apply { connect(InetSocketAddress(a, p), 3500) }
        }
        OkHttpClient.Builder()
            .socketFactory(sf)
            .connectTimeout(4000, TimeUnit.MILLISECONDS)
            .readTimeout(5000, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    suspend fun fetchCategorizedSubnetsFromGithub(repoUrl: String = DEFAULT_GITHUB_SUBNETS_URL): Map<String, List<String>> =
        withContext(Dispatchers.IO) {
            try {
                val url = repoUrl.trim().ifBlank { DEFAULT_GITHUB_SUBNETS_URL }
                val req = Request.Builder().url(url).header("User-Agent", "Alan-RIP-Dpi/2.3.0").get().build()
                val raw = repoFetchClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
                if (raw.isNotBlank()) {
                    val parsed = parseCategorizedSubnetsText(raw)
                    if (parsed.isNotEmpty()) {
                        val merged = buildDefaultCategorizedMap()
                        parsed.forEach { (k, v) ->
                            if (v.isNotEmpty()) merged[k] = v.distinct()
                        }
                        categorizedSubnetsCache = merged
                        return@withContext merged
                    }
                }
            } catch (_: Throwable) {
            }
            categorizedSubnetsCache
        }

    /**
     * Automatically identifies which datacenter ANY IPv4 belongs to via CIDR range matching
     * across all categorized blocks (Cloudflare, Akamai, Fastly/Railway, CloudFront, Gcore, Arvan, Edgio, Bunny, GCP, Azure).
     */
    fun identifyDatacenterByIpCidr(ip: String): String {
        val ipVal = ipv4ToLong(ip.trim()) ?: return "Unknown DC"
        for ((tag, cidrs) in categorizedSubnetsCache) {
            for (cidr in cidrs) {
                val slash = cidr.indexOf('/')
                if (slash <= 0) continue
                val netIp = ipv4ToLong(cidr.substring(0, slash)) ?: continue
                val prefix = cidr.substring(slash + 1).toIntOrNull() ?: continue
                if (prefix !in 0..32) continue
                val mask = if (prefix == 0) 0L else (-1L shl (32 - prefix)) and 0xFFFFFFFFL
                if ((ipVal and mask) == (netIp and mask)) {
                    return datacenterDisplayName(tag)
                }
            }
        }
        return "Custom / ISP Edge"
    }

    private fun detectDatacenterFromHeadersAndIp(ip: String, responseText: String, fallbackTag: String): Pair<String, String> {
        val low = responseText.lowercase(Locale.US)
        val cidrDc = identifyDatacenterByIpCidr(ip)

        return when {
            low.contains("cf-ray:") || low.contains("server: cloudflare") || low.contains("fl=") -> {
                val ray = Regex("""cf-ray:\s*[^\r\n-]+-([A-Za-z]{3})""", RegexOption.IGNORE_CASE)
                    .find(responseText)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
                    ?: extractColo(responseText).takeIf { it != "CF" }
                "Cloudflare" to (ray ?: "CF")
            }
            low.contains("akamaighost") || low.contains("x-akamai") || low.contains("akamai") -> {
                "Akamai" to "AKAMAI"
            }
            low.contains("railway") -> {
                "Fastly / Railway" to "RAILWAY"
            }
            low.contains("fastly") || low.contains("x-served-by: cache-") -> {
                val pop = Regex("""cache-([a-z0-9]+)""", RegexOption.IGNORE_CASE)
                    .find(responseText)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
                "Fastly / Railway" to (pop ?: "FASTLY")
            }
            low.contains("cloudfront") || low.contains("x-amz-cf-") -> {
                val pop = Regex("""x-amz-cf-pop:\s*([A-Za-z0-9]+)""", RegexOption.IGNORE_CASE)
                    .find(responseText)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
                "AWS CloudFront" to (pop ?: "AWS-CF")
            }
            low.contains("gcore") || low.contains("x-id:") -> {
                "Gcore" to "GCORE"
            }
            low.contains("arvan") -> {
                "ArvanCloud" to "ARVAN"
            }
            low.contains("bunnycdn") || low.contains("server: bunny") -> {
                "BunnyCDN" to "BUNNY"
            }
            low.contains("ecacc") || low.contains("edgio") || low.contains("ecs (") -> {
                "Edgio" to "EDGIO"
            }
            low.contains("server: gws") || low.contains("server: esf") || low.contains("server: sffe") -> {
                "Google Cloud / GCP" to "GCP"
            }
            low.contains("x-azure-ref") || low.contains("server: microsoft") -> {
                "Microsoft Azure" to "AZURE"
            }
            cidrDc != "Custom / ISP Edge" -> {
                cidrDc to "TLS-OK"
            }
            else -> {
                val fb = if (fallbackTag.equals("ALL", true) || fallbackTag.equals("CUSTOM", true)) {
                    "Custom Edge"
                } else {
                    datacenterDisplayName(fallbackTag)
                }
                fb to "HTTP-OK"
            }
        }
    }

    private fun deepAdaptiveProbe(
        ip: String,
        port: Int,
        platformTag: String,
        probeSni: String,
        timeoutMs: Int,
        probeCount: Int,
        delayMs: Int
    ): Triple<EdgeVerifyOutcome, String, String>? {
        val cidrGuess = identifyDatacenterByIpCidr(ip)
        val isCfIp = platformTag.equals("CLOUDFLARE", true) || cidrGuess == "Cloudflare"
        val isPlainHttp = port in setOf(80, 8080, 8880, 2052, 2082, 2086, 2095)
        val sniHost = probeSni.trim().ifBlank {
            if (isCfIp) "speed.cloudflare.com" else defaultSniForPlatformV2(
                if (cidrGuess != "Custom / ISP Edge") cidrGuess else platformTag
            )
        }
        val path = if (isCfIp) "/cdn-cgi/trace" else "/"
        val method = if (isCfIp) "GET" else "HEAD"
        val crlf = "\r\n"
        val reqBytes = (
            "$method $path HTTP/1.1" + crlf +
                "Host: " + sniHost + crlf +
                "User-Agent: Mozilla/5.0" + crlf +
                "Connection: close" + crlf + crlf
            ).toByteArray(Charsets.US_ASCII)

        val probes = probeCount.coerceIn(1, 5)
        val samples = ArrayList<Int>(probes)
        var detectedDc = cidrGuess
        var detectedPop = "OK"

        for (attempt in 0 until probes) {
            if (attempt > 0 && delayMs > 0) {
                try {
                    val jitter = kotlin.random.Random.nextInt(0, (delayMs / 2).coerceAtLeast(15))
                    Thread.sleep((delayMs + jitter).toLong())
                } catch (_: InterruptedException) {
                    return null
                }
            }
            val rawSock = createProtectedRawSocket()
            rawSock.soTimeout = timeoutMs
            try {
                val t0 = System.nanoTime()
                rawSock.connect(InetSocketAddress(ip, port), timeoutMs)
                val rxBytes: ByteArray = if (isPlainHttp) {
                    val out = rawSock.getOutputStream()
                    out.write(reqBytes)
                    out.flush()
                    val buf = ByteArray(1024)
                    val n = rawSock.getInputStream().read(buf)
                    if (n > 0) buf.copyOf(n) else ByteArray(0)
                } else {
                    tlsBioTraceProbe(rawSock, sniHost, port, reqBytes)
                }
                if (rxBytes.isEmpty()) return null
                val text = String(rxBytes, Charsets.ISO_8859_1)
                if (!text.contains("HTTP/", ignoreCase = true) && !text.contains("fl=")) return null

                val (dcName, popTag) = detectDatacenterFromHeadersAndIp(ip, text, platformTag)
                detectedDc = dcName
                detectedPop = popTag
                val elapsed = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                samples.add(elapsed)
            } catch (_: Throwable) {
                return null
            } finally {
                try { rawSock.close() } catch (_: Throwable) {}
            }
        }

        if (samples.isEmpty()) return null
        val avg = samples.sum() / samples.size
        val jitter = if (samples.size >= 2) (samples.max() - samples.min()) else 0
        val outcome = EdgeVerifyOutcome(avg + jitter * 2, avg, jitter, detectedPop)
        return Triple(outcome, detectedDc, detectedPop)
    }

    /**
     * Upgraded Universal Scanner supporting:
     * - Gentle Mode (anti-ISP-block pacing with low workers + randomized delay)
     * - Custom workers, timeoutMs, probeCount, delayMs
     * - Automatic Datacenter identification for EVERY IP (Cloudflare, Akamai, Fastly/Railway, CloudFront, Gcore, Arvan, Edgio, Bunny, GCP, Azure, Custom)
     */
    suspend fun scanUniversalIpsTuned(
        platformTag: String,
        subnets: List<String>,
        explicitTargets: List<Pair<String, Int?>> = emptyList(),
        ports: List<Int> = listOf(443),
        customSni: String = "",
        maxResults: Int = 25,
        totalCandidates: Int = 180,
        gentleMode: Boolean = false,
        workers: Int = 20,
        timeoutMs: Int = 1800,
        probeCount: Int = 2,
        delayMs: Int = 0,
        onProgress: (percent: Int, tested: Int, total: Int, hitsCount: Int) -> Unit,
        onHitUpdate: (List<CleanIpHit>) -> Unit
    ): List<CleanIpHit> = withContext(Dispatchers.IO) {
        val portList = ports.filter { it in 1..65535 }.distinct().ifEmpty { listOf(443) }
        val effWorkers = if (gentleMode) workers.coerceIn(1, 5) else workers.coerceIn(2, 40)
        val effTimeout = if (gentleMode) timeoutMs.coerceIn(1400, 6000) else timeoutMs.coerceIn(450, 6000)
        val effProbes = probeCount.coerceIn(1, 5)
        val effDelay = if (gentleMode) delayMs.coerceAtLeast(240).coerceAtMost(1500) else delayMs.coerceIn(0, 1500)
        val effCandidates = if (gentleMode) totalCandidates.coerceAtMost(96) else totalCandidates.coerceIn(30, 260)

        val candidates = ArrayList<Triple<String, Int, String>>()
        val seenCand = HashSet<String>()

        for ((ip, fixedPort) in explicitTargets) {
            val targetPorts = if (fixedPort != null) listOf(fixedPort) else portList
            for (p in targetPorts) {
                if (seenCand.add("$ip:$p")) {
                    candidates.add(Triple(ip, p, "direct"))
                }
            }
        }

        val remainingBudget = (effCandidates - candidates.size).coerceAtLeast(if (subnets.isNotEmpty() && candidates.isEmpty()) 80 else 0)
        if (subnets.isNotEmpty() && remainingBudget > 0) {
            val ipsNeeded = when {
                portList.size <= 1 -> remainingBudget.coerceIn(24, 220)
                portList.size <= 6 -> (remainingBudget / portList.size).coerceIn(14, 90)
                portList.size <= 20 -> (remainingBudget / portList.size).coerceIn(6, 28)
                else -> 6
            }
            val sampled = sampleCandidateIps(subnets, ipsNeeded)
            for ((ip, cidr) in sampled) {
                for (p in portList) {
                    if (seenCand.add("$ip:$p")) {
                        candidates.add(Triple(ip, p, cidr))
                    }
                }
            }
        }

        if (candidates.isEmpty()) return@withContext emptyList()

        val tcpSem = Semaphore(effWorkers)
        data class TcpWin(val tcpMs: Int, val ip: String, val port: Int, val cidr: String)
        val tcpWinners = Collections.synchronizedList(ArrayList<TcpWin>())
        var tcpDone = 0
        val totalPool = candidates.size

        try {
            coroutineScope {
                candidates.map { (ip, port, cidr) ->
                    async {
                        if (!isActive) return@async
                        tcpSem.withPermit {
                            if (!isActive) return@withPermit
                            if (effDelay > 0) {
                                val sleepJit = effDelay + kotlin.random.Random.nextInt(0, (effDelay / 2).coerceAtLeast(35))
                                delay(sleepJit.toLong())
                            }
                            val rtt = fastTcpPingBlocking(ip, port, effTimeout.coerceAtMost(2400))
                            synchronized(tcpWinners) {
                                tcpDone++
                                if (rtt >= 0) {
                                    tcpWinners.add(TcpWin(rtt, ip, port, cidr))
                                }
                                val pct = (8 + ((tcpDone * 52) / totalPool)).coerceIn(8, 60)
                                onProgress(pct, tcpDone, totalPool, tcpWinners.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            if (tcpWinners.isEmpty()) return@withContext emptyList()

            val shortlist = synchronized(tcpWinners) {
                tcpWinners.sortedBy { it.tcpMs }.take(minOf(36, maxResults + 12))
            }

            val verifySem = Semaphore((effWorkers / 2).coerceIn(1, 10))
            val verifiedHits = Collections.synchronizedList(ArrayList<Pair<Int, CleanIpHit>>())
            var vDone = 0

            coroutineScope {
                shortlist.map { item ->
                    async {
                        if (!isActive) return@async
                        verifySem.withPermit {
                            if (!isActive) return@withPermit
                            if (effDelay > 0) {
                                delay((effDelay / 2).toLong())
                            }
                            val res = deepAdaptiveProbe(
                                ip = item.ip,
                                port = item.port,
                                platformTag = platformTag,
                                probeSni = customSni,
                                timeoutMs = effTimeout,
                                probeCount = effProbes,
                                delayMs = effDelay
                            )
                            synchronized(verifiedHits) {
                                vDone++
                                if (res != null) {
                                    val (outcome, dcName, popTag) = res
                                    val hit = CleanIpHit(
                                        ip = item.ip,
                                        port = item.port,
                                        latencyMs = outcome.avgRttMs,
                                        subnet = item.cidr,
                                        colo = popTag,
                                        jitterMs = outcome.jitterMs,
                                        platform = dcName
                                    )
                                    verifiedHits.add(outcome.score to hit)
                                    val live = verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                                    onHitUpdate(live)
                                }
                                val pct = (60 + ((vDone * 40) / shortlist.size.coerceAtLeast(1))).coerceIn(60, 100)
                                onProgress(pct, vDone, shortlist.size, verifiedHits.size)
                            }
                        }
                    }
                }.awaitAll()
            }

            val finalResults: List<CleanIpHit> = synchronized(verifiedHits) {
                if (verifiedHits.isNotEmpty()) {
                    verifiedHits.sortedBy { it.first }.map { it.second }.take(maxResults)
                } else {
                    shortlist.take(maxResults).map { w ->
                        CleanIpHit(
                            ip = w.ip,
                            port = w.port,
                            latencyMs = w.tcpMs,
                            subnet = w.cidr,
                            colo = "TCP",
                            jitterMs = 0,
                            platform = identifyDatacenterByIpCidr(w.ip)
                        )
                    }
                }
            }
            onHitUpdate(finalResults)

            val cfOnly = finalResults.filter { it.platform.equals("Cloudflare", ignoreCase = true) }
            if (cfOnly.isNotEmpty()) {
                synchronized(verifiedPool) {
                    for (h in cfOnly) {
                        verifiedPool.removeAll { it.ip == h.ip && it.port == h.port }
                        verifiedPool.add(h)
                    }
                    verifiedPool.sortBy { it.latencyMs }
                    while (verifiedPool.size > 40) verifiedPool.removeAt(verifiedPool.lastIndex)
                }
                saveCachedCleanHits()
            }
            finalResults
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun extractColo(resp: String): String {
        for (line in resp.lines()) {
            val t = line.trim()
            if (t.startsWith("colo=", ignoreCase = true)) {
                return t.substringAfter("=").trim().uppercase(Locale.US).take(4).ifBlank { "CF" }
            }
            if (t.startsWith("cf-ray:", ignoreCase = true) && t.contains("-")) {
                return t.substringAfterLast("-").trim().uppercase(Locale.US).take(4).ifBlank { "CF" }
            }
        }
        return "CF"
    }

    private fun ipv4ToLong(ip: String): Long? {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return null
        var acc = 0L
        for (p in parts) {
            val n = p.toLongOrNull() ?: return null
            if (n !in 0L..255L) return null
            acc = (acc shl 8) or n
        }
        return acc and 0xFFFFFFFFL
    }

    private fun longToIpv4(v: Long): String {
        val u = v and 0xFFFFFFFFL
        return "${(u ushr 24) and 0xFFL}.${(u ushr 16) and 0xFFL}.${(u ushr 8) and 0xFFL}.${u and 0xFFL}"
    }

    private fun loadCachedCleanHits() {
        if (!verifiedHitsCacheFile.exists()) return
        try {
            val arr = JSONArray(verifiedHitsCacheFile.readText(Charsets.UTF_8))
            synchronized(verifiedPool) {
                verifiedPool.clear()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val ip = o.optString("ip", "")
                    if (ip.isNotEmpty()) {
                        verifiedPool.add(
                            CleanIpHit(
                                ip = ip,
                                port = o.optInt("port", 443),
                                latencyMs = o.optInt("latencyMs", 120),
                                subnet = o.optString("subnet", ""),
                                colo = o.optString("colo", "CF")
                            )
                        )
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveCachedCleanHits() {
        try {
            val arr = JSONArray()
            val snap = synchronized(verifiedPool) { verifiedPool.toList() }
            for (h in snap) {
                arr.put(
                    JSONObject().apply {
                        put("ip", h.ip)
                        put("port", h.port)
                        put("latencyMs", h.latencyMs)
                        put("subnet", h.subnet)
                        put("colo", h.colo)
                    }
                )
            }
            verifiedHitsCacheFile.writeText(arr.toString(), Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }
}
