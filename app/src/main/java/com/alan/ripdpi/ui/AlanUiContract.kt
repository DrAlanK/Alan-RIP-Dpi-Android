package com.alan.ripdpi.ui

import com.alan.ripdpi.model.CountryPaletteRegistry
import com.alan.ripdpi.core.AppUpdateInfo
import com.alan.ripdpi.core.HardwareHealthSnapshot
import com.alan.ripdpi.model.VectorCatalog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ConnectionStageStep(
    val stepNumber: Int,
    val key: String,
    val title: String,
    val subtitle: String = "",
    val state: String = "PENDING",
    val badgeText: String = ""
)

data class LiveVectorProbeItem(
    val vectorId: String,
    val codeName: String,
    val family: String,
    val state: String = "QUEUED",
    val latencyMs: Int = -1,
    val rank: Int = 0
)

data class TelemetrySnapshot(
    val uiPhase: String = "IDLE",
    val isConnecting: Boolean = false,
    val isConnected: Boolean = false,
    val statusHeadline: String = "آماده اتصال",
    val statusDetail: String = "موتور هوشمند آماده برقراری تونل امن است.",
    val buttonText: String = "اتصال هوشمند",
    val uptimeLabel: String = "00:00:00",
    val egressIp: String = "—",
    val activeVectorId: String = "AUTO",
    val pingMs: Int = 0,
    val rxRateKbps: Float = 0f,
    val txRateKbps: Float = 0f,
    val rxRateLabel: String = "0 B/s",
    val txRateLabel: String = "0 B/s",
    val progressPercent: Int = 0,
    val selectedIndex: Int = -1,
    val activeProfileUid: String = "",
    val activeVectorName: String = "Auto-Adaptive Core",
    val activeProfileName: String = "—",
    val activeProtocol: String = "—",
    val layerHost: String = "—",
    val originCountryCode: String = "IR",
    val originCountryName: String = "ایران",
    val originFlagEmoji: String = CountryPaletteRegistry.IRAN_SPEC.flagEmoji,
    val countryCode: String = "UN",
    val countryName: String = "بین‌الملل",
    val flagEmoji: String = CountryPaletteRegistry.DEFAULT_SPEC.flagEmoji,
    val flagStripeColors: List<Long> = CountryPaletteRegistry.DEFAULT_SPEC.stripeColors,
    val accentPrimaryColor: Long = CountryPaletteRegistry.DEFAULT_SPEC.accentPrimary,
    val accentSecondaryColor: Long = CountryPaletteRegistry.DEFAULT_SPEC.accentSecondary,
    val currentStageIndex: Int = 0,
    val totalStages: Int = 7,
    val rxHistory: List<Float> = emptyList(),
    val txHistory: List<Float> = emptyList(),
    val pingHistory: List<Float> = emptyList()
)

data class TaskProgressState(
    val active: Boolean = false,
    val percent: Int = 0,
    val message: String = "",
    val stageIndex: Int = 0,
    val stageCount: Int = 7
)

data class ProfileItem(
    val uid: String,
    val name: String,
    val protocol: String = "VLESS",
    val host: String = "",
    val originalHost: String = "",
    val port: Int = 443,
    val sni: String = "",
    val status: String = "UNTESTED",
    val pingMs: Int = 0,
    val cachedVectorId: String = "",
    val preferredVectorId: String = "AUTO",
    val isSelected: Boolean = false,
    val uri: String = "",
    val countryCode: String = "UN",
    val countryName: String = "بین‌الملل",
    val flagEmoji: String = CountryPaletteRegistry.DEFAULT_SPEC.flagEmoji,
    val flagStripeColors: List<Long> = CountryPaletteRegistry.DEFAULT_SPEC.stripeColors,
    val accentPrimaryColor: Long = CountryPaletteRegistry.DEFAULT_SPEC.accentPrimary,
    val accentSecondaryColor: Long = CountryPaletteRegistry.DEFAULT_SPEC.accentSecondary,
    val groupName: String = "Manual"
)

