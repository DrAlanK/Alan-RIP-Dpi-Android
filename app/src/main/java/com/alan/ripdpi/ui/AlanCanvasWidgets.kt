package com.alan.ripdpi.ui

import android.graphics.BlurMaskFilter
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp // ALAN_PATCH_KIT_V281:orb_theme_imports
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.alan.ripdpi.model.CountryPaletteRegistry
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

private val cachedOrbBlur26 = BlurMaskFilter(26f, BlurMaskFilter.Blur.NORMAL)
private val cachedOrbBlur24 = BlurMaskFilter(24f, BlurMaskFilter.Blur.NORMAL)

private class LiveBubbleParticle(
    var angleRad: Float = 0f,
    var angularVel: Float = 0f,
    var startFrac: Float = 0.35f,
    var endFrac: Float = 0.92f,
    var sizeDp: Float = 5f,
    var life: Float = 0f,
    var lifeSpeed: Float = 0.18f,
    var colorVariant: Int = 0
) {
    fun respawn(rng: Random, initialRandomLife: Boolean = false) {
        angleRad = rng.nextFloat() * (2.0 * PI).toFloat()
        angularVel = (rng.nextFloat() - 0.5f) * 0.55f
        startFrac = 0.33f + rng.nextFloat() * 0.16f
        endFrac = 0.70f + rng.nextFloat() * 0.28f
        sizeDp = 3.0f + rng.nextFloat() * 6.5f
        lifeSpeed = 0.14f + rng.nextFloat() * 0.21f
        life = if (initialRandomLife) rng.nextFloat() else 0f
        colorVariant = rng.nextInt(4)
    }
}

@Composable
fun FlagStripeBadge(
    stripeColors: List<Long>,
    countryCode: String,
    width: Dp = 26.dp,
    height: Dp = 17.dp
) {
    val iso = countryCode.trim().uppercase(Locale.US)
    val resolved = remember(stripeColors, iso) {
        val base = if (stripeColors.size >= 3) {
            stripeColors.take(3).map { Color(if ((it ushr 24) == 0L) (it or 0xFF000000L).toInt() else it.toInt()) }
        } else {
            val spec = CountryPaletteRegistry.resolveByCode(iso)
            spec.stripeColors.take(3).map { Color(it.toInt()) }
        }
        if (base.size >= 3) base else listOf(Color(0xFF1E293B), Color(0xFFF5C451), Color(0xFF10B981))
    }

    val flagShape = remember { RoundedCornerShape(4.dp) }
    Canvas(
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(flagShape)
    ) {
        val w = size.width
        val h = size.height
        val h3 = h / 3f
        drawRect(color = resolved[0], topLeft = Offset(0f, 0f), size = Size(w, h3 + 0.5f))
        drawRect(color = resolved[1], topLeft = Offset(0f, h3), size = Size(w, h3 + 0.5f))
        drawRect(color = resolved[2], topLeft = Offset(0f, h3 * 2f), size = Size(w, h3))
    }
}

@Composable
fun StatusPillBadge(status: String) {
    val p = LocalAlanPalette.current
    val up = status.uppercase(Locale.US)
    val (label, col) = when (up) {
        "ONLINE", "CONNECTED" -> "متصل" to p.emerald
        "VERIFIED", "HEALTHY" -> "تایید شده" to p.emerald
        "PROBING", "TESTING" -> "در حال تست" to p.accentGold
        "DEAD", "ERROR", "FAILED" -> "بدون پینگ" to p.danger
        else -> "تست‌نشده" to p.textMuted
    }

    Box(
        modifier = Modifier
            .alanNeuInset(cornerRadius = 8.dp)
            .padding(horizontal = 9.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            color = col,
            fontWeight = FontWeight.Bold,
            fontSize = 10.sp
        )
    }
}

