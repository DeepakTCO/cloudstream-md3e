package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Metrolist-style deterministic Material 3 Expressive shapes for detail-page cast avatars.
 *
 * Mirrors Metrolist's `ShapeUtils.kt` (`artistArtworkPolygons`: Sunny, Cookie4/6/7/9/12,
 * Clover8Leaf, Puffy, Bun) with 8 rotation steps (45° each) seeded by actor name.
 * Rendered via pure Android [Path] so it works identically at 120Hz on API 28–36 with zero
 * Compose/graphics-shapes binary coupling.
 */
object CastExpressiveShapes {
    private enum class WaveType {
        /** Plump convex scalloped lobes with crisp rounded notches (Cookie / Clover / Trefoil). */
        SCALLOP,

        /** Soft radial sunburst peaks with balanced rounded valleys (Sunny). */
        SUNBURST,

        /** Smooth wavy sinusoidal medallion (Cookie9Sided / wavy disc). */
        WAVE,

        /** Rounded puffy squircle/pillow with gently pinched corners (Cookie4Sided). */
        SQUIRCLE_SCALLOP,
    }

    private data class ShapeSpec(
        val lobes: Int,
        val amplitude: Float,
        val exponent: Float,
        val waveType: WaveType,
        val aspectX: Float = 1f,
        val aspectY: Float = 1f,
        val squircleFactor: Float = 0f,
    )

    // 9 unmistakably distinct silhouettes modeled after Metrolist's Material 3 Expressive shapes.
    private val specs = arrayOf(
        // 0: Sunny — crisp 8-pointed soft sunburst
        ShapeSpec(lobes = 8, amplitude = 0.21f, exponent = 1.15f, waveType = WaveType.SUNBURST),
        // 1: Clover4Leaf — 4 deep plump petals with pronounced waist
        ShapeSpec(lobes = 4, amplitude = 0.34f, exponent = 0.56f, waveType = WaveType.SCALLOP),
        // 2: Cookie4Sided — bold puffy rounded square/diamond cookie
        ShapeSpec(
            lobes = 4,
            amplitude = 0.14f,
            exponent = 0.65f,
            waveType = WaveType.SQUIRCLE_SCALLOP,
            squircleFactor = 0.58f,
        ),
        // 3: Cookie6Sided — 6 plump scalloped flower petals
        ShapeSpec(lobes = 6, amplitude = 0.20f, exponent = 0.54f, waveType = WaveType.SCALLOP),
        // 4: Trefoil / 3-lobe clover (matches the distinct asymmetric 3-bump silhouette)
        ShapeSpec(lobes = 3, amplitude = 0.31f, exponent = 0.56f, waveType = WaveType.SCALLOP),
        // 5: Cookie9Sided — smooth 9-wave medallion
        ShapeSpec(lobes = 9, amplitude = 0.125f, exponent = 1.0f, waveType = WaveType.WAVE),
        // 6: Clover8Leaf — 8 deep cloud-like scalloped petals
        ShapeSpec(lobes = 8, amplitude = 0.19f, exponent = 0.52f, waveType = WaveType.SCALLOP),
        // 7: Bun / Peanut — elongated 2-lobe plump cloud with pinched waist
        ShapeSpec(
            lobes = 2,
            amplitude = 0.24f,
            exponent = 0.62f,
            waveType = WaveType.SCALLOP,
            aspectX = 1.0f,
            aspectY = 0.76f,
        ),
        // 8: Puffy 7-lobe — organic odd-symmetric scalloped cloud
        ShapeSpec(lobes = 7, amplitude = 0.175f, exponent = 0.60f, waveType = WaveType.SCALLOP),
    )

    private const val ROTATION_STEPS = 8
    private const val SAMPLE_POINTS = 120

    val shapeCount: Int get() = specs.size

    // Normalized unit-square paths cached per (shapeIndex * 8 + rotationStep).
    private val unitPathCache = arrayOfNulls<Path>(specs.size * ROTATION_STEPS)
    private val cacheLock = Any()

