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
        maxResults: Int
    ) -> Unit = { _, src, cust, pCsv, _, maxR ->
        val p0 = pCsv.split(",", " ").mapNotNull { it.trim().toIntOrNull() }.firstOrNull() ?: 443
        onStartScan(src, cust, p0, maxR)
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

    var selectedPlatform by rememberSaveable { mutableStateOf("cloudflare") }
    var sourceMode by rememberSaveable { mutableStateOf("github") }
    var portsCsvText by rememberSaveable { mutableStateOf("443") }
    var customSniText by rememberSaveable { mutableStateOf("") }
    var importedFileLabel by remember { mutableStateOf("") }
    var customRangesText by rememberSaveable {
        mutableStateOf("104.16.0.0/20\n172.64.0.0/20\n188.114.96.0/22")
    }
    var portText by rememberSaveable { mutableStateOf("443") }
    var maxHitsText by rememberSaveable { mutableStateOf("20") }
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
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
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
                "CLEAN_IP" to "اسکنر جامع IP",
                "DOH_VEIL" to "اسکنر و تنظیم DoH (DNSveil)"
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

        if (activeSubTab == "DOH_VEIL") {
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
        } else {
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

            // Platform Presets Bar (Cloudflare, Railway/Fastly, Gcore, AWS CloudFront, Arvan, All, Custom)
            val platformChips = remember {
                listOf(
                    "cloudflare" to "Cloudflare",
                    "railway" to "Railway / Fastly",
                    "gcore" to "Gcore",
                    "cloudfront" to "CloudFront",
                    "arvan" to "ArvanCloud",
                    "all" to "همه CDNها",
                    "custom" to "دلخواه / تک IP"
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
            ) {
                platformChips.forEach { (platKey, platLabel) ->
                    val sel = selectedPlatform == platKey
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(33.dp)
                            .then(
                                if (sel) Modifier.alanInteractiveLiquidGlass(
                                    highlighted = true,
                                    cornerRadius = 11.dp,
                                    accentBorderColor = p.accentGold
                                ) {
                                    selectedPlatform = platKey
                                    if (platKey == "custom") sourceMode = "custom"
                                } else Modifier
                                    .alanGlassCard(cornerRadius = 11.dp)
                                    .alanSpringClickable {
                                        selectedPlatform = platKey
                                        if (platKey == "custom") {
                                            sourceMode = "custom"
                                        } else if (sourceMode == "github" && platKey != "cloudflare") {
                                            sourceMode = "default"
                                        }
                                    }
                            )
                            .padding(horizontal = 11.dp)
                    ) {
                        Text(
                            text = platLabel,
                            color = if (sel) p.accentGold else p.textSecondary,
                            fontWeight = if (sel) FontWeight.ExtraBold else FontWeight.SemiBold,
                            fontSize = 10.5.sp
                        )
                    }
                }
            }

            // Universal Scanner Control Panel (Tactile Neumorphism shell)
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alanGlassCard(cornerRadius = 18.dp)
                    .padding(12.dp)
            ) {
                // Source Mode Selector: Preset/GitHub | Inline Targets | Import .txt/.csv File
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanNeuInset(cornerRadius = 12.dp)
                        .padding(4.dp)
                ) {
                    val presetKey = if (selectedPlatform == "cloudflare") "github" else "default"
                    val presetTitle = if (selectedPlatform == "cloudflare") "گیت‌هاب / رنج CF" else "رنج پلتفرم"
                    listOf(
                        presetKey to presetTitle,
                        "custom" to "ورود مستقیم",
                        "file" to "ورود از فایل"
                    ).forEach { (key, title) ->
                        val isSel = sourceMode == key || (key == "github" && sourceMode == "default" && selectedPlatform == "cloudflare")
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(32.dp)
                                .then(
                                    if (isSel) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 9.dp)
                                    else Modifier.clip(RoundedCornerShape(9.dp))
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
                                fontSize = 10.5.sp,
                                maxLines = 1
                            )
                        }
                    }
                }

                // GitHub Subnet Sync Row (when Cloudflare + GitHub mode)
                if (selectedPlatform == "cloudflare" && (sourceMode == "github" || sourceMode == "default")) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "رنج‌های آماده: ${cleanIpState.loadedSubnetsCount} ساب‌نت",
                            color = p.textSecondary,
                            fontSize = 10.5.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AlanNeuIconButton(Icons.Outlined.Edit, p.textSecondary, 32.dp) {
                                editingRepoUrl = !editingRepoUrl
                            }
                            AlanNeuIconButton(Icons.Outlined.Refresh, p.emerald, 32.dp) {
                                onRefreshGithubSubnets()
                                feedback = "در حال بروزرسانی ساب‌نت‌ها از گیت‌هاب..."
                            }
                        }
                    }
                    if (editingRepoUrl) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            AlanSheetTextField(
                                label = "لینک فایل subnets.txt گیت‌هاب",
                                value = repoUrlDraft,
                                onValueChange = { repoUrlDraft = it },
                                ltr = true,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(44.dp)
                                    .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 11.dp) {
                                        onUpdateSubnetsUrl(repoUrlDraft.trim())
                                        editingRepoUrl = false
                                        feedback = "لینک ساب‌نت ذخیره شد."
                                    }
                                    .padding(horizontal = 12.dp)
                            ) {
                                Text("ثبت", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                            }
                        }
                    }
                }

                // Inline / File Input Editor (Single IP, IP:Port, CIDR, Range start-end, Domain)
                if (sourceMode == "custom" || sourceMode == "file" || selectedPlatform == "custom") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = importedFileLabel.ifBlank { "تک IP، IP:Port، CIDR، رنج (a-b) یا دامنه:" },
                            color = p.emerald,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.2.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .alanGlassCard(cornerRadius = 9.dp)
                                .alanSpringClickable {
                                    ipFileLauncher.launch(arrayOf("text/*", "application/octet-stream", "*/*"))
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Icon(Icons.Outlined.UploadFile, null, tint = p.accentGold, modifier = Modifier.size(14.dp))
                            Text("فایل .txt", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
                        }
                    }
                    AlanSheetTextField(
                        label = "مثال: 66.33.22.11:443 یا 151.101.0.0/20 یا app.up.railway.app",
                        value = customRangesText,
                        onValueChange = { customRangesText = it },
                        ltr = true,
                        singleLine = false
                    )
                }

                // Multi-Port Input + Quick Port Presets + Max Hits
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                    AlanSheetTextField(
                        label = "پورت‌ها (مثلاً 443,8443,2053)",
                        value = portsCsvText,
                        onValueChange = { portsCsvText = it },
                        ltr = true,
                        modifier = Modifier.weight(1.45f)
                    )
                    AlanSheetTextField(
                        label = "تعداد خروجی",
                        value = maxHitsText,
                        onValueChange = { maxHitsText = it.filter { ch -> ch.isDigit() }.take(2) },
                        ltr = true,
                        modifier = Modifier.weight(0.65f)
                    )
                }

                // Quick Port Preset Chips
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
                        "80,8080,8880,2052,2082,2086" to "پورت HTTP",
                        "443,80,8443,2096" to "ترکیبی"
                    ).forEach { (pVal, pLabel) ->
                        val activeP = portsCsvText.trim() == pVal
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(26.dp)
                                .then(if (activeP) Modifier.alanNeuInset(cornerRadius = 8.dp, accented = true) else Modifier.alanGlassCard(cornerRadius = 8.dp))
                                .clickable { portsCsvText = pVal }
                                .padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = pLabel,
                                color = if (activeP) p.emerald else p.textMuted,
                                fontWeight = FontWeight.Bold,
                                fontSize = 9.5.sp
                            )
                        }
                    }
                }

                // Optional Custom SNI / Host Probe Field (useful for Railway / Custom Domains / CDN!)
                AlanSheetTextField(
                    label = "SNI / Host تست (اختیاری — خالی = خودکار بر اساس پلتفرم)",
                    value = customSniText,
                    onValueChange = { customSniText = it },
                    ltr = true
                )

                if (cleanIpState.isRunning) {
                    Box(modifier = Modifier.fillMaxWidth().height(5.dp).alanNeuInset(cornerRadius = 3.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animPct)
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(p.accentGold)
                        )
                    }
                }

                // Start/Stop Scan + Batch Apply Row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.2f)
                            .height(40.dp)
                            .then(
                                if (cleanIpState.isRunning) Modifier
                                    .alanNeuInset(cornerRadius = 12.dp, accented = true)
                                    .alanSpringClickable { onStopScan() }
                                else Modifier.alanInteractiveLiquidGlass(
                                    highlighted = true,
                                    cornerRadius = 12.dp,
                                    accentBorderColor = p.accentGold
                                ) {
                                    checkedIps.clear()
                                    val maxR = maxHitsText.toIntOrNull()?.coerceIn(5, 60) ?: 25
                                    onStartUniversalScan(
                                        selectedPlatform,
                                        sourceMode,
                                        customRangesText,
                                        portsCsvText,
                                        customSniText,
                                        maxR
                                    )
                                }
                            )
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            Icon(
                                imageVector = if (cleanIpState.isRunning) Icons.Outlined.Close else Icons.Outlined.Bolt,
                                contentDescription = null,
                                tint = if (cleanIpState.isRunning) p.danger else p.accentGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (cleanIpState.isRunning) "توقف اسکن" else "شروع اسکن جامع",
                                color = if (cleanIpState.isRunning) p.danger else p.accentGold,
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
                                .height(40.dp)
                                .alanGlassCard(cornerRadius = 12.dp)
                                .alanSpringClickable {
                                    singleQuickIp = null
                                    showApplyModal = true
                                }
                        ) {
                            Text(
                                text = if (checkedIps.isEmpty()) "اعمال / کلون (${cleanIpHits.size})" else "اعمال انتخابی (${checkedIps.size})",
                                color = p.emerald,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                }

                Text(
                    text = feedback.ifBlank { cleanIpState.summary },
                    color = if (cleanIpHits.isNotEmpty()) p.emerald else p.textSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Results List (Rank 1 in Liquid Glass, others in clean Neumorphism)
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                    isPicked -> Modifier.alanNeuInset(cornerRadius = 15.dp, accented = true)
                                    idx == 0 -> Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 15.dp, accentBorderColor = p.emerald)
                                    else -> Modifier.alanGlassCard(cornerRadius = 15.dp)
                                }
                            )
                            .clickable {
                                if (isPicked) checkedIps.remove(hit.ip) else checkedIps.add(hit.ip)
                            }
                            .padding(horizontal = 11.dp, vertical = 9.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isPicked) p.accentGold else p.subtleBg)
                            ) {
                                if (isPicked) Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(13.dp))
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.weight(1f)) {
                                LtrContent {
                                    Text(
                                        text = "${hit.ip}:${hit.port}",
                                        color = if (idx == 0) p.emerald else p.textPrimary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                LtrContent {
                                    val metaLine = buildString {
                                        append(hit.colo.ifBlank { hit.platform })
                                        if (hit.jitterMs > 0) append(" • ±${hit.jitterMs}ms")
                                        if (hit.subnet.isNotBlank()) append(" • ${hit.subnet}")
                                    }
                                    Text(
                                        text = metaLine,
                                        color = p.textMuted,
                                        fontSize = 9.8.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .alanNeuInset(cornerRadius = 8.dp)
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                LtrContent {
                                    Text(
                                        text = "${hit.latencyMs}ms",
                                        color = if (hit.latencyMs <= 160) p.emerald else p.accentGold,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.sp
                                    )
                                }
                            }

                            AlanNeuIconButton(Icons.Outlined.ContentCopy, p.textSecondary, 30.dp) {
                                copyPlainTextToClipboard(context, "CleanIP", "${hit.ip}:${hit.port}")
                                feedback = "کپی شد: ${hit.ip}:${hit.port}"
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .height(30.dp)
                                    .alanInteractiveLiquidGlass(highlighted = idx == 0, cornerRadius = 9.dp) {
                                        singleQuickIp = hit.ip
                                        showApplyModal = true
                                    }
                                    .padding(horizontal = 9.dp)
                            ) {
                                Text("تزریق", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 10.sp)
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