@Composable
fun CenterPowerOrbButton(
    isConnected: Boolean,
    isConnecting: Boolean,
    uiPhase: String,
    progressPercent: Int,
    accentColorLong: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalAlanPalette.current
    val isDark = p.isDark
    val isError = uiPhase.equals("ERROR", ignoreCase = true)
    val isDisconnecting = uiPhase.equals("DISCONNECTING", ignoreCase = true)
    val lifecycleOwner = LocalLifecycleOwner.current

    val rng = remember { Random(System.nanoTime()) }
    val particles = remember {
        List(26) {
            LiveBubbleParticle().apply { respawn(rng, initialRandomLife = true) }
        }
    }

    var phase1 by remember { mutableFloatStateOf(0f) }
    var phase2 by remember { mutableFloatStateOf(1.7f) }
    var phase3 by remember { mutableFloatStateOf(3.4f) }
    var breathPhase by remember { mutableFloatStateOf(0f) }
    var frameTick by remember { mutableIntStateOf(0) }

    // Dynamic state-driven speed for bubbles & orb morphing + 0.0% CPU when backgrounded (Telegram/screen-off)!
    LaunchedEffect(lifecycleOwner, isConnected, isConnecting, isDisconnecting, isError) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val frameMs = if (isConnecting || isDisconnecting) 28L else 36L
            val dt = frameMs / 1000f
            while (true) {
                val speedMul = when {
                    isDisconnecting -> 2.40f
                    isConnecting -> 2.15f
                    isConnected -> 1.15f
                    isError -> 0.50f
                    else -> 0.65f
                }
                val dir = if (isDisconnecting) -1f else 1f
                phase1 += dt * 1.17f * speedMul * dir
                phase2 += dt * 0.83f * speedMul * dir
                phase3 += dt * 1.51f * speedMul
                breathPhase += dt * 1.45f * speedMul.coerceAtMost(1.8f)

                for (b in particles) {
                    b.life += dt * b.lifeSpeed * speedMul
                    b.angleRad += dt * b.angularVel * speedMul * dir
                    if (b.life >= 1.0f) {
                        b.respawn(rng, initialRandomLife = false)
                    }
                }
                frameTick++
                delay(frameMs)
            }
        }
    }

    val lightShadowCol = if (isDark) Color(0xFF30394D).copy(alpha = 0.86f) else Color.White.copy(alpha = 0.98f)
    val darkShadowCol = if (isDark) Color(0xFF0A0D12).copy(alpha = 0.95f) else Color(0xFFB0BED4).copy(alpha = 0.88f)
    val lightGlowCol = if (isConnected) p.emerald.copy(alpha = 0.36f) else lightShadowCol

    val darkShadowPaint = remember(darkShadowCol) {
        Paint().asFrameworkPaint().apply {
            isAntiAlias = true
            color = darkShadowCol.toArgb()
            maskFilter = cachedOrbBlur26
        }
    }
    val lightShadowPaint = remember(lightGlowCol) {
        Paint().asFrameworkPaint().apply {
            isAntiAlias = true
            color = lightGlowCol.toArgb()
            maskFilter = cachedOrbBlur24
        }
    }
    val blobPath = remember { Path() }

    val centerLabel = when {
        isDisconnecting -> "در حال قطع..."
        isConnecting -> "لغو اتصال"
        isConnected -> "قطع اتصال"
        isError -> "تلاش مجدد"
        else -> "اتصال"
    }

    val appliedModifier = if (modifier === Modifier) {
        Modifier
            .fillMaxWidth()
            .height(242.dp)
    } else {
        modifier
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = appliedModifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick
        )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val tickRead = frameTick
            if (size.minDimension <= 12f && tickRead >= 0) return@Canvas

            val cx = size.width / 2f
            val cy = size.height / 2f
            val minDim = size.minDimension
            val maxReachX = (size.width * 0.49f).coerceAtLeast(minDim * 0.65f)
            val maxReachY = (size.height * 0.48f).coerceAtLeast(minDim * 0.48f)
            val specCol = if (isDark) Color(0xFF4F5F7E) else Color.White
            val rimCol = if (isDark) Color(0xFF141821) else Color(0xFFCFD9E8)

            // 1. 26 Dynamic-Speed 3D Neumorphic Floating & Popping Bubbles (Zero per-frame Gradient allocations!)
            for (b in particles) {
                val rawLife = b.life.coerceIn(0f, 1f)
                val radialProg = b.startFrac + (b.endFrac - b.startFrac) * rawLife
                val bx = cx + (cos(b.angleRad.toDouble()) * maxReachX * radialProg).toFloat()
                val by = cy + (sin(b.angleRad.toDouble()) * maxReachY * radialProg).toFloat()

                val bubbleTint = when {
                    isDisconnecting -> if (b.colorVariant % 2 == 0) p.danger else p.accentGold
                    isConnected -> if (b.colorVariant == 0) p.emerald else if (b.colorVariant == 1) lerp(p.emerald, Color.White, 0.30f) else p.cardBg // ALAN_PATCH_KIT_V281:orb_bubble_sync
                    isConnecting -> if (b.colorVariant % 2 == 0) p.accentGold else p.emerald
                    isError -> if (b.colorVariant % 2 == 0) p.danger else p.cardBg
                    else -> if (b.colorVariant == 0) p.accentGold.copy(alpha = 0.82f) else p.cardBg
                }

                if (rawLife < 0.82f) {
                    val norm = (rawLife / 0.82f).coerceIn(0f, 1f)
                    val rPx = (b.sizeDp.dp.toPx() * (0.40f + 0.76f * sin(norm * (PI / 2.0)).toFloat())).coerceAtLeast(2.2f)
                    val alpha = (0.28f + 0.72f * sin(norm * PI).toFloat()).coerceIn(0f, 1f)

                    drawCircle(color = darkShadowCol.copy(alpha = 0.56f * alpha), radius = rPx, center = Offset(bx + 2.0.dp.toPx(), by + 2.0.dp.toPx()))
                    drawCircle(color = lightShadowCol.copy(alpha = 0.62f * alpha), radius = rPx, center = Offset(bx - 1.4.dp.toPx(), by - 1.4.dp.toPx()))
                    drawCircle(color = rimCol.copy(alpha = alpha), radius = rPx, center = Offset(bx, by))
                    drawCircle(color = bubbleTint.copy(alpha = alpha), radius = rPx * 0.86f, center = Offset(bx - rPx * 0.08f, by - rPx * 0.08f))
                    drawCircle(color = specCol.copy(alpha = 0.75f * alpha), radius = rPx * 0.34f, center = Offset(bx - rPx * 0.32f, by - rPx * 0.32f))
                } else {
                    val popFrac = ((rawLife - 0.82f) / 0.18f).coerceIn(0f, 1f)
                    val fade = (1f - popFrac).coerceIn(0f, 1f)
                    val baseR = b.sizeDp.dp.toPx() * 1.18f
                    val popCol = when {
                        isDisconnecting || isError -> p.danger
                        isConnected -> p.emerald
                        else -> p.accentGold
                    }
                    drawCircle(
                        color = popCol.copy(alpha = 0.72f * fade),
                        radius = baseR * (1.0f + 1.15f * popFrac),
                        center = Offset(bx, by),
                        style = Stroke(width = (1.6f * fade).dp.toPx().coerceAtLeast(0.5f))
                    )
                    for (d in 0 until 6) {
                        val dropAng = (d * (PI / 3.0)) + b.angleRad
                        val dropDist = baseR * (0.75f + 1.65f * popFrac)
                        drawCircle(
                            color = popCol.copy(alpha = 0.86f * fade),
                            radius = (1.9f * fade).dp.toPx().coerceAtLeast(0.5f),
                            center = Offset(
                                bx + (cos(dropAng) * dropDist).toFloat(),
                                by + (sin(dropAng) * dropDist).toFloat()
                            )
                        )
                    }
                }
            }

            // 2. Seamless One-Piece Morphing Neumorphic Center Orb
            val breathScale = 1.0f + 0.032f * sin(breathPhase)
            val baseBlobR = (minDim * 0.32f).coerceIn(58.dp.toPx(), 78.dp.toPx()) * breathScale
            val morphAmp = when {
                isConnecting || isDisconnecting -> baseBlobR * 0.11f
                isConnected -> baseBlobR * 0.082f
                else -> baseBlobR * 0.065f
            }

            blobPath.reset()
            val steps = 64
            for (s in 0..steps) {
                val theta = (s.toFloat() / steps.toFloat()) * (2.0 * PI).toFloat()
                val harmonic =
                    0.46f * sin(3f * theta + phase1) +
                    0.35f * cos(2f * theta - phase2) +
                    0.19f * sin(4f * theta + phase3)
                val r = baseBlobR + morphAmp * harmonic
                val x = cx + r * cos(theta)
                val y = cy + r * sin(theta)
                if (s == 0) blobPath.moveTo(x, y) else blobPath.lineTo(x, y)
            }
            blobPath.close()

            val shadowOff = 7.2.dp.toPx()
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawCircle(cx + shadowOff, cy + shadowOff, baseBlobR * 0.96f, darkShadowPaint)
                canvas.nativeCanvas.drawCircle(cx - shadowOff, cy - shadowOff, baseBlobR * 0.96f, lightShadowPaint)
            }

            val unifiedBrush = when {
                isDisconnecting -> Brush.linearGradient(
                    colors = listOf(Color(0xFFFB923C), Color(0xFFEF4444), Color(0xFFB91C1C)),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
                // ALAN_PATCH_KIT_V281:orb_gradient_sync
                isConnected -> Brush.linearGradient(
                    colors = listOf(
                        lerp(p.emerald, Color.White, 0.28f),
                        p.emerald,
                        lerp(p.emerald, Color.Black, 0.28f)
                    ),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
                isConnecting -> Brush.linearGradient(
                    colors = listOf(Color(0xFFFDE047), p.accentGold, Color(0xFFD97706)),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
                isError -> Brush.linearGradient(
                    colors = listOf(Color(0xFFF87171), p.danger, Color(0xFFB91C1C)),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
                isDark -> Brush.linearGradient(
                    colors = listOf(Color(0xFF283042), Color(0xFF1E232E), Color(0xFF161A23)),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
                else -> Brush.linearGradient(
                    colors = listOf(Color(0xFFFFFFFF), Color(0xFFE6ECF5), Color(0xFFD3DFEE)),
                    start = Offset(cx - baseBlobR, cy - baseBlobR),
                    end = Offset(cx + baseBlobR, cy + baseBlobR)
                )
            }
            drawPath(path = blobPath, brush = unifiedBrush)
        }

        // ALAN_PATCH_KIT_V281:orb_contrast_sync
        val contentColor = when {
            isDisconnecting || isError -> Color.White
            isConnected -> if (p.emerald.luminance() > 0.45f) Color(0xFF0F172A) else Color.White
            isConnecting -> if (p.accentGold.luminance() > 0.45f) Color(0xFF0F172A) else Color.White
            else -> p.textPrimary
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.PowerSettingsNew,
                contentDescription = centerLabel,
                tint = if (!isConnected && !isConnecting && !isDisconnecting && !isError) p.accentGold else contentColor,
                modifier = Modifier.size(36.dp)
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = centerLabel,
                color = contentColor,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 14.5.sp,
                maxLines = 1
            )
            if (isConnecting && progressPercent > 0) {
                LtrContent {
                    Text(
                        text = "${progressPercent.coerceIn(1, 99)}%",
                        color = contentColor.copy(alpha = 0.85f),
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.5.sp
                    )
                }
            }
        }
    }
}

@Composable
fun JustifiedCountryFlagsBar(
    originCountryName: String,
    destCountryCode: String,
    destCountryName: String,
    destFlagEmoji: String,
    destStripeColors: List<Long>,
    destAccentLong: Long,
    egressIp: String,
    pingMs: Int,
    isConnected: Boolean,
    isConnecting: Boolean
) {
    val p = LocalAlanPalette.current
    val capsuleColor = if (isConnected) p.emerald else if (isConnecting) p.accentGold else p.textSecondary
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .alanGlassCard(highlighted = isConnected, cornerRadius = 16.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(text = "مبدا: ${originCountryName.ifBlank { "ایران" }}", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Outlined.Lock, null, tint = capsuleColor, modifier = Modifier.size(12.dp))
            Text(
                text = if (isConnected && pingMs > 0) "$pingMs ms" else if (isConnected) "متصل" else "آماده",
                color = capsuleColor,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 10.5.sp
            )
        }
        Text(text = "مقصد: ${destCountryName.ifBlank { "خودکار" }}", color = p.textPrimary, fontWeight = FontWeight.Bold, fontSize = 11.sp)
    }
}

@Composable
fun LiveSparklineCanvas(
    samples: List<Float>,
    isConnected: Boolean,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    val path = remember { Path() }
    Canvas(modifier = modifier.fillMaxWidth().height(20.dp)) {
        val w = size.width
        val h = size.height
        path.reset()
        for (i in 0..24) {
            val f = i / 24f
            val x = f * w
            val y = (h * 0.55f) + sin(f * 4f * PI.toFloat()) * (if (isConnected) 3.dp.toPx() else 1.5.dp.toPx())
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, lineColor.copy(alpha = 0.65f), style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}
