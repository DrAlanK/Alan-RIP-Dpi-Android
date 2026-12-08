package com.alan.ripdpi.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import com.alan.ripdpi.core.CleanIpScannerEngine
import com.alan.ripdpi.core.FinalMaskFragmentEngine
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import java.util.Locale

@Composable
fun CleanIpScannerScreen(
    profiles: List<ProfileItem>,
    settings: EngineSettings,
    cleanIpHits: List<CleanIpHit>,
    cleanIpState: CleanIpScanState,
    dohServers: List<DohServerUiItem> = emptyList(),
    dohScanState: DohScanUiState = DohScanUiState(),
    onStartScan: (sourceMode: String, customRanges: String, port: Int, maxResults: Int) -> Unit,
    onStartUniversalScan: (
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
    ) -> Unit = { _, src, cust, pCsv, _, maxR, _, _, _, _, _ ->
        val p0 = pCsv.split(",", " ").mapNotNull { it.trim().toIntOrNull() }.firstOrNull() ?: 443
        onStartScan(src, cust, p0, maxR)
    },
    onStartProScan: (ProCleanIpScanOptions) -> Unit = { opts ->
        onStartUniversalScan(
            opts.platform, opts.sourceMode, opts.customTargets, opts.portsCsv, opts.customSni,
            if (opts.maxResults <= 0) 200 else opts.maxResults,
            opts.gentleMode, opts.workers, opts.timeoutMs, opts.probeCount, opts.delayMs
        )
    },
    onStopScan: () -> Unit,
    onRefreshGithubSubnets: () -> Unit,
    onUpdateSubnetsUrl: (String) -> Unit,
    onApplyOrCloneIps: (
        ips: List<String>,
        targetMode: String,
        selectedIndices: List<Int>,
        cloneMode: Boolean,
        clonesPerConfig: Int
    ) -> Unit,
    onStartDohScan: (String) -> Unit = {},
    onStopDohScan: () -> Unit = {},
    onSelectActiveDoh: (url: String, connectNow: Boolean) -> Unit = { _, _ -> },
    onAddCustomDohUrls: (String) -> Unit = {}
) {
    val p = LocalAlanPalette.current
    val context = LocalContext.current

    var activeSubTab by rememberSaveable { mutableStateOf("CLEAN_IP") }
    var dohTestDomain by rememberSaveable { mutableStateOf("github.com") }
    var customDohInput by rememberSaveable { mutableStateOf("") }
    var showAddDohModal by remember { mutableStateOf(false) }

    var selectedPlatform by rememberSaveable { mutableStateOf("CLOUDFLARE") }
    var gentleModeEnabled by rememberSaveable { mutableStateOf(false) }
    var workersText by rememberSaveable { mutableStateOf("18") }
    var timeoutMsText by rememberSaveable { mutableStateOf("1800") }
    var probeCountText by rememberSaveable { mutableStateOf("2") }
    var delayMsText by rememberSaveable { mutableStateOf("0") }
    var showAdvancedTuning by rememberSaveable { mutableStateOf(false) }
    var showDatacenterPicker by remember { mutableStateOf(false) }
    var stage1Mode by rememberSaveable { mutableStateOf("TLS") }
    var requireCertMatch by rememberSaveable { mutableStateOf(false) }
    var requireColo by rememberSaveable { mutableStateOf(false) }
    var requireWs by rememberSaveable { mutableStateOf(false) }
    var fragmentEnabled by rememberSaveable { mutableStateOf(false) }
    var finalmaskJsonText by rememberSaveable { mutableStateOf(FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED) }
    var enableSpeedTest by rememberSaveable { mutableStateOf(false) }
    var speedTestProfileIdx by rememberSaveable { mutableStateOf(-1) }
    var sourceMode by rememberSaveable { mutableStateOf("github") }
    var portsCsvText by rememberSaveable { mutableStateOf("443") }
    var customSniText by rememberSaveable { mutableStateOf("") }
    var importedFileLabel by remember { mutableStateOf("") }
    var customRangesText by rememberSaveable {
        mutableStateOf("104.16.0.0/20\n172.64.0.0/20\n188.114.96.0/22")
    }
    var portText by rememberSaveable { mutableStateOf("443") }
    var maxHitsText by rememberSaveable { mutableStateOf("0") }
    var editingRepoUrl by remember { mutableStateOf(false) }
    var repoUrlDraft by remember(settings.subnetsRepoUrl) { mutableStateOf(settings.subnetsRepoUrl) }
    var feedback by remember { mutableStateOf("") }
    var showApplyModal by remember { mutableStateOf(false) }
    var singleQuickIp by remember { mutableStateOf<String?>(null) }

    val checkedIps = remember { mutableStateListOf<String>() }
    val animPct by animateFloatAsState(
        targetValue = (cleanIpState.percent.coerceIn(5, 100)) / 100f,
        animationSpec = tween(220),
        label = "cleanIpPct"
    )

    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp, vertical = 5.dp)
    ) {
        // Dual Engine Switch: رادار IP تمیز کلادفلر | اسکنر و تنظیم DoH (DNSveil)
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .fillMaxWidth()
                .alanNeuInset(cornerRadius = 15.dp)
                .padding(5.dp)
        ) {
            listOf(
                "CLEAN_IP" to "اسکنر IP",
                "IP_SETTINGS" to "تنظیمات اسکن",
                "DOH_VEIL" to "اسکنر DoH"
            ).forEach { (tabKey, tabTitle) ->
                val sel = activeSubTab == tabKey
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .height(37.dp)
                        .then(
                            if (sel) {
                                Modifier.alanGlassCard(highlighted = true, cornerRadius = 11.dp)
                            } else {
                                Modifier.clip(RoundedCornerShape(11.dp))
                            }
                        )
                        .clickable { activeSubTab = tabKey }
                ) {
                    Text(
                        text = tabTitle,
                        color = if (sel) (if (tabKey == "DOH_VEIL") p.emerald else p.accentGold) else p.textSecondary,
                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                        fontSize = 11.5.sp
                    )
                }
            }
        }

        when (activeSubTab) {
            "DOH_VEIL" -> {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alanGlassCard(cornerRadius = 18.dp)
                    .padding(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "دی‌ان‌اس امن فعال: ${dohScanState.activeDohName}",
                            color = p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.5.sp
                        )
                        LtrContent {
                            Text(
                                text = dohScanState.activeDohUrl,
                                color = p.emerald,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(34.dp)
                            .alanGlassCard(cornerRadius = 10.dp)
                            .clickable { showAddDohModal = !showAddDohModal }
                            .padding(horizontal = 11.dp)
                    ) {
                        Text("افزودن مخزن DoH", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }

                if (showAddDohModal) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        AlanSheetTextField(
                            label = "لینک سرور DoH (https://.../dns-query)",
                            value = customDohInput,
                            onValueChange = { customDohInput = it },
                            ltr = true,
                            modifier = Modifier.weight(1f)
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.accentGold)
                                .clickable {
                                    if (customDohInput.isNotBlank()) {
                                        onAddCustomDohUrls(customDohInput)
                                        customDohInput = ""
                                        showAddDohModal = false
                                    }
                                }
                                .padding(horizontal = 14.dp)
                        ) {
                            Text("ثبت", color = p.onAccent, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    AlanSheetTextField(
                        label = "دامنه تست (github.com / youtube.com)",
                        value = dohTestDomain,
                        onValueChange = { dohTestDomain = it },
                        ltr = true,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (dohScanState.isRunning) p.danger else p.emerald)
                            .clickable {
                                if (dohScanState.isRunning) onStopDohScan() else onStartDohScan(dohTestDomain)
                            }
                            .padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = if (dohScanState.isRunning) "توقف" else "اسکن DoH",
                            color = if (dohScanState.isRunning) Color.White else Color(0xFF07130E),
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.5.sp
                        )
                    }
                }

                Text(
                    text = dohScanState.summary,
                    color = p.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                itemsIndexed(dohServers, key = { _, item -> item.url }) { _, item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (item.isSelected) {
                                    Modifier.alanNeuInset(cornerRadius = 15.dp, accented = true)
                                } else {
                                    Modifier.alanGlassCard(cornerRadius = 15.dp)
                                }
                            )
                            .clickable { onSelectActiveDoh(item.url, false) }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = item.name,
                                    color = if (item.isSelected) p.accentGold else p.textPrimary,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.5.sp
                                )
                                Box(
                                    modifier = Modifier
                                        .alanNeuInset(cornerRadius = 6.dp)
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    LtrContent {
                                        Text(
                                            text = item.category,
                                            color = p.textMuted,
                                            fontSize = 9.sp
                                        )
                                    }
                                }
                            }
                            LtrContent {
                                Text(
                                    text = item.url,
                                    color = p.textMuted,
                                    fontSize = 10.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (item.resolvedIp.isNotBlank()) {
                                LtrContent {
                                    Text(
                                        text = "IP: ${item.resolvedIp} (${item.statusDetail})",
                                        color = p.emerald,
                                        fontSize = 9.5.sp
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            if (item.latencyMs > 0) {
                                LtrContent {
                                    Text(
                                        text = "${item.latencyMs} ms",
                                        color = p.emerald,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.5.sp
                                    )
                                }
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (item.isSelected) p.emerald else p.accentGold)
                                    .clickable { onSelectActiveDoh(item.url, true) }
                                    .padding(horizontal = 10.dp)
                            ) {
                                Text(
                                    text = if (item.isSelected) "فعال" else "ست روی نت",
                                    color = p.onAccent,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }

            "IP_SETTINGS" -> {
                val livePortsCount = remember(portsCsvText) { CleanIpScannerEngine.parsePortList(portsCsvText).size }
                val fmValidation = remember(fragmentEnabled, finalmaskJsonText) {
                    if (!fragmentEnabled) true to "غیرفعال — تست خام روی TCP/TLS (پیشنهادی برای کانفیگ معمولی)"
                    else FinalMaskFragmentEngine.validateFinalmask(finalmaskJsonText)
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 84.dp)
                ) {
                    // Stage 1: Base Scan Protocol (TLS | TCP | HTTP)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanGlassCard(cornerRadius = 16.dp)
                            .padding(11.dp)
                    ) {
                        Text("مرحله ۱ — نوع اسکن پایه", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.8.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf("TLS" to "TLS (پیشنهادی)", "TCP" to "TCP سریع", "HTTP" to "HTTP").forEach { (mKey, mLabel) ->
                                val sel = stage1Mode == mKey
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(35.dp)
                                        .then(
                                            if (sel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 10.dp, accentBorderColor = p.emerald)
                                            else Modifier.alanNeuInset(cornerRadius = 10.dp)
                                        )
                                        .clickable { stage1Mode = mKey }
                                ) {
                                    Text(
                                        text = mLabel,
                                        color = if (sel) p.emerald else p.textSecondary,
                                        fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        fontSize = 10.8.sp
                                    )
                                }
                            }
                        }
                    }

                    // Stage 2: Deep Edge Checks (Colorful Neumorphic Checkboxes)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanGlassCard(cornerRadius = 16.dp)
                            .padding(11.dp)
                    ) {
                        Text("مرحله ۲ — اعتبارسنجی عمیق (روی سالم‌های مرحله ۱)", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.8.sp)

                        AlanNeuCheckboxRow(
                            title = "تطبیق گواهی با SNI (Check Certificate)",
                            subtitle = "بررسی دقیق SAN و CN گواهی TLS با SNI واردشده (مناسب Akamai و آروان)",
                            checked = requireCertMatch,
                            accentColor = Color(0xFF38BDF8),
                            onCheckedChange = { requireCertMatch = it }
                        )

                        AlanNeuCheckboxRow(
                            title = "الزام نمایش Colo معتبر (Require Colo)",
                            subtitle = "فقط IPهایی که کد دیتاسنتر کلادفلر (Colo) برمی‌گردانند تایید شوند",
                            checked = requireColo,
                            accentColor = Color(0xFF10B981),
                            onCheckedChange = { requireColo = it }
                        )

                        AlanNeuCheckboxRow(
                            title = "الزام پشتیبانی WebSocket (Require WS)",
                            subtitle = "ارسال درخواست واقعی Upgrade: websocket برای تضمین کارکرد کانفیگ WS",
                            checked = requireWs,
                            accentColor = Color(0xFFA78BFA),
                            onCheckedChange = { requireWs = it }
                        )
                    }

                    // Stage 3: Real Data Flow SpeedTest (DL + UL)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanGlassCard(cornerRadius = 16.dp)
                            .padding(11.dp)
                    ) {
                        AlanNeuCheckboxRow(
                            title = "مرحله ۳ — تست سرعت و دیتافلو (↓ DL / ↑ UL)",
                            subtitle = "حذف IPهای بدون عبور دیتا با سنجش دانلود و آپلود واقعی",
                            checked = enableSpeedTest,
                            accentColor = Color(0xFFF59E0B),
                            onCheckedChange = { enableSpeedTest = it }
                        )

                        if (enableSpeedTest) {
                            Text("روش تست سرعت مرحله ۳:", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 10.2.sp)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                val directSel = speedTestProfileIdx < 0 || speedTestProfileIdx !in profiles.indices
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(32.dp)
                                        .then(if (directSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp, accentBorderColor = p.emerald) else Modifier.alanNeuInset(cornerRadius = 9.dp))
                                        .clickable { speedTestProfileIdx = -1 }
                                        .padding(horizontal = 10.dp)
                                ) {
                                    Text("مستقیم لبه (بدون کانفیگ)", color = if (directSel) p.emerald else p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                                }
                                profiles.take(25).forEachIndexed { pIdx, prof ->
                                    val pSel = speedTestProfileIdx == pIdx
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .height(32.dp)
                                            .then(if (pSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp, accentBorderColor = p.accentGold) else Modifier.alanNeuInset(cornerRadius = 9.dp))
                                            .clickable { speedTestProfileIdx = pIdx }
                                            .padding(horizontal = 10.dp)
                                    ) {
                                        Text(
                                            text = prof.name.take(18),
                                            color = if (pSel) p.accentGold else p.textSecondary,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Gentle Mode + SNI + Unlimited Ports
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanGlassCard(cornerRadius = 16.dp)
                            .padding(11.dp)
                    ) {
                        AlanNeuCheckboxRow(
                            title = "حالت ملایم ضدبلاک (Gentle Mode)",
                            subtitle = "وورکر پایین و تاخیر تصادفی جهت جلوگیری از بلاک شدن توسط ISP",
                            checked = gentleModeEnabled,
                            accentColor = Color(0xFF10B981),
                            onCheckedChange = { on ->
                                gentleModeEnabled = on
                                if (on) {
                                    workersText = "3"
                                    timeoutMsText = "2200"
                                    probeCountText = "2"
                                    delayMsText = "300"
                                } else {
                                    workersText = "18"
                                    timeoutMsText = "1800"
                                    probeCountText = "2"
                                    delayMsText = "0"
                                }
                            }
                        )

                        AlanSheetTextField(
                            label = "SNI / Host تست (مثلاً a248.e.akamai.net — خالی = خودکار)",
                            value = customSniText,
                            onValueChange = { customSniText = it },
                            ltr = true
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("پورت‌های هدف (نامحدود + رنج مثل 8000-8020)", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 10.5.sp)
                            Text("$livePortsCount پورت", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 10.5.sp)
                        }
                        AlanSheetTextField(
                            label = "مثال: 443,8443,2053,2083,2087,2096,8000-8010",
                            value = portsCsvText,
                            onValueChange = { portsCsvText = it },
                            ltr = true,
                            singleLine = false
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            listOf(
                                "443" to "443",
                                "443,8443,2053" to "TLS سریع",
                                "443,2053,2083,2087,2096,8443" to "همه TLS",
                                "80,8080,8880,2052,2082,2086,2095" to "همه HTTP",
                                "443,80,8080,8443,2052,2053,2082,2083,2086,2087,2095,2096,8880" to "هر ۱۳ پورت CF"
                            ).forEach { (pVal, pLabel) ->
                                val activeP = portsCsvText.trim() == pVal
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(28.dp)
                                        .then(if (activeP) Modifier.alanNeuInset(cornerRadius = 8.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 8.dp))
                                        .clickable { portsCsvText = pVal }
                                        .padding(horizontal = 9.dp)
                                ) {
                                    Text(pLabel, color = if (activeP) p.emerald else p.textMuted, fontWeight = FontWeight.Bold, fontSize = 9.8.sp)
                                }
                            }
                        }
                    }

                    // Collapsible ADVANCED Settings (Closed by default for power users)
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanGlassCard(cornerRadius = 16.dp)
                            .padding(11.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedTuning = !showAdvancedTuning }
                                .padding(vertical = 2.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("تنظیمات پیشرفته (حرفه‌ای)", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                Text(
                                    text = "FinalMask، تعداد Worker، Timeout، Probe، Delay و سقف نتایج",
                                    color = p.textMuted,
                                    fontSize = 9.5.sp
                                )
                            }
                            Icon(
                                imageVector = if (showAdvancedTuning) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                contentDescription = null,
                                tint = p.accentGold,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (showAdvancedTuning) {
                            AlanNeuCheckboxRow(
                                title = "فرگمنت اختیاری اسکنر (FinalMask)",
                                subtitle = "فقط زمانی فعال کنید که روی کانفیگ خود فرگمنت می‌گذارید (پیش‌فرض خاموش)",
                                checked = fragmentEnabled,
                                accentColor = Color(0xFFF43F5E),
                                onCheckedChange = { fragmentEnabled = it }
                            )

                            if (fragmentEnabled) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                ) {
                                    listOf(
                                        "TLS Hello متعادل" to FinalMaskFragmentEngine.PRESET_TLS_HELLO_BALANCED,
                                        "TLS Hello چندمرحله‌ای" to FinalMaskFragmentEngine.PRESET_TLS_HELLO_STRICT,
                                        "TCP بسته‌های 1-3" to FinalMaskFragmentEngine.PRESET_TCP_1_3_MERGED
                                    ).forEach { (lbl, jsonPreset) ->
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .height(27.dp)
                                                .alanNeuInset(cornerRadius = 8.dp)
                                                .clickable { finalmaskJsonText = jsonPreset }
                                                .padding(horizontal = 9.dp)
                                        ) {
                                            Text(lbl, color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 9.5.sp)
                                        }
                                    }
                                }

                                AlanSheetTextField(
                                    label = "FinalMask JSON (فقط type: fragment در tcp)",
                                    value = finalmaskJsonText,
                                    onValueChange = { finalmaskJsonText = it },
                                    ltr = true,
                                    singleLine = false
                                )

                                Text(
                                    text = if (fmValidation.first) "✅ ${fmValidation.second}" else "⚠️ ${fmValidation.second}",
                                    color = if (fmValidation.first) p.emerald else p.danger,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 9.8.sp
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                                AlanSheetTextField(
                                    label = "تعداد Worker",
                                    value = workersText,
                                    onValueChange = { workersText = it.filter(Char::isDigit).take(2) },
                                    ltr = true,
                                    modifier = Modifier.weight(1f)
                                )
                                AlanSheetTextField(
                                    label = "Timeout (ms)",
                                    value = timeoutMsText,
                                    onValueChange = { timeoutMsText = it.filter(Char::isDigit).take(4) },
                                    ltr = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                                AlanSheetTextField(
                                    label = "تعداد Probe (1-5)",
                                    value = probeCountText,
                                    onValueChange = { probeCountText = it.filter(Char::isDigit).take(1) },
                                    ltr = true,
                                    modifier = Modifier.weight(1f)
                                )
                                AlanSheetTextField(
                                    label = "تاخیر Delay (ms)",
                                    value = delayMsText,
                                    onValueChange = { delayMsText = it.filter(Char::isDigit).take(4) },
                                    ltr = true,
                                    modifier = Modifier.weight(1f)
                                )
                                AlanSheetTextField(
                                    label = "سقف (0=نامحدود)",
                                    value = maxHitsText,
                                    onValueChange = { maxHitsText = it.filter(Char::isDigit).take(4) },
                                    ltr = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 12.dp, accentBorderColor = p.emerald) {
                                activeSubTab = "CLEAN_IP"
                            }
                    ) {
                        Text("بازگشت به صفحه اسکنر IP", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                    }
                }
            }

            else -> {
                // MINIMAL, LOW-MARGIN IP SCANNER TAB (Maximum focus on scan results)
                val ipFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                    if (uri != null) {
                        try {
                            val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                            if (content.isNotBlank()) {
                                customRangesText = content.trim()
                                sourceMode = "file"
                                importedFileLabel = "فایل بارگذاری شد (${content.lines().count { it.isNotBlank() }} خط)"
                                feedback = importedFileLabel
                            } else {
                                feedback = "فایل انتخابی خالی است."
                            }
                        } catch (t: Throwable) {
                            feedback = "خطا در خواندن فایل: ${t.javaClass.simpleName}"
                        }
                    }
                }

                val datacenterOptions = remember(cleanIpState.availableDatacenters) {
                    cleanIpState.availableDatacenters.ifEmpty {
                        listOf("ALL", "CLOUDFLARE", "AKAMAI", "FASTLY_RAILWAY", "CLOUDFRONT", "GCORE", "ARVAN", "EDGIO", "BUNNY", "GOOGLE_GCP", "AZURE", "CUSTOM")
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanGlassCard(cornerRadius = 15.dp)
                        .padding(horizontal = 9.dp, vertical = 8.dp)
                ) {
                    // Compact Row 1: Datacenter Dropdown + Sync & Repo Edit
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .alanInteractiveLiquidGlass(
                                    highlighted = true,
                                    cornerRadius = 11.dp,
                                    accentBorderColor = p.accentGold
                                ) {
                                    showDatacenterPicker = true
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(1f)) {
                                Text("دیتاسنتر / منبع IP", color = p.textMuted, fontSize = 8.8.sp)
                                Text(
                                    text = CleanIpScannerEngine.datacenterDisplayName(selectedPlatform),
                                    color = p.accentGold,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.8.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(Icons.Outlined.KeyboardArrowDown, null, tint = p.accentGold, modifier = Modifier.size(18.dp))
                        }

                        AlanNeuIconButton(Icons.Outlined.Refresh, p.emerald, 36.dp) {
                            onRefreshGithubSubnets()
                            feedback = "در حال همگام‌سازی رنج‌ها از گیت‌هاب..."
                        }
                        AlanNeuIconButton(Icons.Outlined.Edit, p.textSecondary, 36.dp) {
                            editingRepoUrl = !editingRepoUrl
                        }
                    }

                    if (editingRepoUrl) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AlanSheetTextField(
                                label = "لینک Raw فایل subnets.txt",
                                value = repoUrlDraft,
                                onValueChange = { repoUrlDraft = it },
                                ltr = true,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(42.dp)
                                    .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 10.dp) {
                                        onUpdateSubnetsUrl(repoUrlDraft.trim())
                                        editingRepoUrl = false
                                        feedback = "لینک مخزن ذخیره شد."
                                    }
                                    .padding(horizontal = 11.dp)
                            ) {
                                Text("ثبت", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                            }
                        }
                    }

                    // Compact Row 2: Source Selector
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanNeuInset(cornerRadius = 10.dp)
                            .padding(3.dp)
                    ) {
                        listOf(
                            "github" to "رنج دیتاسنتر (${cleanIpState.loadedSubnetsCount})",
                            "custom" to "ورود مستقیم",
                            "file" to "از فایل"
                        ).forEach { (key, title) ->
                            val isSel = sourceMode == key || (key == "github" && sourceMode == "default")
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(29.dp)
                                    .then(
                                        if (isSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 8.dp)
                                        else Modifier.clip(RoundedCornerShape(8.dp))
                                    )
                                    .clickable {
                                        if (key == "file") {
                                            ipFileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                                        } else {
                                            sourceMode = key
                                        }
                                    }
                            ) {
                                Text(
                                    text = title,
                                    color = if (isSel) p.accentGold else p.textSecondary,
                                    fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    fontSize = 9.8.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (sourceMode == "custom" || sourceMode == "file" || selectedPlatform.equals("CUSTOM", true)) {
                        AlanSheetTextField(
                            label = "هر IP، IP:Port، CIDR، رنج (a-b) یا دامنه",
                            value = customRangesText,
                            onValueChange = { customRangesText = it },
                            ltr = true,
                            singleLine = false
                        )
                    }

                    if (cleanIpState.isRunning) {
                        Box(modifier = Modifier.fillMaxWidth().height(4.dp).alanNeuInset(cornerRadius = 2.dp)) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(animPct)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(if (gentleModeEnabled) p.emerald else p.accentGold)
                            )
                        }
                    }

                    // Compact Row 3: Start/Stop + Apply/Clone
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.25f)
                                .height(38.dp)
                                .then(
                                    if (cleanIpState.isRunning) Modifier
                                        .alanNeuInset(cornerRadius = 11.dp, accented = true)
                                        .alanSpringClickable { onStopScan() }
                                    else Modifier.alanInteractiveLiquidGlass(
                                        highlighted = true,
                                        cornerRadius = 11.dp,
                                        accentBorderColor = if (gentleModeEnabled) p.emerald else p.accentGold
                                    ) {
                                        checkedIps.clear()
                                        val maxR = maxHitsText.toIntOrNull()?.coerceAtLeast(0) ?: 0
                                        val wVal = workersText.toIntOrNull() ?: if (gentleModeEnabled) 3 else 18
                                        val tVal = timeoutMsText.toIntOrNull() ?: if (gentleModeEnabled) 2200 else 1800
                                        val pVal = probeCountText.toIntOrNull() ?: 2
                                        val dVal = delayMsText.toIntOrNull() ?: if (gentleModeEnabled) 300 else 0
                                        onStartProScan(
                                            ProCleanIpScanOptions(
                                                platform = selectedPlatform,
                                                sourceMode = sourceMode,
                                                customTargets = customRangesText,
                                                portsCsv = portsCsvText,
                                                customSni = customSniText,
                                                maxResults = maxR,
                                                gentleMode = gentleModeEnabled,
                                                workers = wVal,
                                                timeoutMs = tVal,
                                                probeCount = pVal,
                                                delayMs = dVal,
                                                stage1Mode = stage1Mode,
                                                requireCertMatch = requireCertMatch,
                                                requireColo = requireColo,
                                                requireWs = requireWs,
                                                fragmentEnabled = fragmentEnabled,
                                                finalmaskJson = finalmaskJsonText,
                                                enableSpeedTest = enableSpeedTest,
                                                speedTestProfileIndex = speedTestProfileIdx
                                            )
                                        )
                                    }
                                )
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(
                                    imageVector = if (cleanIpState.isRunning) Icons.Outlined.Close else Icons.Outlined.Bolt,
                                    contentDescription = null,
                                    tint = if (cleanIpState.isRunning) p.danger else if (gentleModeEnabled) p.emerald else p.accentGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = if (cleanIpState.isRunning) "توقف اسکن" else "شروع اسکن IP",
                                    color = if (cleanIpState.isRunning) p.danger else if (gentleModeEnabled) p.emerald else p.accentGold,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.8.sp
                                )
                            }
                        }

                        if (cleanIpHits.isNotEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .alanGlassCard(cornerRadius = 11.dp)
                                    .alanSpringClickable {
                                        singleQuickIp = null
                                        showApplyModal = true
                                    }
                            ) {
                                Text(
                                    text = if (checkedIps.isEmpty()) "اعمال / کلون (${cleanIpHits.size})" else "اعمال (${checkedIps.size})",
                                    color = p.emerald,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 10.8.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Text(
                        text = feedback.ifBlank { cleanIpState.summary },
                        color = if (cleanIpHits.isNotEmpty()) p.emerald else p.textSecondary,
                        fontSize = 9.8.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Full-Height Results List with Colorful Neumorphic Checkboxes
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(bottom = 78.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    itemsIndexed(cleanIpHits, key = { idx, hit -> "$idx-${hit.ip}-${hit.port}" }) { idx, hit ->
                        val isPicked = hit.ip in checkedIps
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    when {
                                        isPicked -> Modifier.alanNeuInset(cornerRadius = 13.dp, accented = true)
                                        idx == 0 -> Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 13.dp, accentBorderColor = p.emerald)
                                        else -> Modifier.alanGlassCard(cornerRadius = 13.dp)
                                    }
                                )
                                .clickable {
                                    if (isPicked) checkedIps.remove(hit.ip) else checkedIps.add(hit.ip)
                                }
                                .padding(horizontal = 9.dp, vertical = 8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                AlanNeuColorfulCheckbox(
                                    checked = isPicked,
                                    accentColor = if (idx == 0) Color(0xFF10B981) else Color(0xFFE8B84B),
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            if (hit.ip !in checkedIps) checkedIps.add(hit.ip)
                                        } else {
                                            checkedIps.remove(hit.ip)
                                        }
                                    }
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                                    LtrContent {
                                        Text(
                                            text = "${hit.ip}:${hit.port}",
                                            color = if (idx == 0) p.emerald else p.textPrimary,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 12.2.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .alanNeuInset(cornerRadius = 6.dp, accented = idx == 0)
                                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                        ) {
                                            LtrContent {
                                                Text(
                                                    text = hit.platform.ifBlank { "Edge" },
                                                    color = p.accentGold,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    fontSize = 8.8.sp,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                        LtrContent {
                                            val extra = buildString {
                                                if (hit.colo.isNotBlank()) append("Colo:${hit.colo}")
                                                if (hit.certMatched) {
                                                    if (isNotEmpty()) append(" • ")
                                                    append("Cert✓")
                                                }
                                                if (hit.wsSupported) {
                                                    if (isNotEmpty()) append(" • ")
                                                    append("WS✓")
                                                }
                                                if (hit.downloadKbps > 0.5 || hit.uploadKbps > 0.5) {
                                                    if (isNotEmpty()) append(" • ")
                                                    append("↓${"%.0f".format(Locale.US, hit.downloadKbps)} ↑${"%.0f".format(Locale.US, hit.uploadKbps)} KB/s")
                                                } else if (hit.jitterMs > 0) {
                                                    if (isNotEmpty()) append(" • ")
                                                    append("±${hit.jitterMs}ms")
                                                }
                                            }
                                            if (extra.isNotBlank()) {
                                                Text(
                                                    text = extra,
                                                    color = if (hit.stagePassed >= 3) p.emerald else p.textMuted,
                                                    fontWeight = if (hit.stagePassed >= 3) FontWeight.Bold else FontWeight.Normal,
                                                    fontSize = 9.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .alanNeuInset(cornerRadius = 7.dp)
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                ) {
                                    LtrContent {
                                        Text(
                                            text = "${hit.latencyMs}ms",
                                            color = if (hit.latencyMs <= 160) p.emerald else p.accentGold,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 10.4.sp
                                        )
                                    }
                                }

                                AlanNeuIconButton(Icons.Outlined.ContentCopy, p.textSecondary, 28.dp) {
                                    copyPlainTextToClipboard(context, "CleanIP", "${hit.ip}:${hit.port}")
                                    feedback = "کپی شد: ${hit.ip}:${hit.port}"
                                }

                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(28.dp)
                                        .alanInteractiveLiquidGlass(highlighted = idx == 0, cornerRadius = 8.dp) {
                                            singleQuickIp = hit.ip
                                            showApplyModal = true
                                        }
                                        .padding(horizontal = 8.dp)
                                ) {
                                    Text("تزریق", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 9.8.sp)
                                }
                            }
                        }
                    }
                }

                if (showDatacenterPicker) {
                    Dialog(onDismissRequest = { showDatacenterPicker = false }) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 520.dp)
                                    .alanLiquidGlass(highlighted = true, cornerRadius = 24.dp)
                                    .padding(14.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("انتخاب دیتاسنتر هدف اسکن", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
                                    AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 30.dp) {
                                        showDatacenterPicker = false
                                    }
                                }
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    datacenterOptions.forEach { tag ->
                                        val isSel = selectedPlatform.equals(tag, ignoreCase = true)
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (isSel) Modifier.alanNeuInset(cornerRadius = 12.dp, accented = true)
                                                    else Modifier.alanGlassCard(cornerRadius = 12.dp)
                                                )
                                                .alanSpringClickable {
                                                    selectedPlatform = tag
                                                    if (tag.equals("CUSTOM", true)) {
                                                        sourceMode = "custom"
                                                    } else if (sourceMode == "custom") {
                                                        sourceMode = "github"
                                                    }
                                                    showDatacenterPicker = false
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                        ) {
                                            Text(
                                                text = CleanIpScannerEngine.datacenterDisplayName(tag),
                                                color = if (isSel) p.accentGold else p.textPrimary,
                                                fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                fontSize = 12.sp
                                            )
                                            if (isSel) {
                                                Icon(Icons.Outlined.Check, null, tint = p.emerald, modifier = Modifier.size(16.dp))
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
    }

    if (showApplyModal) {
        val ipsToUse = when {
            singleQuickIp != null -> listOf(singleQuickIp!!)
            checkedIps.isNotEmpty() -> checkedIps.toList()
            else -> cleanIpHits.map { it.ip }
        }
        ApplyCleanIpToRepoDialog(
            ips = ipsToUse,
            profiles = profiles,
            onDismiss = { showApplyModal = false },
            onConfirm = { targetMode, selIndices, cloneMode, clonesCount ->
                showApplyModal = false
                onApplyOrCloneIps(ipsToUse, targetMode, selIndices, cloneMode, clonesCount)
                feedback = if (cloneMode) {
                    "کلون‌های مجهز به IP تمیز به مخزن اضافه شدند."
                } else {
                    "IP تمیز روی کانفیگ‌ها اعمال شد."
                }
            }
        )
    }
}

@Composable
private fun ApplyCleanIpToRepoDialog(
    ips: List<String>,
    profiles: List<ProfileItem>,
    onDismiss: () -> Unit,
    onConfirm: (targetMode: String, selectedIndices: List<Int>, cloneMode: Boolean, clonesPerConfig: Int) -> Unit
) {
    val p = LocalAlanPalette.current
    var targetMode by remember { mutableStateOf("single") }
    var cloneMode by remember { mutableStateOf(true) }
    var singleIdx by remember {
        mutableIntStateOf(profiles.indexOfFirst { it.isSelected }.coerceAtLeast(0))
    }
    var clonesPerCfg by remember { mutableIntStateOf(3) }
    var showMultiPicker by remember { mutableStateOf(false) }
    val multiIndices = remember { mutableStateListOf<Int>() }

    val profileOptions = remember(profiles) {
        profiles.mapIndexed { idx, item ->
            SelectOptionItem(idx.toString(), item.name, "${item.protocol} • ${item.host}")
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
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "اعمال / کلون ${ips.size} آی‌پی تمیز",
                            color = p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanNeuInset(cornerRadius = 12.dp)
                            .padding(4.dp)
                    ) {
                        listOf(
                            "single" to "یک کانفیگ",
                            "selected" to "چند کانفیگ",
                            "cf_only" to "کلادفلرها",
                            "all" to "کل مخزن"
                        ).forEach { (k, label) ->
                            val sel = targetMode == k
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .then(
                                        if (sel) {
                                            Modifier.alanGlassCard(highlighted = true, cornerRadius = 9.dp)
                                        } else {
                                            Modifier.clip(RoundedCornerShape(9.dp))
                                        }
                                    )
                                    .clickable { targetMode = k }
                            ) {
                                Text(
                                    text = label,
                                    color = if (sel) p.accentGold else p.textSecondary,
                                    fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }

                    if (targetMode == "single" && profileOptions.isNotEmpty()) {
                        AlanCustomSelectBox(
                            label = "انتخاب کانفیگ",
                            selectedValue = singleIdx.toString(),
                            options = profileOptions,
                            onSelect = { singleIdx = it.toIntOrNull() ?: 0 }
                        )
                    } else if (targetMode == "selected") {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .alanNeuInset(cornerRadius = 11.dp)
                                .clickable { showMultiPicker = true }
                        ) {
                            Text(
                                text = if (multiIndices.isEmpty()) "انتخاب کانفیگ‌ها از لیست..." else "${multiIndices.size} کانفیگ انتخاب شد",
                                color = p.accentGold,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alanNeuInset(cornerRadius = 12.dp)
                            .clickable { cloneMode = !cloneMode }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = "ساخت کلون مجزا (حفظ کانفیگ اصلی)",
                            color = p.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        AlanPillSwitch(checked = cloneMode, onCheckedChange = { cloneMode = it })
                    }

                    if (cloneMode) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("تعداد کلون به ازای هر کانفیگ:", color = p.textSecondary, fontSize = 11.5.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(2, 3, 5, 8).forEach { cnt ->
                                    val sel = clonesPerCfg == cnt
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .height(32.dp)
                                            .width(36.dp)
                                            .then(
                                                if (sel) {
                                                    Modifier.clip(RoundedCornerShape(8.dp)).background(p.accentGold)
                                                } else {
                                                    Modifier.alanNeuInset(cornerRadius = 8.dp)
                                                }
                                            )
                                            .clickable { clonesPerCfg = cnt }
                                    ) {
                                        LtrContent {
                                            Text(
                                                text = "$cnt",
                                                color = if (sel) p.onAccent else p.textPrimary,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .alanNeuInset(cornerRadius = 11.dp)
                                .clickable { onDismiss() }
                        ) {
                            Text("انصراف", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.35f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(p.accentGold)
                                .clickable {
                                    val indices = if (targetMode == "single") listOf(singleIdx) else multiIndices.toList()
                                    onConfirm(targetMode, indices, cloneMode, clonesPerCfg)
                                }
                        ) {
                            Text("تایید و اجرا", color = p.onAccent, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
    }

    if (showMultiPicker) {
        MultiProfilePickerDialog(
            profiles = profiles,
            initialSelected = multiIndices.toList(),
            onDismiss = { showMultiPicker = false },
            onConfirm = { picked ->
                multiIndices.clear()
                multiIndices.addAll(picked)
                showMultiPicker = false
            }
        )
    }
}

@Composable
fun MultiProfilePickerDialog(
    profiles: List<ProfileItem>,
    initialSelected: List<Int>,
    onDismiss: () -> Unit,
    onConfirm: (List<Int>) -> Unit
) {
    val p = LocalAlanPalette.current
    var filterText by remember { mutableStateOf("") }
    val selectedSet = remember { mutableStateListOf<Int>().apply { addAll(initialSelected) } }

    val visibleItems = remember(profiles, filterText) {
        val q = filterText.trim().lowercase(Locale.ROOT)
        profiles.mapIndexedNotNull { idx, item ->
            if (q.isEmpty() || "${item.name} ${item.host} ${item.sni}".lowercase(Locale.ROOT).contains(q)) {
                idx to item
            } else {
                null
            }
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
                            text = "انتخاب کانفیگ‌ها (${selectedSet.size})",
                            color = p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(28.dp)
                                    .alanGlassCard(cornerRadius = 8.dp)
                                    .clickable {
                                        selectedSet.clear()
                                        selectedSet.addAll(visibleItems.map { it.first })
                                    }
                                    .padding(horizontal = 9.dp)
                            ) {
                                Text("همه", color = p.accentGold, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(28.dp)
                                    .alanNeuInset(cornerRadius = 8.dp)
                                    .clickable { selectedSet.clear() }
                                    .padding(horizontal = 9.dp)
                            ) {
                                Text("پاک کردن", color = p.textSecondary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    AlanSheetTextField(
                        label = "جستجو...",
                        value = filterText,
                        onValueChange = { filterText = it },
                        ltr = false
                    )

                    Column(
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        visibleItems.forEach { (idx, item) ->
                            val checked = idx in selectedSet
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (checked) {
                                            Modifier.alanNeuInset(cornerRadius = 11.dp, accented = true)
                                        } else {
                                            Modifier.alanGlassCard(cornerRadius = 11.dp)
                                        }
                                    )
                                    .clickable {
                                        if (checked) selectedSet.remove(idx) else selectedSet.add(idx)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .then(
                                            if (checked) {
                                                Modifier.clip(RoundedCornerShape(5.dp)).background(p.accentGold)
                                            } else {
                                                Modifier.alanNeuInset(cornerRadius = 5.dp)
                                            }
                                        )
                                ) {
                                    if (checked) {
                                        Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(13.dp))
                                    }
                                }
                                Spacer(Modifier.width(9.dp))
                                Text(
                                    text = item.name,
                                    color = p.textPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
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
                                .height(42.dp)
                                .alanNeuInset(cornerRadius = 11.dp)
                                .clickable { onDismiss() }
                        ) {
                            Text("بستن", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.4f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(p.accentGold)
                                .clickable { onConfirm(selectedSet.toList()) }
                        ) {
                            Text(
                                text = "ثبت انتخاب (${selectedSet.size} کانفیگ)",
                                color = p.onAccent,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 12.5.sp
                            )
                        }
                    }
                }
            }
        }
    }
}


@Composable
fun AlanNeuColorfulCheckbox(
    checked: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalAlanPalette.current
    val borderColor by animateColorAsState(
        targetValue = if (checked) accentColor.copy(alpha = 0.92f) else p.textMuted.copy(alpha = 0.28f),
        animationSpec = tween(180),
        label = "neuCbBorder"
    )
    val bgBrush = if (checked) {
        Brush.linearGradient(
            colors = listOf(
                accentColor,
                accentColor.copy(alpha = 0.72f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                p.subtleBg.copy(alpha = 0.95f),
                p.surfaceBg.copy(alpha = 0.92f)
            )
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(25.dp)
            .then(
                if (checked) Modifier.alanGlassCard(highlighted = true, cornerRadius = 8.dp)
                else Modifier.alanNeuInset(cornerRadius = 8.dp)
            )
            .clip(RoundedCornerShape(8.dp))
            .background(bgBrush)
            .border(
                width = if (checked) 1.3.dp else 0.9.dp,
                color = borderColor,
                shape = RoundedCornerShape(8.dp)
            )
            .clickable { onCheckedChange(!checked) }
    ) {
        if (checked) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(15.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(accentColor.copy(alpha = 0.25f))
            )
        }
    }
}

@Composable
fun AlanNeuCheckboxRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    val p = LocalAlanPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (checked) Modifier
                    .alanNeuInset(cornerRadius = 12.dp, accented = true)
                    .border(0.9.dp, accentColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                else Modifier.alanNeuInset(cornerRadius = 12.dp)
            )
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        AlanNeuColorfulCheckbox(
            checked = checked,
            accentColor = accentColor,
            onCheckedChange = onCheckedChange
        )
        Column(verticalArrangement = Arrangement.spacedBy(1.dp), modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = if (checked) accentColor else p.textPrimary,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 11.2.sp
            )
            Text(
                text = subtitle,
                color = p.textMuted,
                fontSize = 9.4.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