data class EditableConfigFields(
    val name: String = "",
    val protocol: String = "vless",
    val address: String = "",
    val port: Int = 443,
    val uuidOrPassword: String = "",
    val network: String = "ws",
    val security: String = "tls",
    val sni: String = "",
    val hostHeader: String = "",
    val path: String = "/",
    val alpn: String = "http/1.1",
    val fingerprint: String = "chrome", // ALAN_PATCH_KIT_V281:valid_fp_editable
    val flow: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val preferredVectorId: String = "AUTO",
    val rawUri: String = "",
    val useRawUri: Boolean = false
)

data class EngineSettings(
    val autoPilot: Boolean = true,
    val requireYoutube6s: Boolean = false,
    val verifyUploadStream: Boolean = true,
    val selfHealingWatchdog: Boolean = true,
    val engineMode: String = "auto_hybrid",
    val fragmentEnabled: Boolean = true,
    val fragmentPackets: String = "tlshello",
    val fragmentLength: String = "5-16",
    val fragmentInterval: String = "2-3",
    val fingerprint: String = "chrome", // ALAN_PATCH_KIT_V281:valid_fp_engine
    val alpnOverride: String = "auto",
    val wsEarlyData: Int = 2048,
    val muxEnabled: Boolean = false,
    val muxConcurrency: Int = 8,
    val manualVectorId: String = "VEC-01",
    val forwardStrideBytes: Int = 400,
    val strideJitterBytes: Int = 32,
    val tunMtu: Int = 1280,
    val tunDns: String = "8.8.8.8", // ALAN_V290_P1:tun_dns
    val socksPort: Int = 10808,
    val httpPort: Int = 10809,
    val darkTheme: Boolean = true,
    val lastActiveTab: Int = 0,
    val subnetsRepoUrl: String = "https://raw.githubusercontent.com/DrAlanK/Alan-RIP-Dpi-Android/main/subnets.txt",
    val autoCleanIpForCf: Boolean = true,
    val preferredAutoCountry: String = "AUTO",
    val preferredAutoTransport: String = "ALL",
    val autoRenameOnScan: Boolean = false,
    val bridgePort: Int = 20809,
    val tunnelMode: String = "VPN",
    val activeDohUrl: String = "https://cloudflare-dns.com/dns-query",
    val autoConnectSource: String = "CLOUD_REPO",
    val applyDpiOnUserAuto: Boolean = true,
    val splitTunnelMode: String = "ALL",
    val splitTunnelPackagesCsv: String = "",
    val routingMode: String = "bypass_ir",
    val domainStrategy: String = "IPIfNonMatch",
    val blockAds: Boolean = true,
    val blockQuic: Boolean = true,
    val enableSniffing: Boolean = true,
    val remoteDns: String = "8.8.8.8", // ALAN_V290_P1:remote_dns_defaults
    val domesticDns: String = "178.22.122.100",
    val fallbackDns: String = "94.140.14.14",
    val dnsQueryStrategy: String = "UseIPv4",
    val disableDnsCache: Boolean = false,
    val customDirectDomains: String = "",
    val customProxyDomains: String = "",
    val customBlockedDomains: String = "",
    val deepLogEnabled: Boolean = false,
    val memoryAuditIntervalMin: Int = 20,
    val methodLocked: Boolean = false,
    val warmPoolMode: String = "AUTO",
    val finalmaskEnabled: Boolean = false,
    val finalmaskJson: String = """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"10-20","delay":"5-15"}}]}""",
    val proxyOnlyMode: Boolean = false,
    val xrayDnsChainMode: Boolean = false,
    val preferredAutoUserGroup: String = "ALL",
    val themePreset: String = "GOLD_OBSIDIAN",
    val customAccentHex: String = "",
    val glassStyleLevel: Int = 1,
    val themeToneIntensity: Float = 0.50f,
    val themeBorderIntensity: Float = 0.30f,
    val themeNeuDepth: Float = 0.80f,
    val themeGlassAmount: Float = 0.20f,
    val themeSyncConnectColor: Boolean = true
)

data class VectorSpec(
    val id: String,
    val name: String
)

