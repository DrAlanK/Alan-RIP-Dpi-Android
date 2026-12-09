package com.alan.ripdpi.ui

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UnfoldLess
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.Icon
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.alan.ripdpi.model.APP_NAME
import com.alan.ripdpi.model.APP_VERSION
import kotlin.math.hypot
import kotlin.math.roundToInt

private data class GlassNavSpec(
    val index: Int,
    val title: String,
    val icon: ImageVector
)

@Composable
fun AlanMainScreen(
    controller: AlanEngineController = remember { DemoAlanEngineController() },
    @Suppress("UNUSED_PARAMETER") initialDarkTheme: Boolean = true
) {
    val settings by controller.settings.collectAsState()
    val darkTheme = settings.darkTheme
    var currentTab by rememberSaveable(settings.lastActiveTab) {
        mutableIntStateOf(settings.lastActiveTab.coerceIn(0, 7))
    }
    var forcedScannerTarget by remember { mutableStateOf<Int?>(null) }
    var forcedScannerTargets by remember { mutableStateOf<List<Int>>(emptyList()) }
    var showSplitTunnelDialog by remember { mutableStateOf(false) }

    // Secret 5-tap trigger on ALAN-RIP-DPI pill for Hardware & 20-Min Memory Guard Panel
    var secretTapCount by remember { mutableIntStateOf(0) }
    var lastSecretTapMs by remember { mutableLongStateOf(0L) }
    var showHardwarePanel by remember { mutableStateOf(false) }

    // Magnetic Floating Liquid Glass Orb + Detached Draggable/Resizable Sidebar
    var glassDockExpanded by rememberSaveable { mutableStateOf(false) }
    var glassDockCompact by rememberSaveable { mutableStateOf(false) }
    var dockHeightFraction by rememberSaveable { mutableFloatStateOf(0.56f) }
    var isOrbDockedInHeader by rememberSaveable { mutableStateOf(true) }
    var freePosX by rememberSaveable { mutableFloatStateOf(-1f) }
    var freePosY by rememberSaveable { mutableFloatStateOf(-1f) }
    var isDraggingOrb by remember { mutableStateOf(false) }

    val telemetry by controller.telemetry.collectAsStateWithLifecycle()
    val connectionStages by controller.connectionStages.collectAsState()
    val liveVectorProbes by controller.liveVectorProbes.collectAsState()
    val profiles by controller.profiles.collectAsState()
    val scanRows by controller.scanRows.collectAsStateWithLifecycle()
    val scanState by controller.scanState.collectAsStateWithLifecycle()
    val subscriptions by controller.subscriptions.collectAsState()
    val logs by controller.logs.collectAsStateWithLifecycle()
    val isFindingBestMethod by controller.isFindingBestMethod.collectAsState()
    val autoMethodStatus by controller.autoMethodStatus.collectAsState()
    val cleanIpHits by controller.cleanIpHits.collectAsState()
    val cleanIpState by controller.cleanIpState.collectAsState()
    val cleanIpLogs by controller.cleanIpLogs.collectAsState()
    val scannerPrefs by controller.scannerPrefs.collectAsState()
    val availableRepoLocations by controller.availableRepoLocations.collectAsState()
    val repoScanReport by controller.repoScanReport.collectAsState()
    val dohServers by controller.dohServers.collectAsState()
    val dohScanState by controller.dohScanState.collectAsState()
    val installedApps by controller.installedApps.collectAsState()
    val hardwareHealth by controller.hardwareHealth.collectAsStateWithLifecycle()
    val appUpdateInfo by controller.appUpdateInfo.collectAsStateWithLifecycle()
    val cloudRepoSpeedRows by controller.cloudRepoSpeedRows.collectAsStateWithLifecycle()
    val cloudRepoSpeedState by controller.cloudRepoSpeedState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) controller.setAppForeground(true)
            else if (event == Lifecycle.Event.ON_STOP) controller.setAppForeground(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val vectors = remember(controller) { controller.getVectors() }

    val selectTab: (Int) -> Unit = { idx ->
        currentTab = idx
        controller.updateSettings(mapOf("lastActiveTab" to idx))
    }

    BackHandler(enabled = currentTab != 0) {
        selectTab(0)
    }

    AlanCyberTheme(darkTheme = darkTheme) {
        val p = LocalAlanPalette.current
        val isRtl = AlanI18n.lang != "en"

        val navItems = remember {
            listOf(
                GlassNavSpec(0, "خانه", Icons.Outlined.Home),
                GlassNavSpec(1, "کانفیگ", Icons.Outlined.Description),
                GlassNavSpec(2, "متدها", Icons.Outlined.Speed),
                GlassNavSpec(3, "IP / DNS", Icons.Outlined.Radar),
                GlassNavSpec(4, "تنظیمات", Icons.Outlined.Settings),
                GlassNavSpec(5, "Xray", Icons.Outlined.Tune),
                GlassNavSpec(6, "لاگ", Icons.Outlined.Terminal),
                GlassNavSpec(7, "درباره", Icons.Outlined.Info)
            )
        }
        val activeNav = navItems.firstOrNull { it.index == currentTab } ?: navItems.first()

        // Soft static ambient glow behind Liquid Glass surfaces (0% ongoing CPU!)
        val ambientTopCol = remember(darkTheme, telemetry.isConnected) {
            if (telemetry.isConnected) {
                p.emerald.copy(alpha = if (darkTheme) 0.14f else 0.10f)
            } else {
                p.accentGold.copy(alpha = if (darkTheme) 0.065f else 0.05f)
            }
        }
        val ambientBottomCol = remember(darkTheme) {
            if (darkTheme) Color(0xFF38BDF8).copy(alpha = 0.08f) else Color(0xFF60A5FA).copy(alpha = 0.09f)
        }

        CompositionLocalProvider(
            LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(p.rootBg)
                    .drawBehind {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(ambientTopCol, Color.Transparent),
                                center = Offset(size.width * 0.5f, size.height * 0.18f),
                                radius = size.width * 0.72f
                            ),
                            radius = size.width * 0.72f,
                            center = Offset(size.width * 0.5f, size.height * 0.18f)
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(ambientBottomCol, Color.Transparent),
                                center = Offset(size.width * 0.18f, size.height * 0.84f),
                                radius = size.width * 0.65f
                            ),
                            radius = size.width * 0.65f,
                            center = Offset(size.width * 0.18f, size.height * 0.84f)
                        )
                    }
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                val density = LocalDensity.current
                val rootWidthDp = maxWidth
                val rootHeightDp = maxHeight
                val containerWidthPx = with(density) { rootWidthDp.toPx() }
                val containerHeightPx = with(density) { rootHeightDp.toPx() }
                val topBarHPadPx = with(density) { 14.dp.toPx() }
                val topBarVPadPx = with(density) { 9.dp.toPx() }
                val marginPx = with(density) { 8.dp.toPx() }
                val orbSizeDp = 42.dp
                val orbSizePx = with(density) { orbSizeDp.toPx() }
                val snapRadiusPx = with(density) { 60.dp.toPx() }

                // Exact physical coordinates of the Header Corner Magnetic Cradle (next to ALAN-RIP-DPI)
                val headerSlotX = if (isRtl) {
                    (containerWidthPx - topBarHPadPx - orbSizePx).coerceAtLeast(marginPx)
                } else {
                    topBarHPadPx
                }
                val headerSlotY = topBarVPadPx

                val maxOrbX = (containerWidthPx - orbSizePx - marginPx).coerceAtLeast(marginPx)
                val maxOrbY = (containerHeightPx - orbSizePx - marginPx).coerceAtLeast(marginPx)

                val curOrbX = if (isOrbDockedInHeader || freePosX < 0f) headerSlotX else freePosX.coerceIn(marginPx, maxOrbX)
                val curOrbY = if (isOrbDockedInHeader || freePosY < 0f) headerSlotY else freePosY.coerceIn(marginPx, maxOrbY)
                val distToSlot = hypot((curOrbX - headerSlotX).toDouble(), (curOrbY - headerSlotY).toDouble()).toFloat()
                val nearHeaderSlot = distToSlot <= snapRadiusPx

                // 1. Main Screen Structure
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        // Start: Magnetic Corner Cradle (Old Hamburger Slot) + Liquid Glass ALAN-RIP-DPI Pill
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(orbSizeDp)
                                    .then(
                                        when {
                                            // Docked & Expanded: solid opaque button matching top bar EN/Theme obsidian tone
                                            isOrbDockedInHeader && !isDraggingOrb && glassDockExpanded -> Modifier
                                                .shadow(elevation = 6.dp, shape = RoundedCornerShape(13.dp), clip = false)
                                                .clip(RoundedCornerShape(13.dp))
                                                .background(if (darkTheme) Color(0xFF171C26) else p.surfaceBg)
                                                .border(
                                                    width = 1.dp,
                                                    color = p.cardBorder,
                                                    shape = RoundedCornerShape(13.dp)
                                                )
                                                .clickable { glassDockExpanded = false }
                                            // Docked & Collapsed: empty transparent slot so the opaque hamburger button sits cleanly with NO circle behind it
                                            isOrbDockedInHeader && !isDraggingOrb -> Modifier
                                            // Detached or Dragging: show magnetic circular drop cradle
                                            else -> Modifier
                                                .alanNeuInset(cornerRadius = 21.dp, accented = isDraggingOrb && nearHeaderSlot)
                                                .border(
                                                    width = if (isDraggingOrb && nearHeaderSlot) 1.8.dp else 1.dp,
                                                    color = if (isDraggingOrb && nearHeaderSlot) p.accentGold else p.accentGold.copy(alpha = 0.25f),
                                                    shape = CircleShape
                                                )
                                                .clickable {
                                                    isOrbDockedInHeader = true
                                                    glassDockExpanded = !glassDockExpanded
                                                }
                                        }
                                    )
                            ) {
                                if (isOrbDockedInHeader && !isDraggingOrb && glassDockExpanded) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "بستن منو",
                                        tint = p.accentGold,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else if (!isOrbDockedInHeader || isDraggingOrb) {
                                    Icon(
                                        imageVector = Icons.Outlined.Menu,
                                        contentDescription = "بازگشت منو",
                                        tint = if (isDraggingOrb && nearHeaderSlot) p.accentGold else p.textMuted.copy(alpha = 0.55f),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }

                            // ALAN-RIP-DPI Liquid Glass Pill (5 quick taps opens Hardware & 20-Min Memory Guard Panel!)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .height(40.dp)
                                    .alanLiquidGlass(cornerRadius = 15.dp)
                                    .clickable {
                                        val now = SystemClock.elapsedRealtime()
                                        secretTapCount = if (now - lastSecretTapMs > 1600L) 1 else secretTapCount + 1
                                        lastSecretTapMs = now
                                        if (secretTapCount >= 5) {
                                            secretTapCount = 0
                                            controller.refreshHardwareHealth()
                                            showHardwarePanel = true
                                        }
                                    }
                                    .padding(horizontal = 13.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                telemetry.isConnected -> p.emerald
                                                telemetry.isConnecting -> p.accentGold
                                                telemetry.uiPhase.equals("ERROR", true) -> p.danger
                                                else -> p.textMuted.copy(alpha = 0.5f)
                                            }
                                        )
                                )
                                LtrContent {
                                    Text(
                                        text = APP_NAME.uppercase(),
                                        color = p.textPrimary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp,
                                        letterSpacing = 0.8.sp
                                    )
                                }
                            }
                        }

                        // End: Tactile Neumorphic EN/FA & Theme Buttons
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(40.dp)
                                    .width(42.dp)
                                    .alanGlassCard(cornerRadius = 13.dp)
                                    .clickable {
                                        AlanI18n.lang = if (AlanI18n.lang == "fa") "en" else "fa"
                                    }
                            ) {
                                LtrContent {
                                    Text(
                                        text = if (AlanI18n.lang == "fa") "EN" else "FA",
                                        color = p.textPrimary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            AlanNeuIconButton(
                                icon = if (darkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                                tint = p.accentGold,
                                size = 40.dp,
                                onClick = { controller.updateSettings(mapOf("darkTheme" to !darkTheme)) }
                            )
                        }
                    }

                    // Active Tab Body
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        when (currentTab) {
                            0 -> HomeTabScreen(
                                telemetry = telemetry,
                                connectionStages = connectionStages,
                                liveVectorProbes = liveVectorProbes,
                                profiles = profiles,
                                settings = settings,
                                availableRepoLocations = availableRepoLocations,
                                repoScanReport = repoScanReport,
                                subscriptions = subscriptions,
                                dohServers = dohServers,
                                dohScanState = dohScanState,
                                onToggleConnection = { controller.toggleConnection() },
                                onActivateAutoMode = { connectNow ->
                                    controller.activateAutoModeAndConnect(connectNow)
                                },
                                onConnectBestUserConfig = { applyDpi ->
                                    controller.connectBestUserConfig(applyDpi, "ALL")
                                },
                                onToggleApplyDpiOnUserAuto = { enabled ->
                                    controller.updateSettings(mapOf("applyDpiOnUserAuto" to enabled))
                                },
                                onSelectAutoRepoCountry = { code, reconnect ->
                                    controller.selectAutoRepoCountry(code, reconnect)
                                },
                                onRefreshAutoRepoCatalog = {
                                    controller.refreshAutoRepoCatalog()
                                },
                                onImportFromClipboard = { controller.importFromClipboard() },
                                onSelectProfile = { idx -> controller.selectConfig(idx) },
                                onSetTunnelMode = { mode -> controller.setTunnelOperationMode(mode) },
                                onOpenSplitTunnelDialog = { showSplitTunnelDialog = true },
                                onOpenDohScanner = { selectTab(3) },
                                onReconnect = { controller.reconnectActiveTunnel() },
                                onPingActiveTarget = { controller.pingActiveTarget() },
                                cloudRepoSpeedRows = cloudRepoSpeedRows,
                                cloudRepoSpeedState = cloudRepoSpeedState,
                                onSelectAutoTransport = { tr -> controller.updateSettings(mapOf("preferredAutoTransport" to tr)) },
                                onStartCloudRepoSpeedTest = { cFilter, tFilter -> controller.startCloudRepoSpeedTest(cFilter, tFilter) },
                                onStopCloudRepoSpeedTest = { controller.stopCloudRepoSpeedTest() },
                                onConnectCloudRepoSpeedRow = { row -> controller.connectCloudRepoSpeedRow(row) }
                            )
                            1 -> ProfilesTabScreen(
                                profiles = profiles,
                                subscriptions = subscriptions,
                                vectors = vectors,
                                applyDpiOnUserAuto = settings.applyDpiOnUserAuto,
                                onToggleApplyDpiOnUserAuto = { enabled ->
                                    controller.updateSettings(mapOf("applyDpiOnUserAuto" to enabled))
                                },
                                onConnectBestUserConfig = { applyDpi, grp ->
                                    controller.connectBestUserConfig(applyDpi, grp)
                                    selectTab(0)
                                },
                                onSendAllToDpiLab = {
                                    controller.sendAllConfigsToDpiLab(true, false)
                                    selectTab(2)
                                },
                                onSelectConfig = { idx -> controller.selectConfig(idx) },
                                onImportFromClipboard = { controller.importFromClipboard() },
                                onImportConfigsRaw = { rawText -> controller.importConfigs(rawText) },
                                onImportQrPayload = { qrPayload -> controller.importQrPayload(qrPayload) },
                                onHuntBest = {
                                    controller.activateAutoModeAndConnect(true)
                                    selectTab(0)
                                },
                                onQuickPingAll = { controller.quickPingConfigs() },
                                onRealTunnelPingConfigs = { indices, autoRename ->
                                    controller.realTunnelPingConfigs(indices, autoRename)
                                },
                                onPingSingleConfig = { idx, realPing ->
                                    controller.pingSingleConfig(idx, realPing)
                                },
                                onAutoRenameConfigsWithLocation = { indices ->
                                    controller.autoRenameConfigsWithLocation(indices)
                                },
                                onSortConfigs = { by -> controller.sortConfigs(by) },
                                onDeduplicate = { controller.deduplicateConfigs() },
                                onRemoveDead = { controller.removeDeadConfigs() },
                                onExportVerifiedEarlyData = {
                                    controller.exportConfigs("verified", settings.wsEarlyData.coerceAtLeast(2048))
                                },
                                onShareOrExportSelected = { indices, asBase64 ->
                                    controller.shareOrExportSelectedConfigs(indices, asBase64)
                                },
                                onClearAll = { controller.clearAllConfigs() },
                                onDeleteConfig = { idx -> controller.deleteConfig(idx) },
                                onDeleteSelectedConfigs = { indices ->
                                    controller.deleteSelectedConfigs(indices)
                                },
                                onGetEditable = { idx -> controller.getConfigEditable(idx) },
                                onSaveEditable = { idx, fields -> controller.saveConfigEditable(idx, fields) },
                                onSendToMethodScanner = { idx ->
                                    forcedScannerTarget = idx
                                    forcedScannerTargets = emptyList()
                                    selectTab(2)
                                },
                                onSendMultipleToMethodScanner = { list ->
                                    forcedScannerTarget = null
                                    forcedScannerTargets = list
                                    selectTab(2)
                                },
                                onAddSubscription = { url, title -> controller.addSubscription(url, title) },
                                onRefreshSubscriptions = { controller.refreshSubscriptions() },
                                onRefreshSingleSub = { grp -> controller.refreshSingleSubscription(grp) },
                                onDeleteSubscription = { idx -> controller.deleteSubscription(idx) },
                                onQuickCloneCleanIp = { idx, count ->
                                    controller.quickCloneConfigWithCleanIps(idx, count)
                                },
                                onUpsertSubscriptionsBatch = { rawUrls, title, ua ->
                                    controller.upsertSubscriptionsBatch(rawUrls, title, ua)
                                },
                                onUpdateSubscription = { subId, title, url, ua, autoUpd, enabled ->
                                    controller.updateSubscriptionItem(subId, title, url, ua, autoUpd, enabled)
                                },
                                onRefreshSubById = { subId -> controller.refreshSubscriptionById(subId) },
                                onDeleteSubById = { subId -> controller.deleteSubscriptionById(subId) }
                            )
                            2 -> ScannerTabScreen(
                                profiles = profiles,
                                vectors = vectors,
                                scanRows = scanRows,
                                scanState = scanState,
                                isTunnelConnected = telemetry.isConnected,
                                isTunnelConnecting = telemetry.isConnecting,
                                activeVectorId = telemetry.activeVectorId,
                                activeProfileUid = telemetry.activeProfileUid,
                                activePingMs = telemetry.pingMs,
                                forcedTargetIndex = forcedScannerTarget,
                                forcedTargetIndices = forcedScannerTargets,
                                onConsumedForcedTarget = {
                                    forcedScannerTarget = null
                                    forcedScannerTargets = emptyList()
                                },
                                onStartMultiMethodScan = { scopeMode, indices, autoConn, useCleanIp, selVecs ->
                                    controller.startMultiTargetMethodScan(scopeMode, indices, autoConn, useCleanIp, selVecs)
                                },
                                onStopScan = { controller.stopScanner() },
                                onImportFromClipboard = { controller.importFromClipboard() },
                                onImportConfigsRaw = { rawText -> controller.importConfigs(rawText) },
                                onApplyVectorSingle = { vecId, tIdx, ep ->
                                    controller.applyScannedVector(vecId, tIdx, ep, false)
                                },
                                onApplyVectorAndConnect = { vecId, tIdx, ep ->
                                    controller.applyScannedVector(vecId, tIdx, ep, true)
                                    selectTab(0)
                                }
                            )
                            3 -> CleanIpScannerScreen(
                                profiles = profiles,
                                settings = settings,
                                cleanIpHits = cleanIpHits,
                                cleanIpState = cleanIpState,
                                cleanIpLogs = cleanIpLogs,
                                scannerPrefs = scannerPrefs,
                                onSaveScannerPrefs = { prefs -> controller.saveScannerPrefs(prefs) },
                                dohServers = dohServers,
                                dohScanState = dohScanState,
                                onStartScan = { srcMode, customRanges, port, maxHits ->
                                    controller.startCleanIpScan(srcMode, customRanges, port, maxHits)
                                },
                                onStartUniversalScan = { plat, srcMode, customTargets, portsCsv, customSni, maxHits, gentle, workers, timeoutMs, probes, delayMs ->
                                    controller.startUniversalIpScan(plat, srcMode, customTargets, portsCsv, customSni, maxHits, gentle, workers, timeoutMs, probes, delayMs)
                                },
                                onStartProScan = { opts -> controller.startProCleanIpScan(opts) },
                                onStopScan = { controller.stopCleanIpScan() },
                                onRefreshGithubSubnets = { controller.refreshSubnetsFromGithub() },
                                onUpdateSubnetsUrl = { url ->
                                    controller.updateSettings(mapOf("subnetsRepoUrl" to url))
                                },
                                onApplyOrCloneIps = { ips, targetMode, selIndices, cloneMode, clonesCount ->
                                    controller.applyCleanIpsToTargets(ips, targetMode, selIndices, cloneMode, clonesCount)
                                },
                                onStartDohScan = { domain -> controller.startDohScan(domain) },
                                onStopDohScan = { controller.stopDohScan() },
                                onSelectActiveDoh = { url, connectNow -> controller.selectActiveDoh(url, connectNow) },
                                onAddCustomDohUrls = { raw -> controller.addCustomDohList(raw) },
                                onAddCustomDnsWithScheme = { raw, scheme -> controller.addCustomDohListWithScheme(raw, scheme) }
                            )
                            4 -> GeneralSettingsScreen(
                                settings = settings,
                                vectors = vectors,
                                isFindingBestMethod = isFindingBestMethod,
                                autoMethodStatus = autoMethodStatus,
                                onAutoDetectBestMethod = { controller.autoDetectBestMethod() },
                                onReplaceSettings = { controller.updateSettings(it) },
                                onPatchSettings = { controller.updateSettings(it) },
                                onOpenSplitTunnelDialog = { showSplitTunnelDialog = true },
                                onExportFullBackup = { controller.exportFullBackupJson() },
                                onImportFullBackup = { raw -> controller.importFullBackupJson(raw) }
                            )
                            5 -> XraySettingsScreen(
                                settings = settings,
                                onPatchSettings = { controller.updateSettings(it) },
                                onImportBypassFile = { targetType, rawText, replaceExisting ->
                                    controller.importBypassListFromText(targetType, rawText, replaceExisting)
                                },
                                onClearDnsCache = { controller.clearDnsCache() }
                            )
                            6 -> LogsTabScreen(
                                logs = logs,
                                onClearLogs = { controller.clearLogs() },
                                onExportFullLogs = { controller.exportAllLogsText() }
                            )
                            else -> AboutTabScreen()
                        }
                    }
                }

                // 2. Physical-LTR Magnetic Liquid Glass Assistive Orb + Draggable/Height-Resizable Floating Glass Sidebar
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(
                        contentAlignment = Alignment.TopStart,
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(50f)
                    ) {
                        val dockWidthDp by animateDpAsState(
                            targetValue = if (glassDockCompact) 54.dp else 68.dp,
                            animationSpec = tween(180),
                            label = "glassDockW"
                        )
                        val dockWidthPx = with(density) { dockWidthDp.toPx() }
                        val minDockHeightDp = 210.dp
                        val maxDockHeightDp = (rootHeightDp * 0.80f).coerceAtLeast(300.dp)
                        val currentDockHeightDp = (rootHeightDp * dockHeightFraction).coerceIn(minDockHeightDp, maxDockHeightDp)
                        val currentDockHeightPx = with(density) { currentDockHeightDp.toPx() }

                        val maxDockX = (containerWidthPx - dockWidthPx - marginPx).coerceAtLeast(marginPx)
                        val maxDockY = (containerHeightPx - currentDockHeightPx - marginPx).coerceAtLeast(marginPx)

                        val dockStartY = if (isOrbDockedInHeader) {
                            (headerSlotY + orbSizePx + marginPx).coerceIn(marginPx, maxDockY)
                        } else {
                            curOrbY.coerceIn(marginPx, maxDockY)
                        }
                        val clampedDockX = curOrbX.coerceIn(marginPx, maxDockX)
                        val clampedDockY = dockStartY

                        val glassBg = if (darkTheme) {
                            Brush.verticalGradient(listOf(Color(0xDA1E2638), Color(0xCE141A27), Color(0xD8101520)))
                        } else {
                            Brush.verticalGradient(listOf(Color(0xECF0F6FF), Color(0xDFDCE7F8), Color(0xE6D0DEF4)))
                        }
                        val glassBorderCol = if (darkTheme) p.accentGold.copy(alpha = 0.30f) else p.accentGold.copy(alpha = 0.34f)

                        // Collapsed State: iPhone-style Liquid Glass Orb (Snaps magnetically to top-bar corner cradle OR floats anywhere!)
                        AnimatedVisibility(
                            visible = !glassDockExpanded,
                            enter = fadeIn(tween(140)) + scaleIn(spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow), initialScale = 0.72f),
                            exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.8f),
                            modifier = Modifier.absoluteOffset {
                                IntOffset(curOrbX.roundToInt(), curOrbY.roundToInt())
                            }
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(orbSizeDp)
                                    .then(
                                        if (isOrbDockedInHeader && !isDraggingOrb) {
                                            // Solid, fully opaque classic hamburger button matching top-bar EN & Theme buttons
                                            Modifier
                                                .shadow(elevation = 6.dp, shape = RoundedCornerShape(13.dp), clip = false)
                                                .clip(RoundedCornerShape(13.dp))
                                                .background(if (darkTheme) Color(0xFF171C26) else p.surfaceBg)
                                                .border(
                                                    width = 1.dp,
                                                    color = if (telemetry.isConnected) p.emerald.copy(alpha = 0.45f) else p.cardBorder,
                                                    shape = RoundedCornerShape(13.dp)
                                                )
                                                .clickable { glassDockExpanded = true }
                                        } else {
                                            // Detached/Dragged: Floating Liquid Glass Assistive Orb (untouched)
                                            Modifier.alanInteractiveLiquidGlass(
                                                highlighted = telemetry.isConnected,
                                                cornerRadius = 21.dp,
                                                accentBorderColor = if (telemetry.isConnected) p.emerald else p.accentGold,
                                                onClick = { glassDockExpanded = true }
                                            )
                                        }
                                    )
                                    .pointerInput(containerWidthPx, containerHeightPx, headerSlotX, headerSlotY) {
                                        detectDragGestures(
                                            onDragStart = {
                                                isDraggingOrb = true
                                                if (isOrbDockedInHeader) {
                                                    freePosX = headerSlotX
                                                    freePosY = headerSlotY
                                                    isOrbDockedInHeader = false
                                                }
                                            },
                                            onDragEnd = {
                                                isDraggingOrb = false
                                                val d = hypot((freePosX - headerSlotX).toDouble(), (freePosY - headerSlotY).toDouble()).toFloat()
                                                if (d <= snapRadiusPx) {
                                                    isOrbDockedInHeader = true
                                                    freePosX = headerSlotX
                                                    freePosY = headerSlotY
                                                }
                                            },
                                            onDragCancel = { isDraggingOrb = false }
                                        ) { change, dragAmount ->
                                            change.consume()
                                            freePosX = (freePosX + dragAmount.x).coerceIn(marginPx, maxOrbX)
                                            freePosY = (freePosY + dragAmount.y).coerceIn(marginPx, maxOrbY)
                                        }
                                    }
                            ) {
                                if (isOrbDockedInHeader && !isDraggingOrb) {
                                    // Docked in top-right header cradle -> Classic Hamburger Menu Icon
                                    Icon(
                                        imageVector = Icons.Outlined.Menu,
                                        contentDescription = "منو",
                                        tint = if (telemetry.isConnected) p.emerald else p.accentGold,
                                        modifier = Modifier.size(21.dp)
                                    )
                                } else {
                                    // Dragged freely on screen -> Floating Liquid Glass Assistive Orb
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (darkTheme) Color.White.copy(alpha = 0.14f)
                                                else p.accentGold.copy(alpha = 0.16f)
                                            )
                                            .border(
                                                0.9.dp,
                                                if (darkTheme) Color.White.copy(alpha = 0.36f) else p.accentGold.copy(alpha = 0.45f),
                                                CircleShape
                                            )
                                    ) {
                                        Icon(
                                            imageVector = activeNav.icon,
                                            contentDescription = activeNav.title,
                                            tint = if (telemetry.isConnected) p.emerald else p.accentGold,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // 1) DOCKED HAMBURGER MODE: Deep-Obsidian Harmonized Drawer flush with Top App Bar + Tap-Outside Dismiss
                        val topBarBottomPx = headerSlotY + orbSizePx + topBarVPadPx
                        val topBarBottomDp = with(density) { topBarBottomPx.toDp() }
                        val drawerWidthDp = (rootWidthDp * 0.70f).coerceIn(228.dp, 276.dp)
                        val drawerBgBrush = if (darkTheme) {
                            Brush.verticalGradient(listOf(Color(0xFF141821), Color(0xFF10141C), Color(0xFF0E1219)))
                        } else {
                            Brush.verticalGradient(listOf(Color(0xFFEAF0F8), Color(0xFFE4ECF6), Color(0xFFDCE5F2)))
                        }
                        val drawerHairline = if (darkTheme) Color(0xFF262E3D) else p.cardBorder
                        val drawerItemIconBg = if (darkTheme) Color(0xFF1A202D) else p.subtleBg

                        if (glassDockExpanded && isOrbDockedInHeader) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = topBarBottomDp)
                                    .background(Color.Black.copy(alpha = if (darkTheme) 0.54f else 0.28f))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        glassDockExpanded = false
                                    }
                            )
                            // Allow tapping anywhere on the top bar outside the close button to dismiss
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(topBarBottomDp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        glassDockExpanded = false
                                    }
                            )
                        }

                        AnimatedVisibility(
                            visible = glassDockExpanded && isOrbDockedInHeader,
                            enter = slideInHorizontally(
                                animationSpec = tween(200),
                                initialOffsetX = { fullW -> if (isRtl) fullW else -fullW }
                            ) + fadeIn(tween(140)),
                            exit = slideOutHorizontally(
                                animationSpec = tween(175),
                                targetOffsetX = { fullW -> if (isRtl) fullW else -fullW }
                            ) + fadeOut(tween(120)),
                            modifier = Modifier
                                .align(if (isRtl) Alignment.TopEnd else Alignment.TopStart)
                                .padding(top = topBarBottomDp)
                        ) {
                            val drawerShape = if (isRtl) {
                                RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 18.dp, bottomEnd = 0.dp)
                            } else {
                                RoundedCornerShape(topStart = 0.dp, topEnd = 0.dp, bottomStart = 0.dp, bottomEnd = 18.dp)
                            }
                            CompositionLocalProvider(
                                LocalLayoutDirection provides if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(drawerWidthDp)
                                        .fillMaxHeight()
                                        .shadow(elevation = 20.dp, shape = drawerShape, clip = false)
                                        .clip(drawerShape)
                                        .background(drawerBgBrush)
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { /* consume clicks inside drawer */ }
                                ) {
                                    // Crisp subtle hairline along top edge and inner edge only (no harsh full yellow box!)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(1.dp)
                                            .align(Alignment.TopCenter)
                                            .background(drawerHairline.copy(alpha = 0.75f))
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxHeight()
                                            .width(1.dp)
                                            .align(Alignment.CenterEnd)
                                            .background(drawerHairline.copy(alpha = 0.85f))
                                    )

                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 12.dp, vertical = 14.dp)
                                    ) {
                                        // Clean Drawer Header (no duplicate X button!)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                        ) {
                                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                Text(
                                                    text = "منوی بخش‌ها",
                                                    color = p.textPrimary,
                                                    fontFamily = VazirmatnFontFamily,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    fontSize = 14.sp
                                                )
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(6.5.dp)
                                                            .clip(CircleShape)
                                                            .background(
                                                                when {
                                                                    telemetry.isConnected -> p.emerald
                                                                    telemetry.isConnecting -> p.accentGold
                                                                    else -> p.textMuted.copy(alpha = 0.55f)
                                                                }
                                                            )
                                                    )
                                                    Text(
                                                        text = if (telemetry.isConnected) {
                                                            "متصل • ${telemetry.activeVectorId.ifBlank { "فعال" }}"
                                                        } else {
                                                            "آماده اتصال"
                                                        },
                                                        color = if (telemetry.isConnected) p.emerald else p.textMuted,
                                                        fontFamily = VazirmatnFontFamily,
                                                        fontWeight = FontWeight.Medium,
                                                        fontSize = 10.5.sp
                                                    )
                                                }
                                            }

                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .alanNeuInset(cornerRadius = 8.dp)
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                LtrContent {
                                                    Text(
                                                        text = "v$APP_VERSION",
                                                        color = p.accentGold,
                                                        fontFamily = VazirmatnFontFamily,
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 10.sp
                                                    )
                                                }
                                            }
                                        }

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 6.dp)
                                                .height(1.dp)
                                                .background(drawerHairline.copy(alpha = 0.55f))
                                        )

                                        // Harmonized Neumorphic Navigation Rows
                                        Column(
                                            verticalArrangement = Arrangement.spacedBy(5.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxWidth()
                                                .verticalScroll(rememberScrollState())
                                        ) {
                                            navItems.forEach { nav ->
                                                val selected = currentTab == nav.index
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(45.dp)
                                                        .then(
                                                            if (selected) {
                                                                Modifier
                                                                    .alanNeuInset(cornerRadius = 13.dp, accented = true)
                                                                    .border(
                                                                        width = 0.9.dp,
                                                                        color = p.accentGold.copy(alpha = if (darkTheme) 0.34f else 0.42f),
                                                                        shape = RoundedCornerShape(13.dp)
                                                                    )
                                                            } else {
                                                                Modifier.clip(RoundedCornerShape(13.dp))
                                                            }
                                                        )
                                                        .clickable {
                                                            selectTab(nav.index)
                                                            glassDockExpanded = false
                                                        }
                                                        .padding(horizontal = 10.dp)
                                                ) {
                                                    Box(
                                                        contentAlignment = Alignment.Center,
                                                        modifier = Modifier
                                                            .size(31.dp)
                                                            .clip(RoundedCornerShape(9.dp))
                                                            .background(
                                                                if (selected) p.accentGold.copy(alpha = if (darkTheme) 0.16f else 0.18f)
                                                                else drawerItemIconBg
                                                            )
                                                    ) {
                                                        Icon(
                                                            imageVector = nav.icon,
                                                            contentDescription = nav.title,
                                                            tint = if (selected) p.accentGold else p.textSecondary,
                                                            modifier = Modifier.size(17.dp)
                                                        )
                                                    }
                                                    Text(
                                                        text = nav.title,
                                                        color = if (selected) p.accentGold else p.textPrimary,
                                                        fontFamily = VazirmatnFontFamily,
                                                        fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                                                        fontSize = 12.8.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    if (selected) {
                                                        Box(
                                                            modifier = Modifier
                                                                .width(3.5.dp)
                                                                .height(18.dp)
                                                                .clip(CircleShape)
                                                                .background(if (telemetry.isConnected) p.emerald else p.accentGold)
                                                        )
                                                    }
                                                }
                                            }
                                        }

                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(top = 4.dp, bottom = 5.dp)
                                                .height(1.dp)
                                                .background(drawerHairline.copy(alpha = 0.45f))
                                        )
                                        Text(
                                            text = "برای حالت نوار شیشه‌ای شناور، دکمه منو را بکشید",
                                            color = p.textMuted.copy(alpha = 0.85f),
                                            fontFamily = VazirmatnFontFamily,
                                            fontWeight = FontWeight.Normal,
                                            fontSize = 9.5.sp,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 2.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // 2) FLOATING GLASS SIDEBAR MODE (Detached / Dragged — 100% Untouched Design)
                        if (glassDockExpanded && !isOrbDockedInHeader) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        glassDockExpanded = false
                                    }
                            )
                        }

                        // Expanded State: Detached Draggable & Height-Resizable Liquid Glass Sidebar
                        AnimatedVisibility(
                            visible = glassDockExpanded && !isOrbDockedInHeader,
                            enter = fadeIn(tween(150)) + scaleIn(spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow), initialScale = 0.82f),
                            exit = fadeOut(tween(130)) + scaleOut(tween(130), targetScale = 0.86f),
                            modifier = Modifier.absoluteOffset {
                                IntOffset(clampedDockX.roundToInt(), clampedDockY.roundToInt())
                            }
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier
                                    .width(dockWidthDp)
                                    .height(currentDockHeightDp)
                                    .shadow(elevation = 16.dp, shape = RoundedCornerShape(26.dp), clip = false)
                                    .clip(RoundedCornerShape(26.dp))
                                    .background(glassBg)
                                    .border(1.3.dp, glassBorderCol, RoundedCornerShape(26.dp))
                                    .pointerInput(containerWidthPx, containerHeightPx, dockWidthPx, currentDockHeightPx) {
                                        detectDragGestures(
                                            onDragStart = {
                                                if (isOrbDockedInHeader) {
                                                    freePosX = clampedDockX
                                                    freePosY = clampedDockY
                                                    isOrbDockedInHeader = false
                                                }
                                            }
                                        ) { change, dragAmount ->
                                            change.consume()
                                            freePosX = (freePosX + dragAmount.x).coerceIn(marginPx, maxDockX)
                                            freePosY = (freePosY + dragAmount.y).coerceIn(marginPx, maxDockY)
                                        }
                                    }
                                    .padding(top = 8.dp, bottom = 6.dp, start = 5.dp, end = 5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(22.dp)
                                        .height(3.5.dp)
                                        .clip(CircleShape)
                                        .background(p.textMuted.copy(alpha = 0.55f))
                                )

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .alanInteractiveLiquidGlass(cornerRadius = 11.dp, onClick = { glassDockCompact = !glassDockCompact })
                                    ) {
                                        Icon(
                                            imageVector = if (glassDockCompact) Icons.Outlined.UnfoldMore else Icons.Outlined.UnfoldLess,
                                            contentDescription = "عرض",
                                            tint = p.accentGold,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }

                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .alanInteractiveLiquidGlass(cornerRadius = 11.dp, onClick = { glassDockExpanded = false })
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Close,
                                            contentDescription = "کوچک کردن",
                                            tint = p.textPrimary,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }

                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(if (glassDockCompact) 6.dp else 8.dp),
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 2.dp)
                                ) {
                                    navItems.forEach { nav ->
                                        val selected = currentTab == nav.index
                                        val circleSize = if (glassDockCompact) 34.dp else 38.dp
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 1.dp)
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier
                                                    .size(circleSize)
                                                    .alanInteractiveLiquidGlass(
                                                        highlighted = selected,
                                                        cornerRadius = circleSize / 2,
                                                        accentBorderColor = if (selected) p.accentGold else glassBorderCol,
                                                        onClick = { selectTab(nav.index) }
                                                    )
                                            ) {
                                                Icon(
                                                    imageVector = nav.icon,
                                                    contentDescription = nav.title,
                                                    tint = if (selected) p.accentGold else p.textPrimary,
                                                    modifier = Modifier.size(if (glassDockCompact) 17.dp else 18.dp)
                                                )
                                            }
                                            if (!glassDockCompact) {
                                                Text(
                                                    text = nav.title,
                                                    color = if (selected) p.accentGold else p.textPrimary,
                                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                    fontSize = 9.sp,
                                                    textAlign = TextAlign.Center,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }

                                // Bottom Vertical Height Resize Grip
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(18.dp)
                                        .pointerInput(containerHeightPx) {
                                            detectDragGestures { change, dragAmount ->
                                                change.consume()
                                                val deltaFrac = dragAmount.y / containerHeightPx.coerceAtLeast(1f)
                                                dockHeightFraction = (dockHeightFraction + deltaFrac).coerceIn(0.30f, 0.80f)
                                            }
                                        }
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(24.dp)
                                                .height(2.5.dp)
                                                .clip(CircleShape)
                                                .background(p.accentGold.copy(alpha = 0.72f))
                                        )
                                        Box(
                                            modifier = Modifier
                                                .width(16.dp)
                                                .height(2.dp)
                                                .clip(CircleShape)
                                                .background(p.accentGold.copy(alpha = 0.45f))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (showSplitTunnelDialog) {
                    PerAppProxySplitTunnelDialog(
                        currentMode = settings.splitTunnelMode,
                        selectedPackagesCsv = settings.splitTunnelPackagesCsv,
                        installedApps = installedApps,
                        onRequestLoadApps = { incSys -> controller.loadInstalledAppsList(incSys) },
                        onDismiss = { showSplitTunnelDialog = false },
                        onSave = { mode, pkgs ->
                            controller.updateSplitTunnelConfig(mode, pkgs)
                            showSplitTunnelDialog = false
                        }
                    )
                }

                if (showHardwarePanel) {
                    AlanHardwareDiagnosticsDialog(
                        health = hardwareHealth,
                        isConnected = telemetry.isConnected,
                        tunnelMode = settings.tunnelMode,
                        onRefresh = { controller.refreshHardwareHealth() },
                        onRunMemoryAuditNow = { controller.runMemoryAuditNow() },
                        onResetPeaks = { controller.resetHardwarePeaks() },
                        onDismiss = { showHardwarePanel = false }
                    )
                }

                if (appUpdateInfo.available) {
                    Dialog(onDismissRequest = { controller.dismissUpdatePopup() }) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alanLiquidGlass(highlighted = true, cornerRadius = 26.dp, accentBorderColor = p.emerald)
                                    .padding(18.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(Icons.Outlined.SystemUpdate, null, tint = p.emerald, modifier = Modifier.size(22.dp))
                                        Column {
                                            Text("نسخه جدید منتشر شد!", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 14.5.sp)
                                            LtrContent {
                                                Text(
                                                    text = "Alan-RIP-Dpi ${appUpdateInfo.latestTag}",
                                                    color = p.accentGold,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.5.sp
                                                )
                                            }
                                        }
                                    }
                                    AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp) {
                                        controller.dismissUpdatePopup()
                                    }
                                }

                                if (appUpdateInfo.releaseNotes.isNotBlank()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .alanNeuInset(cornerRadius = 14.dp)
                                            .padding(11.dp)
                                    ) {
                                        Text(
                                            text = appUpdateInfo.releaseNotes,
                                            color = p.textSecondary,
                                            fontSize = 10.8.sp,
                                            maxLines = 7,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .weight(0.85f)
                                            .height(42.dp)
                                            .alanNeuInset(cornerRadius = 13.dp)
                                            .alanSpringClickable { controller.dismissUpdatePopup() }
                                    ) {
                                        Text("بعداً", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .weight(1.35f)
                                            .height(42.dp)
                                            .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 13.dp, accentBorderColor = p.emerald) {
                                                controller.dismissUpdatePopup()
                                                try {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(appUpdateInfo.releaseUrl)).apply {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        }
                                                    )
                                                } catch (_: Throwable) {}
                                            }
                                    ) {
                                        Text("دانلود نسخه جدید", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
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
