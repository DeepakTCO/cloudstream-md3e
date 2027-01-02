package com.lagradost.cloudstream3.ui.splash

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.core.graphics.PathParser
import com.lagradost.cloudstream3.R
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val CLOUD_PATH_DATA =
    "M270,682 A81,81 0 0 1 257,521 A112,112 0 0 1 406,394 A142,142 0 0 1 658,445 A90,90 0 0 1 745,520 A81,81 0 0 1 754,682 Z"

private const val MIN_SPLASH_MS = 1_150f
private const val MAX_WAIT_MS = 4_000f
private const val EXIT_DURATION_MS = 480f

private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)
private fun lerpF(a: Float, b: Float, t: Float): Float = a + (b - a) * t
private fun easeOutCubic(t: Float): Float = 1f - (1f - t).pow(3)
private fun easeInOutCubic(t: Float): Float =
    if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f

/**
 * Silky-smooth 60/120fps MD3E splash overlay matching the approved preview:
 * - Overshoot cloud pop-in + gentle breathing float + ambient radial glow
 * - Diagonal sheen sweep clipped inside the real cloud vector
 * - MaterialStream wordmark rise (Nunito Bold) + 3 rhythmic pill dots
 * - Hardware-accelerated circular iris reveal straight into Home (no ripple rings)
 *
 * Drives all transforms and canvas draws strictly inside draw/graphicsLayer lambdas
 * so recomposition cost during animation is zero.
 */
