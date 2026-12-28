package com.alan.ripdpi.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.util.Locale

@Composable
fun ProfilesTabScreen(
    profiles: List<ProfileItem>,
    subscriptions: List<SubscriptionItem>,
    vectors: List<VectorSpec>,
    applyDpiOnUserAuto: Boolean = true,
    onToggleApplyDpiOnUserAuto: (Boolean) -> Unit = {},
    onConnectBestUserConfig: (applyDpiMethods: Boolean, groupFilter: String) -> Unit = { _, _ -> },
    onSendAllToDpiLab: () -> Unit = {},
    onSelectConfig: (Int) -> Unit,
    onImportFromClipboard: () -> Unit,
    onImportConfigsRaw: (String) -> Unit = {},
    onImportQrPayload: (String) -> Int = { 0 },
    onHuntBest: () -> Unit,
    onQuickPingAll: () -> Unit,
    onRealTunnelPingConfigs: (selectedIndices: List<Int>, autoRenameWithLocation: Boolean) -> Unit = { _, _ -> onQuickPingAll() },
    onPingSingleConfig: (index: Int, realTunnelPing: Boolean) -> Unit = { _, _ -> onQuickPingAll() },
    onAutoRenameConfigsWithLocation: (onlySelectedIndices: List<Int>) -> Unit = {},
    onSortConfigs: (String) -> Unit,
    onDeduplicate: () -> Unit,
    onRemoveDead: () -> Unit,
    onExportVerifiedEarlyData: () -> String,
    onShareOrExportSelected: (indices: List<Int>, asBase64Sub: Boolean) -> String = { _, _ -> "" },
    onClearAll: () -> Unit,
    onDeleteConfig: (Int) -> Unit,
    onDeleteSelectedConfigs: (List<Int>) -> Unit = { list -> list.sortedDescending().forEach(onDeleteConfig) },
    onGetEditable: (Int) -> EditableConfigFields,
    onSaveEditable: (Int, EditableConfigFields) -> Unit,
    onSendToMethodScanner: (Int) -> Unit,
    onSendMultipleToMethodScanner: (List<Int>) -> Unit = {},
    onAddSubscription: (String, String) -> Unit,
    onRefreshSubscriptions: () -> Unit,
    onRefreshSingleSub: (String) -> Unit = { _ -> onRefreshSubscriptions() },
    onDeleteSubscription: (Int) -> Unit,
    onQuickCloneCleanIp: (Int, Int) -> Unit = { _, _ -> },
    onUpsertSubscriptionsBatch: (rawUrls: String, title: String, userAgent: String) -> SubUpsertResult = { u, t, _ ->
        onAddSubscription(u, t)
        SubUpsertResult(addedCount = 1, summary = "اشتراک ثبت شد.")
    },
    onUpdateSubscription: (subId: String, title: String, url: String, userAgent: String, autoUpdate: Boolean, enabled: Boolean) -> SubUpsertResult = { _, _, _, _, _, _ -> SubUpsertResult() },
    onRefreshSubById: (String) -> Unit = { _ -> onRefreshSubscriptions() },
    onDeleteSubById: (String) -> Unit = {}
) {
    val p = LocalAlanPalette.current
    val context = LocalContext.current

    var feedback by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var selectedGroupFilter by remember { mutableStateOf("ALL") }
    var activeModalMenu by remember { mutableStateOf("") }
    var showSubsSheet by remember { mutableStateOf(false) }
    var showBatchImportDialog by remember { mutableStateOf(false) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var cloneTargetIdx by remember { mutableStateOf<Int?>(null) }
    var itemMoreMenuIdx by remember { mutableStateOf<Int?>(null) }
    var qrPreviewProfile by remember { mutableStateOf<ProfileItem?>(null) }

    var multiSelectMode by remember { mutableStateOf(false) }
    val selectedIndices = remember { mutableStateListOf<Int>() }

    val qrCameraLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val qrText = result.contents?.trim().orEmpty()
        if (qrText.isNotEmpty()) {
            val count = onImportQrPayload(qrText)
            feedback = "اسکن QR انجام شد ($count مورد اضافه شد)."
        } else {
            feedback = "اسکن QR لغو شد."
        }
    }

    val qrGalleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val decoded = decodeQrFromGalleryUri(context, uri)
            if (!decoded.isNullOrBlank()) {
                val count = onImportQrPayload(decoded)
                feedback = "کد QR از تصویر خوانده شد ($count مورد اضافه شد)."
            } else {
                feedback = "کد QR معتبری در تصویر انتخابی پیدا نشد."
            }
        }
    }

    val normalizeGroup: (ProfileItem) -> String = remember {
        { item ->
            val raw = item.groupName.trim()
            if (raw.isEmpty() || raw.equals("Manual", ignoreCase = true) || raw == "دستی") {
                "دستی"
            } else {
                raw
            }
        }
    }

    val subscriptionGroups = remember(profiles, subscriptions) {
        val map = LinkedHashMap<String, MutableList<Pair<Int, ProfileItem>>>()
        subscriptions.forEach { sub ->
            val title = sub.title.trim().ifBlank { "اشتراک" }
            map.putIfAbsent(title, mutableListOf())
        }
        profiles.forEachIndexed { idx, item ->
            val grp = normalizeGroup(item)
            map.getOrPut(grp) { mutableListOf() }.add(idx to item)
        }
        map
    }

    val indexedFiltered = remember(profiles, searchQuery, selectedGroupFilter) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        profiles.mapIndexedNotNull { idx, item ->
            val grp = normalizeGroup(item)
            val matchesGroup = selectedGroupFilter == "ALL" || grp.equals(selectedGroupFilter, ignoreCase = true)
            if (!matchesGroup) {
                null
            } else if (q.isEmpty()) {
                idx to item
            } else {
                val hay = "${item.name} $grp ${item.protocol} ${item.host} ${item.sni}".lowercase(Locale.ROOT)
                if (hay.contains(q)) idx to item else null
            }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(9.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // 1. Clean Liquid Glass v2rayNG Header (+, Bolt, MoreVert)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .alanLiquidGlass(cornerRadius = 18.dp)
                .padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "پروفایل‌ها و اشتراک‌ها (${profiles.size})",
                    color = p.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.5.sp
                )
                Text(
                    text = feedback.ifBlank {
                        if (multiSelectMode) "${selectedIndices.size} کانفیگ انتخاب شده"
                        else "مدیریت استاندارد ساب‌ها، پینگ واقعی و متد ضد DPI"
                    },
                    color = if (feedback.isNotBlank()) p.emerald else p.textSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                AlanNeuIconButton(
                    icon = Icons.Outlined.Add,
                    tint = p.accentGold,
                    size = 38.dp,
                    onClick = { activeModalMenu = "ADD" }
                )
                AlanNeuIconButton(
                    icon = Icons.Outlined.Bolt,
                    tint = p.emerald,
                    size = 38.dp,
                    onClick = { activeModalMenu = "PING" }
                )
                AlanNeuIconButton(
                    icon = Icons.Outlined.MoreVert,
                    tint = p.textPrimary,
                    size = 38.dp,
                    onClick = { activeModalMenu = "MORE" }
                )
            }
        }

        // 2. Multi-Select Batch Action Bar (Only visible when Multi-Select is active)
        AnimatedVisibility(visible = multiSelectMode) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .alanNeuInset(cornerRadius = 15.dp, accented = true)
                    .padding(horizontal = 11.dp, vertical = 8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(32.dp)
                            .alanGlassCard(cornerRadius = 9.dp)
                            .clickable {
                                selectedIndices.clear()
                                selectedIndices.addAll(indexedFiltered.map { it.first })
                            }
                            .padding(horizontal = 10.dp)
                    ) {
                        Text("انتخاب همه", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .height(32.dp)
                            .alanGlassCard(cornerRadius = 9.dp)
                            .clickable {
                                selectedIndices.clear()
                                multiSelectMode = false
                            }
                            .padding(horizontal = 9.dp)
                    ) {
                        Text("لغو", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AlanNeuIconButton(
                        icon = Icons.Outlined.Speed,
                        tint = p.accentGold,
                        size = 34.dp,
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                onSendMultipleToMethodScanner(selectedIndices.toList())
                                multiSelectMode = false
                            }
                        }
                    )
                    AlanNeuIconButton(
                        icon = Icons.Outlined.Bolt,
                        tint = p.emerald,
                        size = 34.dp,
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                onRealTunnelPingConfigs(selectedIndices.toList(), false)
                                feedback = "تست پینگ واقعی ${selectedIndices.size} کانفیگ آغاز شد..."
                            }
                        }
                    )
                    AlanNeuIconButton(
                        icon = Icons.Outlined.ContentCopy,
                        tint = p.accentGold,
                        size = 34.dp,
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                val exported = onShareOrExportSelected(selectedIndices.toList(), false)
                                if (exported.isNotBlank()) {
                                    copyPlainTextToClipboard(context, "SelectedConfigs", exported)
                                    feedback = "${selectedIndices.size} کانفیگ در کلیپ‌بورد کپی شد."
                                }
                            }
                        }
                    )
                    AlanNeuIconButton(
                        icon = Icons.Outlined.Share,
                        tint = p.textPrimary,
                        size = 34.dp,
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                val exported = onShareOrExportSelected(selectedIndices.toList(), false)
                                if (exported.isNotBlank()) {
                                    sharePlainText(context, "Alan-RIP-Dpi Configs", exported)
                                }
                            }
                        }
                    )
                    AlanNeuIconButton(
                        icon = Icons.Outlined.DeleteOutline,
                        tint = p.danger,
                        size = 34.dp,
                        onClick = {
                            if (selectedIndices.isNotEmpty()) {
                                val cnt = selectedIndices.size
                                onDeleteSelectedConfigs(selectedIndices.toList())
                                selectedIndices.clear()
                                multiSelectMode = false
                                feedback = "$cnt کانفیگ انتخابی حذف شد."
                            }
                        }
                    )
                }
            }
        }

        // 3. v2rayNG Subscription Group Tabs Strip + Direct Per-Sub Refresh Icon
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            val allSelected = selectedGroupFilter == "ALL"
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(35.dp)
                    .then(
                        if (allSelected) {
                            Modifier.alanGlassCard(highlighted = true, cornerRadius = 11.dp)
                        } else {
                            Modifier.alanNeuInset(cornerRadius = 11.dp)
                        }
                    )
                    .clickable { selectedGroupFilter = "ALL" }
                    .padding(horizontal = 13.dp)
            ) {
                Text(
                    text = "همه (${profiles.size})",
                    color = if (allSelected) p.accentGold else p.textSecondary,
                    fontWeight = if (allSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                    fontSize = 11.sp
                )
            }

            subscriptionGroups.forEach { (grpName, listInGroup) ->
                val isSel = selectedGroupFilter.equals(grpName, ignoreCase = true)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .height(35.dp)
                        .then(
                            if (isSel) {
                                Modifier.alanGlassCard(highlighted = true, cornerRadius = 11.dp)
                            } else {
                                Modifier.alanNeuInset(cornerRadius = 11.dp)
                            }
                        )
                        .clickable {
                            selectedGroupFilter = if (isSel) "ALL" else grpName
                        }
                        .padding(horizontal = 12.dp)
                ) {
                    Text(
                        text = "$grpName (${listInGroup.size})",
                        color = if (isSel) p.emerald else p.textSecondary,
                        fontWeight = if (isSel) FontWeight.ExtraBold else FontWeight.SemiBold,
                        fontSize = 11.sp
                    )
                    if (grpName != "دستی") {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "بروزرسانی این اشتراک",
                            tint = if (isSel) p.accentGold else p.textMuted,
                            modifier = Modifier
                                .size(15.dp)
                                .clickable {
                                    onRefreshSingleSub(grpName)
                                    feedback = "در حال بروزرسانی اشتراک «$grpName»..."
                                }
                        )
                    }
                }
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .height(35.dp)
                    .alanGlassCard(cornerRadius = 11.dp)
                    .clickable { showSubsSheet = true }
                    .padding(horizontal = 12.dp)
            ) {
                Text(
                    text = "+ اشتراک‌ها (${subscriptions.size})",
                    color = p.accentGold,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )
            }
        }

        /* SUB_GROUP_ACTION_BAR_V280 */
        // 3.5. Contextual Subscription / Group Quick Actions Bar (Ping Sub | Method Lab Sub | Auto-Connect Best in Sub)
        if (indexedFiltered.isNotEmpty()) {
            val activeGrpLabel = if (selectedGroupFilter == "ALL") "کل مخزن" else selectedGroupFilter
            val grpIndices = remember(indexedFiltered) { indexedFiltered.map { it.first } }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .alanNeuInset(cornerRadius = 13.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "$activeGrpLabel (${grpIndices.size})",
                    color = p.textSecondary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(29.dp)
                        .alanGlassCard(cornerRadius = 8.dp)
                        .clickable {
                            onRealTunnelPingConfigs(grpIndices, false)
                            feedback = "پویش پینگ واقعی «$activeGrpLabel» (${grpIndices.size} کانفیگ) آغاز شد..."
                        }
                        .padding(horizontal = 8.dp)
                ) {
                    Text("پینگ ساب", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 9.8.sp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(29.dp)
                        .alanGlassCard(cornerRadius = 8.dp)
                        .clickable {
                            onSendMultipleToMethodScanner(grpIndices)
                        }
                        .padding(horizontal = 8.dp)
                ) {
                    Text("آزمایشگاه متد", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 9.8.sp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .height(29.dp)
                        .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 8.dp, accentBorderColor = p.emerald) {
                            onConnectBestUserConfig(applyDpiOnUserAuto, selectedGroupFilter)
                        }
                        .padding(horizontal = 8.dp)
                ) {
                    Text("بهترین اتصال", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 9.8.sp)
                }
            }
        }

        // 4. Clean Single-Line v2rayNG Search Field
        AlanSheetTextField(
            label = "جستجو در کانفیگ‌ها...",
            value = searchQuery,
            onValueChange = { searchQuery = it },
            ltr = false,
            modifier = Modifier.fillMaxWidth()
        )

        // 5. Profiles List
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (indexedFiltered.isEmpty()) {
                item {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp)
                            .alanNeuInset(cornerRadius = 18.dp)
                            .padding(24.dp)
                    ) {
                        Text(
                            text = if (profiles.isEmpty()) {
                                "کانفیگی ثبت نشده است؛ از دکمه + یا اشتراک‌ها اضافه کنید."
                            } else {
                                "کانفیگی در این گروه یا جستجو یافت نشد."
                            },
                            color = p.textMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = indexedFiltered,
                    key = { idx, pair -> "$idx-${pair.first}-${pair.second.uid}" }
                ) { _, (origIdx, item) ->
                    val isChecked = origIdx in selectedIndices
                    V2ServerRowCard(
                        item = item,
                        groupLabel = normalizeGroup(item),
                        multiSelectMode = multiSelectMode,
                        isChecked = isChecked,
                        onSelect = {
                            if (multiSelectMode) {
                                if (isChecked) selectedIndices.remove(origIdx) else selectedIndices.add(origIdx)
                            } else {
                                onSelectConfig(origIdx)
                            }
                        },
                        onPingSingle = {
                            onPingSingleConfig(origIdx, true)
                            feedback = "تست پینگ «${item.name.take(18)}» آغاز شد..."
                        },
                        onShowQr = { qrPreviewProfile = item },
                        onOpenActions = { itemMoreMenuIdx = origIdx }
                    )
                }
            }
        }
    }

    // Top Action Menus (ADD, PING, MORE)
    if (activeModalMenu.isNotEmpty()) {
        val actions: List<Pair<String, () -> Unit>> = when (activeModalMenu) {
            "ADD" -> listOf(
                "اسکن QR Code با دوربین" to {
                    val options = ScanOptions().apply {
                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        setPrompt("اسکن QR کانفیگ یا لینک اشتراک")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                    }
                    qrCameraLauncher.launch(options)
                },
                "خواندن QR Code از تصویر گالری" to {
                    qrGalleryLauncher.launch("image/*")
                },
                "افزودن از کلیپ‌بورد" to {
                    onImportFromClipboard()
                    feedback = "از کلیپ‌بورد وارد شد."
                },
                "وارد کردن متنی / لینک گروهی" to {
                    showBatchImportDialog = true
                },
                "ساخت کانفیگ دستی (v2ray / SOCKS5 / AnyConnect / IKEv2 / L2TP)" to {
                    editingIndex = -1
                },
                "مدیریت لینک‌های اشتراک (Subscriptions)" to {
                    showSubsSheet = true
                }
            )
            "PING" -> listOf(
                "اتصال خودکار به بهترین کانفیگ شخصی" to {
                    onConnectBestUserConfig(applyDpiOnUserAuto, selectedGroupFilter)
                },
                "تغییر حالت اتصال شخصی (ضد DPI / خالص v2ray)" to {
                    onToggleApplyDpiOnUserAuto(!applyDpiOnUserAuto)
                    feedback = if (!applyDpiOnUserAuto) "متد ضد DPI برای اتصال شخصی فعال شد." else "حالت خالص v2ray فعال شد."
                },
                "تست پینگ واقعی تونل (Real-Ping)" to {
                    val targets = if (multiSelectMode && selectedIndices.isNotEmpty()) selectedIndices.toList() else indexedFiltered.map { it.first }
                    onRealTunnelPingConfigs(targets, false)
                    feedback = "پینگ واقعی آغاز شد..."
                },
                "پینگ سریع TCP همه کانفیگ‌ها" to {
                    onQuickPingAll()
                    feedback = "پینگ سریع آغاز شد..."
                },
                "ارسال کل مخزن به آزمایشگاه متد ضد DPI" to {
                    onSendAllToDpiLab()
                }
            )
            else -> listOf(
                (if (multiSelectMode) "غیرفعال کردن انتخاب چندتایی" else "انتخاب چندتایی (Multi-Select)") to {
                    multiSelectMode = !multiSelectMode
                    if (!multiSelectMode) selectedIndices.clear()
                },
                (if (selectedGroupFilter != "ALL" && selectedGroupFilter != "دستی") "بروزرسانی این اشتراک" else "بروزرسانی همه اشتراک‌ها") to {
                    if (selectedGroupFilter != "ALL" && selectedGroupFilter != "دستی") {
                        onRefreshSingleSub(selectedGroupFilter)
                        feedback = "در حال بروزرسانی اشتراک «$selectedGroupFilter»..."
                    } else {
                        onRefreshSubscriptions()
                        feedback = "در حال بروزرسانی تمام اشتراک‌ها..."
                    }
                },
                "مرتب‌سازی بر اساس پینگ (سریع‌ترین)" to {
                    onSortConfigs("ping")
                    feedback = "بر اساس پینگ مرتب شد."
                },
                "مرتب‌سازی بر اساس گروه اشتراک" to {
                    onSortConfigs("group")
                    feedback = "بر اساس گروه اشتراک مرتب شد."
                },
                "مرتب‌سازی بر اساس پروتکل" to {
                    onSortConfigs("protocol")
                    feedback = "بر اساس پروتکل مرتب شد."
                },
                "حذف کانفیگ‌های تکراری" to {
                    onDeduplicate()
                    feedback = "کانفیگ‌های تکراری حذف شدند."
                },
                "حذف کانفیگ‌های ازکارافتاده (DEAD)" to {
                    onRemoveDead()
                    feedback = "سرورهای ازکارافتاده حذف شدند."
                },
                "خروجی Base64 همه کانفیگ‌ها" to {
                    val b64 = onShareOrExportSelected(emptyList(), true)
                    if (b64.isNotBlank()) {
                        copyPlainTextToClipboard(context, "Base64Sub", b64)
                        feedback = "خروجی Base64 در کلیپ‌بورد کپی شد."
                    }
                },
                "حذف همه کانفیگ‌ها" to {
                    onClearAll()
                    feedback = "تمام کانفیگ‌ها پاک شدند."
                }
            )
        }

        DarkActionMenuDialog(
            title = when (activeModalMenu) {
                "ADD" -> "افزودن کانفیگ یا اشتراک"
                "PING" -> "تست پینگ و آزمایشگاه DPI"
                else -> "ابزارها و مرتب‌سازی مخزن"
            },
            actions = actions,
            onDismiss = { activeModalMenu = "" }
        )
    }

    val menuTargetIdx = itemMoreMenuIdx
    if (menuTargetIdx != null && menuTargetIdx in profiles.indices) {
        val targetItem = profiles[menuTargetIdx]
        DarkActionMenuDialog(
            title = targetItem.name.take(28),
            actions = listOf(
                "ویرایش کامل کانفیگ" to { editingIndex = menuTargetIdx },
                "کلون سریع با IP تمیز کلادفلر" to { cloneTargetIdx = menuTargetIdx },
                "ارسال به آزمایشگاه متد ضد DPI" to { onSendToMethodScanner(menuTargetIdx) },
                "نمایش QR Code کانفیگ" to { qrPreviewProfile = targetItem },
                "کپی لینک کانفیگ" to {
                    copyPlainTextToClipboard(context, targetItem.name, targetItem.uri)
                    feedback = "لینک کانفیگ کپی شد."
                },
                "اشتراک‌گذاری متنی" to {
                    sharePlainText(context, targetItem.name, targetItem.uri)
                },
                "حذف کانفیگ" to {
                    onDeleteConfig(menuTargetIdx)
                    feedback = "کانفیگ حذف شد."
                }
            ),
            onDismiss = { itemMoreMenuIdx = null }
        )
    }

    val qrTarget = qrPreviewProfile
    if (qrTarget != null) {
        QrCodeDisplayDialog(
            title = qrTarget.name,
            subtitle = "${qrTarget.protocol} • ${qrTarget.host}:${qrTarget.port}",
            qrContent = qrTarget.uri.ifBlank { "${qrTarget.protocol.lowercase()}://${qrTarget.host}:${qrTarget.port}#${qrTarget.name}" },
            onDismiss = { qrPreviewProfile = null }
        )
    }

    if (showBatchImportDialog) {
        BatchTextImportDialog(
            onDismiss = { showBatchImportDialog = false },
            onImport = { rawText ->
                showBatchImportDialog = false
                onImportConfigsRaw(rawText)
                feedback = "لینک‌های گروهی بررسی و وارد شدند."
            }
        )
    }

    if (showSubsSheet) {
        SubscriptionManagerSheet(
            subscriptions = subscriptions,
            onDismiss = { showSubsSheet = false },
            onAdd = onAddSubscription,
            onUpsertBatch = onUpsertSubscriptionsBatch,
            onUpdateSub = onUpdateSubscription,
            onRefreshAll = onRefreshSubscriptions,
            onRefreshSingle = onRefreshSingleSub,
            onRefreshById = onRefreshSubById,
            onDelete = onDeleteSubscription,
            onDeleteById = onDeleteSubById
        )
    }

    val quickCloneIdx = cloneTargetIdx
    if (quickCloneIdx != null && quickCloneIdx in profiles.indices) {
        val targetProf = profiles[quickCloneIdx]
        DarkActionMenuDialog(
            title = "تزریق IP تمیز و کلون: ${targetProf.name.take(22)}",
            actions = listOf(
                "شکار ۳ آی‌پی تمیز و ساخت ۳ کلون" to {
                    onQuickCloneCleanIp(quickCloneIdx, 3)
                    feedback = "در حال ساخت ۳ کلون مجهز به IP تمیز..."
                },
                "شکار ۵ آی‌پی تمیز و ساخت ۵ کلون" to {
                    onQuickCloneCleanIp(quickCloneIdx, 5)
                    feedback = "در حال ساخت ۵ کلون مجهز به IP تمیز..."
                },
                "شکار ۸ آی‌پی تمیز و ساخت ۸ کلون" to {
                    onQuickCloneCleanIp(quickCloneIdx, 8)
                    feedback = "در حال ساخت ۸ کلون مجهز به IP تمیز..."
                }
            ),
            onDismiss = { cloneTargetIdx = null }
        )
    }

    val editIdx = editingIndex
    if (editIdx != null) {
        val initFields = remember(editIdx) { onGetEditable(editIdx) }
        ConfigEditorSheet(
            index = editIdx,
            initial = initFields,
            vectors = vectors,
            onDismiss = { editingIndex = null },
            onSave = { fields ->
                onSaveEditable(editIdx, fields)
                editingIndex = null
                feedback = "کانفیگ با موفقیت ذخیره شد."
            }
        )
    }
}

