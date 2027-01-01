package com.alan.ripdpi.core

import com.alan.ripdpi.vpn.AlanQuickTileService

import com.alan.ripdpi.ui.ScannerPrefs

import com.alan.ripdpi.ui.CleanIpHit

import com.alan.ripdpi.ui.ProCleanIpScanOptions

import com.alan.ripdpi.ui.SubUpsertResult

import com.alan.ripdpi.ui.CloudRepoSpeedRow
import com.alan.ripdpi.ui.CloudRepoSpeedUiState

import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.telephony.TelephonyManager
import com.alan.ripdpi.model.APP_NAME
import com.alan.ripdpi.model.BypassVector
import com.alan.ripdpi.model.CountryPaletteRegistry
import com.alan.ripdpi.model.CountryThemeSpec
import com.alan.ripdpi.model.EngineState
import com.alan.ripdpi.model.VectorCatalog
import com.alan.ripdpi.model.formatByteRate
import com.alan.ripdpi.model.formatUptimeHms
import com.alan.ripdpi.ui.AlanEngineController
import com.alan.ripdpi.ui.ConnectionStageStep
import com.alan.ripdpi.ui.EditableConfigFields
import com.alan.ripdpi.ui.EngineSettings
import com.alan.ripdpi.ui.LiveVectorProbeItem
import com.alan.ripdpi.ui.DohServerUiItem
import com.alan.ripdpi.ui.DohScanUiState
import com.alan.ripdpi.ui.InstalledAppUiItem
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.alan.ripdpi.ui.ProfileItem
import com.alan.ripdpi.ui.ScanResultRow
import com.alan.ripdpi.ui.ScanUiState
import com.alan.ripdpi.ui.SubscriptionItem
import com.alan.ripdpi.ui.TaskProgressState
import com.alan.ripdpi.ui.TelemetrySnapshot
import com.alan.ripdpi.ui.VectorSpec
import com.alan.ripdpi.vpn.AlanVpnService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first // ALAN_V290_P1:idle_zero_cpu_import
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import android.util.Base64
import java.security.MessageDigest
import com.alan.ripdpi.ui.RepoLocationOption
import com.alan.ripdpi.ui.RepoScanReportSummary

class AlanAutoPilotEngine private constructor(context: Context) : AlanEngineController {

    fun getQuickTileState(): Triple<Boolean, Boolean, Int> {
        val st = _engineState.value
        val connected = st == EngineState.CONNECTED
        val connecting = st == EngineState.CONNECTING
        val ping = _telemetry.value.pingMs
        return Triple(connected, connecting, ping)
    }

    fun triggerQuickTileToggle() {
        val st = _engineState.value
        if (st == EngineState.CONNECTED || st == EngineState.CONNECTING) {
            toggleConnection()
        } else {
            startSmartConnect()
        }
    }

    companion object {
        @Volatile
        var activeInstance: AlanAutoPilotEngine? = null

        const val OFFICIAL_AUTO_SUB_URL =
            "https://raw.githubusercontent.com/DrAlanK/Alan-RIP-Dpi/refs/heads/main/Alan-RIP-Dpi-Sub.txt"
        private const val OFFICIAL_AUTO_SUB_ID = "sub-alan-official"
        private const val OFFICIAL_AUTO_SUB_TITLE = "Alan RIP-DPI Official Sub"
        private const val SPARKLINE_WINDOW = 28

        @Volatile
        private var INSTANCE: AlanAutoPilotEngine? = null

        fun getInstance(context: Context): AlanAutoPilotEngine {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AlanAutoPilotEngine(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private data class SandboxNodeEvaluation(
        val qualifiedVector: BypassVector?,
        val softVector: BypassVector?,
        val latencyMs: Long
    )

    private val appContext = context.applicationContext
    private val geoIpResolver = GeoIpQuickResolver(appContext)
    private val cleanIpEngine = CleanIpScannerEngine(appContext)
    private var cleanIpScanJob: Job? = null
    private val _cleanIpHits = MutableStateFlow<List<com.alan.ripdpi.ui.CleanIpHit>>(cleanIpEngine.getCachedHits())
    override val cleanIpHits: StateFlow<List<com.alan.ripdpi.ui.CleanIpHit>> = _cleanIpHits.asStateFlow()
    private val _cleanIpState = MutableStateFlow(
        com.alan.ripdpi.ui.CleanIpScanState(
            loadedSubnetsCount = cleanIpEngine.loadCachedOrDefaultSubnets().size
        )
    )
    override val cleanIpState: StateFlow<com.alan.ripdpi.ui.CleanIpScanState> = _cleanIpState.asStateFlow()
    private val _cleanIpLogs = MutableStateFlow<List<String>>(emptyList())
    override val cleanIpLogs: StateFlow<List<String>> = _cleanIpLogs.asStateFlow()
    private val _scannerPrefs = MutableStateFlow(ScannerPrefs())
    override val scannerPrefs: StateFlow<ScannerPrefs> = _scannerPrefs.asStateFlow()
    private val scannerPrefsFile: File by lazy { File(appContext.filesDir, "scanner_prefs.json") }

    private fun appendCleanIpLog(msg: String) {
        val line = "[${nowTime()}] $msg"
        _cleanIpLogs.update { cur -> (cur + line).takeLast(70) }
    }

    override fun saveScannerPrefs(prefs: ScannerPrefs) {
        _scannerPrefs.value = prefs
        AlanDohEngine.verifyCertAndSni = prefs.dnsVerifyCert
        AlanDohEngine.preferredScanPort = prefs.dnsPreferredPort.toIntOrNull()?.coerceIn(1, 65535) ?: 0
        synchronized(storageLock) {
            try {
                val j = JSONObject().apply {
                    put("selectedPlatform", prefs.selectedPlatform)
                    put("sourceMode", prefs.sourceMode)
                    put("customTargets", prefs.customTargets)
                    put("portsCsv", prefs.portsCsv)
                    put("customSni", prefs.customSni)
                    put("maxResults", prefs.maxResults)
                    put("maxCandidates", prefs.maxCandidates)
                    put("gentleMode", prefs.gentleMode)
                    put("workers", prefs.workers)
                    put("timeoutMs", prefs.timeoutMs)
                    put("probeCount", prefs.probeCount)
                    put("delayMs", prefs.delayMs)
                    put("requireCertMatch", prefs.requireCertMatch)
                    put("requireColo", prefs.requireColo)
                    put("requireWs", prefs.requireWs)
                    put("fragmentEnabled", prefs.fragmentEnabled)
                    put("finalmaskJson", prefs.finalmaskJson)
                    put("enableSpeedTest", prefs.enableSpeedTest)
                    put("speedTestProfileIdx", prefs.speedTestProfileIdx)
                    put("maxDownloadKb", prefs.maxDownloadKb)
                    put("maxUploadKb", prefs.maxUploadKb)
                    put("dohTestDomain", prefs.dohTestDomain)
                    put("dnsChainAntiDpi", prefs.dnsChainAntiDpi)
                    put("dnsVerifyCert", prefs.dnsVerifyCert)
                    put("dnsPreferredPort", prefs.dnsPreferredPort)
                    put("dnsDirectVectorId", prefs.dnsDirectVectorId)
                }
                scannerPrefsFile.writeText(j.toString(2), Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadScannerPrefsFromDisk() {
        synchronized(storageLock) {
            try {
                if (!scannerPrefsFile.exists()) return
                val j = JSONObject(scannerPrefsFile.readText(Charsets.UTF_8))
                _scannerPrefs.value = ScannerPrefs(
                    selectedPlatform = j.optString("selectedPlatform", "CLOUDFLARE"),
                    sourceMode = j.optString("sourceMode", "github"),
                    customTargets = j.optString("customTargets", "104.16.0.0/20\n172.64.0.0/20\n188.114.96.0/22"),
                    portsCsv = j.optString("portsCsv", "443"),
                    customSni = j.optString("customSni", ""),
                    maxResults = j.optInt("maxResults", 0),
                    maxCandidates = j.optInt("maxCandidates", 320),
                    gentleMode = j.optBoolean("gentleMode", false),
                    workers = j.optInt("workers", 18),
                    timeoutMs = j.optInt("timeoutMs", 1800),
                    probeCount = j.optInt("probeCount", 2),
                    delayMs = j.optInt("delayMs", 0),
                    requireCertMatch = j.optBoolean("requireCertMatch", false),
                    requireColo = j.optBoolean("requireColo", false),
                    requireWs = j.optBoolean("requireWs", false),
                    fragmentEnabled = j.optBoolean("fragmentEnabled", false),
                    finalmaskJson = j.optString("finalmaskJson", FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED),
                    enableSpeedTest = j.optBoolean("enableSpeedTest", false),
                    speedTestProfileIdx = j.optInt("speedTestProfileIdx", -1),
                    maxDownloadKb = j.optInt("maxDownloadKb", 256),
                    maxUploadKb = j.optInt("maxUploadKb", 64),
                    dohTestDomain = j.optString("dohTestDomain", "github.com"),
                    dnsChainAntiDpi = j.optBoolean("dnsChainAntiDpi", false),
                    dnsVerifyCert = j.optBoolean("dnsVerifyCert", true),
                    dnsPreferredPort = j.optString("dnsPreferredPort", "AUTO"),
                    dnsDirectVectorId = j.optString("dnsDirectVectorId", "VEC-26")
                )
            } catch (_: Throwable) {
            }
        }
    }

    private val geoProbeSemaphore = Semaphore(5)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pipelineMutex = Mutex()
    private val storageLock = Any()
    private val historyLock = Any()

    private val opGeneration = AtomicLong(0L)
    private val scanGeneration = AtomicLong(0L)

    private var connectionJob: Job? = null
    private var scannerJob: Job? = null
    private var bestMethodJob: Job? = null
    private val _isFindingBestMethod = MutableStateFlow(false)
    override val isFindingBestMethod: StateFlow<Boolean> = _isFindingBestMethod.asStateFlow()
    private val _autoMethodStatus = MutableStateFlow("")
    override val autoMethodStatus: StateFlow<String> = _autoMethodStatus.asStateFlow()

    private val _availableRepoLocations = MutableStateFlow<List<RepoLocationOption>>(emptyList())
    override val availableRepoLocations: StateFlow<List<RepoLocationOption>> = _availableRepoLocations.asStateFlow()

    private val _repoScanReport = MutableStateFlow(RepoScanReportSummary())
    override val repoScanReport: StateFlow<RepoScanReportSummary> = _repoScanReport.asStateFlow()

    @Volatile
    private var cachedAutoRepoNodes: List<ProfileItem> = emptyList()
    private var watchdogFailureStreak = 0
    private var configuredBridgePort = 20809
    private var selectedProfileUidPersist = ""

    private val profileSubOwnerMap = ConcurrentHashMap<String, String>()
    private val activeTempBridges = Collections.newSetFromMap(ConcurrentHashMap<FullDuplexMutatorBridge, Boolean>())
    private val rxHistoryQueue = ArrayDeque<Float>(SPARKLINE_WINDOW)
    private val txHistoryQueue = ArrayDeque<Float>(SPARKLINE_WINDOW)
    private val pingHistoryQueue = ArrayDeque<Float>(SPARKLINE_WINDOW)

    @Volatile
    private var vpnPermissionStarter: ((() -> Unit) -> Unit)? = null

    private val logLinesBuffer = Collections.synchronizedList(ArrayList<String>(1200))
    private val fullLogExportBuffer = Collections.synchronizedList(ArrayList<String>(4000))
    private val lastLogEmitMs = AtomicLong(0L)
    private val _hardwareHealth = MutableStateFlow(HardwareHealthSnapshot())
    override val hardwareHealth: StateFlow<HardwareHealthSnapshot> = _hardwareHealth.asStateFlow()
    private val _appUpdateInfo = MutableStateFlow(AppUpdateInfo())
    override val appUpdateInfo: StateFlow<AppUpdateInfo> = _appUpdateInfo.asStateFlow()
    private val _cloudRepoSpeedRows = MutableStateFlow<List<CloudRepoSpeedRow>>(emptyList())
    override val cloudRepoSpeedRows: StateFlow<List<CloudRepoSpeedRow>> = _cloudRepoSpeedRows.asStateFlow()
    private val _cloudRepoSpeedState = MutableStateFlow(CloudRepoSpeedUiState())
    override val cloudRepoSpeedState: StateFlow<CloudRepoSpeedUiState> = _cloudRepoSpeedState.asStateFlow()
    private var cloudRepoSpeedJob: Job? = null
    private val appInForeground = AtomicBoolean(true)
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    override val logs: StateFlow<List<String>> = _logs.asStateFlow()

    private val internalAutoNodes = Collections.synchronizedList(ArrayList<ProfileItem>())
    private val xrayCoreManager = XrayCoreManager(appContext) { coreMsg ->
        appendLog(coreMsg)
    }

    @Volatile
    private var liveBridge: FullDuplexMutatorBridge? = null

    private var liveDnsForwarder: AlanLocalDnsForwarder? = null
    @Volatile
    private var liveSession: CompiledXraySession? = null

    @Volatile
    private var connectedTimestampMs: Long = 0L

    private var prevTxBytes: Long = 0L
    private var prevRxBytes: Long = 0L

    private val settingsFile = File(appContext.filesDir, "settings.json")
    private val repositoryFile = File(appContext.filesDir, "repository.json")
    private val subscriptionsFile = File(appContext.filesDir, "subscriptions.json")
    private val scanCacheFile = File(appContext.filesDir, "scan_cache.json")

    private val _engineState = MutableStateFlow(EngineState.DISCONNECTED)

    private val _settings = MutableStateFlow(EngineSettings())
    override val settings: StateFlow<EngineSettings> = _settings.asStateFlow()

    private val _profiles = MutableStateFlow<List<ProfileItem>>(emptyList())
    override val profiles: StateFlow<List<ProfileItem>> = _profiles.asStateFlow()

    private val _selectedIndex = MutableStateFlow(-1)

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    override val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private val _taskProgress = MutableStateFlow(TaskProgressState())
    override val taskProgress: StateFlow<TaskProgressState> = _taskProgress.asStateFlow()

    private val _scanRows = MutableStateFlow<List<ScanResultRow>>(emptyList())
    override val scanRows: StateFlow<List<ScanResultRow>> = _scanRows.asStateFlow()

    private val _scanState = MutableStateFlow(ScanUiState())
    override val scanState: StateFlow<ScanUiState> = _scanState.asStateFlow()

    private val _subscriptions = MutableStateFlow<List<SubscriptionItem>>(emptyList())
    override val subscriptions: StateFlow<List<SubscriptionItem>> = _subscriptions.asStateFlow()

    private val _connectionStages = MutableStateFlow<List<ConnectionStageStep>>(buildDefaultStages())
    override val connectionStages: StateFlow<List<ConnectionStageStep>> = _connectionStages.asStateFlow()

    private val _liveVectorProbes = MutableStateFlow<List<LiveVectorProbeItem>>(emptyList())
    override val liveVectorProbes: StateFlow<List<LiveVectorProbeItem>> = _liveVectorProbes.asStateFlow()


    init {
        activeInstance = this
        ensurePowerStateReceiverRegistered()
        scope.launch {
            _engineState.collect {
                AlanQuickTileService.requestTileSync(appContext)
            }
        }
        AlanCarrierMemory.init(appContext)
        loadPersistentData()
        scope.launch(Dispatchers.IO) {
            delay(2500L)
            val upd = AlanAppUpdater.checkForAppUpdate()
            if (upd.available) {
                _appUpdateInfo.value = upd
                appendLog("[Update] نسخه جدید ${upd.latestTag} در دسترس است!")
            }
        }
        if (_settings.value.autoPilot) selectConfig(-1)
        loadScanCacheFromDisk()
        ensureOfficialSubscriptionRegistered()
        startTelemetryTicker()
        startSelfHealingWatchdog()
        startMemoryLeakGuard()
        triggerInstantGeoLocationProbes(_profiles.value.filter { it.countryCode == "UN" }, allowMicroTunnelForCdn = false)
        scope.launch { delay(250L); appendLog("[Alan-RIP-Dpi v3.0.1] Core Ready (${xrayCoreManager.getXrayVersion()})") }
    }

    fun bindVpnPermissionRequester(requester: ((() -> Unit) -> Unit)?) {
        vpnPermissionStarter = requester
    }

    fun onTunFatalFailure(reason: String) {
        appendLog("TUN fatal error: $reason")
        disconnectTunnel()
        _engineState.value = EngineState.ERROR
        _telemetry.update {
            it.copy(
                uiPhase = "ERROR",
                isConnecting = false,
                isConnected = false,
                statusHeadline = "خطا در برقراری تونل",
                statusDetail = reason,
                buttonText = "تلاش مجدد"
            )
        }
    }

    private fun runWithVpnConsent(action: () -> Unit) {
        if (_settings.value.proxyOnlyMode || _settings.value.tunnelMode.equals("PROXY", ignoreCase = true)) {
            appendLog("[ProxyMode] حالت پروکسی فعال است — اجرا بدون VpnService.")
            action()
            return
        }
        val prep = try {
            VpnService.prepare(appContext)
        } catch (_: Throwable) {
            null
        }
        if (prep == null) {
            action()
            return
        }
        val requester = vpnPermissionStarter
        if (requester != null) {
            requester(action)
        } else {
            appendLog("VPN system permission required.")
            _telemetry.update {
                it.copy(
                    statusHeadline = "نیاز به مجوز VPN",
                    statusDetail = "لطفاً مجوز ساخت تونل VPN اندروید را تایید کنید."
                )
            }
        }
    }

    override fun toggleConnection() {
        val cur = _engineState.value
        val snap = _telemetry.value
        val busy = cur == EngineState.CONNECTED ||
            cur == EngineState.CONNECTING ||
            cur == EngineState.HUNTING_BEST ||
            cur == EngineState.PROBING_VECTORS ||
            cur == EngineState.VERIFYING_STABILITY ||
            cur == EngineState.FAST_RESUME ||
            snap.isConnecting ||
            snap.isConnected ||
            snap.uiPhase.equals("DISCONNECTING", true) ||
            (connectionJob?.isActive == true)

        if (snap.uiPhase.equals("DISCONNECTING", true)) {
            // Prevent repeated clicks from cancelling the active teardown coroutine & locking the button
            return
        }
        if (busy) {
            disconnectTunnel()
            return
        }
        startSmartConnect()
    }

    override fun reconnectActiveTunnel() {
        FullDuplexMutatorBridge.clearDnsCache()
        appendLog("[Control] درخواست اتصال مجدد...")
        disconnectTunnel()
        scope.launch {
            delay(320L)
            startSmartConnect()
        }
    }



    private fun startSmartConnect() {
        runWithVpnConsent {
            val gen = opGeneration.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = scope.launch {
                executeSmartConnectPipeline(gen)
            }
        }
    }

    fun disconnectTunnel() {
        val genNow = opGeneration.incrementAndGet()
        appendLog("[Disconnect] قطع فوری درخواست شد (gen=$genNow)...")

        _telemetry.update {
            it.copy(
                uiPhase = "DISCONNECTING",
                isConnecting = false,
                isConnected = false,
                statusHeadline = "در حال قطع اتصال...",
                statusDetail = "توقف فوری هسته و بستن سوکت‌ها...",
                buttonText = "در حال قطع..."
            )
        }

        // Cancel ALL jobs immediately without blocking on pipelineMutex!
        connectionJob?.cancel()
        connectionJob = null
        scannerJob?.cancel()
        scannerJob = null
        bestMethodJob?.cancel()
        bestMethodJob = null
        _scanState.update { it.copy(isRunning = false, mode = "active_profile", summary = if (it.mode == "auto_connecting" || it.mode == "connected") "اتصال قطع شد — آماده اسکن مجدد" else it.summary) }
        NativeOobBridge.stopEnterpriseRawInCCore()

        scope.launch(Dispatchers.IO) {
            // Immediately close every active bridge socket so any blocked probe IO exits in <50ms
            val tempSnap = activeTempBridges.toList()
            activeTempBridges.clear()
            tempSnap.forEach { b -> try { b.stop() } catch (_: Throwable) {} }

            val discT0 = android.os.SystemClock.elapsedRealtime()
            kotlinx.coroutines.withTimeoutOrNull(2600L) {
                teardownActiveRuntime()
            }
            clearSparklines()
            FullDuplexMutatorBridge.trimGlobalCaches()
            val remainMs = 420L - (android.os.SystemClock.elapsedRealtime() - discT0)
            if (remainMs > 0L) delay(remainMs)

            if (opGeneration.get() == genNow) {
                _engineState.value = EngineState.DISCONNECTED
                _connectionStages.value = buildDefaultStages()
                _liveVectorProbes.value = emptyList()
                _taskProgress.value = TaskProgressState(active = false, percent = 0, message = "", stageIndex = 0)
                _telemetry.update {
                    it.copy(
                        uiPhase = "IDLE",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "آماده اتصال",
                        statusDetail = "تونل با موفقیت قطع شد.",
                        buttonText = "اتصال",
                        uptimeLabel = "00:00:00",
                        rxRateKbps = 0f,
                        txRateKbps = 0f,
                        rxRateLabel = "0 B/s",
                        txRateLabel = "0 B/s",
                        progressPercent = 0,
                        currentStageIndex = 0,
                        rxHistory = emptyList(),
                        txHistory = emptyList(),
                        pingHistory = emptyList()
                    )
                }
                appendLog("[Disconnect] Tunnel disconnected cleanly.")
            }
        }
    }

    override fun huntBestAndConnect() {
        runWithVpnConsent {
            val gen = opGeneration.incrementAndGet()
            connectionJob?.cancel()
            connectionJob = scope.launch {
                executeHuntBestAndConnect(gen)
            }
        }
    }

    private var powerStateReceiverRegistered = false
    private val powerStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: android.content.Intent?) {
            val action = intent?.action ?: return
            when (action) {
                android.content.Intent.ACTION_SCREEN_OFF -> {
                    liveBridge?.setScreenInteractive(false)
                }
                android.content.Intent.ACTION_SCREEN_ON -> {
                    liveBridge?.setScreenInteractive(true)
                }
                android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    liveBridge?.performCoalescedMaintenance()
                }
            }
        }
    }

    private fun ensurePowerStateReceiverRegistered() {
        if (powerStateReceiverRegistered) return
        try {
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_SCREEN_OFF)
                addAction(android.content.Intent.ACTION_SCREEN_ON)
                addAction(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(powerStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(powerStateReceiver, filter)
            }
            powerStateReceiverRegistered = true
        } catch (_: Throwable) {
        }
    }

    fun unregisterPowerStateReceiver() {
        if (!powerStateReceiverRegistered) return
        try { appContext.unregisterReceiver(powerStateReceiver) } catch (_: Throwable) {}
        powerStateReceiverRegistered = false
    }

    private fun computeAdaptiveWarmPoolBudget(): Int {
        val mode = _settings.value.warmPoolMode.trim().uppercase(Locale.US)
        if (mode == "OFF") return 0
        if (mode == "FAST") return 4

        try {
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (pm != null) {
                if (!pm.isInteractive) return 0
                if (pm.isPowerSaveMode) return 0
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M && pm.isDeviceIdleMode) return 0
            }

            var isCharging = false
            var batteryPct = 100
            val battIntent = appContext.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            if (battIntent != null) {
                val status = battIntent.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
                isCharging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == android.os.BatteryManager.BATTERY_STATUS_FULL
                val lvl = battIntent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                val scl = battIntent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
                if (lvl >= 0 && scl > 0) batteryPct = (lvl * 100) / scl
            }

            if (!isCharging && batteryPct < 15) return 0

            var isMetered = false
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            if (cm != null) {
                isMetered = cm.isActiveNetworkMetered
            }

            var budget = if (isCharging && !isMetered) 4 else if (!isMetered) 3 else 2
            if (!isCharging && batteryPct < 20) {
                budget = (budget / 2).coerceAtLeast(1)
            }
            return budget
        } catch (_: Throwable) {
            return 2
        }
    }

    private fun resolveLockedVectorId(profile: ProfileItem?, cfg: EngineSettings): String? {
        val profPref = profile?.preferredVectorId?.trim().orEmpty()
        if (profPref.isNotBlank() && !profPref.equals("AUTO", ignoreCase = true)) {
            return profPref
        }
        val globalLocked = cfg.methodLocked ||
            cfg.engineMode.equals("manual", ignoreCase = true) ||
            cfg.engineMode.equals("manual_lock", ignoreCase = true)
        val manVec = cfg.manualVectorId.trim()
        if (globalLocked && manVec.isNotBlank() && !manVec.equals("AUTO", ignoreCase = true)) {
            return manVec
        }
        return null
    }

    override fun selectConfig(index: Int) {
        selectConfigInternal(index, autoReconnectIfConnected = true)
    }

    private fun selectConfigInternal(index: Int, autoReconnectIfConnected: Boolean) {
        val list = _profiles.value
        if (index !in list.indices) return
        _selectedIndex.value = index
        _profiles.value = list.mapIndexed { idx, item -> item.copy(isSelected = idx == index) }
        val chosen = _profiles.value[index]
        selectedProfileUidPersist = chosen.uid
        try {
            appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("selectedProfileUid", chosen.uid)
                .putInt("selectedIndex", index)
                .apply()
        } catch (_: Throwable) {}
        _settings.update { it.copy(autoPilot = false, autoConnectSource = "USER_CONFIGS") }
        saveSettingsToDisk()
        saveRepositoryToDisk()
        _telemetry.update {
            it.copy(
                selectedIndex = index,
                activeProfileUid = chosen.uid,
                activeProfileName = chosen.name,
                activeProtocol = chosen.protocol,
                layerHost = chosen.host,
                countryCode = chosen.countryCode,
                countryName = chosen.countryName,
                flagEmoji = chosen.flagEmoji,
                flagStripeColors = chosen.flagStripeColors,
                accentPrimaryColor = chosen.accentPrimaryColor,
                accentSecondaryColor = chosen.accentSecondaryColor
            )
        }
        appendLog("[Profile] کانفیگ انتخاب و ذخیره شد: '${chosen.name}' (${chosen.protocol} • ${chosen.host}:${chosen.port})")
        if (autoReconnectIfConnected && _engineState.value == EngineState.CONNECTED) {
            startManualConnect(index)
        }
    }


    override fun importFromClipboard() {
        scope.launch {
            val text = kotlinx.coroutines.withContext(Dispatchers.Main) {
                readClipboardText()
            }
            if (text.isBlank()) {
                appendLog("کلیپ‌بورد خالی است.")
            } else {
                importConfigs(text)
            }
        }
    }

    override fun importConfigs(rawText: String) {
        val textToParse = if (rawText.isBlank()) readClipboardText() else rawText.trim()
        if (textToParse.isBlank()) {
            appendLog("[Import] کلیپ‌بورد خالی است.")
            return
        }
        val singleLine = textToParse.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (singleLine.size == 1 && (singleLine[0].startsWith("http://", true) || singleLine[0].startsWith("https://", true))) {
            addSubscription(singleLine[0], "")
            return
        }
        val extracted = UriConfigCodec.extractConfigUrisFromText(textToParse)
        val parsed = extracted.mapNotNull { u ->
            UriConfigCodec.parseUriToProfileItem(u)
                ?.takeIf { !CleanIpScannerEngine.isSubscriptionAnnouncementOrFakeNode(it) }
        }
        if (parsed.isEmpty()) {
            appendLog("[Import] لینک کانفیگ معتبری در متن ورودی یافت نشد.")
            return
        }
        val existingUris = _profiles.value.map { it.uri.trim() }.toHashSet()
        val fresh = parsed.filter { existingUris.add(it.uri.trim()) }
        if (fresh.isNotEmpty()) {
            val merged = _profiles.value + fresh
            val selIdx = if (_selectedIndex.value in merged.indices) _selectedIndex.value else 0
            _selectedIndex.value = selIdx
            _profiles.value = merged.mapIndexed { idx, it -> it.copy(isSelected = idx == selIdx) }
            saveRepositoryToDisk()
            appendLog("[Import] تعداد ${fresh.size} کانفیگ جدید به مخزن اضافه شد.")
        } else {
            appendLog("[Import] تمام ${parsed.size} کانفیگ قبلاً در مخزن موجود بودند.")
        }
    }


    override fun quickPingConfigs() {
        val current = _profiles.value
        if (current.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            appendLog("[Ping] شروع تست پینگ موازی روی ${current.size} کانفیگ...")
            val sem = Semaphore(24)
            val updated = coroutineScope {
                current.map { item ->
                    async(Dispatchers.IO) {
                        if (CleanIpScannerEngine.isSubscriptionAnnouncementOrFakeNode(item)) {
                            return@async item.copy(pingMs = -1, status = "DEAD")
                        }
                        sem.withPermit {
                            val rawHost = item.host.ifBlank { item.originalHost }.trim()
                            val rtt = if (EnterpriseProtocolEngine.isEnterpriseProtocol(item.protocol)) {
                                EnterpriseProtocolEngine.probeEnterpriseEndpointBlocking(rawHost, item.port, item.protocol, 1300)
                            } else {
                                val ip = cleanIpEngine.resolveUnpoisonedIpv4Blocking(rawHost, 1200).ifBlank { rawHost }
                                cleanIpEngine.fastTcpPingBlocking(ip, item.port, 1100)
                            }
                            if (rtt > 0) {
                                item.copy(pingMs = rtt, status = "VERIFIED")
                            } else {
                                item.copy(pingMs = -1, status = "DEAD")
                            }
                        }
                    }
                }.awaitAll()
            }
            _profiles.value = updated
            saveRepositoryToDisk()
            val aliveCount = updated.count { it.pingMs > 0 }
            appendLog("[Ping] تست پینگ به پایان رسید: $aliveCount از ${updated.size} کانفیگ فعال هستند.")
        }
    }


    override fun sortConfigs(by: String) {
        val list = _profiles.value
        if (list.isEmpty()) return
        val sorted = when (by.lowercase(Locale.ROOT)) {
            "ping" -> list.sortedBy { if (it.pingMs > 0) it.pingMs else Int.MAX_VALUE }
            "group" -> list.sortedWith(compareBy<ProfileItem> { it.groupName.lowercase(Locale.ROOT) }.thenBy { if (it.pingMs > 0) it.pingMs else Int.MAX_VALUE })
            "country" -> list.sortedWith(compareBy<ProfileItem> { it.countryCode }.thenBy { if (it.pingMs > 0) it.pingMs else Int.MAX_VALUE })
            "protocol" -> list.sortedBy { it.protocol.lowercase(Locale.ROOT) }
            else -> list.sortedBy { it.name.lowercase(Locale.ROOT) }
        }
        _profiles.value = sorted
        val selIdx = sorted.indexOfFirst { it.isSelected }
        if (selIdx >= 0) _selectedIndex.value = selIdx
        saveRepositoryToDisk()
        appendLog("[Repo] لیست کانفیگ‌ها بر اساس '$by' مرتب شد.")
    }




    override fun deduplicateConfigs() {
        val current = _profiles.value
        if (current.isEmpty()) return
        val currentSelectedUid = current.getOrNull(_selectedIndex.value)?.uid ?: selectedProfileUidPersist
        val deduped = current.distinctBy { "${it.protocol}|${it.host.lowercase()}|${it.port}|${it.sni.lowercase()}" }
        val removed = current.size - deduped.size
        _profiles.value = deduped
        if (deduped.isNotEmpty()) {
            val newIdx = deduped.indexOfFirst { it.uid == currentSelectedUid }.let { if (it >= 0) it else 0 }
            selectConfig(newIdx)
        } else {
            selectConfig(-1)
        }
        appendLog("Deduplicated repository: removed $removed duplicate(s).")
    }

    override fun removeDeadConfigs() {
        val current = _profiles.value
        if (current.isEmpty()) return
        val currentSelectedUid = current.getOrNull(_selectedIndex.value)?.uid ?: selectedProfileUidPersist
        val kept = current.filterNot { it.status.equals("DEAD", ignoreCase = true) || it.pingMs < 0 }
        val removed = current.size - kept.size
        _profiles.value = kept
        if (kept.isNotEmpty()) {
            val newIdx = kept.indexOfFirst { it.uid == currentSelectedUid }.let { if (it >= 0) it else 0 }
            selectConfig(newIdx)
        } else {
            selectConfig(-1)
        }
        appendLog("Removed $removed dead profile(s).")
    }

    override fun exportConfigs(mode: String, injectEarlyData: Int): String {
        val current = _profiles.value
        val filtered = when (mode.lowercase()) {
            "verified" -> current.filter { it.status == "VERIFIED" || it.cachedVectorId.isNotBlank() }
                .ifEmpty { current }
            "selected" -> listOfNotNull(current.getOrNull(_selectedIndex.value))
            else -> current
        }
        return filtered.joinToString("\n") { item ->
            if (injectEarlyData > 0) {
                UriConfigCodec.injectEarlyDataIntoUri(item.uri, injectEarlyData)
            } else {
                item.uri
            }
        }
    }

    override fun clearAllConfigs() {
        val count = _profiles.value.size
        profileSubOwnerMap.clear()
        _profiles.value = emptyList()
        selectConfig(-1)
        saveRepositoryToDisk()
        appendLog("Cleared all $count profile(s) from repository.")
    }

    override fun deleteConfig(index: Int) {
        val list = _profiles.value.toMutableList()
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        profileSubOwnerMap.remove(removed.uid)
        _profiles.value = list
        if (list.isEmpty()) {
            selectConfig(-1)
        } else {
            selectConfig(_selectedIndex.value.coerceIn(0, list.lastIndex))
        }
        appendLog("Deleted profile: ${removed.name}")
    }

    override fun getConfigEditable(index: Int): EditableConfigFields {
        val item = _profiles.value.getOrNull(index) ?: return EditableConfigFields()
        if (EnterpriseProtocolEngine.isEnterpriseProtocol(item.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(item.uri)) {
            return EnterpriseProtocolEngine.parseEnterpriseFullConfig(item.uri) ?: EditableConfigFields(
                name = item.name,
                protocol = item.protocol.lowercase(Locale.US),
                address = item.host,
                port = item.port,
                sni = item.sni,
                rawUri = item.uri
            )
        }
        return UriConfigCodec.toEditableFields(item)
    }

    override fun saveConfigEditable(index: Int, fields: EditableConfigFields) {
        val existingItem = _profiles.value.getOrNull(index)
        val builtUri = UriConfigCodec.buildUriFromEditableFields(
            fields = fields,
            fallbackRawUri = existingItem?.uri.orEmpty()
        )
        if (builtUri.isBlank()) {
            appendLog("Save config failed: invalid URI or host.")
            return
        }
        val parsed = UriConfigCodec.parseUriToProfileItem(builtUri)
        if (parsed == null) {
            appendLog("Save config failed: could not parse generated URI.")
            return
        }

        val list = _profiles.value.toMutableList()
        val prefVec = fields.preferredVectorId.ifBlank { "AUTO" }
        val finalName = fields.name.ifBlank { parsed.name }
        val country = CountryPaletteRegistry.detectCountry(
            name = finalName,
            host = parsed.host,
            sni = parsed.sni,
            explicitCode = existingItem?.countryCode.takeIf { it != "UN" }.orEmpty()
        )

        if (existingItem != null && index in list.indices) {
            list[index] = parsed.copy(
                uid = existingItem.uid,
                name = finalName,
                preferredVectorId = prefVec,
                cachedVectorId = if (prefVec != "AUTO") prefVec else existingItem.cachedVectorId,
                status = existingItem.status,
                pingMs = existingItem.pingMs,
                isSelected = existingItem.isSelected,
                countryCode = country.code,
                countryName = country.nameFa,
                flagEmoji = country.flagEmoji,
                flagStripeColors = country.stripeColors,
                accentPrimaryColor = country.accentPrimary,
                accentSecondaryColor = country.accentSecondary
            )
            _profiles.value = list
            selectConfig(index)
            appendLog("Updated profile: ${list[index].name}")
        } else {
            val fresh = parsed.copy(
                name = finalName,
                preferredVectorId = prefVec,
                cachedVectorId = if (prefVec != "AUTO") prefVec else "",
                countryCode = country.code,
                countryName = country.nameFa,
                flagEmoji = country.flagEmoji,
                flagStripeColors = country.stripeColors,
                accentPrimaryColor = country.accentPrimary,
                accentSecondaryColor = country.accentSecondary
            )
            list.add(fresh)
            _profiles.value = list
            selectConfig(list.lastIndex)
            appendLog("Added profile: ${fresh.name}")
        }
        saveRepositoryToDisk()
        val savedItem = _profiles.value.getOrNull(_selectedIndex.value)
        if (savedItem != null) {
            triggerInstantGeoLocationProbes(listOf(savedItem), allowMicroTunnelForCdn = true)
        }
    }

    private fun normalizeSubscriptionUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = java.net.URI(trimmed)
            val scheme = (uri.scheme ?: "https").lowercase(Locale.US)
            val host = (uri.host ?: "").lowercase(Locale.US)
            if (host.isEmpty()) return trimmed.substringBefore("#").trimEnd('/')

            // Remove default port (:443 for https, :80 for http)
            val portPart = when {
                uri.port == -1 -> ""
                scheme == "https" && uri.port == 443 -> ""
                scheme == "http" && uri.port == 80 -> ""
                else -> ":${uri.port}"
            }

            // Preserve exact path case (subscription tokens are often case-sensitive!), strip trailing /
            val rawPath = uri.rawPath.orEmpty()
            val cleanPath = if (rawPath.length > 1) rawPath.trimEnd('/') else if (rawPath == "/") "" else rawPath

            // Drop utm_* tracking params & sort remaining query params deterministically; drop #fragment
            val rawQuery = uri.rawQuery.orEmpty()
            val cleanQuery = if (rawQuery.isBlank()) {
                ""
            } else {
                rawQuery.split("&")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .filterNot { param ->
                        val k = param.substringBefore("=").lowercase(Locale.US)
                        k.startsWith("utm_")
                    }
                    .sorted()
                    .joinToString("&")
            }

            buildString {
                append(scheme).append("://").append(host).append(portPart).append(cleanPath)
                if (cleanQuery.isNotEmpty()) append("?").append(cleanQuery)
            }
        } catch (_: Throwable) {
            trimmed.substringBefore("#").trimEnd('/')
        }
    }

    private fun extractSubHostLabel(rawUrl: String): String {
        return try {
            java.net.URI(rawUrl.trim()).host?.removePrefix("www.").orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    override fun addSubscription(url: String, title: String) {
        upsertSubscriptionsBatch(url, title, "")
    }

    override fun upsertSubscriptionsBatch(
        rawUrls: String,
        title: String,
        userAgent: String
    ): SubUpsertResult {
        val extractedUrls = rawUrls.lineSequence()
            .flatMap { line -> line.split(" ", "\t", ",").asSequence() }
            .map { it.trim() }
            .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            .toList()

        if (extractedUrls.isEmpty()) {
            return SubUpsertResult(summary = "لینک اشتراک معتبری یافت نشد.")
        }

        val current = _subscriptions.value.toMutableList()
        var addedCount = 0
        var updatedCount = 0
        var targetId = ""
        val idsToRefresh = ArrayList<String>()
        val cleanUa = userAgent.trim()

        for (rawUrl in extractedUrls) {
            val normUrl = normalizeSubscriptionUrl(rawUrl)
            if (normUrl.isBlank()) continue
            val hostLabel = extractSubHostLabel(rawUrl)
            val shortHost = hostLabel.substringBefore(".").replaceFirstChar { it.uppercase() }

            val existingIdx = current.indexOfFirst { sub ->
                val subNorm = sub.urlNormalized.ifBlank { normalizeSubscriptionUrl(sub.url) }
                subNorm == normUrl
            }

            if (existingIdx >= 0) {
                val old = current[existingIdx]
                val keptTitle = if (extractedUrls.size == 1 && title.trim().isNotEmpty()) title.trim() else old.title
                val keptUa = if (cleanUa.isNotEmpty()) cleanUa else old.userAgent
                val refreshed = old.copy(
                    title = keptTitle,
                    url = rawUrl,
                    urlNormalized = normUrl,
                    userAgent = keptUa,
                    updatedAt = nowTime()
                )
                current[existingIdx] = refreshed
                updatedCount++
                if (targetId.isEmpty()) targetId = refreshed.id
                idsToRefresh.add(refreshed.id)
            } else {
                // Free duplicate titles allowed: NEVER force-rename user's chosen title!
                val chosenTitle = title.trim().ifBlank {
                    if (shortHost.isNotEmpty()) shortHost else "Subscription"
                }
                val newId = "sub-${System.currentTimeMillis()}-${addedCount + 1}"
                val item = SubscriptionItem(
                                id = newId,
                                title = chosenTitle,
                                url = rawUrl,
                                updatedAt = nowTime(),
                    urlNormalized = normUrl,
                    userAgent = cleanUa,
                    autoUpdate = true,
                    enabled = true,
                    profileCount = 0
                )
                current.add(item)
                addedCount++
                if (targetId.isEmpty()) targetId = newId
                idsToRefresh.add(newId)
            }
        }

        _subscriptions.value = current
        saveSubscriptionsToDisk()

        val summary = when {
            extractedUrls.size == 1 && updatedCount == 1 -> "این ساب قبلاً اضافه شده، به‌روزرسانی شد."
            extractedUrls.size == 1 && addedCount == 1 -> "اشتراک اضافه شد؛ در حال دریافت کانفیگ‌ها..."
            addedCount > 0 && updatedCount > 0 -> "$addedCount ساب اضافه شد، $updatedCount تا از قبل بود (به‌روزرسانی شد)."
            addedCount > 0 -> "$addedCount ساب جدید اضافه شد؛ در حال دریافت..."
            updatedCount > 0 -> "$updatedCount ساب از قبل موجود بود و به‌روزرسانی شد."
            else -> "تغییری اعمال نشد."
        }
        appendLog("[Sub] $summary")

        if (idsToRefresh.size == 1) {
            refreshSubscriptionById(idsToRefresh.first())
        } else if (idsToRefresh.isNotEmpty()) {
            refreshSubscriptionsInternal(onlyGroupTitle = null, onlySubIds = idsToRefresh.toSet())
        }

        return SubUpsertResult(
            addedCount = addedCount,
            updatedCount = updatedCount,
            targetSubId = targetId,
            summary = summary
        )
    }

    override fun updateSubscriptionItem(
        subId: String,
        title: String,
        url: String,
        userAgent: String,
        autoUpdate: Boolean,
        enabled: Boolean
    ): SubUpsertResult {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return SubUpsertResult(summary = "لینک اشتراک نمی‌تواند خالی باشد.")
        val normUrl = normalizeSubscriptionUrl(cleanUrl)
        val current = _subscriptions.value.toMutableList()
        val idx = current.indexOfFirst { it.id == subId }
        if (idx < 0) return SubUpsertResult(summary = "اشتراک مورد نظر پیدا نشد.")

        // Check if edited URL collides with ANOTHER existing subscription's normalized URL
        val dupIdx = current.indexOfFirst { other ->
            other.id != subId && other.urlNormalized.ifBlank { normalizeSubscriptionUrl(other.url) } == normUrl
        }
        val old = current[idx]
        val finalTitle = title.trim().ifBlank { old.title.ifBlank { extractSubHostLabel(cleanUrl).ifBlank { "Subscription" } } }

        if (dupIdx >= 0) {
            val target = current[dupIdx].copy(
                title = finalTitle,
                url = cleanUrl,
                urlNormalized = normUrl,
                userAgent = userAgent.trim(),
                autoUpdate = autoUpdate,
                enabled = enabled,
                updatedAt = nowTime()
            )
            current[dupIdx] = target
            current.removeAt(idx)
            _subscriptions.value = current
            saveSubscriptionsToDisk()
            if (enabled) refreshSubscriptionById(target.id)
            return SubUpsertResult(
                updatedCount = 1,
                targetSubId = target.id,
                summary = "این لینک قبلاً در لیست بود؛ با ساب موجود ادغام و به‌روزرسانی شد."
            )
        }

        val updated = old.copy(
            title = finalTitle,
            url = cleanUrl,
            urlNormalized = normUrl,
            userAgent = userAgent.trim(),
            autoUpdate = autoUpdate,
            enabled = enabled,
            updatedAt = nowTime()
        )
        current[idx] = updated
        _subscriptions.value = current
        saveSubscriptionsToDisk()

        // Update groupName on profiles if title changed and no other sub shares old title
        if (!old.title.equals(finalTitle, ignoreCase = false)) {
            val otherSharesOld = current.any { it.id != subId && it.title.equals(old.title, ignoreCase = true) }
            if (!otherSharesOld) {
                _profiles.update { list ->
                    list.map { p -> if (p.groupName.equals(old.title, ignoreCase = true)) p.copy(groupName = finalTitle) else p }
                }
                saveRepositoryToDisk()
            }
        }
        if (enabled) refreshSubscriptionById(subId)
        appendLog("[Sub] تنظیمات اشتراک '$finalTitle' ذخیره شد.")
        return SubUpsertResult(updatedCount = 1, targetSubId = subId, summary = "تنظیمات اشتراک ذخیره و به‌روزرسانی شد.")
    }

    override fun refreshSubscriptionById(subId: String) {
        refreshSubscriptionsInternal(onlyGroupTitle = null, onlySubIds = setOf(subId))
    }

    override fun deleteSubscriptionById(subId: String) {
        val idx = _subscriptions.value.indexOfFirst { it.id == subId }
        if (idx >= 0) deleteSubscription(idx)
    }




    override fun refreshSubscriptions() {
        refreshSubscriptionsInternal(onlyGroupTitle = null)
    }

    override fun refreshSingleSubscription(groupTitle: String) {
        refreshSubscriptionsInternal(onlyGroupTitle = groupTitle.trim().takeIf { it.isNotEmpty() && it != "ALL" })
    }

    private fun refreshSubscriptionsInternal(onlyGroupTitle: String?, onlySubIds: Set<String>? = null) {
        val rawSubs = _subscriptions.value
        if (rawSubs.isEmpty()) {
            appendLog("[Sub] هیچ لینک اشتراکی ثبت نشده است.")
            return
        }
        // Keep user titles completely free; ensure urlNormalized is populated for every record
        val dedupedSubs = rawSubs.map { s ->
            val norm = s.urlNormalized.ifBlank { normalizeSubscriptionUrl(s.url) }
            s.copy(urlNormalized = norm)
        }
        _subscriptions.value = dedupedSubs

        scope.launch(Dispatchers.IO) {
            var totalFetched = 0
            val updatedProfiles = _profiles.value.toMutableList()
            val updatedSubs = dedupedSubs.toMutableList()

            for ((sIdx, sub) in dedupedSubs.withIndex()) {
                val grpTitle = sub.title.trim().ifBlank { "Subscription" }
                if (onlySubIds != null && sub.id !in onlySubIds) {
                    continue
                }
                if (onlySubIds == null && onlyGroupTitle != null && !grpTitle.equals(onlyGroupTitle, ignoreCase = true)) {
                    continue
                }
                if (onlySubIds == null && onlyGroupTitle == null && (!sub.enabled || !sub.autoUpdate)) {
                    continue
                }
                try {
                    val host = try { java.net.URI(sub.url).host.orEmpty() } catch (_: Throwable) { "" }
                    val resolvedIp = if (host.isNotEmpty()) cleanIpEngine.resolveUnpoisonedIpv4Blocking(host, 1800) else ""
                    val clientBuilder = OkHttpClient.Builder()
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(12, TimeUnit.SECONDS)
                        .followRedirects(true)
                        .followSslRedirects(true)
                    if (resolvedIp.isNotEmpty() && !CleanIpScannerEngine.isPoisonedIranIp(resolvedIp)) {
                        clientBuilder.dns(object : okhttp3.Dns {
                            override fun lookup(hostname: String): List<java.net.InetAddress> {
                                return try {
                                    if (hostname.equals(host, ignoreCase = true)) {
                                        listOf(java.net.InetAddress.getByAddress(hostname, java.net.InetAddress.getByName(resolvedIp).address))
                                    } else {
                                        java.net.InetAddress.getAllByName(hostname).toList()
                                    }
                                } catch (_: Throwable) {
                                    java.net.InetAddress.getAllByName(hostname).toList()
                                }
                            }
                        })
                    }
                    val req = Request.Builder()
                        .url(sub.url)
                        .header("User-Agent", sub.userAgent.trim().ifBlank { "v2rayNG/1.8.38" })
                        .header("Accept", "*/*")
                        .get()
                        .build()

                    var rawBody = ""
                    try {
                        clientBuilder.build().newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                rawBody = resp.body?.string().orEmpty()
                            }
                        }
                    } catch (e: Throwable) {
                        appendLog("[Sub] خطا در دریافت '$grpTitle': ${e.javaClass.simpleName}")
                    }

                    if (rawBody.isNotBlank()) {
                        val uris = UriConfigCodec.extractConfigUrisFromText(rawBody)
                        val parsedGroupItems = uris.mapNotNull { u ->
                            UriConfigCodec.parseUriToProfileItem(u)
                                ?.takeIf { !CleanIpScannerEngine.isSubscriptionAnnouncementOrFakeNode(it) }
                                ?.copy(groupName = grpTitle)
                        }

                        if (parsedGroupItems.isNotEmpty()) {
                            updatedProfiles.removeAll { it.groupName.equals(grpTitle, ignoreCase = true) }

                            val incomingUris = parsedGroupItems.map { it.uri.trim() }.toSet()
                            val preservedStats = updatedProfiles.filter { it.uri.trim() in incomingUris }.associateBy { it.uri.trim() }
                            updatedProfiles.removeAll { it.uri.trim() in incomingUris }

                            for (newItem in parsedGroupItems) {
                                val old = preservedStats[newItem.uri.trim()]
                                if (old != null) {
                                    updatedProfiles.add(
                                        newItem.copy(
                                            pingMs = old.pingMs,
                                            status = old.status,
                                            cachedVectorId = old.cachedVectorId,
                                            isSelected = old.isSelected,
                                            groupName = grpTitle
                                        )
                                    )
                                } else {
                                    updatedProfiles.add(newItem.copy(groupName = grpTitle))
                                }
                            }

                            totalFetched += parsedGroupItems.size
                            updatedSubs[sIdx] = sub.copy(updatedAt = nowTime(), profileCount = parsedGroupItems.size)
                            appendLog("[Sub] اشتراک '$grpTitle' بروزرسانی شد: ${parsedGroupItems.size} کانفیگ در گروه '$grpTitle' قرار گرفت.")
                        }
                    }
                } catch (e: Throwable) {
                    appendLog("[Sub] خطا در پردازش اشتراک '$grpTitle': ${e.message}")
                }
            }

            _subscriptions.value = updatedSubs
            _profiles.value = updatedProfiles
            saveSubscriptionsToDisk()
            saveRepositoryToDisk()
            appendLog("[Sub] بروزرسانی تکمیل شد (تعداد دریافتی: $totalFetched کانفیگ).")
        }
    }



    override fun deleteSubscription(index: Int) {
        val current = _subscriptions.value.toMutableList()
        if (index !in current.indices) return
        val removed = current.removeAt(index)
        _subscriptions.value = current
        val otherSubSharesTitle = current.any { it.title.trim().equals(removed.title.trim(), ignoreCase = true) }
        if (!otherSubSharesTitle) {
            _profiles.update { list ->
                list.filterNot { it.groupName.equals(removed.title.trim(), ignoreCase = true) }
            }
        }
        saveSubscriptionsToDisk()
        saveRepositoryToDisk()
        appendLog("[Sub] اشتراک '${removed.title}' و کانفیگ‌های مربوط به آن حذف شدند.")
    }


    private suspend fun syncAllSubscriptionsSuspend(): Int {
        val subs = _subscriptions.value
        if (subs.isEmpty()) return 0
        var total = 0
        for (sub in subs) {
            total += syncSingleSubscriptionSuspend(sub.id)
        }
        return total
    }

    private suspend fun syncSingleSubscriptionSuspend(subId: String): Int = withContext(Dispatchers.IO) {
        val sub = _subscriptions.value.firstOrNull { it.id == subId } ?: return@withContext 0
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        return@withContext try {
            val req = Request.Builder()
                .url(sub.url)
                .header("User-Agent", "Alan-RIP-DPI-Android/1.0.0 ClashMeta v2rayNG")
                .get()
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    appendLog("Subscription HTTP ${resp.code}: ${sub.title}")
                    return@withContext 0
                }
                resp.body?.string().orEmpty()
            }

            val uris = UriConfigCodec.extractConfigLinesFromSubscriptionBody(body)
            val parsed = uris.mapNotNull { UriConfigCodec.parseUriToProfileItem(it) }
            val existingByUri = _profiles.value.associateBy { it.uri }

            val mergedSubItems = parsed.map { fresh ->
                val prev = existingByUri[fresh.uri]
                val finalItem = if (prev != null) {
                    val country = if (prev.countryCode != "UN") {
                        CountryPaletteRegistry.resolveByCode(prev.countryCode)
                    } else {
                        CountryPaletteRegistry.detectCountry(fresh.name, fresh.host, fresh.sni)
                    }
                    fresh.copy(
                        uid = prev.uid,
                        status = prev.status,
                        pingMs = prev.pingMs,
                        cachedVectorId = prev.cachedVectorId,
                        preferredVectorId = prev.preferredVectorId,
                        countryCode = country.code,
                        countryName = country.nameFa,
                        flagEmoji = country.flagEmoji,
                        flagStripeColors = country.stripeColors,
                        accentPrimaryColor = country.accentPrimary,
                        accentSecondaryColor = country.accentSecondary
                    )
                } else {
                    fresh
                }
                profileSubOwnerMap[finalItem.uid] = sub.id
                finalItem
            }

            val nonSubItems = _profiles.value.filterNot { profileSubOwnerMap[it.uid] == sub.id }
            val combined = (nonSubItems + mergedSubItems).distinctBy { it.uri }
            _profiles.value = combined

            if (combined.isNotEmpty()) {
                val idx = combined.indexOfFirst { it.uid == selectedProfileUidPersist }
                selectConfig(if (idx >= 0) idx else _selectedIndex.value.coerceIn(0, combined.lastIndex))
            }

            val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            _subscriptions.update { list ->
                list.map { item ->
                    if (item.id == sub.id) {
                        item.copy(updatedAt = "$stamp (${mergedSubItems.size})")
                    } else {
                        item
                    }
                }
            }

            saveRepositoryToDisk()
            saveSubscriptionsToDisk()
            appendLog("Synced '${sub.title}': ${mergedSubItems.size} server(s).")
            triggerInstantGeoLocationProbes(mergedSubItems.filter { it.countryCode == "UN" }.take(25), allowMicroTunnelForCdn = false)
            mergedSubItems.size
        } catch (e: Throwable) {
            appendLog("Subscription sync failed (${sub.title}): ${e.javaClass.simpleName}")
            0
        } finally {
            client.connectionPool.evictAll()
        }
    }

    override fun updateSettings(newSettings: EngineSettings) {
        val prev = _settings.value
        _settings.value = newSettings
        saveSettingsToDisk()

        val bridge = liveBridge
        if (bridge != null) {
            val targetVec = if (!newSettings.autoPilot) {
                VectorCatalog.findVector(newSettings.manualVectorId)
            } else {
                bridge.getCurrentVector()
            }
            bridge.updateVector(
                vector = targetVec,
                customStride = newSettings.forwardStrideBytes,
                jitterBytes = newSettings.strideJitterBytes
            )
            if (prev.autoPilot != newSettings.autoPilot || prev.manualVectorId != newSettings.manualVectorId) {
                bridge.dropActiveConnections()
                _telemetry.update {
                    it.copy(
                        activeVectorId = targetVec.vectorId,
                        activeVectorName = targetVec.codeName
                    )
                }
                appendLog("Live bridge vector switched to ${targetVec.vectorId}")
            }
        }
    }

    override fun updateSettings(patch: Map<String, Any>) {
        var cur = _settings.value
        for ((k, v) in patch) {
            when (k) {
                "autoPilot" -> cur = cur.copy(autoPilot = v as? Boolean ?: cur.autoPilot)
                "applyDpiOnUserAuto" -> {
                    val en = v as? Boolean ?: (v.toString().toBooleanStrictOrNull() ?: !cur.applyDpiOnUserAuto)
                    cur = cur.copy(applyDpiOnUserAuto = en)
                    appendLog(if (en) "[Mode] حالت اتصال شخصی: متد ضد DPI فعال شد." else "[Mode] حالت اتصال شخصی: حالت خالص (Raw) بدون متد فعال شد.")
                }
                "requireYoutube6s" -> cur = cur.copy(requireYoutube6s = v as? Boolean ?: cur.requireYoutube6s)
                "verifyUploadStream" -> cur = cur.copy(verifyUploadStream = v as? Boolean ?: cur.verifyUploadStream)
                "selfHealingWatchdog" -> cur = cur.copy(selfHealingWatchdog = v as? Boolean ?: cur.selfHealingWatchdog)
                "engineMode" -> {
                    val em = v.toString()
                    val isManualEm = em.equals("manual", ignoreCase = true) || em.equals("manual_lock", ignoreCase = true)
                    cur = cur.copy(engineMode = em, methodLocked = isManualEm)
                    liveBridge?.setMethodLocked(isManualEm)
                }
                "fragmentEnabled" -> cur = cur.copy(fragmentEnabled = v as? Boolean ?: cur.fragmentEnabled)
                "fragmentPackets" -> cur = cur.copy(fragmentPackets = v.toString())
                "fragmentLength" -> cur = cur.copy(fragmentLength = v.toString())
                "fragmentInterval" -> cur = cur.copy(fragmentInterval = v.toString())
                "fingerprint" -> cur = cur.copy(fingerprint = UriConfigCodec.sanitizeFingerprint(v.toString())) // ALAN_V290_P1:sanitize_patch_fp
                "alpnOverride" -> cur = cur.copy(alpnOverride = v.toString())
                "wsEarlyData" -> cur = cur.copy(wsEarlyData = (v as? Number)?.toInt() ?: cur.wsEarlyData)
                "muxEnabled" -> cur = cur.copy(muxEnabled = v as? Boolean ?: cur.muxEnabled)
                "muxConcurrency" -> cur = cur.copy(muxConcurrency = (v as? Number)?.toInt() ?: cur.muxConcurrency)
                "manualVectorId" -> {
                    val mv = v.toString().trim()
                    val lockNow = mv.isNotBlank() && !mv.equals("AUTO", ignoreCase = true)
                    cur = cur.copy(
                        manualVectorId = if (lockNow) mv else "AUTO",
                        methodLocked = lockNow,
                        engineMode = if (lockNow) "manual_lock" else if (cur.engineMode == "manual_lock") "auto_hybrid" else cur.engineMode
                    )
                    liveBridge?.setMethodLocked(lockNow)
                }
                "finalmaskEnabled" -> {
                    val en = (v as? Boolean) ?: v.toString().toBoolean()
                    cur = cur.copy(finalmaskEnabled = en)
                    liveBridge?.setFinalmask(en, cur.finalmaskJson)
                }
                "finalmaskJson" -> {
                    val fj = v.toString().trim()
                    cur = cur.copy(finalmaskJson = fj)
                    liveBridge?.setFinalmask(cur.finalmaskEnabled, fj)
                }
                "warmPoolMode" -> {
                    val wm = v.toString().trim().uppercase(Locale.US).takeIf { it in setOf("AUTO", "FAST", "OFF") } ?: "AUTO"
                    cur = cur.copy(warmPoolMode = wm)
                    liveBridge?.setWarmPoolMode(wm)
                }
                "methodLocked" -> {
                    val lk = v as? Boolean ?: cur.methodLocked
                    cur = cur.copy(methodLocked = lk)
                    liveBridge?.setMethodLocked(lk)
                }
                "forwardStrideBytes" -> cur = cur.copy(forwardStrideBytes = (v as? Number)?.toInt() ?: cur.forwardStrideBytes)
                "strideJitterBytes" -> cur = cur.copy(strideJitterBytes = (v as? Number)?.toInt() ?: cur.strideJitterBytes)
                "tunMtu" -> cur = cur.copy(tunMtu = (v as? Number)?.toInt() ?: cur.tunMtu)
                "tunDns" -> cur = cur.copy(tunDns = v.toString())
                "socksPort" -> cur = cur.copy(socksPort = (v as? Number)?.toInt() ?: cur.socksPort)
                "httpPort" -> cur = cur.copy(httpPort = (v as? Number)?.toInt() ?: cur.httpPort)
                "darkTheme" -> cur = cur.copy(darkTheme = v as? Boolean ?: cur.darkTheme)
                "lastActiveTab" -> cur = cur.copy(lastActiveTab = (v as? Number)?.toInt() ?: cur.lastActiveTab)
                "subnetsRepoUrl" -> cur = cur.copy(subnetsRepoUrl = v.toString())
                "autoCleanIpForCf" -> cur = cur.copy(autoCleanIpForCf = v as? Boolean ?: cur.autoCleanIpForCf)
                "preferredAutoCountry" -> cur = cur.copy(preferredAutoCountry = v.toString())
                "preferredAutoTransport" -> cur = cur.copy(preferredAutoTransport = v.toString())
                "autoRenameOnScan" -> cur = cur.copy(autoRenameOnScan = v as? Boolean ?: cur.autoRenameOnScan)
                "tunnelMode" -> cur = cur.copy(tunnelMode = v.toString())
                "proxyOnlyMode" -> cur = cur.copy(proxyOnlyMode = v as? Boolean ?: cur.proxyOnlyMode)
                "xrayDnsChainMode" -> cur = cur.copy(xrayDnsChainMode = v as? Boolean ?: cur.xrayDnsChainMode)
                    "preferredAutoUserGroup" -> cur = cur.copy(preferredAutoUserGroup = (v as? String)?.trim()?.ifBlank { "ALL" } ?: cur.preferredAutoUserGroup)
                    "themePreset" -> cur = cur.copy(themePreset = (v as? String)?.trim()?.ifBlank { "GOLD_OBSIDIAN" } ?: cur.themePreset)
                    "customAccentHex" -> cur = cur.copy(customAccentHex = (v as? String)?.trim() ?: cur.customAccentHex)
                    "glassStyleLevel" -> cur = cur.copy(glassStyleLevel = ((v as? Number)?.toInt() ?: cur.glassStyleLevel).coerceIn(0, 2))
                    "themeToneIntensity" -> cur = cur.copy(themeToneIntensity = ((v as? Number)?.toFloat() ?: cur.themeToneIntensity).coerceIn(0f, 1f))
                    "themeBorderIntensity" -> cur = cur.copy(themeBorderIntensity = ((v as? Number)?.toFloat() ?: cur.themeBorderIntensity).coerceIn(0f, 1f))
                    "themeNeuDepth" -> cur = cur.copy(themeNeuDepth = ((v as? Number)?.toFloat() ?: cur.themeNeuDepth).coerceIn(0f, 1f))
                    "themeGlassAmount" -> cur = cur.copy(themeGlassAmount = ((v as? Number)?.toFloat() ?: cur.themeGlassAmount).coerceIn(0f, 1f))
                    "themeSyncConnectColor" -> cur = cur.copy(themeSyncConnectColor = v as? Boolean ?: cur.themeSyncConnectColor)
                "activeDohUrl" -> cur = cur.copy(activeDohUrl = v.toString())
                "autoConnectSource" -> cur = cur.copy(autoConnectSource = v.toString())
                "splitTunnelMode" -> cur = cur.copy(splitTunnelMode = v.toString())
                "splitTunnelPackagesCsv" -> cur = cur.copy(splitTunnelPackagesCsv = v.toString())
                "routingMode" -> cur = cur.copy(routingMode = v.toString())
                "domainStrategy" -> cur = cur.copy(domainStrategy = v.toString())
                "blockAds" -> cur = cur.copy(blockAds = v as? Boolean ?: cur.blockAds)
                "blockQuic" -> cur = cur.copy(blockQuic = v as? Boolean ?: cur.blockQuic)
                "enableSniffing" -> cur = cur.copy(enableSniffing = v as? Boolean ?: cur.enableSniffing)
                "remoteDns" -> cur = cur.copy(remoteDns = v.toString())
                "domesticDns" -> cur = cur.copy(domesticDns = v.toString())
                "fallbackDns" -> cur = cur.copy(fallbackDns = v.toString())
                "dnsQueryStrategy" -> cur = cur.copy(dnsQueryStrategy = v.toString())
                "disableDnsCache" -> cur = cur.copy(disableDnsCache = v as? Boolean ?: cur.disableDnsCache)
                "customDirectDomains" -> cur = cur.copy(customDirectDomains = v.toString())
                "customProxyDomains" -> cur = cur.copy(customProxyDomains = v.toString())
                "customBlockedDomains" -> cur = cur.copy(customBlockedDomains = v.toString())
                "deepLogEnabled" -> cur = cur.copy(deepLogEnabled = v as? Boolean ?: cur.deepLogEnabled)
                "memoryAuditIntervalMin" -> {
                    val m = ((v as? Number)?.toInt() ?: cur.memoryAuditIntervalMin).coerceIn(5, 120)
                    AlanHardwareProfiler.auditIntervalMinutes = m
                    cur = cur.copy(memoryAuditIntervalMin = m)
                }
            }
        }
        _settings.value = cur
        saveSettingsToDisk()
    }

    override fun getVectors(): List<VectorSpec> {
        return VectorCatalog.VECTOR_REGISTRY.map { vec ->
            VectorSpec(id = vec.vectorId, name = "${vec.vectorId} — ${vec.codeName}")
        }
    }

    override fun startScanner(
        mode: String,
        targetIndex: Int,
        autoConnect: Boolean,
        pruneDead: Boolean
    ) {
        val scanGen = scanGeneration.incrementAndGet()
        scannerJob?.cancel()
        scannerJob = scope.launch {
            if (mode.equals("full_repository", ignoreCase = true)) {
                runFullRepositoryScan(scanGen, autoConnect, pruneDead)
            } else {
                runActiveProfileVectorScan(scanGen, targetIndex, autoConnect)
            }
        }
    }

    override fun stopScanner() {
        NativeOobBridge.stopEnterpriseRawInCCore()
        scanGeneration.incrementAndGet()
        scannerJob?.cancel()
        scannerJob = null
        _scanState.update {
            it.copy(
                isRunning = false,
                summary = "اسکن متوقف شد"
            )
        }
        appendLog("Scanner stopped.")
    }







    override fun applyScannedVector(
        vectorId: String,
        targetIndex: Int,
        endpoint: String,
        autoConnect: Boolean
    ) {
        val current = _profiles.value.toMutableList()
        if (current.isEmpty()) return
        val safeIdx = (if (targetIndex in current.indices) targetIndex else _selectedIndex.value).coerceIn(current.indices)
        val baseProf = current[safeIdx]
        val epHost = endpoint.substringBefore(":").trim()
        val cleanVecId = vectorId.trim().ifBlank { "VEC-21" }

        val updatedProf = if (
            epHost.isNotEmpty() &&
            epHost != baseProf.host &&
            epHost != baseProf.originalHost &&
            !CleanIpScannerEngine.isPoisonedIranIp(epHost) &&
            cleanIpEngine.isCloudflareEdgeProfile(baseProf)
        ) {
            cleanIpEngine.buildProfileWithCleanIp(
                baseProf,
                com.alan.ripdpi.ui.CleanIpHit(ip = epHost, port = baseProf.port, latencyMs = baseProf.pingMs.coerceAtLeast(1), colo = "CF"),
                0
            )?.copy(
                uid = baseProf.uid,
                name = baseProf.name,
                preferredVectorId = cleanVecId,
                cachedVectorId = cleanVecId,
                status = "VERIFIED",
                isSelected = true
            ) ?: baseProf.copy(
                preferredVectorId = cleanVecId,
                cachedVectorId = cleanVecId,
                status = "VERIFIED",
                isSelected = true
            )
        } else {
            baseProf.copy(
                preferredVectorId = cleanVecId,
                cachedVectorId = cleanVecId,
                status = "VERIFIED",
                isSelected = true
            )
        }

        current[safeIdx] = updatedProf
        _profiles.value = current
        selectConfig(safeIdx)
        saveRepositoryToDisk()
        appendLog("[Lab] Pinned $cleanVecId onto '${updatedProf.name}' (old cache cleared).")

        if (autoConnect) {
            if (_engineState.value == EngineState.CONNECTED || _telemetry.value.isConnecting || _telemetry.value.isConnected) {
                disconnectTunnel()
            }
            startSmartConnect()
        }
    }



    override fun applyVectorToAllConfigs(vectorId: String, endpoint: String) {
        val current = _profiles.value
        if (current.isEmpty()) return
        _profiles.value = current.map { item ->
            if (item.protocol.equals("SHADOWSOCKS", ignoreCase = true)) {
                item
            } else {
                item.copy(cachedVectorId = vectorId, preferredVectorId = vectorId)
            }
        }
        saveRepositoryToDisk()
        appendLog("Applied vector $vectorId across ${current.size} profile(s).")
    }

    override fun connectScannedProfile(
        targetIndex: Int,
        boundVector: String,
        endpoint: String
    ) {
        val list = _profiles.value.toMutableList()
        if (targetIndex !in list.indices) return
        if (boundVector.isNotBlank()) {
            val cur = list[targetIndex]
            list[targetIndex] = cur.copy(
                cachedVectorId = boundVector,
                preferredVectorId = boundVector
            )
            _profiles.value = list
            saveRepositoryToDisk()
        }
        // CRITICAL: Never trigger autoReconnect inside selectConfigInternal (eliminates StackOverflowError crash!)
        selectConfigInternal(targetIndex, autoReconnectIfConnected = false)
        startSmartConnect()
    }

    override fun autoDetectBestMethod() {
        if (_isFindingBestMethod.value) {
            bestMethodJob?.cancel()
            bestMethodJob = null
            _isFindingBestMethod.value = false
            _autoMethodStatus.value = "جستجوی متد متوقف شد."
            return
        }
        bestMethodJob?.cancel()
        bestMethodJob = scope.launch {
            _isFindingBestMethod.value = true
            _autoMethodStatus.value = "در حال آماده‌سازی تست متدها..."
            try {
                pipelineMutex.withLock {
                    val candidateProfile: ProfileItem? = _profiles.value.getOrNull(
                        _selectedIndex.value.coerceAtLeast(0)
                    ) ?: _profiles.value.firstOrNull() ?: syncInternalOfficialAutoPoolSuspend().firstOrNull()

                    val targetProfile = candidateProfile ?: run {
                        _autoMethodStatus.value = "ابتدا یک کانفیگ در بخش کانفیگ‌ها اضافه کنید."
                        return@withLock
                    }

                    if (_engineState.value == EngineState.CONNECTED) {
                        teardownActiveRuntime()
                        _engineState.value = EngineState.DISCONNECTED
                        _telemetry.update { it.copy(uiPhase = "IDLE", isConnected = false, isConnecting = false) }
                    }

                    val cfg = _settings.value
                    val session = try {
                        UriConfigCodec.compileXraySession(targetProfile, cfg, 0, 0, 0, forceLogSilent = true)
                    } catch (e: Throwable) {
                        _autoMethodStatus.value = "خطا در کانفیگ انتخابی: ${e.message}"
                        return@withLock
                    }

                    val vectors = VectorCatalog.VECTOR_REGISTRY.filter { it.vectorId != "VEC-00" && it.family != "TLS13_PAD" } + // ALAN_V301:autodetect_no_tls13_pad
                        listOfNotNull(VectorCatalog.VECTOR_REGISTRY.firstOrNull { it.vectorId == "VEC-00" })

                    val bridge = FullDuplexMutatorBridge(
                        listenPort = session.bridgePort,
                        initialRemoteHost = session.remoteHost,
                        initialRemotePort = session.remotePort,
                        initialVector = vectors.first(),
                        initialCustomStride = cfg.forwardStrideBytes,
                        initialJitterBytes = cfg.strideJitterBytes,
                        protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
                    )

                    var bestId = ""
                    var bestMs = Long.MAX_VALUE

                    try {
                        bridge.start()
                        if (!xrayCoreManager.startCore(session.configJson)) {
                            _autoMethodStatus.value = "خطا در اجرای هسته Xray"
                            return@withLock
                        }
                        delay(150L)

                        for ((idx, vec) in vectors.withIndex()) {
                            if (!isActive) break
                            _autoMethodStatus.value = "تست ${vec.vectorId} (${idx + 1} از ${vectors.size})..."
                            bridge.updateVector(vec, cfg.forwardStrideBytes, cfg.strideJitterBytes)
                            bridge.dropActiveConnections()

                            delay(40L)
                            val probe = TunnelStreamVerifier.fastProbe(session.httpPort, 3800L)
                            // Continue testing remaining vectors even on 502/503
                            if (probe.ok && probe.latencyMs < bestMs) {
                                bestMs = probe.latencyMs
                                bestId = vec.vectorId
                                if (bestMs <= 320L && idx >= 3) break
                            }
                        }
                    } finally {
                        xrayCoreManager.stopCore()
                        bridge.stop()
                    }

                    if (bestId.isNotEmpty()) {
                        updateSettings(_settings.value.copy(manualVectorId = bestId))
                        updateProfileStatus(targetProfile.uid, bestId, bestMs.toInt(), "VERIFIED")
                        _autoMethodStatus.value = "بهترین متد انتخاب شد: $bestId (${bestMs} ms)"
                        saveSettingsToDisk()
                        appendLog("Auto-selected best method in settings: $bestId (${bestMs}ms)")
                    } else {
                        _autoMethodStatus.value = "متد فعالی روی این کانفیگ پاسخ نداد."
                    }
                }
            } finally {
                _isFindingBestMethod.value = false
            }
        }
    }

    private data class EffectiveEndpoint(
        val connectHost: String,
        val connectPort: Int,
        val tcpRttMs: Int,
        val cleanIpApplied: Boolean
    )

    private suspend fun resolveEffectiveEndpointForProfile(
        profile: ProfileItem,
        allowAutoCleanIp: Boolean = _settings.value.autoCleanIpForCf
    ): EffectiveEndpoint? = withContext(Dispatchers.IO) {
        val port = profile.port.coerceIn(1, 65535)
        val rawHost = profile.host.trim()
        val isCfEdge = cleanIpEngine.isCloudflareEdgeProfile(profile)

        // 1. Try direct TCP if not a poisoned IP
        val sysIp = try {
            InetAddress.getAllByName(rawHost)
                .firstOrNull { it is java.net.Inet4Address }?.hostAddress
                ?: InetAddress.getByName(rawHost).hostAddress.orEmpty()
        } catch (_: Throwable) {
            ""
        }

        if (sysIp.isNotEmpty() && !CleanIpScannerEngine.isPoisonedIranIp(sysIp)) {
            val directMs = measureProtectedTcpMs(sysIp, port, 1500)
            if (directMs > 0) {
                return@withContext EffectiveEndpoint(sysIp, port, directMs, false)
            }
        }

        // 2. Try DoH anti-DNS-poisoning resolution
        if (!rawHost.all { it.isDigit() || it == '.' }) {
            val dohIp = cleanIpEngine.resolveDomainViaDoh(rawHost)
            if (!dohIp.isNullOrBlank() && dohIp != sysIp && !CleanIpScannerEngine.isPoisonedIranIp(dohIp)) {
                val dohMs = measureProtectedTcpMs(dohIp, port, 1500)
                if (dohMs > 0) {
                    return@withContext EffectiveEndpoint(dohIp, port, dohMs, false)
                }
            }
        }

        // 3. Automatic Clean Cloudflare IP Rescue for pages.dev / workers.dev / Cloudflare CDN!
        if (allowAutoCleanIp && isCfEdge) {
            val cleanHits = cleanIpEngine.quickFindBestCleanIps(port = port, neededCount = 2)
            val best = cleanHits.firstOrNull()
            if (best != null) {
                appendLog("Clean-IP rescue on '${profile.name}' -> ${best.ip}:${port} (${best.latencyMs}ms)")
                return@withContext EffectiveEndpoint(best.ip, port, best.latencyMs, true)
            }
        }

        null
    }

    private fun measureProtectedTcpMs(host: String, port: Int, timeoutMs: Int): Int {
        return cleanIpEngine.fastTcpPingBlocking(host, port, timeoutMs)
    }

    override fun activateAutoModeAndConnect(connectImmediately: Boolean) {
        selectConfig(-1)
        updateSettings(mapOf("autoPilot" to true))
        appendLog("Auto-Mode activated (GitHub Repository + Smart Clean-IP).")
        if (connectImmediately) {
            huntBestAndConnect()
        }
    }

    override fun refreshSubnetsFromGithub() {
        scope.launch {
            _cleanIpState.update { it.copy(summary = "در حال دریافت ساب‌نت‌ها از گیت‌هاب...") }
            val list = cleanIpEngine.fetchCategorizedSubnetsFromGithub(_settings.value.subnetsRepoUrl).values.flatten().also { _cleanIpState.update { st -> st.copy(availableDatacenters = cleanIpEngine.getAvailableDatacenterTags()) } }
            _cleanIpState.update {
                it.copy(
                    loadedSubnetsCount = list.size,
                    summary = "${list.size} ساب‌نت آماده از مخزن گیت‌هاب بارگذاری شد"
                )
            }
            appendLog("Loaded ${list.size} Clean-IP subnet(s) from GitHub.")
        }
    }

    override fun startProCleanIpScan(options: ProCleanIpScanOptions) {
        cleanIpScanJob?.cancel()
        cleanIpScanJob = scope.launch {
            val dcTag = options.platform.trim().uppercase(Locale.US).ifBlank { "CLOUDFLARE" }
            val ports = CleanIpScannerEngine.parsePortList(options.portsCsv)
            val firstPort = ports.firstOrNull() ?: 443
            val effWorkers = if (options.gentleMode) options.workers.coerceIn(1, 5) else options.workers.coerceIn(2, 48)
            val effDelay = if (options.gentleMode) options.delayMs.coerceAtLeast(240) else options.delayMs.coerceAtLeast(0)
            val effTimeout = options.timeoutMs.coerceIn(500, 6000)
            val effProbes = options.probeCount.coerceIn(1, 5)
            val resultCap = if (options.maxResults <= 0) Int.MAX_VALUE else options.maxResults.coerceIn(1, 1000)
            val maxDlKb = options.maxDownloadKb.coerceIn(16, 16384)
            val maxUlKb = options.maxUploadKb.coerceIn(0, 8192)

            val activeFinalmaskJson = if (options.fragmentEnabled) {
                options.finalmaskJson.trim().ifBlank { FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED }
            } else ""
            val parsedMasks: List<FinalMaskFragmentEngine.FragCfg> = if (options.fragmentEnabled) {
                try {
                    val m = FinalMaskFragmentEngine.parseFinalmask(activeFinalmaskJson)
                    if (m.isEmpty()) {
                        _cleanIpState.update { it.copy(isRunning = false, percent = 0, summary = "خطا در FinalMask: ماسک fragment یافت نشد.") }
                        return@launch
                    }
                    m
                } catch (e: Throwable) {
                    _cleanIpState.update { it.copy(isRunning = false, percent = 0, summary = "خطا در FinalMask: ${e.message ?: "JSON نامعتبر"}") }
                    return@launch
                }
            } else emptyList()

            _cleanIpHits.value = emptyList()
            _cleanIpLogs.value = emptyList()
            appendCleanIpLog("شروع اسکن DC=$dcTag | پورت‌ها: ${ports.joinToString(",")} | SNI: ${options.customSni.ifBlank { "خودکار" }}")
            _cleanIpState.update {
                it.copy(
                    isRunning = true,
                    sourceMode = options.sourceMode,
                    port = firstPort,
                    platform = dcTag,
                    portsCsv = ports.joinToString(","),
                    customSni = options.customSni.trim(),
                    gentleMode = options.gentleMode,
                    percent = 2,
                    summary = "آماده‌سازی اسکن [${CleanIpScannerEngine.datacenterDisplayName(dcTag)}]..."
                )
            }

            try {
                if (options.sourceMode == "github" || options.sourceMode == "default") {
                    cleanIpEngine.fetchCategorizedSubnetsFromGithub(_settings.value.subnetsRepoUrl)
                    val tagsNow = cleanIpEngine.getAvailableDatacenterTags()
                    _cleanIpState.update { it.copy(availableDatacenters = tagsNow) }
                }

                var explicitTargets: List<Pair<String, Int?>> = emptyList()
                var effectiveSni = options.customSni.trim()
                val subnets: List<String> = when {
                    options.sourceMode == "custom" || options.sourceMode == "file" || dcTag == "CUSTOM" -> {
                        val parsed = cleanIpEngine.parseUniversalTargets(options.customTargets)
                        explicitTargets = parsed.explicitEndpoints
                        if (effectiveSni.isBlank() && parsed.inferredSni.isNotBlank()) {
                            effectiveSni = parsed.inferredSni
                        }
                        if (parsed.cidrs.isNotEmpty() || explicitTargets.isNotEmpty()) parsed.cidrs
                        else cleanIpEngine.getSubnetsForDatacenterTag(if (dcTag == "CUSTOM") "ALL" else dcTag)
                    }
                    else -> cleanIpEngine.getSubnetsForDatacenterTag(dcTag)
                }

                val candidates = ArrayList<Triple<String, Int, String>>()
                val seenCand = HashSet<String>()
                for ((ip, fixedPort) in explicitTargets) {
                    val tPorts = if (fixedPort != null) listOf(fixedPort) else ports
                    for (p in tPorts) {
                        if (seenCand.add("$ip:$p")) candidates.add(Triple(ip, p, "custom"))
                    }
                }
                val userCandCap = options.maxCandidates.coerceIn(60, 2560)
                val basePoolTarget = when {
                    options.gentleMode -> minOf(userCandCap, 160)
                    options.sourceMode == "custom" || options.sourceMode == "file" -> maxOf(userCandCap, subnets.size * 24).coerceAtMost(2560)
                    options.maxResults <= 0 -> userCandCap
                    else -> maxOf(userCandCap, options.maxResults * 3).coerceAtMost(2560)
                }
                val remBudget = (basePoolTarget - candidates.size).coerceAtLeast(if (subnets.isNotEmpty() && candidates.isEmpty()) 120 else 0)
                if (subnets.isNotEmpty() && remBudget > 0) {
                    val ipsNeeded = when {
                        ports.size <= 1 -> remBudget.coerceIn(24, 2560)
                        ports.size <= 6 -> (remBudget / ports.size).coerceIn(14, 480)
                        ports.size <= 20 -> (remBudget / ports.size).coerceIn(8, 120)
                        else -> 12
                    }
                    val sampled = cleanIpEngine.sampleCandidateIps(subnets, ipsNeeded)
                    for ((ip, cidr) in sampled) {
                        for (p in ports) {
                            if (seenCand.add("$ip:$p")) candidates.add(Triple(ip, p, cidr))
                        }
                    }
                }

                if (candidates.isEmpty()) {
                    _cleanIpState.update { it.copy(isRunning = false, percent = 0, summary = "هیچ IP یا رنجی برای اسکن پیدا نشد.") }
                    return@launch
                }

                val defaultPlatName = CleanIpScannerEngine.datacenterDisplayName(dcTag)
                val tunedOpts = options.copy(
                    workers = effWorkers,
                    timeoutMs = effTimeout,
                    probeCount = effProbes,
                    delayMs = effDelay,
                    maxDownloadKb = maxDlKb,
                    maxUploadKb = maxUlKb
                )
                val previewPlan = ProCleanIpPipeline.resolveCdnPlan(dcTag, firstPort, effectiveSni, tunedOpts, parsedMasks)
                val needStage2 = previewPlan.requireCertMatch || previewPlan.requireColo || previewPlan.requireWs ||
                    dcTag in setOf("CLOUDFLARE", "ARVAN", "ALL")
                val needStage3 = options.enableSpeedTest

                appendCleanIpLog("آماده‌سازی ${candidates.size} کاندیدا از ${subnets.size} رنج (توزیع متوازن Round-Robin)")
                if (previewPlan.ignoredNotes.isNotEmpty()) {
                    val gNote = previewPlan.ignoredNotes.joinToString("، ")
                    appendLog("[ProScanner] Auto-ignored incompatible guards for $dcTag: $gNote")
                    appendCleanIpLog("سازگاری خودکار CDN: نادیده‌گرفتن $gNote")
                }

                _cleanIpState.update {
                    it.copy(
                        loadedSubnetsCount = subnets.size + explicitTargets.size,
                        percent = 5,
                        summary = "مرحله ۱ (TCP+TLS) • ${candidates.size} کاندیدا..."
                    )
                }

                // ================= STAGE 1: Unified TCP + TLS (or HTTP on plain ports) =================
                data class Stage1Winner(val ip: String, val port: Int, val cidr: String, val res: ProCleanIpPipeline.Stage1Result)
                val stage1Sem = kotlinx.coroutines.sync.Semaphore(effWorkers)
                val stage1Wins = java.util.Collections.synchronizedList(ArrayList<Stage1Winner>())
                var s1Done = 0
                val totalCand = candidates.size

                fun mapStage1Hit(w: Stage1Winner): CleanIpHit = CleanIpHit(
                    ip = w.ip,
                    port = w.port,
                    latencyMs = w.res.latencyMs,
                    subnet = w.cidr,
                    colo = w.res.detectedColo,
                    jitterMs = w.res.jitterMs,
                    platform = w.res.detectedPlatform.ifBlank { defaultPlatName },
                    certMatched = w.res.certMatched,
                    stagePassed = 1,
                    scanNote = w.res.note,
                    tcpMs = w.res.tcpMs,
                    tlsMs = w.res.tlsMs,
                    tlsVersion = w.res.tlsVersion,
                    cipherSuite = w.res.cipherSuite,
                    certSubject = w.res.certSubject,
                    certIssuer = w.res.certIssuer,
                    certSans = w.res.certSans,
                    certExpiry = w.res.certExpiry,
                    httpStatus = w.res.httpStatus,
                    ignoredGuards = w.res.ignoredGuards
                )

                withContext(Dispatchers.IO) {
                    coroutineScope {
                        candidates.map { (ip, port, cidr) ->
                            async {
                                if (!isActive) return@async
                                stage1Sem.withPermit {
                                    if (!isActive) return@withPermit
                                    if (effDelay > 0) {
                                        val jitter = kotlin.random.Random.nextLong(0L, (effDelay / 2).coerceAtLeast(1).toLong())
                                        delay(effDelay.toLong() + jitter)
                                    }
                                    val r1 = ProCleanIpPipeline.probeStage1(
                                        ip = ip,
                                        port = port,
                                        sni = effectiveSni,
                                        options = tunedOpts,
                                        masks = parsedMasks,
                                        defaultPlatformLabel = defaultPlatName
                                    )
                                    synchronized(stage1Wins) {
                                        s1Done++
                                        if (r1.ok) {
                                            stage1Wins.add(Stage1Winner(ip, port, cidr, r1))
                                            if (stage1Wins.size <= 12 || stage1Wins.size % 10 == 0) {
                                                appendCleanIpLog("✓ سالم: $ip:$port (${r1.latencyMs}ms | TCP:${r1.tcpMs} TLS:${r1.tlsMs})")
                                            }
                                        } else if (s1Done <= 6) {
                                            appendCleanIpLog("✗ رد $ip:$port -> ${r1.note.ifBlank { "Timeout" }}")
                                        }
                                        val pctEnd = if (needStage2 || needStage3) 45 else 98
                                        val pct = (5 + ((s1Done * (pctEnd - 5)) / totalCand.coerceAtLeast(1))).coerceIn(5, pctEnd)
                                        if (s1Done % 4 == 0 || s1Done == totalCand) {
                                            _cleanIpState.update {
                                                it.copy(
                                                    percent = pct,
                                                    summary = "مرحله ۱: $s1Done/$totalCand • سالم: ${stage1Wins.size}"
                                                )
                                            }
                                            if (!needStage2 && !needStage3) {
                                                _cleanIpHits.value = stage1Wins.sortedBy { it.res.latencyMs }.take(resultCap).map(::mapStage1Hit)
                                            }
                                        }
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }

                val s1Sorted = synchronized(stage1Wins) { stage1Wins.sortedBy { it.res.latencyMs } }
                if (s1Sorted.isEmpty()) {
                    _cleanIpState.update { it.copy(isRunning = false, percent = 100, summary = "هیچ IP پاسخگویی یافت نشد.") }
                    return@launch
                }

                if (!needStage2 && !needStage3) {
                    val finalHits = s1Sorted.take(resultCap).map(::mapStage1Hit)
                    _cleanIpHits.value = finalHits
                    _cleanIpState.update {
                        it.copy(
                            isRunning = false,
                            percent = 100,
                            summary = "اسکن کامل شد: ${finalHits.size} IP سالم (بهترین: ${finalHits.first().latencyMs}ms)"
                        )
                    }
                    return@launch
                }

                // ================= STAGE 2: Deep CDN Verification =================
                val stage2Input = if (resultCap == Int.MAX_VALUE) s1Sorted else s1Sorted.take(maxOf(resultCap * 3, 60))
                val stage2Hits = java.util.Collections.synchronizedList(ArrayList<CleanIpHit>())

                if (needStage2) {
                    _cleanIpState.update { it.copy(percent = 46, summary = "مرحله ۲: اعتبارسنجی عمیق روی ${stage2Input.size} IP...") }
                    val s2Sem = kotlinx.coroutines.sync.Semaphore(effWorkers.coerceIn(1, 10))
                    var s2Done = 0
                    val s2Total = stage2Input.size

                    withContext(Dispatchers.IO) {
                        coroutineScope {
                            stage2Input.map { w ->
                                async {
                                    if (!isActive) return@async
                                    s2Sem.withPermit {
                                        if (!isActive) return@withPermit
                                        val r2 = ProCleanIpPipeline.probeStage2(
                                            ip = w.ip,
                                            port = w.port,
                                            sni = effectiveSni,
                                            options = tunedOpts,
                                            masks = parsedMasks,
                                            stage1 = w.res
                                        )
                                        synchronized(stage2Hits) {
                                            s2Done++
                                            if (r2.ok) {
                                                stage2Hits.add(
                                                    mapStage1Hit(w).copy(
                                                        latencyMs = r2.latencyMs,
                                                        colo = r2.colo,
                                                        platform = r2.detectedPlatform.ifBlank { defaultPlatName },
                                                        certMatched = r2.certMatched,
                                                        wsSupported = r2.wsSupported,
                                                        httpStatus = if (r2.httpStatus > 0) r2.httpStatus else w.res.httpStatus,
                                                        ignoredGuards = r2.ignoredGuards.ifBlank { w.res.ignoredGuards },
                                                        stagePassed = 2,
                                                        scanNote = r2.note
                                                    )
                                                )
                                            }
                                            val pctEnd = if (needStage3) 72 else 98
                                            val pct = (46 + ((s2Done * (pctEnd - 46)) / s2Total.coerceAtLeast(1))).coerceIn(46, pctEnd)
                                            _cleanIpState.update {
                                                it.copy(
                                                    percent = pct,
                                                    summary = "مرحله ۲: $s2Done/$s2Total • تاییدشده: ${stage2Hits.size}"
                                                )
                                            }
                                            if (!needStage3) {
                                                _cleanIpHits.value = stage2Hits.sortedBy { it.latencyMs }.take(resultCap)
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } else {
                    s1Sorted.forEach { w -> stage2Hits.add(mapStage1Hit(w)) }
                }

                val s2Sorted = synchronized(stage2Hits) { stage2Hits.sortedBy { it.latencyMs } }
                if (s2Sorted.isEmpty()) {
                    _cleanIpState.update { it.copy(isRunning = false, percent = 100, summary = "مرحله ۲: هیچ IP شرط‌های فعال را پاس نکرد.") }
                    return@launch
                }

                if (!needStage3) {
                    val finalHits = s2Sorted.take(resultCap)
                    _cleanIpHits.value = finalHits
                    _cleanIpState.update {
                        it.copy(
                            isRunning = false,
                            percent = 100,
                            summary = "اسکن کامل شد: ${finalHits.size} IP تاییدشده (بهترین: ${finalHits.first().latencyMs}ms)"
                        )
                    }
                    return@launch
                }

                // ================= STAGE 3: Bounded Real Data Flow SpeedTest (DL + UL) =================
                val speedTargetPool = if (resultCap == Int.MAX_VALUE) s2Sorted.take(80) else s2Sorted.take(maxOf(resultCap * 2, 24).coerceAtMost(80))
                val s3Winners = java.util.Collections.synchronizedList(ArrayList<CleanIpHit>())
                val userProfiles = _profiles.value
                val selectedConfig = if (options.speedTestProfileIndex in userProfiles.indices) userProfiles[options.speedTestProfileIndex] else null

                if (selectedConfig != null) {
                    _cleanIpState.update {
                        it.copy(
                            percent = 73,
                            summary = "مرحله ۳: تست سرعت با کانفیگ (${maxDlKb}KB↓ / ${maxUlKb}KB↑) روی ${speedTargetPool.size} IP..."
                        )
                    }
                    val cfg = _settings.value
                    var s3Done = 0
                    val s3Total = speedTargetPool.size

                    pipelineMutex.withLock {
                        if (_engineState.value == EngineState.CONNECTED) {
                            teardownActiveRuntime()
                            _engineState.value = EngineState.DISCONNECTED
                        }
                        for (chunk in speedTargetPool.chunked(4)) {
                            if (!isActive) break
                            val laneSpecs = chunk.map { hit ->
                                selectedConfig.copy(uid = "${selectedConfig.uid}_${hit.ip}_${hit.port}", port = hit.port) to hit.ip
                            }
                            val multiSession = try {
                                UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                            } catch (_: Throwable) { null } ?: continue

                            val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
                            val fmProxies = ArrayList<FinalMaskLoopbackProxy>()
                            xrayCoreManager.probeSilentMode = true
                            try {
                                for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                                    val hit = chunk[lIdx]
                                    val fmProxy = if (options.fragmentEnabled && parsedMasks.isNotEmpty()) {
                                        FinalMaskLoopbackProxy.start(true, activeFinalmaskJson, hit.ip, hit.port)
                                    } else null
                                    if (fmProxy != null) fmProxies.add(fmProxy)

                                    val vec = UriConfigCodec.buildBalancedRacePlan(lane.profile, cfg).let { pl -> if (Vec31Tls13Engine.isVec31VectorId(lane.profile.preferredVectorId)) pl.first() else (pl.firstOrNull { it.family != "TLS13_PAD" } ?: pl.first()) } // ALAN_V301:cleanip_speed_vec_safe
                                    val br = FullDuplexMutatorBridge(
                                        listenPort = lane.bridgePort,
                                        initialRemoteHost = fmProxy?.host ?: hit.ip,
                                        initialRemotePort = fmProxy?.port ?: hit.port,
                                        initialVector = vec,
                                        initialCustomStride = cfg.forwardStrideBytes,
                                        initialJitterBytes = cfg.strideJitterBytes,
                                        initialRawPassthrough = true
                                    )
                                    br.start()
                                    bridges.add(br)
                                }

                                if (xrayCoreManager.startCore(multiSession.configJson)) {
                                    waitLocalHttpReady(multiSession.lanes.first().httpPort, 500L)
                                    coroutineScope {
                                        multiSession.lanes.mapIndexed { lIdx, lane ->
                                            async(Dispatchers.IO) {
                                                val hit = chunk[lIdx]
                                                try {
                                                    val pRes = TunnelStreamVerifier.probeTunnelAndGeo(lane.httpPort, 2600L, false)
                                                    if (pRes.ok && pRes.latencyMs > 0) {
                                                        val sp = ProCleanIpPipeline.measureProxySpeedBounded(
                                                            httpPort = lane.httpPort,
                                                            maxDownloadKb = maxDlKb,
                                                            maxUploadKb = maxUlKb,
                                                            timeoutMs = 4500
                                                        )
                                                        if (sp.ok) {
                                                            val enriched = hit.copy(
                                                                latencyMs = pRes.latencyMs,
                                                                downloadKbps = sp.downloadKbps,
                                                                uploadKbps = sp.uploadKbps,
                                                                dlBytes = sp.dlBytes,
                                                                ulBytes = sp.ulBytes,
                                                                speedSource = "کانفیگ: ${selectedConfig.name.take(20)}",
                                                                stagePassed = 3,
                                                                scanNote = sp.note
                                                            )
                                                            synchronized(s3Winners) {
                                                                s3Winners.add(enriched)
                                                                _cleanIpHits.value = s3Winners
                                                                    .sortedByDescending { (it.downloadKbps * 1.4 + it.uploadKbps) - (it.latencyMs / 10.0) }
                                                                    .take(resultCap)
                                                            }
                                                        }
                                                    }
                                                } catch (_: Throwable) {
                                                } finally {
                                                    synchronized(s3Winners) {
                                                        s3Done++
                                                        val pct = (73 + ((s3Done * 25) / s3Total.coerceAtLeast(1))).coerceIn(73, 98)
                                                        _cleanIpState.update {
                                                            it.copy(percent = pct, summary = "مرحله ۳ (کانفیگ): $s3Done/$s3Total • سالم: ${s3Winners.size}")
                                                        }
                                                    }
                                                }
                                            }
                                        }.awaitAll()
                                    }
                                }
                            } finally {
                                xrayCoreManager.stopCore()
                                bridges.forEach { it.stop() }
                                fmProxies.forEach { it.close() }
                                xrayCoreManager.probeSilentMode = false
                            }
                        }
                    }
                } else {
                    _cleanIpState.update {
                        it.copy(
                            percent = 73,
                            summary = "مرحله ۳: تست دیتافلو (${maxDlKb}KB↓ / ${maxUlKb}KB↑) روی ${speedTargetPool.size} IP..."
                        )
                    }
                    val s3Sem = kotlinx.coroutines.sync.Semaphore(4)
                    var s3Done = 0
                    val s3Total = speedTargetPool.size
                    withContext(Dispatchers.IO) {
                        coroutineScope {
                            speedTargetPool.map { hit ->
                                async {
                                    if (!isActive) return@async
                                    s3Sem.withPermit {
                                        if (!isActive) return@withPermit
                                        val sp = ProCleanIpPipeline.probeDirectEdgeSpeed(
                                            ip = hit.ip,
                                            port = hit.port,
                                            sni = effectiveSni,
                                            options = tunedOpts,
                                            masks = parsedMasks,
                                            detectedPlatform = hit.platform,
                                            detectedColo = hit.colo
                                        )
                                        synchronized(s3Winners) {
                                            s3Done++
                                            if (sp.ok) {
                                                s3Winners.add(
                                                    hit.copy(
                                                        downloadKbps = sp.downloadKbps,
                                                        uploadKbps = sp.uploadKbps,
                                                        dlBytes = sp.dlBytes,
                                                        ulBytes = sp.ulBytes,
                                                        speedSource = "مستقیم لبه",
                                                        stagePassed = 3,
                                                        scanNote = sp.note
                                                    )
                                                )
                                                _cleanIpHits.value = s3Winners
                                                    .sortedByDescending { (it.downloadKbps * 1.4 + it.uploadKbps) - (it.latencyMs / 10.0) }
                                                    .take(resultCap)
                                            }
                                            val pct = (73 + ((s3Done * 25) / s3Total.coerceAtLeast(1))).coerceIn(73, 98)
                                            _cleanIpState.update {
                                                it.copy(percent = pct, summary = "مرحله ۳: $s3Done/$s3Total • دیتافلو سالم: ${s3Winners.size}")
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                }

                val finalSpeedHits = synchronized(s3Winners) {
                    s3Winners.sortedByDescending { (it.downloadKbps * 1.4 + it.uploadKbps) - (it.latencyMs / 10.0) }.take(resultCap)
                }
                _cleanIpHits.value = finalSpeedHits
                _cleanIpState.update {
                    it.copy(
                        isRunning = false,
                        percent = 100,
                        summary = if (finalSpeedHits.isNotEmpty()) {
                            val top = finalSpeedHits.first()
                            "کامل شد: ${finalSpeedHits.size} IP با دیتافلو واقعی (بهترین: ${top.latencyMs}ms • ↓${"%.0f".format(Locale.US, top.downloadKbps)} ↑${"%.0f".format(Locale.US, top.uploadKbps)} KB/s)"
                        } else {
                            "مرحله ۳: هیچ IP دیتافلو واقعی نداد."
                        }
                    )
                }
            } catch (_: CancellationException) {
                _cleanIpState.update { it.copy(isRunning = false, summary = "اسکن IP متوقف شد.") }
            } catch (t: Throwable) {
                _cleanIpState.update { it.copy(isRunning = false, summary = "خطا در اسکنر: ${t.javaClass.simpleName}") }
            } finally {
                _cleanIpState.update { it.copy(isRunning = false) }
            }
        }
    }

    override fun startUniversalIpScan(
        platform: String,
        sourceMode: String,
        customTargets: String,
        portsCsv: String,
        customSni: String,
        maxResults: Int,
        gentleMode: Boolean,
        workers: Int,
        timeoutMs: Int,
        probeCount: Int,
        delayMs: Int
    ) {
        cleanIpScanJob?.cancel()
        cleanIpScanJob = scope.launch {
            val dcTag = platform.trim().uppercase(Locale.US).ifBlank { "CLOUDFLARE" }
            val ports = CleanIpScannerEngine.parsePortList(portsCsv)
            val firstPort = ports.firstOrNull() ?: 443
            val effWorkers = if (gentleMode) workers.coerceIn(1, 5) else workers.coerceIn(2, 40)
            val effDelay = if (gentleMode) delayMs.coerceAtLeast(240) else delayMs.coerceAtLeast(0)

            _cleanIpState.update {
                it.copy(
                    isRunning = true,
                    sourceMode = sourceMode,
                    port = firstPort,
                    platform = dcTag,
                    portsCsv = ports.joinToString(","),
                    customSni = customSni.trim(),
                    gentleMode = gentleMode,
                    percent = 2,
                    summary = "آماده‌سازی اسکن [${CleanIpScannerEngine.datacenterDisplayName(dcTag)}]..."
                )
            }
            try {
                // Sync categorized [TAG] database from GitHub Raw when using repo mode
                if (sourceMode == "github" || sourceMode == "default") {
                    cleanIpEngine.fetchCategorizedSubnetsFromGithub(_settings.value.subnetsRepoUrl)
                    val tagsNow = cleanIpEngine.getAvailableDatacenterTags()
                    _cleanIpState.update { it.copy(availableDatacenters = tagsNow) }
                }

                var explicitTargets: List<Pair<String, Int?>> = emptyList()
                var effectiveSni = customSni.trim()
                val subnets: List<String> = when {
                    sourceMode == "custom" || sourceMode == "file" || dcTag == "CUSTOM" -> {
                        val parsed = cleanIpEngine.parseUniversalTargets(customTargets)
                        explicitTargets = parsed.explicitEndpoints
                        if (effectiveSni.isBlank() && parsed.inferredSni.isNotBlank()) {
                            effectiveSni = parsed.inferredSni
                        }
                        if (parsed.cidrs.isNotEmpty() || explicitTargets.isNotEmpty()) {
                            parsed.cidrs
                        } else {
                            cleanIpEngine.getSubnetsForDatacenterTag(if (dcTag == "CUSTOM") "ALL" else dcTag)
                        }
                    }
                    else -> cleanIpEngine.getSubnetsForDatacenterTag(dcTag)
                }

                val targetDesc = buildString {
                    if (explicitTargets.isNotEmpty()) append("${explicitTargets.size} آی‌پی مستقیم")
                    if (subnets.isNotEmpty()) {
                        if (isNotEmpty()) append(" + ")
                        append("${subnets.size} رنج")
                    }
                }.ifBlank { "پیش‌فرض" }

                val modeTag = if (gentleMode) "Gentle(W=$effWorkers,D=${effDelay}ms)" else "Normal(W=$effWorkers)"
                _cleanIpState.update {
                    it.copy(
                        loadedSubnetsCount = subnets.size + explicitTargets.size,
                        summary = "اسکن $modeTag • $targetDesc • پورت ${ports.joinToString(",")}"
                    )
                }
                appendLog("[IP-Scanner] DC=$dcTag | Mode=$modeTag | Targets=$targetDesc | Ports=${ports.joinToString(",")} | Timeout=${timeoutMs}ms | Probes=$probeCount")

                val results = cleanIpEngine.scanUniversalIpsTuned(
                    platformTag = dcTag,
                    subnets = subnets,
                    explicitTargets = explicitTargets,
                    ports = ports,
                    customSni = effectiveSni,
                    maxResults = maxResults.coerceIn(5, 60),
                    totalCandidates = if (gentleMode) 96 else 190,
                    gentleMode = gentleMode,
                    workers = effWorkers,
                    timeoutMs = timeoutMs,
                    probeCount = probeCount,
                    delayMs = effDelay,
                    onProgress = { pct, tested, total, hits ->
                        _cleanIpState.update { st ->
                            st.copy(
                                percent = pct,
                                summary = "تست‌شده: $tested/$total  •  سالم: $hits  •  $modeTag"
                            )
                        }
                    },
                    onHitUpdate = { liveHits ->
                        _cleanIpHits.value = liveHits
                    }
                )
                _cleanIpHits.value = results
                _cleanIpState.update {
                    it.copy(
                        isRunning = false,
                        percent = 100,
                        summary = if (results.isNotEmpty()) {
                            "اسکن کامل شد: ${results.size} آی‌پی سالم (بهترین: ${results.first().platform} • ${results.first().latencyMs}ms)"
                        } else {
                            "آی‌پی پاسخگویی یافت نشد؛ Gentle Mode یا پورت/رنج را بررسی کنید."
                        }
                    )
                }
                appendLog("[IP-Scanner] پایان اسکن [$dcTag]: ${results.size} آی‌پی سالم تایید شد.")
            } catch (_: CancellationException) {
                _cleanIpState.update { it.copy(isRunning = false, summary = "اسکن IP متوقف شد.") }
            } finally {
                _cleanIpState.update { it.copy(isRunning = false) }
            }
        }
    }

    override fun startCleanIpScan(
        sourceMode: String,
        customRanges: String,
        port: Int,
        maxResults: Int
    ) {
        cleanIpScanJob?.cancel()
        cleanIpScanJob = scope.launch {
            _cleanIpState.update {
                it.copy(
                    isRunning = true,
                    sourceMode = sourceMode,
                    port = port,
                    percent = 1,
                    summary = "در حال آماده‌سازی رنج‌های اسکن..."
                )
            }
            try {
                val subnets: List<String> = when (sourceMode) {
                    "custom" -> cleanIpEngine.parseSubnetsText(customRanges).ifEmpty { CleanIpScannerEngine.DEFAULT_CF_SUBNETS }
                    "default" -> CleanIpScannerEngine.DEFAULT_CF_SUBNETS
                    else -> cleanIpEngine.fetchCategorizedSubnetsFromGithub(_settings.value.subnetsRepoUrl).values.flatten().also { _cleanIpState.update { st -> st.copy(availableDatacenters = cleanIpEngine.getAvailableDatacenterTags()) } }
                }
                _cleanIpState.update {
                    it.copy(
                        loadedSubnetsCount = subnets.size,
                        summary = "اسکن موازی روی ${subnets.size} رنج ساب‌نت (پورت $port)..."
                    )
                }
                appendLog("Clean-IP scan started (${subnets.size} subnet ranges, port $port)...")

                val results = cleanIpEngine.scanCleanIps(
                    subnets = subnets,
                    port = port,
                    maxResults = maxResults.coerceIn(5, 50),
                    totalCandidates = 160,
                    onProgress = { pct, tested, total, hits ->
                        _cleanIpState.update { st ->
                            st.copy(
                                percent = pct,
                                summary = "تست‌شده: $tested/$total  •  آی‌پی سالم: $hits"
                            )
                        }
                    },
                    onHitUpdate = { liveHits ->
                        _cleanIpHits.value = liveHits
                    }
                )
                _cleanIpHits.value = results
                _cleanIpState.update {
                    it.copy(
                        isRunning = false,
                        percent = 100,
                        summary = if (results.isNotEmpty()) {
                            "اسکن کامل شد: ${results.size} آی‌پی تمیز کلادفلر پیدا شد (بهترین: ${results.first().latencyMs}ms)"
                        } else {
                            "در این دور آی‌پی تمیزی پاسخ نداد؛ دوباره اسکن کنید یا پورت را تغییر دهید."
                        }
                    )
                }
                appendLog("Clean-IP scan finished: ${results.size} clean IP(s) verified.")
            } catch (_: CancellationException) {
                _cleanIpState.update { it.copy(isRunning = false, summary = "اسکن IP متوقف شد.") }
            } finally {
                _cleanIpState.update { it.copy(isRunning = false) }
            }
        }
    }

    override fun stopCleanIpScan() {
        cleanIpScanJob?.cancel()
        cleanIpScanJob = null
        _cleanIpState.update { it.copy(isRunning = false, summary = "اسکن IP متوقف شد.") }
    }

    override fun applyCleanIpsToTargets(
        ips: List<String>,
        targetMode: String,
        selectedIndices: List<Int>,
        cloneMode: Boolean,
        clonesPerConfig: Int
    ) {
        scope.launch {
            val currentList = _profiles.value.toMutableList()
            if (currentList.isEmpty()) return@launch

            val hitLookup = _cleanIpHits.value.associateBy { it.ip }
            val cleanHits = ips.map { ip ->
                hitLookup[ip] ?: com.alan.ripdpi.ui.CleanIpHit(ip = ip, port = 443, latencyMs = 95, colo = "CF")
            }.ifEmpty {
                cleanIpEngine.quickFindBestCleanIps(443, clonesPerConfig.coerceAtLeast(3))
            }
            if (cleanHits.isEmpty()) {
                appendLog("No verified Clean IP available yet.")
                return@launch
            }

            val targetIdxList: List<Int> = when (targetMode) {
                "single" -> listOf((selectedIndices.firstOrNull() ?: _selectedIndex.value).coerceIn(currentList.indices))
                "selected" -> selectedIndices.filter { it in currentList.indices }.distinct()
                "all" -> currentList.indices.toList()
                else -> currentList.indices.filter { cleanIpEngine.isCloudflareEdgeProfile(currentList[it]) }
                    .ifEmpty { currentList.indices.toList() }
            }

            if (cloneMode) {
                val generated = ArrayList<ProfileItem>()
                val countPerCfg = clonesPerConfig.coerceIn(1, 15)
                for (idx in targetIdxList) {
                    val baseItem = currentList[idx]
                    val slice = cleanHits.take(countPerCfg)
                    slice.forEachIndexed { cIdx, hit ->
                        cleanIpEngine.buildProfileWithCleanIp(baseItem, hit, cIdx + 1)?.let { cloned ->
                            generated.add(cloned)
                        }
                    }
                }
                if (generated.isNotEmpty()) {
                    val existingUris = currentList.map { it.uri }.toHashSet()
                    val fresh = generated.filter { existingUris.add(it.uri) }
                    currentList.addAll(0, fresh)
                    _profiles.value = currentList
                    selectConfigInternal(0, autoReconnectIfConnected = false)
                    saveRepositoryToDisk()
                    appendLog("Created ${fresh.size} Clean-IP clone(s) across ${targetIdxList.size} config(s).")
                }
            } else {
                var replacedCount = 0
                for ((pos, idx) in targetIdxList.withIndex()) {
                    val hit = cleanHits[pos % cleanHits.size]
                    val updated = cleanIpEngine.buildProfileWithCleanIp(currentList[idx], hit, 0)
                    if (updated != null) {
                        currentList[idx] = updated.copy(isSelected = currentList[idx].isSelected)
                        replacedCount++
                    }
                }
                if (replacedCount > 0) {
                    _profiles.value = currentList
                    selectConfigInternal(_selectedIndex.value.coerceAtLeast(0), autoReconnectIfConnected = false)
                    saveRepositoryToDisk()
                    appendLog("Injected Clean IP onto $replacedCount config(s).")
                }
            }
        }
    }

    override fun quickCloneConfigWithCleanIps(profileIndex: Int, cloneCount: Int) {
        scope.launch {
            val baseList = _profiles.value
            if (profileIndex !in baseList.indices) return@launch
            val target = baseList[profileIndex]
            val port = if (target.port in CleanIpScannerEngine.CF_COMPATIBLE_PORTS) target.port else 443
            _taskProgress.value = TaskProgressState(
                active = true,
                percent = 25,
                message = "در حال شکار $cloneCount آی‌پی تمیز برای «${target.name}»..."
            )
            val hits = cleanIpEngine.quickFindBestCleanIps(port = port, neededCount = cloneCount.coerceIn(1, 12))
            if (hits.isEmpty()) {
                _taskProgress.value = TaskProgressState(active = false)
                appendLog("Quick Clean-IP clone could not find an open IP on port $port.")
                return@launch
            }
            val clones = hits.mapIndexedNotNull { idx, hit ->
                cleanIpEngine.buildProfileWithCleanIp(target, hit, idx + 1)
            }
            if (clones.isNotEmpty()) {
                val updated = _profiles.value.toMutableList()
                val insertAt = (profileIndex + 1).coerceAtMost(updated.size)
                updated.addAll(insertAt, clones)
                _profiles.value = updated
                selectConfigInternal(insertAt, autoReconnectIfConnected = false)
                saveRepositoryToDisk()
                appendLog("Cloned '${target.name}' with ${clones.size} Clean Cloudflare IP(s).")
            }
            _taskProgress.value = TaskProgressState(active = false)
        }
    }

    override fun startMultiTargetMethodScan(
        scopeMode: String,
        selectedIndices: List<Int>,
        autoConnect: Boolean,
        useCleanIp: Boolean,
        selectedVectorIds: List<String>
    ) {
        scannerJob?.cancel()
        scannerJob = scope.launch {
            val repo = _profiles.value
            val targets: List<Pair<Int, ProfileItem>> = when (scopeMode) {
                "single" -> {
                    val idx = (selectedIndices.firstOrNull() ?: _selectedIndex.value.coerceAtLeast(0))
                    if (idx in repo.indices) listOf(idx to repo[idx]) else emptyList()
                }
                "selected" -> selectedIndices.distinct().filter { it in repo.indices }.map { it to repo[it] }
                else -> repo.mapIndexed { idx, item -> idx to item }
            }

            if (targets.isEmpty()) {
                _scanState.value = ScanUiState(
                    isRunning = false,
                    mode = "active_profile",
                    percent = 0,
                    summary = "ابتدا در بخش کانفیگ‌ها حداقل یک کانفیگ وارد کنید"
                )
                return@launch
            }

            _scanRows.value = emptyList()
            _scanState.value = ScanUiState(
                isRunning = true,
                mode = "active_profile",
                percent = 4,
                summary = if (targets.size == 1) {
                    "اسکن موازی روی «${targets.first().second.name}»..."
                } else {
                    "اسکن موازی آزمایشگاه روی ${targets.size} کانفیگ..."
                }
            )

            val collected = java.util.Collections.synchronizedList(ArrayList<ScanResultRow>())
            var winnerForAutoConnect: Triple<Int, String, String>? = null
            val portEdgeCache = HashMap<Int, List<String>>()
            val myGen = opGeneration.get()
            val userSelectedSet = selectedVectorIds.map { it.trim().uppercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
            appendLog("[DPI-Lab] شروع اسکن | Targets=${targets.size} | SelectedVecs=${if (userSelectedSet.isEmpty()) "ALL" else userSelectedSet.joinToString(",")} | CleanIP=$useCleanIp | AutoConnect=$autoConnect")

            try {
                pipelineMutex.withLock {
                    if (_engineState.value == EngineState.CONNECTED) {
                        teardownActiveRuntime()
                        _engineState.value = EngineState.DISCONNECTED
                    }

                    val cfg = _settings.value
                    xrayCoreManager.probeSilentMode = true
                    try {
                        for ((tPos, pair) in targets.withIndex()) {
                            if (!isActive) break
                            val (origIdx, prof) = pair

                            val reachableEps: List<String> = if (useCleanIp) {
                                resolveCandidateEndpointsForNode(
                                    node = prof,
                                    gen = myGen,
                                    portEdgeCache = portEdgeCache,
                                    sampleCount = 30
                                ).filter { cleanIpEngine.fastTcpPingBlocking(it, prof.port, 1400) >= 0 }
                            } else {
                                val realHost = prof.host.ifBlank { prof.originalHost }.trim()
                                val unpoisonedIp = withContext(Dispatchers.IO) {
                                    cleanIpEngine.resolveUnpoisonedIpv4Blocking(realHost, 1500).ifBlank { realHost }
                                }
                                val rtt = withContext(Dispatchers.IO) {
                                    cleanIpEngine.fastTcpPingBlocking(unpoisonedIp, prof.port, 1500)
                                }
                                if (rtt >= 0) listOf(unpoisonedIp) else emptyList()
                            }

                            if (reachableEps.isEmpty()) {
                                appendLog("[DPI-Lab] Server unreachable on TCP: '${prof.name}' (${prof.host}:${prof.port})")
                                continue
                            }

                            val activeEp = reachableEps.first()
                            val tcpRtt = withContext(Dispatchers.IO) {
                                cleanIpEngine.fastTcpPingBlocking(activeEp, prof.port, 1200).coerceAtLeast(1)
                            }

                            // ALAN_V290_HOTFIX:all_methods_no_priority_bias
                            val allNeutralVectors: List<BypassVector> = VectorCatalog.VECTOR_REGISTRY.sortedWith(
                                compareBy<BypassVector> { it.vectorId.equals("VEC-00", ignoreCase = true) }
                                    .thenBy { it.vectorId.removePrefix("VEC-").toIntOrNull() ?: 999 }
                            )
                            val plan: List<BypassVector> = if (userSelectedSet.isNotEmpty()) {
                                allNeutralVectors.filter { it.vectorId.uppercase(Locale.US) in userSelectedSet }.ifEmpty { allNeutralVectors }
                            } else if (cleanIpEngine.isDomesticOrDirectTunnel(prof) && targets.size > 1) {
                                listOf(VectorCatalog.findVector("VEC-00"))
                            } else {
                                allNeutralVectors
                            }

                            // ALAN_V290_P3:interleaved_ab_benchmark
                            val isInterleavedAbBench = targets.size == 1 &&
                                !autoConnect &&
                                userSelectedSet.size in 2..3 &&
                                ("VEC-00" in userSelectedSet || ("VEC-30" in userSelectedSet && "VEC-29" in userSelectedSet))

                            if (isInterleavedAbBench) {
                                val benchOrder = listOf("VEC-00", "VEC-31", "VEC-31B", "VEC-31H", "VEC-30", "VEC-29")
                                val benchVecs = plan.sortedBy { v ->
                                    val idxOrd = benchOrder.indexOf(v.vectorId.uppercase(Locale.US))
                                    if (idxOrd >= 0) idxOrd else 100
                                }
                                val totalRounds = 20
                                appendLog("[A/B-Bench] شروع تست یکی‌درمیون ($totalRounds راند) | ترتیب: ${benchVecs.joinToString(" -> ") { it.vectorId }} | هدف: ${prof.name} @ $activeEp:${prof.port}")

                                val laneSpecs = benchVecs.map { v -> prof.copy(preferredVectorId = v.vectorId) to activeEp } // ALAN_V300:lane_vec_pin
                                val multiSession = try {
                                    UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (multiSession != null && multiSession.lanes.size == benchVecs.size) {
                                    val bridges = ArrayList<FullDuplexMutatorBridge>(benchVecs.size)
                                    val passCnt = IntArray(benchVecs.size)
                                    val rstCnt = IntArray(benchVecs.size)
                                    val tmoCnt = IntArray(benchVecs.size)
                                    val alertCnt = IntArray(benchVecs.size)
                                    val stallCnt = IntArray(benchVecs.size)
                                    val rttLists = Array(benchVecs.size) { ArrayList<Int>(totalRounds) }
                                    val dlLists = Array(benchVecs.size) { ArrayList<Float>(totalRounds) }
                                    val ulLists = Array(benchVecs.size) { ArrayList<Float>(totalRounds) }

                                    try {
                                        for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                                            val vec = benchVecs[lIdx]
                                            val br = FullDuplexMutatorBridge(
                                                listenPort = lane.bridgePort,
                                                initialRemoteHost = activeEp,
                                                initialRemotePort = prof.port,
                                                initialVector = vec,
                                                initialCustomStride = cfg.forwardStrideBytes,
                                                initialJitterBytes = cfg.strideJitterBytes,
                                                initialRawPassthrough = vec.family == "DIRECT",
                                                initialMethodLocked = true,
                                                initialWarmPoolMode = "OFF",
                                                initialPreserveSingleTlsRecord = isRealityProfile(prof),
                                                onLog = { m -> appendLog(m) }
                                            )
                                            activeTempBridges.add(br)
                                            br.start()
                                            bridges.add(br)
                                        }

                                        if (xrayCoreManager.startCore(multiSession.configJson)) {
                                            waitLocalHttpReady(multiSession.lanes.first().httpPort, 500L)

                                            for (round in 1..totalRounds) {
                                                if (!isActive) break
                                                for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                                                    if (!isActive) break
                                                    val vec = benchVecs[lIdx]
                                                    val br = bridges[lIdx]
                                                    val stepNum = (round - 1) * benchVecs.size + (lIdx + 1)
                                                    val pct = (6 + (stepNum * 90) / (totalRounds * benchVecs.size)).coerceIn(6, 98)
                                                    _scanState.value = _scanState.value.copy(
                                                        percent = pct,
                                                        summary = "تست یکی‌درمیون راند $round/$totalRounds • ${vec.vectorId} (موفق: ${passCnt[lIdx]}/${round - 1})"
                                                    )

                                                    br.clearLastWireError()
                                                    br.dropActiveConnections()

                                                    val pRes = TunnelStreamVerifier.probeTunnelAndGeo(
                                                        httpPort = lane.httpPort,
                                                        timeoutMs = 2600L,
                                                        fetchGeo = false
                                                    )
                                                    if (!pRes.ok) {
                                                        val errTag = br.lastWireError.ifBlank { pRes.detail }
                                                        when {
                                                            errTag.contains("TLS_ALERT", true) -> alertCnt[lIdx]++
                                                            errTag.contains("TIMEOUT", true) -> tmoCnt[lIdx]++
                                                            else -> rstCnt[lIdx]++
                                                        }
                                                        appendLog("[A/B R$round] ${vec.vectorId} FAIL ($errTag)")
                                                        continue
                                                    }

                                                    val dlRes = TunnelStreamVerifier.measureSustainedDownloadKbps(lane.httpPort, 5200L)
                                                    if (!dlRes.ok) {
                                                        val errTag = br.lastWireError.ifBlank { dlRes.reason }
                                                        when {
                                                            errTag.contains("TLS_ALERT", true) -> alertCnt[lIdx]++
                                                            errTag.contains("STALL", true) -> stallCnt[lIdx]++
                                                            errTag.contains("TIMEOUT", true) -> tmoCnt[lIdx]++
                                                            else -> rstCnt[lIdx]++
                                                        }
                                                        appendLog("[A/B R$round] ${vec.vectorId} DL-FAIL ($errTag | Ping=${pRes.latencyMs}ms)")
                                                        continue
                                                    }

                                                    val ulRes = TunnelStreamVerifier.measureAccurateUploadKbps(lane.httpPort, 5200L)
                                                    if (!ulRes.ok) {
                                                        val errTag = br.lastWireError.ifBlank { ulRes.reason }
                                                        when {
                                                            errTag.contains("TLS_ALERT", true) -> alertCnt[lIdx]++
                                                            errTag.contains("TIMEOUT", true) -> tmoCnt[lIdx]++
                                                            else -> stallCnt[lIdx]++
                                                        }
                                                        appendLog("[A/B R$round] ${vec.vectorId} UL-FAIL ($errTag | Ping=${pRes.latencyMs}ms)")
                                                        continue
                                                    }

                                                    passCnt[lIdx]++
                                                    rttLists[lIdx].add(pRes.latencyMs.coerceAtLeast(1))
                                                    dlLists[lIdx].add(dlRes.kbps)
                                                    ulLists[lIdx].add(ulRes.kbps)
                                                }
                                            }
                                        }
                                    } finally {
                                        xrayCoreManager.stopCore()
                                        bridges.forEach {
                                            activeTempBridges.remove(it)
                                            it.stop()
                                        }
                                    }

                                    val cSpec = CountryPaletteRegistry.resolveByCode(prof.countryCode)
                                    val shownEndpoint = if (useCleanIp) "$activeEp:${prof.port}" else "${prof.host}:${prof.port}"
                                    for ((lIdx, vec) in benchVecs.withIndex()) {
                                        val okN = passCnt[lIdx]
                                        val rtts = rttLists[lIdx].sorted()
                                        val medPing = if (rtts.isNotEmpty()) rtts[rtts.size / 2] else 0
                                        val avgDl = if (dlLists[lIdx].isNotEmpty()) dlLists[lIdx].average().toFloat() else 0f
                                        val avgUl = if (ulLists[lIdx].isNotEmpty()) ulLists[lIdx].average().toFloat() else 0f
                                        val errSummary = "OK=$okN/$totalRounds | RST=${rstCnt[lIdx]} TMO=${tmoCnt[lIdx]} ALERT=${alertCnt[lIdx]} STALL=${stallCnt[lIdx]}"
                                        appendLog("[A/B-Summary] ${vec.vectorId}: $errSummary | MedPing=${medPing}ms | DL=${formatByteRate(avgDl)} | UL=${formatByteRate(avgUl)}")

                                        val rankScore = (-(okN * 1000.0) + (if (medPing > 0) medPing.toDouble() else 9999.0) - avgDl.toDouble()).toFloat()
                                        collected.add(
                                            ScanResultRow(
                                                scanType = "vector",
                                                itemId = vec.vectorId,
                                                rank = lIdx + 1,
                                                targetIndex = origIdx,
                                                boundVector = vec.vectorId,
                                                title = "${vec.vectorId} • $okN/$totalRounds",
                                                category = vec.family,
                                                endpoint = shownEndpoint,
                                                tcpMs = tcpRtt,
                                                tunnelMs = medPing,
                                                status = if (okN > 0) "VERIFIED" else "DEAD",
                                                score = rankScore,
                                                detail = "DL=${formatByteRate(avgDl)} | UL=${formatByteRate(avgUl)} | $errSummary",
                                                countryCode = cSpec.code,
                                                flagEmoji = cSpec.flagEmoji,
                                                uploadKbps = avgUl,
                                                downloadKbps = avgDl.toDouble()
                                            )
                                        )
                                    }
                                    _scanRows.value = collected.sortedBy { it.score }.mapIndexed { i, r -> r.copy(rank = i + 1) }
                                    continue
                                }
                            }

                            val waves = plan.chunked(6)
                            var detectedCountryOnNode = prof.countryCode

                            for ((wIdx, waveVecs) in waves.withIndex()) {
                                if (!isActive) break
                                val pct = if (targets.size == 1) {
                                    (12 + (((wIdx + 1) * 84) / waves.size.coerceAtLeast(1))).coerceIn(12, 96)
                                } else {
                                    (8 + (((tPos * waves.size + wIdx + 1) * 88) / (targets.size * waves.size).coerceAtLeast(1))).coerceIn(8, 96)
                                }
                                val waveLabel = waveVecs.joinToString("/") { it.vectorId }
                                _scanState.value = _scanState.value.copy(
                                    percent = pct,
                                    summary = "موج ${wIdx + 1}/${waves.size}: تست همزمان [$waveLabel]..."
                                )

                                val laneSpecs = waveVecs.map { v -> prof.copy(preferredVectorId = v.vectorId) to activeEp } // ALAN_V301:lab_wave_vec_pin
                                val multiSession = try {
                                    UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                                } catch (_: Throwable) {
                                    null
                                } ?: continue

                                val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
                                try {
                                    for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                                        val vec = waveVecs[lIdx]
                                        val br = FullDuplexMutatorBridge(
                                            listenPort = lane.bridgePort,
                                            initialRemoteHost = activeEp,
                                            initialRemotePort = prof.port,
                                            initialVector = vec,
                                            initialCustomStride = cfg.forwardStrideBytes,
                                            initialJitterBytes = cfg.strideJitterBytes,
                                            initialRawPassthrough = vec.family == "DIRECT",
                                            initialMethodLocked = true,
                                            initialPreserveSingleTlsRecord = isRealityProfile(prof),
                                            onLog = { m -> appendLog(m) }
                                        )
                                        activeTempBridges.add(br)
                                        br.start()
                                        bridges.add(br)
                                    }

                                    if (!xrayCoreManager.startCore(multiSession.configJson)) continue
                                    val firstLane = multiSession.lanes.firstOrNull() ?: continue
                                    waitLocalHttpReady(firstLane.httpPort, 480L)

                                    val waveHits = coroutineScope {
                                        multiSession.lanes.mapIndexed { lIdx, lane ->
                                            async(Dispatchers.IO) {
                                                if (!isActive) return@async null
                                                val vec = waveVecs[lIdx]
                                                val geoRes = TunnelStreamVerifier.probeTunnelAndGeo(
                                                    httpPort = lane.httpPort,
                                                    timeoutMs = 2600L,
                                                    fetchGeo = (detectedCountryOnNode == "UN" || detectedCountryOnNode.isBlank())
                                                )
                                                if (!geoRes.ok) { // ALAN_V290_P3:log_wave_fail_reason
                                                    val wireErr = bridges[lIdx].lastWireError.ifBlank { geoRes.detail }
                                                    appendLog("[DPI-Lab] ${vec.vectorId} رد شد | خطا: $wireErr")
                                                    return@async null
                                                }

                                                // Step 2: 160KB Sustained Download Check (defeats Karaj/provincial PMTU & 16KB stall false-positives!)
                                                val dlRes = TunnelStreamVerifier.measureSustainedDownloadKbps(lane.httpPort, 5600L)
                                                if (!dlRes.ok) {
                                                    appendLog("[DPI-Lab] ${vec.vectorId} رد شد (Ping=${geoRes.latencyMs}ms): ${dlRes.reason}")
                                                    return@async null
                                                }

                                                // Step 3: Real 192KB Upload Bandwidth Test (ALAN_V290_P1:reject_dpi_ul_fail)
                                                val ulRes = TunnelStreamVerifier.measureAccurateUploadKbps(lane.httpPort, 5600L)
                                                if (!ulRes.ok) {
                                                    appendLog("[DPI-Lab] ${vec.vectorId} رد شد (آپلود ناموفق) | Ping=${geoRes.latencyMs}ms | ${dlRes.reason} | ${ulRes.reason}")
                                                    return@async null
                                                }
                                                val ulKbps = ulRes.kbps
                                                appendLog("[DPI-Lab] ${vec.vectorId} تایید شد | Ping=${geoRes.latencyMs}ms | ${dlRes.reason} | ${ulRes.reason}")
                                                Triple(vec, geoRes, ulKbps to dlRes.kbps)
                                            }
                                        }.awaitAll()
                                    }.filterNotNull()

                                    for ((vec, geoRes, bwPair) in waveHits) {
                                        val (ulKbps, dlKbps) = bwPair
                                        if (geoRes.countryCode != "UN" && geoRes.countryCode.length == 2) {
                                            detectedCountryOnNode = geoRes.countryCode
                                        }
                                        val cSpec = CountryPaletteRegistry.resolveByCode(detectedCountryOnNode)
                                        val finalRtt = geoRes.latencyMs.coerceAtLeast(1)
                                        // Bidirectional quality rank (lower = better): vectors with BOTH high DL & UL + low real Ping always rank highest!
                                        val dlVal = dlKbps.toDouble().coerceAtLeast(0.0)
                                        val ulVal = ulKbps.toDouble().coerceAtLeast(0.0)
                                        val oneWayPenalty = if (ulVal < 0.5) 2400.0 else 0.0
                                        val dlBonus = minOf(800.0, dlVal * 1.35)
                                        val ulBonus = minOf(900.0, ulVal * 2.10)
                                        val balancedBonus = minOf(650.0, kotlin.math.sqrt(dlVal * ulVal) * 2.0)
                                        val effectiveRankScore = (finalRtt.toDouble() + oneWayPenalty - dlBonus - ulBonus - balancedBonus).toFloat()
                                        val detailStr = "DL=${formatByteRate(dlKbps)} | UL=${formatByteRate(ulKbps)} | ${vec.codeName}"
                                        val rowTitle = if (targets.size == 1) {
                                            "${vec.vectorId} • ${vec.codeName}"
                                        } else {
                                            "${prof.name} [${vec.vectorId}]"
                                        }
                                        val shownEndpoint = if (useCleanIp) "$activeEp:${prof.port}" else "${prof.host}:${prof.port}"
                                        AlanCarrierMemory.recordSuccess(appContext, vec.vectorId, finalRtt, if (useCleanIp) activeEp else "")

                                        collected.add(
                                            ScanResultRow(
                                                scanType = "vector",
                                                itemId = vec.vectorId,
                                                rank = collected.size + 1,
                                                targetIndex = origIdx,
                                                boundVector = vec.vectorId,
                                                title = rowTitle,
                                                category = vec.family,
                                                endpoint = shownEndpoint,
                                                tcpMs = tcpRtt,
                                                tunnelMs = finalRtt,
                                                status = "VERIFIED",
                                                score = effectiveRankScore,
                                                detail = detailStr,
                                                countryCode = cSpec.code,
                                                flagEmoji = cSpec.flagEmoji,
                                                uploadKbps = ulKbps,
                                                downloadKbps = dlKbps.toDouble()
                                            )
                                        )
                                    }

                                    if (waveHits.isNotEmpty()) {
                                        val ranked = collected.sortedBy { it.score }
                                            .mapIndexed { i, r -> r.copy(rank = i + 1) }
                                        _scanRows.value = ranked

                                        val topForThisNode = ranked.firstOrNull { it.targetIndex == origIdx } ?: ranked.first()
                                        val mut = _profiles.value.toMutableList()
                                        if (origIdx in mut.indices) {
                                            val curItem = mut[origIdx]
                                            val renamedItem = buildFormattedProfileWithCountry(
                                                item = curItem.copy(
                                                    cachedVectorId = topForThisNode.boundVector,
                                                    status = "VERIFIED"
                                                ),
                                                countryCode = detectedCountryOnNode,
                                                seqNum = origIdx + 1,
                                                pingMs = topForThisNode.tunnelMs,
                                                renameRemark = false
                                            )
                                            mut[origIdx] = renamedItem
                                            _profiles.value = mut
                                        }

                                        // ALAN_V290_HOTFIX:complete_all_waves
                                        val bestOverall = ranked.first()
                                        winnerForAutoConnect = Triple(bestOverall.targetIndex, bestOverall.boundVector, bestOverall.endpoint)
                                        if (targets.size > 1) break
                                    }
                                } finally {
                                    xrayCoreManager.stopCore()
                                    bridges.forEach {
                                        activeTempBridges.remove(it)
                                        it.stop()
                                    }
                                }
                            }
                        }
                    } finally {
                        xrayCoreManager.probeSilentMode = false
                    }
                    saveRepositoryToDisk()
                }

                val finalRanked = _scanRows.value
                saveScanCacheToDisk()

                if (autoConnect && winnerForAutoConnect != null) {
                    val (wIdx, wVec, wEp) = winnerForAutoConnect!!
                    val bestRow = finalRanked.firstOrNull()
                    _scanState.value = ScanUiState(
                        isRunning = false,
                        mode = "auto_connecting",
                        percent = 100,
                        summary = "⚡ برنده: $wVec (${bestRow?.tunnelMs ?: 0}ms) — در حال اتصال خودکار؛ کلیک نکنید..."
                    )
                    appendLog("[DPI-Lab] اتصال خودکار به بهترین متد تاییدشده ($wVec) آغاز شد...")
                    delay(350L)
                    applyScannedVector(wVec, wIdx, wEp, true)
                } else {
                    _scanState.value = ScanUiState(
                        isRunning = false,
                        mode = "active_profile",
                        percent = 100,
                        summary = if (finalRanked.isNotEmpty()) {
                            "برنده آزمایشگاه: ${finalRanked.first().boundVector} (${finalRanked.first().tunnelMs}ms • UL ${formatByteRate(finalRanked.first().uploadKbps)}) — ${finalRanked.size} متد فعال"
                        } else {
                            "متد فعالی از تست ۱۶۰KB دانلود عبور نکرد."
                        }
                    )
                }
            } catch (_: CancellationException) {
                _scanState.value = _scanState.value.copy(isRunning = false, summary = "اسکن توسط کاربر متوقف شد.")
            } finally {
                xrayCoreManager.probeSilentMode = false
                if (_scanState.value.mode != "auto_connecting") {
                    _scanState.value = _scanState.value.copy(isRunning = false)
                }
            }
        }
    }


















    private suspend fun waitLocalHttpReady(port: Int, maxWaitMs: Long = 550L): Boolean = withContext(Dispatchers.IO) {
        val deadline = android.os.SystemClock.elapsedRealtime() + maxWaitMs
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress("127.0.0.1", port), 90)
                return@withContext true
            } catch (_: Throwable) {
            } finally {
                try { s.close() } catch (_: Throwable) {}
            }
            delay(18L)
        }
        false
    }

    private suspend fun resolveCandidateEndpointsForNode(
        node: ProfileItem,
        gen: Long,
        portEdgeCache: MutableMap<Int, List<String>>? = null,
        sampleCount: Int = 34
    ): List<String> = withContext(Dispatchers.IO) {
        val candidates = ArrayList<String>(4)
        val origHost = node.originalHost.ifBlank { node.host }.trim()
        val curHost = node.host.trim()

        if (curHost.isNotEmpty() && curHost != origHost && !CleanIpScannerEngine.isPoisonedIranIp(curHost)) {
            if (cleanIpEngine.fastTcpPingBlocking(curHost, node.port, 950) >= 0) {
                candidates.add(curHost)
            }
        }

        val resolvedOrig = cleanIpEngine.resolveUnpoisonedIpv4Blocking(origHost, 1300)
        val origAlive = if (resolvedOrig.isNotEmpty()) {
            cleanIpEngine.fastTcpPingBlocking(resolvedOrig, node.port, 1000) >= 0
        } else {
            false
        }
        if (origAlive && resolvedOrig !in candidates) {
            candidates.add(resolvedOrig)
        }

        val isCdn = cleanIpEngine.isCloudflareEdgeProfile(node)
        if (_settings.value.autoCleanIpForCf && isCdn && isGenValid(gen)) {
            val discoveredIps: List<String> = if (portEdgeCache != null && portEdgeCache.containsKey(node.port)) {
                portEdgeCache[node.port].orEmpty()
            } else if (!origAlive || candidates.isEmpty()) {
                val hits = cleanIpEngine.quickFindBestCleanIps(
                    port = node.port,
                    neededCount = 2,
                    sampleCount = sampleCount
                )
                val ips = hits.map { it.ip }
                if (portEdgeCache != null && ips.isNotEmpty()) {
                    portEdgeCache[node.port] = ips
                }
                ips
            } else {
                cleanIpEngine.getCachedHits().take(2).map { it.ip }
            }
            for (ipVal in discoveredIps) {
                if (ipVal.isNotEmpty() && ipVal !in candidates) {
                    candidates.add(ipVal)
                }
            }
        }

        if (resolvedOrig.isNotEmpty() && resolvedOrig !in candidates) {
            candidates.add(resolvedOrig)
        }
        if (candidates.isEmpty() && origHost.isNotEmpty()) {
            candidates.add(origHost)
        }
        candidates.take(3)
    }


    private suspend fun executeSingleNodePipelineUnlocked(
        gen: Long,
        rawNode: ProfileItem,
        maxVectors: Int = 12,
        isHiddenAutoNode: Boolean = false,
        rawUriForMeta: String = rawNode.uri
    ): Boolean {
        val safeNode = ensureValidProfileUri(rawNode)
        val isEnterpriseNode = EnterpriseProtocolEngine.isEnterpriseProtocol(safeNode.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(safeNode.uri)
        val isPureUserV2ray = !isEnterpriseNode && !isHiddenAutoNode && !_settings.value.applyDpiOnUserAuto
        if (isEnterpriseNode || isPureUserV2ray) {
            val protoUp = rawNode.protocol.uppercase(Locale.US)
            val rawHost = rawNode.host.ifBlank { rawNode.originalHost }.trim()
            val modeLabel = if (isEnterpriseNode) "RAW C Core ($protoUp)" else "Pure v2ray ($protoUp)"

            _telemetry.update {
                it.copy(
                    uiPhase = "HANDSHAKING",
                    isConnecting = true,
                    isConnected = false,
                    progressPercent = 35,
                    activeProfileUid = rawNode.uid,
                    activeProfileName = rawNode.name,
                    activeProtocol = protoUp,
                    activeVectorId = if (isEnterpriseNode) "RAW" else "RAW-V2RAY",
                    activeVectorName = modeLabel,
                    statusHeadline = "در حال اتصال خام $protoUp...",
                    statusDetail = "برقراری ارتباط مستقیم بدون متد و بدون فرگمنت..."
                )
            }
            appendLog("[$protoUp] شروع اتصال خام ($modeLabel) به '${rawNode.name}' ($rawHost:${rawNode.port})...")

            val resolvedIp = withContext(Dispatchers.IO) {
                cleanIpEngine.resolveUnpoisonedIpv4Blocking(rawHost, 1600).ifBlank { rawHost }
            }
            val probedRtt = withContext(Dispatchers.IO) {
                if (isEnterpriseNode) {
                    NativeOobBridge.probeEnterpriseInCCore(resolvedIp, rawNode.port, rawNode.protocol, 1600)
                } else {
                    cleanIpEngine.fastTcpPingBlocking(resolvedIp, rawNode.port, 1400)
                }
            }
            if (!isGenValid(gen)) return false
            if (probedRtt <= 0) {
                appendLog("[$protoUp] سرور پاسخ نداد ($rawHost:${rawNode.port}).")
                return false
            }

            _telemetry.update {
                it.copy(
                    progressPercent = 75,
                    statusDetail = "راه‌اندازی سرویس AlanTUN و هسته شبکه..."
                )
            }

            val rawVec = VectorCatalog.findVector("VEC-00")
            finalizeAndLockWinnerUnlocked(
                gen = gen,
                baseNode = safeNode,
                endpointIp = resolvedIp,
                vec = rawVec,
                pingMs = probedRtt.toLong(),
                isHiddenAutoNode = isHiddenAutoNode,
                rawUriForMeta = safeNode.uri
            )
            return _engineState.value == EngineState.CONNECTED
        }
        val cfg = _settings.value
        val dispName = if (isHiddenAutoNode) "Alan Smart Auto-Server" else rawNode.name
        val pinnedVecId = rawNode.preferredVectorId.trim().takeIf { it.isNotEmpty() && !it.equals("AUTO", true) }

        // FAST PATH 1: Explicit pinned vector from Lab or Editor -> Instant Direct Lock (<0.6s)!
        if (pinnedVecId != null && !isHiddenAutoNode) {
            val pinnedVec = VectorCatalog.findVector(pinnedVecId)
            val targetHost = cleanIpEngine.resolveUnpoisonedIpv4Blocking(rawNode.host.ifBlank { rawNode.originalHost }, 1200)
                .ifBlank { rawNode.host.ifBlank { rawNode.originalHost } }
            val tcpMs = cleanIpEngine.fastTcpPingBlocking(targetHost, rawNode.port, 1200)
            if (tcpMs >= 0 && isGenValid(gen)) {
                updateStageState(2, "DONE", "پینگ سرور: ${tcpMs}ms", "${tcpMs}ms")
                updateStageState(3, "DONE", "هسته Xray v26 آماده", "XRAY")
                updateStageState(4, "DONE", "قفل مستقیم متد انتخابی: ${pinnedVec.vectorId}", pinnedVec.vectorId)
                finalizeAndLockWinnerUnlocked(
                    gen = gen,
                    baseNode = rawNode,
                    endpointIp = targetHost,
                    vec = pinnedVec,
                    pingMs = tcpMs.coerceAtLeast(1).toLong(),
                    isHiddenAutoNode = false,
                    rawUriForMeta = rawUriForMeta
                )
                return true
            }
        }

        val candidateEndpoints = resolveCandidateEndpointsForNode(rawNode, gen, sampleCount = 32)
        if (candidateEndpoints.isEmpty()) return false

        val balancedPlan = UriConfigCodec.buildBalancedRacePlan(rawNode, cfg).take(maxVectors.coerceAtLeast(1))
        var winningOutcome: Triple<String, BypassVector, Long>? = null

        outerEndpointLoop@ for (ep in candidateEndpoints) {
            if (!isGenValid(gen)) return false
            val tcpMs = cleanIpEngine.fastTcpPingBlocking(ep, rawNode.port, 1150)
            if (tcpMs < 0) continue

            updateStageState(2, "DONE", "پینگ TCP: ${tcpMs}ms", "${tcpMs}ms")
            updateStageState(3, "DONE", "هسته ۶ مسیره موازی Xray v26 آماده", "6-LANE")

            // Split vectors into parallel waves of up to 6 simultaneous lanes!
            val waves = balancedPlan.chunked(6)
            for ((wIdx, waveVecs) in waves.withIndex()) {
                if (!isGenValid(gen)) return false
                val pct = (32 + (((wIdx + 1) * 58) / waves.size.coerceAtLeast(1))).coerceIn(32, 92)
                val vecLabels = waveVecs.joinToString("/") { it.vectorId }
                _telemetry.update {
                    it.copy(
                        progressPercent = pct,
                        statusDetail = "مسابقه موازی [$vecLabels] روی $dispName..."
                    )
                }
                updateStageState(5, "ACTIVE", "تست همزمان ${waveVecs.size} متد روی $dispName", waveVecs.first().vectorId)

                val laneSpecs = waveVecs.map { v -> rawNode.copy(preferredVectorId = v.vectorId) to ep } // ALAN_V301:connect_wave_vec_pin
                val multiSession = try {
                    UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                } catch (_: Throwable) {
                    null
                } ?: continue

                val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
                xrayCoreManager.probeSilentMode = true
                try {
                    for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                        val vec = waveVecs[lIdx]
                        val br = FullDuplexMutatorBridge(
                            listenPort = lane.bridgePort,
                            initialRemoteHost = ep,
                            initialRemotePort = rawNode.port,
                            initialVector = vec,
                            initialCustomStride = cfg.forwardStrideBytes,
                            initialJitterBytes = cfg.strideJitterBytes,
                            initialRawPassthrough = vec.family == "DIRECT",
                            initialMethodLocked = true,
                            initialPreserveSingleTlsRecord = isRealityProfile(rawNode)
                        )
                        br.start()
                        bridges.add(br)
                    }

                    if (!xrayCoreManager.startCore(multiSession.configJson)) continue
                    val firstLane = multiSession.lanes.firstOrNull() ?: continue
                    waitLocalHttpReady(firstLane.httpPort, 480L)

                    val waveResults: List<Pair<BypassVector, Long>?> = coroutineScope {
                        multiSession.lanes.mapIndexed { lIdx, lane ->
                            async(Dispatchers.IO) {
                                if (!isGenValid(gen)) return@async null
                                val vec = waveVecs[lIdx]
                                val fp = (if (EnterpriseProtocolEngine.isEnterpriseProtocol(rawNode.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(rawNode.uri)) {
                        val entHost = rawNode.host.ifBlank { rawNode.originalHost }
                        NativeOobBridge.startEnterpriseRawInCCore(entHost, rawNode.port, rawNode.protocol)
                        val rawRtt = NativeOobBridge.probeEnterpriseInCCore(entHost, rawNode.port, rawNode.protocol, 1200)
                        val rtt = if (rawRtt > 0) rawRtt else 120
                        ProbeVerdict(true, rtt.toLong(), 204)
                    } else {
                        TunnelStreamVerifier.fastProbe(lane.httpPort, 2300L)
                    })
                                if (!fp.ok) return@async null
                                val rtt = fp.latencyMs.coerceAtLeast(1L)
                                val dlCheck = TunnelStreamVerifier.measureSustainedDownloadKbps(lane.httpPort, 4200L)
                                if (!dlCheck.ok) {
                                    appendLog("[Verifier] ${vec.vectorId} رد شد: ${dlCheck.reason} (Ping=${rtt}ms)")
                                    return@async null
                                }
                                var scoreMs = rtt
                                if (cfg.verifyUploadStream) {
                                    // ALAN_V290_P1:reject_verifier_ul_fail
                                    val ulCheck = TunnelStreamVerifier.measureAccurateUploadKbps(lane.httpPort, 4600L)
                                    if (!ulCheck.ok) {
                                        appendLog("[Verifier] ${vec.vectorId} رد شد: ${ulCheck.reason} (Ping=${rtt}ms)")
                                        return@async null
                                    }
                                    val ulKbps = ulCheck.kbps
                                    scoreMs = (rtt - minOf(150.0, ulKbps * 0.30)).toLong().coerceAtLeast(1L)
                                    appendLog("[Verifier] ${vec.vectorId} تایید شد | Ping=${rtt}ms | ${dlCheck.reason} | ${ulCheck.reason} | Score=$scoreMs")
                                }
                                vec to scoreMs
                            }
                        }.awaitAll()
                    }

                    val bestInWave = waveResults.filterNotNull().minByOrNull { it.second }
                    if (bestInWave != null) {
                        winningOutcome = Triple(ep, bestInWave.first, bestInWave.second)
                        break@outerEndpointLoop
                    }
                } finally {
                    xrayCoreManager.stopCore()
                    bridges.forEach { it.stop() }
                    xrayCoreManager.probeSilentMode = false
                }
            }
        }

        val winner = winningOutcome ?: return false
        if (!isGenValid(gen)) return false
        finalizeAndLockWinnerUnlocked(
            gen = gen,
            baseNode = rawNode,
            endpointIp = winner.first,
            vec = winner.second,
            pingMs = winner.third,
            isHiddenAutoNode = isHiddenAutoNode,
            rawUriForMeta = rawUriForMeta
        )
        return true
    }



    private suspend fun finalizeAndLockWinnerUnlocked(
        gen: Long,
        baseNode: ProfileItem,
        endpointIp: String,
        vec: BypassVector,
        pingMs: Long,
        isHiddenAutoNode: Boolean,
        rawUriForMeta: String
    ) {
        if (!isGenValid(gen)) return
        val effectiveNode: ProfileItem = if (cleanIpEngine.isCloudflareEdgeProfile(baseNode) && endpointIp != baseNode.originalHost) {
            cleanIpEngine.buildProfileWithCleanIp(
                baseNode,
                com.alan.ripdpi.ui.CleanIpHit(ip = endpointIp, port = baseNode.port, latencyMs = pingMs.toInt(), colo = "CF"),
                0
            ) ?: baseNode.copy(host = endpointIp)
        } else {
            baseNode.copy(host = endpointIp)
        }

        val runtimeProfile = if (isHiddenAutoNode) {
            effectiveNode.copy(
                uid = "__SMART_AUTO__",
                name = "Alan Smart Auto-Server",
                cachedVectorId = vec.vectorId,
                pingMs = pingMs.toInt(),
                status = "VERIFIED"
            )
        } else {
            updateProfileStatus(baseNode.uid, vec.vectorId, pingMs.toInt(), "VERIFIED")
            if (endpointIp != baseNode.host && cleanIpEngine.isCloudflareEdgeProfile(baseNode)) {
                val listMut = _profiles.value.toMutableList()
                val idx = listMut.indexOfFirst { it.uid == baseNode.uid }
                if (idx >= 0) {
                    listMut[idx] = effectiveNode.copy(
                        uid = baseNode.uid,
                        name = baseNode.name,
                        preferredVectorId = baseNode.preferredVectorId,
                        isSelected = listMut[idx].isSelected,
                        cachedVectorId = vec.vectorId,
                        pingMs = pingMs.toInt(),
                        status = "VERIFIED"
                    )
                    _profiles.value = listMut
                    saveRepositoryToDisk()
                }
            }
            effectiveNode
        }

        if (isHiddenAutoNode) {
            savePoolWinnerMeta(rawUriForMeta, vec.vectorId, endpointIp, pingMs.toInt())
            _selectedIndex.value = -1
        }

        updateStageState(5, "DONE", "برنده: ${runtimeProfile.name}", vec.vectorId)
        updateStageState(6, "DONE", "سلامت تونل تایید شد (${pingMs}ms)", "${pingMs}ms")
        updateStageState(7, "ACTIVE", "راه‌اندازی تونل سراسری AlanTUN...", "TUN")

        launchLockedProfileUnlocked(gen, runtimeProfile, vec, pingMs)

        if (isHiddenAutoNode && _engineState.value == EngineState.CONNECTED) {
            _selectedIndex.value = -1
            _telemetry.update {
                it.copy(
                    selectedIndex = -1,
                    activeProfileUid = "__SMART_AUTO__",
                    activeProfileName = "Alan Smart Auto-Server"
                )
            }
        }
    }

    private suspend fun executeSmartHuntUnlocked(gen: Long) {
        var lockedWinner = false
        _selectedIndex.value = -1
        if (_profiles.value.any { it.isSelected }) {
            _profiles.value = _profiles.value.map { it.copy(isSelected = false) }
        }
        _settings.update { it.copy(autoPilot = true) }

        val targetCountry = _settings.value.preferredAutoCountry.trim().uppercase(Locale.US).ifBlank { "AUTO" }
        val targetSpec = if (targetCountry == "AUTO") null else CountryPaletteRegistry.resolveByCode(targetCountry)
        val targetBanner = if (targetSpec != null && targetCountry != "AUTO") {
            "${targetSpec.flagEmoji} ${targetSpec.nameFa}"
        } else {
            "سریع‌ترین لوکیشن"
        }

        _engineState.value = EngineState.HUNTING_BEST
        _telemetry.update {
            it.copy(
                selectedIndex = -1,
                activeProfileUid = "__SMART_AUTO__",
                activeProfileName = "Alan Smart Auto-Server ($targetBanner)",
                uiPhase = "HUNTING",
                isConnecting = true,
                isConnected = false,
                progressPercent = 8,
                statusHeadline = "اتصال خودکار ($targetBanner)...",
                statusDetail = "دریافت سرورهای ریپازیتوری هوشمند گیت‌هاب..."
            )
        }
        updateStageState(1, "ACTIVE", "دریافت ریپازیتوری گیت‌هاب ($targetBanner)...", targetCountry)
        _taskProgress.value = TaskProgressState(active = true, percent = 8, message = "دریافت ریپازیتوری ($targetBanner)...")

        val repoNodes = syncInternalOfficialAutoPoolSuspend()
        if (repoNodes.isEmpty()) {
            updateStageState(1, "FAILED", "ریپازیتوری خودکار در دسترس نیست", "ERR")
            _engineState.value = EngineState.ERROR
            _taskProgress.value = TaskProgressState(active = false)
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "ریپازیتوری خودکار در دسترس نیست",
                    statusDetail = "اینترنت خود را بررسی کنید و دوباره تلاش کنید."
                )
            }
            return
        }

        // Filter by user's desired country from the Auto-Repo Location Menu!
        val filteredByCountry = if (targetCountry != "AUTO") {
            repoNodes.filter { it.countryCode.equals(targetCountry, ignoreCase = true) }
        } else {
            repoNodes
        }
        val activePool = if (filteredByCountry.isNotEmpty()) {
            filteredByCountry
        } else {
            appendLog("[AutoPool] No servers found for $targetCountry in current repo; falling back to all locations.")
            repoNodes
        }

        updateStageState(1, "DONE", "${detectNetworkOperatorLabel()} • ${activePool.size} سرور ($targetBanner)", "${activePool.size}")

        // Step 1: Fast-Resume on top prior verified winner matching target country
        val priorWinners = activePool
            .filter { it.status == "VERIFIED" && it.cachedVectorId.isNotBlank() }
            .sortedBy { if (it.pingMs > 0) it.pingMs else 99999 }
        for (fastNode in priorWinners.take(1)) {
            if (!isGenValid(gen)) return
            if (executeSingleNodePipelineUnlocked(gen, fastNode, maxVectors = 6, isHiddenAutoNode = true, rawUriForMeta = fastNode.uri)) {
                return
            }
        }

        val verifiedH = activePool.filter { it.status == "VERIFIED" }
        val othersH = activePool.filter { it.status != "VERIFIED" }.shuffled()
        val allNodes = verifiedH + othersH.take(70)

        val portEdgeCache = HashMap<Int, List<String>>()
        val cdnPorts = allNodes.filter { cleanIpEngine.isCloudflareEdgeProfile(it) }.map { it.port }.distinct().sorted()
        if (_settings.value.autoCleanIpForCf && cdnPorts.isNotEmpty()) {
            updateStageState(2, "ACTIVE", "کشف لبه‌های تمیز CDN...", "EDGE")
            for (pNum in cdnPorts.take(2)) {
                if (!isGenValid(gen)) return
                val edges = cleanIpEngine.quickFindBestCleanIps(port = pNum, neededCount = 2, sampleCount = 28)
                if (edges.isNotEmpty()) {
                    portEdgeCache[pNum] = edges.map { it.ip }
                }
            }
        }

        if (!isGenValid(gen)) return
        updateStageState(2, "ACTIVE", "غربالگری موازی TCP روی ${allNodes.size} سرور ($targetBanner)...", "SCAN")
        _telemetry.update { it.copy(progressPercent = 28, statusDetail = "غربالگری موازی ${allNodes.size} سرور ($targetBanner)...") }

        val tcpSem = Semaphore(24)
        val reachablePool = java.util.Collections.synchronizedList(ArrayList<Triple<Int, ProfileItem, String>>())

        coroutineScope {
            allNodes.map { nd ->
                async(Dispatchers.IO) {
                    if (!isGenValid(gen)) return@async
                    tcpSem.withPermit {
                        if (!isGenValid(gen)) return@withPermit
                        val ep = if (cleanIpEngine.isCloudflareEdgeProfile(nd) && portEdgeCache.containsKey(nd.port)) {
                            portEdgeCache[nd.port]!!.first()
                        } else {
                            val orig = nd.originalHost.ifBlank { nd.host }
                            if (nd.host != orig && !CleanIpScannerEngine.isPoisonedIranIp(nd.host)) {
                                nd.host
                            } else {
                                cleanIpEngine.resolveUnpoisonedIpv4Blocking(orig, 1200)
                            }
                        }
                        if (ep.isEmpty()) return@withPermit
                        val ms = cleanIpEngine.fastTcpPingBlocking(ep, nd.port, 1100)
                        if (ms >= 0) {
                            reachablePool.add(Triple(ms, nd, ep))
                        }
                    }
                }
            }.awaitAll()
        }

        if (!isGenValid(gen)) return
        val shortlist = reachablePool.sortedBy { it.first }.take(12)

        if (shortlist.isEmpty()) {
            updateStageState(2, "FAILED", "پاسخی از سرورها دریافت نشد", "TIMEOUT")
            _engineState.value = EngineState.ERROR
            _taskProgress.value = TaskProgressState(active = false)
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "سرور فعالی پاسخ نداد",
                    statusDetail = "لوکیشن دیگری انتخاب کنید یا وضعیت اینترنت را بررسی کنید."
                )
            }
            return
        }

        updateStageState(2, "DONE", "${shortlist.size} سرور برتر آماده مسابقه موازی", "${shortlist.first().first}ms")
        updateStageState(3, "DONE", "موتور ۶ مسیره موازی Xray v26 آماده", "6-LANE")

        val cfg = _settings.value
        val candidateBatches = shortlist.chunked(6)
        val roundVecIds = listOf("VEC-30", // ALAN_V301:hunt_non_tls13_pad
             "VEC-29", "VEC-27", "VEC-28", "VEC-24", "VEC-25", "VEC-26", "VEC-21", "VEC-17") // ALAN_V290_P2:hunt_vecs

        for ((bIdx, batch) in candidateBatches.withIndex()) {
            if (!isGenValid(gen)) return
            val laneSpecs = batch.map { it.second to it.third }
            val multiSession = try {
                UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
            } catch (_: Throwable) {
                null
            } ?: continue

            val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
            xrayCoreManager.probeSilentMode = true
            try {
                for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                    val initVec = if (cleanIpEngine.isDomesticOrDirectTunnel(lane.profile)) {
                        VectorCatalog.findVector("VEC-00")
                    } else {
                        VectorCatalog.findVector(lane.profile.cachedVectorId.ifBlank { roundVecIds.first() })
                    }
                    val br = FullDuplexMutatorBridge(
                        listenPort = lane.bridgePort,
                        initialRemoteHost = batch[lIdx].third,
                        initialRemotePort = lane.remotePort,
                        initialVector = initVec,
                        initialCustomStride = cfg.forwardStrideBytes,
                        initialJitterBytes = cfg.strideJitterBytes,
                        initialRawPassthrough = initVec.family == "DIRECT",
                        initialPreserveSingleTlsRecord = isRealityProfile(lane.profile)
                    )
                    br.start()
                    bridges.add(br)
                }

                if (!xrayCoreManager.startCore(multiSession.configJson)) continue
                waitLocalHttpReady(multiSession.lanes.first().httpPort, 450L)

                for ((rIdx, roundVid) in roundVecIds.withIndex()) {
                    if (!isGenValid(gen)) return
                    val pct = (42 + (((bIdx * roundVecIds.size + rIdx + 1) * 50) / (candidateBatches.size * roundVecIds.size).coerceAtLeast(1))).coerceIn(42, 94)
                    val msg = "مسابقه همزمان ${batch.size} سرور ($targetBanner) • موج ${rIdx + 1}..."
                    _telemetry.update { it.copy(progressPercent = pct, statusDetail = msg) }
                    _taskProgress.value = TaskProgressState(active = true, percent = pct, message = msg)
                    updateStageState(5, "ACTIVE", msg, roundVid)

                    val activeVecs = ArrayList<BypassVector>(multiSession.lanes.size)
                    for ((lIdx, lane) in multiSession.lanes.withIndex()) {
                        val vec = if (cleanIpEngine.isDomesticOrDirectTunnel(lane.profile)) {
                            VectorCatalog.findVector("VEC-00")
                        } else if (rIdx == 0 && lane.profile.cachedVectorId.isNotBlank()) {
                            VectorCatalog.findVector(lane.profile.cachedVectorId)
                        } else {
                            VectorCatalog.findVector(roundVid)
                        }
                        activeVecs.add(vec)
                        if (rIdx > 0) {
                            bridges[lIdx].updateRoute(
                                remoteHost = batch[lIdx].third,
                                remotePort = lane.remotePort,
                                vector = vec,
                                customStride = cfg.forwardStrideBytes,
                                jitterBytes = cfg.strideJitterBytes,
                                rawPassthrough = vec.family == "DIRECT",
                                flushExistingPool = true
                            )
                        }
                    }

                    val roundWinners = coroutineScope {
                        multiSession.lanes.mapIndexed { lIdx, lane ->
                            async(Dispatchers.IO) {
                                if (!isGenValid(gen)) return@async null
                                val fp = TunnelStreamVerifier.fastProbe(lane.httpPort, 2200L)
                                if (!fp.ok) return@async null
                                val rtt = fp.latencyMs.coerceAtLeast(1L)
                                Triple(rtt, batch[lIdx], activeVecs[lIdx])
                            }
                        }.awaitAll()
                    }.filterNotNull().sortedBy { it.first }

                    if (roundWinners.isNotEmpty()) {
                        val (winMs, winTriple, winVec) = roundWinners.first()
                        xrayCoreManager.stopCore()
                        bridges.forEach { it.stop() }
                        xrayCoreManager.probeSilentMode = false
                        lockedWinner = true
                        finalizeAndLockWinnerUnlocked(
                            gen = gen,
                            baseNode = winTriple.second,
                            endpointIp = winTriple.third,
                            vec = winVec,
                            pingMs = winMs,
                            isHiddenAutoNode = true,
                            rawUriForMeta = winTriple.second.uri
                        )
                        return
                    }
                }
            } finally {
                if (!lockedWinner) {
                    xrayCoreManager.stopCore()
                    bridges.forEach { it.stop() }
                }
                xrayCoreManager.probeSilentMode = false
            }
        }

        updateStageState(5, "FAILED", "هیچ سروری تونل پایدار باز نکرد", "FAIL")
        _engineState.value = EngineState.ERROR
        _taskProgress.value = TaskProgressState(active = false)
        _telemetry.update {
            it.copy(
                uiPhase = "ERROR",
                isConnecting = false,
                isConnected = false,
                statusHeadline = "اتصال خودکار ناموفق بود",
                statusDetail = "لوکیشن دیگری انتخاب کنید یا مجدداً تلاش کنید."
            )
        }
    }



    private fun rebuildAvailableRepoLocations(nodes: List<ProfileItem>, reportJsonRaw: String = "") {
        val reportPingMap = HashMap<String, Int>()
        var updatedLabel = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        var totalScanned = nodes.size
        var totalVerified = nodes.size

        if (reportJsonRaw.isNotBlank()) {
            try {
                val j = org.json.JSONObject(reportJsonRaw)
                totalScanned = j.optInt("total_candidates_scanned", nodes.size).coerceAtLeast(nodes.size)
                totalVerified = j.optInt("total_verified_exported", nodes.size)
                val isoStr = j.optString("generated_at_iso", "")
                if (isoStr.length >= 16) {
                    updatedLabel = isoStr.substring(11, 16)
                }
                val locArr = j.optJSONArray("available_locations")
                if (locArr != null) {
                    for (i in 0 until locArr.length()) {
                        val o = locArr.getJSONObject(i)
                        val c = o.optString("code", "").uppercase(Locale.US)
                        val p = o.optInt("avg_ping_ms", -1)
                        if (c.length == 2 && p > 0) reportPingMap[c] = p
                    }
                }
            } catch (_: Throwable) {
            }
        }

        val grouped = nodes.groupBy { it.countryCode.uppercase(Locale.US).ifBlank { "UN" } }
        val countryOptions = ArrayList<RepoLocationOption>()

        val globalPings = nodes.mapNotNull { it.pingMs.takeIf { p -> p > 0 } }
        val globalAvg = if (globalPings.isNotEmpty()) globalPings.average().toInt() else -1

        countryOptions.add(
            RepoLocationOption(
                countryCode = "AUTO",
                countryNameFa = "سریع‌ترین (همه لوکیشن‌ها)",
                countryNameEn = "Smart Fastest",
                flagEmoji = "⚡",
                flagStripeColors = listOf(0xFFF5C451, 0xFF10B981, 0xFFF5C451),
                serverCount = nodes.size,
                avgPingMs = globalAvg
            )
        )

        grouped.entries
            .sortedByDescending { (if (it.key != "UN") 100000 else 0) + it.value.size }
            .forEach { (cc, list) ->
                val spec = CountryPaletteRegistry.resolveByCode(cc)
                val pings = list.mapNotNull { it.pingMs.takeIf { p -> p > 0 } }
                val avgP = when {
                    pings.isNotEmpty() -> pings.average().toInt()
                    reportPingMap.containsKey(cc) -> reportPingMap[cc] ?: -1
                    else -> -1
                }
                countryOptions.add(
                    RepoLocationOption(
                        countryCode = spec.code,
                        countryNameFa = if (spec.code == "UN") "سایر لوکیشن‌ها" else spec.nameFa,
                        countryNameEn = spec.nameEn,
                        flagEmoji = spec.flagEmoji,
                        flagStripeColors = spec.stripeColors,
                        serverCount = list.size,
                        avgPingMs = avgP
                    )
                )
            }

        _availableRepoLocations.value = countryOptions
        _repoScanReport.value = RepoScanReportSummary(
            updatedAtLabel = updatedLabel,
            totalScanned = totalScanned,
            totalVerified = totalVerified,
            activeLocationsCount = (countryOptions.size - 1).coerceAtLeast(1),
            sourceLabel = "GitHub Auto-Repo"
        )
    }

    override fun selectAutoRepoCountry(countryCode: String, reconnectIfActive: Boolean) {
        val cleanCode = countryCode.trim().uppercase(Locale.US).ifBlank { "AUTO" }
        _selectedIndex.value = -1
        if (_profiles.value.any { it.isSelected }) {
            _profiles.value = _profiles.value.map { it.copy(isSelected = false) }
        }
        _settings.update { it.copy(autoPilot = true, preferredAutoCountry = cleanCode) }
        saveSettingsToDisk()

        val locSpec = if (cleanCode == "AUTO") null else CountryPaletteRegistry.resolveByCode(cleanCode)
        val labelFa = if (locSpec == null || cleanCode == "AUTO") {
            "حالت خودکار • سریع‌ترین لوکیشن"
        } else {
            "حالت خودکار • ${locSpec.flagEmoji} ${locSpec.nameFa}"
        }

        if (!_telemetry.value.isConnected || reconnectIfActive) {
            _telemetry.update {
                it.copy(
                    selectedIndex = -1,
                    activeProfileUid = "__SMART_AUTO__",
                    activeProfileName = labelFa,
                    countryCode = locSpec?.code ?: "UN",
                    countryName = locSpec?.nameFa ?: "خودکار",
                    flagEmoji = locSpec?.flagEmoji ?: "⚡",
                    flagStripeColors = locSpec?.stripeColors ?: it.flagStripeColors
                )
            }
        }
        appendLog("[AutoPool] Target location filter set to: $cleanCode")

        if (reconnectIfActive) {
            if (_engineState.value == EngineState.CONNECTED || _telemetry.value.isConnecting || _telemetry.value.isConnected) {
                disconnectTunnel()
            }
            startSmartConnect()
        }
    }

    override fun refreshAutoRepoCatalog() {
        scope.launch(Dispatchers.IO) {
            _taskProgress.value = TaskProgressState(active = true, percent = 25, message = "بروزرسانی لیست لوکیشن‌های ریپازیتوری...")
            val nodes = syncInternalOfficialAutoPoolSuspend()
            _taskProgress.value = TaskProgressState(
                active = false,
                percent = 100,
                message = if (nodes.isNotEmpty()) "ریپازیتوری بروز شد (${nodes.size} سرور فعال)" else "خطا در دریافت ریپازیتوری"
            )
        }
    }

    private fun buildFormattedProfileWithCountry(
        item: ProfileItem,
        countryCode: String,
        seqNum: Int,
        pingMs: Int = item.pingMs,
        renameRemark: Boolean = true
    ): ProfileItem {
        val cleanCc = countryCode.trim().uppercase(Locale.US).let { if (it == "UK") "GB" else it }
        val spec = CountryPaletteRegistry.resolveByCode(if (cleanCc.length == 2) cleanCc else item.countryCode)
        val afterBracket = if (item.name.contains("]")) item.name.substringAfter("]") else item.name
        val strippedBase = afterBracket
            .substringBefore("[⚡")
            .substringBefore("[Edge-")
            .dropWhile { !it.isLetterOrDigit() }
            .trim()
            .ifBlank { item.protocol }

        val formattedTitle = if (renameRemark && spec.code != "UN") {
            "${spec.flagEmoji} ${spec.nameFa} [${spec.code}-${"%02d".format(seqNum.coerceAtLeast(1))}] • ${strippedBase.take(26)}"
        } else {
            item.name
        }
        val updatedUri = if (renameRemark && formattedTitle != item.name) {
            UriConfigCodec.updateUriRemarkName(item.uri, formattedTitle)
        } else {
            item.uri
        }

        return item.copy(
            name = formattedTitle,
            uri = updatedUri,
            pingMs = pingMs,
            countryCode = spec.code,
            countryName = spec.nameFa,
            flagEmoji = spec.flagEmoji,
            flagStripeColors = spec.stripeColors,
            accentPrimaryColor = spec.accentPrimary,
            accentSecondaryColor = spec.accentSecondary
        )
    }

    override fun autoRenameConfigsWithLocation(onlySelectedIndices: List<Int>) {
        val current = _profiles.value
        if (current.isEmpty()) return
        val selSet = onlySelectedIndices.toSet()
        val perCountryCounter = HashMap<String, Int>()

        val updated = current.mapIndexed { idx, item ->
            if (selSet.isNotEmpty() && idx !in selSet) {
                item
            } else {
                val explicitIso = UriConfigCodec.extractExplicitIsoFromTitle(item.name)
                val detected = when {
                    explicitIso.isNotEmpty() -> explicitIso
                    item.countryCode != "UN" && item.countryCode.isNotBlank() -> item.countryCode
                    else -> CountryPaletteRegistry.detectCountry(item.name, item.originalHost.ifBlank { item.host }, item.sni).code
                }
                val nextSeq = (perCountryCounter[detected] ?: 0) + 1
                perCountryCounter[detected] = nextSeq
                buildFormattedProfileWithCountry(item, detected, nextSeq, item.pingMs, renameRemark = true)
            }
        }
        _profiles.value = updated
        saveRepositoryToDisk()
        appendLog("[Repository] Auto-renamed configs with location flags & ISO tags.")
    }

    override fun deleteSelectedConfigs(indices: List<Int>) {
        val toRemove = indices.toSet()
        if (toRemove.isEmpty()) return
        val remaining = _profiles.value.filterIndexed { idx, _ -> idx !in toRemove }
        _profiles.value = remaining
        if (_selectedIndex.value >= remaining.size) {
            _selectedIndex.value = (remaining.size - 1).coerceAtLeast(-1)
        }
        saveRepositoryToDisk()
        appendLog("[Repository] Deleted ${toRemove.size} selected profile(s).")
    }

    override fun importQrPayload(rawQrText: String): Int {
        val clean = rawQrText.trim()
        if (clean.isEmpty()) return 0
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
            addSubscription(clean, "QR-Subscription")
            return 1
        }
        val beforeCount = _profiles.value.size
        importConfigs(clean)
        return (_profiles.value.size - beforeCount).coerceAtLeast(0)
    }

    override fun shareOrExportSelectedConfigs(indices: List<Int>, asBase64Sub: Boolean): String {
        val current = _profiles.value
        val picked = if (indices.isEmpty()) current else indices.mapNotNull { current.getOrNull(it) }
        val rawText = picked.joinToString("\n") { it.uri }
        if (!asBase64Sub || rawText.isEmpty()) return rawText
        return android.util.Base64.encodeToString(rawText.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
    }

    override fun pingSingleConfig(index: Int, realTunnelPing: Boolean) {
        val list = _profiles.value
        if (index !in list.indices) return
        val target = list[index]
        if (EnterpriseProtocolEngine.isEnterpriseProtocol(target.protocol) || !realTunnelPing) {
            scope.launch(Dispatchers.IO) {
                val rtt = EnterpriseProtocolEngine.probeEnterpriseEndpointBlocking(
                    target.host.ifBlank { target.originalHost },
                    target.port,
                    target.protocol,
                    1400
                )
                _profiles.update { cur ->
                    cur.mapIndexed { idx, it ->
                        if (idx == index) {
                            if (rtt > 0) it.copy(pingMs = rtt, status = "VERIFIED")
                            else it.copy(pingMs = -1, status = "DEAD")
                        } else it
                    }
                }
                saveRepositoryToDisk()
                appendLog("[Ping] '${target.name}' (${target.protocol}) -> ${if (rtt > 0) "${rtt}ms" else "Timeout"}")
            }
        } else {
            realTunnelPingConfigs(listOf(index), false)
        }
    }


    override fun realTunnelPingConfigs(selectedIndices: List<Int>, autoRenameWithLocation: Boolean) {
        scope.launch {
            val all = _profiles.value
            if (all.isEmpty()) return@launch
            val targetPairs = if (selectedIndices.isNotEmpty()) {
                selectedIndices.distinct().filter { it in all.indices }.map { it to all[it] }
            } else {
                all.mapIndexed { idx, item -> idx to item }
            }
            if (targetPairs.isEmpty()) return@launch

            _taskProgress.value = TaskProgressState(
                active = true,
                percent = 6,
                message = "پینگ واقعی تونل و تشخیص لوکیشن روی ${targetPairs.size} کانفیگ..."
            )

            val cfg = _settings.value
            val resultsMap = java.util.concurrent.ConcurrentHashMap<String, LaneGeoPingResult>()
            var sharedCfIp = ""
            if (cfg.autoCleanIpForCf && targetPairs.any { cleanIpEngine.isCloudflareEdgeProfile(it.second) }) {
                val bestCf = cleanIpEngine.quickFindBestCleanIps(port = 443, neededCount = 1, sampleCount = 24)
                if (bestCf.isNotEmpty()) sharedCfIp = bestCf.first().ip
            }

            pipelineMutex.withLock {
                if (_engineState.value == EngineState.CONNECTED) {
                    teardownActiveRuntime()
                    _engineState.value = EngineState.DISCONNECTED
                }
                val chunkSize = 6
                val chunks = targetPairs.chunked(chunkSize)
                for ((cIdx, chunk) in chunks.withIndex()) {
                    if (!isActive) break
                    val laneSpecs = ArrayList<Pair<ProfileItem, String>>()
                    for ((_, prof) in chunk) {
                        val origHost = prof.host.ifBlank { prof.originalHost }
                        var ep = withContext(Dispatchers.IO) {
                            cleanIpEngine.resolveUnpoisonedIpv4Blocking(origHost, 1200)
                        }
                        if (ep.isEmpty() && sharedCfIp.isNotEmpty() && cleanIpEngine.isCloudflareEdgeProfile(prof)) {
                            ep = sharedCfIp
                        }
                        if (ep.isNotEmpty()) {
                            laneSpecs.add(prof to ep)
                        } else {
                            resultsMap[prof.uid] = LaneGeoPingResult(ok = false, latencyMs = -1, detail = "DNS Fail")
                        }
                    }

                    if (laneSpecs.isNotEmpty()) {
                        val multiSession = try {
                            UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                        } catch (_: Throwable) {
                            null
                        }
                        if (multiSession != null && multiSession.lanes.isNotEmpty()) {
                            val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
                            xrayCoreManager.probeSilentMode = true
                            try {
                                for (lane in multiSession.lanes) { // ALAN_V301:ping_vec_safe
                                    val plan = UriConfigCodec.buildBalancedRacePlan(lane.profile, cfg)
                                    val vec = if (Vec31Tls13Engine.isVec31VectorId(lane.profile.preferredVectorId)) plan.first() else (plan.firstOrNull { it.family != "TLS13_PAD" } ?: plan.first())
                                    val br = FullDuplexMutatorBridge(
                                        listenPort = lane.bridgePort,
                                        initialRemoteHost = lane.remoteHost,
                                        initialRemotePort = lane.remotePort,
                                        initialVector = vec,
                                        initialCustomStride = cfg.forwardStrideBytes,
                                        initialJitterBytes = cfg.strideJitterBytes,
                                        initialRawPassthrough = vec.family == "DIRECT",
                                        initialPreserveSingleTlsRecord = isRealityProfile(lane.profile)
                                    )
                                    br.start()
                                    bridges.add(br)
                                }
                                if (xrayCoreManager.startCore(multiSession.configJson)) {
                                    waitLocalHttpReady(multiSession.lanes.first().httpPort, 500L)
                                    coroutineScope {
                                        multiSession.lanes.mapIndexed { lIdx, lane ->
                                            async(Dispatchers.IO) {
                                                var res = TunnelStreamVerifier.probeTunnelAndGeo(
                                                    httpPort = lane.httpPort,
                                                    timeoutMs = 2600L,
                                                    fetchGeo = true
                                                )
                                                if (!res.ok) {
                                                    // Second chance with Zero-OOB fallback vector (VEC-17) for Railway/Envoy servers!
                                                    val plan = UriConfigCodec.buildBalancedRacePlan(lane.profile, cfg)
                                                    val altVec = plan.firstOrNull { it.vectorId == "VEC-17" } ?: plan.getOrNull(1)
                                                    if (altVec != null) {
                                                        bridges[lIdx].updateRoute(
                                                            remoteHost = lane.remoteHost,
                                                            remotePort = lane.remotePort,
                                                            vector = altVec,
                                                            customStride = cfg.forwardStrideBytes,
                                                            jitterBytes = cfg.strideJitterBytes,
                                                            rawPassthrough = altVec.family == "DIRECT",
                                                            flushExistingPool = true
                                                        )
                                                        res = TunnelStreamVerifier.probeTunnelAndGeo(
                                                            httpPort = lane.httpPort,
                                                            timeoutMs = 2600L,
                                                            fetchGeo = true
                                                        )
                                                    }
                                                }
                                                resultsMap[lane.profile.uid] = res
                                            }
                                        }.awaitAll()
                                    }
                                }
                            } finally {
                                xrayCoreManager.stopCore()
                                bridges.forEach { it.stop() }
                                xrayCoreManager.probeSilentMode = false
                            }
                        }
                    }

                    val doneCount = ((cIdx + 1) * chunkSize).coerceAtMost(targetPairs.size)
                    val pct = (10 + ((doneCount * 88) / targetPairs.size.coerceAtLeast(1))).coerceIn(10, 98)
                    _taskProgress.value = TaskProgressState(
                        active = true,
                        percent = pct,
                        message = "پینگ واقعی و تشخیص لوکیشن ($doneCount/${targetPairs.size})..."
                    )
                }
            }

            val countrySeq = HashMap<String, Int>()
            var aliveCount = 0
            val updatedList = _profiles.value.map { item ->
                val res = resultsMap[item.uid] ?: return@map item
                if (res.ok && res.latencyMs > 0) {
                    aliveCount++
                    val cc = if (res.countryCode != "UN" && res.countryCode.length == 2) {
                        res.countryCode
                    } else {
                        UriConfigCodec.extractExplicitIsoFromTitle(item.name).ifBlank { item.countryCode }
                    }
                    val seq = (countrySeq[cc] ?: 0) + 1
                    countrySeq[cc] = seq
                    buildFormattedProfileWithCountry(
                        item = item.copy(status = "VERIFIED"),
                        countryCode = cc,
                        seqNum = seq,
                        pingMs = res.latencyMs,
                        renameRemark = autoRenameWithLocation
                    )
                } else {
                    item.copy(pingMs = -1, status = "DEAD")
                }
            }

            _profiles.value = updatedList
            if (selectedIndices.isEmpty()) {
                sortConfigs("ping")
            } else {
                saveRepositoryToDisk()
            }
            _taskProgress.value = TaskProgressState(
                active = false,
                percent = 100,
                message = "تست کامل شد: $aliveCount از ${targetPairs.size} کانفیگ فعال و لوکیشن‌گذاری شدند"
            )
            appendLog("[RealPing] Verified $aliveCount/${targetPairs.size} configs with live GeoIP.")
        }
    }


    private val _dohServers = MutableStateFlow<List<DohServerUiItem>>(emptyList())
    override val dohServers: StateFlow<List<DohServerUiItem>> = _dohServers.asStateFlow()
    private val _dohScanState = MutableStateFlow(DohScanUiState())
    override val dohScanState: StateFlow<DohScanUiState> = _dohScanState.asStateFlow()
    private val _installedApps = MutableStateFlow<List<InstalledAppUiItem>>(emptyList())
    override val installedApps: StateFlow<List<InstalledAppUiItem>> = _installedApps.asStateFlow()
    private var dohScanJob: Job? = null
    private val dohStopSignal = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun refreshDohUiList() {
        val activeUrl = _settings.value.activeDohUrl.ifBlank { AlanDohEngine.activeDohUrl }
        val vMap = AlanDohEngine.getVerifiedResults().associateBy { it.url }
        _dohServers.value = AlanDohEngine.getAllConfiguredEndpoints().map { ep ->
            val h = vMap[ep.url]
            DohServerUiItem(ep.id, ep.name, ep.url, ep.category, h?.latencyMs ?: -1, h?.resolvedSampleIp.orEmpty(), h?.isHealthy == true, ep.url.equals(activeUrl, true), h?.statusDetail ?: "آماده تست")
        }.sortedWith(compareByDescending<DohServerUiItem> { it.isSelected }.thenByDescending { it.isHealthy }.thenBy { if (it.latencyMs > 0) it.latencyMs else Int.MAX_VALUE })
    }

    override fun startDohScan(testDomain: String) {
        dohScanJob?.cancel()
        dohStopSignal.set(false)
        dohScanJob = scope.launch {
            _dohScanState.update { it.copy(isRunning = true, percent = 5, summary = "در حال اسکن سرورهای DoH...") }
            AlanDohEngine.verifyCertAndSni = _scannerPrefs.value.dnsVerifyCert
        AlanDohEngine.preferredScanPort = _scannerPrefs.value.dnsPreferredPort.toIntOrNull()?.coerceIn(1, 65535) ?: 0
        val w = AlanDohEngine.runFullDohScan(testDomain.ifBlank { "github.com" }, dohStopSignal, { appendLog(it) }) { pct, t, tot, _, s ->
                _dohScanState.update { it.copy(isRunning = true, percent = pct, testedCount = t, totalCount = tot, summary = s) }
                refreshDohUiList()
            }
            if (w.isNotEmpty()) {
                val b = w.first()
                _settings.update { it.copy(activeDohUrl = b.url) }
                saveSettingsToDisk()
                _dohScanState.update { it.copy(isRunning = false, percent = 100, activeDohUrl = b.url, activeDohName = b.name, summary = "بهترین DoH قفل شد: ${b.name} (${b.latencyMs}ms)") }
            } else {
                _dohScanState.update { it.copy(isRunning = false, percent = 100, summary = "پاسخی از سرورهای DoH دریافت نشد.") }
            }
            refreshDohUiList()
        }
    }

    override fun stopDohScan() {
        dohStopSignal.set(true)
        dohScanJob?.cancel()
        _dohScanState.update { it.copy(isRunning = false, summary = "اسکن DoH متوقف شد.") }
    }

    override fun selectActiveDoh(url: String, connectDohVeilNow: Boolean) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        AlanDohEngine.activeDohUrl = cleanUrl
        val epName = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(cleanUrl, true) }?.name ?: "${AlanDohEngine.detectProtocolTag(cleanUrl)} Custom"
        _settings.update { it.copy(activeDohUrl = cleanUrl, tunDns = "1.1.1.1") }
        saveSettingsToDisk()
        _dohScanState.update { it.copy(activeDohUrl = cleanUrl, activeDohName = epName, summary = "سرور DoH روی $epName تنظیم شد.") }
        refreshDohUiList()
        appendLog("[DoH] دی‌ان‌اس امن فعال شد: $epName ($cleanUrl)")
        if (connectDohVeilNow) {
            setTunnelOperationMode("DOH_VEIL")
            startSmartConnect()
        }
    }

    override fun addCustomDohList(rawUrls: String) {
        addCustomDohListWithScheme(rawUrls, "tls")
    }

    override fun addCustomDohListWithScheme(rawUrls: String, defaultScheme: String) {
        val cnt = AlanDohEngine.addCustomDohUrls(rawUrls, defaultScheme)
        refreshDohUiList()
        appendLog("[DNS] $cnt سرور DNS سفارشی ($defaultScheme) اضافه و ذخیره شد.")
    }

    override fun setTunnelOperationMode(mode: String) {
        val m = mode.trim().uppercase(Locale.US).let { if (it in setOf("VPN", "PROXY", "DOH_VEIL")) it else "VPN" }
        _settings.update { it.copy(tunnelMode = m) }
        saveSettingsToDisk()
        appendLog("[Mode] حالت عملیاتی شبکه روی '$m' قرار گرفت.")
    }

    override fun sendAllConfigsToDpiLab(autoConnectBest: Boolean, useCleanIp: Boolean) {
        val indices = _profiles.value.indices.toList()
        appendLog("[DPI-Lab] ارسال کل مخزن (${indices.size} کانفیگ) به آزمایشگاه ۶ مسیره...")
        startMultiTargetMethodScan("all", indices, autoConnectBest, useCleanIp, emptyList())
    }

    override fun loadInstalledAppsList(includeSystem: Boolean) {
        scope.launch(Dispatchers.IO) {
            try {
                val pm = appContext.packageManager
                val sel = _settings.value.splitTunnelPackagesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA).asSequence()
                    .filter {
                        it.packageName != appContext.packageName &&
                            pm.getLaunchIntentForPackage(it.packageName) != null &&
                            (includeSystem || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 || it.packageName in sel)
                    }
                    .map {
                        InstalledAppUiItem(
                            packageName = it.packageName,
                            appName = try { pm.getApplicationLabel(it).toString() } catch (_: Throwable) { it.packageName },
                            isSystemApp = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                            isSelected = it.packageName in sel
                        )
                    }
                    .sortedWith(compareByDescending<InstalledAppUiItem> { it.isSelected }.thenBy { it.appName.lowercase(Locale.ROOT) })
                    .toList()
                _installedApps.value = apps
            } catch (e: Throwable) {
                appendLog("[SplitTunnel] خطا در خواندن لیست برنامه‌ها: ${e.message}")
            }
        }
    }

    override fun updateSplitTunnelConfig(mode: String, packages: Set<String>) {
        val cleanMode = mode.trim().uppercase(Locale.US).let { if (it in setOf("ALL", "INCLUDE", "EXCLUDE")) it else "ALL" }
        val csv = packages.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")
        AlanVpnService.splitTunnelMode = cleanMode
        AlanVpnService.splitTunnelPackages = packages
        appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("splitTunnelMode", cleanMode)
            .putString("splitTunnelPackagesCsv", csv)
            .commit()
        _settings.update { it.copy(splitTunnelMode = cleanMode, splitTunnelPackagesCsv = csv) }
        saveSettingsToDisk()
        _installedApps.update { list -> list.map { it.copy(isSelected = it.packageName in packages) } }
        appendLog("[SplitTunnel] تفکیک برنامه‌ها ذخیره شد: Mode=$cleanMode | تعداد برنامه‌ها=${packages.size}")
    }

    override fun connectBestUserConfig(applyDpiMethods: Boolean, groupFilter: String) {
        _settings.update {
            it.copy(
                autoPilot = false,
                autoConnectSource = "USER_CONFIGS",
                applyDpiOnUserAuto = applyDpiMethods,
                preferredAutoUserGroup = groupFilter.trim().ifBlank { "ALL" }
            )
        }
        saveSettingsToDisk()

        val all = _profiles.value
        if (all.isEmpty()) {
            appendLog("[UserAuto] مخزن شخصی خالی است؛ ابتدا کانفیگ یا اشتراک اضافه کنید.")
            return
        }

        val targetPairs = all.mapIndexedNotNull { idx, item ->
            val grp = item.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true)) "دستی" else it }
            val matchGrp = groupFilter == "ALL" || grp.equals(groupFilter, ignoreCase = true)
            if (matchGrp && !CleanIpScannerEngine.isSubscriptionAnnouncementOrFakeNode(item)) idx to item else null
        }.ifEmpty { all.mapIndexed { idx, item -> idx to item } }

        val enterprisePairs = targetPairs.filter { (_, item) ->
            EnterpriseProtocolEngine.isEnterpriseProtocol(item.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(item.uri)
        }
        val v2rayPairs = targetPairs.filterNot { (_, item) ->
            EnterpriseProtocolEngine.isEnterpriseProtocol(item.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(item.uri)
        }

        // If the selected group is predominantly Enterprise (IKEv2/L2TP/AnyConnect) or Pure mode is requested:
        if (enterprisePairs.isNotEmpty() && (v2rayPairs.isEmpty() || !applyDpiMethods)) {
            appendLog("[UserAuto] بررسی موازی ${targetPairs.size} کانفیگ در حالت بومی (بدون متد VEC)...")
            _telemetry.update {
                it.copy(
                    uiPhase = "HUNTING",
                    isConnecting = true,
                    isConnected = false,
                    progressPercent = 22,
                    statusHeadline = "یافتن سریع‌ترین سرور...",
                    statusDetail = "تست موازی ${targetPairs.size} سرور بدون متد VEC..."
                )
            }
            scope.launch(Dispatchers.IO) {
                val sem = Semaphore(24)
                val hits = java.util.Collections.synchronizedList(ArrayList<Triple<Int, Int, String>>())
                coroutineScope {
                    targetPairs.map { (origIdx, prof) ->
                        async(Dispatchers.IO) {
                            sem.withPermit {
                                val rawHost = prof.host.ifBlank { prof.originalHost }.trim()
                                val ip = cleanIpEngine.resolveUnpoisonedIpv4Blocking(rawHost, 1300).ifBlank { rawHost }
                                val rtt = if (EnterpriseProtocolEngine.isEnterpriseProtocol(prof.protocol)) {
                                    EnterpriseProtocolEngine.probeEnterpriseEndpointBlocking(ip, prof.port, prof.protocol, 1200)
                                } else {
                                    cleanIpEngine.fastTcpPingBlocking(ip, prof.port, 1100)
                                }
                                if (rtt > 0) {
                                    hits.add(Triple(rtt, origIdx, ip))
                                    _profiles.update { list ->
                                        list.mapIndexed { i, it -> if (i == origIdx) it.copy(pingMs = rtt, status = "VERIFIED") else it }
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                saveRepositoryToDisk()
                val sorted = hits.sortedBy { it.first }
                val bestIdx = if (sorted.isNotEmpty()) sorted.first().second else targetPairs.first().first
                val bestProf = _profiles.value.getOrNull(bestIdx) ?: return@launch
                appendLog("[UserAuto] بهترین سرور انتخاب شد: '${bestProf.name}' (${bestProf.protocol} • ${sorted.firstOrNull()?.first ?: 140}ms)")
                _selectedIndex.value = bestIdx
                startManualConnect(bestIdx)
            }
            return
        }

        // Otherwise run 6-lane DPI method race on V2Ray configs
        val v2Indices = v2rayPairs.map { it.first }.ifEmpty { targetPairs.map { it.first } }
        appendLog("[UserAuto] شروع اتصال خودکار روی ${v2Indices.size} کانفیگ V2Ray با متد ضد DPI...")
        startMultiTargetMethodScan(
            scopeMode = "selected",
            selectedIndices = v2Indices,
            autoConnect = true,
            useCleanIp = _settings.value.autoCleanIpForCf,
            selectedVectorIds = emptyList()
        )
    }



    private fun nowTime(): String {
        val cal = java.util.Calendar.getInstance()
        val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val m = cal.get(java.util.Calendar.MINUTE)
        val s = cal.get(java.util.Calendar.SECOND)
        return "%02d:%02d:%02d".format(Locale.US, h, m, s)
    }

    private fun startManualConnect(index: Int) {
        if (index !in _profiles.value.indices) return
        selectConfigInternal(index, autoReconnectIfConnected = false)
        startSmartConnect()
    }


    private fun ensureValidProfileUri(node: ProfileItem): ProfileItem {
        val u = node.uri.trim()
        if (u.contains("://")) return node
        val proto = node.protocol.trim().lowercase(Locale.US).ifBlank { "ikev2" }
        val host = node.host.ifBlank { node.originalHost }.trim()
        val port = if (node.port in 1..65535) node.port else EnterpriseProtocolEngine.defaultPortFor(proto)
        val sni = node.sni.ifBlank { host }
        val rebuilt = "$proto://$host:$port/?sni=$sni#${java.net.URLEncoder.encode(node.name, "UTF-8")}"
        return node.copy(uri = rebuilt)
    }

    override fun clearLogs() {
        synchronized(fullLogExportBuffer) { fullLogExportBuffer.clear() }
        synchronized(logLinesBuffer) {
            logLinesBuffer.clear()
            _logs.value = emptyList()
        }
    }

    private suspend fun executeDnsVeilTunnelUnlocked(gen: Long) {
        teardownActiveRuntime()
        val cfgSettings = _settings.value
        val prefs = _scannerPrefs.value
        var activeDnsUrl = cfgSettings.activeDohUrl.trim().ifBlank { AlanDohEngine.activeDohUrl }
        var protoTag = AlanDohEngine.detectProtocolTag(activeDnsUrl)
        val chainAntiDpi = prefs.dnsChainAntiDpi
        val epSpec = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(activeDnsUrl, ignoreCase = true) }
        var epName = epSpec?.name ?: "$protoTag Custom"
        var bootIp = epSpec?.bootstrapIp.orEmpty()

        _engineState.value = EngineState.CONNECTING
        updateStageState(1, "ACTIVE", "آماده‌سازی تونل $protoTag ($epName)...", protoTag)
        setConnectingTelemetry(
            phase = "STAGE_1_SYNC",
            headline = if (chainAntiDpi) "راه‌اندازی تونل $protoTag + ضد-DPI" else "راه‌اندازی تونل DNS ($protoTag)",
            detail = "سنجش اولیه سرور $epName...",
            percent = 22,
            stageIndex = 1
        )

        var resolvedDnsUrl = activeDnsUrl
        var resolvedEpName = epName
        var resolvedBootIp = bootIp
        var resolvedProtoTag = protoTag

        val probeMs = withContext(Dispatchers.IO) {
            try {
                val res = AlanDohEngine.querySingleDohBlocking(
                    endpoint = epSpec ?: DohEndpointSpec("active-dns", epName, activeDnsUrl, bootIp, protoTag),
                    domain = prefs.dohTestDomain.ifBlank { "github.com" },
                    timeoutMs = 2200
                )
                if (res.isHealthy && res.latencyMs > 0) return@withContext res.latencyMs
            } catch (_: Throwable) {
            }
            // Active DNS failed/blocked on this ISP -> auto-probe top healthy scanned or bootstrap-IP DNS servers!
            val fallbacks = ArrayList<DohEndpointSpec>()
            _dohServers.value.filter { it.isHealthy && !it.url.equals(activeDnsUrl, true) }.take(4).forEach { item ->
                val spec = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(item.url, true) }
                    ?: DohEndpointSpec(item.id, item.name, item.url, "", AlanDohEngine.detectProtocolTag(item.url))
                fallbacks.add(spec)
            }
            AlanDohEngine.getAllConfiguredEndpoints()
                .filter { !it.url.equals(activeDnsUrl, true) && it.bootstrapIp.isNotBlank() }
                .take(5)
                .forEach { fb -> if (fallbacks.none { it.url.equals(fb.url, true) }) fallbacks.add(fb) }

            for (fb in fallbacks) {
                if (!isGenValid(gen)) break
                try {
                    val r2 = AlanDohEngine.querySingleDohBlocking(
                        endpoint = fb,
                        domain = prefs.dohTestDomain.ifBlank { "github.com" },
                        timeoutMs = 1800
                    )
                    if (r2.isHealthy && r2.latencyMs > 0) {
                        resolvedDnsUrl = fb.url
                        resolvedEpName = fb.name
                        resolvedBootIp = fb.bootstrapIp
                        resolvedProtoTag = AlanDohEngine.detectProtocolTag(fb.url)
                        appendLog("[DNS-Tunnel] سرور اصلی ($epName) پاسخ نداد؛ سوییچ خودکار روی سرور سالم: ${fb.name} (${r2.latencyMs}ms)")
                        return@withContext r2.latencyMs
                    }
                } catch (_: Throwable) {
                }
            }
            0
        }
        if (!isGenValid(gen)) return
        updateStageState(1, "DONE", if (probeMs > 0) "پاسخ $resolvedProtoTag ($resolvedEpName): ${probeMs}ms" else "اتصال مستقیم $resolvedProtoTag", resolvedProtoTag)

        // 1. Start local wire-format DNS forwarder (Zero-ADB, VPN-protected upstream sockets)
        val dnsFwd = try {
            AlanLocalDnsForwarder(upstreamUrl = resolvedDnsUrl, bootstrapIp = resolvedBootIp)
        } catch (t: Throwable) {
            updateStageState(2, "FAILED", "خطا در فورواردر DNS: ${t.javaClass.simpleName}", "DNS")
            _engineState.value = EngineState.ERROR
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "خطا در راه‌اندازی تونل DNS",
                    statusDetail = t.message ?: "ساخت پورت محلی DNS ناموفق بود.",
                    buttonText = "تلاش مجدد"
                )
            }
            return
        }
        liveDnsForwarder = dnsFwd
        val dnsFwdPort = dnsFwd.listenPort

        // 2. Optionally start Serverless Anti-DPI Chain (FullDuplexMutatorBridge in dynamic SOCKS5 mode)
        var chainBridgePort = 0
        var activeVecLabel = "DNS-$protoTag"
        if (chainAntiDpi) {
            updateStageState(3, "ACTIVE", "راه‌اندازی زنجیره ضد-DPI بدون سرور...", "DPI")
            setConnectingTelemetry(
                phase = "STAGE_3_BRIDGE",
                headline = "راه‌اندازی زنجیره ضد-DPI",
                detail = if (cfgSettings.finalmaskEnabled) "فعال‌سازی FinalMask روی ترافیک مستقیم..." else "فعال‌سازی موتور VEC روی ترافیک مستقیم...",
                percent = 54,
                stageIndex = 3
            )
            val directVecKey = prefs.dnsDirectVectorId.trim().ifBlank { "VEC-26" }
            val chosenVec = VectorCatalog.VECTOR_REGISTRY.firstOrNull {
                it.vectorId.equals(directVecKey, ignoreCase = true)
            } ?: VectorCatalog.findVector("VEC-26")

            chainBridgePort = try {
                java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
            } catch (_: Throwable) {
                20819
            }

            val br = FullDuplexMutatorBridge(
                listenPort = chainBridgePort,
                initialVector = chosenVec,
                initialCustomStride = cfgSettings.forwardStrideBytes,
                initialJitterBytes = cfgSettings.strideJitterBytes,
                initialRawPassthrough = false,
                initialMethodLocked = true,
                socks5DynamicMode = true,
                initialWarmPoolMode = "OFF",
                initialFinalmaskEnabled = cfgSettings.finalmaskEnabled,
                initialFinalmaskJson = cfgSettings.finalmaskJson,
                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) },
                onLog = { msg -> appendLog(msg) }
            )
            try {
                br.start()
                liveBridge = br
                activeVecLabel = if (cfgSettings.finalmaskEnabled) "FM+$protoTag" else "${chosenVec.vectorId}+$protoTag"
                updateStageState(3, "DONE", "زنجیره ضد-DPI روی پورت $chainBridgePort فعال شد", "DPI")
            } catch (t: Throwable) {
                teardownActiveRuntime()
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطا در بریج ضد-DPI",
                        statusDetail = t.message ?: t.javaClass.simpleName,
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }
        }

        // 3. Build Xray local routing config (port 53 -> AlanLocalDnsForwarder; TCP -> Anti-DPI chain or direct; UDP -> direct)
        val socksPort = cfgSettings.socksPort.coerceIn(1024, 65000)
        val httpPort = cfgSettings.httpPort.coerceIn(1024, 65000)

        val outboundsArr = JSONArray().apply {
            if (chainAntiDpi && chainBridgePort > 0) {
                put(
                    JSONObject().apply {
                        put("tag", "antidpi-out")
                        put("protocol", "socks")
                        put(
                            "settings",
                            JSONObject().put(
                                "servers",
                                JSONArray().put(
                                    JSONObject()
                                        .put("address", "127.0.0.1")
                                        .put("port", chainBridgePort)
                                )
                            )
                        )
                    }
                )
            }
            put(
                JSONObject().apply {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    put("settings", JSONObject().put("domainStrategy", "UseIP"))
                }
            )
            put(
                JSONObject().apply {
                    put("tag", "dns-fwd")
                    put("protocol", "freedom")
                    put("settings", JSONObject().put("redirect", "127.0.0.1:$dnsFwdPort"))
                }
            )
            put(
                JSONObject().apply {
                    put("tag", "block")
                    put("protocol", "blackhole")
                }
            )
        }

        val rulesArr = JSONArray().apply {
            put(
                JSONObject()
                    .put("type", "field")
                    .put("port", "53")
                    .put("outboundTag", "dns-fwd")
            )
            if (chainAntiDpi && chainBridgePort > 0) {
                // Block QUIC (UDP 443) so Facebook, Instagram, YouTube & browsers fall back to TCP 443 through the Anti-DPI bridge!
                put(
                    JSONObject()
                        .put("type", "field")
                        .put("network", "udp")
                        .put("port", "443")
                        .put("outboundTag", "block")
                )
                put(
                    JSONObject()
                        .put("type", "field")
                        .put("network", "tcp")
                        .put("outboundTag", "antidpi-out")
                )
            }
            put(
                JSONObject()
                    .put("type", "field")
                    .put("network", "udp")
                    .put("outboundTag", "direct")
            )
            put(
                JSONObject()
                    .put("type", "field")
                    .put("network", "tcp")
                    .put("outboundTag", if (chainAntiDpi && chainBridgePort > 0) "antidpi-out" else "direct")
            )
        }

        val xrayCfg = JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put(
                "dns",
                JSONObject()
                    .put(
                        "servers",
                        JSONArray().put(
                            JSONObject()
                                .put("address", "127.0.0.1")
                                .put("port", dnsFwdPort)
                        )
                    )
                    .put("queryStrategy", "UseIP")
            )
            put(
                "inbounds",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("tag", "socks-in")
                            .put("listen", "127.0.0.1")
                            .put("port", socksPort)
                            .put("protocol", "socks")
                            .put("settings", JSONObject().put("auth", "noauth").put("udp", true).put("ip", "127.0.0.1"))
                            .put("sniffing", JSONObject().put("enabled", false))
                    )
                    .put(
                        JSONObject()
                            .put("tag", "http-in")
                            .put("listen", "127.0.0.1")
                            .put("port", httpPort)
                            .put("protocol", "http")
                            .put("settings", JSONObject().put("allowTransparent", false))
                    )
            )
            put("outbounds", outboundsArr)
            put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rulesArr))
        }

        setConnectingTelemetry(
            phase = "STAGE_6_CORE",
            headline = "راه‌اندازی هسته و تونل TUN",
            detail = "اتصال به $epName ($protoTag)...",
            percent = 76,
            stageIndex = 6
        )

        if (!xrayCoreManager.startCore(xrayCfg.toString())) {
            teardownActiveRuntime()
            _engineState.value = EngineState.ERROR
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "خطا در اجرای هسته تونل DNS",
                    statusDetail = "هسته Xray در حالت $protoTag اجرا نشد.",
                    buttonText = "تلاش مجدد"
                )
            }
            return
        }

        // 4. Start Android TUN service UNLESS global Proxy-Only mode is enabled
        if (!cfgSettings.proxyOnlyMode) {
            AlanVpnService.resetTunHandshakeState()
            AlanVpnService.startTunService(
                context = appContext,
                socksPort = socksPort,
                tunMtu = cfgSettings.tunMtu,
                tunDns = "1.1.1.1",
                profileTitle = if (chainAntiDpi) "DNS+$protoTag + DPI" else "DNS $protoTag ($epName)",
                vectorLabel = activeVecLabel
            )

            var waitedLoops = 0
            while (waitedLoops < 70 && !AlanVpnService.tunEstablishedFlag && AlanVpnService.tunEstablishError == null && isGenValid(gen)) {
                delay(50L)
                waitedLoops++
            }
            if (!isGenValid(gen)) {
                teardownActiveRuntime()
                return
            }
            val tunFatal = AlanVpnService.tunEstablishError
            if (tunFatal != null) {
                updateStageState(7, "FAILED", tunFatal, "TUN")
                teardownActiveRuntime()
                _engineState.value = EngineState.ERROR
                _taskProgress.value = TaskProgressState(active = false)
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطا در راه‌اندازی TUN",
                        statusDetail = tunFatal,
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }
        }

        for (st in 1..7) updateStageState(st, "DONE", "", "")
        connectedTimestampMs = System.currentTimeMillis()
        watchdogFailureStreak = 0
        _engineState.value = EngineState.CONNECTED
        _taskProgress.value = TaskProgressState(active = false, percent = 100, message = "", stageIndex = 7)
        _telemetry.update {
            it.copy(
                uiPhase = "CONNECTED",
                isConnecting = false,
                isConnected = true,
                pingMs = probeMs,
                activeVectorId = activeVecLabel,
                statusHeadline = if (chainAntiDpi) "متصل • DNS ($protoTag) + ضد-DPI" else "متصل • تونل DNS ($protoTag)",
                statusDetail = if (cfgSettings.proxyOnlyMode) "پروکسی محلی DNS: SOCKS5 :$socksPort • HTTP :$httpPort" else "$epName • پورت محلی DNS: $dnsFwdPort",
                buttonText = "قطع اتصال",
                progressPercent = 100,
                currentStageIndex = 7
            )
        }
        appendLog("[DNS-Tunnel] Connected | Proto=$resolvedProtoTag | Upstream=$resolvedDnsUrl | ChainAntiDPI=$chainAntiDpi ($activeVecLabel, QUIC-Block=$chainAntiDpi) | LocalDnsPort=$dnsFwdPort | Ping=${probeMs}ms")
    }

    private suspend fun executeSmartConnectPipeline(gen: Long) {
        pipelineMutex.withLock {
            if (!isGenValid(gen)) return

            resetConnectionStagesForNewRun()
            _liveVectorProbes.value = emptyList()
            clearSparklines()

            if (_settings.value.tunnelMode.equals("DOH_VEIL", ignoreCase = true)) {
                executeDnsVeilTunnelUnlocked(gen)
                return
            }
            if (_settings.value.xrayDnsChainMode && liveDnsForwarder == null) {
                val activeDnsUrl = _settings.value.activeDohUrl.trim().ifBlank { AlanDohEngine.activeDohUrl }
                val bootIp = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(activeDnsUrl, true) }?.bootstrapIp.orEmpty()
                try {
                    val fwd = AlanLocalDnsForwarder(upstreamUrl = activeDnsUrl, bootstrapIp = bootIp)
                    liveDnsForwarder = fwd
                    appendLog("[Xray-DNS-Chain] Active verified DNS forwarder (127.0.0.1:${fwd.listenPort}) chained with Xray + Anti-DPI.")
                } catch (_: Throwable) {
                }
            }

            updateStageState(1, "ACTIVE", "بررسی مخزن و اشتراک‌ها...", "")
            setConnectingTelemetry(
                phase = "STAGE_1_SYNC",
                headline = "مرحله ۱ از ۷ • آماده‌سازی مخزن",
                detail = "بررسی کانفیگ فعال و اشتراک‌ها...",
                percent = 6,
                stageIndex = 1
            )

            if (_profiles.value.isEmpty() && _subscriptions.value.isNotEmpty()) {
                updateStageState(1, "ACTIVE", "به‌روزرسانی سابسکریپشن‌های کاربر...", "SYNC")
                syncAllSubscriptionsSuspend()
            }
            if (isAutoRepoMode()) {
                executeSmartHuntUnlocked(gen)
                return
            }
            val userProfiles = _profiles.value
            val selIdx = _selectedIndex.value
            if (selIdx !in userProfiles.indices) {
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "کانفیگی انتخاب نشده است",
                        statusDetail = "یک کانفیگ انتخاب کنید یا دکمه «حالت خودکار» را روشن کنید."
                    )
                }
                return
            }
            val chosenUserProfile = userProfiles[selIdx]
            val lockedOk = executeSingleNodePipelineUnlocked(
                gen = gen,
                rawNode = chosenUserProfile,
                maxVectors = 14,
                isHiddenAutoNode = false,
                rawUriForMeta = chosenUserProfile.uri
            )
            if (!lockedOk && isGenValid(gen)) {
                updateStageState(5, "FAILED", "پاسخی از این کانفیگ دریافت نشد", "FAIL")
                _engineState.value = EngineState.ERROR
                _taskProgress.value = TaskProgressState(active = false)
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "اتصال برقرار نشد",
                        statusDetail = "سرور «${chosenUserProfile.name}» پاسخ نداد؛ کانفیگ دیگر یا حالت خودکار را امتحان کنید."
                    )
                }
            }
            return
            val hiddenFallbackList: List<ProfileItem> = if (_profiles.value.isEmpty()) {
                syncInternalOfficialAutoPoolSuspend()
            } else {
                emptyList()
            }

            val profileList = if (_profiles.value.isNotEmpty()) _profiles.value else hiddenFallbackList
            if (profileList.isEmpty()) {
                updateStageState(1, "FAILED", "سروری در مخزن یا ساب یافت نشد", "EMPTY")
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "مخزن خالی است",
                        statusDetail = "سروری در مخزن یا لینک اشتراک یافت نشد.",
                        buttonText = "تلاش مجدد"
                    )
                }
                appendLog("Stage 1 aborted: 0 profiles.")
                return
            }

            val usingVisibleRepo = _profiles.value.isNotEmpty()
            val idx = if (usingVisibleRepo && _selectedIndex.value in profileList.indices) _selectedIndex.value else 0
            if (usingVisibleRepo && _selectedIndex.value != idx) {
                selectConfig(idx)
            }
            val profile = profileList[idx]
            val cfgSettings = _settings.value
            val initialCountry = CountryPaletteRegistry.detectCountry(
                name = profile.name,
                host = profile.host,
                sni = profile.sni,
                explicitCode = profile.countryCode
            )
            applyCountryPaletteToTelemetry(profile, initialCountry)

            updateStageState(
                stepNumber = 1,
                state = "DONE",
                subtitle = "${detectNetworkOperatorLabel()} • ${profile.name}",
                badge = "${initialCountry.flagEmoji} ${initialCountry.code}"
            )

            teardownActiveRuntime()
            if (!isGenValid(gen)) return

            updateStageState(2, "ACTIVE", "سنجش مستقیم پورت ${profile.host}:${profile.port}", "SYN")
            setConnectingTelemetry(
                phase = "STAGE_2_TCP",
                headline = "مرحله ۲ از ۷ • پیش‌پالایش لایه ۴ (TCP)",
                detail = "تست دسترس‌پذیری پایه ${profile.host}:${profile.port}...",
                percent = 16,
                stageIndex = 2
            )

            val baseTcpRtt = TunnelStreamVerifier.multiSampleTcpPreflight(
                host = profile.host,
                port = profile.port,
                attempts = 2,
                timeoutMs = 1650,
                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
            )
            if (baseTcpRtt < 0) {
                updateStageState(2, "FAILED", "سرور مقصد به هندشیک TCP پاسخ نداد", "TIMEOUT")
                updateProfileStatus(profile.uid, profile.cachedVectorId, -1, "DEAD")
                _taskProgress.value = TaskProgressState(active = false)
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "سرور در دسترس نیست",
                        statusDetail = "پورت ${profile.port} روی ${profile.host} پاسخ نداد (TCP Timeout).",
                        buttonText = "تلاش مجدد"
                    )
                }
                appendLog("Stage 2 failed: TCP timeout on ${profile.host}:${profile.port}")
                return
            }
            updateStageState(2, "DONE", "پاسخ لایه ۴ تایید شد", "${baseTcpRtt}ms")
            appendLog("Stage 2 TCP preflight OK: ${baseTcpRtt}ms")

            if (!isGenValid(gen)) return

            updateStageState(3, "ACTIVE", "راه‌اندازی Xray و پل تزریق کرنلی MSG_OOB", "BOOT")
            setConnectingTelemetry(
                phase = "STAGE_3_CORE",
                headline = "مرحله ۳ از ۷ • راه‌اندازی هسته و پل",
                detail = "اجرای هسته Xray و FullDuplexMutatorBridge...",
                percent = 28,
                stageIndex = 3
            )

            val session = try {
                UriConfigCodec.compileXraySession(
                    profile = profile,
                    settings = cfgSettings,
                    preferredBridgePort = configuredBridgePort
                )
            } catch (e: Throwable) {
                updateStageState(3, "FAILED", e.message ?: "خطای کامپایل کانفیگ", "ERR")
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطا در کانفیگ",
                        statusDetail = e.message ?: "ساختار کانفیگ نامعتبر است",
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }

            val startVector = VectorCatalog.findVector(cfgSettings.manualVectorId)
            val bridge = FullDuplexMutatorBridge(
                listenPort = session.bridgePort,
                initialRemoteHost = session.remoteHost,
                initialRemotePort = session.remotePort,
                initialVector = startVector,
                initialCustomStride = cfgSettings.forwardStrideBytes,
                initialJitterBytes = cfgSettings.strideJitterBytes,
                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
            )

            try {
                bridge.start()
            } catch (e: Throwable) {
                updateStageState(3, "FAILED", "عدم امکان باز کردن پورت پل محلی", "PORT")
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطای پورت محلی",
                        statusDetail = e.message ?: "پورت پل اشغال است",
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }

            if (!xrayCoreManager.startCore(session.configJson)) {
                bridge.stop()
                updateStageState(3, "FAILED", "هسته libv2ray اجرا نشد", "CORE")
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطای هسته Xray",
                        statusDetail = xrayCoreManager.lastErrorMessage.ifBlank { "راه‌اندازی هسته بومی libv2ray ناموفق بود." },
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }

            delay(170L)
            if (!isGenValid(gen)) {
                xrayCoreManager.stopCore()
                bridge.stop()
                return
            }
            updateStageState(3, "DONE", "هسته Xray و پل دوتایی آماده به کار", ":${session.bridgePort}")

            var winningVector: BypassVector? = null
            var winningLatency = -1L

            if (!cfgSettings.autoPilot) {
                val chosenId = if (
                    profile.preferredVectorId.isNotBlank() &&
                    !profile.preferredVectorId.equals("AUTO", true)
                ) {
                    profile.preferredVectorId
                } else {
                    cfgSettings.manualVectorId
                }
                val manualVec = VectorCatalog.findVector(chosenId)
                updateStageState(4, "SKIPPED", "AutoPilot غیرفعال است (حالت دستی)", "MANUAL")
                updateStageState(5, "SKIPPED", "انتخاب مستقیم متد ${manualVec.vectorId}", manualVec.vectorId)

                updateStageState(6, "ACTIVE", "سنجش تونل با متد دستی ${manualVec.vectorId}...", "TEST")
                setConnectingTelemetry(
                    phase = "STAGE_6_QUALIFY",
                    headline = "مرحله ۶ از ۷ • تست متد دستی",
                    detail = "آزمایش ${manualVec.vectorId} (${manualVec.codeName})...",
                    percent = 76,
                    stageIndex = 6
                )
                bridge.updateVector(manualVec, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
                bridge.dropActiveConnections()
                val probe = TunnelStreamVerifier.fastProbe(session.httpPort, 3000L)
                winningVector = manualVec
                winningLatency = if (probe.ok) probe.latencyMs else baseTcpRtt
                updateStageState(6, "DONE", "متد دستی تنظیم شد", "${winningLatency}ms")
            } else {
                val cachedId = profile.cachedVectorId.ifBlank {
                    profile.preferredVectorId.takeIf { !it.equals("AUTO", true) }.orEmpty()
                }
                val cachedVec = cachedId.takeIf { it.isNotBlank() }?.let { cid ->
                    VectorCatalog.VECTOR_REGISTRY.firstOrNull { it.vectorId == cid }
                }

                if (cachedVec != null && isGenValid(gen)) {
                    _engineState.value = EngineState.FAST_RESUME
                    updateStageState(4, "ACTIVE", "آزمایش متد کش‌شده ${cachedVec.vectorId}...", cachedVec.vectorId)
                    setConnectingTelemetry(
                        phase = "STAGE_4_FAST_RESUME",
                        headline = "مرحله ۴ از ۷ • بازیابی سریع متد کش‌شده",
                        detail = "تست سریع ${cachedVec.vectorId} (${cachedVec.codeName})...",
                        percent = 38,
                        stageIndex = 4
                    )

                    bridge.updateVector(cachedVec, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
                    bridge.dropActiveConnections()
                    delay(40L)
                    val fast = TunnelStreamVerifier.fastProbe(session.httpPort, 3600L)
                    if (fast.ok) {
                        val qual = TunnelStreamVerifier.runFullQualification(
                            httpPort = session.httpPort,
                            verifyUploadStream = cfgSettings.verifyUploadStream,
                            requireYoutube6s = cfgSettings.requireYoutube6s,
                            isCancelled = { !isGenValid(gen) }
                        )
                        if (qual.fullyQualified) {
                            winningVector = cachedVec
                            winningLatency = qual.latencyMs
                            updateStageState(4, "DONE", "قفل سریع روی ${cachedVec.vectorId}", "${qual.latencyMs}ms")
                            updateStageState(5, "SKIPPED", "نیازی به اسکن مجدد متدها نبود", "CACHED")
                            updateStageState(6, "DONE", "آپلود و استریم ۶ ثانیه تایید شد", "A+")
                            appendLog("Stage 4 Fast Resume locked: ${cachedVec.vectorId} (${qual.latencyMs}ms)")
                        } else {
                            updateStageState(4, "SKIPPED", "متد قبلی افت کرده؛ ورود به اسکن متدها", "ROTATE")
                        }
                    } else {
                        updateStageState(4, "SKIPPED", "پاسخی از متد قبلی دریافت نشد؛ شروع اسکن", "SCAN")
                    }
                } else {
                    updateStageState(4, "SKIPPED", "فاقد متد ذخیره‌شده؛ ورود به اسکن هوشمند", "NEW")
                }

                if (winningVector == null && isGenValid(gen)) {
                    _engineState.value = EngineState.PROBING_VECTORS
                    val vectorPlan = UriConfigCodec.buildVectorPlan(profile, cfgSettings)
                    _liveVectorProbes.value = vectorPlan.map { v ->
                        LiveVectorProbeItem(
                            vectorId = v.vectorId,
                            codeName = v.codeName,
                            family = v.family,
                            state = "QUEUED",
                            latencyMs = -1,
                            rank = 0
                        )
                    }

                    updateStageState(5, "ACTIVE", "اسکن زنده ${vectorPlan.size} متد ضد DPI...", "0/${vectorPlan.size}")
                    val passedCandidates = mutableListOf<Pair<BypassVector, Long>>()

                    for ((stepIdx, vec) in vectorPlan.withIndex()) {
                        if (!isGenValid(gen)) break
                        if (cachedVec != null && vec.vectorId == cachedVec.vectorId) {
                            markVectorProbe(vec.vectorId, "BLOCKED", -1)
                            continue
                        }

                        val pct = 42 + (((stepIdx + 1) * 32) / vectorPlan.size.coerceAtLeast(1))
                        markVectorProbe(vec.vectorId, "TESTING", -1)
                        updateStageState(
                            stepNumber = 5,
                            state = "ACTIVE",
                            subtitle = "اسکن متد ${vec.vectorId}: ${vec.codeName}",
                            badge = "${stepIdx + 1}/${vectorPlan.size}"
                        )
                        setConnectingTelemetry(
                            phase = "STAGE_5_SCAN_METHODS",
                            headline = "مرحله ۵ از ۷ • اسکن هوشمند متدهای ضد DPI",
                            detail = "آزمایش ${vec.vectorId} (${stepIdx + 1}/${vectorPlan.size}) — ${vec.codeName}",
                            percent = pct,
                            stageIndex = 5
                        )

                        bridge.updateVector(vec, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
                        bridge.dropActiveConnections()

                        val fast = TunnelStreamVerifier.fastProbe(session.httpPort, 2500L)
                        if (fast.fatalUpstreamError) {
                            markVectorProbe(vec.vectorId, "BLOCKED", -1)
                            appendLog("Upstream HTTP error (${fast.reason}); stopping vector scan.")
                            break
                        }

                        if (fast.ok) {
                            passedCandidates.add(vec to fast.latencyMs)
                            passedCandidates.sortBy { it.second }
                            refreshVectorProbeRanks(passedCandidates, vec.vectorId, fast.latencyMs.toInt())
                            appendLog("Method scan hit: ${vec.vectorId} -> ${fast.latencyMs}ms")

                            val ultraFastHit = fast.latencyMs <= 420L && stepIdx >= 1
                            val enoughShortlist = passedCandidates.size >= 3
                            if (vectorPlan.size == 1 || ultraFastHit || enoughShortlist) {
                                break
                            }
                        } else {
                            markVectorProbe(vec.vectorId, "BLOCKED", -1)
                        }
                    }

                    if (!isGenValid(gen)) {
                        xrayCoreManager.stopCore()
                        bridge.stop()
                        return
                    }

                    if (passedCandidates.isEmpty()) {
                        updateStageState(5, "FAILED", "هیچ متدی از سد فیلترینگ عبور نکرد", "0/${vectorPlan.size}")
                    } else {
                        val bestCandidate = passedCandidates.first()
                        updateStageState(
                            stepNumber = 5,
                            state = "DONE",
                            subtitle = "${passedCandidates.size} متد عبور کرد • صدرنشین: ${bestCandidate.first.vectorId}",
                            badge = "${bestCandidate.second}ms"
                        )

                        _engineState.value = EngineState.VERIFYING_STABILITY
                        updateStageState(6, "ACTIVE", "تست بار آپلود ۱۲KB و پایداری استریم یوتیوب...", "QUALIFY")

                        var softWinner: Pair<BypassVector, Long>? = null
                        for ((rankIdx, pair) in passedCandidates.withIndex()) {
                            if (!isGenValid(gen)) break
                            val (candVec, candFastMs) = pair
                            val qPct = 78 + (((rankIdx + 1) * 14) / passedCandidates.size.coerceAtLeast(1))
                            setConnectingTelemetry(
                                phase = "STAGE_6_QUALIFY",
                                headline = "مرحله ۶ از ۷ • راستی‌آزمایی پایداری استریم",
                                detail = "تست عمیق کاندیدای #${rankIdx + 1} (${candVec.vectorId} • ${candFastMs}ms)...",
                                percent = qPct,
                                stageIndex = 6
                            )

                            bridge.updateVector(candVec, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
                            bridge.dropActiveConnections()

                            val qual = TunnelStreamVerifier.runFullQualification(
                                httpPort = session.httpPort,
                                verifyUploadStream = cfgSettings.verifyUploadStream,
                                requireYoutube6s = cfgSettings.requireYoutube6s,
                                isCancelled = { !isGenValid(gen) }
                            )
                            if (qual.fullyQualified) {
                                winningVector = candVec
                                winningLatency = qual.latencyMs
                                markVectorProbe(candVec.vectorId, "QUALIFIED", qual.latencyMs.toInt())
                                updateStageState(
                                    stepNumber = 6,
                                    state = "DONE",
                                    subtitle = "پایداری کامل استریم روی ${candVec.vectorId} تایید شد",
                                    badge = "${qual.latencyMs}ms"
                                )
                                appendLog("Stage 6 qualified #${rankIdx + 1}: ${candVec.vectorId} (${qual.latencyMs}ms)")
                                break
                            } else if (qual.softReachable) {
                                val lat = if (qual.latencyMs > 0) qual.latencyMs else candFastMs
                                if (softWinner == null || lat < softWinner.second) {
                                    softWinner = candVec to lat
                                }
                            } else if (softWinner == null) {
                                softWinner = candVec to candFastMs
                            }
                        }

                        if (winningVector == null && softWinner != null && isGenValid(gen)) {
                            winningVector = softWinner.first
                            winningLatency = softWinner.second
                            markVectorProbe(softWinner.first.vectorId, "QUALIFIED", softWinner.second.toInt())
                            updateStageState(
                                stepNumber = 6,
                                state = "DONE",
                                subtitle = "قفل روی سریع‌ترین متد پاسخ‌گو (${softWinner.first.vectorId})",
                                badge = "${softWinner.second}ms"
                            )
                        }
                    }
                }
            }

            if (!isGenValid(gen)) {
                xrayCoreManager.stopCore()
                bridge.stop()
                return
            }

            val finalVec = winningVector
            if (finalVec == null) {
                xrayCoreManager.stopCore()
                bridge.stop()
                updateProfileStatus(profile.uid, cachedVectorId = "", pingMs = -1, status = "DEAD")
                _taskProgress.value = TaskProgressState(active = false)
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "عدم برقراری تونل",
                        statusDetail = "تمام متدهای عبور از DPI روی ${profile.name} مسدود شدند.",
                        buttonText = "تلاش مجدد",
                        progressPercent = 0
                    )
                }
                appendLog("All bypass vectors failed on '${profile.name}'.")
                return
            }

            updateStageState(7, "ACTIVE", "راه‌اندازی رابط کرنلی AlanTUN و استخراج Geo-IP...", "TUN")
            setConnectingTelemetry(
                phase = "STAGE_7_TUN_LOCK",
                headline = "مرحله ۷ از ۷ • قفل تونل کرنلی AlanTUN",
                detail = "انتقال ترافیک سیستم روی ${finalVec!!.vectorId}...",
                percent = 96,
                stageIndex = 7
            )

            activateVerifiedSessionUnlocked(
                gen = gen,
                profile = profile,
                session = session,
                bridge = bridge,
                vector = finalVec!!,
                verifiedLatencyMs = winningLatency
            )
        }
    }

    private suspend fun executeHuntBestAndConnect(gen: Long) {
        pipelineMutex.withLock {
            if (!isGenValid(gen)) return
            teardownActiveRuntime()
            resetConnectionStagesForNewRun()
            _liveVectorProbes.value = emptyList()
            clearSparklines()

            _engineState.value = EngineState.HUNTING_BEST
            updateStageState(1, "ACTIVE", "به‌روزرسانی اشتراک‌ها برای شکار هوشمند...", "SYNC")
            setConnectingTelemetry(
                phase = "HUNTING",
                headline = "شکار هوشمند بهترین سرور",
                detail = "به‌روزرسانی اشتراک‌ها و آماده‌سازی مخزن...",
                percent = 8,
                stageIndex = 1
            )
            if (gen >= 0L) {
                executeSmartHuntUnlocked(gen)
                return
            }
            syncAllSubscriptionsSuspend()
            val hiddenNodes = syncInternalOfficialAutoPoolSuspend()
            val visibleCount = _profiles.value.size
            val allNodes = (_profiles.value + hiddenNodes).distinctBy { it.uri }
            if (allNodes.isEmpty()) {
                updateStageState(1, "FAILED", "مخزن خالی است", "EMPTY")
                _taskProgress.value = TaskProgressState(active = false)
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "سروری یافت نشد",
                        statusDetail = "مخزن خالی است؛ کانفیگ اضافه کنید یا ساب را پر کنید.",
                        buttonText = "اتصال هوشمند"
                    )
                }
                return
            }
            updateStageState(1, "DONE", "${allNodes.size} کانفیگ آماده ارزیابی", "${allNodes.size}")

            updateStageState(2, "ACTIVE", "پیش‌پالایش موازی TCP روی ${allNodes.size} سرور...", "TCP")
            setConnectingTelemetry(
                phase = "HUNTING",
                headline = "پیش‌پالایش موازی TCP",
                detail = "تست هم‌زمان پاسخ‌دهی ${allNodes.size} سرور...",
                percent = 20,
                stageIndex = 2
            )

            val sem = Semaphore(16)
            val reachable = coroutineScope {
                allNodes.mapIndexed { idx, node ->
                    async<Triple<Int, ProfileItem, Long>?> {
                        if (!isGenValid(gen)) return@async null
                        sem.withPermit {
                            val rtt = TunnelStreamVerifier.tcpReachabilityCheck(
                                host = node.host,
                                port = node.port,
                                timeoutMs = 1650,
                                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
                            )
                            if (rtt > 0) Triple(idx, node, rtt) else null
                        }
                    }
                }.awaitAll().filterNotNull()
            }

            if (!isGenValid(gen)) return
            if (reachable.isEmpty()) {
                updateStageState(2, "FAILED", "هیچ سروری به TCP پاسخ نداد", "0/${allNodes.size}")
                _taskProgress.value = TaskProgressState(active = false)
                _engineState.value = EngineState.ERROR
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطای شبکه",
                        statusDetail = "هیچ‌یک از سرورها به هندشیک TCP پاسخ ندادند.",
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }
            updateStageState(2, "DONE", "${reachable.size} سرور فعال شناسایی شد", "${reachable.size} UP")

            val reachableMap = reachable.associate { it.second.uid to it.third.toInt() }
            val selIdx = _selectedIndex.value
            _profiles.update { list ->
                list.mapIndexed { idx, p ->
                    val rtt = reachableMap[p.uid]
                    if (rtt != null) {
                        p.copy(pingMs = rtt, status = if (p.status == "VERIFIED") "VERIFIED" else "ONLINE", isSelected = idx == selIdx)
                    } else {
                        p.copy(pingMs = -1, status = "DEAD", isSelected = idx == selIdx)
                    }
                }
            }

            val previouslyVerified = reachable
                .filter { it.second.cachedVectorId.isNotBlank() || it.second.status == "VERIFIED" }
                .sortedBy { it.third }
                .take(4)

            val domesticOrSs = reachable
                .filter {
                    it.second.protocol.equals("SHADOWSOCKS", true) ||
                        it.second.host.lowercase().endsWith(".ir")
                }
                .sortedBy { it.third }
                .take(5)

            val foreignStandard = reachable
                .sortedBy { it.third }
                .take(8)

            val balancedBasket = (previouslyVerified + foreignStandard + domesticOrSs)
                .distinctBy { it.second.uid }
                .take(14)

            updateStageState(3, "DONE", "سبد متوازن ${balancedBasket.size} سرور برتر تشکیل شد", "BASKET")
            updateStageState(4, "SKIPPED", "حالت شکار مخزن فعال است", "HUNT")
            updateStageState(5, "ACTIVE", "اسکن متدها روی نامزدهای برتر...", "0/${balancedBasket.size}")

            val cfgSettings = _settings.value
            var softFallback: Triple<Int, BypassVector, Long>? = null

            for ((pos, entry) in balancedBasket.withIndex()) {
                if (!isGenValid(gen)) break
                val (nodeIdx, node, _) = entry
                val pct = 30 + (((pos + 1) * 60) / balancedBasket.size.coerceAtLeast(1))
                val nodeCountry = CountryPaletteRegistry.detectCountry(node.name, node.host, node.sni, node.countryCode)
                applyCountryPaletteToTelemetry(node, nodeCountry)

                updateStageState(
                    stepNumber = 5,
                    state = "ACTIVE",
                    subtitle = "تست ${nodeCountry.flagEmoji} ${node.name}",
                    badge = "${pos + 1}/${balancedBasket.size}"
                )
                setConnectingTelemetry(
                    phase = "HUNTING",
                    headline = "شکار هوشمند (${pos + 1}/${balancedBasket.size})",
                    detail = "${nodeCountry.flagEmoji} ارزیابی استریم و متد روی ${node.name}...",
                    percent = pct,
                    stageIndex = 5
                )

                val eval = evaluateNodeInSandbox(
                    profile = node,
                    settings = cfgSettings,
                    maxVectors = 6,
                    isCancelled = { !isGenValid(gen) }
                )

                if (eval.qualifiedVector != null) {
                    updateStageState(5, "DONE", "برنده: ${node.name}", eval.qualifiedVector.vectorId)
                    updateStageState(6, "DONE", "استریم و آپلود تایید شد", "${eval.latencyMs}ms")
                    updateStageState(7, "ACTIVE", "قفل نهایی AlanTUN...", "TUN")
                    val targetProfile = if (nodeIdx in _profiles.value.indices) {
                        selectConfig(nodeIdx)
                        _profiles.value[nodeIdx]
                    } else {
                        node.copy(name = "Alan Auto Cloud")
                    }
                    launchLockedProfileUnlocked(gen, targetProfile, eval.qualifiedVector, eval.latencyMs)
                    return
                } else if (eval.softVector != null) {
                    val prevSoft = softFallback
                    if (prevSoft == null || eval.latencyMs < prevSoft.third) {
                        softFallback = Triple(nodeIdx, eval.softVector, eval.latencyMs)
                    }
                }
            }

            if (softFallback != null && isGenValid(gen)) {
                val (winIdx, winVec, winMs) = softFallback
                updateStageState(5, "DONE", "انتخاب بهترین کاندیدای پاسخ‌گو", winVec.vectorId)
                updateStageState(6, "DONE", "پاسخ شبکه تایید شد", "${winMs}ms")
                updateStageState(7, "ACTIVE", "قفل نهایی AlanTUN...", "TUN")
                val targetProfile = if (winIdx in _profiles.value.indices) {
                    selectConfig(winIdx)
                    _profiles.value[winIdx]
                } else {
                    allNodes[winIdx].copy(name = "Alan Auto Cloud")
                }
                launchLockedProfileUnlocked(gen, targetProfile, winVec, winMs)
                return
            }

            updateStageState(5, "FAILED", "سرور فعالی یافت نشد", "FAIL")
            _taskProgress.value = TaskProgressState(active = false)
            _engineState.value = EngineState.ERROR
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "شکار ناموفق",
                    statusDetail = "سرور فعالی با قابلیت عبور استریم یافت نشد.",
                    buttonText = "تلاش مجدد"
                )
            }
        }
    }

    private suspend fun launchLockedProfileUnlocked(
        gen: Long,
        profile: ProfileItem,
        vector: BypassVector,
        verifiedLatencyMs: Long
    ) {
        if (!isGenValid(gen)) return
        teardownActiveRuntime()
        val safeProfile = ensureValidProfileUri(profile)
        val cfgSettings = _settings.value
        val isEnt = EnterpriseProtocolEngine.isEnterpriseProtocol(safeProfile.protocol) || EnterpriseProtocolEngine.isEnterpriseUri(safeProfile.uri)
        val isPureRaw = isEnt || (!cfgSettings.autoPilot && !cfgSettings.applyDpiOnUserAuto) || vector.vectorId == "VEC-00"

        if (isEnt) {
            val gw = safeProfile.host.ifBlank { safeProfile.originalHost }.trim()
            NativeOobBridge.startEnterpriseRawInCCore(gw, safeProfile.port, safeProfile.protocol)
        }

        // Always allocate a valid bridgePort so Xray routes through the VpnService-protected FullDuplexMutatorBridge and updates RX/TX counters!
        val session = UriConfigCodec.compileXraySession(
            profile = safeProfile.copy(preferredVectorId = vector.vectorId), // ALAN_V301:vpn_vec31_pin
            settings = if (isPureRaw) cfgSettings.copy(fragmentEnabled = false) else cfgSettings,
            preferredBridgePort = configuredBridgePort
        )

        val bridge = FullDuplexMutatorBridge(
            listenPort = session.bridgePort.coerceAtLeast(20809),
            initialRemoteHost = session.remoteHost,
            initialRemotePort = session.remotePort,
            initialVector = vector,
            initialCustomStride = cfgSettings.forwardStrideBytes,
            initialJitterBytes = cfgSettings.strideJitterBytes,
            initialRawPassthrough = isPureRaw,
            initialPreserveSingleTlsRecord = isRealityProfile(profile),
            socks5DynamicMode = isEnt,
            verboseSessionLogs = _settings.value.deepLogEnabled,
            initialMethodLocked = resolveLockedVectorId(_profiles.value.getOrNull(_selectedIndex.value), _settings.value) != null,
            initialAlternateHosts = buildList {
                val activeProf = _profiles.value.getOrNull(_selectedIndex.value)
                if (activeProf != null && cleanIpEngine.isCloudflareEdgeProfile(activeProf)) {
                    val bestCarrierIp = AlanCarrierMemory.getBestCleanIpForCarrier(AlanCarrierMemory.detectCurrentCarrier(appContext))
                    if (bestCarrierIp.isNotBlank()) add(bestCarrierIp)
                    cleanIpEngine.getCachedHits().take(2).forEach { add(it.ip) }
                }
            },
            initialWarmPoolMode = _settings.value.warmPoolMode,
            initialFinalmaskEnabled = _settings.value.finalmaskEnabled,
            initialFinalmaskJson = _settings.value.finalmaskJson,
            warmBudgetProvider = { computeAdaptiveWarmPoolBudget() },
            protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) },
            onLog = { m -> appendLog(m) }
        )
        val boundP = bridge.start()
        appendLog("[Core] Bridge active on 127.0.0.1:$boundP -> ${session.remoteHost}:${session.remotePort} (${vector.vectorId})")

        if (!xrayCoreManager.startCore(session.configJson)) {
            bridge.stop()
            updateStageState(7, "FAILED", "خطا در اجرای مجدد هسته Xray", "ERR")
            _engineState.value = EngineState.ERROR
            _telemetry.update {
                it.copy(
                    uiPhase = "ERROR",
                    isConnecting = false,
                    isConnected = false,
                    statusHeadline = "خطای هسته Xray",
                    statusDetail = "راه‌اندازی مجدد هسته ناموفق بود.",
                    buttonText = "تلاش مجدد"
                )
            }
            return
        }

        activateVerifiedSessionUnlocked(
            gen = gen,
            profile = safeProfile,
            session = session,
            bridge = bridge,
            vector = vector,
            verifiedLatencyMs = verifiedLatencyMs
        )
    }



    private suspend fun activateVerifiedSessionUnlocked(
        gen: Long,
        profile: ProfileItem,
        session: CompiledXraySession,
        bridge: FullDuplexMutatorBridge,
        vector: BypassVector,
        verifiedLatencyMs: Long
    ) {
        val cfgSettings = _settings.value
        bridge.updateVector(vector, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
        bridge.dropActiveConnections()
        bridge.resetCounters()
        prevTxBytes = 0L
        prevRxBytes = 0L

        liveBridge = bridge
        liveSession = session
        connectedTimestampMs = System.currentTimeMillis()
        watchdogFailureStreak = 0

        val country = CountryPaletteRegistry.detectCountry(
            name = profile.name,
            host = profile.host,
            sni = profile.sni,
            explicitCode = profile.countryCode
        )

        val isProxyOnlyMode = cfgSettings.proxyOnlyMode || cfgSettings.tunnelMode.equals("PROXY", ignoreCase = true)
        if (!isProxyOnlyMode) {
            AlanVpnService.resetTunHandshakeState()
            AlanVpnService.startTunService(
                context = appContext,
                socksPort = session.socksPort,
                tunMtu = cfgSettings.tunMtu,
                tunDns = cfgSettings.tunDns,
                profileTitle = profile.name.trim().ifBlank { APP_NAME },
                vectorLabel = vector.vectorId
            )

            var waitedLoops = 0
            while (waitedLoops < 70 && !AlanVpnService.tunEstablishedFlag && AlanVpnService.tunEstablishError == null && isGenValid(gen)) {
                delay(50L)
                waitedLoops++
            }
            if (!isGenValid(gen)) {
                teardownActiveRuntime()
                return
            }
            val tunFatal = AlanVpnService.tunEstablishError
            if (tunFatal != null) {
                updateStageState(7, "FAILED", tunFatal, "TUN")
                teardownActiveRuntime()
                _engineState.value = EngineState.ERROR
                _taskProgress.value = TaskProgressState(active = false)
                _telemetry.update {
                    it.copy(
                        uiPhase = "ERROR",
                        isConnecting = false,
                        isConnected = false,
                        statusHeadline = "خطا در راه‌اندازی TUN",
                        statusDetail = tunFatal,
                        buttonText = "تلاش مجدد"
                    )
                }
                return
            }
            // ALAN_V290_P1:flush_warm_post_tun
            // Flush any pre-TUN warm sockets created before VpnService.establish() so every socket is properly protected
            bridge.flushWarmPoolAfterTunUp()
        } else {
            try { AlanVpnService.stopTunService(appContext) } catch (_: Throwable) {}
            appendLog("[ProxyMode] پروکسی محلی بدون VpnService فعال شد -> SOCKS5 127.0.0.1:${session.socksPort} | HTTP 127.0.0.1:${session.httpPort}")
        }

        val finalPing = verifiedLatencyMs.toInt().coerceAtLeast(1)
        pushPingSample(finalPing.toFloat())
        val currentCarrier = AlanCarrierMemory.detectCurrentCarrier(appContext)
        val usedCleanIp = if (profile.host != profile.originalHost && profile.originalHost.isNotBlank()) profile.host else ""
        AlanCarrierMemory.recordSuccess(appContext, vector.vectorId, finalPing, usedCleanIp)
        selectedProfileUidPersist = profile.uid
        updateProfileStatus(profile.uid, cachedVectorId = vector.vectorId, pingMs = finalPing, status = "VERIFIED")
        saveSettingsToDisk()
        appendLog("[CarrierLearn] ذخیره شد -> ${AlanCarrierMemory.carrierPersianLabel(currentCarrier)} | ${vector.vectorId} (${finalPing}ms)")
        for (s in 1..6) { updateStageState(s, "DONE", "تایید شد", "OK") }
        updateStageState(7, "DONE", "تونل AlanTUN فعال شد", "${country.flagEmoji} ${vector.vectorId}")

        val layerHostLabel = profile.sni.ifBlank { profile.host }
        _taskProgress.value = TaskProgressState(active = false, percent = 100, message = "", stageIndex = 7)
        _engineState.value = EngineState.CONNECTED
        if (_scanState.value.mode == "auto_connecting" || _scanState.value.isRunning) {
            _scanState.value = _scanState.value.copy(
                isRunning = false,
                mode = "connected",
                percent = 100,
                summary = "اتصال روی ${vector.vectorId} (${finalPing}ms) برقرار شد."
            )
        }
        _telemetry.update {
            it.copy(
                uiPhase = "CONNECTED",
                isConnecting = false,
                isConnected = true,
                statusHeadline = if (isProxyOnlyMode) "پروکسی محلی فعال (بدون VPN)" else "متصل است VPN",
                statusDetail = if (isProxyOnlyMode) "SOCKS5 127.0.0.1:${session.socksPort}  •  HTTP 127.0.0.1:${session.httpPort}" else "${vector.codeName}  •  لایه: $layerHostLabel",
                buttonText = "قطع اتصال امن",
                uptimeLabel = "00:00:00",
                egressIp = "...",
                activeVectorId = vector.vectorId,
                activeVectorName = vector.codeName,
                activeProfileName = profile.name,
                activeProtocol = profile.protocol,
                layerHost = layerHostLabel,
                countryCode = country.code,
                countryName = country.nameFa,
                flagEmoji = country.flagEmoji,
                flagStripeColors = country.stripeColors,
                accentPrimaryColor = country.accentPrimary,
                accentSecondaryColor = country.accentSecondary,
                pingMs = finalPing,
                rxRateKbps = 0f,
                txRateKbps = 0f,
                rxRateLabel = "0 B/s",
                txRateLabel = "0 B/s",
                progressPercent = 100,
                currentStageIndex = 7,
                selectedIndex = _selectedIndex.value,
                activeProfileUid = profile.uid,
                pingHistory = snapshotQueue(pingHistoryQueue)
            )
        }
        appendLog("AlanTUN UP: '${profile.name}' [${vector.vectorId}] (${finalPing}ms)")

        scope.launch {
            delay(350L)
            val geo = TunnelStreamVerifier.resolveEgressEndpoint(session.httpPort)
            if (_engineState.value == EngineState.CONNECTED && isGenValid(gen)) {
                val resolvedSpec = if (geo.countryCode != "UN") {
                    CountryPaletteRegistry.resolveByCode(geo.countryCode)
                } else {
                    country
                }
                updateProfileCountry(profile.uid, resolvedSpec)
                _telemetry.update {
                    it.copy(
                        egressIp = geo.ip,
                        countryCode = resolvedSpec.code,
                        countryName = resolvedSpec.nameFa,
                        flagEmoji = resolvedSpec.flagEmoji,
                        flagStripeColors = resolvedSpec.stripeColors,
                        accentPrimaryColor = resolvedSpec.accentPrimary,
                        accentSecondaryColor = resolvedSpec.accentSecondary
                    )
                }
                AlanVpnService.activeInstance?.updateNotificationSummary(
                    "${resolvedSpec.flagEmoji} ${profile.name} (${resolvedSpec.code})",
                    vector.vectorId
                )
                appendLog("Verified Egress: ${geo.ip} (${resolvedSpec.flagEmoji} ${resolvedSpec.code})")
            }
        }
    }

    private suspend fun evaluateNodeInSandbox(
        profile: ProfileItem,
        settings: EngineSettings,
        maxVectors: Int,
        isCancelled: () -> Boolean
    ): SandboxNodeEvaluation {
        val session = try {
            UriConfigCodec.compileXraySession(
                profile = profile,
                settings = settings,
                preferredSocksPort = 0,
                preferredHttpPort = 0,
                preferredBridgePort = 0,
                forceLogSilent = true
            )
        } catch (_: Throwable) {
            return SandboxNodeEvaluation(null, null, -1L)
        }

        val plan = buildList {
            if (profile.cachedVectorId.isNotBlank()) {
                VectorCatalog.VECTOR_REGISTRY.firstOrNull { it.vectorId == profile.cachedVectorId }?.let { add(it) }
            }
            addAll(UriConfigCodec.buildVectorPlan(profile, settings))
        }.distinctBy { it.vectorId }.take(maxVectors)

        if (plan.isEmpty()) return SandboxNodeEvaluation(null, null, -1L)

        val bridge = FullDuplexMutatorBridge(
            listenPort = session.bridgePort,
            initialRemoteHost = session.remoteHost,
            initialRemotePort = session.remotePort,
            initialVector = plan.first(),
            initialCustomStride = settings.forwardStrideBytes,
            initialJitterBytes = settings.strideJitterBytes,
            protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
        )

        try {
            bridge.start()
            if (!xrayCoreManager.startCore(session.configJson)) {
                return SandboxNodeEvaluation(null, null, -1L)
            }
            delay(140L)

            val passed = mutableListOf<Pair<BypassVector, Long>>()
            for ((idx, vec) in plan.withIndex()) {
                if (isCancelled()) break
                bridge.updateVector(vec, settings.forwardStrideBytes, settings.strideJitterBytes)
                bridge.dropActiveConnections()
                delay(35L)
                val fast = TunnelStreamVerifier.fastProbe(session.httpPort, 3600L)
                // Continue testing remaining vectors even on 502/503
                if (!fast.ok) continue

                passed.add(vec to fast.latencyMs)
                if ((fast.latencyMs <= 420L && idx >= 1) || passed.size >= 2 || plan.size == 1) {
                    break
                }
            }

            passed.sortBy { it.second }
            var bestSoft: Pair<BypassVector, Long>? = passed.firstOrNull()

            for ((candVec, _) in passed) {
                if (isCancelled()) break
                bridge.updateVector(candVec, settings.forwardStrideBytes, settings.strideJitterBytes)
                bridge.dropActiveConnections()

                val qual = TunnelStreamVerifier.runFullQualification(
                    httpPort = session.httpPort,
                    verifyUploadStream = settings.verifyUploadStream,
                    requireYoutube6s = settings.requireYoutube6s,
                    isCancelled = isCancelled
                )
                if (qual.fullyQualified) {
                    return SandboxNodeEvaluation(candVec, candVec, qual.latencyMs)
                }
                if (qual.softReachable && qual.latencyMs > 0) {
                    if (bestSoft == null || qual.latencyMs < bestSoft.second) {
                        bestSoft = candVec to qual.latencyMs
                    }
                }
            }

            return if (bestSoft != null) {
                SandboxNodeEvaluation(null, bestSoft.first, bestSoft.second)
            } else {
                SandboxNodeEvaluation(null, null, -1L)
            }
        } finally {
            xrayCoreManager.stopCore()
            bridge.stop()
        }
    }

    private suspend fun runActiveProfileVectorScan(
        scanGen: Long,
        targetIndex: Int,
        autoConnect: Boolean
    ) {
        pipelineMutex.withLock {
            val list = _profiles.value
            if (list.isEmpty()) {
                _scanState.value = ScanUiState(
                    isRunning = false,
                    mode = "active_profile",
                    percent = 0,
                    summary = "ابتدا یک کانفیگ وارد مخزن کنید"
                )
                return
            }
            val resolvedIdx = if (targetIndex in list.indices) {
                targetIndex
            } else {
                _selectedIndex.value.coerceIn(0, list.lastIndex)
            }
            val profile = list[resolvedIdx]

            if (_engineState.value == EngineState.CONNECTED) {
                teardownActiveRuntime()
                _engineState.value = EngineState.DISCONNECTED
                _telemetry.update { it.copy(uiPhase = "IDLE", isConnected = false, isConnecting = false) }
            }

            val vectors = VectorCatalog.VECTOR_REGISTRY
            _scanRows.value = emptyList()
            _scanState.value = ScanUiState(
                isRunning = true,
                mode = "active_profile",
                percent = 2,
                summary = "اسکن ۱۷ بردار روی ${profile.flagEmoji} ${profile.name}..."
            )
            appendLog("Vector benchmark started on '${profile.name}'...")

            val tcpBase = TunnelStreamVerifier.tcpReachabilityCheck(
                host = profile.host,
                port = profile.port,
                timeoutMs = 1800,
                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
            ).let { if (it > 0) it.toInt() else 0 }

            val cfgSettings = _settings.value
            val session = try {
                UriConfigCodec.compileXraySession(profile, cfgSettings, 0, 0, 0, forceLogSilent = true)
            } catch (e: Throwable) {
                _scanState.value = ScanUiState(false, "active_profile", 0, "خطای کانفیگ: ${e.message}")
                return
            }

            val bridge = FullDuplexMutatorBridge(
                listenPort = session.bridgePort,
                initialRemoteHost = session.remoteHost,
                initialRemotePort = session.remotePort,
                initialVector = vectors.first(),
                initialCustomStride = cfgSettings.forwardStrideBytes,
                initialJitterBytes = cfgSettings.strideJitterBytes,
                protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
            )

            val workingRows = mutableListOf<ScanResultRow>()

            try {
                bridge.start()
                if (!xrayCoreManager.startCore(session.configJson)) {
                    _scanState.value = ScanUiState(false, "active_profile", 0, "خطا در اجرای هسته Xray")
                    return
                }
                delay(160L)

                for ((i, vec) in vectors.withIndex()) {
                    if (scanGeneration.get() != scanGen) break
                    val pct = ((i + 1) * 100) / vectors.size
                    _scanState.value = ScanUiState(
                        isRunning = true,
                        mode = "active_profile",
                        percent = pct,
                        summary = "تست ${vec.vectorId} (${i + 1}/${vectors.size}): ${vec.codeName}"
                    )

                    bridge.updateVector(vec, cfgSettings.forwardStrideBytes, cfgSettings.strideJitterBytes)
                    bridge.dropActiveConnections()
                    delay(40L)
                    val fast = TunnelStreamVerifier.fastProbe(session.httpPort, 3800L)
                    if (fast.ok) {
                        val qual = TunnelStreamVerifier.runFullQualification(
                            httpPort = session.httpPort,
                            verifyUploadStream = cfgSettings.verifyUploadStream,
                            requireYoutube6s = false,
                            isCancelled = { scanGeneration.get() != scanGen }
                        )
                        val tunMs = (if (qual.latencyMs > 0) qual.latencyMs else fast.latencyMs).toInt()
                        val st = if (qual.fullyQualified) "VERIFIED" else "ONLINE"
                        val scoreVal = ((if (qual.fullyQualified) 100f else 72f) - (tunMs / 25f)).coerceIn(10f, 99.9f)

                        workingRows.add(
                            ScanResultRow(
                                scanType = "vector",
                                itemId = vec.vectorId,
                                rank = 0,
                                targetIndex = resolvedIdx,
                                boundVector = vec.vectorId,
                                title = "${vec.vectorId} • ${vec.codeName}",
                                category = vec.family,
                                endpoint = "${profile.host}:${profile.port}",
                                tcpMs = tcpBase,
                                tunnelMs = tunMs,
                                status = st,
                                score = scoreVal,
                                detail = vec.summary,
                                countryCode = profile.countryCode,
                                flagEmoji = profile.flagEmoji
                            )
                        )

                        val ranked = workingRows
                            .sortedWith(compareBy<ScanResultRow> { it.status != "VERIFIED" }.thenBy { it.tunnelMs })
                            .mapIndexed { rIdx, r -> r.copy(rank = rIdx + 1) }
                        _scanRows.value = ranked
                    }
                }
            } finally {
                xrayCoreManager.stopCore()
                bridge.stop()
            }

            val finalRows = _scanRows.value
            _scanState.value = ScanUiState(
                isRunning = false,
                mode = "active_profile",
                percent = 100,
                summary = "تکمیل شد: ${finalRows.size} متد فعال از ${vectors.size} بردار"
            )
            saveScanCacheToDisk()
            appendLog("Vector scan finished: ${finalRows.size}/${vectors.size} working.")

            val topWinner = finalRows.firstOrNull()
            if (autoConnect && topWinner != null && scanGeneration.get() == scanGen) {
                applyScannedVector(
                    vectorId = topWinner.itemId,
                    targetIndex = resolvedIdx,
                    endpoint = "",
                    autoConnect = true
                )
            }
        }
    }

    private suspend fun runFullRepositoryScan(
        scanGen: Long,
        autoConnect: Boolean,
        pruneDead: Boolean
    ) {
        pipelineMutex.withLock {
            val repo = _profiles.value
            if (repo.isEmpty()) {
                _scanState.value = ScanUiState(false, "full_repository", 0, "مخزن کانفیگ خالی است")
                return
            }

            if (_engineState.value == EngineState.CONNECTED) {
                teardownActiveRuntime()
                _engineState.value = EngineState.DISCONNECTED
                _telemetry.update { it.copy(uiPhase = "IDLE", isConnected = false, isConnecting = false) }
            }

            _scanRows.value = emptyList()
            _scanState.value = ScanUiState(
                isRunning = true,
                mode = "full_repository",
                percent = 1,
                summary = "پویش سلامت ${repo.size} سرور مخزن..."
            )
            appendLog("Full repository scan started (${repo.size} profiles)...")

            val cfgSettings = _settings.value
            val collected = mutableListOf<ScanResultRow>()

            for ((idx, node) in repo.withIndex()) {
                if (scanGeneration.get() != scanGen) break
                val pct = ((idx + 1) * 100) / repo.size
                _scanState.value = ScanUiState(
                    isRunning = true,
                    mode = "full_repository",
                    percent = pct,
                    summary = "تست [${idx + 1}/${repo.size}]: ${node.flagEmoji} ${node.name}"
                )

                val tcpRtt = TunnelStreamVerifier.tcpReachabilityCheck(
                    host = node.host,
                    port = node.port,
                    timeoutMs = 1600,
                    protectSocket = { sock -> AlanVpnService.protectRawSocket(sock) }
                )
                if (tcpRtt < 0) {
                    updateProfileStatus(node.uid, node.cachedVectorId, -1, "DEAD")
                    continue
                }

                val eval = evaluateNodeInSandbox(
                    profile = node,
                    settings = cfgSettings,
                    maxVectors = 4,
                    isCancelled = { scanGeneration.get() != scanGen }
                )
                val bestVec = eval.qualifiedVector ?: eval.softVector
                if (bestVec != null && eval.latencyMs > 0) {
                    val tunMs = eval.latencyMs.toInt()
                    val st = if (eval.qualifiedVector != null) "VERIFIED" else "ONLINE"
                    updateProfileStatus(node.uid, bestVec.vectorId, tunMs, st)

                    val scoreVal = ((if (st == "VERIFIED") 100f else 75f) - (tunMs / 30f)).coerceIn(10f, 99.9f)
                    collected.add(
                        ScanResultRow(
                            scanType = "profile",
                            itemId = node.uid,
                            rank = 0,
                            targetIndex = idx,
                            boundVector = bestVec.vectorId,
                            title = "${node.flagEmoji} ${node.name}",
                            category = node.protocol,
                            endpoint = "${node.host}:${node.port}",
                            tcpMs = tcpRtt.toInt(),
                            tunnelMs = tunMs,
                            status = st,
                            score = scoreVal,
                            detail = "${bestVec.vectorId} • ${bestVec.codeName}",
                            countryCode = node.countryCode,
                            flagEmoji = node.flagEmoji
                        )
                    )
                    val ranked = collected
                        .sortedWith(compareBy<ScanResultRow> { it.status != "VERIFIED" }.thenBy { it.tunnelMs })
                        .mapIndexed { rIdx, r -> r.copy(rank = rIdx + 1) }
                    _scanRows.value = ranked
                } else {
                    updateProfileStatus(node.uid, "", -1, "DEAD")
                }
            }

            if (pruneDead && scanGeneration.get() == scanGen) {
                removeDeadConfigs()
            }

            val healthyCount = _scanRows.value.size
            _scanState.value = ScanUiState(
                isRunning = false,
                mode = "full_repository",
                percent = 100,
                summary = "اسکن مخزن کامل شد: $healthyCount سرور سالم از ${repo.size}"
            )
            saveScanCacheToDisk()
            appendLog("Repository scan finished: $healthyCount/${repo.size} healthy.")

            val winner = _scanRows.value.firstOrNull()
            if (autoConnect && winner != null && scanGeneration.get() == scanGen) {
                val winIdx = _profiles.value.indexOfFirst { it.uid == winner.itemId }
                if (winIdx >= 0) {
                    connectScannedProfile(winIdx, winner.boundVector, "")
                }
            }
        }
    }

    private fun startTelemetryTicker() {
        scope.launch {
            var notifTickMod = 0
            while (isActive) {
                // ALAN_V290_P1:zero_cpu_idle_ticker
                if (_engineState.value != EngineState.CONNECTED) {
                    _engineState.first { it == EngineState.CONNECTED }
                }
                val inFg = appInForeground.get()
                val sleepMs = if (inFg) 1500L else 12000L
                delay(sleepMs)
                if (_engineState.value != EngineState.CONNECTED) continue
                val bridge = liveBridge ?: continue

                val curTx = bridge.txBytesTotal.get()
                val curRx = bridge.rxBytesTotal.get()
                val deltaTx = (curTx - prevTxBytes).coerceAtLeast(0L)
                val deltaRx = (curRx - prevRxBytes).coerceAtLeast(0L)
                prevTxBytes = curTx
                prevRxBytes = curRx

                val elapsedSec = sleepMs / 1000.0
                val txKbps = (deltaTx.toDouble() / 1024.0) / elapsedSec
                val rxKbps = (deltaRx.toDouble() / 1024.0) / elapsedSec
                val rxStr = formatByteRate(rxKbps)
                val txStr = formatByteRate(txKbps)

                if (inFg) {
                    val uptimeSec = ((System.currentTimeMillis() - connectedTimestampMs) / 1000L).coerceAtLeast(0L)
                    val (rxHist, txHist, pingHist) = synchronized(historyLock) {
                        pushBounded(rxHistoryQueue, rxKbps.toFloat())
                        pushBounded(txHistoryQueue, txKbps.toFloat())
                        if (pingHistoryQueue.isEmpty() && _telemetry.value.pingMs > 0) {
                            pushBounded(pingHistoryQueue, _telemetry.value.pingMs.toFloat())
                        }
                        Triple(rxHistoryQueue.toList(), txHistoryQueue.toList(), pingHistoryQueue.toList())
                    }
                    _telemetry.update {
                        it.copy(
                            uptimeLabel = formatUptimeHms(uptimeSec),
                            txRateKbps = txKbps.toFloat(),
                            rxRateKbps = rxKbps.toFloat(),
                            txRateLabel = txStr,
                            rxRateLabel = rxStr,
                            rxHistory = rxHist,
                            txHistory = txHist,
                            pingHistory = pingHist
                        )
                    }
                }

                notifTickMod = (notifTickMod + 1) % 2
                if ((notifTickMod == 0 || !inFg) && !(_settings.value.proxyOnlyMode || _settings.value.tunnelMode.equals("PROXY", true))) {
                    val tNow = _telemetry.value
                    val remarkTitle = tNow.activeProfileName.trim().ifBlank { APP_NAME }
                    val vecTag = if (tNow.pingMs > 0) "${tNow.activeVectorId} • ${tNow.pingMs}ms" else tNow.activeVectorId
                    AlanVpnService.activeInstance?.updateNotificationLive(
                        profileTitle = remarkTitle,
                        vectorLabel = vecTag,
                        speedLine = "↓ $rxStr  •  ↑ $txStr"
                    )
                }
            }
        }
    }

    private fun startSelfHealingWatchdog() {
        scope.launch {
            var lastCheckedRx = 0L
            while (isActive) {
                // ALAN_V290_P1:zero_cpu_idle_watchdog
                if (_engineState.value != EngineState.CONNECTED) {
                    watchdogFailureStreak = 0
                    lastCheckedRx = 0L
                    _engineState.first { it == EngineState.CONNECTED }
                }
                // Adaptive interval: 60s when stable, 10s when shaky/recovering
                val waitMs = if (watchdogFailureStreak > 0) 10_000L else 60_000L
                delay(waitMs)
                val cfg = _settings.value
                if (_engineState.value != EngineState.CONNECTED || !cfg.autoPilot || !cfg.selfHealingWatchdog) {
                    watchdogFailureStreak = 0
                    lastCheckedRx = 0L
                    continue
                }
                if (pipelineMutex.isLocked) continue

                // Passive traffic check: if real data flowed, tunnel is healthy -> zero active probe battery cost!
                val curRx = liveBridge?.rxBytesTotal?.get() ?: 0L
                if (curRx - lastCheckedRx >= 2048L) {
                    lastCheckedRx = curRx
                    watchdogFailureStreak = 0
                    continue
                }
                lastCheckedRx = curRx

                val session = liveSession ?: continue
                val probe = TunnelStreamVerifier.fastProbe(session.httpPort, 3000L)
                if (probe.ok) {
                    watchdogFailureStreak = 0
                    val pMs = probe.latencyMs.toInt()
                    pushPingSample(pMs.toFloat())
                    if (appInForeground.get()) {
                        _telemetry.update { it.copy(pingMs = pMs, pingHistory = snapshotQueue(pingHistoryQueue)) }
                    }
                    continue
                }

                watchdogFailureStreak++
                appendLog("Watchdog check failed ($watchdogFailureStreak/2): ${probe.reason}")
                if (watchdogFailureStreak >= 2) {
                    watchdogFailureStreak = 0
                    val bridge = liveBridge ?: continue
                    val activeProfile = _profiles.value.getOrNull(_selectedIndex.value) ?: continue
                    val curId = bridge.getCurrentVector().vectorId
                    AlanCarrierMemory.recordFailure(appContext, curId)
                    val learned = AlanCarrierMemory.getTopVectorIdsForCarrier(AlanCarrierMemory.detectCurrentCarrier(appContext))
                    val plan = UriConfigCodec.buildVectorPlan(activeProfile, cfg, learned)

                    val lockedVec = resolveLockedVectorId(activeProfile, cfg)
                    if (lockedVec != null) {
                        appendLog("Watchdog: متد روی $lockedVec قفل است — بازیابی سوکت‌ها و استخر گرم روی همین متد...")
                        bridge.setMethodLocked(true)
                        bridge.dropActiveConnections()
                        continue
                    }
                    appendLog("Watchdog healing: rotating vector from $curId...")
                    var healed = false
                    val curIsVec31 = Vec31Tls13Engine.isVec31VectorId(curId) // ALAN_V301:watchdog_tls13_compat
                    for (candidate in plan) {
                        if (_engineState.value != EngineState.CONNECTED) break
                        if (candidate.vectorId == curId) continue
                        if (Vec31Tls13Engine.isVec31VectorId(candidate.vectorId) != curIsVec31) continue
                        bridge.updateVector(candidate, cfg.forwardStrideBytes, cfg.strideJitterBytes)
                        bridge.dropActiveConnections()
                        val verify = TunnelStreamVerifier.fastProbe(session.httpPort, 2600L)
                        if (verify.ok) {
                            healed = true
                            val newPing = verify.latencyMs.toInt()
                            AlanCarrierMemory.recordSuccess(appContext, candidate.vectorId, newPing)
                            pushPingSample(newPing.toFloat())
                            updateProfileStatus(activeProfile.uid, candidate.vectorId, newPing, "VERIFIED")
                            val layer = activeProfile.sni.ifBlank { activeProfile.host }
                            _telemetry.update {
                                it.copy(
                                    activeVectorId = candidate.vectorId,
                                    activeVectorName = candidate.codeName,
                                    pingMs = newPing,
                                    statusDetail = "${candidate.codeName}  •  لایه: $layer",
                                    pingHistory = snapshotQueue(pingHistoryQueue)
                                )
                            }
                            AlanVpnService.activeInstance?.updateNotificationSummary(
                                activeProfile.name.trim().ifBlank { APP_NAME },
                                candidate.vectorId
                            )
                            appendLog("Watchdog healed tunnel via ${candidate.vectorId} (${newPing}ms)")
                            break
                        }
                    }

                    if (!healed) {
                        bridge.updateVector(
                            VectorCatalog.findVector(curId),
                            cfg.forwardStrideBytes,
                            cfg.strideJitterBytes
                        )
                    }
                }
            }
        }
    }

    private fun detectNetworkOperatorLabel(): String {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork
            val caps = if (net != null) cm.getNetworkCapabilities(net) else null
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                "Wi-Fi"
            } else {
                val tm = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                val op = tm?.networkOperatorName?.trim().orEmpty()
                if (op.isNotEmpty()) op else "Mobile Data"
            }
        } catch (_: Throwable) {
            "Network"
        }
    }

    private fun saveScanCacheToDisk() {
        synchronized(storageLock) {
            try {
                val arr = JSONArray()
                for (r in _scanRows.value) {
                    arr.put(
                        JSONObject().apply {
                            put("scanType", r.scanType)
                            put("itemId", r.itemId)
                            put("rank", r.rank)
                            put("targetIndex", r.targetIndex)
                            put("boundVector", r.boundVector)
                            put("title", r.title)
                            put("category", r.category)
                            put("endpoint", r.endpoint)
                            put("tcpMs", r.tcpMs)
                            put("tunnelMs", r.tunnelMs)
                            put("status", r.status)
                            put("score", r.score.toDouble())
                            put("detail", r.detail)
                            put("countryCode", r.countryCode)
                            put("flagEmoji", r.flagEmoji)
                        }
                    )
                }
                val root = JSONObject().apply {
                    put("mode", _scanState.value.mode)
                    put("summary", _scanState.value.summary)
                    put("rows", arr)
                }
                scanCacheFile.writeText(root.toString(), Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    private fun loadScanCacheFromDisk() {
        if (!scanCacheFile.exists()) return
        try {
            val root = JSONObject(scanCacheFile.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("rows") ?: return
            val list = ArrayList<ScanResultRow>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    ScanResultRow(
                        scanType = o.optString("scanType", "vector"),
                        itemId = o.optString("itemId", ""),
                        rank = o.optInt("rank", i + 1),
                        targetIndex = o.optInt("targetIndex", 0),
                        boundVector = o.optString("boundVector", ""),
                        title = o.optString("title", ""),
                        category = o.optString("category", ""),
                        endpoint = o.optString("endpoint", ""),
                        tcpMs = o.optInt("tcpMs", 0),
                        tunnelMs = o.optInt("tunnelMs", 0),
                        status = o.optString("status", "VERIFIED"),
                        score = o.optDouble("score", 90.0).toFloat(),
                        detail = o.optString("detail", ""),
                        countryCode = o.optString("countryCode", "UN"),
                        flagEmoji = o.optString("flagEmoji", "")
                    )
                )
            }
            if (list.isNotEmpty()) {
                _scanRows.value = list
                _scanState.value = ScanUiState(
                    isRunning = false,
                    mode = root.optString("mode", "active_profile"),
                    percent = 100,
                    summary = root.optString("summary", "نتایج آخرین اسکن بازیابی شد")
                )
            }
        } catch (_: Throwable) {
        }
    }

    private fun buildDefaultStages(): List<ConnectionStageStep> = listOf(
        ConnectionStageStep(1, "SYNC_PARSE", "آماده‌سازی مخزن و تحلیل کانفیگ"),
        ConnectionStageStep(2, "TCP_PREFLIGHT", "پیش‌پالایش لایه ۴ و پینگ TCP"),
        ConnectionStageStep(3, "CORE_BRIDGE", "راه‌اندازی هسته Xray و پل MSG_OOB"),
        ConnectionStageStep(4, "FAST_RESUME", "بررسی متد کش‌شده قبلی"),
        ConnectionStageStep(5, "VECTOR_SCAN", "اسکن رقابتی ماتریس متدهای ضد DPI"),
        ConnectionStageStep(6, "STREAM_QUALIFY", "راستی‌آزمایی آپلود و پایداری ۶ ثانیه"),
        ConnectionStageStep(7, "TUN_GEO_LOCK", "قفل AlanTUN و شناسایی کشور خروجی")
    )

    private fun resetConnectionStagesForNewRun() {
        _connectionStages.value = buildDefaultStages()
    }

    private fun updateStageState(
        stepNumber: Int,
        state: String,
        subtitle: String,
        badge: String
    ) {
        _connectionStages.update { list ->
            list.map { step ->
                if (step.stepNumber == stepNumber) {
                    step.copy(state = state, subtitle = subtitle, badgeText = badge)
                } else {
                    step
                }
            }
        }
    }

    private fun markVectorProbe(vectorId: String, state: String, latencyMs: Int) {
        _liveVectorProbes.update { list ->
            list.map { item ->
                if (item.vectorId == vectorId) {
                    item.copy(state = state, latencyMs = latencyMs)
                } else {
                    item
                }
            }
        }
    }

    private fun refreshVectorProbeRanks(
        sortedPassed: List<Pair<BypassVector, Long>>,
        justPassedId: String,
        justPassedMs: Int
    ) {
        val rankMap = sortedPassed.mapIndexed { idx, p -> p.first.vectorId to (idx + 1) }.toMap()
        _liveVectorProbes.update { list ->
            list.map { item ->
                val rk = rankMap[item.vectorId] ?: 0
                if (item.vectorId == justPassedId) {
                    item.copy(state = "PASSED", latencyMs = justPassedMs, rank = rk)
                } else if (rk > 0) {
                    item.copy(rank = rk)
                } else {
                    item
                }
            }
        }
    }

    private fun applyCountryPaletteToTelemetry(profile: ProfileItem, spec: CountryThemeSpec) {
        _telemetry.update {
            it.copy(
                activeProfileUid = profile.uid,
                activeProfileName = profile.name,
                activeProtocol = profile.protocol,
                layerHost = profile.sni.ifBlank { profile.host },
                countryCode = spec.code,
                countryName = spec.nameFa,
                flagEmoji = spec.flagEmoji,
                flagStripeColors = spec.stripeColors,
                accentPrimaryColor = spec.accentPrimary,
                accentSecondaryColor = spec.accentSecondary
            )
        }
    }

    private fun setConnectingTelemetry(
        phase: String,
        headline: String,
        detail: String,
        percent: Int,
        stageIndex: Int
    ) {
        val pct = percent.coerceIn(0, 100)
        _taskProgress.value = TaskProgressState(
            active = true,
            percent = pct,
            message = detail,
            stageIndex = stageIndex,
            stageCount = 7
        )
        _telemetry.update {
            it.copy(
                uiPhase = phase,
                isConnecting = true,
                isConnected = false,
                statusHeadline = headline,
                statusDetail = detail,
                buttonText = "لغو عملیات",
                progressPercent = pct,
                currentStageIndex = stageIndex
            )
        }
    }

    private fun pushPingSample(valueMs: Float) {
        synchronized(historyLock) {
            pushBounded(pingHistoryQueue, valueMs)
        }
    }

    private fun clearSparklines() {
        synchronized(historyLock) {
            rxHistoryQueue.clear()
            txHistoryQueue.clear()
            pingHistoryQueue.clear()
        }
    }

    private fun snapshotQueue(q: ArrayDeque<Float>): List<Float> {
        return synchronized(historyLock) { q.toList() }
    }

    private fun pushBounded(q: ArrayDeque<Float>, v: Float) {
        if (q.size >= SPARKLINE_WINDOW) {
            q.removeFirst()
        }
        q.addLast(v)
    }

    private fun teardownActiveRuntime() {
        try {
            AlanVpnService.stopTunService(appContext)
        } catch (_: Throwable) {
        }
        xrayCoreManager.stopCore()
        liveBridge?.stop()
        liveBridge = null
        try { liveDnsForwarder?.close() } catch (_: Throwable) {}
        liveDnsForwarder = null
        liveSession = null
        synchronized(historyLock) {
            pingHistoryQueue.clear()
            rxHistoryQueue.clear()
            txHistoryQueue.clear()
        }
        _telemetry.update {
            it.copy(
                pingMs = 0,
                pingHistory = emptyList(),
                rxRateKbps = 0f,
                txRateKbps = 0f,
                rxRateLabel = "0 B/s",
                txRateLabel = "0 B/s",
                rxHistory = emptyList(),
                txHistory = emptyList(),
                uptimeLabel = "00:00:00"
            )
        }
    }

    private fun isGenValid(gen: Long): Boolean = opGeneration.get() == gen

    private fun updateProfileStatus(uid: String, cachedVectorId: String, pingMs: Int, status: String) {
        val selIdx = _selectedIndex.value
        _profiles.update { list ->
            list.mapIndexed { idx, p ->
                if (p.uid == uid) {
                    p.copy(
                        cachedVectorId = cachedVectorId.ifBlank { p.cachedVectorId },
                        pingMs = pingMs,
                        status = status,
                        isSelected = idx == selIdx
                    )
                } else {
                    p.copy(isSelected = idx == selIdx)
                }
            }
        }
        saveRepositoryToDisk()
    }

    private fun triggerInstantGeoLocationProbes(candidates: List<ProfileItem>, allowMicroTunnelForCdn: Boolean = false) {
        val unknownOnly = candidates.filter { it.countryCode == "UN" }
        if (unknownOnly.isEmpty()) return
        scope.launch {
            val byHost = unknownOnly.groupBy { it.host.trim().lowercase(Locale.US) }
            var resolvedHosts = 0
            for ((hostKey, itemsForHost) in byHost) {
                if (hostKey.isEmpty()) continue
                geoProbeSemaphore.withPermit {
                    val fastRes = geoIpResolver.resolveHostCountryFast(hostKey)
                    val code = fastRes.countryCode
                    if (code != "UN") {
                        val spec = CountryPaletteRegistry.resolveByCode(code)
                        resolvedHosts++
                        for (item in itemsForHost) {
                            if (item.countryCode == "UN") {
                                updateProfileCountry(item.uid, spec)
                            }
                        }
                        val activeUid = _profiles.value.getOrNull(_selectedIndex.value)?.uid ?: _telemetry.value.activeProfileUid
                        if (!_telemetry.value.isConnected && itemsForHost.any { it.uid == activeUid }) {
                            _telemetry.update {
                                it.copy(
                                    countryCode = spec.code,
                                    countryName = spec.nameFa,
                                    flagEmoji = spec.flagEmoji,
                                    flagStripeColors = spec.stripeColors,
                                    accentPrimaryColor = spec.accentPrimary,
                                    accentSecondaryColor = spec.accentSecondary
                                )
                            }
                        }
                    }
                }
            }
            if (resolvedHosts > 0) {
                appendLog("Geo-IP resolved $resolvedHosts server host(s).")
            }
        }
    }

    private suspend fun probeCloudflareExitCountrySilently(profile: ProfileItem): String {
        if (_engineState.value != EngineState.DISCONNECTED || pipelineMutex.isLocked) return "UN"
        return pipelineMutex.withLock {
            if (_engineState.value != EngineState.DISCONNECTED) return@withLock "UN"
            val cfg = _settings.value
            val session = try {
                UriConfigCodec.compileXraySession(profile, cfg, 0, 0, 0, forceLogSilent = true)
            } catch (_: Throwable) {
                return@withLock "UN"
            }
            val plan = UriConfigCodec.buildVectorPlan(profile, cfg, AlanCarrierMemory.getTopVectorIdsForCarrier(AlanCarrierMemory.detectCurrentCarrier(appContext))).take(2)
            val bridge = FullDuplexMutatorBridge(
                listenPort = session.bridgePort,
                initialRemoteHost = session.remoteHost,
                initialRemotePort = session.remotePort,
                initialVector = plan.first(),
                initialCustomStride = cfg.forwardStrideBytes,
                initialJitterBytes = cfg.strideJitterBytes,
                initialPreserveSingleTlsRecord = isRealityProfile(profile)
            )
            try {
                bridge.start()
                if (!xrayCoreManager.startCore(session.configJson)) return@withLock "UN"
                delay(120L)
                for (vec in plan) {
                    if (_engineState.value != EngineState.DISCONNECTED) break
                    bridge.updateVector(vec, cfg.forwardStrideBytes, cfg.strideJitterBytes)
                    bridge.dropActiveConnections()
                    delay(30L)
                    val geo = TunnelStreamVerifier.resolveEgressEndpoint(session.httpPort)
                    if (geo.countryCode.length == 2 && geo.countryCode != "UN" && geo.countryCode != "XX") {
                        geoIpResolver.rememberResolvedCountry(profile.host, geo.countryCode)
                        return@withLock geo.countryCode
                    }
                }
                "UN"
            } catch (_: Throwable) {
                "UN"
            } finally {
                xrayCoreManager.stopCore()
                bridge.stop()
            }
        }
    }

    private fun updateProfileCountry(uid: String, spec: CountryThemeSpec) {
        val selIdx = _selectedIndex.value
        _profiles.update { list ->
            list.mapIndexed { idx, p ->
                if (p.uid == uid) {
                    p.copy(
                        countryCode = spec.code,
                        countryName = spec.nameFa,
                        flagEmoji = spec.flagEmoji,
                        flagStripeColors = spec.stripeColors,
                        accentPrimaryColor = spec.accentPrimary,
                        accentSecondaryColor = spec.accentSecondary,
                        isSelected = idx == selIdx
                    )
                } else {
                    p.copy(isSelected = idx == selIdx)
                }
            }
        }
        saveRepositoryToDisk()
    }

    private fun ensureOfficialSubscriptionRegistered() {
        scope.launch(Dispatchers.IO) {
            try {
                syncInternalOfficialAutoPoolSuspend()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                appendLog("[AutoPool] Init sync skipped: ${t.javaClass.simpleName}")
            }
        }
    }

    private fun poolUriSha1Key(uri: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-1")
            val digest = md.digest(uri.toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02x".format(it) }.take(16)
        } catch (_: Throwable) {
            uri.hashCode().toUInt().toString(16)
        }
    }

    private fun loadPoolWinnerMetaMap(): org.json.JSONObject {
        val f = java.io.File(appContext.filesDir, ".pool_meta.json")
        if (!f.exists()) return org.json.JSONObject()
        return try {
            org.json.JSONObject(f.readText(Charsets.UTF_8))
        } catch (_: Throwable) {
            org.json.JSONObject()
        }
    }

    private fun savePoolWinnerMeta(rawUri: String, vecId: String, cleanIp: String, pingMs: Int) {
        try {
            val key = poolUriSha1Key(rawUri)
            val meta = loadPoolWinnerMetaMap()
            meta.put(
                key,
                org.json.JSONObject()
                    .put("vec", vecId)
                    .put("ip", cleanIp)
                    .put("ping", pingMs)
                    .put("ts", System.currentTimeMillis() / 1000L)
            )
            java.io.File(appContext.filesDir, ".pool_meta.json").writeText(meta.toString(), Charsets.UTF_8)
        } catch (_: Throwable) {
        }
    }

    private fun hydrateAutoPoolNodesWithMeta(nodes: List<ProfileItem>): List<ProfileItem> {
        val meta = loadPoolWinnerMetaMap()
        if (meta.length() == 0) return nodes
        return nodes.map { item ->
            val entry = meta.optJSONObject(poolUriSha1Key(item.uri))
            if (entry != null) {
                val vec = entry.optString("vec", "")
                val ip = entry.optString("ip", "")
                val ping = entry.optInt("ping", -1)
                item.copy(
                    host = if (ip.isNotBlank() && !CleanIpScannerEngine.isPoisonedIranIp(ip)) ip else item.host,
                    cachedVectorId = vec.ifBlank { item.cachedVectorId },
                    pingMs = if (ping > 0) ping else item.pingMs,
                    status = if (ping > 0) "VERIFIED" else item.status
                )
            } else {
                item
            }
        }
    }

    private fun isRealityProfile(profile: ProfileItem?): Boolean {
        if (profile == null) return false
        val u = profile.uri.lowercase(Locale.US)
        return u.contains("security=reality") || u.contains("pbk=")
    }

    fun isAutoRepoMode(): Boolean {
        return _settings.value.autoPilot || _selectedIndex.value < 0
    }

    private suspend fun syncInternalOfficialAutoPoolSuspend(): List<ProfileItem> = withContext(Dispatchers.IO) {
        val autoRepoUrls = listOf(
            "https://raw.githubusercontent.com/DrAlanK/Alan-RIP-Dpi/refs/heads/main/Alan-RIP-Dpi-Sub.txt"
        )
        val reportUrl = "https://raw.githubusercontent.com/DrAlanK/Alan-RIP-Dpi/refs/heads/main/Alan-RIP-Dpi-Report.json"
        val ctx = appContext ?: return@withContext emptyList()
        val cacheFile = java.io.File(ctx.filesDir, ".pool_cache.dat")
        val reportCacheFile = java.io.File(ctx.filesDir, ".pool_report.json")

        val clientBuilder = okhttp3.OkHttpClient.Builder()
            .connectTimeout(6500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(7500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)

        if (!_telemetry.value.isConnected) {
            clientBuilder.socketFactory(object : javax.net.SocketFactory() {
                override fun createSocket(): Socket = CleanIpScannerEngine.createProtectedRawSocket()
                override fun createSocket(h: String?, p: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 4200) }
                override fun createSocket(h: String?, p: Int, lh: InetAddress?, lp: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 4200) }
                override fun createSocket(h: InetAddress?, p: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(h, p), 4200) }
                override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket =
                    CleanIpScannerEngine.createProtectedRawSocket().apply { connect(InetSocketAddress(a, p), 4200) }
            })
        }

        val httpClient = clientBuilder.build()
        val collectedUris = LinkedHashSet<String>()

        for (url in autoRepoUrls) {
            try {
                val req = okhttp3.Request.Builder()
                    .url(url)
                    .header("User-Agent", "v2rayNG/1.9.5")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        UriConfigCodec.extractConfigLinesFromSubscriptionBody(body).forEach { u ->
                            if (u.isNotBlank()) collectedUris.add(u.trim())
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        var reportJsonStr = ""
        try {
            val repReq = okhttp3.Request.Builder()
                .url(reportUrl)
                .header("User-Agent", "Alan-RIP-DPI-Android/1.4.0")
                .get()
                .build()
            httpClient.newCall(repReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty().trim()
                    if (body.startsWith("{")) {
                        reportJsonStr = body
                        reportCacheFile.writeText(body, Charsets.UTF_8)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        if (reportJsonStr.isEmpty() && reportCacheFile.exists()) {
            try { reportJsonStr = reportCacheFile.readText(Charsets.UTF_8) } catch (_: Throwable) {}
        }

        val rawNodes: List<ProfileItem> = if (collectedUris.isNotEmpty()) {
            try {
                val rawBytes = collectedUris.joinToString("\n").toByteArray(Charsets.UTF_8)
                val b64 = android.util.Base64.encodeToString(rawBytes, android.util.Base64.NO_WRAP)
                cacheFile.writeText(b64, Charsets.UTF_8)
            } catch (_: Throwable) {
            }
            collectedUris.mapNotNull { UriConfigCodec.parseUriToProfileItem(it) }
        } else if (cacheFile.exists()) {
            try {
                val rawB64 = cacheFile.readText(Charsets.UTF_8).trim()
                val decoded = String(android.util.Base64.decode(rawB64, android.util.Base64.DEFAULT), Charsets.UTF_8)
                UriConfigCodec.extractConfigLinesFromSubscriptionBody(decoded).mapNotNull { UriConfigCodec.parseUriToProfileItem(it) }
            } catch (_: Throwable) {
                emptyList()
            }
        } else {
            emptyList()
        }

        if (rawNodes.isEmpty()) return@withContext emptyList()

        // Enrich country metadata from explicit [ISO-01] tags or CountryPaletteRegistry
        val enriched = hydrateAutoPoolNodesWithMeta(rawNodes).map { item ->
            val explicitCode = UriConfigCodec.extractExplicitIsoFromTitle(item.name)
            if (explicitCode.isNotEmpty() && explicitCode != item.countryCode) {
                val cSpec = CountryPaletteRegistry.resolveByCode(explicitCode)
                item.copy(
                    countryCode = cSpec.code,
                    countryName = cSpec.nameFa,
                    flagEmoji = cSpec.flagEmoji,
                    flagStripeColors = cSpec.stripeColors,
                    accentPrimaryColor = cSpec.accentPrimary,
                    accentSecondaryColor = cSpec.accentSecondary
                )
            } else {
                item
            }
        }

        cachedAutoRepoNodes = enriched
        rebuildAvailableRepoLocations(enriched, reportJsonStr)
        enriched
    }



    private fun loadPersistentData() {
        synchronized(storageLock) {
            var savedSelectedIdx = 0
            if (settingsFile.exists()) {
                try {
                    val j = JSONObject(settingsFile.readText(Charsets.UTF_8))
                    configuredBridgePort = j.optInt("bridgePort", 20809)
                    selectedProfileUidPersist = j.optString("selectedProfileUid", "").ifBlank { appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE).getString("selectedProfileUid", "") ?: "" }
                    savedSelectedIdx = j.optInt("selectedIndex", appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE).getInt("selectedIndex", 0))
                    _autoMethodStatus.value = j.optString("autoMethodStatus", "")
                    _settings.value = EngineSettings(
                        autoPilot = j.optBoolean("autoPilot", true),
                        requireYoutube6s = j.optBoolean("requireYoutube6s", true),
                        verifyUploadStream = j.optBoolean("verifyUploadStream", true),
                        selfHealingWatchdog = j.optBoolean("selfHealingWatchdog", true),
                        engineMode = j.optString("engineMode", "auto_hybrid"),
                        fragmentEnabled = j.optBoolean("fragmentEnabled", true),
                        fragmentPackets = j.optString("fragmentPackets", "tlshello"),
                        fragmentLength = j.optString("fragmentLength", "5-16"),
                        fragmentInterval = j.optString("fragmentInterval", "2-3"),
                        fingerprint = UriConfigCodec.sanitizeFingerprint(j.optString("fingerprint", "chrome")), // ALAN_V290_P1:sanitize_load_fp
                        alpnOverride = j.optString("alpnOverride", "auto"),
                        wsEarlyData = j.optInt("wsEarlyData", 2048),
                        muxEnabled = j.optBoolean("muxEnabled", false),
                        muxConcurrency = j.optInt("muxConcurrency", 8),
                        manualVectorId = j.optString("manualVectorId", "VEC-01"),
                        forwardStrideBytes = j.optInt("forwardStrideBytes", 400),
                        strideJitterBytes = j.optInt("strideJitterBytes", 32),
                        tunMtu = j.optInt("tunMtu", 1280),
                        tunDns = j.optString("tunDns", "8.8.8.8").let { if (it == "1.1.1.1" || it == "1.0.0.1") "8.8.8.8" else it }, // ALAN_V290_P1:heal_tundns
                        socksPort = j.optInt("socksPort", 10808),
                        httpPort = j.optInt("httpPort", 10809),
                        darkTheme = j.optBoolean("darkTheme", true),
                        lastActiveTab = j.optInt("lastActiveTab", 0),
                        subnetsRepoUrl = j.optString("subnetsRepoUrl", CleanIpScannerEngine.DEFAULT_GITHUB_SUBNETS_URL),
                        autoCleanIpForCf = j.optBoolean("autoCleanIpForCf", true),
                    tunnelMode = j.optString("tunnelMode", "VPN").let { if (it.equals("PROXY", true)) "VPN" else it },
                    proxyOnlyMode = j.optBoolean("proxyOnlyMode", j.optString("tunnelMode", "VPN").equals("PROXY", true)),
                    xrayDnsChainMode = j.optBoolean("xrayDnsChainMode", false),
                    preferredAutoUserGroup = j.optString("preferredAutoUserGroup", "ALL").ifBlank { "ALL" },
                    themePreset = j.optString("themePreset", "GOLD_OBSIDIAN").ifBlank { "GOLD_OBSIDIAN" },
                    customAccentHex = j.optString("customAccentHex", ""),
                    glassStyleLevel = j.optInt("glassStyleLevel", 1).coerceIn(0, 2),
                    themeToneIntensity = j.optDouble("themeToneIntensity", 0.50).toFloat().coerceIn(0f, 1f),
                    themeBorderIntensity = j.optDouble("themeBorderIntensity", 0.30).toFloat().coerceIn(0f, 1f),
                    themeNeuDepth = j.optDouble("themeNeuDepth", 0.80).toFloat().coerceIn(0f, 1f),
                    themeGlassAmount = j.optDouble("themeGlassAmount", 0.20).toFloat().coerceIn(0f, 1f),
                    themeSyncConnectColor = j.optBoolean("themeSyncConnectColor", true),
                    activeDohUrl = j.optString("activeDohUrl", "https://cloudflare-dns.com/dns-query"),
                    autoConnectSource = j.optString("autoConnectSource", "CLOUD_REPO"),
                    applyDpiOnUserAuto = j.optBoolean("applyDpiOnUserAuto", appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE).getBoolean("applyDpiOnUserAuto", true)),
                    splitTunnelMode = j.optString("splitTunnelMode", appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE).getString("splitTunnelMode", "ALL") ?: "ALL"),
                    splitTunnelPackagesCsv = j.optString("splitTunnelPackagesCsv", appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE).getString("splitTunnelPackagesCsv", "") ?: ""),
                        routingMode = j.optString("routingMode", "bypass_ir"),
                        domainStrategy = j.optString("domainStrategy", "IPIfNonMatch"),
                        blockAds = j.optBoolean("blockAds", true),
                        blockQuic = j.optBoolean("blockQuic", true),
                        enableSniffing = j.optBoolean("enableSniffing", true),
                        // ALAN_V290_P1:heal_remote_dns
                        remoteDns = j.optString("remoteDns", "8.8.8.8").let { if (it == "1.1.1.1" || it == "1.0.0.1") "8.8.8.8" else it },
                        domesticDns = j.optString("domesticDns", "178.22.122.100"),
                        fallbackDns = j.optString("fallbackDns", "94.140.14.14").let { if (it == "1.1.1.1" || it == "1.0.0.1") "94.140.14.14" else it },
                        dnsQueryStrategy = j.optString("dnsQueryStrategy", "UseIPv4"),
                        disableDnsCache = j.optBoolean("disableDnsCache", false),
                        customDirectDomains = j.optString("customDirectDomains", ""),
                        customProxyDomains = j.optString("customProxyDomains", ""),
                        customBlockedDomains = j.optString("customBlockedDomains", ""),
                        deepLogEnabled = j.optBoolean("deepLogEnabled", false),
                        memoryAuditIntervalMin = j.optInt("memoryAuditIntervalMin", 20),
                        methodLocked = j.optBoolean("methodLocked", false),
                        warmPoolMode = j.optString("warmPoolMode", "AUTO"),
                        finalmaskEnabled = j.optBoolean("finalmaskEnabled", false),
                        finalmaskJson = j.optString("finalmaskJson", FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED),
                        preferredAutoCountry = j.optString("preferredAutoCountry", "AUTO"),
                        preferredAutoTransport = j.optString("preferredAutoTransport", "ALL"),
                        autoRenameOnScan = j.optBoolean("autoRenameOnScan", false)
                    )
                    val restoredDoh = _settings.value.activeDohUrl.trim()
                    if (restoredDoh.isNotEmpty()) {
                        AlanDohEngine.activeDohUrl = restoredDoh
                        val epN = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(restoredDoh, true) }?.name
                            ?: restoredDoh.removePrefix("https://").removePrefix("tls://").take(26)
                        _dohScanState.update { it.copy(activeDohUrl = restoredDoh, activeDohName = epN) }
                    }
                    AlanVpnService.splitTunnelMode = _settings.value.splitTunnelMode
                    AlanVpnService.splitTunnelPackages = _settings.value.splitTunnelPackagesCsv
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .toSet()
                } catch (_: Throwable) {
                }
            }

            if (subscriptionsFile.exists()) {
                try {
                    val arr = JSONArray(subscriptionsFile.readText(Charsets.UTF_8))
                    val subs = ArrayList<SubscriptionItem>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val url = o.optString("url", "").trim()
                        if (url.isNotEmpty()) {
                            subs.add(
                                SubscriptionItem(
                                    id = o.optString("id", "sub-$i"),
                                    title = o.optString("title", "Subscription"),
                                    url = url,
                                    updatedAt = o.optString("updatedAt", ""),
                                urlNormalized = o.optString("urlNormalized", "").ifBlank { normalizeSubscriptionUrl(o.optString("url", "")) },
                                userAgent = o.optString("userAgent", ""),
                                autoUpdate = o.optBoolean("autoUpdate", true),
                                enabled = o.optBoolean("enabled", true),
                                profileCount = o.optInt("profileCount", 0)
                            )
                            )
                        }
                    }
                    _subscriptions.value = subs
                } catch (_: Throwable) {
                }
            }

            if (repositoryFile.exists()) {
                try {
                    val arr = JSONArray(repositoryFile.readText(Charsets.UTF_8))
                    val loaded = ArrayList<ProfileItem>(arr.length())
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val uri = o.optString("uri", "").trim()
                        val host = o.optString("host", "").trim()
                        if (uri.isEmpty() || host.isEmpty()) continue
                        val uid = o.optString("uid", UUID.randomUUID().toString().replace("-", "").take(12))
                        val ownerSub = o.optString("sourceSubId", "")
                        if (ownerSub.isNotEmpty()) {
                            profileSubOwnerMap[uid] = ownerSub
                        }
                        val nameStr = o.optString("name", "Server")
                        val sniStr = o.optString("sni", "")
                        val savedCc = o.optString("countryCode", "")
                        val country = CountryPaletteRegistry.detectCountry(
                            name = nameStr,
                            host = host,
                            sni = sniStr,
                            explicitCode = savedCc
                        )

                        loaded.add(
                            ProfileItem(
                                uid = uid,
                                name = nameStr,
                                protocol = o.optString("protocol", "VLESS"),
                                host = host,
                                originalHost = o.optString("originalHost", host),
                                port = o.optInt("port", 443),
                                sni = sniStr,
                                status = o.optString("status", "UNTESTED"),
                                pingMs = o.optInt("pingMs", 0),
                                cachedVectorId = o.optString("cachedVectorId", ""),
                                preferredVectorId = o.optString("preferredVectorId", "AUTO"),
                                isSelected = false,
                                uri = uri, groupName = o.optString("groupName", "دستی").ifBlank { "دستی" },
                                countryCode = country.code,
                                countryName = country.nameFa,
                                flagEmoji = country.flagEmoji,
                                flagStripeColors = country.stripeColors,
                                accentPrimaryColor = country.accentPrimary,
                                accentSecondaryColor = country.accentSecondary
                            )
                        )
                    }

                    if (loaded.isNotEmpty()) {
                        val byUid = loaded.indexOfFirst { it.uid == selectedProfileUidPersist }
                        val resolved = when {
                            byUid >= 0 -> byUid
                            savedSelectedIdx in loaded.indices -> savedSelectedIdx
                            else -> 0
                        }
                        _selectedIndex.value = resolved
                        val chosen = loaded[resolved]
                        selectedProfileUidPersist = chosen.uid
                        _profiles.value = loaded.mapIndexed { idx, p -> p.copy(isSelected = idx == resolved) }
                        _telemetry.update {
                            it.copy(
                                selectedIndex = resolved,
                                activeProfileUid = chosen.uid,
                                activeProfileName = chosen.name,
                                activeProtocol = chosen.protocol,
                                layerHost = chosen.sni.ifBlank { chosen.host },
                                countryCode = chosen.countryCode,
                                countryName = chosen.countryName,
                                flagEmoji = chosen.flagEmoji,
                                flagStripeColors = chosen.flagStripeColors,
                                accentPrimaryColor = chosen.accentPrimaryColor,
                                accentSecondaryColor = chosen.accentSecondaryColor
                            )
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
            AlanDohEngine.attachStorageDir(appContext.filesDir)
            loadScannerPrefsFromDisk()
    }

    private fun saveSettingsToDisk() {
        synchronized(storageLock) {
            try {
                val s = _settings.value
                val j = JSONObject().apply {
                    put("autoPilot", s.autoPilot)
                    put("requireYoutube6s", s.requireYoutube6s)
                    put("verifyUploadStream", s.verifyUploadStream)
                    put("selfHealingWatchdog", s.selfHealingWatchdog)
                    put("engineMode", s.engineMode)
                    put("fragmentEnabled", s.fragmentEnabled)
                    put("fragmentPackets", s.fragmentPackets)
                    put("fragmentLength", s.fragmentLength)
                    put("fragmentInterval", s.fragmentInterval)
                    put("fingerprint", s.fingerprint)
                    put("alpnOverride", s.alpnOverride)
                    put("wsEarlyData", s.wsEarlyData)
                    put("muxEnabled", s.muxEnabled)
                    put("muxConcurrency", s.muxConcurrency)
                    put("manualVectorId", s.manualVectorId)
                    put("forwardStrideBytes", s.forwardStrideBytes)
                    put("strideJitterBytes", s.strideJitterBytes)
                    put("tunMtu", s.tunMtu)
                    put("tunDns", s.tunDns)
                    put("socksPort", s.socksPort)
                    put("httpPort", s.httpPort)
                    put("darkTheme", s.darkTheme)
                    put("lastActiveTab", s.lastActiveTab)
                    put("subnetsRepoUrl", s.subnetsRepoUrl)
                    put("autoCleanIpForCf", s.autoCleanIpForCf)
                    put("preferredAutoCountry", s.preferredAutoCountry)
                    put("preferredAutoTransport", s.preferredAutoTransport)
                    put("autoRenameOnScan", s.autoRenameOnScan)
                    put("tunnelMode", s.tunnelMode)
                    put("proxyOnlyMode", s.proxyOnlyMode)
                    put("xrayDnsChainMode", s.xrayDnsChainMode)
                put("preferredAutoUserGroup", s.preferredAutoUserGroup)
                put("themePreset", s.themePreset)
                put("customAccentHex", s.customAccentHex)
                put("glassStyleLevel", s.glassStyleLevel)
                put("themeToneIntensity", s.themeToneIntensity.toDouble())
                put("themeBorderIntensity", s.themeBorderIntensity.toDouble())
                put("themeNeuDepth", s.themeNeuDepth.toDouble())
                put("themeGlassAmount", s.themeGlassAmount.toDouble())
                put("themeSyncConnectColor", s.themeSyncConnectColor)
                    put("activeDohUrl", s.activeDohUrl)
                    put("autoConnectSource", s.autoConnectSource)
                    put("applyDpiOnUserAuto", s.applyDpiOnUserAuto)
                    put("splitTunnelMode", s.splitTunnelMode)
                    put("splitTunnelPackagesCsv", s.splitTunnelPackagesCsv)
                    put("routingMode", s.routingMode)
                    put("domainStrategy", s.domainStrategy)
                    put("blockAds", s.blockAds)
                    put("blockQuic", s.blockQuic)
                    put("enableSniffing", s.enableSniffing)
                    put("remoteDns", s.remoteDns)
                    put("domesticDns", s.domesticDns)
                    put("fallbackDns", s.fallbackDns)
                    put("dnsQueryStrategy", s.dnsQueryStrategy)
                    put("disableDnsCache", s.disableDnsCache)
                    put("customDirectDomains", s.customDirectDomains)
                    put("customProxyDomains", s.customProxyDomains)
                    put("customBlockedDomains", s.customBlockedDomains)
                    put("deepLogEnabled", s.deepLogEnabled)
                    put("memoryAuditIntervalMin", s.memoryAuditIntervalMin)
                    put("methodLocked", s.methodLocked)
                    put("warmPoolMode", s.warmPoolMode)
                    put("finalmaskEnabled", s.finalmaskEnabled)
                    put("finalmaskJson", s.finalmaskJson)
                    put("autoMethodStatus", _autoMethodStatus.value)
                    put("bridgePort", configuredBridgePort)
                    put("selectedProfileUid", _profiles.value.getOrNull(_selectedIndex.value)?.uid ?: selectedProfileUidPersist)
                    put("selectedIndex", _selectedIndex.value)
                    val uidNow = _profiles.value.getOrNull(_selectedIndex.value)?.uid ?: selectedProfileUidPersist
                    try {
                        appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE)
                            .edit()
                            .putString("selectedProfileUid", uidNow)
                            .putInt("selectedIndex", _selectedIndex.value)
                            .apply()
                    } catch (_: Throwable) {}
                }
                settingsFile.writeText(j.toString(2), Charsets.UTF_8)
                appContext.getSharedPreferences("alan_rip_dpi_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("splitTunnelMode", s.splitTunnelMode)
                    .putString("splitTunnelPackagesCsv", s.splitTunnelPackagesCsv)
                    .putBoolean("applyDpiOnUserAuto", s.applyDpiOnUserAuto)
                    .putInt("tunMtu", s.tunMtu)
                    .commit()
            } catch (_: Throwable) {
            }
        }
    }

    private fun saveRepositoryToDisk() {
        synchronized(storageLock) {
            try {
                val arr = JSONArray()
                for (p in _profiles.value) {
                    arr.put(
                        JSONObject().apply {
                            put("uid", p.uid)
                            put("name", p.name)
                            put("protocol", p.protocol)
                            put("host", p.host)
                            put("originalHost", p.originalHost)
                            put("port", p.port)
                            put("sni", p.sni)
                            put("status", p.status)
                            put("pingMs", p.pingMs)
                            put("cachedVectorId", p.cachedVectorId)
                            put("preferredVectorId", p.preferredVectorId)
                            put("uri", p.uri)
                            put("countryCode", p.countryCode)
                            put("sourceSubId", profileSubOwnerMap[p.uid].orEmpty())
                        }
                    )
                }
                repositoryFile.writeText(arr.toString(), Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    private fun saveSubscriptionsToDisk() {
        synchronized(storageLock) {
            try {
                val arr = JSONArray()
                for (sub in _subscriptions.value) {
                    arr.put(
                        JSONObject().apply {
                            put("id", sub.id)
                            put("title", sub.title)
                            put("url", sub.url)
                            put("updatedAt", sub.updatedAt)
                            put("urlNormalized", sub.urlNormalized.ifBlank { normalizeSubscriptionUrl(sub.url) })
                            put("userAgent", sub.userAgent)
                            put("autoUpdate", sub.autoUpdate)
                            put("enabled", sub.enabled)
                            put("profileCount", sub.profileCount)
                        }
                    )
                }
                subscriptionsFile.writeText(arr.toString(2), Charsets.UTF_8)
            } catch (_: Throwable) {
            }
        }
    }

    private fun readClipboardText(): String {
        return try {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clip = cm?.primaryClip
            if (clip != null && clip.itemCount > 0) {
                clip.getItemAt(0).coerceToText(appContext)?.toString().orEmpty()
            } else {
                ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun asBool(v: Any, fallback: Boolean): Boolean {
        return when (v) {
            is Boolean -> v
            is String -> v.toBooleanStrictOrNull() ?: fallback
            is Number -> v.toInt() != 0
            else -> fallback
        }
    }

    private fun asInt(v: Any, fallback: Int): Int {
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: fallback
            else -> fallback
        }
    }

    private fun appendLog(msg: String) {
        val clean = msg.trim()
        if (clean.isEmpty()) return
        val formatted = "[${nowTime()}] $clean"
        synchronized(fullLogExportBuffer) {
            fullLogExportBuffer.add(formatted)
            if (fullLogExportBuffer.size > 4000) {
                fullLogExportBuffer.subList(0, 500).clear()
            }
        }
        val snapshot: List<String>? = synchronized(logLinesBuffer) {
            logLinesBuffer.add(formatted)
            if (logLinesBuffer.size > 1000) {
                logLinesBuffer.subList(0, 200).clear()
            }
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastLogEmitMs.get() >= 200L || clean.startsWith("[") || logLinesBuffer.size <= 35) {
                lastLogEmitMs.set(now)
                ArrayList(logLinesBuffer)
            } else {
                null
            }
        }
        if (snapshot != null) {
            _logs.value = snapshot
        }
    }

    private fun startMemoryLeakGuard() {
        scope.launch(Dispatchers.IO) {
            AlanHardwareProfiler.auditIntervalMinutes = _settings.value.memoryAuditIntervalMin.coerceIn(10, 120)
            AlanHardwareProfiler.lastAuditElapsedMs = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                // Lightweight passive cache hygiene only — NO manual System.gc() stop-the-world pauses!
                val intervalMin = _settings.value.memoryAuditIntervalMin.coerceIn(10, 120)
                AlanHardwareProfiler.auditIntervalMinutes = intervalMin
                delay(intervalMin * 60_000L)
                try {
                    runSafeMemoryGuardCycle(forceFullAudit = true, triggerLabel = "پاکسازی سبک دوره‌ای")
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun runSafeMemoryGuardCycle(forceFullAudit: Boolean, triggerLabel: String) {
        try {
            val sessions = liveBridge?.activeSessionCount ?: 0
            val before = AlanHardwareProfiler.captureSnapshot(appContext, sessions)

            // Trim only logs, buffer pool & dead sockets — let Android ART handle GC optimally!
            var trimmedLogs = 0
            synchronized(logLinesBuffer) {
                if (logLinesBuffer.size > 350) {
                    trimmedLogs = logLinesBuffer.size - 350
                    logLinesBuffer.subList(0, trimmedLogs).clear()
                    _logs.value = ArrayList(logLinesBuffer)
                }
            }
            synchronized(fullLogExportBuffer) {
                if (fullLogExportBuffer.size > 1500) {
                    fullLogExportBuffer.subList(0, fullLogExportBuffer.size - 1500).clear()
                }
            }
            val freedPool = FullDuplexMutatorBridge.trimGlobalCaches()
            val sweptSockets = try { liveBridge?.performCoalescedMaintenance() ?: 0 } catch (_: Throwable) { 0 }

            val after = AlanHardwareProfiler.captureSnapshot(appContext, liveBridge?.activeSessionCount ?: 0)
            val didTrim = trimmedLogs > 0 || freedPool > 0 || sweptSockets > 0
            val msg = "$triggerLabel: کش/بافر هرس شد ($freedPool) • سوکت مرده: $sweptSockets • Heap=${"%.1f".format(after.javaHeapUsedMb)}MB"
            AlanHardwareProfiler.markAuditCompleted(healed = didTrim, summary = msg, status = "HEALTHY")
            _hardwareHealth.value = AlanHardwareProfiler.captureSnapshot(appContext, liveBridge?.activeSessionCount ?: 0)
        } catch (_: Throwable) {
        }
    }

    override fun refreshHardwareHealth() {
        scope.launch(Dispatchers.IO) {
            val sessions = liveBridge?.activeSessionCount ?: 0
            _hardwareHealth.value = AlanHardwareProfiler.captureSnapshot(appContext, sessions)
        }
    }

    override fun runMemoryAuditNow() {
        scope.launch(Dispatchers.IO) {
            runSafeMemoryGuardCycle(forceFullAudit = true, triggerLabel = "پاکسازی دستی")
        }
    }

    override fun dismissUpdatePopup() {
        _appUpdateInfo.value = _appUpdateInfo.value.copy(available = false)
    }

    override fun setAppForeground(inForeground: Boolean) {
        appInForeground.set(inForeground)
    }


    private fun detectTransportAndSecurity(prof: ProfileItem): Pair<String, String> {
        val u = prof.uri.lowercase(Locale.US)
        val transport = when {
            u.contains("type=xhttp") || u.contains("type=splithttp") || u.contains("net\":\"xhttp") || u.contains("net\":\"splithttp") -> "XHTTP"
            u.contains("type=ws") || u.contains("net\":\"ws") -> "WS"
            u.contains("type=grpc") || u.contains("net\":\"grpc") -> "GRPC"
            u.contains("type=httpupgrade") -> "HTTPUPGRADE"
            u.contains("type=h2") || u.contains("type=http") -> "H2"
            else -> "TCP"
        }
        val security = when {
            u.contains("security=reality") || u.contains("pbk=") -> "REALITY"
            u.contains("security=tls") || u.contains("tls\":\"tls") || prof.port == 443 -> "TLS"
            else -> "NONE"
        }
        return transport to security
    }

    override fun stopCloudRepoSpeedTest() {
        cloudRepoSpeedJob?.cancel()
        cloudRepoSpeedJob = null
        _cloudRepoSpeedState.update { it.copy(isRunning = false, summary = "تست سرعت مخزن متوقف شد.") }
    }

    override fun startCloudRepoSpeedTest(countryFilter: String, transportFilter: String) {
        cloudRepoSpeedJob?.cancel()
        cloudRepoSpeedJob = scope.launch {
            val cFilter = countryFilter.trim().uppercase(Locale.US).ifBlank { "AUTO" }
            val tFilter = transportFilter.trim().uppercase(Locale.US).ifBlank { "ALL" }
            _cloudRepoSpeedRows.value = emptyList()
            _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                isRunning = true,
                percent = 5,
                summary = "در حال دریافت لیست سرورهای مخزن گیت‌هاب..."
            )

            try {
                val allNodes = syncInternalOfficialAutoPoolSuspend()
                if (allNodes.isEmpty()) {
                    _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                        isRunning = false,
                        percent = 0,
                        summary = "دریافت سرورهای مخزن ناموفق بود؛ اتصال اینترنت را بررسی کنید."
                    )
                    return@launch
                }

                val filtered = allNodes.filter { node ->
                    val (tr, sec) = detectTransportAndSecurity(node)
                    val protoUp = node.protocol.uppercase(Locale.US)
                    val countryOk = cFilter == "AUTO" || cFilter == "ALL" || node.countryCode.equals(cFilter, ignoreCase = true)
                    val transportOk = when (tFilter) {
                        "ALL" -> true
                        "XHTTP", "WS", "GRPC", "TCP", "H2", "HTTPUPGRADE" -> tr == tFilter
                        "REALITY", "TLS" -> sec == tFilter
                        "VLESS", "VMESS", "TROJAN", "SHADOWSOCKS", "SS" -> protoUp.startsWith(tFilter.take(4))
                        else -> true
                    }
                    countryOk && transportOk
                }.take(16)

                if (filtered.isEmpty()) {
                    _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                        isRunning = false,
                        percent = 0,
                        summary = "سروری با فیلتر ($cFilter / $tFilter) در مخزن یافت نشد."
                    )
                    return@launch
                }

                _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                    isRunning = true,
                    percent = 14,
                    summary = "تست سرعت واقعی ${filtered.size} سرور مخزن (پینگ + دانلود + آپلود)..."
                )

                val cfg = _settings.value
                val winners = java.util.Collections.synchronizedList(ArrayList<CloudRepoSpeedRow>())
                var testedCount = 0

                pipelineMutex.withLock {
                    if (_engineState.value == EngineState.CONNECTED) {
                        teardownActiveRuntime()
                        _engineState.value = EngineState.DISCONNECTED
                    }

                    // Keep battery & CPU cool: test 4 lanes concurrently per chunk
                    val chunks = filtered.chunked(4)
                    for (chunk in chunks) {
                        if (!isActive) break
                        val laneSpecs = ArrayList<Pair<ProfileItem, String>>()
                        for (prof in chunk) {
                            val origHost = prof.host.ifBlank { prof.originalHost }
                            val ep = withContext(Dispatchers.IO) {
                                cleanIpEngine.resolveUnpoisonedIpv4Blocking(origHost, 1100)
                            }
                            if (ep.isNotEmpty()) {
                                laneSpecs.add(prof to ep)
                            } else {
                                testedCount++
                            }
                        }

                        if (laneSpecs.isEmpty()) continue
                        val multiSession = try {
                            UriConfigCodec.compileMultiLaneProbeSession(laneSpecs, cfg)
                        } catch (_: Throwable) {
                            null
                        } ?: continue

                        val bridges = ArrayList<FullDuplexMutatorBridge>(multiSession.lanes.size)
                        val usedVectors = ArrayList<String>(multiSession.lanes.size)
                        xrayCoreManager.probeSilentMode = true
                        try {
                            for (lane in multiSession.lanes) { // ALAN_V301:cloudspeed_vec_safe
                                val plan = UriConfigCodec.buildBalancedRacePlan(lane.profile, cfg)
                                val vec = if (Vec31Tls13Engine.isVec31VectorId(lane.profile.preferredVectorId)) plan.first() else (plan.firstOrNull { it.family != "TLS13_PAD" } ?: plan.first())
                                usedVectors.add(vec.vectorId)
                                val br = FullDuplexMutatorBridge(
                                    listenPort = lane.bridgePort,
                                    initialRemoteHost = lane.remoteHost,
                                    initialRemotePort = lane.remotePort,
                                    initialVector = vec,
                                    initialCustomStride = cfg.forwardStrideBytes,
                                    initialJitterBytes = cfg.strideJitterBytes,
                                    initialRawPassthrough = vec.family == "DIRECT",
                                    initialPreserveSingleTlsRecord = isRealityProfile(lane.profile)
                                )
                                br.start()
                                bridges.add(br)
                            }

                            if (xrayCoreManager.startCore(multiSession.configJson)) {
                                waitLocalHttpReady(multiSession.lanes.first().httpPort, 500L)
                                coroutineScope {
                                    multiSession.lanes.mapIndexed { lIdx, lane ->
                                        async(Dispatchers.IO) {
                                            try {
                                                val pingRes = TunnelStreamVerifier.probeTunnelAndGeo(
                                                    httpPort = lane.httpPort,
                                                    timeoutMs = 2400L,
                                                    fetchGeo = false
                                                )
                                                if (pingRes.ok && pingRes.latencyMs > 0) {
                                                    val dlRes = TunnelStreamVerifier.measureSustainedDownloadKbps(lane.httpPort, 2800L)
                                                    val ulRes = TunnelStreamVerifier.measureAccurateUploadKbps(lane.httpPort, 2800L)
                                                    val (tr, sec) = detectTransportAndSecurity(lane.profile)
                                                    val cSpec = CountryPaletteRegistry.resolveByCode(lane.profile.countryCode)
                                                    val row = CloudRepoSpeedRow(
                                                        id = lane.profile.uid,
                                                        name = lane.profile.name,
                                                        rawUri = lane.profile.uri,
                                                        protocol = lane.profile.protocol,
                                                        transport = tr,
                                                        security = sec,
                                                        countryCode = cSpec.code,
                                                        countryNameFa = cSpec.nameFa,
                                                        hostPort = "${lane.profile.host}:${lane.profile.port}",
                                                        pingMs = pingRes.latencyMs,
                                                        downloadKbps = if (dlRes.ok) dlRes.kbps.toDouble() else 0.0,
                                                        uploadKbps = if (ulRes.ok) ulRes.kbps.toDouble() else 0.0,
                                                        boundVector = usedVectors.getOrElse(lIdx) { "VEC-27" }
                                                    )
                                                    winners.add(row)
                                                    val sorted = synchronized(winners) {
                                                        winners.sortedByDescending {
                                                            (it.downloadKbps * 1.4 + it.uploadKbps) - (it.pingMs / 14.0)
                                                        }
                                                    }
                                                    _cloudRepoSpeedRows.value = sorted
                                                }
                                            } catch (_: Throwable) {
                                            } finally {
                                                testedCount++
                                                val pct = (15 + ((testedCount * 85) / filtered.size.coerceAtLeast(1))).coerceIn(15, 99)
                                                _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                                                    isRunning = true,
                                                    percent = pct,
                                                    summary = "تست‌شده: $testedCount/${filtered.size}  •  سالم: ${winners.size}"
                                                )
                                            }
                                        }
                                    }.awaitAll()
                                }
                            }
                        } finally {
                            xrayCoreManager.stopCore()
                            bridges.forEach { it.stop() }
                            xrayCoreManager.probeSilentMode = false
                        }
                    }
                }

                val finalSorted = synchronized(winners) {
                    winners.sortedByDescending { (it.downloadKbps * 1.4 + it.uploadKbps) - (it.pingMs / 14.0) }
                }
                _cloudRepoSpeedRows.value = finalSorted
                _cloudRepoSpeedState.value = CloudRepoSpeedUiState(
                    isRunning = false,
                    percent = 100,
                    summary = if (finalSorted.isNotEmpty()) {
                        val top = finalSorted.first()
                        "تست کامل شد: ${finalSorted.size} سرور سالم (بهترین: ${top.pingMs}ms • ↓${"%.0f".format(Locale.US, top.downloadKbps)} KB/s)"
                    } else {
                        "سرور پاسخگویی در این فیلتر یافت نشد؛ فیلتر را روی همه بگذارید و دوباره تست کنید."
                    }
                )
            } catch (_: CancellationException) {
                _cloudRepoSpeedState.update { it.copy(isRunning = false, summary = "تست سرعت مخزن متوقف شد.") }
            } finally {
                _cloudRepoSpeedState.update { it.copy(isRunning = false) }
            }
        }
    }

    override fun connectCloudRepoSpeedRow(row: CloudRepoSpeedRow) {
        val parsed = UriConfigCodec.parseUriToProfileItem(row.rawUri) ?: return
        val list = _profiles.value.toMutableList()
        val existingIdx = list.indexOfFirst { it.uri == row.rawUri }
        val targetIdx = if (existingIdx >= 0) {
            val cur = list[existingIdx]
            list[existingIdx] = cur.copy(
                pingMs = row.pingMs,
                cachedVectorId = row.boundVector,
                status = "VERIFIED"
            )
            existingIdx
        } else {
            val cSpec = CountryPaletteRegistry.resolveByCode(row.countryCode)
            val fresh = parsed.copy(
                name = row.name,
                pingMs = row.pingMs,
                cachedVectorId = row.boundVector,
                status = "VERIFIED",
                countryCode = cSpec.code,
                countryName = cSpec.nameFa,
                flagEmoji = cSpec.flagEmoji,
                flagStripeColors = cSpec.stripeColors,
                accentPrimaryColor = cSpec.accentPrimary,
                accentSecondaryColor = cSpec.accentSecondary
            )
            list.add(0, fresh)
            0
        }
        _profiles.value = list
        saveRepositoryToDisk()
        connectScannedProfile(targetIdx, row.boundVector, "")
    }

    override fun exportFullBackupJson(): String {
        return try {
            saveSettingsToDisk()
            saveRepositoryToDisk()
            synchronized(storageLock) {
                val root = JSONObject()
                root.put("schema", "alan_rip_dpi_full_backup_v1")
                root.put("appVersion", com.alan.ripdpi.model.APP_VERSION)
                root.put("exportedAt", System.currentTimeMillis())

                if (settingsFile.exists()) {
                    root.put("settings", JSONObject(settingsFile.readText(Charsets.UTF_8)))
                }
                if (subscriptionsFile.exists()) {
                    root.put("subscriptions", JSONArray(subscriptionsFile.readText(Charsets.UTF_8)))
                }
                if (repositoryFile.exists()) {
                    val rawRepo = repositoryFile.readText(Charsets.UTF_8).trim()
                    if (rawRepo.startsWith("[")) root.put("profiles", JSONArray(rawRepo))
                    else if (rawRepo.startsWith("{")) root.put("profilesObj", JSONObject(rawRepo))
                }
                root.put("carrierMemory", AlanCarrierMemory.exportJsonArray())
                root.toString(2)
            }
        } catch (t: Throwable) {
            appendLog("[Backup] خطا در تهیه بکاپ: ${t.message}")
            ""
        }
    }

    override fun importFullBackupJson(rawJson: String): Pair<Boolean, String> {
        return try {
            val root = JSONObject(rawJson.trim())
            val hasAny = root.has("settings") || root.has("profiles") || root.has("profilesObj") || root.has("subscriptions") || root.has("carrierMemory")
            if (!hasAny) {
                return false to "فرمت فایل بکاپ معتبر نیست."
            }
            var profCount = 0
            var subCount = 0
            var memCount = 0
            synchronized(storageLock) {
                root.optJSONObject("settings")?.let { sObj ->
                    settingsFile.writeText(sObj.toString(2), Charsets.UTF_8)
                }
                root.optJSONArray("subscriptions")?.let { subArr ->
                    subscriptionsFile.writeText(subArr.toString(2), Charsets.UTF_8)
                    subCount = subArr.length()
                }
                root.optJSONArray("profiles")?.let { pArr ->
                    repositoryFile.writeText(pArr.toString(2), Charsets.UTF_8)
                    profCount = pArr.length()
                }
                root.optJSONObject("profilesObj")?.let { pObj ->
                    repositoryFile.writeText(pObj.toString(2), Charsets.UTF_8)
                    profCount = pObj.optJSONArray("profiles")?.length() ?: pObj.length()
                }
            }
            root.optJSONArray("carrierMemory")?.let { cmArr ->
                memCount = AlanCarrierMemory.importJsonArray(appContext, cmArr)
            }
            loadPersistentData()
            val msg = "بکاپ بازیابی شد ($profCount کانفیگ • $subCount ساب • $memCount رکورد اپراتور)"
            appendLog("[Backup] $msg")
            true to msg
        } catch (t: Throwable) {
            appendLog("[Backup] خطا در بازیابی بکاپ: ${t.message}")
            false to "خطا در خواندن فایل بکاپ: ${t.javaClass.simpleName}"
        }
    }

    override fun clearDnsCache(): Int {
        val clearedBridge = FullDuplexMutatorBridge.clearDnsCache()
        val swept = try { liveBridge?.performCoalescedMaintenance() ?: 0 } catch (_: Throwable) { 0 }
        try {
            // Clear JVM InetAddress cache hints if accessible without reflection warnings
            System.setProperty("networkaddress.cache.ttl", "30")
            System.setProperty("networkaddress.cache.negative.ttl", "0")
        } catch (_: Throwable) {}
        appendLog("[DNS] کش DNS پاکسازی شد (DoH=$clearedBridge • سوکت مرده=$swept)")
        return clearedBridge + swept
    }

    override fun pingActiveTarget() {
        scope.launch(Dispatchers.IO) {
            val session = liveSession
            // Immediately clear stale display so user never sees a fake/cached ping
            _telemetry.update { it.copy(pingMs = 0, statusDetail = "در حال سنجش پینگ واقعی...") }

            if (_engineState.value == EngineState.CONNECTED && _settings.value.tunnelMode.equals("DOH_VEIL", ignoreCase = true)) {
                val activeDnsUrl = _settings.value.activeDohUrl.trim().ifBlank { AlanDohEngine.activeDohUrl }
                val protoTag = AlanDohEngine.detectProtocolTag(activeDnsUrl)
                val epSpec = AlanDohEngine.getAllConfiguredEndpoints().firstOrNull { it.url.equals(activeDnsUrl, ignoreCase = true) }
                    ?: DohEndpointSpec("active-dns", "$protoTag DNS", activeDnsUrl, "", protoTag)
                appendLog("[Ping] سنجش پینگ زنده تونل DNS ($protoTag) بدون قطع اتصال...")
                val res = AlanDohEngine.querySingleDohBlocking(
                    endpoint = epSpec,
                    domain = _scannerPrefs.value.dohTestDomain.ifBlank { "github.com" },
                    timeoutMs = 2600
                )
                if (res.isHealthy && res.latencyMs > 0) {
                    pushPingSample(res.latencyMs.toFloat())
                    _telemetry.update {
                        it.copy(
                            pingMs = res.latencyMs,
                            pingHistory = snapshotQueue(pingHistoryQueue),
                            statusDetail = "پینگ زنده تونل DNS ($protoTag): ${res.latencyMs}ms"
                        )
                    }
                    appendLog("[Ping] پینگ تونل DNS تایید شد: ${res.latencyMs}ms (${res.statusDetail})")
                } else {
                    _telemetry.update {
                        it.copy(
                            pingMs = 0,
                            statusDetail = "پاسخ از سرور DNS دریافت نشد (${res.statusDetail})"
                        )
                    }
                    appendLog("[Ping] خطا در پینگ تونل DNS: ${res.statusDetail}")
                }
                return@launch
            }

            if (_engineState.value == EngineState.CONNECTED && session != null) {
                appendLog("[Ping] در حال تست پینگ واقعی End-to-End از طریق تونل فعال...")
                val probe = TunnelStreamVerifier.fastProbe(session.httpPort, 3800L)
                if (probe.ok) {
                    val pMs = probe.latencyMs.toInt().coerceAtLeast(1)
                    pushPingSample(pMs.toFloat())
                    _telemetry.update {
                        it.copy(
                            pingMs = pMs,
                            pingHistory = snapshotQueue(pingHistoryQueue),
                            statusDetail = "پینگ واقعی تونل: ${pMs}ms  •  ${it.activeVectorId}"
                        )
                    }
                    appendLog("[Ping] پینگ واقعی تونل تایید شد: ${pMs}ms")
                } else {
                    _telemetry.update {
                        it.copy(
                            pingMs = 0,
                            statusDetail = "پینگ واقعی تونل ناموفق (${probe.reason})"
                        )
                    }
                    appendLog("[Ping] خطا در پینگ واقعی تونل: ${probe.reason}")
                }
            } else {
                val idx = _selectedIndex.value
                val prof = _profiles.value.getOrNull(idx)
                if (prof == null) {
                    _telemetry.update { it.copy(pingMs = 0, statusDetail = "ابتدا یک کانفیگ انتخاب کنید یا متصل شوید.") }
                    return@launch
                }
                appendLog("[Ping] تست پینگ واقعی تونل روی کانفیگ '${prof.name}'...")
                // Clear old cached ping on profile before real test
                _profiles.update { list ->
                    list.mapIndexed { i, item -> if (i == idx) item.copy(pingMs = 0) else item }
                }
                pingSingleConfig(idx, true)

                // Wait for real micro-tunnel probe result (max 9s) and reflect ONLY the true verified ping
                var measured = 0
                for (step in 0 until 45) {
                    delay(200L)
                    if (_engineState.value == EngineState.CONNECTED) return@launch
                    val cur = _profiles.value.getOrNull(idx)?.pingMs ?: 0
                    if (cur != 0) {
                        measured = cur
                        break
                    }
                }
                if (measured > 0) {
                    pushPingSample(measured.toFloat())
                    _telemetry.update {
                        it.copy(
                            pingMs = measured,
                            pingHistory = snapshotQueue(pingHistoryQueue),
                            statusDetail = "پینگ واقعی کانفیگ '${prof.name}': ${measured}ms"
                        )
                    }
                } else {
                    _telemetry.update {
                        it.copy(
                            pingMs = 0,
                            statusDetail = "کانفیگ '${prof.name}' در تست واقعی پاسخ نداد (Timeout)"
                        )
                    }
                }
            }
        }
    }

    override fun resetHardwarePeaks() {
        AlanHardwareProfiler.resetPeaks()
        refreshHardwareHealth()
    }

    override fun exportAllLogsText(): String {
        val hw = AlanHardwareProfiler.captureSnapshot(appContext, liveBridge?.activeSessionCount ?: 0)
        val header = buildString {
            appendLine("=== Alan-RIP-Dpi v${com.alan.ripdpi.model.APP_VERSION} Full Diagnostic Log ===")
            appendLine("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}")
            appendLine("TunnelMode: ${_settings.value.tunnelMode} | Routing: ${_settings.value.routingMode} | DNS: ${_settings.value.remoteDns} / ${_settings.value.domesticDns}")
            appendLine("Hardware: CPU=${"%.1f".format(hw.cpuUsagePercent)}% | Heap=${"%.1f".format(hw.javaHeapUsedMb)}MB | RSS=${"%.1f".format(hw.totalRssMb)}MB | Threads=${hw.activeThreads} | FDs=${hw.openFds}")
            appendLine("MemGuard: status=${hw.leakGuardStatus} | interval=${hw.auditIntervalMinutes}m | autoHeals=${hw.totalAutoHeals} | last=${hw.lastAuditTime}")
            appendLine("=======================================================")
        }
        val body = synchronized(fullLogExportBuffer) { fullLogExportBuffer.joinToString("\n") }
        return header + "\n" + body
    }

    override fun importBypassListFromText(targetType: String, rawText: String, replaceExisting: Boolean): Int {
        val (domains, ips) = UriConfigCodec.parseRoutingEntries(rawText)
        val combined = (domains + ips).distinct()
        if (combined.isEmpty()) return 0

        val cur = _settings.value
        val normalizedTarget = targetType.trim().lowercase(Locale.US)
        val existingRaw = when (normalizedTarget) {
            "proxy" -> cur.customProxyDomains
            "block" -> cur.customBlockedDomains
            else -> cur.customDirectDomains
        }
        val mergedText = if (replaceExisting || existingRaw.isBlank()) {
            combined.joinToString("\n")
        } else {
            val (exD, exI) = UriConfigCodec.parseRoutingEntries(existingRaw)
            (exD + exI + combined).distinct().joinToString("\n")
        }

        val updated = when (normalizedTarget) {
            "proxy" -> cur.copy(customProxyDomains = mergedText)
            "block" -> cur.copy(customBlockedDomains = mergedText)
            else -> cur.copy(customDirectDomains = mergedText)
        }
        _settings.value = updated
        saveSettingsToDisk()
        appendLog("[Routing] ${combined.size} دامنه/آی‌پی از فایل به لیست '$normalizedTarget' وارد شد.")
        return combined.size
    }


}