@Composable
fun AnimatedSplashOverlay(
    palette: SplashPreferences.SplashPalette,
    isContentReady: () -> Boolean,
    onRevealStarted: () -> Unit,
    onFinished: () -> Unit,
    skipCircularReveal: Boolean = false,
) {
    val elapsedMs = remember { mutableFloatStateOf(0f) }
    val exitStartMs = remember { mutableFloatStateOf(-1f) }
    val isExiting = remember { androidx.compose.runtime.mutableStateOf(false) }

    // Parse & center the exact launcher cloud path once (zero per-frame allocation).
    val cloudPath = remember {
        val raw = PathParser.createPathFromPathData(CLOUD_PATH_DATA).asComposePath()
        val bounds = raw.getBounds()
        val m = Matrix().apply {
            translate(
                x = -bounds.center.x,
                y = -bounds.center.y,
            )
        }
        Path().apply {
            addPath(raw)
            transform(m)
        }
    }
    val cloudBounds = remember(cloudPath) { cloudPath.getBounds() }
    val nunitoBold = remember { FontFamily(Font(R.font.nunito_bold, FontWeight.Bold)) }

    // Single monotonic frame-clock loop locked to display refresh rate (60/90/120Hz).
    LaunchedEffect(Unit) {
        val firstFrameNanos = withFrameNanos { it }
        while (true) {
            val nowMs = withFrameNanos { (it - firstFrameNanos) / 1_000_000f }
            elapsedMs.floatValue = nowMs

            if (exitStartMs.floatValue < 0f) {
                val ready = isContentReady()
                if ((nowMs >= MIN_SPLASH_MS && ready) || nowMs >= MAX_WAIT_MS) {
                    exitStartMs.floatValue = nowMs
                    if (!isExiting.value) {
                        isExiting.value = true
                        onRevealStarted()
                    }
                }
            } else {
                val exitElapsed = nowMs - exitStartMs.floatValue
                if (exitElapsed >= EXIT_DURATION_MS) {
                    onFinished()
                    break
                }
            }
        }
    }

    val blockerModifier = if (!isExiting.value) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                }
            }
        }
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(blockerModifier),
        contentAlignment = Alignment.Center,
    ) {
        // Layer 1: Full-screen background with offscreen BlendMode.Clear circular iris punch-out.
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val t = elapsedMs.floatValue
            val exitStart = exitStartMs.floatValue
            val revealP = if (exitStart >= 0f) clamp01((t - exitStart) / EXIT_DURATION_MS) else 0f
            val revealEase = easeInOutCubic(revealP)

            // Base splash surface: smooth alpha fade into profile switcher, or soft backdrop under iris reveal.
            drawRect(
                color = palette.background,
                alpha = if (skipCircularReveal) 1f - revealEase else 1f - revealEase * 0.25f,
            )

            // Soft radial ambient glow behind the cloud
            val haloP = clamp01(t / 560f)
            val haloFadeOut = 1f - clamp01(revealP * 1.4f)
            val breath = if (exitStart < 0f) {
                sin((t / 640f) * PI).toFloat() * 0.045f
            } else {
                0f
            }
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val haloRadius = (130.dp.toPx() * (lerpF(0.65f, 1.15f, easeOutCubic(haloP)) + breath * 1.4f))
                .coerceAtLeast(1f)
            val haloAlpha = (easeOutCubic(haloP) * (0.28f + breath * 0.6f) * haloFadeOut).coerceIn(0f, 1f)
            if (haloAlpha > 0.005f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.primary.copy(alpha = haloAlpha), Color.Transparent),
                        center = center,
                        radius = haloRadius,
                    ),
                    radius = haloRadius,
                    center = center,
                )
            }

            // Expanding circular iris hole revealing Home cleanly underneath (skipped for multi-profile switcher fade).
            if (!skipCircularReveal && revealP > 0f) {
                val maxRadius = hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.72f
                drawCircle(
                    color = Color.Transparent,
                    radius = max(1f, revealEase * maxRadius),
                    center = center,
                    blendMode = BlendMode.Clear,
                )
            }
        }

        // Layer 2: Cloud icon dead-centered at (0.5w, 0.5h), starting at scale 1.0 / alpha 1.0
        // to match the final frame of Stage 1's splash_cloud_animated.xml with zero flicker.
        Canvas(
            modifier = Modifier
                .size(116.dp)
                .graphicsLayer {
                    val t = elapsedMs.floatValue
                    val exitStart = exitStartMs.floatValue
                    val breath = if (exitStart < 0f) {
                        sin((t / 640f) * PI).toFloat() * 0.045f
                    } else {
                        0f
                    }
                    val floatY = if (exitStart < 0f) {
                        -sin((t / 1_280f) * PI * 2.0).toFloat() * 3.dp.toPx()
                    } else {
                        0f
                    }
                    val revealP = if (exitStart >= 0f) clamp01((t - exitStart) / EXIT_DURATION_MS) else 0f
                    val revealEase = easeInOutCubic(revealP)
                    val exitScale = 1f + revealEase * 0.55f
                    val fadeOut = 1f - clamp01(revealP * 1.85f)

                    scaleX = (1f + breath) * exitScale
                    scaleY = (1f + breath) * exitScale
                    translationY = floatY
                    alpha = fadeOut
                },
        ) {
            val t = elapsedMs.floatValue
            val maxDim = max(cloudBounds.width, cloudBounds.height).coerceAtLeast(1f)
            val targetScale = (min(size.width, size.height) * 0.88f) / maxDim

            withTransform({
                translate(left = size.width * 0.5f, top = size.height * 0.5f)
                scale(scaleX = targetScale, scaleY = targetScale, pivot = Offset.Zero)
            }) {
                drawPath(path = cloudPath, color = palette.primary)

                // Smooth diagonal sheen sweep clipped to the cloud silhouette
                val sheenP = clamp01((t - 230f) / 760f)
                if (sheenP > 0f && sheenP < 1f) {
                    val sheenX = lerpF(-620f, 620f, easeInOutCubic(sheenP))
                    clipPath(cloudPath) {
                        rotate(degrees = 18f, pivot = Offset.Zero) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0f),
                                        Color.White.copy(alpha = if (palette.isDark) 0.44f else 0.58f),
                                        Color.White.copy(alpha = 0f),
                                    ),
                                    startX = sheenX - 150f,
                                    endX = sheenX + 150f,
                                ),
                                topLeft = Offset(sheenX - 150f, -450f),
                                size = Size(300f, 900f),
                            )
                        }
                    }
                }
            }
        }

        // Layer 3: Wordmark + 3 rhythmic pill dots tucked cleanly below the centered cloud.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = 66.dp)
                .graphicsLayer {
                    val t = elapsedMs.floatValue
                    val exitStart = exitStartMs.floatValue
                    val wmIn = easeOutCubic(clamp01(t / 420f))
                    val revealP = if (exitStart >= 0f) clamp01((t - exitStart) / 240f) else 0f
                    val wmOut = 1f - revealP
                    alpha = wmIn * wmOut
                    translationY = lerpF(12.dp.toPx(), 0f, wmIn) - (1f - wmOut) * 6.dp.toPx()
                },
        ) {
            Text(
                text = "MaterialStream",
                color = palette.text,
                fontFamily = nunitoBold,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                letterSpacing = (-0.3).sp,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Canvas(
                modifier = Modifier
                    .width(72.dp)
                    .height(8.dp),
            ) {
                val t = elapsedMs.floatValue
                val dotH = 6.dp.toPx()
                val gap = 6.dp.toPx()
                val corner = androidx.compose.ui.geometry.CornerRadius(dotH * 0.5f, dotH * 0.5f)
                val w0 = lerpF(6f, 18f, sin(((t - 80f) / 220f)).toFloat().coerceAtLeast(0f)).dp.toPx()
                val w1 = lerpF(6f, 18f, sin(((t - 80f) / 220f) - 0.9f).toFloat().coerceAtLeast(0f)).dp.toPx()
                val w2 = lerpF(6f, 18f, sin(((t - 80f) / 220f) - 1.8f).toFloat().coerceAtLeast(0f)).dp.toPx()
                val a0 = lerpF(0.35f, 1f, sin(((t - 80f) / 220f)).toFloat().coerceAtLeast(0f))
                val a1 = lerpF(0.35f, 1f, sin(((t - 80f) / 220f) - 0.9f).toFloat().coerceAtLeast(0f))
                val a2 = lerpF(0.35f, 1f, sin(((t - 80f) / 220f) - 1.8f).toFloat().coerceAtLeast(0f))
                val totalW = w0 + w1 + w2 + gap * 2f
                var x = (size.width - totalW) * 0.5f
                val y = (size.height - dotH) * 0.5f

                drawRoundRect(
                    color = palette.primary.copy(alpha = a0),
                    topLeft = Offset(x, y),
                    size = Size(w0, dotH),
                    cornerRadius = corner,
                )
                x += w0 + gap
                drawRoundRect(
                    color = palette.primary.copy(alpha = a1),
                    topLeft = Offset(x, y),
                    size = Size(w1, dotH),
                    cornerRadius = corner,
                )
                x += w1 + gap
                drawRoundRect(
                    color = palette.primary.copy(alpha = a2),
                    topLeft = Offset(x, y),
                    size = Size(w2, dotH),
                    cornerRadius = corner,
                )
            }
        }
    }
}

