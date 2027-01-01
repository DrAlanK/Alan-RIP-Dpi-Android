package com.alan.ripdpi.core

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import com.alan.ripdpi.model.BypassVector
import com.alan.ripdpi.model.VectorCatalog
import com.alan.ripdpi.vpn.AlanVpnService
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ArrayBlockingQueue // ALAN_V290_P1:bounded_pool_import
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.random.Random

class FullDuplexMutatorBridge(
    val listenPort: Int = 20809,
    initialRemoteHost: String = "",
    initialRemotePort: Int = 443,
    initialVector: BypassVector = VectorCatalog.VECTOR_REGISTRY.first(),
    initialCustomStride: Int = 400,
    initialJitterBytes: Int = 20,
    initialRawPassthrough: Boolean = false,
    val socks5DynamicMode: Boolean = false,
    private val verboseSessionLogs: Boolean = false,
    initialMethodLocked: Boolean = false,
    initialAlternateHosts: List<String> = emptyList(),
    initialWarmPoolMode: String = "AUTO",
    initialFinalmaskEnabled: Boolean = false,
    initialFinalmaskJson: String = "",
    private val warmBudgetProvider: (() -> Int)? = null,
    private val protectSocket: ((Socket) -> Boolean)? = null,
    private val onLog: ((String) -> Unit)? = null,
    initialPreserveSingleTlsRecord: Boolean = false
) {

    companion object {
        private const val RX_SOCK_BUF = 512 * 1024
        private const val TX_ASYMMETRIC_BUF = 98304
        private const val TX_BULK_FASTPATH_BUF = 393216
        private const val TCP_MAXSEG_OPT = 2
        private const val TCP_MAXSEG_VALUE = 1220
        private const val STREAM_CHUNK_SIZE = 32768
        private const val UPLINK_SHIELD_WINDOW_BYTES = 16384
        private const val HANDSHAKE_READ_TIMEOUT_MS = 4500

        // Warm Socket Pool parameters (event-driven replenishment -> zero idle battery!)
        private const val WARM_POOL_BASE = 2
        private const val WARM_POOL_MAX = 4
        private const val WARM_SOCKET_MAX_AGE_MS = 45_000L
        private const val DEAD_PATH_COOLDOWN_MS = 12_000L

        private val dohResolutionCache = ConcurrentHashMap<String, List<InetAddress>>()
        private val bufferPool = ConcurrentLinkedQueue<ByteArray>()

        private fun borrowBuffer(): ByteArray = bufferPool.poll() ?: ByteArray(STREAM_CHUNK_SIZE)
        private fun recycleBuffer(b: ByteArray) {
            if (b.size == STREAM_CHUNK_SIZE && bufferPool.size < 24) {
                bufferPool.offer(b)
            }
        }

        fun clearDnsCache(): Int {
            val n = dohResolutionCache.size
            dohResolutionCache.clear()
            return n
        }

        fun trimGlobalCaches(): Int {
            var freed = 0
            while (bufferPool.size > 4) {
                if (bufferPool.poll() != null) freed++ else break
            }
            if (dohResolutionCache.size > 64) {
                freed += dohResolutionCache.size
                dohResolutionCache.clear()
            }
            return freed
        }

        private val dohSocketFactory = object : SocketFactory() {
            private val base = getDefault()
            override fun createSocket(): Socket = base.createSocket().also { s ->
                try { s.bind(InetSocketAddress(0)) } catch (_: Throwable) {}
                AlanVpnService.protectRawSocket(s)
            }
            override fun createSocket(h: String?, p: Int): Socket = createSocket().apply { connect(InetSocketAddress(h, p), 2200) }
            override fun createSocket(h: String?, p: Int, lh: InetAddress?, lp: Int): Socket = base.createSocket(h, p, lh, lp)
            override fun createSocket(h: InetAddress?, p: Int): Socket = createSocket().apply { connect(InetSocketAddress(h, p), 2200) }
            override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket = base.createSocket(a, p, la, lp)
        }

        private val dohClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .socketFactory(dohSocketFactory)
                .connectTimeout(1800, TimeUnit.MILLISECONDS)
                .readTimeout(1800, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }

        fun isPoisonedIp(ip: String): Boolean {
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
    }

    private data class RouteConfig(
        val remoteHost: String,
        val remotePort: Int,
        val vector: BypassVector,
        val customStride: Int,
        val jitterBytes: Int,
        val rawPassthrough: Boolean,
        val methodLocked: Boolean,
        val preserveSingleTlsRecord: Boolean = false
    ) {
        val routeSignature: String get() = "$remoteHost:$remotePort"
    }

    private data class WarmEntry(
        val socket: Socket,
        val address: InetAddress,
        val port: Int,
        val createdAtMs: Long,
        val tcpMs: Int,
        val routeSig: String
    )

    private data class RaceCandidate(
        val address: InetAddress,
        val port: Int,
        val vector: BypassVector,
        val tag: String
    ) {
        val pathKey: String get() = "${address.hostAddress}:$port:${vector.vectorId}"
    }

    private data class HandshakeWin(
        val socket: Socket,
        val pfd: ParcelFileDescriptor?,
        val candidate: RaceCandidate,
        val tcpMs: Int,
        val sentBytes: Int,
        val firstReply: ByteArray?,
        val firstReplyLen: Int,
        val trace: String
    )

    private val routeRef = AtomicReference(
        RouteConfig(
            remoteHost = initialRemoteHost.trim().removePrefix("[").removeSuffix("]"),
            remotePort = initialRemotePort,
            vector = initialVector,
            customStride = initialCustomStride,
            jitterBytes = initialJitterBytes,
            rawPassthrough = initialRawPassthrough || initialVector.family == "DIRECT",
            methodLocked = initialMethodLocked,
            preserveSingleTlsRecord = initialPreserveSingleTlsRecord
        )
    )
    private val alternateHosts = CopyOnWriteArrayList<String>(
        initialAlternateHosts.map { it.trim().removePrefix("[").removeSuffix("]") }.filter { it.isNotEmpty() }
    )
    private val cachedAddressesRef = AtomicReference<Pair<String, List<InetAddress>>?>(null)
    private val running = AtomicBoolean(false)
    private val sessionSeq = AtomicInteger(0)
    private var serverSocket: ServerSocket? = null

    // Warm Socket Pool + Fast Adaptive Death Detection state
    private val warmPool = ConcurrentLinkedQueue<WarmEntry>()
    private val warmReplenishing = AtomicBoolean(false)
    private val lastWarmReplenishMs = AtomicLong(0L)
    private val warmPoolModeRef = AtomicReference(initialWarmPoolMode.trim().uppercase().ifBlank { "AUTO" })
    private val finalmaskListRef = AtomicReference<List<FinalMaskFragmentEngine.FragCfg>>(
        parseFinalmaskSafe(initialFinalmaskEnabled, initialFinalmaskJson)
    )
    private val screenInteractive = AtomicBoolean(true)
    private val recentDemandsCount = AtomicInteger(0)
    private val demandWindowStartMs = AtomicLong(SystemClock.elapsedRealtime())
    private val needsRace = AtomicBoolean(true)
    private val emaRttMs = AtomicInteger(220)
    private val deadPathCooldowns = ConcurrentHashMap<String, Long>()
    private val liveSockets = ConcurrentHashMap<Socket, Long>()

    // ALAN_V290_P3:wire_error_tracker
    private val lastWireErrorRef = AtomicReference("")
    val lastWireError: String get() = lastWireErrorRef.get()
    fun clearLastWireError() {
        lastWireErrorRef.set("")
    }

    private fun classifyBridgeFailure(t: Throwable): String {
        val msg = (t.message ?: "").lowercase()
        return when {
            t is SocketTimeoutException || msg.contains("timed out") || msg.contains("timeout") -> "TIMEOUT"
            msg.contains("reset") || msg.contains("econnreset") || msg.contains("broken pipe") -> "RST"
            msg.contains("dpi_inject") -> "DPI_HTTP_INJECT" // ALAN_V301:classify_dpi_inject
            t is java.io.EOFException -> "EOF_RST"
            else -> t.javaClass.simpleName
        }
    }

    val txBytesTotal: AtomicLong = AtomicLong(0L)
    val rxBytesTotal: AtomicLong = AtomicLong(0L)

    // ALAN_V302:io_pool_256
    private val ioPool = ThreadPoolExecutor(
        8,
        256,
        15L,
        TimeUnit.SECONDS,
        SynchronousQueue(),
        ThreadFactory { r -> Thread(r, "AlanBridgeIO").apply { isDaemon = true } }
    ).apply {
        allowCoreThreadTimeOut(true)
        setRejectedExecutionHandler { r, exec ->
            if (!exec.isShutdown) {
                Thread(r, "AlanBridgeOverflow").apply { isDaemon = true; start() }
            }
        }
    }

    @Volatile
    var boundPort: Int = listenPort
        private set

    val totalTxBytes: Long get() = txBytesTotal.get()
    val totalRxBytes: Long get() = rxBytesTotal.get()
    val txBytes: Long get() = txBytesTotal.get()
    val rxBytes: Long get() = rxBytesTotal.get()
    val activeSessionCount: Int get() = (liveSockets.size / 2).coerceAtLeast(0)
    val activeSessions: Int get() = activeSessionCount
    val warmPoolSize: Int get() = warmPool.size
    val adaptiveRttMs: Int get() = emaRttMs.get()

    fun getCurrentVector(): BypassVector = routeRef.get().vector

    fun resetCounters() {
        txBytesTotal.set(0L)
        rxBytesTotal.set(0L)
    }

    fun setMethodLocked(locked: Boolean) {
        val cur = routeRef.get()
        routeRef.set(cur.copy(methodLocked = locked))
    }

    fun setAlternateEndpoints(hosts: List<String>) {
        alternateHosts.clear()
        hosts.map { it.trim().removePrefix("[").removeSuffix("]") }
            .filter { it.isNotEmpty() && !isPoisonedIp(it) }
            .distinct()
            .take(6)
            .forEach { alternateHosts.add(it) }
    }

    private fun computeAdaptiveConnectTimeoutMs(): Int {
        val rtt = emaRttMs.get().coerceIn(40, 1200)
        return (rtt * 4 + 450).coerceIn(1100, 3200)
    }

    private fun computeAdaptiveFirstByteTimeoutMs(): Int {
        val rtt = emaRttMs.get().coerceIn(40, 1200)
        return ((rtt * 3.5).toInt() + 350).coerceIn(950, 3000)
    }

    private fun recordRttSuccess(sampleMs: Int, pathKey: String) {
        val clean = sampleMs.coerceIn(15, 2500)
        val prev = emaRttMs.get()
        emaRttMs.set((prev * 3 + clean) / 4)
        deadPathCooldowns.remove(pathKey)
        lastWireErrorRef.set("") // ALAN_V290_P3:clear_err_on_ok
    }

    private fun markPathDead(pathKey: String, reason: String) {
        lastWireErrorRef.set(reason) // ALAN_V290_P3:record_wire_err
        deadPathCooldowns[pathKey] = SystemClock.elapsedRealtime() + DEAD_PATH_COOLDOWN_MS
        needsRace.set(true)
        if (verboseSessionLogs) {
            onLog?.invoke("[FastFail] Path dead ($reason): $pathKey -> cooldown ${DEAD_PATH_COOLDOWN_MS / 1000}s")
        }
    }

    private fun isPathInCooldown(pathKey: String): Boolean {
        val until = deadPathCooldowns[pathKey] ?: return false
        if (SystemClock.elapsedRealtime() >= until) {
            deadPathCooldowns.remove(pathKey)
            return false
        }
        return true
    }

    private fun parseFinalmaskSafe(enabled: Boolean, json: String): List<FinalMaskFragmentEngine.FragCfg> {
        if (!enabled) return emptyList()
        val effective = json.trim().ifBlank { FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED }
        return try {
            FinalMaskFragmentEngine.parseFinalmask(effective)
        } catch (t: Throwable) {
            onLog?.invoke("[Bridge] FinalMask config error: ${t.message}")
            emptyList()
        }
    }

    fun setFinalmask(enabled: Boolean, json: String) {
        val parsed = parseFinalmaskSafe(enabled, json)
        finalmaskListRef.set(parsed)
        onLog?.invoke(if (parsed.isNotEmpty()) "[Bridge] FinalMask enabled (${parsed.size} fragment layers)" else "[Bridge] FinalMask disabled")
    }

    fun setWarmPoolMode(mode: String) {
        val norm = mode.trim().uppercase().ifBlank { "AUTO" }
        warmPoolModeRef.set(norm)
        if (norm == "OFF") {
            drainWarmPool()
        } else if (running.get() && !socks5DynamicMode && screenInteractive.get()) {
            scheduleWarmPoolReplenish()
        }
    }

    fun setScreenInteractive(interactive: Boolean) {
        val prev = screenInteractive.getAndSet(interactive)
        if (!interactive) {
            // Biggest battery win: empty warm pool immediately when screen turns off!
            drainWarmPool()
        } else if (!prev && running.get() && !socks5DynamicMode && computeEffectiveWarmTarget() > 0) {
            scheduleWarmPoolReplenish()
        }
    }

    fun performCoalescedMaintenance(): Int {
        val cleaned = sweepDeadSockets()
        if (!screenInteractive.get() || computeEffectiveWarmTarget() <= 0) {
            drainWarmPool()
        }
        return cleaned
    }

    private fun recordConnectionDemand() {
        val now = SystemClock.elapsedRealtime()
        val winStart = demandWindowStartMs.get()
        if (now - winStart > 20_000L) {
            if (demandWindowStartMs.compareAndSet(winStart, now)) {
                recentDemandsCount.set(1)
                return
            }
        }
        recentDemandsCount.incrementAndGet()
    }

    private fun computeEffectiveWarmTarget(): Int {
        val mode = warmPoolModeRef.get()
        if (mode == "OFF") return 0
        if (!screenInteractive.get()) return 0

        val now = SystemClock.elapsedRealtime()
        val burst = if (now - demandWindowStartMs.get() <= 20_000L) recentDemandsCount.get() else 0
        val demandTarget = when {
            burst >= 8 -> WARM_POOL_MAX
            burst >= 4 -> 3
            else -> WARM_POOL_BASE
        }

        if (mode == "FAST") {
            return demandTarget.coerceIn(WARM_POOL_BASE, WARM_POOL_MAX)
        }

        // AUTO mode: respect real Android power/battery/network budget
        val budget = try { warmBudgetProvider?.invoke() ?: WARM_POOL_BASE } catch (_: Throwable) { WARM_POOL_BASE }
        if (budget <= 0) return 0
        return minOf(demandTarget, budget).coerceIn(0, WARM_POOL_MAX)
    }

    private fun drainWarmPool() {
        while (true) {
            val e = warmPool.poll() ?: break
            try { e.socket.close() } catch (_: Throwable) {}
        }
    }

    private fun scheduleWarmPoolReplenish() {
        if (!running.get() || socks5DynamicMode) return
        recordConnectionDemand()
        val cfg = routeRef.get()
        if (cfg.remoteHost.isBlank()) return
        val targetCap = computeEffectiveWarmTarget()
        if (targetCap <= 0) {
            drainWarmPool()
            return
        }
        if (warmPool.size >= targetCap) return
        val nowMs = SystemClock.elapsedRealtime()
        if (warmPool.isNotEmpty() && nowMs - lastWarmReplenishMs.get() < 2500L) return
        if (!warmReplenishing.compareAndSet(false, true)) return
        lastWarmReplenishMs.set(nowMs)

        ioPool.execute {
            try {
                val now = SystemClock.elapsedRealtime()
                // Evict stale warm sockets first
                val it = warmPool.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    if (e.routeSig != cfg.routeSignature || e.socket.isClosed || !e.socket.isConnected || (now - e.createdAtMs) > WARM_SOCKET_MAX_AGE_MS) {
                        it.remove()
                        try { e.socket.close() } catch (_: Throwable) {}
                    }
                }

                val liveCap = computeEffectiveWarmTarget()
                val needed = (liveCap - warmPool.size).coerceIn(0, liveCap)
                if (needed <= 0 || !running.get()) return@execute

                val addrs = resolveAllTargetAddresses(cfg.remoteHost)
                if (addrs.isEmpty()) return@execute

                val healthyAddrs = addrs.filter { !isPathInCooldown("${it.hostAddress}:${cfg.remotePort}:${cfg.vector.vectorId}") }
                    .ifEmpty { addrs }

                val latch = CountDownLatch(needed)
                for (i in 0 until needed) {
                    val targetAddr = healthyAddrs[i % healthyAddrs.size]
                    ioPool.execute {
                        try {
                            if (!running.get()) return@execute
                            val curCfg = routeRef.get()
                            if (curCfg.routeSignature != cfg.routeSignature) return@execute
                            val (sock, tcpMs) = openTunedRemoteSocket(targetAddr, cfg.remotePort, computeAdaptiveConnectTimeoutMs())
                            if (!running.get() || routeRef.get().routeSignature != cfg.routeSignature) {
                                try { sock.close() } catch (_: Throwable) {}
                                return@execute
                            }
                            warmPool.offer(
                                WarmEntry(
                                    socket = sock,
                                    address = targetAddr,
                                    port = cfg.remotePort,
                                    createdAtMs = SystemClock.elapsedRealtime(),
                                    tcpMs = tcpMs,
                                    routeSig = cfg.routeSignature
                                )
                            )
                        } catch (_: Throwable) {
                        } finally {
                            latch.countDown()
                        }
                    }
                }
                try { latch.await(3200L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
            } catch (_: Throwable) {
            } finally {
                warmReplenishing.set(false)
            }
        }
    }

    private fun borrowWarmSocket(routeSig: String): WarmEntry? {
        val now = SystemClock.elapsedRealtime()
        while (true) {
            val e = warmPool.poll() ?: return null
            if (e.routeSig == routeSig && !e.socket.isClosed && e.socket.isConnected && (now - e.createdAtMs) <= WARM_SOCKET_MAX_AGE_MS) {
                scheduleWarmPoolReplenish()
                return e
            }
            try { e.socket.close() } catch (_: Throwable) {}
        }
    }

    fun sweepDeadSockets(): Int {
        var cleaned = 0
        val it = liveSockets.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val s = entry.key
            if (s.isClosed || !s.isConnected) {
                try { s.close() } catch (_: Throwable) {}
                it.remove()
                cleaned++
            }
        }
        val now = SystemClock.elapsedRealtime()
        val wit = warmPool.iterator()
        while (wit.hasNext()) {
            val w = wit.next()
            if (w.socket.isClosed || !w.socket.isConnected || (now - w.createdAtMs) > WARM_SOCKET_MAX_AGE_MS) {
                try { w.socket.close() } catch (_: Throwable) {}
                wit.remove()
                cleaned++
            }
        }
        return cleaned
    }

    fun updateVector(
        vector: BypassVector,
        customStride: Int = 400,
        jitterBytes: Int = 20,
        rawPassthrough: Boolean = false,
        methodLocked: Boolean? = null
    ) {
        val cur = routeRef.get()
        routeRef.set(
            cur.copy(
                vector = vector,
                customStride = customStride,
                jitterBytes = jitterBytes,
                rawPassthrough = rawPassthrough || vector.family == "DIRECT",
                methodLocked = methodLocked ?: cur.methodLocked
            )
        )
    }

    fun updateRoute(
        remoteHost: String,
        remotePort: Int,
        vector: BypassVector,
        customStride: Int = 400,
        jitterBytes: Int = 20,
        rawPassthrough: Boolean = false,
        flushExistingPool: Boolean = false,
        methodLocked: Boolean? = null,
        preserveSingleTlsRecord: Boolean? = null
    ) {
        val cleanHost = remoteHost.trim().removePrefix("[").removeSuffix("]")
        val prev = routeRef.get()
        val hostChanged = prev.remoteHost != cleanHost || prev.remotePort != remotePort
        if (hostChanged) {
            cachedAddressesRef.set(null)
            drainWarmPool()
            deadPathCooldowns.clear()
            needsRace.set(true)
        }
        val effectivePass = rawPassthrough || vector.family == "DIRECT"
        routeRef.set(
            RouteConfig(
                remoteHost = cleanHost,
                remotePort = remotePort,
                vector = vector,
                customStride = customStride,
                jitterBytes = jitterBytes,
                rawPassthrough = effectivePass,
                methodLocked = methodLocked ?: prev.methodLocked,
                preserveSingleTlsRecord = preserveSingleTlsRecord ?: routeRef.get().preserveSingleTlsRecord
            )
        )
        if (flushExistingPool) {
            dropActiveConnections()
        }
        if (running.get() && !socks5DynamicMode && cleanHost.isNotBlank()) {
            scheduleWarmPoolReplenish()
        }
    }

    fun updateEndpoint(remoteHost: String, remotePort: Int, flushExisting: Boolean = true) {
        val cur = routeRef.get()
        updateRoute(remoteHost, remotePort, cur.vector, cur.customStride, cur.jitterBytes, cur.rawPassthrough, flushExisting, cur.methodLocked)
    }

    // ALAN_V290_P1:flush_warm_after_tun
    fun flushWarmPoolAfterTunUp() {
        drainWarmPool()
        needsRace.set(true)
        if (running.get() && !socks5DynamicMode && screenInteractive.get() && computeEffectiveWarmTarget() > 0) {
            scheduleWarmPoolReplenish()
        }
    }

    fun dropActiveConnections() {
        drainWarmPool()
        val snapshot = liveSockets.keys.toList()
        liveSockets.clear()
        for (s in snapshot) {
            try { s.shutdownInput() } catch (_: Throwable) {}
            try { s.shutdownOutput() } catch (_: Throwable) {}
            try { s.close() } catch (_: Throwable) {}
        }
        needsRace.set(true)
        if (running.get() && !socks5DynamicMode) {
            scheduleWarmPoolReplenish()
        }
    }

    fun start(): Int {
        if (!running.compareAndSet(false, true)) return boundPort
        AlanNativeSocket.ensureLoaded()
        val srv = ServerSocket()
        srv.reuseAddress = true
        try {
            srv.bind(InetSocketAddress("127.0.0.1", listenPort), 128)
        } catch (_: BindException) {
            onLog?.invoke("[Bridge] Port $listenPort busy (EADDRINUSE) -> auto-allocating ephemeral port")
            srv.bind(InetSocketAddress("127.0.0.1", 0), 128)
        }
        boundPort = srv.localPort
        serverSocket = srv
        needsRace.set(true)
        onLog?.invoke("[Bridge] Active 127.0.0.1:$boundPort (WarmPool=${warmPoolModeRef.get()}(cap=${computeEffectiveWarmTarget()}), Racing=ON, KernelAutoTune=ON)") // ALAN_V290_P1:autotune_log
        Thread({ acceptLoop(srv) }, "AlanBridgeAccept-$boundPort").apply { isDaemon = true; start() } // ALAN_V290_HOTFIX:dedicated_accept
        if (!socks5DynamicMode && routeRef.get().remoteHost.isNotBlank()) {
            scheduleWarmPoolReplenish()
        }
        return boundPort
    }

    fun stop() {
        running.set(false)
        Vec31Tls13Engine.unregisterBridgeTarget(boundPort) // ALAN_V300:unregister_on_stop
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        drainWarmPool()
        val snapshot = liveSockets.keys.toList()
        liveSockets.clear()
        for (s in snapshot) {
            try { s.shutdownInput() } catch (_: Throwable) {}
            try { s.shutdownOutput() } catch (_: Throwable) {}
            try { s.close() } catch (_: Throwable) {}
        }
        try { ioPool.shutdownNow() } catch (_: Throwable) {}
    }

    private fun acceptLoop(srv: ServerSocket) {
        while (running.get() && !srv.isClosed) {
            try {
                val clientSock = srv.accept()
                val sid = sessionSeq.incrementAndGet() % 10000
                ioPool.execute { handleSession(clientSock, sid) }
            } catch (_: Throwable) {
                if (!running.get()) break
            }
        }
    }

    private fun resolveAllTargetAddresses(host: String): List<InetAddress> {
        val clean = host.trim().removePrefix("[").removeSuffix("]")
        cachedAddressesRef.get()?.let { (h, addrs) ->
            if (h == clean && addrs.isNotEmpty()) return addrs
        }
        dohResolutionCache[clean]?.let { cached ->
            if (cached.isNotEmpty()) {
                cachedAddressesRef.set(clean to cached)
                return cached
            }
        }

        val collected = ArrayList<InetAddress>(4)
        val seenIp = HashSet<String>()

        fun addIfValid(addr: InetAddress) {
            val ipStr = addr.hostAddress.orEmpty()
            if (!isPoisonedIp(ipStr) && seenIp.add(ipStr)) {
                collected.add(addr)
            }
        }

        if (clean.all { it.isDigit() || it == '.' } || clean.contains(":")) {
            try { addIfValid(InetAddress.getByName(clean)) } catch (_: Throwable) {}
        } else {
            try {
                val all = InetAddress.getAllByName(clean)
                // Order: IPv4 first, then IPv6 (enables IPv4 vs IPv6 racing!)
                all.filterIsInstance<Inet4Address>().forEach { addIfValid(it) }
                all.filterIsInstance<Inet6Address>().forEach { addIfValid(it) }
            } catch (_: Throwable) {
            }

            if (collected.isEmpty()) {
                for (dohUrl in listOf(
                    "https://1.1.1.1/dns-query?name=$clean&type=A",
                    "https://8.8.8.8/resolve?name=$clean&type=A",
                    "https://9.9.9.9:5053/dns-query?name=$clean&type=A"
                )) {
                    try {
                        val req = Request.Builder().url(dohUrl).header("Accept", "application/dns-json").get().build()
                        dohClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                val ans = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Answer")
                                if (ans != null) {
                                    for (i in 0 until ans.length()) {
                                        val rec = ans.getJSONObject(i)
                                        if (rec.optInt("type") == 1 || rec.optInt("type") == 28) {
                                            val ipStr = rec.optString("data", "").trim()
                                            if (!isPoisonedIp(ipStr)) {
                                                try { addIfValid(InetAddress.getByName(ipStr)) } catch (_: Throwable) {}
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (collected.isNotEmpty()) break
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        // Append alternate edge endpoints (e.g. cached Clean IPs) for multi-path racing
        for (alt in alternateHosts) {
            if (collected.size >= 4) break
            if (alt.equals(clean, ignoreCase = true)) continue
            if (alt.all { it.isDigit() || it == '.' } || alt.contains(":")) {
                try { addIfValid(InetAddress.getByName(alt)) } catch (_: Throwable) {}
            }
        }

        if (collected.isEmpty()) {
            try { collected.add(InetAddress.getByName(clean)) } catch (_: Throwable) {}
        }

        if (collected.isNotEmpty()) {
            dohResolutionCache[clean] = collected
            cachedAddressesRef.set(clean to collected)
        }
        return collected
    }

    private fun openTunedRemoteSocket(addr: InetAddress, port: Int, connectTimeoutMs: Int): Pair<Socket, Int> {
        val sock = Socket()
        try {
            if (addr is Inet4Address) {
                try { sock.bind(InetSocketAddress(0)) } catch (_: Throwable) {}
            }
            try { protectSocket?.invoke(sock) } catch (_: Throwable) {}
            AlanVpnService.protectRawSocket(sock)
            sock.tcpNoDelay = true // ALAN_V290_P1:unlock_kernel_autotune_remote
            sock.keepAlive = true
            // Keep SO_RCVBUF/SO_SNDBUF untouched so Linux/Android TCP Dynamic Right-Sizing stays active

            val t0 = System.nanoTime()
            sock.connect(InetSocketAddress(addr, port), connectTimeoutMs)
            val tcpMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            AlanVpnService.protectRawSocket(sock)
            return sock to tcpMs
        } catch (t: Throwable) {
            try { sock.close() } catch (_: Throwable) {}
            throw t
        }
    }

    // ALAN_V290_P1:lazy_native_fd_no_buf_lock
    private fun vectorRequiresNativeFd(vec: BypassVector): Boolean {
        if (vec.family == "DIRECT") return false
        if (vec.urgentMode != "none" || vec.secondUrgentDelta > 0 || vec.uplinkOobShield) return true
        return vec.hybridMode in setOf("phantom_seam_oob", "sni_microcell_pincer", "fastpath_nic_offload_bypass")
    }

    private fun attachNativeOptions(sock: Socket, rawPassthrough: Boolean, vec: BypassVector = routeRef.get().vector): ParcelFileDescriptor? {
        if (rawPassthrough || !vectorRequiresNativeFd(vec)) return null
        val pfd = try { ParcelFileDescriptor.fromSocket(sock) } catch (_: Throwable) { null }
        if (pfd != null) {
            // Pass 0 for sendBufSize so SO_SNDBUF is NOT locked (preserves Linux TCP Auto-Tuning)
            AlanNativeSocket.tuneTcpSocket(pfd.fd, 0)
        }
        return pfd
    }

    private fun buildRaceCandidates(
        host: String,
        port: Int,
        cfg: RouteConfig,
        excludePathKey: String? = null
    ): List<RaceCandidate> {
        val addrs = resolveAllTargetAddresses(host)
        if (addrs.isEmpty()) return emptyList()

        val result = ArrayList<RaceCandidate>(3)
        val seenKeys = HashSet<String>()

        fun tryAdd(addr: InetAddress, vec: BypassVector, tag: String) {
            val cand = RaceCandidate(addr, port, vec, tag)
            if (cand.pathKey != excludePathKey && seenKeys.add(cand.pathKey)) {
                result.add(cand)
            }
        }

        // Prefer non-cooldown addresses first
        val orderedAddrs = addrs.sortedBy { if (isPathInCooldown("${it.hostAddress}:$port:${cfg.vector.vectorId}")) 1 else 0 }
        val primaryAddr = orderedAddrs.first()

        // Path 1: Primary IP + Active Vector
        tryAdd(primaryAddr, cfg.vector, if (primaryAddr is Inet6Address) "IPv6" else "IPv4-Main")

        // Path 2: Alternate IP (prefers IPv6 vs IPv4 diversity, or 2nd edge/clean IP) + Active Vector
        val ipv6Alt = orderedAddrs.firstOrNull { it is Inet6Address && it != primaryAddr }
        val ipv4Alt = orderedAddrs.firstOrNull { it is Inet4Address && it != primaryAddr }
        val secondAddr = ipv6Alt ?: ipv4Alt
        if (secondAddr != null) {
            tryAdd(secondAddr, cfg.vector, if (secondAddr is Inet6Address) "IPv6-Race" else "AltIP-Race")
        }

        // Path 3: Distinct Bypass Vector ONLY when method is NOT locked by user!
        if (!cfg.methodLocked && !cfg.rawPassthrough && result.size < 3) {
            val altVecId = when (cfg.vector.vectorId) { // ALAN_V290_P2:alt_vec_race
                "VEC-30" -> "VEC-29"
                "VEC-29" -> "VEC-27"
                "VEC-27" -> "VEC-30"
                "VEC-28" -> "VEC-30"
                else -> "VEC-30"
            }
            val altVec = VectorCatalog.findVector(altVecId)
            val thirdAddr = orderedAddrs.getOrNull(2) ?: secondAddr ?: primaryAddr
            tryAdd(thirdAddr, altVec, "VecRace-${altVec.vectorId}")
        } else if (result.size < 3 && orderedAddrs.size >= 3) {
            // Method is strictly locked: race a 3rd distinct IP using the EXACT locked vector
            tryAdd(orderedAddrs[2], cfg.vector, "AltIP2-Locked")
        }

        if (result.isEmpty()) {
            result.add(RaceCandidate(primaryAddr, port, cfg.vector, "Fallback"))
        }
        return result.take(3)
    }

    /**
     * Races 2–3 distinct paths concurrently for TLS ClientHello + immediate first-byte ServerHello verification.
     * The first path to survive DPI (non-RST, non-EOF, real server reply) wins; all others are closed immediately!
     */
    private fun raceTlsHandshake(
        candidates: List<RaceCandidate>,
        firstData: ByteArray,
        cfg: RouteConfig
    ): HandshakeWin? {
        if (candidates.isEmpty()) return null
        val winnerRef = AtomicReference<HandshakeWin?>(null)
        val raceSockets = java.util.Collections.synchronizedList(ArrayList<Socket>(candidates.size))
        val doneLatch = CountDownLatch(1)
        val remaining = AtomicInteger(candidates.size)
        val connectTimeout = computeAdaptiveConnectTimeoutMs()
        val firstByteTimeout = computeAdaptiveFirstByteTimeoutMs()

        for (cand in candidates) {
            ioPool.execute {
                var sock: Socket? = null
                var pfd: ParcelFileDescriptor? = null
                var won = false
                try {
                    if (!running.get() || winnerRef.get() != null) return@execute
                    val (opened, tcpMs) = openTunedRemoteSocket(cand.address, cand.port, connectTimeout)
                    sock = opened
                    raceSockets.add(opened)
                    if (!running.get() || winnerRef.get() != null) return@execute

                    pfd = attachNativeOptions(opened, cfg.rawPassthrough, cand.vector) // ALAN_V290_P1:race_vec_fd
                    val remoteOut = opened.getOutputStream()
                    val (sent, trace) = TlsByteMutator.transmitClientHello(
                        sock = opened,
                        out = remoteOut,
                        nativeFd = pfd?.fd ?: -1,
                        chRecord = firstData,
                        vector = cand.vector,
                        customStride = cfg.customStride,
                        jitterBytes = cfg.jitterBytes,
                        preserveSingleTlsRecord = cfg.preserveSingleTlsRecord
                    )

                    // Fast Death Detection: wait only adaptive RTT-based window for ServerHello (catches DPI RST/blackhole instantly!)
                    opened.soTimeout = firstByteTimeout
                    val replyBuf = ByteArray(16384)
                    val rLen = opened.getInputStream().read(replyBuf)
                    if (rLen <= 0) {
                        markPathDead(cand.pathKey, "EOF_HANDSHAKE")
                        return@execute
                    }
                    // ALAN_V290_P2:reject_tls_alert_on_race
                    val firstRecType = replyBuf[0].toInt() and 0xFF // ALAN_V301:reject_http_inject_race
                    if (firstRecType == 0x15) {
                        val alertLevel = if (rLen >= 6) (replyBuf[5].toInt() and 0xFF) else -1
                        val alertDesc = if (rLen >= 7) (replyBuf[6].toInt() and 0xFF) else -1
                        onLog?.invoke("[TLS-Alert] ${cand.vector.vectorId} rejected by server (level=$alertLevel, desc=$alertDesc) @ ${cand.address.hostAddress}")
                        markPathDead(cand.pathKey, "TLS_ALERT_$alertDesc")
                        return@execute
                    }
                    if (firstRecType != 0x16 && firstRecType != 0x14) {
                        markPathDead(cand.pathKey, "DPI_INJECT_0x${firstRecType.toString(16)}")
                        return@execute
                    }
                    opened.soTimeout = 0
                    val replyCopy = replyBuf.copyOf(rLen)
                    val win = HandshakeWin(
                        socket = opened,
                        pfd = pfd,
                        candidate = cand,
                        tcpMs = tcpMs,
                        sentBytes = sent,
                        firstReply = replyCopy,
                        firstReplyLen = rLen,
                        trace = "${cand.tag}|$trace"
                    )
                    if (winnerRef.compareAndSet(null, win)) {
                        won = true
                        recordRttSuccess(tcpMs, cand.pathKey)
                        needsRace.set(false)
                        synchronized(raceSockets) {
                            for (loser in raceSockets) {
                                if (loser !== opened) {
                                    try { loser.close() } catch (_: Throwable) {}
                                }
                            }
                        }
                        doneLatch.countDown()
                    }
                } catch (t: Throwable) { // ALAN_V290_P3:classify_race_tls_err
                    markPathDead(cand.pathKey, classifyBridgeFailure(t))
                } finally {
                    if (!won) {
                        try { pfd?.close() } catch (_: Throwable) {}
                        try { sock?.close() } catch (_: Throwable) {}
                    }
                    if (remaining.decrementAndGet() == 0) {
                        doneLatch.countDown()
                    }
                }
            }
        }

        try {
            doneLatch.await((connectTimeout + firstByteTimeout + 400).toLong(), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        // ALAN_V290_P1:eager_close_race_losers
        val wonSock = winnerRef.get()?.socket
        synchronized(raceSockets) {
            for (s in raceSockets) {
                if (s !== wonSock) {
                    try { s.close() } catch (_: Throwable) {}
                }
            }
            raceSockets.clear()
        }
        return winnerRef.get()
    }

    /**
     * Fast TCP-only race for non-TLS / raw passthrough streams when warm pool is empty or after RST.
     */
    private fun raceTcpConnect(candidates: List<RaceCandidate>): Triple<Socket, RaceCandidate, Int>? {
        if (candidates.isEmpty()) return null
        val winnerRef = AtomicReference<Triple<Socket, RaceCandidate, Int>?>(null)
        val doneLatch = CountDownLatch(1)
        val remaining = AtomicInteger(candidates.size)
        val connectTimeout = computeAdaptiveConnectTimeoutMs()

        for (cand in candidates) {
            ioPool.execute {
                var sock: Socket? = null
                var won = false
                try {
                    if (!running.get() || winnerRef.get() != null) return@execute
                    val (opened, tcpMs) = openTunedRemoteSocket(cand.address, cand.port, connectTimeout)
                    sock = opened
                    if (winnerRef.compareAndSet(null, Triple(opened, cand, tcpMs))) {
                        won = true
                        recordRttSuccess(tcpMs, cand.pathKey)
                        needsRace.set(false)
                        doneLatch.countDown()
                    }
                } catch (t: Throwable) { // ALAN_V290_P3:classify_race_tcp_err
                    markPathDead(cand.pathKey, classifyBridgeFailure(t))
                } finally {
                    if (!won) {
                        try { sock?.close() } catch (_: Throwable) {}
                    }
                    if (remaining.decrementAndGet() == 0) {
                        doneLatch.countDown()
                    }
                }
            }
        }

        try {
            doneLatch.await((connectTimeout + 300).toLong(), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        }
        return winnerRef.get()
    }

    private fun readExactInitialFlight(sock: Socket, timeoutMs: Int = HANDSHAKE_READ_TIMEOUT_MS): ByteArray {
        sock.soTimeout = timeoutMs
        val ins = sock.getInputStream()
        val hdr = ByteArray(5)
        var hdrRead = 0
        while (hdrRead < 5) {
            val n = ins.read(hdr, hdrRead, 5 - hdrRead)
            if (n <= 0) return if (hdrRead > 0) hdr.copyOf(hdrRead) else ByteArray(0)
            hdrRead += n
        }

        val recLen = ((hdr[3].toInt() and 0xFF) shl 8) or (hdr[4].toInt() and 0xFF)
        if ((hdr[0].toInt() and 0xFF) != 0x16 || recLen <= 0 || recLen > 16384) {
            val out = ByteArrayOutputStream(1024)
            out.write(hdr)
            sock.soTimeout = 45
            val tmp = ByteArray(16384)
            try {
                val extra = ins.read(tmp)
                if (extra > 0) out.write(tmp, 0, extra)
            } catch (_: SocketTimeoutException) {
            } catch (_: Throwable) {
            }
            return out.toByteArray()
        }

        val full = ByteArray(5 + recLen)
        System.arraycopy(hdr, 0, full, 0, 5)
        var bodyRead = 0
        while (bodyRead < recLen) {
            val n = ins.read(full, 5 + bodyRead, minOf(16384, recLen - bodyRead))
            if (n <= 0) break
            bodyRead += n
        }
        return if (bodyRead == recLen) full else full.copyOf(5 + bodyRead)
    }

    private fun negotiateSocks5Target(clientSock: Socket): Pair<String, Int>? {
        return try {
            clientSock.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
            val ins = clientSock.getInputStream()
            val out = clientSock.getOutputStream()

            val ver = ins.read()
            if (ver != 0x05) return null
            val nMethods = ins.read()
            if (nMethods <= 0) return null
            val methods = ByteArray(nMethods)
            var rm = 0
            while (rm < nMethods) {
                val n = ins.read(methods, rm, nMethods - rm)
                if (n <= 0) return null
                rm += n
            }
            out.write(byteArrayOf(0x05, 0x00))
            out.flush()

            val hdr = ByteArray(4)
            var rh = 0
            while (rh < 4) {
                val n = ins.read(hdr, rh, 4 - rh)
                if (n <= 0) return null
                rh += n
            }
            if ((hdr[0].toInt() and 0xFF) != 0x05) return null

            val atyp = hdr[3].toInt() and 0xFF
            val targetHost = when (atyp) {
                0x01 -> {
                    val ip4 = ByteArray(4)
                    var i = 0
                    while (i < 4) {
                        val n = ins.read(ip4, i, 4 - i)
                        if (n <= 0) return null
                        i += n
                    }
                    InetAddress.getByAddress(ip4).hostAddress ?: return null
                }
                0x03 -> {
                    val len = ins.read()
                    if (len <= 0) return null
                    val dom = ByteArray(len)
                    var i = 0
                    while (i < len) {
                        val n = ins.read(dom, i, len - i)
                        if (n <= 0) return null
                        i += n
                    }
                    String(dom, Charsets.UTF_8).trim()
                }
                0x04 -> {
                    val ip6 = ByteArray(16)
                    var i = 0
                    while (i < 16) {
                        val n = ins.read(ip6, i, 16 - i)
                        if (n <= 0) return null
                        i += n
                    }
                    InetAddress.getByAddress(ip6).hostAddress ?: return null
                }
                else -> return null
            }

            val pHi = ins.read()
            val pLo = ins.read()
            if (pHi < 0 || pLo < 0) return null
            val targetPort = ((pHi and 0xFF) shl 8) or (pLo and 0xFF)
            targetHost to targetPort
        } catch (_: Throwable) {
            null
        }
    }

    private fun transmitUplinkStream(
        remoteSock: Socket,
        remoteOut: OutputStream,
        dataArr: ByteArray,
        dataLen: Int,
        vec: BypassVector,
        flightNum: Int,
        sessionTxBytes: Long,
        stride: Int,
        jitter: Int,
        fastpathUnlocked: Boolean
    ): Boolean {
        if (dataLen <= 0) return fastpathUnlocked

        // ALAN_V290_P2:clean_passthrough_v30_v29
        // VEC-30 & VEC-29: zero chunking, zero sleep, full Linux/Android TCP Auto-Tuning on Flight 2+
        if (vec.hybridMode == "hs_header_tear_v1" || vec.hybridMode == "header_straddle_v1") {
            remoteOut.write(dataArr, 0, dataLen)
            txBytesTotal.addAndGet(dataLen.toLong())
            return true
        }

        if ((vec.hybridMode == "regional_pmtu_1180" || vec.hybridMode == "anti_16kb_flow_stall") && sessionTxBytes <= 65536L) {
            val maxCap = if (vec.hybridMode == "regional_pmtu_1180") 1140 else 880
            if (dataLen > maxCap) {
                var pos = 0
                var cIdx = 0
                while (pos < dataLen) {
                    val jit = Random.nextInt(-40, 21)
                    val step = (maxCap + jit).coerceIn(360, maxCap).coerceAtMost(dataLen - pos)
                    remoteOut.write(dataArr, pos, step)
                    pos += step
                    cIdx++
                    if (pos < dataLen && cIdx % 4 == 0) {
                        try { Thread.sleep(0L, 400_000) } catch (_: Throwable) {}
                    }
                }
            } else {
                remoteOut.write(dataArr, 0, dataLen)
            }
            txBytesTotal.addAndGet(dataLen.toLong())
            return fastpathUnlocked
        }

        if (vec.hybridMode == "fastpath_nic_offload_bypass") {
            var unlocked = fastpathUnlocked
            if (!unlocked && (sessionTxBytes >= 16384L || flightNum >= 4)) { // ALAN_V290_P1:no_manual_fastpath_buf
                unlocked = true
            }
            if (unlocked) {
                remoteOut.write(dataArr, 0, dataLen)
                txBytesTotal.addAndGet(dataLen.toLong())
                return true
            }
        }

        if (vec.hybridMode == "cwnd_token_bucket" && sessionTxBytes <= 49152L && dataLen > 900) {
            var pos = 0
            var segCnt = 0
            while (pos < dataLen) {
                val step = Random.nextInt(880, 1121).coerceAtMost(dataLen - pos)
                remoteOut.write(dataArr, pos, step)
                pos += step
                segCnt++
                if (pos < dataLen && segCnt % 3 == 0) {
                    try { Thread.sleep(0L, 500_000) } catch (_: Throwable) {}
                }
            }
            txBytesTotal.addAndGet(dataLen.toLong())
            return fastpathUnlocked
        }

        val clamp = vec.uplinkMssClamp
        if (flightNum in 2..5 && dataLen > 360 && sessionTxBytes <= 32768L && clamp > 0) {
            val baseStep = minOf(clamp, maxOf(280, stride * 2))
            var pos = 0
            var segIdx = 0
            while (pos < dataLen) {
                val jb = minOf(40, jitter)
                val jit = if (jb > 0) Random.nextInt(-jb, jb + 1) else 0
                val step = (baseStep + jit).coerceIn(200, 1280).coerceAtMost(dataLen - pos)
                remoteOut.write(dataArr, pos, step)
                pos += step
                segIdx++
                if (pos < dataLen && segIdx % 3 == 0) {
                    try { Thread.sleep(0L, 600_000) } catch (_: Throwable) {}
                }
            }
            txBytesTotal.addAndGet(dataLen.toLong())
            return fastpathUnlocked
        }

        if (dataLen > 1420 && clamp > 0 && sessionTxBytes <= 65536L) {
            val maxSeg = clamp.coerceIn(512, 1380)
            var pos = 0
            while (pos < dataLen) {
                val step = (maxSeg + Random.nextInt(-28, 29)).coerceIn(420, 1380).coerceAtMost(dataLen - pos)
                remoteOut.write(dataArr, pos, step)
                pos += step
            }
            txBytesTotal.addAndGet(dataLen.toLong())
            return fastpathUnlocked
        }

        remoteOut.write(dataArr, 0, dataLen)
        txBytesTotal.addAndGet(dataLen.toLong())
        return fastpathUnlocked
    }

    private fun handleSession(clientSock: Socket, sid: Int) {
        val cfg = routeRef.get()
        if (cfg.remoteHost.isBlank() && !socks5DynamicMode) {
            try { clientSock.close() } catch (_: Throwable) {}
            return
        }

        val nowMs = System.currentTimeMillis()
        liveSockets[clientSock] = nowMs

        var remoteSock: Socket? = null
        var clientPfd: ParcelFileDescriptor? = null
        var remotePfd: ParcelFileDescriptor? = null

        try {
            clientSock.tcpNoDelay = true // ALAN_V290_P1:unlock_kernel_autotune_client
            clientSock.keepAlive = true

            val (rawEffectiveHost, effectivePort) = if (socks5DynamicMode) {
                negotiateSocks5Target(clientSock) ?: return
            } else {
                cfg.remoteHost to cfg.remotePort
            }
            val effectiveHost = if (
                socks5DynamicMode &&
                rawEffectiveHost.isNotBlank() &&
                !rawEffectiveHost.contains(":") &&
                !rawEffectiveHost.all { it.isDigit() || it == '.' }
            ) {
                AlanDohEngine.resolveDomainViaVerifiedDohBlocking(rawEffectiveHost, 1500).ifBlank { rawEffectiveHost }
            } else {
                rawEffectiveHost
            }

            if (socks5DynamicMode) {
                val cOut = clientSock.getOutputStream()
                cOut.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                cOut.flush()
            }

            // ALAN_V300:vec31_session_dispatch
            val vec31Target = if (!socks5DynamicMode) Vec31Tls13Engine.getBridgeTarget(boundPort) else null
            if (vec31Target != null) {
                handleVec31TlsSession(clientSock, sid, cfg, effectiveHost, effectivePort, vec31Target)
                return
            }

            var activeVec = cfg.vector
            var sessionTxBytes = 0L
            var pendingServerReply: ByteArray? = null
            var pendingServerReplyLen = 0
            var activePathKey = "$effectiveHost:$effectivePort:${activeVec.vectorId}"

            val activeFmMasks = finalmaskListRef.get()
            if (activeFmMasks.isNotEmpty()) {
                val rawUp = CleanIpScannerEngine.createProtectedRawSocket()
                rawUp.tcpNoDelay = true
                rawUp.keepAlive = true
                rawUp.connect(InetSocketAddress(effectiveHost, effectivePort), 10_000)
                remoteSock = rawUp
                liveSockets[rawUp] = System.currentTimeMillis()
                if (verboseSessionLogs || sid <= 3) {
                    onLog?.invoke("[S#%04d] FINALMASK %s:%d | layers=%d".format(sid, effectiveHost, effectivePort, activeFmMasks.size))
                }

                val downThread = Thread({
                    try {
                        val dBuf = ByteArray(32 * 1024)
                        val rIn = rawUp.getInputStream()
                        val cOut = clientSock.getOutputStream()
                        while (true) {
                            val n = rIn.read(dBuf)
                            if (n <= 0) break
                            cOut.write(dBuf, 0, n)
                            rxBytesTotal.addAndGet(n.toLong())
                            if (rIn.available() == 0) cOut.flush()
                        }
                    } catch (_: Throwable) {
                    } finally {
                        try { clientSock.shutdownOutput() } catch (_: Throwable) {}
                    }
                }, "AlanFM-Down-$sid").apply {
                    isDaemon = true
                    start()
                }

                val maskedOut = FinalMaskFragmentEngine.chainOutputStreams(activeFmMasks, rawUp.getOutputStream())
                val br = java.io.BufferedInputStream(clientSock.getInputStream(), 64 * 1024)
                val hdr = ByteArray(5)
                var hRead = 0
                while (hRead < 5) {
                    val r = br.read(hdr, hRead, 5 - hRead)
                    if (r < 0) break
                    hRead += r
                }
                if (hRead == 5 && (hdr[0].toInt() and 0xFF) == 22) {
                    val bodyLen = ((hdr[3].toInt() and 0xFF) shl 8) or (hdr[4].toInt() and 0xFF)
                    if (bodyLen in 1..65535) {
                        val rec = ByteArray(5 + bodyLen)
                        System.arraycopy(hdr, 0, rec, 0, 5)
                        var pos = 0
                        while (pos < bodyLen) {
                            val r = br.read(rec, 5 + pos, bodyLen - pos)
                            if (r < 0) break
                            pos += r
                        }
                        if (pos > 0) {
                            maskedOut.write(rec, 0, 5 + pos)
                            maskedOut.flush()
                            txBytesTotal.addAndGet((5 + pos).toLong())
                        }
                    } else {
                        maskedOut.write(hdr)
                        maskedOut.flush()
                        txBytesTotal.addAndGet(5L)
                    }
                } else if (hRead > 0) {
                    maskedOut.write(hdr, 0, hRead)
                    maskedOut.flush()
                    txBytesTotal.addAndGet(hRead.toLong())
                }

                val uBuf = ByteArray(32 * 1024)
                while (true) {
                    val n = br.read(uBuf)
                    if (n <= 0) break
                    maskedOut.write(uBuf, 0, n)
                    maskedOut.flush()
                    txBytesTotal.addAndGet(n.toLong())
                }
                try { rawUp.shutdownOutput() } catch (_: Throwable) {}
                try { downThread.join(2000) } catch (_: Throwable) {}
                return
            }

            if (!cfg.rawPassthrough) {
                // Read ClientHello / initial flight BEFORE selecting or racing remote socket
                // so a DPI RST or blackhole can be transparently retried on alternate paths!
                val firstData = readExactInitialFlight(clientSock, timeoutMs = HANDSHAKE_READ_TIMEOUT_MS)
                if (firstData.isEmpty()) return

                val isTlsHello = firstData.size >= 44 &&
                    (firstData[0].toInt() and 0xFF) == 0x16 &&
                    (firstData[5].toInt() and 0xFF) == 0x01

                val isHttpReq = firstData.size >= 5 && (
                    startsWithAscii(firstData, "GET ") ||
                        startsWithAscii(firstData, "POST ") ||
                        startsWithAscii(firstData, "HEAD ") ||
                        startsWithAscii(firstData, "PUT ") ||
                        startsWithAscii(firstData, "OPTIONS ") ||
                        startsWithAscii(firstData, "DELETE ")
                    )

                if (isTlsHello) {
                    val shouldRaceImmediately = needsRace.get() || sid <= 2
                    var handshakeDone = false

                    // Fast Path 1: Borrow Zero-Latency Warm Socket when route is healthy
                    if (!shouldRaceImmediately && !socks5DynamicMode) {
                        val warm = borrowWarmSocket(cfg.routeSignature)
                        if (warm != null) {
                            val wSock = warm.socket
                            val wPathKey = "${warm.address.hostAddress}:${warm.port}:${cfg.vector.vectorId}"
                            var wPfd: ParcelFileDescriptor? = null
                            try {
                                wPfd = attachNativeOptions(wSock, false)
                                val (sent, trace) = TlsByteMutator.transmitClientHello(
                                    sock = wSock,
                                    out = wSock.getOutputStream(),
                                    nativeFd = wPfd?.fd ?: -1,
                                    chRecord = firstData,
                                    vector = cfg.vector,
                                    customStride = cfg.customStride,
                                    jitterBytes = cfg.jitterBytes,
                        preserveSingleTlsRecord = cfg.preserveSingleTlsRecord
                    )
                                wSock.soTimeout = computeAdaptiveFirstByteTimeoutMs()
                                val repBuf = ByteArray(16384)
                                val rLen = wSock.getInputStream().read(repBuf)
                                // ALAN_V290_P2:reject_tls_alert_on_warm
                                val firstB = if (rLen > 0) (repBuf[0].toInt() and 0xFF) else -1 // ALAN_V301:reject_http_inject_warm
                                val isTlsAlert = firstB == 0x15
                                val isValidTlsReply = firstB == 0x16 || firstB == 0x14
                                if (isTlsAlert) {
                                    val desc = if (rLen >= 7) (repBuf[6].toInt() and 0xFF) else -1
                                    onLog?.invoke("[TLS-Alert] WARM ${cfg.vector.vectorId} rejected (desc=$desc) -> falling back to race")
                                }
                                if (rLen > 0 && isValidTlsReply) {
                                    wSock.soTimeout = 0
                                    remoteSock = wSock
                                    remotePfd = wPfd
                                    activePathKey = wPathKey
                                    pendingServerReply = repBuf.copyOf(rLen)
                                    pendingServerReplyLen = rLen
                                    txBytesTotal.addAndGet(sent.toLong())
                                    sessionTxBytes += sent.toLong()
                                    recordRttSuccess(warm.tcpMs, wPathKey)
                                    handshakeDone = true
                                    if (verboseSessionLogs || sid <= 3) {
                                        onLog?.invoke("[S#%04d] WARM %s:%d TCP=%dms | %s: %s".format(sid, warm.address.hostAddress, warm.port, warm.tcpMs, cfg.vector.vectorId, trace))
                                    }
                                } else {
                                    markPathDead(wPathKey, "WARM_EOF_RST")
                                    try { wPfd?.close() } catch (_: Throwable) {}
                                    try { wSock.close() } catch (_: Throwable) {}
                                }
                            } catch (t: Throwable) {
                                markPathDead(wPathKey, "WARM_${t.javaClass.simpleName}")
                                try { wPfd?.close() } catch (_: Throwable) {}
                                try { wSock.close() } catch (_: Throwable) {}
                            }
                        }
                    }

                    // Fast Path 2: Multi-Path Racing (First connect, empty warm pool, or instant transparent recovery after DPI RST!)
                    if (!handshakeDone) {
                        val raceCands = buildRaceCandidates(effectiveHost, effectivePort, cfg)
                        val win = raceTlsHandshake(raceCands, firstData, cfg) ?: return
                        remoteSock = win.socket
                        remotePfd = win.pfd
                        activeVec = win.candidate.vector
                        activePathKey = win.candidate.pathKey
                        pendingServerReply = win.firstReply
                        pendingServerReplyLen = win.firstReplyLen
                        txBytesTotal.addAndGet(win.sentBytes.toLong())
                        sessionTxBytes += win.sentBytes.toLong()
                        if (verboseSessionLogs || sid <= 4) {
                            onLog?.invoke("[S#%04d] RACE-WIN %s:%d TCP=%dms | %s: %s".format(sid, win.candidate.address.hostAddress, win.candidate.port, win.tcpMs, activeVec.vectorId, win.trace))
                        }
                        if (!socks5DynamicMode) scheduleWarmPoolReplenish()
                    }
                } else {
                    // Plain HTTP or non-TLS initial flight: use Warm Socket or Fast TCP Race
                    val warm = if (!socks5DynamicMode) borrowWarmSocket(cfg.routeSignature) else null
                    val (opened, tcpMs, usedAddr) = if (warm != null) {
                        Triple(warm.socket, warm.tcpMs, warm.address)
                    } else {
                        val cands = buildRaceCandidates(effectiveHost, effectivePort, cfg)
                        val raced = raceTcpConnect(cands) ?: return
                        Triple(raced.first, raced.third, raced.second.address)
                    }
                    remoteSock = opened
                    remotePfd = attachNativeOptions(opened, false)
                    activePathKey = "${usedAddr.hostAddress}:$effectivePort:${cfg.vector.vectorId}"
                    val remoteOut = opened.getOutputStream()
                    val sentBytes = if (isHttpReq) {
                        val (sent, trace) = TlsByteMutator.transmitPlainHttp(
                            sock = opened,
                            out = remoteOut,
                            nativeFd = remotePfd?.fd ?: -1,
                            httpPayload = firstData,
                            vector = cfg.vector,
                            customStride = cfg.customStride,
                            jitterBytes = cfg.jitterBytes
                        )
                        if (verboseSessionLogs || sid <= 3) {
                            onLog?.invoke("[S#%04d] %s:%d TCP=%dms | %s: %s".format(sid, usedAddr.hostAddress, effectivePort, tcpMs, cfg.vector.vectorId, trace))
                        }
                        sent
                    } else {
                        remoteOut.write(firstData)
                        remoteOut.flush()
                        firstData.size
                    }
                    txBytesTotal.addAndGet(sentBytes.toLong())
                    sessionTxBytes += sentBytes.toLong()
                }
            } else {
                // Raw passthrough: Warm Pool or Fast TCP Race
                val warm = if (!socks5DynamicMode) borrowWarmSocket(cfg.routeSignature) else null
                val opened = if (warm != null) {
                    activePathKey = "${warm.address.hostAddress}:${warm.port}:DIRECT"
                    warm.socket
                } else {
                    val cands = buildRaceCandidates(effectiveHost, effectivePort, cfg)
                    val raced = raceTcpConnect(cands) ?: return
                    activePathKey = raced.second.pathKey
                    raced.first
                }
                remoteSock = opened
            }

            val rSock = remoteSock ?: return
            liveSockets[rSock] = nowMs

            if (!cfg.rawPassthrough && activeVec.coalesceFlight2) {
                clientPfd = try { ParcelFileDescriptor.fromSocket(clientSock) } catch (_: Throwable) { null }
            }
            if (cfg.rawPassthrough || (!activeVec.uplinkOobShield && !activeVec.coalesceFlight2)) {
                try { clientPfd?.close() } catch (_: Throwable) {}
                clientPfd = null
                try { remotePfd?.close() } catch (_: Throwable) {}
                remotePfd = null
            }

            val clientFd = clientPfd?.fd ?: -1
            val remoteFd = remotePfd?.fd ?: -1
            val remoteOut = rSock.getOutputStream()

            // Forward already-received ServerHello immediately to client before starting downlink loop
            if (pendingServerReply != null && pendingServerReplyLen > 0) {
                clientSock.getOutputStream().write(pendingServerReply, 0, pendingServerReplyLen)
                clientSock.getOutputStream().flush()
                rxBytesTotal.addAndGet(pendingServerReplyLen.toLong())
            }

            rSock.soTimeout = 0
            clientSock.soTimeout = 0

            val downLatch = CountDownLatch(1)
            ioPool.execute {
                val buf = borrowBuffer()
                try {
                    val rIn = rSock.getInputStream()
                    val cOut = clientSock.getOutputStream()
                    while (running.get()) {
                        val n = rIn.read(buf)
                        if (n <= 0) break
                        cOut.write(buf, 0, n)
                        rxBytesTotal.addAndGet(n.toLong())
                    }
                } catch (t: Throwable) {
                    // Instant RST detection mid-stream -> flag next connection to race!
                    val msg = t.message.orEmpty()
                    if (msg.contains("reset", ignoreCase = true) || msg.contains("ECONNRESET", ignoreCase = true)) {
                        markPathDead(activePathKey, "STREAM_RST")
                    }
                } finally {
                    recycleBuffer(buf)
                    try { clientSock.shutdownOutput() } catch (_: Throwable) {}
                    downLatch.countDown()
                }
            }

            var flightNum = if (cfg.rawPassthrough) 0 else 1
            var uplinkAppBytes = 0
            var oobShieldDone = false
            var fastpathUnlocked = false
            val upBuf = borrowBuffer()
            val cIn: InputStream = clientSock.getInputStream()

            try {
                while (running.get()) {
                    val n = cIn.read(upBuf)
                    if (n <= 0) break
                    flightNum++
                    sessionTxBytes += n.toLong()

                    var dataArr = upBuf
                    var dataLen = n

                    if (!cfg.rawPassthrough && flightNum == 2 && activeVec.coalesceFlight2 && n <= 180 && clientPfd != null) {
                        if (AlanNativeSocket.waitReadable(clientFd, 18)) {
                            val extraBuf = ByteArray(STREAM_CHUNK_SIZE)
                            val extraN = try { cIn.read(extraBuf) } catch (_: Throwable) { -1 }
                            if (extraN > 0) {
                                val merged = ByteArray(n + extraN)
                                System.arraycopy(upBuf, 0, merged, 0, n)
                                System.arraycopy(extraBuf, 0, merged, n, extraN)
                                dataArr = merged
                                dataLen = merged.size
                            }
                        }
                        try { clientPfd?.close() } catch (_: Throwable) {}
                        clientPfd = null
                    }

                    val isAsymMultiFlight = !cfg.rawPassthrough &&
                        flightNum <= activeVec.fragFlights &&
                        (activeVec.hybridMode == "multiflight_asymmetric_0x17" || activeVec.hybridMode == "anti_16kb_flow_stall")

                    val isMultiFrag = !cfg.rawPassthrough &&
                        activeVec.family == "FRAGMENT" &&
                        activeVec.fragFlights > 1 &&
                        flightNum <= activeVec.fragFlights &&
                        activeVec.fragSliceMax > 0

                    val useShield = !cfg.rawPassthrough &&
                        ((activeVec.uplinkOobShield && !oobShieldDone) || (activeVec.uplinkMssClamp > 0 && activeVec.hybridMode == "none")) &&
                        uplinkAppBytes < UPLINK_SHIELD_WINDOW_BYTES

                    when {
                        cfg.rawPassthrough || activeVec.family == "DIRECT" -> {
                            remoteOut.write(dataArr, 0, dataLen)
                            txBytesTotal.addAndGet(dataLen.toLong())
                            uplinkAppBytes += dataLen
                        }
                        isAsymMultiFlight -> {
                            val sentAsym = TlsByteMutator.transmitAsymmetricAppFlight(
                                out = remoteOut,
                                payload = dataArr,
                                payloadLen = dataLen,
                                flightIndex = flightNum,
                                stride = cfg.customStride,
                                jitter = cfg.jitterBytes
                            )
                            txBytesTotal.addAndGet(sentAsym.toLong())
                            uplinkAppBytes += dataLen
                        }
                        isMultiFrag -> {
                            val sentFrag = TlsByteMutator.transmitFragmentedBuffer(
                                out = remoteOut,
                                payload = dataArr,
                                payloadLen = dataLen,
                                minLen = activeVec.fragSliceMin,
                                maxLen = activeVec.fragSliceMax,
                                minDelayMs = activeVec.fragDelayMinMs,
                                maxDelayMs = activeVec.fragDelayMaxMs
                            )
                            txBytesTotal.addAndGet(sentFrag.toLong())
                            uplinkAppBytes += dataLen
                        }
                        useShield -> {
                            val wantOob = activeVec.uplinkOobShield && !oobShieldDone && (dataArr[0].toInt() and 0xFF) == 0x17
                            if (wantOob) oobShieldDone = true
                            val sentSh = TlsByteMutator.transmitUplinkShieldFrame(
                                sock = rSock,
                                out = remoteOut,
                                nativeFd = if (remotePfd != null) remoteFd else -1,
                                payload = dataArr,
                                payloadLen = dataLen,
                                injectOob = wantOob,
                                mssClamp = activeVec.uplinkMssClamp
                            )
                            if (oobShieldDone && remotePfd != null) {
                                try { remotePfd?.close() } catch (_: Throwable) {}
                                remotePfd = null
                            }
                            txBytesTotal.addAndGet(sentSh.toLong())
                            uplinkAppBytes += dataLen
                        }
                        else -> {
                            fastpathUnlocked = transmitUplinkStream(
                                remoteSock = rSock,
                                remoteOut = remoteOut,
                                dataArr = dataArr,
                                dataLen = dataLen,
                                vec = activeVec,
                                flightNum = flightNum,
                                sessionTxBytes = sessionTxBytes,
                                stride = cfg.customStride,
                                jitter = cfg.jitterBytes,
                                fastpathUnlocked = fastpathUnlocked
                            )
                            uplinkAppBytes += dataLen
                        }
                    }
                }
            } catch (t: Throwable) {
                val msg = t.message.orEmpty()
                if (msg.contains("reset", ignoreCase = true) || msg.contains("Broken pipe", ignoreCase = true)) {
                    markPathDead(activePathKey, "UPLINK_RST")
                }
            } finally {
                recycleBuffer(upBuf)
                try { rSock.shutdownOutput() } catch (_: Throwable) {}
            }

            try {
                downLatch.await(2L, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
        } catch (_: Throwable) {
        } finally {
            liveSockets.remove(clientSock)
            remoteSock?.let { liveSockets.remove(it) }
            try { clientPfd?.close() } catch (_: Throwable) {}
            try { remotePfd?.close() } catch (_: Throwable) {}
            try { clientSock.close() } catch (_: Throwable) {}
            try { remoteSock?.close() } catch (_: Throwable) {}
        }
    }

    // ALAN_V300:vec31_session_impl
    private fun handleVec31TlsSession(
        clientSock: Socket,
        sid: Int,
        cfg: RouteConfig,
        effectiveHost: String,
        effectivePort: Int,
        tlsTarget: Vec31Tls13Engine.BridgeTlsTarget
    ) {
        var remoteSock: Socket? = null
        try {
            val cIn = clientSock.getInputStream()
            val cOut = clientSock.getOutputStream()
            clientSock.soTimeout = HANDSHAKE_READ_TIMEOUT_MS
            val initBuf = ByteArray(16384)
            val initLen = try { cIn.read(initBuf) } catch (_: Throwable) { -1 }
            if (initLen <= 0) return

            val addrs = resolveAllTargetAddresses(effectiveHost)
            if (addrs.isEmpty()) return
            val orderedAddrs = addrs.sortedBy {
                if (isPathInCooldown("${it.hostAddress}:$effectivePort:${cfg.vector.vectorId}")) 1 else 0
            }

            var tlsSession: Vec31Tls13Engine.Tls13Session? = null
            var usedPathKey = "$effectiveHost:$effectivePort:${cfg.vector.vectorId}"

            for (attempt in 0 until minOf(2, orderedAddrs.size)) {
                val targetAddr = orderedAddrs[attempt]
                val pathKey = "${targetAddr.hostAddress}:$effectivePort:${cfg.vector.vectorId}"
                var candidateSock: Socket? = null
                try {
                    val warm = if (attempt == 0) borrowWarmSocket(cfg.routeSignature) else null
                    val (opened, tcpMs) = if (warm != null) {
                        warm.socket to warm.tcpMs
                    } else {
                        openTunedRemoteSocket(targetAddr, effectivePort, computeAdaptiveConnectTimeoutMs())
                    }
                    candidateSock = opened
                    val sess = Vec31Tls13Engine.performHandshake(
                        sock = opened,
                        sni = tlsTarget.sni,
                        alpnList = tlsTarget.alpn,
                        vector = cfg.vector,
                        handshakeTimeoutMs = maxOf(2800, computeAdaptiveFirstByteTimeoutMs() + 1200)
                    )
                    tlsSession = sess
                    remoteSock = opened
                    usedPathKey = pathKey
                    liveSockets[opened] = System.currentTimeMillis()
                    txBytesTotal.addAndGet(sess.chWireBytes.toLong())
                    recordRttSuccess(tcpMs, pathKey)
                    if (verboseSessionLogs || sid <= 4) {
                        onLog?.invoke("[S#%04d] VEC31 %s:%d TCP=%dms | %s: %s".format(sid, targetAddr.hostAddress, effectivePort, tcpMs, cfg.vector.vectorId, sess.traceSummary))
                    }
                    break
                } catch (t: Throwable) {
                    val reason = if (t is Vec31Tls13Engine.TlsAlertException) {
                        onLog?.invoke("[TLS-Alert] ${cfg.vector.vectorId} rejected (desc=${t.desc}) @ ${targetAddr.hostAddress}")
                        "TLS_ALERT_${t.desc}"
                    } else {
                        classifyBridgeFailure(t)
                    }
                    markPathDead(pathKey, reason) // ALAN_V301:log_vec31_fail
                    if (verboseSessionLogs || sid <= 2) {
                        onLog?.invoke("[S#%04d] VEC31-FAIL %s:%d | %s: %s (%s)".format(sid, targetAddr.hostAddress, effectivePort, cfg.vector.vectorId, reason, t.message ?: t.javaClass.simpleName))
                    }
                    try { candidateSock?.close() } catch (_: Throwable) {}
                }
            }

            // ALAN_V302:buffered_vec31_duplex
            val sess = tlsSession ?: return
            val sent0 = sess.sendAppData(initBuf, 0, initLen, flush = true)
            txBytesTotal.addAndGet(sent0.toLong())
            clientSock.soTimeout = 0

            val bufferedClientOut = java.io.BufferedOutputStream(cOut, 65536)
            val downLatch = CountDownLatch(1)
            ioPool.execute {
                try {
                    while (running.get()) {
                        val nPlain = sess.pumpAppRecordTo(bufferedClientOut)
                        if (nPlain < 0) break
                        if (nPlain > 0) {
                            rxBytesTotal.addAndGet(nPlain.toLong())
                            if (!sess.hasBufferedInput()) {
                                bufferedClientOut.flush()
                            }
                        }
                    }
                    try { bufferedClientOut.flush() } catch (_: Throwable) {}
                } catch (t: Throwable) {
                    val msg = t.message.orEmpty()
                    if (msg.contains("reset", true) || msg.contains("ECONNRESET", true)) {
                        markPathDead(usedPathKey, "STREAM_RST")
                    }
                } finally {
                    try { clientSock.shutdownOutput() } catch (_: Throwable) {}
                    try { clientSock.shutdownInput() } catch (_: Throwable) {}
                    downLatch.countDown()
                }
            }

            val upBuf = borrowBuffer()
            try {
                while (running.get()) {
                    val n = cIn.read(upBuf)
                    if (n <= 0) break
                    val wSent = sess.sendAppData(upBuf, 0, n, flush = (cIn.available() == 0))
                    txBytesTotal.addAndGet(wSent.toLong())
                }
            } catch (_: Throwable) {
            } finally {
                recycleBuffer(upBuf)
                try { remoteSock?.shutdownOutput() } catch (_: Throwable) {}
            }
            try { downLatch.await(1500L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) {}
        } catch (_: Throwable) {
        } finally {
            liveSockets.remove(clientSock)
            remoteSock?.let { liveSockets.remove(it) }
            try { clientSock.close() } catch (_: Throwable) {}
            try { remoteSock?.close() } catch (_: Throwable) {}
        }
    }

    private fun startsWithAscii(buf: ByteArray, prefix: String): Boolean {
        if (buf.size < prefix.length) return false
        for (i in prefix.indices) {
            if (buf[i] != prefix[i].code.toByte()) return false
        }
        return true
    }
}