@Composable
private fun V2ServerRowCard(
    item: ProfileItem,
    groupLabel: String,
    multiSelectMode: Boolean,
    isChecked: Boolean,
    onSelect: () -> Unit,
    onPingSingle: () -> Unit,
    onShowQr: () -> Unit,
    onOpenActions: () -> Unit
) {
    val p = LocalAlanPalette.current
    val uriLow = remember(item.uri) { item.uri.lowercase(Locale.US) }
    val protoUp = remember(item.protocol) { item.protocol.uppercase(Locale.US) }

    val transportShort = remember(uriLow, protoUp) {
        when (protoUp) {
            "ANYCONNECT", "OPENCONNECT" -> "ssl"
            "IKEV2" -> "ipsec"
            "L2TP" -> "l2tp"
            "SOCKS", "SOCKS5", "SOCKS4" -> "socks5"
            else -> {
                val net = when {
                    uriLow.contains("type=ws") || uriLow.contains("\"net\":\"ws\"") -> "ws"
                    uriLow.contains("type=grpc") || uriLow.contains("\"net\":\"grpc\"") -> "grpc"
                    uriLow.contains("type=httpupgrade") -> "httpup"
                    uriLow.contains("type=xhttp") || uriLow.contains("type=splithttp") -> "xhttp"
                    else -> "tcp"
                }
                val sec = when {
                    uriLow.contains("security=reality") -> "reality"
                    uriLow.contains("security=tls") || uriLow.contains("\"tls\":\"tls\"") -> "tls"
                    else -> ""
                }
                if (sec.isNotEmpty()) "$net+$sec" else net
            }
        }
    }

    val pingColor = when {
        item.status.equals("DEAD", true) || item.pingMs < 0 -> p.danger
        item.pingMs in 1..280 -> p.emerald
        item.pingMs > 280 -> p.accentGold
        else -> p.textMuted
    }
    val pingText = when {
        item.status.equals("DEAD", true) || item.pingMs < 0 -> "timeout"
        item.pingMs > 0 -> "${item.pingMs} ms"
        else -> "تست"
    }
    val vectorTag = item.cachedVectorId.ifBlank { item.preferredVectorId.takeIf { it != "AUTO" }.orEmpty() }
    val cleanTitle = remember(item.name, item.protocol, item.host) {
        item.name.trim().ifBlank { "${item.protocol} (${item.host})" }
    }
    val isActiveRow = item.isSelected || isChecked

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(
                if (isActiveRow) Modifier.alanNeuInset(cornerRadius = 15.dp, accented = true)
                else Modifier.alanGlassCard(cornerRadius = 15.dp)
            )
            .clickable(onClick = onSelect)
    ) {
        Box(
            modifier = Modifier
                .width(if (isActiveRow) 4.5.dp else 2.5.dp)
                .fillMaxHeight()
                .background(
                    when {
                        isActiveRow -> p.emerald
                        item.pingMs > 0 -> p.accentGold.copy(alpha = 0.55f)
                        else -> Color.Transparent
                    }
                )
        )

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                if (multiSelectMode) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(19.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (isChecked) p.accentGold else p.subtleBg)
                    ) {
                        if (isChecked) Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(13.dp))
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.weight(1f)) {
                    LtrContent {
                        Text(
                            text = cleanTitle,
                            color = if (item.isSelected) p.emerald else p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.8.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    LtrContent {
                        val subLine = buildString {
                            append(protoUp)
                            append(" • ")
                            append(transportShort)
                            if (vectorTag.isNotEmpty()) {
                                append(" • ")
                                append(vectorTag)
                            }
                            append("  |  ")
                            append("${item.host}:${item.port}")
                        }
                        Text(
                            text = subLine,
                            color = p.textMuted,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onPingSingle)
                        .padding(horizontal = 7.dp, vertical = 5.dp)
                ) {
                    LtrContent {
                        Text(text = pingText, color = pingColor, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                    }
                }

                Icon(
                    imageVector = Icons.Outlined.MoreVert,
                    contentDescription = "منو",
                    tint = p.textSecondary,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onOpenActions)
                        .padding(4.dp)
                )
            }
        }
    }
}