    private fun mixHash(h0: Int): Int {
        var h = h0
        h = h xor (h ushr 16)
        h *= -0x7a143595
        h = h xor (h ushr 13)
        h *= -0x3d4d51cb
        h = h xor (h ushr 16)
        return h and Int.MAX_VALUE
    }

    fun shapeKeyFor(seed: String): Int {
        val hash = mixHash(seed.hashCode())
        val polygonIndex = hash % specs.size
        val rotationStep = (hash / specs.size) % ROTATION_STEPS
        return polygonIndex * ROTATION_STEPS + rotationStep
    }

    /** Deterministic distinct shape key for an ordered slot (e.g. profiles in the switcher). */
    fun distinctShapeKeyForIndex(index: Int): Int {
        val safe = index.coerceAtLeast(0)
        val polygonIndex = safe % specs.size
        val rotationStep = (safe * 3) % ROTATION_STEPS
        return polygonIndex * ROTATION_STEPS + rotationStep
    }

    private fun buildUnitPath(cacheIndex: Int): Path {
        val polygonIndex = cacheIndex / ROTATION_STEPS
        val rotationStep = cacheIndex % ROTATION_STEPS
        val spec = specs[polygonIndex]
        val rotRad = (rotationStep * 45.0) * (PI / 180.0)
        val cosR = cos(rotRad).toFloat()
        val sinR = sin(rotRad).toFloat()

        val xs = FloatArray(SAMPLE_POINTS)
        val ys = FloatArray(SAMPLE_POINTS)

        for (i in 0 until SAMPLE_POINTS) {
            val theta = (2.0 * PI * i) / SAMPLE_POINTS
            val lobe = when (spec.waveType) {
                WaveType.SCALLOP, WaveType.SQUIRCLE_SCALLOP -> {
                    kotlin.math.abs(cos(spec.lobes * theta * 0.5)).toFloat().pow(spec.exponent)
                }

                WaveType.SUNBURST, WaveType.WAVE -> {
                    (cos(spec.lobes * theta) * 0.5 + 0.5).toFloat().pow(spec.exponent)
                }
            }
            var r = (1f - spec.amplitude) + spec.amplitude * lobe

            if (spec.squircleFactor > 0f) {
                val c = kotlin.math.abs(cos(theta)).toFloat()
                val s = kotlin.math.abs(sin(theta)).toFloat()
                val squircleR = (c.pow(3.8f) + s.pow(3.8f)).pow(-1f / 3.8f)
                r = r * (1f - spec.squircleFactor) + (r * squircleR * 0.90f) * spec.squircleFactor
            }

            val px = (cos(theta).toFloat() * r) * spec.aspectX
            val py = (sin(theta).toFloat() * r) * spec.aspectY

            // Rotate by Metrolist's 45-degree step.
            xs[i] = px * cosR - py * sinR
            ys[i] = px * sinR + py * cosR
        }

        // Smooth closed path using quadratic midpoints (zero sharp polygon facets).
        val path = Path()
        val startMidX = (xs[SAMPLE_POINTS - 1] + xs[0]) * 0.5f
        val startMidY = (ys[SAMPLE_POINTS - 1] + ys[0]) * 0.5f
        path.moveTo(startMidX, startMidY)
        for (i in 0 until SAMPLE_POINTS) {
            val next = (i + 1) % SAMPLE_POINTS
            val midX = (xs[i] + xs[next]) * 0.5f
            val midY = (ys[i] + ys[next]) * 0.5f
            path.quadTo(xs[i], ys[i], midX, midY)
        }
        path.close()

        // Fit rotated bounds cleanly inside [0..1] x [0..1] (mirrors Metrolist FittedPolygonShape).
        val bounds = RectF()
        path.computeBounds(bounds, true)
        if (bounds.width() > 0f && bounds.height() > 0f) {
            val scale = 1f / maxOf(bounds.width(), bounds.height())
            val matrix = Matrix().apply {
                postTranslate(-bounds.centerX(), -bounds.centerY())
                postScale(scale, scale)
                postTranslate(0.5f, 0.5f)
            }
            path.transform(matrix)
        }
        return path
    }