/**
 * Circular iris reveal overlay used when launching Home straight from the Profile Switcher.
 * Reuses the exact same timing, easing, radial glow, and BlendMode.Clear iris punch-out as
 * [AnimatedSplashOverlay] so the selected profile avatar centered on screen reveals Home
 * seamlessly with zero flicker.
 */
@Composable
fun ProfileRevealOverlay(
    palette: SplashPreferences.SplashPalette,
    avatarContent: @Composable () -> Unit,
    profileName: String,
    isContentReady: () -> Boolean,
    onRevealStarted: () -> Unit,
    onFinished: () -> Unit,
) {
    val elapsedMs = remember { mutableFloatStateOf(0f) }
    val exitStartMs = remember { mutableFloatStateOf(-1f) }
    val isExiting = remember { androidx.compose.runtime.mutableStateOf(false) }
    val nunitoBold = remember { FontFamily(Font(R.font.nunito_bold, FontWeight.Bold)) }

    LaunchedEffect(Unit) {
        val firstFrameNanos = withFrameNanos { it }
        while (true) {
            val nowMs = withFrameNanos { (it - firstFrameNanos) / 1_000_000f }
            elapsedMs.floatValue = nowMs

            if (exitStartMs.floatValue < 0f) {
                val ready = isContentReady()
                if ((nowMs >= 260f && ready) || nowMs >= 1_800f) {
                    exitStartMs.floatValue = nowMs
                    if (!isExiting.value) {
                        isExiting.value = true
                        onRevealStarted()
                    }
                }
            } else {
                val exitElapsed = nowMs - exitStartMs.floatValue
                if (exitElapsed >= EXIT_DURATION_MS) {
                    onFinished()
                    break
                }
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
        ) {
            val t = elapsedMs.floatValue
            val exitStart = exitStartMs.floatValue
            val revealP = if (exitStart >= 0f) clamp01((t - exitStart) / EXIT_DURATION_MS) else 0f
            val revealEase = easeInOutCubic(revealP)

            drawRect(
                color = palette.background,
                alpha = 1f - revealEase * 0.25f,
            )

            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val haloFadeOut = 1f - clamp01(revealP * 1.4f)
            val haloRadius = (150.dp.toPx() * (1f + revealEase * 0.25f)).coerceAtLeast(1f)
            val haloAlpha = (0.30f * haloFadeOut).coerceIn(0f, 1f)
            if (haloAlpha > 0.005f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.primary.copy(alpha = haloAlpha), Color.Transparent),
                        center = center,
                        radius = haloRadius,
                    ),
                    radius = haloRadius,
                    center = center,
                )
            }

            if (revealP > 0f) {
                val maxRadius = hypot(size.width.toDouble(), size.height.toDouble()).toFloat() * 0.72f
                drawCircle(
                    color = Color.Transparent,
                    radius = max(1f, revealEase * maxRadius),
                    center = center,
                    blendMode = BlendMode.Clear,
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                val t = elapsedMs.floatValue
                val exitStart = exitStartMs.floatValue
                val revealP = if (exitStart >= 0f) clamp01((t - exitStart) / EXIT_DURATION_MS) else 0f
                val revealEase = easeInOutCubic(revealP)
                val exitScale = 1f + revealEase * 0.45f
                val fadeOut = 1f - clamp01(revealP * 1.85f)
                scaleX = exitScale
                scaleY = exitScale
                alpha = fadeOut
            },
        ) {
            Box(modifier = Modifier.size(136.dp), contentAlignment = Alignment.Center) {
                avatarContent()
            }
            if (profileName.isNotBlank()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = profileName,
                    color = palette.text,
                    fontFamily = nunitoBold,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp,
                    letterSpacing = (-0.2).sp,
                )
            }
        }
    }
}