data class ScanResultRow(
    val scanType: String,
    val itemId: String,
    val rank: Int = 0,
    val targetIndex: Int = -1,
    val boundVector: String = "",
    val title: String = "",
    val category: String = "",
    val endpoint: String = "",
    val tcpMs: Int = 0,
    val tunnelMs: Int = 0,
    val status: String = "UNTESTED",
    val score: Float = 0f,
    val detail: String = "",
    val countryCode: String = "UN",
    val flagEmoji: String = "",
    val uploadKbps: Float = 0f,
    val downloadKbps: Double = 0.0
)

data class ScanUiState(
    val isRunning: Boolean = false,
    val mode: String = "active_profile",
    val percent: Int = 0,
    val summary: String = "آماده شروع اسکن شبکه و متد"
)

data class SubscriptionItem(
    val id: String,
    val title: String,
    val url: String,
    val updatedAt: String = "",
    val urlNormalized: String = "",
    val userAgent: String = "",
    val autoUpdate: Boolean = true,
    val enabled: Boolean = true,
    val profileCount: Int = 0
)

data class SubUpsertResult(
    val addedCount: Int = 0,
    val updatedCount: Int = 0,
    val targetSubId: String = "",
    val summary: String = ""
)

data class CleanIpHit(
    val ip: String,
    val port: Int = 443,
    val latencyMs: Int = 0,
    val subnet: String = "",
    val colo: String = "CF",
    val jitterMs: Int = 0,
    val platform: String = "CF",
    val certMatched: Boolean = false,
    val wsSupported: Boolean = false,
    val downloadKbps: Double = 0.0,
    val uploadKbps: Double = 0.0,
    val stagePassed: Int = 1,
    val scanNote: String = "",
    val tcpMs: Int = 0,
    val tlsMs: Int = 0,
    val tlsVersion: String = "",
    val cipherSuite: String = "",
    val certSubject: String = "",
    val certIssuer: String = "",
    val certSans: String = "",
    val certExpiry: String = "",
    val httpStatus: Int = 0,
    val dlBytes: Long = 0L,
    val ulBytes: Long = 0L,
    val speedSource: String = "",
    val ignoredGuards: String = ""
)

data class ProCleanIpScanOptions(
    val platform: String = "CLOUDFLARE",
    val sourceMode: String = "github",
    val customTargets: String = "",
    val portsCsv: String = "443",
    val customSni: String = "",
    val maxResults: Int = 0, // 0 = unlimited (no 60-result cap!)
    val gentleMode: Boolean = false,
    val workers: Int = 18,
    val timeoutMs: Int = 1800,
    val probeCount: Int = 2,
    val delayMs: Int = 0,
    val stage1Mode: String = "TLS", // TCP | TLS | HTTP
    val requireCertMatch: Boolean = false,
    val requireColo: Boolean = false,
    val requireWs: Boolean = false,
    val fragmentEnabled: Boolean = false, // Optional feature (OFF by default)
    val finalmaskJson: String = "",
    val enableSpeedTest: Boolean = false,
    val speedTestProfileIndex: Int = -1,
    val maxDownloadKb: Int = 256,
    val maxUploadKb: Int = 64,
    val maxCandidates: Int = 320
)

data class ScannerPrefs(
    val selectedPlatform: String = "CLOUDFLARE",
    val sourceMode: String = "github",
    val customTargets: String = "104.16.0.0/20\n172.64.0.0/20\n188.114.96.0/22",
    val portsCsv: String = "443",
    val customSni: String = "",
    val maxResults: Int = 0,
    val maxCandidates: Int = 320,
    val gentleMode: Boolean = false,
    val workers: Int = 18,
    val timeoutMs: Int = 1800,
    val probeCount: Int = 2,
    val delayMs: Int = 0,
    val requireCertMatch: Boolean = false,
    val requireColo: Boolean = false,
    val requireWs: Boolean = false,
    val fragmentEnabled: Boolean = false,
    val finalmaskJson: String = """{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"10-20","delay":"5-15"}}]}""",
    val enableSpeedTest: Boolean = false,
    val speedTestProfileIdx: Int = -1,
    val maxDownloadKb: Int = 256,
    val maxUploadKb: Int = 64,
    val dohTestDomain: String = "github.com",
    val dnsChainAntiDpi: Boolean = false,
    val dnsVerifyCert: Boolean = true,
    val dnsPreferredPort: String = "AUTO",
    val dnsDirectVectorId: String = "VEC-26"
)