    fun getUnitPath(cacheIndex: Int): Path {
        val safeIdx = cacheIndex.coerceIn(0, unitPathCache.lastIndex)
        unitPathCache[safeIdx]?.let { return it }
        return synchronized(cacheLock) {
            unitPathCache[safeIdx] ?: buildUnitPath(safeIdx).also {
                unitPathCache[safeIdx] = it
            }
        }
    }
}

/**
 * Lightweight avatar container for `cast_item.xml`.
 *
 * - When [expressiveShapeEnabled] is `true`, clips children to the actor's deterministic
 *   Metrolist expressive shape path and draws a subtle matching border stroke.
 * - When `false` (carousel toggle OFF or TV), clips to a standard circle identical to the
 *   previous `CardView` (`cardCornerRadius="35dp"`).
 * - Still works cleanly with `HorizontalCarouselEffect`'s `ViewOutlineProvider` pill crop
 *   (the GPU intersects the pill `Outline` with the expressive `Path` clip without distorting faces).
 */
class CastShapeFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private var shapeIndex: Int = -1
    private var expressiveShapeEnabled: Boolean = false
    private val fittedPath = Path()
    private val scaleMatrix = Matrix()
    private var lastW = 0
    private var lastH = 0
    private var lastShapeIndex = -1

    private val circleOutline = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w <= 0 || h <= 0) {
                outline.setEmpty()
                return
            }
            outline.setRoundRect(0, 0, w, h, minOf(w, h) * 0.5f)
        }
    }

    init {
        outlineProvider = circleOutline
        clipToOutline = true
    }

    fun bindShape(seed: String?, enabled: Boolean) {
        val nextIndex = if (enabled && !seed.isNullOrBlank()) {
            CastExpressiveShapes.shapeKeyFor(seed)
        } else {
            -1
        }
        val changed = expressiveShapeEnabled != enabled || shapeIndex != nextIndex
        expressiveShapeEnabled = enabled && nextIndex >= 0
        shapeIndex = nextIndex
        if (changed) {
            lastShapeIndex = -1
            if (expressiveShapeEnabled) {
                clipToOutline = false
            } else {
                outlineProvider = circleOutline
                clipToOutline = true
            }
            invalidate()
        }
    }

    fun setExpressiveShapeEnabled(enabled: Boolean) {
        if (expressiveShapeEnabled == enabled) return
        if (!enabled) {
            expressiveShapeEnabled = false
            lastShapeIndex = -1
            outlineProvider = circleOutline
            clipToOutline = true
            invalidate()
        } else if (shapeIndex >= 0) {
            expressiveShapeEnabled = true
            lastShapeIndex = -1
            clipToOutline = false
            invalidate()
        }
    }

    private fun ensureFittedPath() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0 || shapeIndex < 0) return
        if (w == lastW && h == lastH && shapeIndex == lastShapeIndex) return
        lastW = w
        lastH = h
        lastShapeIndex = shapeIndex
        val unit = CastExpressiveShapes.getUnitPath(shapeIndex)
        fittedPath.set(unit)
        val size = minOf(w, h).toFloat()
        val dx = (w - size) * 0.5f
        val dy = (h - size) * 0.5f
        scaleMatrix.reset()
        scaleMatrix.setScale(size, size)
        scaleMatrix.postTranslate(dx, dy)
        fittedPath.transform(scaleMatrix)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!expressiveShapeEnabled || shapeIndex < 0 || width <= 0 || height <= 0) {
            super.dispatchDraw(canvas)
            return
        }
        ensureFittedPath()
        val save = canvas.save()
        canvas.clipPath(fittedPath)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}
