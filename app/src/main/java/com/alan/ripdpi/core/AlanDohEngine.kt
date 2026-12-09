package com.alan.ripdpi.core

import android.os.Build
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class DohEndpointSpec(
    val id: String,
    val name: String,
    val url: String,
    val bootstrapIp: String = "",
    val category: String = "Global"
)

data class DohProbeResult(
    val id: String,
    val name: String,
    val url: String,
    val bootstrapIp: String,
    val category: String,
    val latencyMs: Int,
    val resolvedSampleIp: String,
    val isHealthy: Boolean,
    val statusDetail: String,
    val protocol: String = "DoH",
    val leakFree: Boolean = false,
    val flowOk: Boolean = false
)

/**
 * Multi-Protocol DNS Scanner & Wire-Format Forwarder (Zero-ADB):
 * Supports DoH (https://), DoT (tls://), DNS-over-TCP (tcp://), and UDP (udp://)
 * over both IPv4 & IPv6, including legacy/IP+SNI forms like:
 * - tls://94.140.14.140
 * - tls://94.140.14.140/unfiltered.adguard-dns.com
 * - https://1.1.1.1/dns-query
 * - https://1.1.1.1/cloudflare-dns.com/dns-query
 * - tcp://8.8.8.8:53
 * - udp://1.1.1.1:53
 */
object AlanDohEngine {

    val BUILTIN_DOH_SERVERS: List<DohEndpointSpec> = listOf(
        // Fast DoT IP / Legacy endpoints
        DohEndpointSpec("dot-adguard-ip", "AdGuard DoT (IP)", "tls://94.140.14.140", "94.140.14.140", "DoT"),
        DohEndpointSpec("dot-adguard-def", "AdGuard DoT Filter", "tls://94.140.14.14", "94.140.14.14", "DoT"),
        DohEndpointSpec("dot-cf-1111", "Cloudflare DoT (1.1.1.1)", "tls://1.1.1.1/cloudflare-dns.com", "1.1.1.1", "DoT"),
        DohEndpointSpec("dot-cf-1001", "Cloudflare DoT (1.0.0.1)", "tls://1.0.0.1/cloudflare-dns.com", "1.0.0.1", "DoT"),
        DohEndpointSpec("dot-quad9-ip", "Quad9 DoT (9.9.9.9)", "tls://9.9.9.9/dns.quad9.net", "9.9.9.9", "DoT"),
        DohEndpointSpec("dot-google-ip", "Google DoT (8.8.8.8)", "tls://8.8.8.8/dns.google", "8.8.8.8", "DoT"),
        DohEndpointSpec("dot-mullvad", "Mullvad DoT", "tls://194.242.2.2/dns.mullvad.net", "194.242.2.2", "DoT"),
        DohEndpointSpec("dot-controld", "ControlD DoT", "tls://76.76.2.0/p0.freedns.controld.com", "76.76.2.0", "DoT"),
        DohEndpointSpec("dot-sb", "DNS.SB DoT", "tls://185.222.222.222/dot.sb", "185.222.222.222", "DoT"),
        // DoH Global & Anti-DPI
        DohEndpointSpec("cf-main", "Cloudflare DoH", "https://cloudflare-dns.com/dns-query", "172.64.154.14", "DoH"),
        DohEndpointSpec("cf-mozilla", "Cloudflare Mozilla DoH", "https://mozilla.cloudflare-dns.com/dns-query", "104.16.249.249", "DoH"),
        DohEndpointSpec("google-dns", "Google Public DoH", "https://dns.google/dns-query", "8.8.8.8", "DoH"),
        DohEndpointSpec("quad9-main", "Quad9 Secure DoH", "https://dns.quad9.net/dns-query", "9.9.9.9", "DoH"),
        DohEndpointSpec("quad9-ecs", "Quad9 ECS DoH", "https://dns11.quad9.net/dns-query", "149.112.112.11", "DoH"),
        DohEndpointSpec("rethink-sky", "RethinkDNS Sky", "https://sky.rethinkdns.com/dns-query", "172.64.154.14", "DoH"),
        DohEndpointSpec("rethink-max", "RethinkDNS Max", "https://max.rethinkdns.com/dns-query", "104.18.32.47", "DoH"),
        DohEndpointSpec("mullvad-base", "Mullvad DoH", "https://dns.mullvad.net/dns-query", "194.242.2.2", "DoH"),
        DohEndpointSpec("adguard-default", "AdGuard DoH", "https://dns.adguard-dns.com/dns-query", "94.140.14.14", "DoH"),
        DohEndpointSpec("adguard-unfiltered", "AdGuard Unfiltered DoH", "https://unfiltered.adguard-dns.com/dns-query", "94.140.14.140", "DoH"),
        DohEndpointSpec("controld-free", "ControlD DoH", "https://freedns.controld.com/p0", "76.76.2.0", "DoH"),
        DohEndpointSpec("wikimedia", "Wikimedia DoH", "https://wikimedia-dns.org/dns-query", "185.71.138.138", "DoH"),
        DohEndpointSpec("opendns", "Cisco OpenDNS DoH", "https://doh.opendns.com/dns-query", "208.67.222.222", "DoH"),
        DohEndpointSpec("cleanbrowsing", "CleanBrowsing DoH", "https://doh.cleanbrowsing.org/doh/security-filter/", "185.228.168.9", "DoH"),
        DohEndpointSpec("dns-sb", "DNS.SB DoH", "https://doh.dns.sb/dns-query", "185.222.222.222", "DoH"),
        DohEndpointSpec("switch-ch", "SWITCH Switzerland", "https://dns.switch.ch/dns-query", "130.59.31.248", "DoH"),
        DohEndpointSpec("digitale-ch", "Digitale Gesellschaft", "https://dns.digitale-gesellschaft.ch/dns-query", "185.95.218.42", "DoH"),
        DohEndpointSpec("libredns", "LibreDNS Europe", "https://doh.libredns.gr/dns-query", "116.202.176.26", "DoH"),
        DohEndpointSpec("ffmuc-de", "FFMUC Germany", "https://doh.ffmuc.net/dns-query", "5.1.66.255", "DoH"),
        DohEndpointSpec("shecan-ir", "Shecan DoH", "https://free.shecan.ir/dns-query", "178.22.122.100", "Iran"),
        DohEndpointSpec("electro-ir", "Electro DoH", "https://78.157.42.100/dns-query", "78.157.42.100", "Iran"),
        // TCP & UDP endpoints (Gaming / Direct)
        DohEndpointSpec("tcp-adguard", "AdGuard TCP", "tcp://94.140.14.140:53", "94.140.14.140", "TCP"),
        DohEndpointSpec("tcp-quad9", "Quad9 TCP", "tcp://9.9.9.9:53", "9.9.9.9", "TCP"),
        DohEndpointSpec("tcp-cf", "Cloudflare TCP", "tcp://1.1.1.1:53", "1.1.1.1", "TCP"),
        DohEndpointSpec("udp-shecan", "Shecan UDP (Gaming)", "udp://178.22.122.100:53", "178.22.122.100", "UDP"),
        DohEndpointSpec("udp-electro", "Electro UDP (Gaming)", "udp://78.157.42.100:53", "78.157.42.100", "UDP"),
        DohEndpointSpec("udp-radar", "Radar Game UDP", "udp://10.202.10.10:53", "10.202.10.10", "UDP"),
        DohEndpointSpec("udp-cf", "Cloudflare UDP", "udp://1.1.1.1:53", "1.1.1.1", "UDP"),
        DohEndpointSpec("udp-google", "Google UDP", "udp://8.8.8.8:53", "8.8.8.8", "UDP")
    )