data class CleanIpScanState(
    val isRunning: Boolean = false,
    val sourceMode: String = "github",
    val port: Int = 443,
    val percent: Int = 0,
    val summary: String = "آماده اسکن جامع IP",
    val loadedSubnetsCount: Int = 22,
    val platform: String = "cloudflare",
    val portsCsv: String = "443",
    val customSni: String = "",
    val gentleMode: Boolean = false,
    val availableDatacenters: List<String> = listOf(
        "ALL", "CLOUDFLARE", "AKAMAI", "FASTLY_RAILWAY", "CLOUDFRONT",
        "GCORE", "ARVAN", "EDGIO", "BUNNY", "GOOGLE_GCP", "AZURE", "CUSTOM"
    )
)

data class RepoLocationOption(
    val countryCode: String,
    val countryNameFa: String,
    val countryNameEn: String = "",
    val flagEmoji: String = "🌐",
    val flagStripeColors: List<Long> = listOf(0xFF3B82F6, 0xFF60A5FA, 0xFF3B82F6),
    val serverCount: Int = 0,
    val avgPingMs: Int = -1
)

data class RepoScanReportSummary(
    val updatedAtLabel: String = "—",
    val totalScanned: Int = 0,
    val totalVerified: Int = 0,
    val activeLocationsCount: Int = 0,
    val sourceLabel: String = "GitHub Auto-Repo"
)

data class DohServerUiItem(
    val id: String,
    val name: String,
    val url: String,
    val category: String = "Global",
    val latencyMs: Int = -1,
    val resolvedIp: String = "",
    val isHealthy: Boolean = false,
    val isSelected: Boolean = false,
    val statusDetail: String = ""
)

data class DohScanUiState(
    val isRunning: Boolean = false,
    val percent: Int = 0,
    val testedCount: Int = 0,
    val totalCount: Int = 0,
    val activeDohUrl: String = "https://cloudflare-dns.com/dns-query",
    val activeDohName: String = "Cloudflare DoH",
    val summary: String = "آماده اسکن سرورهای DoH (DNSveil)"
)

data class InstalledAppUiItem(
    val packageName: String,
    val appName: String,
    val isSystemApp: Boolean = false,
    val isSelected: Boolean = false
)

data class CloudRepoSpeedRow(
    val id: String,
    val name: String,
    val rawUri: String,
    val protocol: String,
    val transport: String,
    val security: String,
    val countryCode: String,
    val countryNameFa: String,
    val hostPort: String,
    val pingMs: Int = 0,
    val downloadKbps: Double = 0.0,
    val uploadKbps: Double = 0.0,
    val boundVector: String = "VEC-27"
)

data class CloudRepoSpeedUiState(
    val isRunning: Boolean = false,
    val percent: Int = 0,
    val summary: String = "برای تست سرعت واقعی سرورهای مخزن گیت‌هاب کلیک کنید"
)

interface AlanEngineController {
    val telemetry: StateFlow<TelemetrySnapshot>
    val taskProgress: StateFlow<TaskProgressState>
    val profiles: StateFlow<List<ProfileItem>>
    val settings: StateFlow<EngineSettings>
    val scanRows: StateFlow<List<ScanResultRow>>
    val scanState: StateFlow<ScanUiState>
    val subscriptions: StateFlow<List<SubscriptionItem>>
    val logs: StateFlow<List<String>>

    val connectionStages: StateFlow<List<ConnectionStageStep>>
        get() = MutableStateFlow(emptyList())

    val liveVectorProbes: StateFlow<List<LiveVectorProbeItem>>
        get() = MutableStateFlow(emptyList())

    fun toggleConnection()
    fun reconnectActiveTunnel() {}
    fun huntBestAndConnect()
    fun startScanner(
        mode: String,
        targetIndex: Int = -1,
        autoConnect: Boolean = false,
        pruneDead: Boolean = false
    )
    fun stopScanner()
    fun applyScannedVector(
        vectorId: String,
        targetIndex: Int = -1,
        endpoint: String = "",
        autoConnect: Boolean = false
    )
    fun applyVectorToAllConfigs(vectorId: String, endpoint: String = "")
    fun connectScannedProfile(
        targetIndex: Int,
        boundVector: String = "",
        endpoint: String = ""
    )

