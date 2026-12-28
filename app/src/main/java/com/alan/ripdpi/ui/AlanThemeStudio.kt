package com.alan.ripdpi.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun AlanFloatingThemeOverlay(
    visible: Boolean,
    settings: EngineSettings,
    onDismiss: () -> Unit,
    onPatchSettings: (Map<String, Any>) -> Unit
) {
    val p = LocalAlanPalette.current
    var studioTab by remember { mutableIntStateOf(0) } // 0 = Palettes & Colors, 1 = Fine Sliders

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(170)),
        exit = fadeOut(tween(150))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = if (settings.darkTheme) 0.34f else 0.18f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { onDismiss() }
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            AnimatedVisibility(
                visible = visible,
                enter = slideInVertically(
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    initialOffsetY = { it / 4 }
                ) + scaleIn(tween(185), initialScale = 0.94f) + fadeIn(tween(150)),
                exit = slideOutVertically(tween(145), targetOffsetY = { it / 5 }) +
                    scaleOut(tween(135), targetScale = 0.95f) + fadeOut(tween(125)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { /* keep overlay open on pod tap */ }
                ) {
                    // POD 1: Compact Header + Mode Switch + Studio Sub-Tabs
                    FloatingThemePodCard(p = p) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(p.accentSoftBg)
                                        .border(1.dp, p.accentGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                ) {
                                    Icon(Icons.Outlined.Palette, null, tint = p.accentGold, modifier = Modifier.size(16.dp))
                                }
                                Column {
                                    Text(
                                        text = "استودیوی زنده تم",
                                        color = p.textPrimary,
                                        fontFamily = VazirmatnFontFamily,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.6.sp
                                    )
                                    Text(
                                        text = "نئو ${(settings.themeNeuDepth * 100).roundToInt()}% • گلس ${(settings.themeGlassAmount * 100).roundToInt()}% • حاشیه ${(settings.themeBorderIntensity * 100).roundToInt()}%",
                                        color = p.textMuted,
                                        fontFamily = VazirmatnFontFamily,
                                        fontSize = 9.2.sp
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .alanNeuInset(cornerRadius = 9.dp)
                                        .clickable {
                                            onPatchSettings(
                                                mapOf(
                                                    "darkTheme" to true,
                                                    "themePreset" to "GOLD_OBSIDIAN",
                                                    "customAccentHex" to "",
                                                    "glassStyleLevel" to 1,
                                                    "themeToneIntensity" to 0.50f,
                                                    "themeBorderIntensity" to 0.30f,
                                                    "themeNeuDepth" to 0.80f,
                                                    "themeGlassAmount" to 0.20f,
                                                    "themeSyncConnectColor" to true
                                                )
                                            )
                                        }
                                ) {
                                    Icon(Icons.Outlined.RestartAlt, null, tint = p.textSecondary, modifier = Modifier.size(15.dp))
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(30.dp)
                                        .alanNeuInset(cornerRadius = 9.dp, accented = true)
                                        .clickable { onDismiss() }
                                ) {
                                    Icon(Icons.Outlined.Close, null, tint = p.accentGold, modifier = Modifier.size(15.dp))
                                }
                            }
                        }

                        Spacer(Modifier.height(8.dp))

                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
                            // Dark / Light toggle
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .alanNeuInset(cornerRadius = 11.dp)
                                    .padding(3.dp)
                            ) {
                                ModeMiniChip(
                                    label = "شب",
                                    icon = Icons.Outlined.DarkMode,
                                    selected = settings.darkTheme,
                                    p = p,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onPatchSettings(mapOf("darkTheme" to true)) }
                                )
                                ModeMiniChip(
                                    label = "روز",
                                    icon = Icons.Outlined.LightMode,
                                    selected = !settings.darkTheme,
                                    p = p,
                                    modifier = Modifier.weight(1f),
                                    onClick = { onPatchSettings(mapOf("darkTheme" to false)) }
                                )
                            }

                            // Tab switcher: Palettes vs Precision Sliders
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .weight(1.35f)
                                    .alanNeuInset(cornerRadius = 11.dp)
                                    .padding(3.dp)
                            ) {
                                ModeMiniChip(
                                    label = "پالت و رنگ",
                                    icon = Icons.Outlined.Palette,
                                    selected = studioTab == 0,
                                    p = p,
                                    modifier = Modifier.weight(1f),
                                    onClick = { studioTab = 0 }
                                )
                                ModeMiniChip(
                                    label = "نوارهای تنظیم",
                                    icon = Icons.Outlined.Tune,
                                    selected = studioTab == 1,
                                    p = p,
                                    modifier = Modifier.weight(1f),
                                    onClick = { studioTab = 1 }
                                )
                            }
                        }
                    }

                    if (studioTab == 0) {
                        // POD 2: 6 Curated Themes (2x3 Grid)
                        FloatingThemePodCard(p = p) {
                            val rows = remember { AlanThemeRegistry.PRESETS.chunked(3) }
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                rows.forEach { rowPresets ->
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        rowPresets.forEach { preset ->
                                            val isActive = settings.themePreset.equals(preset.id, ignoreCase = true)
                                            val previewSurface = if (settings.darkTheme) preset.previewBgDark else preset.previewBgLight
                                            Column(
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(13.dp))
                                                    .background(
                                                        if (isActive) p.accentSoftBg else p.subtleBg.copy(alpha = 0.72f)
                                                    )
                                                    .border(
                                                        width = if (isActive) 1.4.dp else 0.8.dp,
                                                        color = if (isActive) p.accentGold else p.cardBorder.copy(alpha = 0.6f),
                                                        shape = RoundedCornerShape(13.dp)
                                                    )
                                                    .clickable {
                                                        onPatchSettings(
                                                            mapOf(
                                                                "themePreset" to preset.id,
                                                                "customAccentHex" to ""
                                                            )
                                                        )
                                                    }
                                                    .padding(vertical = 7.dp, horizontal = 5.dp)
                                            ) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier
                                                        .size(26.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            Brush.linearGradient(
                                                                listOf(previewSurface, preset.previewAccent)
                                                            )
                                                        )
                                                        .border(1.2.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                                ) {
                                                    if (isActive) {
                                                        Icon(
                                                            imageVector = Icons.Outlined.Check,
                                                            contentDescription = null,
                                                            tint = Color.White,
                                                            modifier = Modifier.size(14.dp)
                                                        )
                                                    }
                                                }
                                                Text(
                                                    text = preset.titleFa,
                                                    color = if (isActive) p.accentGold else p.textPrimary,
                                                    fontFamily = VazirmatnFontFamily,
                                                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                    fontSize = 9.8.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // POD 3: Custom Accent Swatches + Sync Connect Color Checkbox
                        FloatingThemePodCard(p = p) {
                            Row(
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                AlanThemeRegistry.ACCENT_SWATCHES.forEach { (hex, swatchColor) ->
                                    val isAuto = hex.isEmpty()
                                    val selected = if (isAuto) {
                                        settings.customAccentHex.isBlank()
                                    } else {
                                        settings.customAccentHex.equals(hex, ignoreCase = true)
                                    }
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(
                                                if (isAuto) {
                                                    Brush.sweepGradient(
                                                        listOf(Color(0xFFF5C451), Color(0xFF10B981), Color(0xFF38BDF8), Color(0xFFA78BFA), Color(0xFFFB7185), Color(0xFFF5C451))
                                                    )
                                                } else {
                                                    Brush.linearGradient(listOf(swatchColor, swatchColor.copy(alpha = 0.78f)))
                                                }
                                            )
                                            .border(
                                                width = if (selected) 2.2.dp else 1.dp,
                                                color = if (selected) p.textPrimary else Color.White.copy(alpha = 0.25f),
                                                shape = CircleShape
                                            )
                                            .clickable { onPatchSettings(mapOf("customAccentHex" to hex)) }
                                    ) {
                                        if (selected) {
                                            Icon(
                                                imageVector = if (isAuto) Icons.Outlined.AutoAwesome else Icons.Outlined.Check,
                                                contentDescription = null,
                                                tint = if (hex == "#E2E8F0" || hex == "#F5C451") Color(0xFF0F172A) else Color.White,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            // ALAN_PATCH_KIT_V281:hue_spectrum_slider
                            Spacer(Modifier.height(9.dp))
                            val currentHue = remember(settings.customAccentHex) {
                                val raw = settings.customAccentHex.trim()
                                val argb = try {
                                    if (raw.isEmpty()) null
                                    else android.graphics.Color.parseColor(if (raw.startsWith("#")) raw else "#$raw")
                                } catch (_: Throwable) { null }
                                if (argb == null) {
                                    44f
                                } else {
                                    val hsv = FloatArray(3)
                                    android.graphics.Color.colorToHSV(argb, hsv)
                                    hsv[0]
                                }
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "طیف رنگ سفارشی تم (Hue)",
                                        color = p.textSecondary,
                                        fontFamily = VazirmatnFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp
                                    )
                                    Text(
                                        text = if (settings.customAccentHex.equals("auto", ignoreCase = true)) {
                                            "خودکار"
                                        } else {
                                            "${currentHue.roundToInt()}° • ${settings.customAccentHex.uppercase()}"
                                        },
                                        color = p.accentGold,
                                        fontFamily = VazirmatnFontFamily,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 9.5.sp
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp)
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp))
                                        .background(
                                            Brush.horizontalGradient(
                                                listOf(
                                                    Color(0xFFFF3B30),
                                                    Color(0xFFFFCC00),
                                                    Color(0xFF34C759),
                                                    Color(0xFF00C7BE),
                                                    Color(0xFF007AFF),
                                                    Color(0xFFAF52DE),
                                                    Color(0xFFFF2D55),
                                                    Color(0xFFFF3B30)
                                                )
                                            )
                                        )
                                )
                                Slider(
                                    value = currentHue,
                                    onValueChange = { hue ->
                                        val argb = android.graphics.Color.HSVToColor(floatArrayOf(hue.coerceIn(0f, 360f), 0.78f, 0.96f))
                                        val hex = String.format("#%06X", argb and 0xFFFFFF)
                                        onPatchSettings(mapOf("customAccentHex" to hex))
                                    },
                                    valueRange = 0f..360f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = p.accentGold,
                                        activeTrackColor = Color.Transparent,
                                        inactiveTrackColor = Color.Transparent
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(26.dp)
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .alanNeuInset(cornerRadius = 11.dp, accented = settings.themeSyncConnectColor)
                                    .clickable { onPatchSettings(mapOf("themeSyncConnectColor" to !settings.themeSyncConnectColor)) }
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "هماهنگی رنگ اتصال با تم",
                                        color = p.textPrimary,
                                        fontFamily = VazirmatnFontFamily,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.8.sp
                                    )
                                    Text(
                                        text = "دکمه اتصال، پینگ و وضعیت با رنگ تم هماهنگ می‌شوند",
                                        color = p.textMuted,
                                        fontFamily = VazirmatnFontFamily,
                                        fontSize = 9.sp
                                    )
                                }
                                AlanPillSwitch(
                                    checked = settings.themeSyncConnectColor,
                                    onCheckedChange = { onPatchSettings(mapOf("themeSyncConnectColor" to it)) }
                                )
                            }
                        }
                    } else {
                        // POD 2 (Sliders Tab): 4 Live Precision Sliders
                        FloatingThemePodCard(p = p) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                ThemePrecisionSliderRow(
                                    title = if (settings.darkTheme) "کدری و عمق تم شب" else "شدت و کدری تم روز",
                                    value = settings.themeToneIntensity,
                                    p = p,
                                    onValueChange = { onPatchSettings(mapOf("themeToneIntensity" to it)) }
                                )
                                ThemePrecisionSliderRow(
                                    title = "پررنگی حاشیه کارت‌ها",
                                    value = settings.themeBorderIntensity,
                                    p = p,
                                    onValueChange = { onPatchSettings(mapOf("themeBorderIntensity" to it)) }
                                )
                                ThemePrecisionSliderRow(
                                    title = "عمق نئومورفیسم (پیشنهادی ۸۰٪)",
                                    value = settings.themeNeuDepth,
                                    p = p,
                                    onValueChange = { onPatchSettings(mapOf("themeNeuDepth" to it)) }
                                )
                                ThemePrecisionSliderRow(
                                    title = "درخشش شیشه‌ای گلس (پیشنهادی ۲۰٪)",
                                    value = settings.themeGlassAmount,
                                    p = p,
                                    onValueChange = { onPatchSettings(mapOf("themeGlassAmount" to it)) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemePrecisionSliderRow(
    title: String,
    value: Float,
    p: AlanPalette,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = title,
                color = p.textPrimary,
                fontFamily = VazirmatnFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 10.6.sp
            )
            LtrContent {
                Text(
                    text = "${(value * 100).roundToInt()}%",
                    color = p.accentGold,
                    fontFamily = VazirmatnFontFamily,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 10.4.sp
                )
            }
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = p.accentGold,
                activeTrackColor = p.accentGold,
                inactiveTrackColor = p.subtleBg
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
        )
    }
}

@Composable
private fun FloatingThemePodCard(
    p: AlanPalette,
    content: @Composable () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(elevation = 16.dp, shape = shape, clip = false)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        p.surfaceBg.copy(alpha = if (p.isDark) 0.96f else 0.97f),
                        p.cardBg.copy(alpha = if (p.isDark) 0.95f else 0.96f)
                    )
                )
            )
            .border(
                width = 0.9.dp,
                color = p.accentGold.copy(alpha = if (p.isDark) 0.32f else 0.36f),
                shape = shape
            )
            .padding(horizontal = 13.dp, vertical = 11.dp)
    ) {
        content()
    }
}

@Composable
private fun ModeMiniChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    p: AlanPalette,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = modifier
            .height(29.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) p.accentGold else Color.Transparent)
            .clickable { onClick() }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) p.onAccent else p.textSecondary,
            modifier = Modifier.size(13.5.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = if (selected) p.onAccent else p.textSecondary,
            fontFamily = VazirmatnFontFamily,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            fontSize = 9.8.sp,
            maxLines = 1
        )
    }
}
