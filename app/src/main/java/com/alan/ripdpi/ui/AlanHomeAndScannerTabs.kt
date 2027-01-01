package com.alan.ripdpi.ui

import com.alan.ripdpi.core.AlanDohEngine
import com.alan.ripdpi.core.FullIpDetails // ALAN_V300:ui_imports
import com.alan.ripdpi.core.TunnelStreamVerifier
import com.alan.ripdpi.model.CountryPaletteRegistry
import androidx.compose.foundation.Canvas
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.NetworkPing
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.util.Locale


private fun sanitizePersianStatusLine(raw: String, progress: Int): String {
    val clean = raw.trim()
    if (clean.isEmpty() || clean.contains("[") || clean.contains("]") || clean.contains("VEC-", true) || clean.contains("://") || clean.contains(".pages.") || clean.contains(".workers.")) {
        return when {
            progress < 25 -> "در حال آماده‌سازی هسته و بررسی شبکه..."
            progress < 55 -> "در حال تست موازی ۶ مسیره و یافتن بهترین متد..."
            progress < 85 -> "در حال مذاکره TLS و تایید سلامت تونل..."
            else -> "در حال برقراری و قفل نهایی تونل امن..."
        }
    }
    return clean
}

private fun sanitizeCleanServerTitle(rawName: String, fallbackProto: String): String {
    val clean = rawName.trim()
    return if (clean.isNotBlank()) clean else fallbackProto
}