    fun selectConfig(index: Int)
    fun importConfigs(rawText: String)
    fun importFromClipboard() {
        importConfigs("")
    }
    fun quickPingConfigs()
    fun sortConfigs(by: String)
    fun deduplicateConfigs()
    fun removeDeadConfigs()
    fun exportConfigs(mode: String = "verified", injectEarlyData: Int = 2048): String
    fun clearAllConfigs()
    fun deleteConfig(index: Int)
    fun getConfigEditable(index: Int): EditableConfigFields
    fun saveConfigEditable(index: Int, fields: EditableConfigFields)

    fun addSubscription(url: String, title: String)
    fun refreshSubscriptions()
    fun refreshSingleSubscription(groupTitle: String) { refreshSubscriptions() }
    fun deleteSubscription(index: Int)
    fun upsertSubscriptionsBatch(
        rawUrls: String,
        title: String = "",
        userAgent: String = ""
    ): SubUpsertResult = SubUpsertResult()
    fun updateSubscriptionItem(
        subId: String,
        title: String,
        url: String,
        userAgent: String = "",
        autoUpdate: Boolean = true,
        enabled: Boolean = true
    ): SubUpsertResult = SubUpsertResult()
    fun refreshSubscriptionById(subId: String) { refreshSubscriptions() }
    fun deleteSubscriptionById(subId: String) {}

    fun updateSettings(newSettings: EngineSettings)
    fun updateSettings(patch: Map<String, Any>)
    fun getVectors(): List<VectorSpec>

    val isFindingBestMethod: StateFlow<Boolean>
        get() = MutableStateFlow(false)

    val autoMethodStatus: StateFlow<String>
        get() = MutableStateFlow("")

    fun autoDetectBestMethod() {}

    val cleanIpHits: StateFlow<List<CleanIpHit>>
        get() = MutableStateFlow(emptyList())

    val cleanIpState: StateFlow<CleanIpScanState>
        get() = MutableStateFlow(CleanIpScanState())

    val cleanIpLogs: StateFlow<List<String>>
        get() = MutableStateFlow(emptyList())

    val scannerPrefs: StateFlow<ScannerPrefs>
        get() = MutableStateFlow(ScannerPrefs())

    fun saveScannerPrefs(prefs: ScannerPrefs) {}

    fun activateAutoModeAndConnect(connectImmediately: Boolean = true) {}

    fun startMultiTargetMethodScan(
        scopeMode: String,
        selectedIndices: List<Int>,
        autoConnect: Boolean,
        useCleanIp: Boolean = false,
        selectedVectorIds: List<String> = emptyList()
    ) {}

    fun startUniversalIpScan(
        platform: String,
        sourceMode: String,
        customTargets: String,
        portsCsv: String,
        customSni: String,
        maxResults: Int = 25,
        gentleMode: Boolean = false,
        workers: Int = 20,
        timeoutMs: Int = 1800,
        probeCount: Int = 2,
        delayMs: Int = 0
    ) {
        val firstPort = portsCsv.split(",", " ", ";").mapNotNull { it.trim().toIntOrNull() }.firstOrNull() ?: 443
        startCleanIpScan(sourceMode, customTargets, firstPort, maxResults)
    }

    fun startCleanIpScan(
        sourceMode: String = "github",
        customRanges: String = "",
        port: Int = 443,
        maxResults: Int = 20
    ) {}

    fun startProCleanIpScan(options: ProCleanIpScanOptions) {
        startUniversalIpScan(
            platform = options.platform,
            sourceMode = options.sourceMode,
            customTargets = options.customTargets,
            portsCsv = options.portsCsv,
            customSni = options.customSni,
            maxResults = if (options.maxResults <= 0) 200 else options.maxResults,
            gentleMode = options.gentleMode,
            workers = options.workers,
            timeoutMs = options.timeoutMs,
            probeCount = options.probeCount,
            delayMs = options.delayMs
        )
    }
    fun stopCleanIpScan() {}

    fun refreshSubnetsFromGithub() {}

    fun applyCleanIpsToTargets(
        ips: List<String>,
        targetMode: String,
        selectedIndices: List<Int>,
        cloneMode: Boolean,
        clonesPerConfig: Int = 3
    ) {}

