package com.lagradost.cloudstream3.ui.result

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.lagradost.cloudstream3.R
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
    private data class ShapeSpec(
        val lobes: Int,
        val amplitude: Float,
        val sharpness: Float,
        val squircleFactor: Float = 0f,
        val aspectX: Float = 1f,
        val aspectY: Float = 1f,
    )

    // Matches the 9 polygons in Metrolist's ShapeUtils.kt artistArtworkPolygons.
    private val specs = arrayOf(
        ShapeSpec(lobes = 8, amplitude = 0.135f, sharpness = 1.0f),                                   // Sunny
        ShapeSpec(lobes = 4, amplitude = 0.115f, sharpness = 0.85f, squircleFactor = 0.35f),          // Cookie4Sided
        ShapeSpec(lobes = 6, amplitude = 0.115f, sharpness = 0.90f),                                  // Cookie6Sided
        ShapeSpec(lobes = 7, amplitude = 0.105f, sharpness = 0.90f),                                  // Cookie7Sided
        ShapeSpec(lobes = 9, amplitude = 0.090f, sharpness = 0.95f),                                  // Cookie9Sided
        ShapeSpec(lobes = 12, amplitude = 0.072f, sharpness = 1.0f),                                  // Cookie12Sided
        ShapeSpec(lobes = 8, amplitude = 0.165f, sharpness = 1.35f),                                  // Clover8Leaf
        ShapeSpec(lobes = 4, amplitude = 0.090f, sharpness = 0.70f, squircleFactor = 0.55f),          // Puffy
        ShapeSpec(lobes = 2, amplitude = 0.085f, sharpness = 0.85f, squircleFactor = 0.30f, aspectX = 1.0f, aspectY = 0.92f), // Bun
    )

    private const val ROTATION_STEPS = 8
    private const val SAMPLE_POINTS = 96

    // Normalized unit-square paths cached per (shapeIndex * 8 + rotationStep).
    private val unitPathCache = arrayOfNulls<Path>(specs.size * ROTATION_STEPS)
    private val cacheLock = Any()

    fun shapeKeyFor(seed: String): Int {
        val hash = seed.hashCode() and Int.MAX_VALUE
        val polygonIndex = hash % specs.size
        val rotationStep = (hash / specs.size) % ROTATION_STEPS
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
            val rawWave = (cos(spec.lobes * theta) * 0.5 + 0.5).toFloat()
            val lobe = rawWave.pow(spec.sharpness)
            var r = (1f - spec.amplitude) + spec.amplitude * lobe

            if (spec.squircleFactor > 0f) {
                val c = kotlin.math.abs(cos(theta)).toFloat()
                val s = kotlin.math.abs(sin(theta)).toFloat()
                val squircleR = (c.pow(3.2f) + s.pow(3.2f)).pow(-1f / 3.2f)
                r = r * (1f - spec.squircleFactor) + (r * squircleR * 0.92f) * spec.squircleFactor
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

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * context.resources.displayMetrics.density
        color = ContextCompat.getColor(context, R.color.white_attr_20)
    }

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
            if (!expressiveShapeEnabled) {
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
        // Draw stroke inside the clipped path so edges stay crisp even on hardware anti-aliasing.
        canvas.drawPath(fittedPath, strokePaint)
        canvas.restoreToCount(save)
    }
}