@Composable
fun HomeTabScreen(
    telemetry: TelemetrySnapshot,
    connectionStages: List<ConnectionStageStep>,
    liveVectorProbes: List<LiveVectorProbeItem>,
    profiles: List<ProfileItem>,
    settings: EngineSettings,
    availableRepoLocations: List<RepoLocationOption> = emptyList(),
    repoScanReport: RepoScanReportSummary = RepoScanReportSummary(),
    subscriptions: List<SubscriptionItem> = emptyList(),
    dohServers: List<DohServerUiItem> = emptyList(),
    dohScanState: DohScanUiState = DohScanUiState(),
    onToggleConnection: () -> Unit,
    onActivateAutoMode: (connectNow: Boolean) -> Unit,
    onConnectBestUserConfig: (applyDpiMethods: Boolean) -> Unit = {},
    onToggleApplyDpiOnUserAuto: (Boolean) -> Unit = {},
    onSelectAutoRepoCountry: (countryCode: String, reconnectIfActive: Boolean) -> Unit = { _, _ -> },
    onRefreshAutoRepoCatalog: () -> Unit = {},
    onImportFromClipboard: () -> Unit,
    onSelectProfile: (Int) -> Unit,
    onSetTunnelMode: (String) -> Unit = {},
    onOpenSplitTunnelDialog: () -> Unit = {},
    onOpenDohScanner: () -> Unit = {},
    onReconnect: () -> Unit = onToggleConnection,
    onPingActiveTarget: () -> Unit = {},
    cloudRepoSpeedRows: List<CloudRepoSpeedRow> = emptyList(),
    cloudRepoSpeedState: CloudRepoSpeedUiState = CloudRepoSpeedUiState(),
    onSelectAutoTransport: (String) -> Unit = {},
    onStartCloudRepoSpeedTest: (countryFilter: String, transportFilter: String) -> Unit = { _, _ -> },
    onStopCloudRepoSpeedTest: () -> Unit = {},
    onConnectCloudRepoSpeedRow: (CloudRepoSpeedRow) -> Unit = {},
    scannerPrefs: ScannerPrefs = ScannerPrefs(),
    onToggleDnsChainAntiDpi: (Boolean) -> Unit = {},
    onToggleXrayDnsChainMode: (Boolean) -> Unit = {},
    onConnectBestUserConfigInGroup: (applyDpi: Boolean, groupName: String) -> Unit = { d, _ -> onConnectBestUserConfig(d) },
    onSelectDirectDnsVector: (String) -> Unit = {},
    onSetPreferredAutoUserGroup: (String) -> Unit = {}
) {
    val p = LocalAlanPalette.current
    var showAutoLocationSheet by remember { mutableStateOf(false) }
    var showManualServerPicker by remember { mutableStateOf(false) }
    var showLiveRouteModal by remember { mutableStateOf(false) }
    var showDirectDnsMethodSheet by remember { mutableStateOf(false) }
    var showHomeSubAutoPicker by remember { mutableStateOf(false) }
    var showSelectedSubDetailsSheet by remember { mutableStateOf(false) } // ALAN_V300:home_dialogs_state
    var showFullIpDetailsDialog by remember { mutableStateOf(false) }

    val isPureAutoMode = settings.autoPilot || telemetry.activeProfileUid == "__SMART_AUTO__"
    val preferredAutoCode = settings.preferredAutoCountry.uppercase(Locale.US)

    val selectedAutoLocation = remember(availableRepoLocations, preferredAutoCode) {
        availableRepoLocations.firstOrNull {
            it.countryCode.equals(preferredAutoCode, ignoreCase = true)
        } ?: availableRepoLocations.firstOrNull() ?: RepoLocationOption(
            countryCode = "AUTO",
            countryNameFa = "خودکار (سریع‌ترین)",
            flagEmoji = "",
            serverCount = profiles.size.coerceAtLeast(12),
            avgPingMs = 140
        )
    }

    val activeIdx = remember(profiles, telemetry.selectedIndex, isPureAutoMode) {
        if (isPureAutoMode) {
            -1
        } else {
            val byFlag = profiles.indexOfFirst { it.isSelected }
            when {
                byFlag >= 0 -> byFlag
                telemetry.selectedIndex in profiles.indices -> telemetry.selectedIndex
                else -> -1
            }
        }
    }
    val activeProfile = if (isPureAutoMode) null else profiles.getOrNull(activeIdx)
    val isErrorPhase = telemetry.uiPhase.equals("ERROR", ignoreCase = true)
    val isDisconnectingPhase = telemetry.uiPhase.equals("DISCONNECTING", ignoreCase = true)

    val cleanStatusHeadline = when {
        isDisconnectingPhase -> "در حال قطع اتصال..."
        telemetry.isConnected && isPureAutoMode -> "متصل از طریق شبکه ابری هوشمند"
        telemetry.isConnected && (settings.proxyOnlyMode || settings.tunnelMode.equals("PROXY", true)) -> "پروکسی محلی فعال: SOCKS5 :${settings.socksPort} • HTTP :${settings.httpPort}"
        telemetry.isConnected -> "تونل امن روی پروفایل شخصی برقرار است"
        telemetry.isConnecting -> sanitizePersianStatusLine(telemetry.statusDetail, telemetry.progressPercent)
        isErrorPhase -> "ارتباط برقرار نشد؛ متد یا سرور دیگری را امتحان کنید"
        isPureAutoMode -> "آماده اتصال هوشمند"
        else -> "آماده برقراری ارتباط"
    }

    val locationTitleText = when {
        !isPureAutoMode && activeProfile != null -> activeProfile.countryName.ifBlank { "سرور انتخابی" }
        selectedAutoLocation.countryCode == "AUTO" -> "خودکار (سریع‌ترین)"
        else -> selectedAutoLocation.countryNameFa
    }
    val locationSubText = when {
        telemetry.isConnected && telemetry.egressIp.isNotBlank() && telemetry.egressIp != "—" -> telemetry.egressIp
        !isPureAutoMode && activeProfile != null -> "${activeProfile.host}:${activeProfile.port}"
        else -> "${selectedAutoLocation.serverCount} سرور مخزن"
    }

    val isEnterpriseActive = activeProfile != null && activeProfile.protocol.lowercase(Locale.US) in setOf("anyconnect", "openconnect", "ikev2", "l2tp")
    val activeVecLabel = if (isEnterpriseActive || !settings.applyDpiOnUserAuto) {
        "RAW"
    } else if (telemetry.isConnected) {
        telemetry.activeVectorId
    } else if (!settings.applyDpiOnUserAuto && !isPureAutoMode) {
        "VEC-00"
    } else {
        settings.manualVectorId
    }

    val connectionTitleText = when {
        isPureAutoMode -> "Smart Cloud Repo"
        activeProfile != null -> sanitizeCleanServerTitle(activeProfile.name, activeProfile.protocol)
        else -> "Personal Repo (${profiles.size})"
    }

    val activeDohLabel = remember(dohScanState.activeDohName, settings.activeDohUrl) {
        dohScanState.activeDohName.ifBlank { "Cloudflare DoH" }
    }

    val splitTunnelBadge = remember(settings.splitTunnelMode, settings.splitTunnelPackagesCsv) {
        val cnt = settings.splitTunnelPackagesCsv.split(",").count { it.isNotBlank() }
        when (settings.splitTunnelMode.uppercase(Locale.US)) {
            "INCLUDE" -> if (cnt > 0) "فقط $cnt برنامه" else "تفکیک برنامه‌ها"
            "EXCLUDE" -> if (cnt > 0) "استثنا: $cnt برنامه" else "تفکیک برنامه‌ها"
            else -> "همه برنامه‌ها"
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        val compact = maxHeight < 650.dp
        val orbAreaHeight = if (compact) 196.dp else 232.dp

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            // 1. Top Hero: Wide Bubble Field + Seamless One-Piece Morphing Orb
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                CenterPowerOrbButton(
                    isConnected = telemetry.isConnected,
                    isConnecting = telemetry.isConnecting,
                    uiPhase = telemetry.uiPhase,
                    progressPercent = telemetry.progressPercent,
                    accentColorLong = telemetry.accentPrimaryColor,
                    onClick = onToggleConnection,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(orbAreaHeight)
                )

                Text(
                    text = cleanStatusHeadline,
                    color = when {
                        telemetry.isConnected -> p.emerald
                        telemetry.isConnecting -> p.accentGold
                        isErrorPhase -> p.danger
                        else -> p.textSecondary
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.clickable {
                        if (telemetry.isConnecting || telemetry.isConnected) {
                            showLiveRouteModal = true
                        }
                    }
                )
            }

            // 2. Telemetry & Quick User Auto-Connect Pod (Liquid Glass shell + Neumorphic inset meters)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alanLiquidGlass(cornerRadius = 22.dp)
                    .padding(horizontal = 13.dp, vertical = if (compact) 9.dp else 11.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(34.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable {
                                    if (isPureAutoMode) onActivateAutoMode(true) else onReconnect()
                                }
                                .padding(horizontal = 11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "اتصال مجدد",
                                    tint = if (telemetry.isConnected) p.emerald else p.accentGold,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text("اتصال مجدد", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(34.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable {
                                    onConnectBestUserConfig(settings.applyDpiOnUserAuto)
                                }
                                .padding(horizontal = 10.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Outlined.Bolt, null, tint = p.accentGold, modifier = Modifier.size(14.dp))
                                Text(
                                    text = "بهترینِ کانفیگ من",
                                    color = p.accentGold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .height(34.dp)
                            .alanInteractiveLiquidGlass(
                                highlighted = telemetry.pingMs > 0,
                                cornerRadius = 11.dp,
                                accentBorderColor = if (telemetry.pingMs in 1..300) p.emerald else p.accentGold,
                                onClick = { onPingActiveTarget() }
                            )
                            .padding(horizontal = 9.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NetworkPing,
                            contentDescription = "تست پینگ",
                            tint = if (telemetry.pingMs in 1..300) p.emerald else p.accentGold,
                            modifier = Modifier.size(14.dp)
                        )
                        LtrContent {
                            Text(
                                text = if (telemetry.pingMs > 0) "${telemetry.pingMs}ms" else "پینگ",
                                color = if (telemetry.pingMs in 1..300) p.emerald else p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 10.5.sp
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .weight(1f)
                            .alanNeuInset(cornerRadius = 12.dp)
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.ArrowDownward, null, tint = p.emerald, modifier = Modifier.size(13.dp))
                            Text("دریافت", color = p.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        LtrContent {
                            Text(
                                text = if (telemetry.isConnected) telemetry.rxRateLabel else "0 B/s",
                                color = p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.5.sp
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .weight(1f)
                            .alanNeuInset(cornerRadius = 12.dp)
                            .padding(horizontal = 11.dp, vertical = 7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Outlined.ArrowUpward, null, tint = p.accentGold, modifier = Modifier.size(13.dp))
                            Text("ارسال", color = p.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                        LtrContent {
                            Text(
                                text = if (telemetry.isConnected) telemetry.txRateLabel else "0 B/s",
                                color = p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }
            }

            // 3. Borderless Mode Switcher
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alanNeuInset(cornerRadius = 16.dp)
                    .padding(5.dp)
            ) {
                val curMode = if (settings.tunnelMode.equals("DOH_VEIL", ignoreCase = true)) "DOH_VEIL" else "VPN"
                listOf(
                    "VPN" to if (settings.proxyOnlyMode) "وی‌پی‌ان • Proxy" else "وی‌پی‌ان (VPN)",
                    "DOH_VEIL" to if (settings.proxyOnlyMode) "تونل DNS • Proxy" else "تونل DNS دایرکت"
                ).forEach { (modeKey, modeTitle) ->
                    val selected = curMode == modeKey
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .then(
                                if (selected) {
                                    Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 12.dp)
                                } else {
                                    Modifier.clip(RoundedCornerShape(12.dp))
                                }
                            )
                            .clickable { onSetTunnelMode(modeKey) }
                    ) {
                        Text(
                            text = modeTitle,
                            color = when {
                                selected && modeKey == "VPN" -> p.emerald
                                selected -> p.accentGold
                                else -> p.textSecondary
                            },
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            // 4. Adaptive Bento Deck (VPN Mode vs Direct DNS Tunnel Mode)
            val isDirectDnsMode = settings.tunnelMode.equals("DOH_VEIL", ignoreCase = true)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isDirectDnsMode) {
                    // DIRECT DNS TUNNEL MODE: Server Location card removed; replaced by Active DNS Server + Direct Anti-DPI Method
                    val activeDnsUrl = settings.activeDohUrl.ifBlank { dohScanState.activeDohUrl }
                    val activeDnsProto = AlanDohEngine.detectProtocolTag(activeDnsUrl)
                    val activeDirectVec = scannerPrefs.dnsDirectVectorId.trim().ifBlank { "VEC-26" }
                    val directMethodLabel = when {
                        !scannerPrefs.dnsChainAntiDpi -> "فقط تونل DNS (خالص)"
                        settings.finalmaskEnabled -> "FinalMask JSON"
                        else -> "$activeDirectVec (ضد-DPI)"
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .alanGlassCard(cornerRadius = 20.dp)
                                .clickable { onOpenDohScanner() }
                                .padding(horizontal = 13.dp, vertical = if (compact) 9.dp else 11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("سرور DNS دایرکت", color = p.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(24.dp)
                                        .alanNeuInset(cornerRadius = 7.dp, accented = true)
                                        .padding(horizontal = 6.dp)
                                ) {
                                    LtrContent {
                                        Text(activeDnsProto, color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 9.sp)
                                    }
                                }
                            }
                            Text(
                                text = dohScanState.activeDohName.ifBlank { activeDohLabel },
                                color = p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.2.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            LtrContent {
                                Text(
                                    text = activeDnsUrl,
                                    color = p.textSecondary,
                                    fontSize = 9.2.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .weight(1f)
                                .alanGlassCard(cornerRadius = 20.dp)
                                .clickable { showDirectDnsMethodSheet = true }
                                .padding(horizontal = 13.dp, vertical = if (compact) 9.dp else 11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("متد دایرکت", color = p.textMuted, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(24.dp)
                                        .alanNeuInset(cornerRadius = 7.dp, accented = scannerPrefs.dnsChainAntiDpi)
                                        .clickable { onToggleDnsChainAntiDpi(!scannerPrefs.dnsChainAntiDpi) }
                                        .padding(horizontal = 6.dp)
                                ) {
                                    Text(
                                        text = if (scannerPrefs.dnsChainAntiDpi) "ضد DPI فعال" else "فقط DNS",
                                        color = if (scannerPrefs.dnsChainAntiDpi) p.accentGold else p.textSecondary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 8.5.sp
                                    )
                                }
                            }
                            Text(
                                text = directMethodLabel,
                                color = p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (scannerPrefs.dnsChainAntiDpi) "تغییر متد دایرکت • بلاک QUIC" else "لمس برای انتخاب متد دایرکت",
                                color = if (scannerPrefs.dnsChainAntiDpi) p.emerald else p.textSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 9.2.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    // ALAN_V300:sub_and_flag_bento
                    val selectedUserSubKey = settings.preferredAutoUserGroup.trim().ifBlank { "ALL" }
                    val subScopedProfiles = remember(profiles, selectedUserSubKey) {
                        profiles.mapIndexedNotNull { idx, pr ->
                            val normGrp = pr.groupName.trim().let {
                                if (it.isEmpty() || it.equals("Manual", true) || it.equals("Default", true)) "دستی" else it
                            }
                            if (selectedUserSubKey.equals("ALL", true) || normGrp.equals(selectedUserSubKey, true)) {
                                idx to pr
                            } else null
                        }
                    }
                    val subDisplayProfile = remember(activeProfile, subScopedProfiles, isPureAutoMode) {
                        when {
                            isPureAutoMode -> null
                            activeProfile != null && subScopedProfiles.any { it.second.uid == activeProfile.uid } -> activeProfile
                            else -> subScopedProfiles.minByOrNull { if (it.second.pingMs > 0) it.second.pingMs else Int.MAX_VALUE }?.second
                        }
                    }
                    val resolvedFlagSpec = remember(telemetry.countryCode, subDisplayProfile?.countryCode, selectedAutoLocation.countryCode) {
                        val code = when {
                            telemetry.isConnected && telemetry.countryCode.isNotBlank() && telemetry.countryCode != "UN" -> telemetry.countryCode
                            !isPureAutoMode && subDisplayProfile != null && subDisplayProfile.countryCode != "UN" -> subDisplayProfile.countryCode
                            else -> selectedAutoLocation.countryCode
                        }
                        CountryPaletteRegistry.resolveByCode(code)
                    }
                    val liveFlagStripes = remember(telemetry.isConnected, telemetry.flagStripeColors, resolvedFlagSpec) {
                        if (telemetry.isConnected && telemetry.flagStripeColors.isNotEmpty()) telemetry.flagStripeColors
                        else resolvedFlagSpec.stripeColors
                    }
                    val rightBoxTitle = when {
                        telemetry.isConnected -> "${telemetry.flagEmoji.ifBlank { resolvedFlagSpec.flagEmoji }} ${telemetry.countryName.ifBlank { resolvedFlagSpec.nameFa }}"
                        isPureAutoMode -> selectedAutoLocation.countryNameFa
                        subDisplayProfile != null -> "${subDisplayProfile.flagEmoji} ${subDisplayProfile.countryName.ifBlank { subDisplayProfile.name }}"
                        else -> "سروری یافت نشد"
                    }
                    val rightBoxProtoLine = when {
                        telemetry.isConnected -> {
                            val protoStr = telemetry.activeProtocol.ifBlank { subDisplayProfile?.protocol ?: "VLESS" }.uppercase(Locale.US)
                            val ipPart = if (telemetry.egressIp.isNotBlank() && telemetry.egressIp != "—") " • ${telemetry.egressIp}" else ""
                            "$protoStr • $activeVecLabel$ipPart"
                        }
                        isPureAutoMode -> "${settings.preferredAutoTransport.ifBlank { "ALL" }} • ${selectedAutoLocation.serverCount} سرور عمومی"
                        subDisplayProfile != null -> {
                            val vecTag = subDisplayProfile.cachedVectorId.ifBlank { activeVecLabel }
                            "${subDisplayProfile.protocol.uppercase(Locale.US)} • $vecTag • ${subDisplayProfile.host}"
                        }
                        else -> "برای انتخاب کانفیگ لمس کنید"
                    }
                    val leftSubTitle = when {
                        isPureAutoMode -> "مخزن عمومی (ابری)"
                        selectedUserSubKey.equals("ALL", true) -> "همه اشتراک‌ها"
                        else -> selectedUserSubKey
                    }
                    val leftSubSubtitle = when {
                        isPureAutoMode -> "${selectedAutoLocation.serverCount} سرور • $activeVecLabel"
                        else -> "${subScopedProfiles.size} کانفیگ • ${subDisplayProfile?.name?.take(15) ?: "آماده"}"
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // RIGHT CARD (in RTL): Sub-Aware Location, Protocol & Half-Vivid/Half-Shadow Flag + Full IP Info Button
                        Box(
                            modifier = Modifier
                                .weight(1.06f)
                                .clip(RoundedCornerShape(20.dp))
                                .alanGlassCard(
                                    highlighted = telemetry.isConnected,
                                    cornerRadius = 20.dp,
                                    accentBorderColor = if (telemetry.isConnected) p.emerald else p.accentGold
                                )
                                .clickable {
                                    if (isPureAutoMode) showAutoLocationSheet = true
                                    else showSelectedSubDetailsSheet = true
                                }
                        ) {
                            // Half-vivid / half-shadow exit-country flag layer when connected
                            if (telemetry.isConnected) {
                                Canvas(modifier = Modifier.matchParentSize()) {
                                    val stripes = if (liveFlagStripes.isNotEmpty()) liveFlagStripes else listOf(0xFF10B981L, 0xFF3B82F6L, 0xFF1E3A8AL)
                                    val stripeH = size.height / stripes.size.toFloat()
                                    stripes.forEachIndexed { idx, argb ->
                                        drawRect(
                                            color = Color(argb).copy(alpha = 0.46f),
                                            topLeft = Offset(0f, idx * stripeH),
                                            size = Size(size.width, stripeH + 1f)
                                        )
                                    }
                                    // Vivid flag on left half -> smooth shaded surface scrim on right half (RTL text side)
                                    drawRect(
                                        brush = Brush.horizontalGradient(
                                            0.00f to Color.Transparent,
                                            0.38f to p.surfaceBg.copy(alpha = 0.22f),
                                            0.62f to p.surfaceBg.copy(alpha = 0.78f),
                                            1.00f to p.surfaceBg.copy(alpha = 0.94f)
                                        )
                                    )
                                }
                            }

                            Column(
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = if (compact) 9.dp else 11.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (isPureAutoMode) "موقعیت و پروتکل" else "سرورِ ساب انتخابی",
                                        color = p.textMuted,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .height(24.dp)
                                            .alanNeuInset(cornerRadius = 8.dp, accented = telemetry.isConnected)
                                            .clickable { showFullIpDetailsDialog = true }
                                            .padding(horizontal = 6.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Info,
                                                contentDescription = "اطلاعات کامل IP",
                                                tint = if (telemetry.isConnected) p.emerald else p.accentGold,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = "اطلاعات IP",
                                                color = if (telemetry.isConnected) p.emerald else p.accentGold,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 8.5.sp
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = rightBoxTitle,
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.3.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                LtrContent {
                                    Text(
                                        text = rightBoxProtoLine,
                                        color = if (telemetry.isConnected) p.emerald else p.textSecondary,
                                        fontWeight = if (telemetry.isConnected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 9.2.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // LEFT CARD (in RTL): Dedicated Subscription (Sub) Selector Card
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .weight(0.94f)
                                .alanGlassCard(cornerRadius = 20.dp)
                                .clickable { showHomeSubAutoPicker = true }
                                .padding(horizontal = 12.dp, vertical = if (compact) 9.dp else 11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(Icons.Outlined.Layers, null, tint = p.accentGold, modifier = Modifier.size(13.dp))
                                    Text("اشتراک (ساب)", color = p.textMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(23.dp)
                                        .alanNeuInset(cornerRadius = 7.dp, accented = settings.applyDpiOnUserAuto)
                                        .clickable { onToggleApplyDpiOnUserAuto(!settings.applyDpiOnUserAuto) }
                                        .padding(horizontal = 5.dp)
                                ) {
                                    Text(
                                        text = if (settings.applyDpiOnUserAuto) "ضد DPI" else "خالص",
                                        color = if (settings.applyDpiOnUserAuto) p.accentGold else p.textSecondary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 8.4.sp
                                    )
                                }
                            }
                            Text(
                                text = leftSubTitle,
                                color = if (isPureAutoMode) p.emerald else p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.2.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = leftSubSubtitle,
                                color = p.textSecondary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 9.2.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Bottom Utility Bar: Dual-mode DNS Control + Split-Tunnel
                Row(
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .weight(1.25f)
                            .alanGlassCard(cornerRadius = 16.dp)
                            .alanSpringClickable { onOpenDohScanner() }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(p.emerald))
                            LtrContent {
                                Text(
                                    text = activeDohLabel,
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (!isDirectDnsMode) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(22.dp)
                                    .alanNeuInset(cornerRadius = 6.dp, accented = settings.xrayDnsChainMode)
                                    .clickable { onToggleXrayDnsChainMode(!settings.xrayDnsChainMode) }
                                    .padding(horizontal = 6.dp)
                            ) {
                                Text(
                                    text = if (settings.xrayDnsChainMode) "زنجیره DNS+DPI" else "DNS استاندارد",
                                    color = if (settings.xrayDnsChainMode) p.emerald else p.accentGold,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 8.5.sp
                                )
                            }
                        } else {
                            Text("تغییر DNS", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 9.2.sp)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .weight(0.85f)
                            .alanGlassCard(cornerRadius = 16.dp)
                            .alanSpringClickable { onOpenSplitTunnelDialog() }
                            .padding(horizontal = 10.dp, vertical = 9.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.Apps, null, tint = p.accentGold, modifier = Modifier.size(14.dp))
                            Text(
                                text = splitTunnelBadge,
                                color = p.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAutoLocationSheet) {
        SmartRepoLocationPickerSheet(
            locations = availableRepoLocations,
            selectedCode = preferredAutoCode,
            selectedTransport = settings.preferredAutoTransport,
            report = repoScanReport,
            isConnected = telemetry.isConnected,
            speedRows = cloudRepoSpeedRows,
            speedState = cloudRepoSpeedState,
            onDismiss = { showAutoLocationSheet = false },
            onRefreshCatalog = onRefreshAutoRepoCatalog,
            onSelectLocation = { code ->
                showAutoLocationSheet = false
                onSelectAutoRepoCountry(code, telemetry.isConnected)
            },
            onSelectTransport = { tr ->
                onSelectAutoTransport(tr)
            },
            onStartSpeedTest = { cCode, tr ->
                onStartCloudRepoSpeedTest(cCode, tr)
            },
            onStopSpeedTest = onStopCloudRepoSpeedTest,
            onConnectSpeedRow = { row ->
                showAutoLocationSheet = false
                onConnectCloudRepoSpeedRow(row)
            },
            onSwitchToManualList = {
                showAutoLocationSheet = false
                showManualServerPicker = true
            }
        )
    }

    if (showManualServerPicker) {
        ManualServerPickerDialog(
            profiles = profiles,
            subscriptions = subscriptions,
            activeIdx = activeIdx,
            isPureAutoMode = isPureAutoMode,
            applyDpiOnUserAuto = settings.applyDpiOnUserAuto,
            onDismiss = { showManualServerPicker = false },
            onImportFromClipboard = {
                showManualServerPicker = false
                onImportFromClipboard()
            },
            onSwitchToAutoRepo = {
                showManualServerPicker = false
                onActivateAutoMode(false)
                showAutoLocationSheet = true
            },
            onToggleApplyDpi = { en -> onToggleApplyDpiOnUserAuto(en) },
            onConnectBestUserConfig = { applyDpi ->
                showManualServerPicker = false
                onConnectBestUserConfig(applyDpi)
            },
            onConnectBestInGroup = { applyDpi, grp ->
                showManualServerPicker = false
                onConnectBestUserConfigInGroup(applyDpi, grp)
            },
            onSelectProfile = { idx ->
                showManualServerPicker = false
                onSelectProfile(idx)
            }
        )
    }

    if (showLiveRouteModal) {
        LiveRouteTimelineDialog(
            stages = connectionStages,
            probes = liveVectorProbes,
            onDismiss = { showLiveRouteModal = false }
        )
    }

    if (showDirectDnsMethodSheet) {
        DirectDnsMethodPickerDialog(
            chainEnabled = scannerPrefs.dnsChainAntiDpi,
            selectedVectorId = scannerPrefs.dnsDirectVectorId.ifBlank { "VEC-26" },
            onDismiss = { showDirectDnsMethodSheet = false },
            onToggleChain = { en -> onToggleDnsChainAntiDpi(en) },
            onSelectVector = { vid ->
                onSelectDirectDnsVector(vid)
                showDirectDnsMethodSheet = false
            }
        )
    }

    if (showHomeSubAutoPicker) { // ALAN_V300:sub_dialog_and_ip_modal
        HomeSubAutoPickerDialog(
            profiles = profiles,
            subscriptions = subscriptions,
            selectedGroup = if (isPureAutoMode) "__CLOUD_REPO__" else settings.preferredAutoUserGroup.ifBlank { "ALL" },
            cloudServerCount = selectedAutoLocation.serverCount,
            applyDpi = settings.applyDpiOnUserAuto,
            onDismiss = { showHomeSubAutoPicker = false },
            onSelectCloudRepo = { connectNow ->
                showHomeSubAutoPicker = false
                onActivateAutoMode(connectNow)
            },
            onSelectGroupOnly = { grp ->
                onSetPreferredAutoUserGroup(grp)
                val firstInGrp = profiles.indexOfFirst { pr ->
                    val g = pr.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true) || it.equals("Default", true)) "دستی" else it }
                    grp.equals("ALL", true) || g.equals(grp, true)
                }
                if (firstInGrp >= 0) onSelectProfile(firstInGrp)
                showHomeSubAutoPicker = false
            },
            onConnectAutoInGroup = { grp ->
                onSetPreferredAutoUserGroup(grp)
                showHomeSubAutoPicker = false
                onConnectBestUserConfigInGroup(settings.applyDpiOnUserAuto, grp)
            },
            onOpenManualConfigs = {
                showHomeSubAutoPicker = false
                showManualServerPicker = true
            }
        )
    }

    if (showSelectedSubDetailsSheet) {
        SelectedSubLocationAndConfigSheet(
            subTitle = settings.preferredAutoUserGroup.trim().ifBlank { "ALL" },
            profiles = profiles,
            activeIdx = activeIdx,
            applyDpi = settings.applyDpiOnUserAuto,
            onDismiss = { showSelectedSubDetailsSheet = false },
            onOpenIpDetails = {
                showSelectedSubDetailsSheet = false
                showFullIpDetailsDialog = true
            },
            onSelectProfile = { idx ->
                showSelectedSubDetailsSheet = false
                onSelectProfile(idx)
            },
            onConnectBestInSub = {
                val grp = settings.preferredAutoUserGroup.trim().ifBlank { "ALL" }
                showSelectedSubDetailsSheet = false
                onConnectBestUserConfigInGroup(settings.applyDpiOnUserAuto, grp)
            },
            onSwitchSub = {
                showSelectedSubDetailsSheet = false
                showHomeSubAutoPicker = true
            }
        )
    }

    if (showFullIpDetailsDialog) {
        FullIpDetailsDialog(
            telemetry = telemetry,
            settings = settings,
            activeSubLabel = if (isPureAutoMode) "مخزن عمومی (ابری)" else settings.preferredAutoUserGroup.ifBlank { "همه اشتراک‌ها" },
            onDismiss = { showFullIpDetailsDialog = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SmartRepoLocationPickerSheet(
    locations: List<RepoLocationOption>,
    selectedCode: String,
    selectedTransport: String = "ALL",
    report: RepoScanReportSummary,
    isConnected: Boolean,
    speedRows: List<CloudRepoSpeedRow> = emptyList(),
    speedState: CloudRepoSpeedUiState = CloudRepoSpeedUiState(),
    onDismiss: () -> Unit,
    onRefreshCatalog: () -> Unit,
    onSelectLocation: (String) -> Unit,
    onSelectTransport: (String) -> Unit = {},
    onStartSpeedTest: (countryFilter: String, transportFilter: String) -> Unit = { _, _ -> },
    onStopSpeedTest: () -> Unit = {},
    onConnectSpeedRow: (CloudRepoSpeedRow) -> Unit = {},
    onSwitchToManualList: () -> Unit
) {
    val p = LocalAlanPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sheetTab by rememberSaveable { mutableStateOf("LOCATIONS") }
    var activeTransport by remember(selectedTransport) { mutableStateOf(selectedTransport.ifBlank { "ALL" }) }

    val transportItems = remember {
        listOf(
            Triple("ALL", "همه ترنسپورت‌ها و پروتکل‌ها", "پیشنهادی • تمام سرورهای سالم مخزن"),
            Triple("XHTTP", "XHTTP (Xray v26)", "بهترین گزینه پشت CDN و کلادفلر"),
            Triple("WS", "WebSocket (WS)", "سازگاری بالا با IP تمیز و کلادفلر"),
            Triple("GRPC", "gRPC (HTTP/2)", "مالتی‌پلکس پایدار با تاخیر پایین"),
            Triple("REALITY", "XTLS Reality", "عبور مستقیم بدون نیاز به CDN"),
            Triple("TLS", "TLS استاندارد", "رمزنگاری کامل لایه انتقال"),
            Triple("TCP", "TCP / Raw", "اتصال مستقیم سبک و کم‌سربار"),
            Triple("VLESS", "پروتکل VLESS", "سبک‌ترین پروتکل نسل جدید Xray"),
            Triple("VMESS", "پروتکل VMess", "پروتکل کلاسیک رمزنگاری‌شده"),
            Triple("TROJAN", "پروتکل Trojan", "شبیه‌سازی کامل ترافیک HTTPS")
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surfaceBg,
        contentColor = p.textPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                verticalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "مرکز لوکیشن، ترنسپورت و تست سرعت مخزن",
                        color = p.textPrimary,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.5.sp
                    )
                    AlanNeuIconButton(
                        icon = Icons.Outlined.Close,
                        tint = p.textSecondary,
                        size = 32.dp,
                        onClick = onDismiss
                    )
                }

                // 3-Tab Switcher: Locations | Protocols & Transports | GitHub Speed Test
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanNeuInset(cornerRadius = 14.dp)
                        .padding(4.dp)
                ) {
                    listOf(
                        "LOCATIONS" to "موقعیت‌ها",
                        "TRANSPORTS" to "پروتکل / ترنسپورت",
                        "SPEEDTEST" to "تست سرعت مخزن"
                    ).forEach { (k, label) ->
                        val isSel = sheetTab == k
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(34.dp)
                                .then(
                                    if (isSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 10.dp)
                                    else Modifier.clip(RoundedCornerShape(10.dp))
                                )
                                .clickable { sheetTab = k }
                        ) {
                            Text(
                                text = label,
                                color = if (isSel) (if (k == "SPEEDTEST") p.emerald else p.accentGold) else p.textSecondary,
                                fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 10.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }

                when (sheetTab) {
                    "LOCATIONS" -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alanNeuInset(cornerRadius = 15.dp, accented = true)
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "سرورهای تاییدشده: ${report.totalVerified} از ${report.totalScanned}",
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.5.sp
                                )
                                Text(
                                    text = "بروزرسانی: ${report.updatedAtLabel} • ${report.activeLocationsCount} کشور فعال",
                                    color = p.textMuted,
                                    fontSize = 9.8.sp
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(32.dp)
                                    .alanGlassCard(cornerRadius = 10.dp)
                                    .alanSpringClickable { onRefreshCatalog() }
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text("بروزرسانی", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 10.8.sp)
                            }
                        }

                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            locations.forEach { loc ->
                                val isSelected = loc.countryCode.equals(selectedCode, ignoreCase = true) ||
                                    (selectedCode.isBlank() && loc.countryCode == "AUTO")
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (isSelected) Modifier.alanNeuInset(cornerRadius = 14.dp, accented = true)
                                            else Modifier.alanGlassCard(cornerRadius = 14.dp)
                                        )
                                        .clickable { onSelectLocation(loc.countryCode) }
                                        .padding(horizontal = 13.dp, vertical = 10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = loc.countryNameFa,
                                            color = if (isSelected) p.accentGold else p.textPrimary,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.2.sp
                                        )
                                        Text(
                                            text = "${loc.serverCount} سرور آماده",
                                            color = p.textMuted,
                                            fontSize = 9.8.sp
                                        )
                                    }
                                    if (loc.avgPingMs > 0) {
                                        LtrContent {
                                            Text(
                                                text = "~${loc.avgPingMs} ms",
                                                color = p.emerald,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 11.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    "TRANSPORTS" -> {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 310.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            transportItems.forEach { (key, title, desc) ->
                                val sel = activeTransport.equals(key, ignoreCase = true)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (sel) Modifier.alanNeuInset(cornerRadius = 13.dp, accented = true)
                                            else Modifier.alanGlassCard(cornerRadius = 13.dp)
                                        )
                                        .clickable {
                                            activeTransport = key
                                            onSelectTransport(key)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = title,
                                            color = if (sel) p.accentGold else p.textPrimary,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp
                                        )
                                        Text(
                                            text = desc,
                                            color = p.textMuted,
                                            fontSize = 9.6.sp
                                        )
                                    }
                                    if (sel) {
                                        Icon(Icons.Outlined.Check, null, tint = p.emerald, modifier = Modifier.size(17.dp))
                                    }
                                }
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 12.dp, accentBorderColor = p.emerald) {
                                    sheetTab = "SPEEDTEST"
                                    onStartSpeedTest(selectedCode.ifBlank { "AUTO" }, activeTransport)
                                }
                        ) {
                            Text(
                                text = "تست سرعت سرورهای مخزن با فیلتر ($activeTransport)",
                                color = p.emerald,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.5.sp
                            )
                        }
                    }

                    else -> {
                        // Tab 3: Real GitHub Cloud Repo Speed Test (Ping + Download + Upload)
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .alanNeuInset(cornerRadius = 14.dp, accented = speedState.isRunning)
                                .padding(11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "فیلتر فعال: ${selectedCode.ifBlank { "AUTO" }}  •  $activeTransport",
                                        color = p.accentGold,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.2.sp
                                    )
                                    Text(
                                        text = speedState.summary,
                                        color = p.textSecondary,
                                        fontSize = 9.8.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(36.dp)
                                        .then(
                                            if (speedState.isRunning) Modifier
                                                .alanNeuInset(cornerRadius = 10.dp, accented = true)
                                                .alanSpringClickable { onStopSpeedTest() }
                                            else Modifier.alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 10.dp, accentBorderColor = p.emerald) {
                                                onStartSpeedTest(selectedCode.ifBlank { "AUTO" }, activeTransport)
                                            }
                                        )
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Text(
                                        text = if (speedState.isRunning) "توقف" else "شروع تست سرعت",
                                        color = if (speedState.isRunning) p.danger else p.emerald,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.sp
                                    )
                                }
                            }

                            if (speedState.isRunning) {
                                Box(modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.subtleBg)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((speedState.percent.coerceIn(5, 100)) / 100f)
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(p.emerald)
                                    )
                                }
                            }
                        }

                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 270.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            if (speedRows.isEmpty() && !speedState.isRunning) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 22.dp)
                                ) {
                                    Text(
                                        text = "روی «شروع تست سرعت» بزنید تا پینگ، دانلود و آپلود واقعی مخزن سنجیده شود.",
                                        color = p.textMuted,
                                        fontSize = 10.8.sp
                                    )
                                }
                            }
                            speedRows.forEachIndexed { idx, row ->
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (idx == 0) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 14.dp, accentBorderColor = p.emerald)
                                            else Modifier.alanGlassCard(cornerRadius = 14.dp)
                                        )
                                        .padding(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        LtrContent {
                                            Text(
                                                text = "#${idx + 1}  ${row.name}",
                                                color = if (idx == 0) p.emerald else p.textPrimary,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 11.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        LtrContent {
                                            Text(
                                                text = "${row.pingMs}ms",
                                                color = if (row.pingMs <= 450) p.emerald else p.accentGold,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 11.sp
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        LtrContent {
                                            Text(
                                                text = "${row.protocol} • ${row.transport} • ${row.security} • ↓${"%.0f".format(Locale.US, row.downloadKbps)} ↑${"%.0f".format(Locale.US, row.uploadKbps)} KB/s",
                                                color = p.textSecondary,
                                                fontSize = 9.6.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .height(28.dp)
                                                .alanInteractiveLiquidGlass(highlighted = idx == 0, cornerRadius = 9.dp, accentBorderColor = p.emerald) {
                                                    onConnectSpeedRow(row)
                                                }
                                                .padding(horizontal = 10.dp)
                                        ) {
                                            Text("اتصال", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(40.dp)
                        .alanGlassCard(cornerRadius = 12.dp)
                        .alanSpringClickable { onSwitchToManualList() }
                ) {
                    Text(
                        text = "انتخاب از کانفیگ‌های شخصی من",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.8.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ManualServerPickerDialog(
    profiles: List<ProfileItem>,
    subscriptions: List<SubscriptionItem> = emptyList(),
    activeIdx: Int,
    isPureAutoMode: Boolean,
    applyDpiOnUserAuto: Boolean = true,
    onDismiss: () -> Unit,
    onImportFromClipboard: () -> Unit,
    onSwitchToAutoRepo: () -> Unit,
    onToggleApplyDpi: (Boolean) -> Unit = {},
    onConnectBestUserConfig: (Boolean) -> Unit = {},
    onConnectBestInGroup: (Boolean, String) -> Unit = { d, _ -> onConnectBestUserConfig(d) },
    onSelectProfile: (Int) -> Unit
) {
    val p = LocalAlanPalette.current
    var applyDpiLocal by remember(applyDpiOnUserAuto) { mutableStateOf(applyDpiOnUserAuto) }
    var selectedSubGroup by remember { mutableStateOf("ALL") }
    val subGroupNames = remember(profiles, subscriptions) {
        val set = LinkedHashSet<String>()
        subscriptions.forEach { s -> s.title.trim().takeIf { it.isNotEmpty() }?.let { set.add(it) } }
        profiles.forEach { pr ->
            val g = pr.groupName.trim()
            set.add(if (g.isEmpty() || g.equals("Manual", true) || g.equals("Default", true)) "دستی" else g)
        }
        set.toList()
    }
    val filteredIndexedProfiles = remember(profiles, selectedSubGroup) {
        profiles.mapIndexedNotNull { i, pr ->
            val g = pr.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true) || it.equals("Default", true)) "دستی" else it }
            if (selectedSubGroup == "ALL" || g.equals(selectedSubGroup, true)) i to pr else null
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = p.surfaceBg,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "کانفیگ‌های من و اتصال هوشمند",
                            color = p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                        AlanNeuIconButton(
                            icon = Icons.Outlined.Close,
                            tint = p.textSecondary,
                            size = 32.dp,
                            onClick = onDismiss
                        )
                    }

                    if (subGroupNames.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            (listOf("ALL") + subGroupNames).forEach { grp ->
                                val isSel = selectedSubGroup.equals(grp, true)
                                val lbl = if (grp == "ALL") "همه (${profiles.size})" else grp
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(30.dp)
                                        .then(if (isSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp) else Modifier.alanNeuInset(cornerRadius = 9.dp))
                                        .clickable { selectedSubGroup = grp }
                                        .padding(horizontal = 10.dp)
                                ) {
                                    Text(lbl, color = if (isSel) p.accentGold else p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                                }
                            }
                        }
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanNeuInset(cornerRadius = 15.dp, accented = true)
                            .padding(11.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { val next = !applyDpiLocal; applyDpiLocal = next; onToggleApplyDpi(next) }
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "اعمال متدهای ضد DPI و IP تمیز",
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp
                                )
                                Text(
                                    text = if (applyDpiLocal) "فعال: تست خودکار متدهای ضد فیلتر" else "غیرفعال: اتصال خالص استاندارد v2rayNG",
                                    color = p.textMuted,
                                    fontSize = 9.5.sp
                                )
                            }
                            AlanPillSwitch(checked = applyDpiLocal, onCheckedChange = { applyDpiLocal = it; onToggleApplyDpi(it) })
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(40.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(p.emerald)
                                .clickable { onConnectBestInGroup(applyDpiLocal, selectedSubGroup) }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Outlined.Bolt, null, tint = Color(0xFF07130E), modifier = Modifier.size(16.dp))
                                Text(
                                    text = if (applyDpiLocal) {
                                        "اتصال خودکار به بهترین کانفیگ من (با متد DPI)"
                                    } else {
                                        "اتصال خودکار به بهترین کانفیگ من (خالص v2ray)"
                                    },
                                    color = Color(0xFF07130E),
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable { onImportFromClipboard() }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.ContentPaste, null, tint = p.accentGold, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("افزودن کلیپ‌بورد", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.1f)
                                .height(38.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable { onSwitchToAutoRepo() }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Public, null, tint = p.emerald, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("مخزن ابری گیت‌هاب", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                            }
                        }
                    }

                    if (profiles.isEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alanNeuInset(cornerRadius = 13.dp)
                                .padding(18.dp)
                        ) {
                            Text(
                                text = "کانفیگ شخصی ثبت نشده است؛ از کلیپ‌بورد یا تب کانفیگ‌ها اضافه کنید.",
                                color = p.textMuted,
                                fontSize = 11.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            profiles.forEachIndexed { idx, item ->
                                val sel = !isPureAutoMode && idx == activeIdx
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(
                                            if (sel) {
                                                Modifier.alanNeuInset(cornerRadius = 12.dp, accented = true)
                                            } else {
                                                Modifier.alanGlassCard(cornerRadius = 12.dp)
                                            }
                                        )
                                        .clickable { onSelectProfile(idx) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    LtrContent {
                                        Text(
                                            text = item.name,
                                            color = if (sel) p.accentGold else p.textPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    LtrContent {
                                        Text(
                                            text = if (item.pingMs > 0) "${item.pingMs} ms" else item.protocol,
                                            color = if (item.pingMs in 1..280) p.emerald else p.textMuted,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.5.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRouteTimelineDialog(
    stages: List<ConnectionStageStep>,
    probes: List<LiveVectorProbeItem>,
    onDismiss: () -> Unit
) {
    val p = LocalAlanPalette.current
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = p.surfaceBg,
                shadowElevation = 12.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.Route, null, tint = p.accentGold, modifier = Modifier.size(18.dp))
                            Text("مسیر زنده اتصال", color = p.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        }
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        stages.forEach { step ->
                            val (statusFa, dotCol) = when (step.state) {
                                "DONE" -> "انجام شد" to p.emerald
                                "ACTIVE" -> "در حال اجرا" to p.accentGold
                                "FAILED" -> "ناموفق" to p.danger
                                else -> "در انتظار" to p.textMuted
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alanGlassCard(cornerRadius = 12.dp)
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(step.title, color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                                    if (step.subtitle.isNotBlank()) {
                                        Text(step.subtitle, color = p.textMuted, fontSize = 10.sp, maxLines = 1)
                                    }
                                }
                                Text(statusFa, color = dotCol, fontWeight = FontWeight.Bold, fontSize = 10.5.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScannerTabScreen(
    profiles: List<ProfileItem>,
    subscriptions: List<SubscriptionItem> = emptyList(),
    vectors: List<VectorSpec> = emptyList(),
    xrayDnsChainMode: Boolean = false,
    onToggleXrayDnsChainMode: (Boolean) -> Unit = {},
    scanRows: List<ScanResultRow>,
    scanState: ScanUiState,
    isTunnelConnected: Boolean = false,
    isTunnelConnecting: Boolean = false,
    activeVectorId: String = "",
    activeProfileUid: String = "",
    activePingMs: Int = 0,
    forcedTargetIndex: Int?,
    forcedTargetIndices: List<Int> = emptyList(),
    onConsumedForcedTarget: () -> Unit,
    onStartMultiMethodScan: (scopeMode: String, selectedIndices: List<Int>, autoConnect: Boolean, useCleanIp: Boolean, selectedVectorIds: List<String>) -> Unit,
    onStopScan: () -> Unit,
    onImportFromClipboard: () -> Unit,
    onImportConfigsRaw: (String) -> Unit = {},
    onApplyVectorSingle: (vectorId: String, targetIndex: Int, endpoint: String) -> Unit,
    onApplyVectorAndConnect: (vectorId: String, targetIndex: Int, endpoint: String) -> Unit
) {
    val p = LocalAlanPalette.current
    var scopeMode by rememberSaveable { mutableStateOf("single") }
    var autoConnectFirst by rememberSaveable { mutableStateOf(true) }
    var selectedLabSubGroup by rememberSaveable { mutableStateOf("") }
    val labSubGroups = remember(profiles, subscriptions) {
        val map = LinkedHashMap<String, MutableList<Int>>()
        subscriptions.forEach { s -> s.title.trim().takeIf { it.isNotEmpty() }?.let { map.putIfAbsent(it, mutableListOf()) } }
        profiles.forEachIndexed { idx, pr ->
            val g = pr.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true) || it.equals("Default", true)) "دستی" else it }
            map.getOrPut(g) { mutableListOf() }.add(idx)
        }
        map
    }
    LaunchedEffect(labSubGroups) {
        if (selectedLabSubGroup.isBlank() || selectedLabSubGroup !in labSubGroups.keys) {
            selectedLabSubGroup = labSubGroups.keys.firstOrNull().orEmpty()
        }
    }
    var showMultiPickerSheet by remember { mutableStateOf(false) }
    var showCustomImportDialog by remember { mutableStateOf(false) }
    var showVectorSheet by remember { mutableStateOf(false) }
    var localConnectLock by remember { mutableStateOf(false) }
    var pendingSelectNewAfterImport by remember { mutableStateOf<Set<String>?>(null) }
    val selectedMultiIndices = remember { mutableStateListOf<Int>() }
    val selectedVectorIds = remember { mutableStateListOf<String>() }

    val defaultSelectedIdx = remember(profiles) {
        profiles.indexOfFirst { it.isSelected }.let { if (it >= 0) it else 0 }
    }
    var singleTargetIdx by remember(defaultSelectedIdx) { mutableIntStateOf(defaultSelectedIdx) }

    // Accept single or multiple targets sent from Profiles tab
    LaunchedEffect(forcedTargetIndex, forcedTargetIndices) {
        if (forcedTargetIndices.isNotEmpty()) {
            scopeMode = "selected"
            selectedMultiIndices.clear()
            selectedMultiIndices.addAll(forcedTargetIndices.filter { it in profiles.indices }.distinct())
            onConsumedForcedTarget()
        } else if (forcedTargetIndex != null && forcedTargetIndex >= 0) {
            scopeMode = "single"
            singleTargetIdx = forcedTargetIndex
            onConsumedForcedTarget()
        }
    }

    // Auto-select newly imported configs right into the scanner's custom multi-config queue!
    LaunchedEffect(profiles, pendingSelectNewAfterImport) {
        val prevUids = pendingSelectNewAfterImport ?: return@LaunchedEffect
        val freshIndices = profiles.mapIndexedNotNull { idx, item ->
            if (item.uid !in prevUids) idx else null
        }
        if (freshIndices.isNotEmpty()) {
            scopeMode = "selected"
            freshIndices.forEach { idx ->
                if (idx !in selectedMultiIndices) selectedMultiIndices.add(idx)
            }
            pendingSelectNewAfterImport = null
        }
    }

    // Keep selected indices valid if repository shrinks
    LaunchedEffect(profiles.size) {
        selectedMultiIndices.removeAll { it !in profiles.indices }
    }

    LaunchedEffect(isTunnelConnected, isTunnelConnecting, scanState.isRunning, scanState.mode) {
        if (isTunnelConnected || (!isTunnelConnecting && scanState.mode != "auto_connecting")) {
            localConnectLock = false
        }
    }

    val isAutoConnectingNow = !isTunnelConnected && (
        (scanState.mode == "auto_connecting" && isTunnelConnecting) ||
            (localConnectLock && isTunnelConnecting)
    )
    val cardsLocked = scanState.isRunning || isAutoConnectingNow

    val dynamicSummaryText = when {
        isTunnelConnected && scanRows.isNotEmpty() ->
            "متصل شد روی ${activeVectorId.ifBlank { scanRows.first().boundVector }}${if (activePingMs > 0) " (${activePingMs}ms)" else ""}"
        isAutoConnectingNow ->
            "⚡ در حال اتصال خودکار به بهترین متد..."
        !isTunnelConnected && !isTunnelConnecting && (scanState.mode == "auto_connecting" || scanState.mode == "connected") ->
            "اتصال قطع شد — آماده اسکن یا انتخاب متد"
        else -> scanState.summary
    }

    val profileOptions = remember(profiles) {
        profiles.mapIndexed { idx, prof ->
            SelectOptionItem(
                value = idx.toString(),
                label = prof.name,
                subtitle = "${prof.protocol} • ${prof.host}:${prof.port}"
            )
        }
    }

    val animScanPct by animateFloatAsState(
        targetValue = (scanState.percent.coerceIn(5, 100)) / 100f,
        animationSpec = tween(220),
        label = "scanPct"
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 0.dp)
    ) {
        // Scope Switcher (Neumorphic inset track + Liquid Glass active pill)
        Row(
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier
                .fillMaxWidth()
                .alanNeuInset(cornerRadius = 13.dp)
                .padding(4.dp)
        ) {
            listOf("single" to "تکی", "group" to "اشتراک", "selected" to "چندتایی", "all" to "کل مخزن").forEach { (key, label) ->
                val sel = scopeMode == key
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(33.dp)
                        .then(
                            if (sel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 10.dp)
                            else Modifier.clip(RoundedCornerShape(10.dp))
                        )
                        .clickable { scopeMode = key }
                ) {
                    Text(
                        text = if (key == "selected" && selectedMultiIndices.isNotEmpty()) "$label (${selectedMultiIndices.size})" else label,
                        color = if (sel) p.accentGold else p.textSecondary,
                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                        fontSize = 11.sp
                    )
                }
            }
        }

        // Main Scanner Control Pod (Tactile Neumorphism shell)
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .alanGlassCard(cornerRadius = 18.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            when (scopeMode) {
                "single" -> {
                    if (profiles.isEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("کانفیگی نیست؛ از کلیپ‌بورد وارد کنید:", color = p.textSecondary, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(32.dp)
                                    .alanGlassCard(cornerRadius = 9.dp)
                                    .clickable { onImportFromClipboard() }
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text("افزودن کلیپ‌بورد", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 10.5.sp)
                            }
                        }
                    } else {
                        AlanCustomSelectBox(
                            label = "کانفیگ هدف",
                            selectedValue = singleTargetIdx.coerceIn(profiles.indices).toString(),
                            options = profileOptions,
                            onSelect = { singleTargetIdx = it.toIntOrNull() ?: 0 }
                        )
                    }
                }
                "group" -> {
                    val grpOptions = labSubGroups.map { (gName, idxList) ->
                        SelectOptionItem(value = gName, label = gName, subtitle = "${idxList.size} کانفیگ")
                    }
                    if (grpOptions.isEmpty()) {
                        Text("اشتراک یا گروهی یافت نشد.", color = p.textSecondary, fontSize = 11.sp)
                    } else {
                        AlanCustomSelectBox(
                            label = "انتخاب اشتراک برای پویش کامل",
                            selectedValue = selectedLabSubGroup,
                            options = grpOptions,
                            onSelect = { selectedLabSubGroup = it }
                        )
                    }
                }
                "selected" -> {
                    // Two Direct Actions: Pick Multiple from Repo OR Import Custom Links straight to Scanner!
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .weight(1.15f)
                                .height(38.dp)
                                .alanNeuInset(cornerRadius = 11.dp, accented = selectedMultiIndices.isNotEmpty())
                                .clickable { showMultiPickerSheet = true }
                                .padding(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Outlined.PlaylistAdd, null, tint = p.accentGold, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (selectedMultiIndices.isEmpty()) "انتخاب از مخزن (${profiles.size})" else "ویرایش انتخاب (${selectedMultiIndices.size})",
                                color = p.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(38.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable { showCustomImportDialog = true }
                                .padding(horizontal = 8.dp)
                        ) {
                            Icon(Icons.Outlined.Add, null, tint = p.emerald, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "ورود لینک دلخواه",
                                color = p.emerald,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 10.5.sp,
                                maxLines = 1
                            )
                        }
                    }

                    // Live Removable Chips of Selected Target Configs
                    if (selectedMultiIndices.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            selectedMultiIndices.toList().forEach { idx ->
                                val item = profiles.getOrNull(idx) ?: return@forEach
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .height(27.dp)
                                        .alanNeuInset(cornerRadius = 9.dp)
                                        .padding(horizontal = 8.dp)
                                ) {
                                    LtrContent {
                                        Text(
                                            text = item.name.take(18),
                                            color = p.textPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "حذف",
                                        tint = p.danger,
                                        modifier = Modifier
                                            .size(13.dp)
                                            .clickable { selectedMultiIndices.remove(idx) }
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    Text(text = "اسکن موازی متدها روی کل مخزن (${profiles.size} کانفیگ)", color = p.textSecondary, fontSize = 11.sp)
                }
            }

            // Method Picker Selector Row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .alanNeuInset(cornerRadius = 12.dp, accented = selectedVectorIds.isNotEmpty())
                    .clickable { showVectorSheet = true }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (selectedVectorIds.isEmpty()) "متدهای اسکن: همه متدها (${vectors.size})" else "متدهای انتخابی (${selectedVectorIds.size} متد)",
                        color = p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.5.sp
                    )
                    Text(
                        text = if (selectedVectorIds.isEmpty()) "تست کامل تمام متدها (بدون اولویت‌بندی)" else selectedVectorIds.joinToString(", "), // ALAN_V290_HOTFIX:no_prio_label
                        color = p.accentGold,
                        fontSize = 9.8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .alanGlassCard(cornerRadius = 8.dp)
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text("انتخاب متد", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
                }
            }

            // Two Compact Side-by-Side Toggles
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .weight(1f)
                        .alanNeuInset(cornerRadius = 10.dp)
                        .clickable { autoConnectFirst = !autoConnectFirst }
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text("اتصال خودکار", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 10.5.sp)
                    AlanPillSwitch(checked = autoConnectFirst, onCheckedChange = { autoConnectFirst = it })
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .weight(1.15f)
                        .alanNeuInset(cornerRadius = 10.dp, accented = xrayDnsChainMode)
                        .clickable { onToggleXrayDnsChainMode(!xrayDnsChainMode) }
                        .padding(horizontal = 9.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (xrayDnsChainMode) "زنجیره DNS+DPI" else "روش استاندارد",
                        color = if (xrayDnsChainMode) p.emerald else p.textPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.2.sp
                    )
                    AlanPillSwitch(checked = xrayDnsChainMode, onCheckedChange = { onToggleXrayDnsChainMode(it) })
                }
            }

            if (scanState.isRunning) {
                Box(modifier = Modifier.fillMaxWidth().height(5.dp).alanNeuInset(cornerRadius = 3.dp)) {
                    Box(modifier = Modifier.fillMaxWidth(animScanPct).height(5.dp).clip(RoundedCornerShape(3.dp)).background(p.accentGold))
                }
            }

            // Neumorphic Scan Button + Dynamic Status Summary
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(42.dp)
                        .then(
                            if (scanState.isRunning) Modifier.alanNeuInset(cornerRadius = 13.dp, accented = true)
                            else Modifier.alanGlassCard(highlighted = true, cornerRadius = 13.dp, accentBorderColor = p.accentGold)
                        )
                        .clickable {
                            if (scanState.isRunning) {
                                onStopScan()
                            } else {
                                localConnectLock = false
                                val indices = when (scopeMode) {
                                    "single" -> listOf(singleTargetIdx)
                                    "group" -> labSubGroups[selectedLabSubGroup].orEmpty()
                                    "selected" -> selectedMultiIndices.toList()
                                    else -> profiles.indices.toList()
                                }
                                if (scopeMode == "selected" && indices.isEmpty()) {
                                    showMultiPickerSheet = true
                                } else if (indices.isNotEmpty()) {
                                    val effectiveMode = if (scopeMode == "group") "selected" else scopeMode
                                    onStartMultiMethodScan(effectiveMode, indices, autoConnectFirst, false, selectedVectorIds.toList())
                                }
                            }
                        }
                        .padding(horizontal = 18.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(
                            imageVector = if (scanState.isRunning) Icons.Outlined.Close else Icons.Outlined.Bolt,
                            contentDescription = null,
                            tint = if (scanState.isRunning) p.danger else p.accentGold,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (scanState.isRunning) "توقف اسکن" else "شروع اسکن",
                            color = if (scanState.isRunning) p.danger else p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp
                        )
                    }
                }

                Text(
                    text = dynamicSummaryText,
                    color = when {
                        isTunnelConnected -> p.emerald
                        isAutoConnectingNow -> p.accentGold
                        else -> p.textSecondary
                    },
                    fontWeight = if (isTunnelConnected || isAutoConnectingNow) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 10.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (isAutoConnectingNow) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .alanLiquidGlass(highlighted = true, cornerRadius = 13.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "⚡ در حال اتصال خودکار به بهترین متد؛ لطفاً لحظه‌ای صبر کنید...",
                    color = p.accentGold,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
            }
        }

        // Results List: Rank-1 / Connected in Liquid Glass, others in clean Neumorphism
        Box(modifier = Modifier.fillMaxWidth().weight(1f).alanSmoothVerticalFade(topFadeDp = 10.dp, bottomFadeDp = 22.dp)) {
            LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            modifier = Modifier
                
                .fillMaxSize()
        ) {
            itemsIndexed(items = scanRows, key = { idx, row -> "$idx-${row.targetIndex}-${row.itemId}" }) { _, row ->
                val targetProf = profiles.getOrNull(row.targetIndex)
                val matchesActiveProfile = when {
                    activeProfileUid.isNotBlank() && targetProf != null -> targetProf.uid == activeProfileUid
                    targetProf != null -> targetProf.isSelected
                    else -> false
                }
                // Fix multi-checkmark bug: mark connected ONLY for the exact (config + vector) pair!
                val isThisConnected = isTunnelConnected &&
                    matchesActiveProfile &&
                    activeVectorId.equals(row.boundVector, ignoreCase = true)

                // Cleanly separate Config Name, Method Name, and DL/UL speeds so nothing is truncated or cryptic!
                val cleanConfigName = remember(targetProf?.name, row.title) {
                    val fromProf = targetProf?.name?.trim().orEmpty()
                    if (fromProf.isNotBlank()) {
                        fromProf
                    } else {
                        row.title.substringBefore(" [VEC-").substringBefore(" • VEC-").trim().ifBlank { row.itemId }
                    }
                }
                val vecSpec = remember(vectors, row.boundVector) {
                    vectors.firstOrNull { it.id.equals(row.boundVector, ignoreCase = true) }
                }
                val cleanMethodName = remember(vecSpec, row.boundVector) {
                    val full = vecSpec?.name?.substringAfter("—")?.trim().orEmpty()
                    if (full.isNotBlank()) "${row.boundVector} • $full" else row.boundVector.ifBlank { row.itemId }
                }
                val (dlKbpsVal, ulKbpsVal) = remember(row.downloadKbps, row.uploadKbps, row.detail) {
                    val dlNum = row.downloadKbps.toDouble()
                    val dlParsed: Double = if (dlNum > 0.0) dlNum else {
                        Regex("""DL=([0-9.]+)""").find(row.detail)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    }
                    val ulNum = row.uploadKbps.toDouble()
                    val ulParsed: Double = if (ulNum > 0.0) ulNum else {
                        Regex("""UL=([0-9.]+)""").find(row.detail)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    }
                    dlParsed to ulParsed
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isThisConnected || row.rank == 1) {
                                Modifier.alanLiquidGlass(
                                    highlighted = true,
                                    cornerRadius = 16.dp,
                                    accentBorderColor = if (isThisConnected) p.emerald else p.accentGold
                                )
                            } else {
                                Modifier.alanGlassCard(cornerRadius = 16.dp)
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    // Row 1: Rank Badge + Full Readable Config Name + Ping Pill
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .alanNeuInset(cornerRadius = 8.dp, accented = row.rank == 1 || isThisConnected)
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                LtrContent {
                                    Text(
                                        text = "#${row.rank}",
                                        color = if (isThisConnected) p.emerald else if (row.rank == 1) p.accentGold else p.textSecondary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }
                            LtrContent {
                                Text(
                                    text = cleanConfigName,
                                    color = if (isThisConnected) p.emerald else p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .alanNeuInset(cornerRadius = 8.dp)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            LtrContent {
                                Text(
                                    text = "${row.tunnelMs} ms",
                                    color = if (row.tunnelMs <= 400) p.emerald else p.accentGold,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                    }

                    // Row 2: Bypass Method Name (Full & Clear)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("متد عبوری:", color = p.textMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        LtrContent {
                            Text(
                                text = cleanMethodName,
                                color = p.accentGold,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.8.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Row 3: Mandatory Real Download & Upload Speed Chips
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .weight(1f)
                                .alanNeuInset(cornerRadius = 9.dp)
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text("↓ دانلود", color = p.emerald, fontWeight = FontWeight.Bold, fontSize = 9.8.sp)
                            LtrContent {
                                Text(
                                    text = if (dlKbpsVal > 0.0) String.format(Locale.US, "%.1f KB/s", dlKbpsVal) else "تاییدشده",
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.sp
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .weight(1f)
                                .alanNeuInset(cornerRadius = 9.dp)
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Text("↑ آپلود", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 9.8.sp)
                            LtrContent {
                                Text(
                                    text = if (ulKbpsVal > 0.0) String.format(Locale.US, "%.1f KB/s", ulKbpsVal) else "—",
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }

                    // Row 4: Action Buttons with Spring Physics
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(35.dp)
                                .alanNeuInset(cornerRadius = 10.dp)
                                .alanSpringClickable(enabled = !cardsLocked) {
                                    onApplyVectorSingle(row.itemId, row.targetIndex, row.endpoint)
                                }
                        ) {
                            Text("ثبت متد", color = if (cardsLocked) p.textMuted else p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.25f)
                                .height(35.dp)
                                .then(
                                    if (isThisConnected) {
                                        Modifier
                                            .alanNeuInset(cornerRadius = 10.dp, accented = true)
                                            .alanSpringClickable(enabled = !cardsLocked) {
                                                localConnectLock = true
                                                onApplyVectorAndConnect(row.itemId, row.targetIndex, row.endpoint)
                                            }
                                    } else {
                                        Modifier.alanInteractiveLiquidGlass(
                                            highlighted = !cardsLocked,
                                            cornerRadius = 10.dp,
                                            enabled = !cardsLocked
                                        ) {
                                            localConnectLock = true
                                            onApplyVectorAndConnect(row.itemId, row.targetIndex, row.endpoint)
                                        }
                                    }
                                )
                        ) {
                            Text(
                                text = when {
                                    isThisConnected -> "متصل است ✓"
                                    isAutoConnectingNow -> "در حال اتصال..."
                                    else -> "ثبت و اتصال"
                                },
                                color = when {
                                    isThisConnected -> p.emerald
                                    cardsLocked -> p.textMuted
                                    else -> p.accentGold
                                },
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }

        }
    }

    // 1. Multi-Config Picker Bottom Sheet (Searchable + Group Filter + Select All / Alive + Quick Custom Import)
    if (showMultiPickerSheet) {
        ScannerMultiConfigPickerSheet(
            profiles = profiles,
            initialSelected = selectedMultiIndices.toList(),
            onDismiss = { showMultiPickerSheet = false },
            onOpenCustomImport = {
                showMultiPickerSheet = false
                showCustomImportDialog = true
            },
            onConfirm = { picked ->
                selectedMultiIndices.clear()
                selectedMultiIndices.addAll(picked)
                showMultiPickerSheet = false
            }
        )
    }

    // 2. Direct Custom Config Import Dialog straight into Scanner Multi-Select Queue
    if (showCustomImportDialog) {
        ScannerCustomConfigsImportDialog(
            onDismiss = { showCustomImportDialog = false },
            onPasteFromClipboard = {
                pendingSelectNewAfterImport = profiles.map { it.uid }.toSet()
                showCustomImportDialog = false
                onImportFromClipboard()
            },
            onImportRaw = { rawText ->
                pendingSelectNewAfterImport = profiles.map { it.uid }.toSet()
                showCustomImportDialog = false
                onImportConfigsRaw(rawText)
            }
        )
    }

    // 3. Method Picker Bottom Sheet
    if (showVectorSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showVectorSheet = false },
            sheetState = sheetState,
            containerColor = p.surfaceBg,
            contentColor = p.textPrimary,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .padding(bottom = 18.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Text("انتخاب متدهای اسکن", color = p.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 14.5.sp)
                            Text(
                                text = if (selectedVectorIds.isEmpty()) "همه ${vectors.size} متد به ترتیب کامل اسکن می‌شوند" else "${selectedVectorIds.size} متد انتخاب شده", // ALAN_V290_HOTFIX:no_prio_sheet
                                color = p.textMuted,
                                fontSize = 10.5.sp
                            )
                        }
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 34.dp, onClick = { showVectorSheet = false })
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .then(if (selectedVectorIds.isEmpty()) Modifier.alanNeuInset(cornerRadius = 11.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 11.dp))
                                .clickable { selectedVectorIds.clear() }
                        ) {
                            Text("همه متدها", color = if (selectedVectorIds.isEmpty()) p.accentGold else p.textSecondary, fontWeight = FontWeight.ExtraBold, fontSize = 10.5.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.2f)
                                .height(36.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable {
                                    selectedVectorIds.clear() // ALAN_V300:lab_new_preset
                                    selectedVectorIds.addAll(listOf("VEC-31", "VEC-31B", "VEC-31H", "VEC-30", "VEC-29"))
                                }
                        ) {
                            Text("۵ متد جدید", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 10.5.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable {
                                    selectedVectorIds.clear()
                                    selectedVectorIds.addAll(listOf("VEC-27", "VEC-24", "VEC-17", "VEC-20", "VEC-23", "VEC-11"))
                                }
                        ) {
                            Text("بدون OOB", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 10.5.sp)
                        }
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        vectors.forEach { vSpec ->
                            val picked = vSpec.id in selectedVectorIds
                            val isNew = vSpec.id in setOf("VEC-31", "VEC-31B", "VEC-31H", "VEC-30", "VEC-29") // ALAN_V300:new_badge
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (picked) Modifier.alanNeuInset(cornerRadius = 13.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 13.dp))
                                    .clickable {
                                        if (picked) selectedVectorIds.remove(vSpec.id) else selectedVectorIds.add(vSpec.id)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                LtrContent {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = vSpec.id,
                                            color = if (picked) p.accentGold else if (isNew) p.emerald else p.textPrimary,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.sp
                                        )
                                        Text(
                                            text = vSpec.name.substringAfter("—").trim(),
                                            color = p.textSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (picked) p.accentGold else Color.Transparent)
                                ) {
                                    if (picked) Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .alanLiquidGlass(highlighted = true, cornerRadius = 13.dp)
                            .clickable { showVectorSheet = false }
                    ) {
                        Text("تایید انتخاب متدها", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScannerMultiConfigPickerSheet(
    profiles: List<ProfileItem>,
    initialSelected: List<Int>,
    onDismiss: () -> Unit,
    onOpenCustomImport: () -> Unit,
    onConfirm: (List<Int>) -> Unit
) {
    val p = LocalAlanPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var search by remember { mutableStateOf("") }
    var groupFilter by remember { mutableStateOf("ALL") }
    val picked = remember { mutableStateListOf<Int>().apply { addAll(initialSelected) } }

    val groups = remember(profiles) {
        profiles.map { it.groupName.trim().ifBlank { "دستی" } }.distinct()
    }

    val filtered = remember(profiles, search, groupFilter) {
        val q = search.trim().lowercase(Locale.ROOT)
        profiles.mapIndexedNotNull { idx, item ->
            val grp = item.groupName.trim().ifBlank { "دستی" }
            val grpOk = groupFilter == "ALL" || grp.equals(groupFilter, ignoreCase = true)
            val txtOk = q.isEmpty() || "${item.name} ${item.host} ${item.protocol} $grp".lowercase(Locale.ROOT).contains(q)
            if (grpOk && txtOk) idx to item else null
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surfaceBg,
        contentColor = p.textPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                verticalArrangement = Arrangement.spacedBy(9.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .padding(bottom = 18.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text("انتخاب چند کانفیگ برای اسکن متد", color = p.textPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        Text("${picked.size} از ${profiles.size} کانفیگ انتخاب شده", color = p.emerald, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                    AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 34.dp, onClick = onDismiss)
                }

                AlanSheetTextField("جستجو در نام، آدرس یا پروتکل...", search, { search = it }, ltr = false)

                // Quick Batch Controls
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(33.dp)
                            .alanGlassCard(cornerRadius = 10.dp)
                            .clickable {
                                filtered.forEach { (idx, _) -> if (idx !in picked) picked.add(idx) }
                            }
                    ) {
                        Text("انتخاب همه", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(33.dp)
                            .alanGlassCard(cornerRadius = 10.dp)
                            .clickable {
                                picked.clear()
                                filtered.filter { it.second.pingMs > 0 }.forEach { picked.add(it.first) }
                            }
                    ) {
                        Text("فقط سالم‌ها", color = p.emerald, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(0.85f)
                            .height(33.dp)
                            .alanNeuInset(cornerRadius = 10.dp)
                            .clickable { picked.clear() }
                    ) {
                        Text("پاک کردن", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.1f)
                            .height(33.dp)
                            .alanLiquidGlass(highlighted = true, cornerRadius = 10.dp)
                            .clickable { onOpenCustomImport() }
                    ) {
                        Text("+ لینک دلخواه", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
                    }
                }

                if (groups.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        (listOf("ALL") + groups).forEach { grp ->
                            val sel = groupFilter == grp
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(29.dp)
                                    .then(if (sel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp) else Modifier.alanNeuInset(cornerRadius = 9.dp))
                                    .clickable { groupFilter = grp }
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text(
                                    text = if (grp == "ALL") "همه گروه‌ها" else grp,
                                    color = if (sel) p.accentGold else p.textSecondary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 310.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (filtered.isEmpty()) {
                        Text(
                            text = "کانفیگی یافت نشد؛ از «+ لینک دلخواه» مستقیم وارد کنید.",
                            color = p.textMuted,
                            fontSize = 11.5.sp,
                            modifier = Modifier.padding(14.dp)
                        )
                    } else {
                        filtered.forEach { (origIdx, item) ->
                            val isSel = origIdx in picked
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (isSel) Modifier.alanNeuInset(cornerRadius = 12.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 12.dp))
                                    .clickable {
                                        if (isSel) picked.remove(origIdx) else picked.add(origIdx)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    LtrContent {
                                        Text(
                                            text = item.name,
                                            color = if (isSel) p.emerald else p.textPrimary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    LtrContent {
                                        Text(
                                            text = "${item.protocol} • ${item.host}:${item.port}" + if (item.pingMs > 0) " • ${item.pingMs}ms" else "",
                                            color = p.textMuted,
                                            fontSize = 9.8.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (isSel) p.accentGold else Color.Transparent)
                                ) {
                                    if (isSel) Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .alanLiquidGlass(highlighted = true, cornerRadius = 13.dp)
                        .clickable { onConfirm(picked.toList()) }
                ) {
                    Text(
                        text = "تایید انتخاب (${picked.size} کانفیگ)",
                        color = p.accentGold,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ScannerCustomConfigsImportDialog(
    onDismiss: () -> Unit,
    onPasteFromClipboard: () -> Unit,
    onImportRaw: (String) -> Unit
) {
    val p = LocalAlanPalette.current
    var rawLinks by remember { mutableStateOf("") }

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = p.surfaceBg,
                shadowElevation = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(11.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("ورود کانفیگ دلخواه به اسکنر", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                            Text("یک یا چند لینک وارد کنید تا مستقیم در صف اسکن قرار گیرند", color = p.textMuted, fontSize = 10.sp)
                        }
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                    }

                    AlanSheetTextField(
                        label = "لینک‌های vless / vmess / trojan / ss / socks5 / Base64...",
                        value = rawLinks,
                        onValueChange = { rawLinks = it },
                        ltr = true,
                        singleLine = false
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .alanGlassCard(cornerRadius = 11.dp)
                                .clickable { onPasteFromClipboard() }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(Icons.Outlined.ContentPaste, null, tint = p.accentGold, modifier = Modifier.size(15.dp))
                                Text("از کلیپ‌بورد", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                            }
                        }

                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.25f)
                                .height(40.dp)
                                .alanLiquidGlass(highlighted = true, cornerRadius = 11.dp)
                                .clickable {
                                    if (rawLinks.isNotBlank()) onImportRaw(rawLinks.trim())
                                }
                        ) {
                            Text("افزودن به صف اسکن", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun DirectDnsMethodPickerDialog(
    chainEnabled: Boolean,
    selectedVectorId: String,
    onDismiss: () -> Unit,
    onToggleChain: (Boolean) -> Unit,
    onSelectVector: (String) -> Unit
) {
    val p = LocalAlanPalette.current
    val directCandidates = remember {
        listOf(
            "VEC-26" to "Fast-Path Offload (پیشنهادی برای فیسبوک و سایت‌های فیلتر)",
            "VEC-11" to "Micro-Fragment 5-16B (عبور همه‌کاره روی خطوط سخت)",
            "VEC-27" to "RFC 4-Record + PMTU Guard (بدون OOB)",
            "VEC-24" to "CWND Pacer 4-Record (پایدار روی موبایل)",
            "VEC-17" to "DotSplit 3-Record (سازگار با CDN و Meta)",
            "VEC-23" to "Chameleon Interleave (بدون OOB)",
            "VEC-13" to "Rapid Fragment 12-28B (سریع و سبک)",
            "VEC-20" to "Dot-Fibonacci 7-Record",
            "VEC-19" to "Mid-SNI 2-Record"
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surfaceBg,
        shape = RoundedCornerShape(22.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "متد مستقل تونل DNS دایرکت",
                    color = p.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp
                )
                Text(
                    text = "کاملاً جدا از متد VPN • همراه با بلاک خودکار QUIC (UDP 443) برای عبور فیسبوک و مرورگر",
                    color = p.textMuted,
                    fontSize = 10.5.sp,
                    lineHeight = 16.sp
                )
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanNeuInset(cornerRadius = 12.dp, accented = chainEnabled)
                        .clickable { onToggleChain(!chainEnabled) }
                        .padding(horizontal = 11.dp, vertical = 9.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "زنجیره ضد-DPI بدون سرور (TCP)",
                            color = if (chainEnabled) p.emerald else p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 11.5.sp
                        )
                        Text(
                            text = if (chainEnabled) "فعال — ترافیک TCP فیلترشکن بدون سرور + مسدودسازی QUIC" else "خاموش — فقط تغییر DNS (برای سایت‌های غیرفیلتر)",
                            color = p.textMuted,
                            fontSize = 9.5.sp
                        )
                    }
                    AlanPillSwitch(checked = chainEnabled, onCheckedChange = { onToggleChain(it) })
                }

                directCandidates.forEach { (vid, desc) ->
                    val active = selectedVectorId.equals(vid, ignoreCase = true)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (active) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 12.dp, accentBorderColor = p.accentGold)
                                else Modifier.alanGlassCard(cornerRadius = 12.dp)
                            )
                            .clickable { onSelectVector(vid) }
                            .padding(horizontal = 11.dp, vertical = 9.dp)
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            LtrContent {
                                Text(
                                    text = vid,
                                    color = if (active) p.accentGold else p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp
                                )
                            }
                            Text(
                                text = desc,
                                color = p.textSecondary,
                                fontSize = 9.8.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (active) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .alanNeuInset(cornerRadius = 7.dp, accented = true)
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                Text("فعال", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 9.5.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("بستن", color = p.accentGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun HomeSubAutoPickerDialog( // ALAN_V300:upgraded_sub_picker
    profiles: List<ProfileItem>,
    subscriptions: List<SubscriptionItem>,
    selectedGroup: String,
    cloudServerCount: Int = 12,
    applyDpi: Boolean,
    onDismiss: () -> Unit,
    onSelectCloudRepo: (connectNow: Boolean) -> Unit = {},
    onSelectGroupOnly: (String) -> Unit,
    onConnectAutoInGroup: (String) -> Unit,
    onOpenManualConfigs: () -> Unit = {}
) {
    val p = LocalAlanPalette.current
    val groupCounts = remember(profiles, subscriptions) {
        val map = LinkedHashMap<String, Int>()
        subscriptions.forEach { s ->
            val n = s.title.trim()
            if (n.isNotEmpty()) map[n] = 0
        }
        profiles.forEach { pr ->
            val g = pr.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true)) "دستی" else it }
            map[g] = (map[g] ?: 0) + 1
        }
        map.entries.filter { it.value > 0 }.map { it.key to it.value }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.surfaceBg,
        shape = RoundedCornerShape(22.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "اتصال خودکار بر اساس اشتراک (Sub)",
                    color = p.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.5.sp
                )
                Text(
                    text = "اشتراک پیش‌فرض برای دکمه «بهترین کانفیگ من» و اتصال خودکار روی مخزن شخصی را انتخاب کنید",
                    color = p.textMuted,
                    fontSize = 10.5.sp
                )
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Cloud Public Sub Option at top
                val isCloudSel = selectedGroup == "__CLOUD_REPO__"
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isCloudSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 13.dp, accentBorderColor = p.emerald)
                            else Modifier.alanGlassCard(cornerRadius = 13.dp)
                        )
                        .clickable { onSelectCloudRepo(false) }
                        .padding(horizontal = 11.dp, vertical = 9.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "مخزن عمومی ابری (Alan Cloud Sub)",
                            color = if (isCloudSel) p.emerald else p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "$cloudServerCount سرور",
                            color = p.emerald,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .alanNeuInset(cornerRadius = 9.dp, accented = isCloudSel)
                                .clickable { onSelectCloudRepo(false) }
                        ) {
                            Text(
                                text = if (isCloudSel) "ساب فعال" else "انتخاب مخزن عمومی",
                                color = if (isCloudSel) p.emerald else p.textPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.2.sp
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.25f)
                                .height(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(p.emerald)
                                .clickable { onSelectCloudRepo(true) }
                        ) {
                            Text(
                                text = "اتصال هوشمند ابری",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 10.2.sp
                            )
                        }
                    }
                }

                val allOptions = listOf("ALL" to profiles.size) + groupCounts
                allOptions.forEach { (grpKey, cnt) ->
                    val isSel = selectedGroup.equals(grpKey, ignoreCase = true) ||
                        (grpKey == "ALL" && selectedGroup.isBlank())
                    val label = if (grpKey == "ALL") "کل مخزن شخصی (همه اشتراک‌ها)" else grpKey
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (isSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 13.dp, accentBorderColor = p.accentGold)
                                else Modifier.alanGlassCard(cornerRadius = 13.dp)
                            )
                            .clickable { onSelectGroupOnly(grpKey) }
                            .padding(horizontal = 11.dp, vertical = 9.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = label,
                                color = if (isSel) p.accentGold else p.textPrimary,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$cnt کانفیگ",
                                color = p.textMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(32.dp)
                                    .alanNeuInset(cornerRadius = 9.dp, accented = isSel)
                                    .clickable { onSelectGroupOnly(grpKey) }
                            ) {
                                Text(
                                    text = if (isSel) "انتخاب‌شده" else "تنظیم پیش‌فرض",
                                    color = if (isSel) p.accentGold else p.textPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.2.sp
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1.25f)
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(p.emerald)
                                    .clickable { onConnectAutoInGroup(grpKey) }
                            ) {
                                Text(
                                    text = if (applyDpi) "اتصال خودکار + ضد-DPI" else "اتصال خودکار خالص",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.2.sp
                                )
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onOpenManualConfigs) {
                Text("انتخاب تک کانفیگ", color = p.emerald, fontWeight = FontWeight.Bold)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("بستن", color = p.accentGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

// ALAN_V300:sub_location_and_full_ip_dialogs
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectedSubLocationAndConfigSheet(
    subTitle: String,
    profiles: List<ProfileItem>,
    activeIdx: Int,
    applyDpi: Boolean,
    onDismiss: () -> Unit,
    onOpenIpDetails: () -> Unit,
    onSelectProfile: (Int) -> Unit,
    onConnectBestInSub: () -> Unit,
    onSwitchSub: () -> Unit
) {
    val p = LocalAlanPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var countryFilter by remember { mutableStateOf("ALL") }
    var protoFilter by remember { mutableStateOf("ALL") }

    val subProfiles = remember(profiles, subTitle) {
        profiles.mapIndexedNotNull { idx, pr ->
            val g = pr.groupName.trim().let { if (it.isEmpty() || it.equals("Manual", true) || it.equals("Default", true)) "دستی" else it }
            if (subTitle.equals("ALL", true) || g.equals(subTitle, true)) idx to pr else null
        }
    }
    val countries = remember(subProfiles) {
        subProfiles.map { it.second.countryCode to "${it.second.flagEmoji} ${it.second.countryName}" }
            .distinctBy { it.first }
    }
    val protos = remember(subProfiles) {
        subProfiles.map { it.second.protocol.uppercase(Locale.US) }.distinct()
    }
    val filtered = remember(subProfiles, countryFilter, protoFilter) {
        subProfiles.filter { (_, pr) ->
            val cOk = countryFilter == "ALL" || pr.countryCode.equals(countryFilter, true)
            val pOk = protoFilter == "ALL" || pr.protocol.equals(protoFilter, true)
            cOk && pOk
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surfaceBg,
        contentColor = p.textPrimary,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .padding(bottom = 18.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (subTitle.equals("ALL", true)) "سرورها و پروتکل‌های همه اشتراک‌ها" else "موقعیت و پروتکل ساب: $subTitle",
                            color = p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${subProfiles.size} کانفیگ در ${countries.size} کشور • ${protos.joinToString(" / ").ifBlank { "—" }}",
                            color = p.textMuted,
                            fontSize = 10.sp
                        )
                    }
                    AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(36.dp)
                            .alanLiquidGlass(highlighted = true, cornerRadius = 11.dp, accentBorderColor = p.emerald)
                            .clickable { onConnectBestInSub() }
                    ) {
                        Text(
                            text = if (applyDpi) "بهترینِ این ساب + DPI" else "بهترینِ این ساب",
                            color = p.emerald,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 10.2.sp
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(0.85f)
                            .height(36.dp)
                            .alanGlassCard(cornerRadius = 11.dp)
                            .clickable { onOpenIpDetails() }
                    ) {
                        Text("اطلاعات کامل IP", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 10.2.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(0.75f)
                            .height(36.dp)
                            .alanNeuInset(cornerRadius = 11.dp)
                            .clickable { onSwitchSub() }
                    ) {
                        Text("تغییر ساب", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 10.2.sp)
                    }
                }

                if (countries.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        (listOf("ALL" to "همه کشورها") + countries).forEach { (cc, lbl) ->
                            val sel = countryFilter == cc
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(30.dp)
                                    .then(if (sel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp) else Modifier.alanNeuInset(cornerRadius = 9.dp))
                                    .clickable { countryFilter = cc }
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text(lbl, color = if (sel) p.accentGold else p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                            }
                        }
                    }
                }

                if (protos.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    ) {
                        (listOf("ALL") + protos).forEach { pr ->
                            val sel = protoFilter == pr
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(28.dp)
                                    .then(if (sel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 8.dp, accentBorderColor = p.emerald) else Modifier.alanNeuInset(cornerRadius = 8.dp))
                                    .clickable { protoFilter = pr }
                                    .padding(horizontal = 9.dp)
                            ) {
                                Text(
                                    text = if (pr == "ALL") "همه پروتکل‌ها" else pr,
                                    color = if (sel) p.emerald else p.textSecondary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.8.sp
                                )
                            }
                        }
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 290.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    if (filtered.isEmpty()) {
                        Text("کانفیگی در این اشتراک پیدا نشد.", color = p.textMuted, fontSize = 11.sp, modifier = Modifier.padding(14.dp))
                    } else {
                        filtered.forEach { (origIdx, item) ->
                            val isSel = origIdx == activeIdx
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (isSel) Modifier.alanNeuInset(cornerRadius = 13.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 13.dp))
                                    .clickable { onSelectProfile(origIdx) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${item.flagEmoji} ${item.name}",
                                        color = if (isSel) p.accentGold else p.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.8.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    LtrContent {
                                        Text(
                                            text = "${item.protocol} • ${item.cachedVectorId.ifBlank { item.preferredVectorId }} • ${item.host}:${item.port}",
                                            color = p.textMuted,
                                            fontSize = 9.6.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                LtrContent {
                                    Text(
                                        text = if (item.pingMs > 0) "${item.pingMs}ms" else item.countryCode,
                                        color = if (item.pingMs in 1..350) p.emerald else p.accentGold,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 10.5.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullIpDetailsDialog(
    telemetry: TelemetrySnapshot,
    settings: EngineSettings,
    activeSubLabel: String,
    onDismiss: () -> Unit
) {
    val p = LocalAlanPalette.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var loading by remember { mutableStateOf(true) }
    var details by remember { mutableStateOf(FullIpDetails()) }
    var copiedIp by remember { mutableStateOf(false) }

    fun triggerFetch() {
        loading = true
        copiedIp = false
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                TunnelStreamVerifier.fetchFullIpDetails(
                    httpPort = settings.httpPort,
                    useProxy = telemetry.isConnected
                )
            }
            details = res
            loading = false
        }
    }

    LaunchedEffect(Unit) { triggerFetch() }

    val displayCode = when {
        details.ok && details.countryCode != "UN" -> details.countryCode
        telemetry.countryCode.isNotBlank() && telemetry.countryCode != "UN" -> telemetry.countryCode
        else -> "UN"
    }
    val flagSpec = remember(displayCode) { CountryPaletteRegistry.resolveByCode(displayCode) }
    val shownIp = if (details.ok && details.ip != "—") details.ip else telemetry.egressIp

    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = p.surfaceBg,
                shadowElevation = 16.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .alanGlassCard(highlighted = telemetry.isConnected, cornerRadius = 16.dp)
                    ) {
                        Canvas(modifier = Modifier.matchParentSize()) {
                            val stripes = flagSpec.stripeColors
                            val sh = size.height / stripes.size.toFloat()
                            stripes.forEachIndexed { idx, argb ->
                                drawRect(
                                    color = Color(argb).copy(alpha = 0.48f),
                                    topLeft = Offset(0f, idx * sh),
                                    size = Size(size.width, sh + 1f)
                                )
                            }
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0.00f to Color.Transparent,
                                    0.40f to p.surfaceBg.copy(alpha = 0.28f),
                                    0.65f to p.surfaceBg.copy(alpha = 0.80f),
                                    1.00f to p.surfaceBg.copy(alpha = 0.95f)
                                )
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 13.dp, vertical = 12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${flagSpec.flagEmoji}  ${if (details.ok) details.countryNameFa else telemetry.countryName}",
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp
                                )
                                Text(
                                    text = if (telemetry.isConnected) "خروجی تونل فعال (${flagSpec.code})" else "آی‌پی مستقیم اینترنت فعلی (${flagSpec.code})",
                                    color = if (telemetry.isConnected) p.emerald else p.accentGold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.2.sp
                                )
                            }
                            AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanNeuInset(cornerRadius = 13.dp, accented = true)
                            .clickable {
                                if (shownIp.isNotBlank() && shownIp != "—") {
                                    clipboard.setText(AnnotatedString(shownIp))
                                    copiedIp = true
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Column {
                            Text("آدرس IP عمومی", color = p.textMuted, fontSize = 9.8.sp)
                            LtrContent {
                                Text(
                                    text = if (loading) "در حال استعلام زنده..." else shownIp,
                                    color = p.emerald,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 14.sp
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .alanGlassCard(cornerRadius = 8.dp)
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Icon(Icons.Outlined.ContentCopy, null, tint = p.accentGold, modifier = Modifier.size(13.dp))
                            Text(
                                text = if (copiedIp) "کپی شد ✓" else "کپی",
                                color = if (copiedIp) p.emerald else p.accentGold,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        }
                    }

                    val rows = listOf(
                        "کشور (لاتین)" to if (loading) "..." else "${details.countryNameEn} (${details.countryCode})",
                        "شهر و استان" to if (loading) "..." else "${details.city} • ${details.region}",
                        "سرویس‌دهنده (ISP)" to if (loading) "..." else details.isp,
                        "سازمان / ASN" to if (loading) "..." else "${details.asn} • ${details.org}",
                        "منطقه زمانی" to if (loading) "..." else details.timezone,
                        "مختصات" to if (loading) "..." else details.coordinates,
                        "اشتراک فعال (ساب)" to activeSubLabel,
                        "پروتکل و متد" to "${telemetry.activeProtocol} • ${telemetry.activeVectorId}",
                        "پینگ و آپتایم" to "${if (telemetry.pingMs > 0) "${telemetry.pingMs}ms" else "—"} • ${telemetry.uptimeLabel}",
                        "منبع استعلام" to if (loading) "..." else details.source
                    )

                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        if (!loading && !details.ok && details.error.isNotBlank()) {
                            Text(details.error, color = p.danger, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        }
                        rows.forEach { (k, v) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alanGlassCard(cornerRadius = 11.dp)
                                    .padding(horizontal = 11.dp, vertical = 7.dp)
                            ) {
                                Text(k, color = p.textMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.width(8.dp))
                                LtrContent {
                                    Text(
                                        text = v,
                                        color = p.textPrimary,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .alanGlassCard(cornerRadius = 12.dp)
                                .clickable { triggerFetch() }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(Icons.Outlined.Refresh, null, tint = p.emerald, modifier = Modifier.size(15.dp))
                                Text("بروزرسانی", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                            }
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .alanLiquidGlass(highlighted = true, cornerRadius = 12.dp)
                                .clickable { onDismiss() }
                        ) {
                            Text("بستن", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }
    }
}