    fun quickCloneConfigWithCleanIps(profileIndex: Int, cloneCount: Int = 5) {}

    fun clearLogs()

    val availableRepoLocations: StateFlow<List<RepoLocationOption>>
        get() = MutableStateFlow(emptyList())

    val repoScanReport: StateFlow<RepoScanReportSummary>
        get() = MutableStateFlow(RepoScanReportSummary())

    fun selectAutoRepoCountry(countryCode: String, reconnectIfActive: Boolean = false) {}

    fun refreshAutoRepoCatalog() {}

    fun realTunnelPingConfigs(selectedIndices: List<Int> = emptyList(), autoRenameWithLocation: Boolean = true) {}

    fun pingSingleConfig(index: Int, realTunnelPing: Boolean = true) {}

    fun autoRenameConfigsWithLocation(onlySelectedIndices: List<Int> = emptyList()) {}

    fun deleteSelectedConfigs(indices: List<Int>) {}

    fun importQrPayload(rawQrText: String): Int = 0

    fun shareOrExportSelectedConfigs(indices: List<Int>, asBase64Sub: Boolean = false): String = ""

    val dohServers: StateFlow<List<DohServerUiItem>>
        get() = MutableStateFlow(emptyList())

    val dohScanState: StateFlow<DohScanUiState>
        get() = MutableStateFlow(DohScanUiState())

    fun startDohScan(testDomain: String = "github.com") {}

    fun stopDohScan() {}

    fun selectActiveDoh(url: String, connectDohVeilNow: Boolean = false) {}

    fun addCustomDohList(rawUrls: String) {}
    fun addCustomDohListWithScheme(rawUrls: String, defaultScheme: String) { addCustomDohList(rawUrls) }

    fun setTunnelOperationMode(mode: String) {}

    fun sendAllConfigsToDpiLab(autoConnectBest: Boolean = true, useCleanIp: Boolean = true) {}

    val installedApps: StateFlow<List<InstalledAppUiItem>>
        get() = MutableStateFlow(emptyList())

    fun loadInstalledAppsList(includeSystem: Boolean = false) {}

    fun updateSplitTunnelConfig(mode: String, packages: Set<String>) {}

    fun connectBestUserConfig(applyDpiMethods: Boolean = true, groupFilter: String = "ALL") {}

    val hardwareHealth: StateFlow<HardwareHealthSnapshot>
        get() = MutableStateFlow(HardwareHealthSnapshot())

    fun refreshHardwareHealth() {}
    fun runMemoryAuditNow() {}
    fun resetHardwarePeaks() {}
    fun exportAllLogsText(): String = logs.value.joinToString("\n")
    fun importBypassListFromText(targetType: String, rawText: String, replaceExisting: Boolean = false): Int = 0

    val appUpdateInfo: StateFlow<AppUpdateInfo>
        get() = MutableStateFlow(AppUpdateInfo())

    fun dismissUpdatePopup() {}
    fun pingActiveTarget() {}
    fun clearDnsCache(): Int = 0

    val cloudRepoSpeedRows: StateFlow<List<CloudRepoSpeedRow>>
        get() = MutableStateFlow(emptyList())
    val cloudRepoSpeedState: StateFlow<CloudRepoSpeedUiState>
        get() = MutableStateFlow(CloudRepoSpeedUiState())

    fun startCloudRepoSpeedTest(countryFilter: String = "ALL", transportFilter: String = "ALL") {}
    fun stopCloudRepoSpeedTest() {}
    fun connectCloudRepoSpeedRow(row: CloudRepoSpeedRow) {}
    fun exportFullBackupJson(): String = ""
    fun importFullBackupJson(rawJson: String): Pair<Boolean, String> = false to "پشتیبانی نشده"
    fun setAppForeground(inForeground: Boolean) {}
}

class DemoAlanEngineController : AlanEngineController {
    private val deSpec = CountryPaletteRegistry.resolveByCode("DE")
    private val _settings = MutableStateFlow(EngineSettings())
    override val settings: StateFlow<EngineSettings> = _settings.asStateFlow()