    private val customServers = Collections.synchronizedList(ArrayList<DohEndpointSpec>())
    private val verifiedResults = Collections.synchronizedList(ArrayList<DohProbeResult>())
    private val resolvedCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var persistenceFile: File? = null

    @Volatile
    var activeDohUrl: String = "https://cloudflare-dns.com/dns-query"

    @Volatile
    var activeBootstrapIp: String = "172.64.154.14"

    private val permissiveSslContext: SSLContext by lazy {
        val tm = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        })
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }
    }

    data class ParsedDnsAddress(
        val protocol: String, // DOH | DOT | TCP | UDP
        val connectHost: String,
        val port: Int,
        val sniHost: String,
        val dohPath: String,
        val displayUrl: String
    )

    fun attachStorageDir(filesDir: File) {
        val f = File(filesDir, "custom_dns_servers.json")
        persistenceFile = f
        loadCustomServersFromDisk(f)
    }

    private fun loadCustomServersFromDisk(file: File) {
        if (!file.exists()) return
        try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val loaded = ArrayList<DohEndpointSpec>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url", "").trim()
                if (url.isEmpty()) continue
                loaded.add(
                    DohEndpointSpec(
                        id = o.optString("id", "custom-${url.hashCode()}"),
                        name = o.optString("name", detectDisplayName(url)),
                        url = url,
                        bootstrapIp = o.optString("bootstrapIp", ""),
                        category = o.optString("category", detectProtocolTag(url))
                    )
                )
            }
            synchronized(customServers) {
                customServers.clear()
                customServers.addAll(loaded)
            }
        } catch (_: Throwable) {
        }
    }

    private fun saveCustomServersToDisk() {
        val f = persistenceFile ?: return
        try {
            val arr = JSONArray()
            synchronized(customServers) {
                for (s in customServers) {
                    arr.put(JSONObject().apply {
                        put("id", s.id)
                        put("name", s.name)
                        put("url", s.url)
                        put("bootstrapIp", s.bootstrapIp)
                        put("category", s.category)
                    })
                }
            }
            f.writeText(arr.toString(2), Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }

    fun getAllConfiguredEndpoints(): List<DohEndpointSpec> {
        val merged = LinkedHashMap<String, DohEndpointSpec>()
        synchronized(customServers) {
            for (s in customServers) merged[s.url] = s
        }
        for (s in BUILTIN_DOH_SERVERS) {
            merged.putIfAbsent(s.url, s)
        }
        return merged.values.toList()
    }

    fun getVerifiedResults(): List<DohProbeResult> = synchronized(verifiedResults) { verifiedResults.toList() }

    fun clearCustomServers() {
        synchronized(customServers) { customServers.clear() }
        saveCustomServersToDisk()
    }

    /**
     * Parses raw text containing any mix of:
     * - https://... (DoH, IP or domain, optional /sni/dns-query)
     * - tls://... (DoT, IP or domain, optional :port, optional /sni)
     * - tcp://... (TCP DNS)
     * - udp://... (UDP DNS)
     * - Bare IPv4 / IPv6 addresses (converted using defaultScheme: "tls", "https", "tcp", "udp")
     */
    fun addCustomDohUrls(rawText: String, defaultScheme: String = "tls"): Int {
        var added = 0
        val defSch = defaultScheme.trim().lowercase(Locale.US).ifBlank { "tls" }
        rawText.lineSequence()
            .map { it.substringBefore("#").trim() }
            .filter { it.isNotEmpty() }
            .forEach { rawLine ->
                val tokens = rawLine.split(",", ";", "\t", " ").map { it.trim() }.filter { it.isNotEmpty() }
                for (tok in tokens) {
                    val normalized = normalizeDnsInputToken(tok, defSch) ?: continue
                    val parsed = parseDnsAddress(normalized) ?: continue
                    val bootIp = if (isIpLiteral(parsed.connectHost)) parsed.connectHost else ""
                    val spec = DohEndpointSpec(
                        id = "custom-${normalized.hashCode()}",
                        name = detectDisplayName(normalized),
                        url = normalized,
                        bootstrapIp = bootIp,
                        category = parsed.protocol
                    )
                    synchronized(customServers) {
                        if (customServers.none { it.url.equals(normalized, ignoreCase = true) }) {
                            customServers.add(0, spec)
                            added++
                        }
                    }
                }
            }
        if (added > 0) saveCustomServersToDisk()
        return added
    }

    private fun normalizeDnsInputToken(tok: String, defaultScheme: String): String? {
        val low = tok.lowercase(Locale.US)
        if (low.startsWith("https://") || low.startsWith("tls://") || low.startsWith("tcp://") || low.startsWith("udp://")) {
            return tok
        }
        // Bare IPv4, [IPv6], IPv6, or IP:Port
        val clean = tok.removeSurrounding("[", "]")
        if (isValidIpv4(clean)) {
            return when (defaultScheme) {
                "https", "doh" -> "https://$clean/dns-query"
                "tcp" -> "tcp://$clean:53"
                "udp" -> "udp://$clean:53"
                else -> "tls://$clean"
            }
        }
        if (isValidIpv6(clean)) {
            return when (defaultScheme) {
                "https", "doh" -> "https://[$clean]/dns-query"
                "tcp" -> "tcp://[$clean]:53"
                "udp" -> "udp://[$clean]:53"
                else -> "tls://[$clean]"
            }
        }
        // Bare IPv4:port
        val hostPart = tok.substringBefore(":")
        val portPart = tok.substringAfter(":", "").toIntOrNull()
        if (portPart != null && portPart in 1..65535 && isValidIpv4(hostPart)) {
            return when (defaultScheme) {
                "https", "doh" -> "https://$hostPart:$portPart/dns-query"
                "tcp" -> "tcp://$hostPart:$portPart"
                "udp" -> "udp://$hostPart:$portPart"
                else -> "tls://$hostPart:$portPart"
            }
        }
        return null
    }

    fun detectProtocolTag(url: String): String {
        val low = url.trim().lowercase(Locale.US)
        return when {
            low.startsWith("tls://") -> "DoT"
            low.startsWith("tcp://") -> "TCP"
            low.startsWith("udp://") -> "UDP"
            else -> "DoH"
        }
    }

    private fun detectDisplayName(url: String): String {
        val parsed = parseDnsAddress(url) ?: return "Custom DNS"
        val proto = parsed.protocol
        return if (parsed.sniHost.isNotBlank() && parsed.sniHost != parsed.connectHost) {
            "$proto ${parsed.connectHost} (${parsed.sniHost.take(18)})"
        } else {
            "$proto ${parsed.connectHost}"
        }
    }

    fun parseDnsAddress(rawUrl: String): ParsedDnsAddress? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val low = trimmed.lowercase(Locale.US)
        val (proto, defaultPort, rest) = when {
            low.startsWith("https://") -> Triple("DoH", 443, trimmed.substring(8))
            low.startsWith("tls://") -> Triple("DoT", 853, trimmed.substring(6))
            low.startsWith("tcp://") -> Triple("TCP", 53, trimmed.substring(6))
            low.startsWith("udp://") -> Triple("UDP", 53, trimmed.substring(6))
            else -> return null
        }

        val slashIdx = rest.indexOf('/')
        val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        val rawPath = if (slashIdx >= 0) rest.substring(slashIdx) else ""

        val host: String
        val port: Int
        if (authority.startsWith("[")) {
            val closeBr = authority.indexOf(']')
            if (closeBr <= 1) return null
            host = authority.substring(1, closeBr)
            val afterBr = authority.substring(closeBr + 1)
            port = if (afterBr.startsWith(":")) afterBr.substring(1).toIntOrNull()?.coerceIn(1, 65535) ?: defaultPort else defaultPort
        } else if (authority.count { it == ':' } == 1) {
            host = authority.substringBefore(':')
            port = authority.substringAfter(':').toIntOrNull()?.coerceIn(1, 65535) ?: defaultPort
        } else {
            host = authority
            port = defaultPort
        }
        if (host.isBlank()) return null

        var sniHost = if (!isIpLiteral(host)) host else ""
        var dohPath = "/dns-query"

        if (proto == "DoT") {
            val pathClean = rawPath.trim('/').substringBefore('/')
            if (pathClean.isNotEmpty() && pathClean.contains('.')) {
                sniHost = pathClean
            }
        } else if (proto == "DoH") {
            if (rawPath.isBlank() || rawPath == "/") {
                dohPath = "/dns-query"
            } else {
                // Support legacy https://ip/sni/dns-query syntax!
                val segs = rawPath.trimStart('/').split('/')
                if (isIpLiteral(host) && segs.size >= 2 && segs[0].contains('.') && !segs[0].equals("dns-query", true)) {
                    sniHost = segs[0]
                    dohPath = "/" + segs.drop(1).joinToString("/")
                } else {
                    dohPath = rawPath
                }
            }
        }

        return ParsedDnsAddress(
            protocol = proto,
            connectHost = host,
            port = port,
            sniHost = sniHost,
            dohPath = dohPath,
            displayUrl = trimmed
        )
    }

    private fun isValidIpv4(ip: String): Boolean {
        val parts = ip.trim().split(".")
        if (parts.size != 4) return false
        return parts.all { p -> val n = p.toIntOrNull(); n != null && n in 0..255 }
    }

    private fun isValidIpv6(ip: String): Boolean {
        val clean = ip.trim().removeSurrounding("[", "]")
        if (!clean.contains(":") || clean.count { it == ':' } < 2) return false
        if (!clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        return try { InetAddress.getByName(clean) is Inet6Address } catch (_: Throwable) { false }
    }

    private fun isIpLiteral(s: String): Boolean = isValidIpv4(s) || isValidIpv6(s)

    fun buildDnsWireQuery(domain: String, qtype: Int = 1): ByteArray {
        val out = ByteArrayOutputStream(64)
        val txId = SecureRandom().nextInt(65535)
        out.write((txId shr 8) and 0xFF)
        out.write(txId and 0xFF)
        out.write(byteArrayOf(0x01, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        for (label in domain.trim().trimEnd('.').split(".")) {
            val bytes = label.toByteArray(Charsets.US_ASCII)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }
        out.write(0x00)
        out.write((qtype shr 8) and 0xFF)
        out.write(qtype and 0xFF)
        out.write(0x00)
        out.write(0x01)
        return out.toByteArray()
    }

    fun parseFirstIpv4FromDnsWire(resp: ByteArray): String {
        if (resp.size < 12) return ""
        val rcode = resp[3].toInt() and 0x0F
        if (rcode != 0) return ""
        val qdCount = ((resp[4].toInt() and 0xFF) shl 8) or (resp[5].toInt() and 0xFF)
        val anCount = ((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)
        if (anCount <= 0) return ""

        var idx = 12
        fun skipName(pos: Int): Int {
            var p = pos
            while (p < resp.size) {
                val len = resp[p].toInt() and 0xFF
                if (len == 0) return p + 1
                if ((len and 0xC0) == 0xC0) return p + 2
                p += 1 + len
            }
            return resp.size
        }

        for (q in 0 until qdCount) {
            idx = skipName(idx) + 4
            if (idx >= resp.size) return ""
        }

        for (a in 0 until anCount) {
            idx = skipName(idx)
            if (idx + 10 > resp.size) break
            val rtype = ((resp[idx].toInt() and 0xFF) shl 8) or (resp[idx + 1].toInt() and 0xFF)
            val rdLen = ((resp[idx + 8].toInt() and 0xFF) shl 8) or (resp[idx + 9].toInt() and 0xFF)
            idx += 10
            if (idx + rdLen > resp.size) break
            if (rtype == 1 && rdLen == 4) {
                val ip = "${resp[idx].toInt() and 0xFF}.${resp[idx + 1].toInt() and 0xFF}.${resp[idx + 2].toInt() and 0xFF}.${resp[idx + 3].toInt() and 0xFF}"
                if (ip != "0.0.0.0" && !ip.startsWith("127.") && !CleanIpScannerEngine.isPoisonedIranIp(ip)) {
                    return ip
                }
            }
            idx += rdLen
        }
        return ""
    }

    /** Send a raw wire-format DNS query to ANY DoH / DoT / TCP / UDP endpoint and return raw wire-format response. */
    fun exchangeDnsWireBlocking(
        rawUrl: String,
        wireQuery: ByteArray,
        bootstrapIp: String = "",
        timeoutMs: Int = 2200
    ): ByteArray {
        val parsed = parseDnsAddress(rawUrl) ?: return ByteArray(0)
        val connectIp = when {
            isIpLiteral(parsed.connectHost) -> parsed.connectHost
            bootstrapIp.isNotBlank() && isIpLiteral(bootstrapIp) -> bootstrapIp
            else -> parsed.connectHost
        }

        return when (parsed.protocol) {
            "DoT" -> exchangeOverDot(connectIp, parsed.port, parsed.sniHost, wireQuery, timeoutMs)
            "TCP" -> exchangeOverTcp(connectIp, parsed.port, wireQuery, timeoutMs)
            "UDP" -> exchangeOverUdp(connectIp, parsed.port, wireQuery, timeoutMs)
            else -> exchangeOverDoh(parsed, connectIp, wireQuery, timeoutMs)
        }
    }

    private fun exchangeOverDot(host: String, port: Int, sni: String, query: ByteArray, timeoutMs: Int): ByteArray {
        var ssl: SSLSocket? = null
        try {
            val raw = CleanIpScannerEngine.createProtectedRawSocket()
            raw.tcpNoDelay = true
            raw.soTimeout = timeoutMs
            raw.connect(InetSocketAddress(InetAddress.getByName(host), port), timeoutMs)
            val sniTarget = sni.ifBlank { host }
            ssl = permissiveSslContext.socketFactory.createSocket(raw, sniTarget, port, true) as SSLSocket
            ssl.soTimeout = timeoutMs
            if (sni.isNotBlank() && !isIpLiteral(sni)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    try {
                        val params = ssl.sslParameters
                        params.serverNames = listOf(SNIHostName(sni))
                        ssl.sslParameters = params
                    } catch (_: Throwable) {
                    }
                }
                try {
                    ssl.javaClass.getMethod("setHostname", String::class.java).invoke(ssl, sni)
                } catch (_: Throwable) {
                }
            }
            ssl.startHandshake()
            val out = DataOutputStream(ssl.getOutputStream())
            out.writeShort(query.size)
            out.write(query)
            out.flush()
            val inp = DataInputStream(ssl.getInputStream())
            val respLen = inp.readUnsignedShort()
            if (respLen in 12..65535) {
                val resp = ByteArray(respLen)
                inp.readFully(resp)
                return resp
            }
        } catch (_: Throwable) {
        } finally {
            try { ssl?.close() } catch (_: Throwable) {}
        }
        return ByteArray(0)
    }

    private fun exchangeOverTcp(host: String, port: Int, query: ByteArray, timeoutMs: Int): ByteArray {
        var sock: Socket? = null
        try {
            sock = CleanIpScannerEngine.createProtectedRawSocket()
            sock.tcpNoDelay = true
            sock.soTimeout = timeoutMs
            sock.connect(InetSocketAddress(InetAddress.getByName(host), port), timeoutMs)
            val out = DataOutputStream(sock.getOutputStream())
            out.writeShort(query.size)
            out.write(query)
            out.flush()
            val inp = DataInputStream(sock.getInputStream())
            val respLen = inp.readUnsignedShort()
            if (respLen in 12..65535) {
                val resp = ByteArray(respLen)
                inp.readFully(resp)
                return resp
            }
        } catch (_: Throwable) {
        } finally {
            try { sock?.close() } catch (_: Throwable) {}
        }
        return ByteArray(0)
    }

    private fun exchangeOverUdp(host: String, port: Int, query: ByteArray, timeoutMs: Int): ByteArray {
        var ds: DatagramSocket? = null
        try {
            ds = DatagramSocket()
            try { com.alan.ripdpi.vpn.AlanVpnService.protectRawDatagram(ds) } catch (_: Throwable) {}
            ds.soTimeout = timeoutMs
            val addr = InetAddress.getByName(host)
            ds.send(DatagramPacket(query, query.size, addr, port))
            val buf = ByteArray(4096)
            val pkt = DatagramPacket(buf, buf.size)
            ds.receive(pkt)
            if (pkt.length >= 12) return buf.copyOf(pkt.length)
        } catch (_: Throwable) {
        } finally {
            try { ds?.close() } catch (_: Throwable) {}
        }
        return ByteArray(0)
    }

    private fun exchangeOverDoh(parsed: ParsedDnsAddress, connectIp: String, query: ByteArray, timeoutMs: Int): ByteArray {
        val hostHeader = parsed.sniHost.ifBlank { parsed.connectHost }
        val urlHost = if (isValidIpv6(hostHeader)) "[$hostHeader]" else hostHeader
        val portPart = if (parsed.port != 443) ":${parsed.port}" else ""
        val reqUrl = "https://$urlHost$portPart${parsed.dohPath}"

        val client = buildBootstrapClient(
            bootstrapIp = if (isIpLiteral(connectIp)) connectIp else "",
            timeoutMs = timeoutMs,
            permissiveTls = isIpLiteral(parsed.connectHost)
        )

        // Try RFC 8484 POST first (best compatibility with IP/legacy DoH), fallback to GET ?dns=
        try {
            val postReq = Request.Builder()
                .url(reqUrl)
                .header("Accept", "application/dns-message")
                .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                .post(query.toRequestBody("application/dns-message".toMediaType()))
                .build()
            client.newCall(postReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val b = resp.body?.bytes() ?: ByteArray(0)
                    if (b.size >= 12) return b
                }
            }
        } catch (_: Throwable) {
        }

        try {
            val b64Url = Base64.encodeToString(query, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val sep = if (reqUrl.contains("?")) "&" else "?"
            val getReq = Request.Builder()
                .url("$reqUrl${sep}dns=$b64Url")
                .header("Accept", "application/dns-message")
                .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                .get()
                .build()
            client.newCall(getReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val b = resp.body?.bytes() ?: ByteArray(0)
                    if (b.size >= 12) return b
                }
            }
        } catch (_: Throwable) {
        }
        return ByteArray(0)
    }

    private fun buildBootstrapClient(bootstrapIp: String, timeoutMs: Int, permissiveTls: Boolean = false): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout((timeoutMs + 700).toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .retryOnConnectionFailure(false)
            .socketFactory(object : SocketFactory() {
                override fun createSocket(): Socket = CleanIpScannerEngine.createProtectedRawSocket()
                override fun createSocket(h: String?, p: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), timeoutMs) }
                override fun createSocket(h: String?, p: Int, lh: InetAddress?, lp: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), timeoutMs) }
                override fun createSocket(h: InetAddress?, p: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), timeoutMs) }
                override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(a, p), timeoutMs) }
            })

        if (permissiveTls) {
            val tm = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            builder.sslSocketFactory(permissiveSslContext.socketFactory, tm)
            builder.hostnameVerifier { _, _ -> true }
        }

        if (bootstrapIp.isNotBlank() && isIpLiteral(bootstrapIp)) {
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return try {
                        listOf(InetAddress.getByAddress(hostname, InetAddress.getByName(bootstrapIp).address))
                    } catch (_: Throwable) {
                        InetAddress.getAllByName(hostname).toList()
                    }
                }
            })
        }
        return builder.build()
    }

    /** Multi-stage DNS Verification (Resolve + Poison/Leak Check + Mini Data-Flow Check) across DoH/DoT/TCP/UDP. */
    fun querySingleDohBlocking(
        endpoint: DohEndpointSpec,
        domain: String = "github.com",
        timeoutMs: Int = 2200
    ): DohProbeResult {
        val parsed = parseDnsAddress(endpoint.url)
        val proto = parsed?.protocol ?: detectProtocolTag(endpoint.url)
        val effectiveBootstrap = if (
            endpoint.url.contains("cloudflare", true) ||
            endpoint.url.contains("rethinkdns", true)
        ) {
            activeBootstrapIp.ifBlank { endpoint.bootstrapIp }
        } else {
            endpoint.bootstrapIp
        }

        val targetDomains = domain.split(",", ";", " ", "\n")
            .map { it.trim() }
            .filter { it.contains(".") }
            .ifEmpty { listOf("github.com") }
        val primaryDomain = targetDomains.first()

        val t0 = System.nanoTime()
        val wireResp = exchangeDnsWireBlocking(
            rawUrl = endpoint.url,
            wireQuery = buildDnsWireQuery(primaryDomain, 1),
            bootstrapIp = effectiveBootstrap,
            timeoutMs = timeoutMs
        )
        var resolvedIp = parseFirstIpv4FromDnsWire(wireResp)
        var ms = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)

        // Fallback JSON DoH if RFC8484 wire failed on a DoH endpoint
        if (resolvedIp.isEmpty() && proto == "DoH") {
            val t1 = System.nanoTime()
            try {
                val client = buildBootstrapClient(effectiveBootstrap, timeoutMs, isIpLiteral(parsed?.connectHost.orEmpty()))
                val sep = if (endpoint.url.contains("?")) "&" else "?"
                val req = Request.Builder()
                    .url("${endpoint.url}${sep}name=$primaryDomain&type=A")
                    .header("Accept", "application/dns-json")
                    .header("User-Agent", "Mozilla/5.0 Chrome/131.0.0.0")
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val j = JSONObject(resp.body?.string().orEmpty())
                        val ans = j.optJSONArray("Answer")
                        if (ans != null) {
                            for (i in 0 until ans.length()) {
                                val obj = ans.getJSONObject(i)
                                if (obj.optInt("type") == 1) {
                                    val ip = obj.optString("data", "").trim()
                                    if (isValidIpv4(ip) && !CleanIpScannerEngine.isPoisonedIranIp(ip) && ip != "0.0.0.0" && !ip.startsWith("127.")) {
                                        resolvedIp = ip
                                        ms = ((System.nanoTime() - t1) / 1_000_000L).toInt().coerceAtLeast(1)
                                        break
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        if (resolvedIp.isEmpty()) {
            return DohProbeResult(
                id = endpoint.id,
                name = endpoint.name,
                url = endpoint.url,
                bootstrapIp = effectiveBootstrap,
                category = endpoint.category.ifBlank { proto },
                latencyMs = -1,
                resolvedSampleIp = "",
                isHealthy = false,
                statusDetail = "$proto Timeout / Poisoned",
                protocol = proto,
                leakFree = false,
                flowOk = false
            )
        }

        // Stage 2: Canary Anti-Leak / Anti-Poison check on youtube.com
        val canaryDomain = if (primaryDomain.equals("youtube.com", true)) "x.com" else "youtube.com"
        val canaryResp = exchangeDnsWireBlocking(
            rawUrl = endpoint.url,
            wireQuery = buildDnsWireQuery(canaryDomain, 1),
            bootstrapIp = effectiveBootstrap,
            timeoutMs = minOf(timeoutMs, 1500)
        )
        val canaryIp = parseFirstIpv4FromDnsWire(canaryResp)
        val leakFree = canaryIp.isNotEmpty() && !CleanIpScannerEngine.isPoisonedIranIp(canaryIp)

        // Stage 3: Mini Flow Test (verify resolved IP actually accepts TCP:443 flow)
        var flowOk = false
        var flowSock: Socket? = null
        try {
            flowSock = CleanIpScannerEngine.createProtectedRawSocket()
            flowSock.tcpNoDelay = true
            flowSock.connect(InetSocketAddress(InetAddress.getByName(resolvedIp), 443), 1200)
            flowOk = true
        } catch (_: Throwable) {
        } finally {
            try { flowSock?.close() } catch (_: Throwable) {}
        }

        val badges = buildString {
            append(proto)
            if (leakFree) append(" • NoLeak✓") else append(" • Canary?")
            if (flowOk) append(" • Flow✓")
            append(" ($resolvedIp)")
        }

        return DohProbeResult(
            id = endpoint.id,
            name = endpoint.name,
            url = endpoint.url,
            bootstrapIp = effectiveBootstrap,
            category = endpoint.category.ifBlank { proto },
            latencyMs = ms,
            resolvedSampleIp = resolvedIp,
            isHealthy = true,
            statusDetail = badges,
            protocol = proto,
            leakFree = leakFree,
            flowOk = flowOk
        )
    }

    fun resolveDomainViaVerifiedDohBlocking(domain: String, timeoutMs: Int = 1500): String {
        val clean = domain.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return ""
        if (isValidIpv4(clean)) {
            return if (CleanIpScannerEngine.isPoisonedIranIp(clean)) "" else clean
        }
        resolvedCache[clean]?.let { if (!CleanIpScannerEngine.isPoisonedIranIp(it)) return it }

        val candidates = ArrayList<DohEndpointSpec>()
        val all = getAllConfiguredEndpoints()
        all.firstOrNull { it.url.equals(activeDohUrl, ignoreCase = true) }?.let { candidates.add(it) }
        for (v in getVerifiedResults().take(3)) {
            all.firstOrNull { it.url == v.url }?.let { if (it !in candidates) candidates.add(it) }
        }
        for (b in listOf("dot-adguard-ip", "rethink-sky", "cf-main", "quad9-main", "google-dns")) {
            BUILTIN_DOH_SERVERS.firstOrNull { it.id == b }?.let { if (it !in candidates) candidates.add(it) }
        }

        for (ep in candidates.take(4)) {
            val res = querySingleDohBlocking(ep, clean, timeoutMs)
            if (res.isHealthy && res.resolvedSampleIp.isNotEmpty()) {
                resolvedCache[clean] = res.resolvedSampleIp
                return res.resolvedSampleIp
            }
        }
        return ""
    }

    suspend fun runFullDohScan(
        testDomain: String = "github.com",
        stopSignal: AtomicBoolean = AtomicBoolean(false),
        logger: (String) -> Unit = {},
        onProgress: (percent: Int, tested: Int, total: Int, hits: List<DohProbeResult>, summary: String) -> Unit
    ): List<DohProbeResult> = withContext(Dispatchers.IO) {
        val endpoints = getAllConfiguredEndpoints()
        val total = endpoints.size.coerceAtLeast(1)
        val sem = Semaphore(12)
        val working = Collections.synchronizedList(ArrayList<DohProbeResult>())
        var doneCount = 0

        logger("[DNS-SCAN] Probing $total multi-protocol DNS endpoints (DoH/DoT/TCP/UDP, target=$testDomain)...")

        coroutineScope {
            endpoints.map { ep ->
                async(Dispatchers.IO) {
                    if (stopSignal.get()) return@async
                    sem.withPermit {
                        if (stopSignal.get()) return@withPermit
                        val res = querySingleDohBlocking(ep, testDomain, 2200)
                        synchronized(working) {
                            doneCount++
                            if (res.isHealthy) {
                                working.add(res)
                                logger("[DNS-OK] [${res.protocol}] ${res.name} -> ${res.latencyMs}ms | ${res.statusDetail}")
                            } else {
                                logger("[DNS-FAIL] [${res.protocol}] ${res.name} -> ${res.statusDetail}")
                            }
                            val sorted = working.sortedWith(
                                compareByDescending<DohProbeResult> { it.leakFree }
                                    .thenByDescending { it.flowOk }
                                    .thenBy { it.latencyMs }
                            )
                            val pct = ((doneCount * 100) / total).coerceIn(1, 99)
                            onProgress(
                                pct,
                                doneCount,
                                total,
                                sorted,
                                "بررسی $doneCount از $total سرور (DoH/DoT/TCP/UDP) • سالم: ${sorted.size}"
                            )
                        }
                    }
                }
            }.awaitAll()
        }

        val finalSorted = working.sortedWith(
            compareByDescending<DohProbeResult> { it.leakFree }
                .thenByDescending { it.flowOk }
                .thenBy { it.latencyMs }
        )
        synchronized(verifiedResults) {
            verifiedResults.clear()
            verifiedResults.addAll(finalSorted)
        }
        if (finalSorted.isNotEmpty()) {
            activeDohUrl = finalSorted.first().url
            if (finalSorted.first().bootstrapIp.isNotEmpty()) {
                activeBootstrapIp = finalSorted.first().bootstrapIp
            }
            logger("[DNS-LOCK] Best DNS locked: [${finalSorted.first().protocol}] ${finalSorted.first().name} (${finalSorted.first().latencyMs}ms)")
        }
        finalSorted
    }
}

/**
 * Lightweight local DNS forwarder (UDP + TCP on 127.0.0.1:<port>) that translates wire queries
 * to ANY upstream DoH / DoT (including IP+SNI & IPv6) / TCP / UDP server without ADB.
 */
class AlanLocalDnsForwarder(
    private val upstreamUrl: String,
    private val bootstrapIp: String = ""
) : AutoCloseable {

    private val running = AtomicBoolean(true)
    private val udpServer = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
    val listenPort: Int = udpServer.localPort
    private val tcpServer: ServerSocket? = try {
        ServerSocket(listenPort, 32, InetAddress.getByName("127.0.0.1"))
    } catch (_: Throwable) {
        null
    }

    init {
        Thread({
            val buf = ByteArray(4096)
            while (running.get()) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    udpServer.receive(pkt)
                    val query = buf.copyOf(pkt.length)
                    val srcAddr = pkt.address
                    val srcPort = pkt.port
                    Thread({
                        try {
                            val resp = AlanDohEngine.exchangeDnsWireBlocking(upstreamUrl, query, bootstrapIp, 2600)
                            if (resp.size >= 12) {
                                udpServer.send(DatagramPacket(resp, resp.size, srcAddr, srcPort))
                            }
                        } catch (_: Throwable) {
                        }
                    }, "AlanDnsFwd-U").apply { isDaemon = true; start() }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "AlanDnsFwd-UdpLoop").apply { isDaemon = true; start() }

        tcpServer?.let { srv ->
            Thread({
                while (running.get()) {
                    try {
                        val client = srv.accept()
                        Thread({
                            try {
                                client.soTimeout = 3000
                                val inp = DataInputStream(client.getInputStream())
                                val qLen = inp.readUnsignedShort()
                                if (qLen in 12..65535) {
                                    val query = ByteArray(qLen)
                                    inp.readFully(query)
                                    val resp = AlanDohEngine.exchangeDnsWireBlocking(upstreamUrl, query, bootstrapIp, 2600)
                                    if (resp.size >= 12) {
                                        val out = DataOutputStream(client.getOutputStream())
                                        out.writeShort(resp.size)
                                        out.write(resp)
                                        out.flush()
                                    }
                                }
                            } catch (_: Throwable) {
                            } finally {
                                try { client.close() } catch (_: Throwable) {}
                            }
                        }, "AlanDnsFwd-T").apply { isDaemon = true; start() }
                    } catch (_: Throwable) {
                        if (!running.get()) break
                    }
                }
            }, "AlanDnsFwd-TcpLoop").apply { isDaemon = true; start() }
        }
    }

    override fun close() {
        if (running.compareAndSet(false, true)) return
        running.set(false)
        try { udpServer.close() } catch (_: Throwable) {}
        try { tcpServer?.close() } catch (_: Throwable) {}
    }
}