@Composable
private fun SmallTactileActionBtn(
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(31.dp)
            .alanNeuInset(cornerRadius = 9.dp)
            .clickable(onClick = onClick)
    ) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun BatchTextImportDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit
) {
    val p = LocalAlanPalette.current
    var rawLinks by remember { mutableStateOf("") }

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
                            text = "وارد کردن لینک یا متن گروهی",
                            color = p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.sp
                        )
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 32.dp, onClick = onDismiss)
                    }

                    AlanSheetTextField(
                        label = "لینک‌های vless / vmess / trojan / ss / anyconnect / ikev2 / l2tp یا Base64...",
                        value = rawLinks,
                        onValueChange = { rawLinks = it },
                        ltr = true,
                        singleLine = false
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .alanNeuInset(cornerRadius = 12.dp)
                                .clickable { onDismiss() }
                        ) {
                            Text("انصراف", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1.3f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(p.accentGold)
                                .clickable {
                                    if (rawLinks.isNotBlank()) {
                                        onImport(rawLinks.trim())
                                    }
                                }
                        ) {
                            Text("افزودن به مخزن", color = p.onAccent, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionManagerSheet(
    subscriptions: List<SubscriptionItem>,
    onDismiss: () -> Unit,
    onAdd: (url: String, title: String) -> Unit,
    onUpsertBatch: (rawUrls: String, title: String, userAgent: String) -> SubUpsertResult = { u, t, _ ->
        onAdd(u, t)
        SubUpsertResult(addedCount = 1, summary = "اشتراک ثبت شد.")
    },
    onUpdateSub: (subId: String, title: String, url: String, userAgent: String, autoUpdate: Boolean, enabled: Boolean) -> SubUpsertResult = { _, _, _, _, _, _ -> SubUpsertResult() },
    onRefreshAll: () -> Unit,
    onRefreshSingle: (String) -> Unit = { _ -> onRefreshAll() },
    onRefreshById: (String) -> Unit = { _ -> onRefreshAll() },
    onDelete: (Int) -> Unit,
    onDeleteById: (String) -> Unit = {}
) {
    val p = LocalAlanPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var subTitle by remember { mutableStateOf("") }
    var subUrl by remember { mutableStateOf("") }
    var subUserAgent by remember { mutableStateOf("") }
    var showAddAdvanced by remember { mutableStateOf(false) }
    var feedbackMsg by remember { mutableStateOf("") }
    var highlightedSubId by remember { mutableStateOf("") }
    var editingSub by remember { mutableStateOf<SubscriptionItem?>(null) }

    fun extractHostShort(url: String): String = try {
        java.net.URI(url.trim()).host?.removePrefix("www.").orEmpty()
    } catch (_: Throwable) {
        ""
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surfaceBg,
        contentColor = p.textPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "مدیریت کامل اشتراک‌ها (Sub)",
                            color = p.textPrimary,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 14.5.sp
                        )
                        Text(
                            text = "${subscriptions.size} اشتراک • نام آزاد، یکتاسازی هوشمند بر اساس لینک",
                            color = p.textMuted,
                            fontSize = 9.6.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .height(33.dp)
                                .alanGlassCard(cornerRadius = 10.dp)
                                .alanSpringClickable {
                                    onRefreshAll()
                                    feedbackMsg = "بروزرسانی همه اشتراک‌های فعال آغاز شد..."
                                }
                                .padding(horizontal = 10.dp)
                        ) {
                            Text("بروزرسانی همه", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                        }
                        AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 33.dp, onClick = onDismiss)
                    }
                }

                // Add / Multi-Paste Subscription Box
                Column(
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanGlassCard(cornerRadius = 16.dp)
                        .padding(11.dp)
                ) {
                    AlanSheetTextField(
                        label = "نام دلخواه اشتراک (اختیاری — نام تکراری مجاز است)",
                        value = subTitle,
                        onValueChange = { subTitle = it },
                        ltr = false
                    )
                    AlanSheetTextField(
                        label = "یک یا چند لینک اشتراک (هر لینک در یک خط)",
                        value = subUrl,
                        onValueChange = { subUrl = it },
                        ltr = true,
                        singleLine = false
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (showAddAdvanced) "پنهان کردن User-Agent سفارشی" else "+ تنظیم User-Agent سفارشی",
                            color = p.textSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 10.2.sp,
                            modifier = Modifier.clickable { showAddAdvanced = !showAddAdvanced }
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .alanNeuInset(cornerRadius = 8.dp)
                                .clickable {
                                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                                    if (clip.isNotBlank()) {
                                        subUrl = clip
                                        feedbackMsg = "لینک(ها) از کلیپ‌بورد پیست شد."
                                    } else {
                                        feedbackMsg = "کلیپ‌بورد خالی است."
                                    }
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text("پیست از کلیپ‌بورد", color = p.emerald, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                        }
                    }

                    if (showAddAdvanced) {
                        AlanSheetTextField(
                            label = "User-Agent سفارشی (خالی = v2rayNG/1.8.38)",
                            value = subUserAgent,
                            onValueChange = { subUserAgent = it },
                            ltr = true
                        )
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(41.dp)
                            .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 12.dp, accentBorderColor = p.accentGold) {
                                if (subUrl.isNotBlank()) {
                                    val res = onUpsertBatch(subUrl.trim(), subTitle.trim(), subUserAgent.trim())
                                    feedbackMsg = res.summary
                                    if (res.targetSubId.isNotBlank()) {
                                        highlightedSubId = res.targetSubId
                                        scope.launch {
                                            val targetIdx = subscriptions.indexOfFirst { it.id == res.targetSubId }
                                            if (targetIdx >= 0) listState.animateScrollToItem(targetIdx)
                                        }
                                    }
                                    if (res.addedCount > 0 || res.updatedCount > 0) {
                                        subUrl = ""
                                        subTitle = ""
                                        subUserAgent = ""
                                    }
                                }
                            }
                    ) {
                        Text(
                            text = "افزودن / به‌روزرسانی اشتراک",
                            color = p.accentGold,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.5.sp
                        )
                    }
                }

                if (feedbackMsg.isNotBlank()) {
                    Text(
                        text = feedbackMsg,
                        color = p.emerald,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    )
                }

                // Scrollable Subscriptions List
                LazyColumn(
                    state = listState,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 310.dp)
                ) {
                    itemsIndexed(subscriptions, key = { idx, s -> "${s.id}-$idx" }) { idx, sub ->
                        val isHighlighted = sub.id == highlightedSubId
                        val hostPart = extractHostShort(sub.url)
                        val titleDisplay = if (hostPart.isNotBlank()) "${sub.title}  ·  $hostPart" else sub.title

                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(
                                    if (isHighlighted) Modifier.alanLiquidGlass(highlighted = true, cornerRadius = 14.dp, accentBorderColor = p.emerald)
                                    else Modifier.alanNeuInset(cornerRadius = 14.dp, accented = sub.enabled)
                                )
                                .padding(11.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = titleDisplay,
                                        color = if (!sub.enabled) p.textMuted else if (isHighlighted) p.emerald else p.textPrimary,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    LtrContent {
                                        Text(
                                            text = sub.url,
                                            color = p.textMuted,
                                            fontSize = 9.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val meta = buildString {
                                        if (sub.profileCount > 0) append("${sub.profileCount} کانفیگ")
                                        if (sub.updatedAt.isNotBlank()) {
                                            if (isNotEmpty()) append(" • ")
                                            append("آپدیت: ${sub.updatedAt}")
                                        }
                                        if (!sub.enabled) append(" • غیرفعال")
                                        if (!sub.autoUpdate) append(" • آپدیت دستی")
                                        if (sub.userAgent.isNotBlank()) append(" • UA سفارشی")
                                    }
                                    if (meta.isNotBlank()) {
                                        Text(meta, color = p.accentGold, fontSize = 9.3.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(31.dp)
                                        .alanGlassCard(cornerRadius = 9.dp)
                                        .clickable { editingSub = sub }
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Icon(Icons.Outlined.Edit, null, tint = p.accentGold, modifier = Modifier.size(13.dp))
                                        Text("ویرایش / تنظیمات", color = p.accentGold, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                                    }
                                }
                                SmallTactileActionBtn(Icons.Outlined.Refresh, p.emerald) {
                                    onRefreshById(sub.id)
                                    highlightedSubId = sub.id
                                    feedbackMsg = "در حال بروزرسانی '${sub.title}'..."
                                }
                                SmallTactileActionBtn(Icons.Outlined.ContentCopy, p.textSecondary) {
                                    copyPlainTextToClipboard(context, "SubURL", sub.url)
                                    feedbackMsg = "لینک اشتراک کپی شد."
                                }
                                SmallTactileActionBtn(Icons.Outlined.DeleteOutline, p.danger) {
                                    if (sub.id.isNotBlank()) onDeleteById(sub.id) else onDelete(idx)
                                    feedbackMsg = "اشتراک '${sub.title}' حذف شد."
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Full Edit Subscription Dialog (Title, URL, User-Agent, Auto-Update, Enabled)
    val editTarget = editingSub
    if (editTarget != null) {
        var edTitle by remember(editTarget.id) { mutableStateOf(editTarget.title) }
        var edUrl by remember(editTarget.id) { mutableStateOf(editTarget.url) }
        var edUa by remember(editTarget.id) { mutableStateOf(editTarget.userAgent) }
        var edAutoUpdate by remember(editTarget.id) { mutableStateOf(editTarget.autoUpdate) }
        var edEnabled by remember(editTarget.id) { mutableStateOf(editTarget.enabled) }

        Dialog(onDismissRequest = { editingSub = null }) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = p.surfaceBg,
                    shadowElevation = 14.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .padding(16.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("ویرایش و تنظیمات اشتراک", color = p.accentGold, fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
                            AlanNeuIconButton(Icons.Outlined.Close, p.textSecondary, 30.dp) { editingSub = null }
                        }

                        AlanSheetTextField("نام اشتراک (تکراری مجاز است)", edTitle, { edTitle = it }, ltr = false)
                        AlanSheetTextField("لینک اشتراک (URL)", edUrl, { edUrl = it }, ltr = true)
                        AlanSheetTextField("User-Agent سفارشی (خالی = پیش‌فرض)", edUa, { edUa = it }, ltr = true)

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alanNeuInset(cornerRadius = 11.dp)
                                .clickable { edEnabled = !edEnabled }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        ) {
                            Text("اشتراک فعال باشد", color = p.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
                            AlanPillSwitch(checked = edEnabled, onCheckedChange = { edEnabled = it })
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .alanNeuInset(cornerRadius = 11.dp)
                                .clickable { edAutoUpdate = !edAutoUpdate }
                                .padding(horizontal = 11.dp, vertical = 8.dp)
                        ) {
                            Text("بروزرسانی همراه با «بروزرسانی همه»", color = p.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.5.sp)
                            AlanPillSwitch(checked = edAutoUpdate, onCheckedChange = { edAutoUpdate = it })
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(40.dp)
                                    .alanGlassCard(cornerRadius = 11.dp)
                                    .clickable { editingSub = null }
                            ) {
                                Text("انصراف", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1.3f)
                                    .height(40.dp)
                                    .alanInteractiveLiquidGlass(highlighted = true, cornerRadius = 11.dp, accentBorderColor = p.emerald) {
                                        val res = onUpdateSub(editTarget.id, edTitle, edUrl, edUa, edAutoUpdate, edEnabled)
                                        feedbackMsg = res.summary
                                        if (res.targetSubId.isNotBlank()) highlightedSubId = res.targetSubId
                                        editingSub = null
                                    }
                            ) {
                                Text("ذخیره تغییرات", color = p.emerald, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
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
fun ConfigEditorSheet(
    index: Int,
    initial: EditableConfigFields,
    vectors: List<VectorSpec>,
    onDismiss: () -> Unit,
    onSave: (EditableConfigFields) -> Unit
) {
    val p = LocalAlanPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var name by remember { mutableStateOf(initial.name) }
    var protocol by remember { mutableStateOf(initial.protocol.ifBlank { "vless" }) }
    var address by remember { mutableStateOf(initial.address) }
    var portText by remember { mutableStateOf(initial.port.toString()) }
    var uuidOrPassword by remember { mutableStateOf(initial.uuidOrPassword) }
    var network by remember { mutableStateOf(initial.network) }
    var security by remember { mutableStateOf(initial.security) }
    var sni by remember { mutableStateOf(initial.sni) }
    var hostHeader by remember { mutableStateOf(initial.hostHeader) }
    var path by remember { mutableStateOf(initial.path) }
    var alpn by remember { mutableStateOf(initial.alpn) }
    var fingerprint by remember { mutableStateOf(initial.fingerprint) }
    var flow by remember { mutableStateOf(initial.flow) }
    var publicKey by remember { mutableStateOf(initial.publicKey) }
    var shortId by remember { mutableStateOf(initial.shortId) }
    var preferredVectorId by remember { mutableStateOf(initial.preferredVectorId.ifBlank { "AUTO" }) }
    var rawUri by remember { mutableStateOf(initial.rawUri) }
    var useRawUri by remember { mutableStateOf(initial.useRawUri) }

    val isEnterprise = protocol.lowercase(Locale.US) in setOf("anyconnect", "openconnect", "ikev2", "l2tp")

    val vectorOptions = remember(vectors) {
        listOf(SelectOptionItem("AUTO", "خودکار (Auto)")) +
            vectors.map { SelectOptionItem(it.id, it.name) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = p.surfaceBg,
        contentColor = p.textPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Column(
                verticalArrangement = Arrangement.spacedBy(11.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            ) {
                Text(
                    text = if (index < 0) "ساخت کانفیگ جدید" else "ویرایش کامل کانفیگ",
                    color = p.textPrimary,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 15.sp
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .alanNeuInset(cornerRadius = 13.dp)
                        .clickable { useRawUri = !useRawUri }
                        .padding(horizontal = 13.dp, vertical = 11.dp)
                ) {
                    Text("وارد کردن مستقیم لینک خام", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    AlanPillSwitch(checked = useRawUri, onCheckedChange = { useRawUri = it })
                }

                if (useRawUri) {
                    AlanSheetTextField(
                        label = "لینک کانفیگ (vless / vmess / trojan / ss / anyconnect / ikev2 / l2tp)",
                        value = rawUri,
                        onValueChange = { rawUri = it },
                        ltr = true,
                        singleLine = false
                    )
                } else {
                    AlanSheetTextField(
                        label = "نام کانفیگ (Remark)",
                        value = name,
                        onValueChange = { name = it },
                        ltr = false
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                        AlanCustomSelectBox(
                            label = "پروتکل",
                            selectedValue = protocol.lowercase(Locale.US),
                            options = listOf(
                                SelectOptionItem("vless", "VLESS"),
                                SelectOptionItem("vmess", "VMess"),
                                SelectOptionItem("trojan", "Trojan"),
                                SelectOptionItem("ss", "Shadowsocks"),
                                SelectOptionItem("socks", "SOCKS5 / SOCKS4"),
                                SelectOptionItem("anyconnect", "Cisco AnyConnect (SSL)"),
                                SelectOptionItem("ikev2", "IKEv2 / IPsec"),
                                SelectOptionItem("l2tp", "L2TP / IPsec")
                            ),
                            onSelect = {
                                protocol = it
                                if (it == "ikev2" && portText == "443") portText = "500"
                                else if (it == "l2tp" && portText == "443") portText = "1701"
                                else if (it == "socks" && portText == "443") portText = "1080"
                                else if (it == "anyconnect" && (portText == "500" || portText == "1701")) portText = "443"
                            },
                            modifier = Modifier.weight(1.1f)
                        )
                        if (!isEnterprise) {
                            AlanCustomSelectBox(
                                label = "نوع شبکه",
                                selectedValue = network,
                                options = listOf("ws", "tcp", "grpc", "httpupgrade", "xhttp").map { SelectOptionItem(it, it.uppercase()) },
                                onSelect = { network = it },
                                modifier = Modifier.weight(0.9f)
                            )
                        } else {
                            AlanCustomSelectBox(
                                label = "متد عبور ضد DPI",
                                selectedValue = preferredVectorId,
                                options = vectorOptions,
                                onSelect = { preferredVectorId = it },
                                modifier = Modifier.weight(0.9f)
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                        AlanSheetTextField(
                            label = "آدرس سرور (Host / IP)",
                            value = address,
                            onValueChange = { address = it },
                            ltr = true,
                            modifier = Modifier.weight(1.6f)
                        )
                        AlanSheetTextField(
                            label = "پورت",
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit) },
                            ltr = true,
                            numeric = true,
                            modifier = Modifier.weight(0.9f)
                        )
                    }

                    if (isEnterprise) {
                        AlanSheetTextField(
                            label = "نام کاربری و رمز عبور (فرمت user:password)",
                            value = uuidOrPassword,
                            onValueChange = { uuidOrPassword = it },
                            ltr = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                            AlanSheetTextField(
                                label = "SNI / شناسه سرور (Peer ID)",
                                value = sni,
                                onValueChange = { sni = it },
                                ltr = true,
                                modifier = Modifier.weight(1f)
                            )
                            AlanSheetTextField(
                                label = "گروه / کلید مشترک (Group / PSK)",
                                value = hostHeader,
                                onValueChange = { hostHeader = it },
                                ltr = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        AlanSheetTextField(
                            label = "شناسه UUID / رمز عبور",
                            value = uuidOrPassword,
                            onValueChange = { uuidOrPassword = it },
                            ltr = true
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                            AlanCustomSelectBox(
                                label = "امنیت",
                                selectedValue = security,
                                options = listOf("tls", "reality", "none").map { SelectOptionItem(it, it.uppercase()) },
                                onSelect = { security = it },
                                modifier = Modifier.weight(1f)
                            )
                            AlanCustomSelectBox(
                                label = "متد عبور ضد DPI",
                                selectedValue = preferredVectorId,
                                options = vectorOptions,
                                onSelect = { preferredVectorId = it },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                            AlanSheetTextField("SNI", sni, { sni = it }, ltr = true, modifier = Modifier.weight(1f))
                            AlanSheetTextField("Host Header", hostHeader, { hostHeader = it }, ltr = true, modifier = Modifier.weight(1f))
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.fillMaxWidth()) {
                            AlanSheetTextField("مسیر (Path)", path, { path = it }, ltr = true, modifier = Modifier.weight(1.2f))
                            AlanCustomSelectBox(
                                label = "Fingerprint",
                                selectedValue = fingerprint,
                                options = listOf("chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized") // ALAN_PATCH_KIT_V281:profile_fp_options
                                    .map { SelectOptionItem(it, it) },
                                onSelect = { fingerprint = it },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 14.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .alanNeuInset(cornerRadius = 12.dp)
                            .clickable { onDismiss() }
                    ) {
                        Text("انصراف", color = p.textSecondary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.4f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(p.accentGold)
                            .clickable {
                                onSave(
                                    EditableConfigFields(
                                        name = name.trim(),
                                        protocol = protocol,
                                        address = address.trim(),
                                        port = portText.toIntOrNull()?.coerceIn(1, 65535) ?: 443,
                                        uuidOrPassword = uuidOrPassword.trim(),
                                        network = network,
                                        security = security,
                                        sni = sni.trim(),
                                        hostHeader = hostHeader.trim(),
                                        path = path.trim(),
                                        alpn = alpn.trim(),
                                        fingerprint = fingerprint.trim(),
                                        flow = flow.trim(),
                                        publicKey = publicKey.trim(),
                                        shortId = shortId.trim(),
                                        preferredVectorId = preferredVectorId,
                                        rawUri = rawUri.trim(),
                                        useRawUri = useRawUri
                                    )
                                )
                            }
                    ) {
                        Text("ذخیره تغییرات", color = p.onAccent, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

private fun decodeQrFromGalleryUri(context: Context, uri: Uri): String? {
    return try {
        val stream = context.contentResolver.openInputStream(uri) ?: return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeStream(stream, null, opts)
        stream.close()
        if (bitmap == null) return null

        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val source = RGBLuminanceSource(width, height, pixels)
        val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
        val result = MultiFormatReader().decode(binaryBitmap)
        result.text?.trim()
    } catch (_: Throwable) {
        null
    }
}