    private val _profiles = MutableStateFlow(
        listOf(
            ProfileItem(
                uid = "demo-de-1",
                name = "DE Frankfurt Core",
                protocol = "VLESS",
                host = "89.167.37.58",
                originalHost = "89.167.37.58",
                port = 443,
                sni = "srv-f1.example.com",
                status = "VERIFIED",
                pingMs = 185,
                cachedVectorId = "VEC-01",
                isSelected = true,
                countryCode = deSpec.code,
                countryName = deSpec.nameFa,
                flagEmoji = deSpec.flagEmoji,
                flagStripeColors = deSpec.stripeColors,
                accentPrimaryColor = deSpec.accentPrimary,
                accentSecondaryColor = deSpec.accentSecondary
            )
        )
    )
    override val profiles: StateFlow<List<ProfileItem>> = _profiles.asStateFlow()

    private val _telemetry = MutableStateFlow(
        TelemetrySnapshot(
            selectedIndex = 0,
            activeProfileUid = "demo-de-1",
            activeProfileName = "DE Frankfurt Core",
            activeProtocol = "VLESS",
            layerHost = "srv-f1.example.com",
            countryCode = deSpec.code,
            countryName = deSpec.nameFa,
            flagEmoji = deSpec.flagEmoji,
            flagStripeColors = deSpec.stripeColors,
            accentPrimaryColor = deSpec.accentPrimary,
            accentSecondaryColor = deSpec.accentSecondary,
            rxHistory = listOf(2f, 6f, 14f, 9f, 22f, 18f, 30f),
            txHistory = listOf(1f, 3f, 5f, 4f, 8f, 6f, 11f),
            pingHistory = listOf(190f, 186f, 184f, 188f, 185f)
        )
    )
    override val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()
    override val taskProgress: StateFlow<TaskProgressState> = MutableStateFlow(TaskProgressState())
    override val scanRows: StateFlow<List<ScanResultRow>> = MutableStateFlow(emptyList())
    override val scanState: StateFlow<ScanUiState> = MutableStateFlow(ScanUiState())
    override val subscriptions: StateFlow<List<SubscriptionItem>> = MutableStateFlow(emptyList())
    override val logs: StateFlow<List<String>> = MutableStateFlow(listOf("[00:00:00] Alan-RIP-Dpi Ready"))
    override val connectionStages: StateFlow<List<ConnectionStageStep>> = MutableStateFlow(emptyList())
    override val liveVectorProbes: StateFlow<List<LiveVectorProbeItem>> = MutableStateFlow(emptyList())

    override fun toggleConnection() {}
    override fun huntBestAndConnect() {}
    override fun startScanner(mode: String, targetIndex: Int, autoConnect: Boolean, pruneDead: Boolean) {}
    override fun stopScanner() {}
    override fun applyScannedVector(vectorId: String, targetIndex: Int, endpoint: String, autoConnect: Boolean) {}
    override fun applyVectorToAllConfigs(vectorId: String, endpoint: String) {}
    override fun connectScannedProfile(targetIndex: Int, boundVector: String, endpoint: String) {}
    override fun selectConfig(index: Int) {}
    override fun importConfigs(rawText: String) {}
    override fun quickPingConfigs() {}
    override fun sortConfigs(by: String) {}
    override fun deduplicateConfigs() {}
    override fun removeDeadConfigs() {}
    override fun exportConfigs(mode: String, injectEarlyData: Int): String = ""
    override fun clearAllConfigs() {}
    override fun deleteConfig(index: Int) {}
    override fun getConfigEditable(index: Int): EditableConfigFields = EditableConfigFields()
    override fun saveConfigEditable(index: Int, fields: EditableConfigFields) {}
    override fun addSubscription(url: String, title: String) {}
    override fun refreshSubscriptions() {}
    override fun deleteSubscription(index: Int) {}
    override fun updateSettings(newSettings: EngineSettings) {
        _settings.value = newSettings
    }
    override fun updateSettings(patch: Map<String, Any>) {}
    override fun getVectors(): List<VectorSpec> =
        VectorCatalog.VECTOR_REGISTRY.map { VectorSpec(it.vectorId, "${it.vectorId} — ${it.codeName}") }
    override fun clearLogs() {}
}
