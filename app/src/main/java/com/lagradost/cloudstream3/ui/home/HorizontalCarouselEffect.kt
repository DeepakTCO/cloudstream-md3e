package com.lagradost.cloudstream3.ui.home

import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.result.LinearListLayout
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * High-refresh (120Hz) Metrolist-style Material 3 Expressive horizontal carousel effect
 * for horizontal [RecyclerView] rows without altering full-size poster widths or heights.
 *
 * Performance guarantees for locked 120Hz scrolling:
 * - Zero `requestLayout()`, zero `layoutParams` mutations, zero per-frame allocations.
 * - Eliminates Skia `saveLayerAlpha` offscreen passes by disabling overlapping rendering on
 *   leaf caption/shadow views and skipping invisible children.
 * - Uses exact 1px-stepped `inset + visInt` outline bounds synced directly with `translationX`
 *   so there is zero 2px rounding jitter or horizontal micro-shutter.
 * - Uses O(1) end-of-list detection (`findViewByPosition(itemCount - 1)`) instead of traversing
 *   all items with `computeHorizontalScrollRange/Extent/Offset` on every scroll tick.
 * - Disables redundant nested scrolling and `ItemAnimator` overhead on carousel rows.
 * - Applies transforms synchronously on child attach during flings (no 1-frame `post()` lag).
 */
object HorizontalCarouselEffect {

    enum class CardMode {
        /** `home_result_grid.xml` and `home_result_grid_expanded.xml` poster/thumbnail rows. */
        POSTER,

        /** `cast_item.xml` circular cast & crew rows. */
        CAST,
    }

    // Matches Metrolist's HorizontalMultiBrowseCarousel visual rhythm (2 full + 1 medium + 1 pill).
    private const val MEDIUM_RATIO = 0.64f
    private const val SMALL_RATIO = 0.36f
    private const val ALPHA_EPSILON = 0.004f
    private const val RADIUS_EPSILON = 0.25f

    /**
     * Attaches (or updates) the carousel controller on [recyclerView] for the given [prefKey].
     * Safe to call repeatedly across adapter rebinds; only one controller is ever installed.
     */
    fun attach(
        recyclerView: RecyclerView,
        prefKey: String,
        mode: CardMode = CardMode.POSTER,
    ) {
        if (isLayout(TV)) return

        val existing = recyclerView.getTag(R.id.horizontal_carousel_controller) as? Controller
        if (existing != null) {
            existing.updateConfig(prefKey, mode)
            return
        }

        val controller = Controller(recyclerView, prefKey, mode)
        recyclerView.setTag(R.id.horizontal_carousel_controller, controller)
        controller.install()
    }

    /** Metrolist CarouselCaption.kt exact alpha formula. */
    private fun captionAlpha(visibleRatio: Float): Float =
        ((visibleRatio - 0.5f) * 2f).coerceIn(0f, 1f)

    private fun lerp(start: Float, end: Float, fraction: Float): Float =
        start + (end - start) * fraction

    private class PillOutlineProvider : ViewOutlineProvider() {
        var left: Int = 0
        var right: Int = 0
        var height: Int = 0
        var cornerRadius: Float = 0f

        override fun getOutline(view: View, outline: Outline) {
            if (right <= left || height <= 0) {
                outline.setEmpty()
                return
            }
            val safeRadius = cornerRadius.coerceAtMost((right - left) * 0.5f).coerceAtLeast(0f)
            outline.setRoundRect(left, 0, right, height, safeRadius)
        }
    }

    private class ChildViewState(
        val itemView: View,
        val mode: CardMode,
    ) {
        var isModified = false
        var lastShiftX = Float.NaN
        var lastAlpha = 1f
        var lastInset = -1
        var lastRight = -1
        var lastRadius = -1f
        var lastSecInset = -1
        var lastSecRight = -1
        var lastClipInset = -1
        var lastClipRight = -1

        val clipRect = Rect()
        val maskOutline = PillOutlineProvider()
        val secondaryMaskOutline = PillOutlineProvider()

        // Poster mode references
        val backgroundCard: View? =
            if (mode == CardMode.POSTER) itemView.findViewById(R.id.background_card) else null
        val posterMaskIsRoot: Boolean = backgroundCard === itemView
        val posterCornerRadius: Float =
            itemView.resources.getDimension(R.dimen.poster_corner_radius)
        val captionViews: Array<View> = if (mode == CardMode.POSTER) {
            listOfNotNull<View>(
                itemView.findViewById(R.id.imageText),
                itemView.findViewById(R.id.episode_text),
                itemView.findViewById(R.id.title_shadow),
                itemView.findViewById(R.id.text_quality),
                itemView.findViewById(R.id.text_is_dub),
                itemView.findViewById(R.id.text_is_sub),
                itemView.findViewById(R.id.text_rating),
                itemView.findViewById(R.id.text_flag),
                itemView.findViewById(R.id.watchProgress),
            ).onEach(::disableOverlappingLayerIfSafe).toTypedArray()
        } else {
            listOfNotNull<View>(
                itemView.findViewById(R.id.actor_name),
                itemView.findViewById(R.id.voice_actor_name),
                itemView.findViewById(R.id.actor_extra),
            ).onEach(::disableOverlappingLayerIfSafe).toTypedArray()
        }

        // Cast mode references
        val castPrimaryHolder: View? =
            if (mode == CardMode.CAST) itemView.findViewById(R.id.voice_actor_image_holder2) else null
        val castSecondaryHolder: View? =
            if (mode == CardMode.CAST) itemView.findViewById(R.id.voice_actor_image_holder) else null

        val originalMaskOutline: ViewOutlineProvider? = when (mode) {
            CardMode.POSTER -> backgroundCard?.outlineProvider
            CardMode.CAST -> castPrimaryHolder?.outlineProvider
        }
        val originalMaskClip: Boolean = when (mode) {
            CardMode.POSTER -> backgroundCard?.clipToOutline ?: false
            CardMode.CAST -> castPrimaryHolder?.clipToOutline ?: false
        }
        val originalSecondaryOutline: ViewOutlineProvider? = castSecondaryHolder?.outlineProvider
        val originalSecondaryClip: Boolean = castSecondaryHolder?.clipToOutline ?: false

        private fun disableOverlappingLayerIfSafe(view: View) {
            // Avoid expensive offscreen saveLayerAlpha passes on leaf views without backgrounds.
            if (view.background == null && view !is ViewGroup) {
                view.forceHasOverlappingRendering(false)
            }
        }

        fun applyContracted(
            visInt: Int,
            inset: Int,
            right: Int,
            safeRatio: Float,
            shiftX: Float,
        ) {
            val alpha = captionAlpha(safeRatio)

            if (shiftX != lastShiftX) {
                itemView.translationX = shiftX
                lastShiftX = shiftX
            }

            if (mode == CardMode.POSTER) {
                val card = backgroundCard ?: return
                val cardH = card.height
                if (cardH <= 0) return

                val radius = posterCornerRadius.coerceAtMost(visInt * 0.5f)
                if (!isModified || card.outlineProvider !== maskOutline) {
                    card.outlineProvider = maskOutline
                    card.clipToOutline = true
                }
                if (inset != lastInset || right != lastRight || abs(radius - lastRadius) > RADIUS_EPSILON) {
                    maskOutline.left = inset
                    maskOutline.right = right
                    maskOutline.height = cardH
                    maskOutline.cornerRadius = radius
                    card.invalidateOutline()
                    lastInset = inset
                    lastRight = right
                    lastRadius = radius
                }

                // For expanded layout (title below poster), clip outer itemView horizontally too
                // so fading text stays neatly aligned with the pill edges.
                if (!posterMaskIsRoot) {
                    val outerW = itemView.width
                    val outerH = itemView.height
                    if (outerW > 0 && outerH > 0) {
                        val oInset = inset.coerceIn(0, outerW)
                        val oRight = right.coerceIn(oInset, outerW)
                        if (oInset != lastClipInset || oRight != lastClipRight) {
                            clipRect.set(oInset, 0, oRight, outerH)
                            itemView.clipBounds = clipRect
                            lastClipInset = oInset
                            lastClipRight = oRight
                        }
                    }
                }
            } else {
                // CAST mode: morph circular avatar smoothly into a vertical rounded pill.
                val primary = castPrimaryHolder
                if (primary != null && primary.width > 0 && primary.height > 0) {
                    val pw = primary.width
                    val ph = primary.height
                    val pVis = (pw * safeRatio).roundToInt().coerceIn(0, pw)
                    val pInset = ((pw - pVis) / 2).coerceIn(0, pw)
                    val pRight = (pInset + pVis).coerceIn(pInset, pw)
                    val pRadius = ph * 0.5f

                    if (!isModified || primary.outlineProvider !== maskOutline) {
                        primary.outlineProvider = maskOutline
                        primary.clipToOutline = true
                    }
                    if (pInset != lastInset || pRight != lastRight || pRadius != lastRadius) {
                        maskOutline.left = pInset
                        maskOutline.right = pRight
                        maskOutline.height = ph
                        maskOutline.cornerRadius = pRadius
                        primary.invalidateOutline()
                        lastInset = pInset
                        lastRight = pRight
                        lastRadius = pRadius
                    }
                }

                val secondary = castSecondaryHolder
                if (secondary != null && secondary.visibility == View.VISIBLE && secondary.width > 0 && secondary.height > 0) {
                    val sw = secondary.width
                    val sh = secondary.height
                    val sVis = (sw * safeRatio).roundToInt().coerceIn(0, sw)
                    val sInset = ((sw - sVis) / 2).coerceIn(0, sw)
                    val sRight = (sInset + sVis).coerceIn(sInset, sw)
                    if (!isModified || secondary.outlineProvider !== secondaryMaskOutline) {
                        secondary.outlineProvider = secondaryMaskOutline
                        secondary.clipToOutline = true
                    }
                    if (sInset != lastSecInset || sRight != lastSecRight) {
                        secondaryMaskOutline.left = sInset
                        secondaryMaskOutline.right = sRight
                        secondaryMaskOutline.height = sh
                        secondaryMaskOutline.cornerRadius = sh * 0.5f
                        secondary.invalidateOutline()
                        lastSecInset = sInset
                        lastSecRight = sRight
                    }
                }
            }

            // Skip invisible children and sub-epsilon changes to minimize RenderNode dirty writes.
            if (abs(alpha - lastAlpha) > ALPHA_EPSILON || (!isModified && alpha < 1f)) {
                for (v in captionViews) {
                    if (v.visibility == View.VISIBLE) {
                        v.alpha = alpha
                    }
                }
                lastAlpha = alpha
            }

            isModified = true
        }

        fun reset() {
            if (!isModified) return
            itemView.translationX = 0f
            if (!posterMaskIsRoot || lastClipRight != -1) {
                itemView.clipBounds = null
            }

            if (mode == CardMode.POSTER) {
                backgroundCard?.let { card ->
                    card.outlineProvider = originalMaskOutline ?: ViewOutlineProvider.BACKGROUND
                    card.clipToOutline = originalMaskClip
                    card.invalidateOutline()
                }
            } else {
                castPrimaryHolder?.let { primary ->
                    val shapesEnabled = HorizontalCarouselPrefs.isEnabled(
                        primary.context,
                        HorizontalCarouselPrefs.KEY_RESULT_CAST,
                    )
                    (primary as? com.lagradost.cloudstream3.ui.result.CastShapeFrameLayout)
                        ?.setExpressiveShapeEnabled(shapesEnabled)
                    primary.findViewById<View>(R.id.actor_image)?.foreground = if (shapesEnabled) {
                        null
                    } else {
                        androidx.core.content.ContextCompat.getDrawable(
                            primary.context,
                            R.drawable.outline_big_35_gray,
                        )
                    }
                    primary.outlineProvider = originalMaskOutline ?: ViewOutlineProvider.BACKGROUND
                    primary.clipToOutline = originalMaskClip
                    primary.invalidateOutline()
                }
                castSecondaryHolder?.let { secondary ->
                    val shapesEnabled = HorizontalCarouselPrefs.isEnabled(
                        secondary.context,
                        HorizontalCarouselPrefs.KEY_RESULT_CAST,
                    )
                    (secondary as? com.lagradost.cloudstream3.ui.result.CastShapeFrameLayout)
                        ?.setExpressiveShapeEnabled(shapesEnabled)
                    secondary.findViewById<View>(R.id.voice_actor_image)?.foreground = if (shapesEnabled) {
                        null
                    } else {
                        androidx.core.content.ContextCompat.getDrawable(
                            secondary.context,
                            R.drawable.outline_big_35_gray,
                        )
                    }
                    secondary.outlineProvider = originalSecondaryOutline ?: ViewOutlineProvider.BACKGROUND
                    secondary.clipToOutline = originalSecondaryClip
                    secondary.invalidateOutline()
                }
            }

            if (lastAlpha < 1f) {
                for (v in captionViews) {
                    if (v.alpha != 1f) v.alpha = 1f
                }
            }

            lastShiftX = Float.NaN
            lastAlpha = 1f
            lastInset = -1
            lastRight = -1
            lastRadius = -1f
            lastSecInset = -1
            lastSecRight = -1
            lastClipInset = -1
            lastClipRight = -1
            isModified = false
        }
    }

    private class Controller(
        private val recyclerView: RecyclerView,
        private var prefKey: String,
        private var mode: CardMode,
    ) : RecyclerView.OnScrollListener(),
        RecyclerView.OnChildAttachStateChangeListener,
        View.OnLayoutChangeListener,
        View.OnAttachStateChangeListener {

        private var installed = false
        private var lastExtraSpace = 0
        private var postScheduled = false

        private val applyRunnable = Runnable {
            postScheduled = false
            applyCarouselTransforms()
        }

        private val prefListener: (String) -> Unit = { changedKey ->
            if (changedKey == prefKey) {
                recyclerView.post {
                    if (!HorizontalCarouselPrefs.isEnabled(recyclerView.context, prefKey)) {
                        updateExtraLayoutSpace(0)
                        resetAllChildren()
                    } else {
                        applyCarouselTransforms()
                    }
                }
            }
        }

        fun updateConfig(newPrefKey: String, newMode: CardMode) {
            val changed = prefKey != newPrefKey || mode != newMode
            prefKey = newPrefKey
            mode = newMode
            if (changed) {
                resetAllChildren()
            }
            scheduleApply()
        }

        fun install() {
            if (installed) return
            installed = true
            // Eliminate nested-scroll parent dispatch & ItemAnimator overhead during 120Hz flings.
            recyclerView.isNestedScrollingEnabled = false
            recyclerView.itemAnimator = null
            recyclerView.addOnScrollListener(this)
            recyclerView.addOnChildAttachStateChangeListener(this)
            recyclerView.addOnLayoutChangeListener(this)
            recyclerView.addOnAttachStateChangeListener(this)
            if (recyclerView.isAttachedToWindow) {
                HorizontalCarouselPrefs.addChangeListener(recyclerView.context, prefListener)
            }
            scheduleApply()
        }

        override fun onViewAttachedToWindow(v: View) {
            HorizontalCarouselPrefs.addChangeListener(v.context, prefListener)
            scheduleApply()
        }

        override fun onViewDetachedFromWindow(v: View) {
            HorizontalCarouselPrefs.removeChangeListener(prefListener)
        }

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            applyCarouselTransforms()
        }

        override fun onChildViewAttachedToWindow(view: View) {
            // Apply synchronously when already laid out to avoid 1-frame fling pop-in.
            if (recyclerView.width > 0 && view.width > 0) {
                applyCarouselTransforms()
            } else {
                scheduleApply()
            }
        }

        override fun onChildViewDetachedFromWindow(view: View) {
            val state = view.getTag(R.id.horizontal_carousel_view_state) as? ChildViewState
            state?.reset()
        }

        override fun onLayoutChange(
            v: View?,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
        ) {
            applyCarouselTransforms()
        }

        private fun scheduleApply() {
            if (postScheduled) return
            postScheduled = true
            recyclerView.post(applyRunnable)
        }

        private fun updateExtraLayoutSpace(target: Int) {
            if (target == lastExtraSpace) return
            val lm = recyclerView.layoutManager as? LinearListLayout ?: return
            lm.extraTrailingLayoutSpace = target
            lastExtraSpace = target
        }

        private fun getOrCreateState(child: View): ChildViewState {
            val existing = child.getTag(R.id.horizontal_carousel_view_state) as? ChildViewState
            if (existing != null && existing.mode == mode) return existing
            existing?.reset()
            return ChildViewState(child, mode).also {
                child.setTag(R.id.horizontal_carousel_view_state, it)
            }
        }

        private fun resetAllChildren() {
            val count = recyclerView.childCount
            for (i in 0 until count) {
                val child = recyclerView.getChildAt(i) ?: continue
                (child.getTag(R.id.horizontal_carousel_view_state) as? ChildViewState)?.reset()
            }
        }

        /**
         * O(1) end-of-list blend factor:
         * - 1f while scrolling through the list (last item not laid out yet)
         * - smoothsteps 1f -> 0f as the final card arrives inside the trailing viewport edge
         * - 0f when the entire list fits on screen without scrolling
         */
        private fun computeEffectStrength(
            lm: LinearLayoutManager,
            isRtl: Boolean,
            viewportStart: Float,
            viewportEnd: Float,
            slot: Float,
            halfGap: Float,
        ): Float {
            val itemCount = lm.itemCount
            if (itemCount <= 0) return 0f

            val lastChild = lm.findViewByPosition(itemCount - 1) ?: return 1f
            val remaining = if (!isRtl) {
                (lastChild.right.toFloat() + halfGap) - viewportEnd
            } else {
                viewportStart - (lastChild.left.toFloat() - halfGap)
            }

            if (remaining <= 0f) return 0f
            val raw = (remaining / slot).coerceIn(0f, 1f)
            return raw * raw * (3f - 2f * raw)
        }

        private fun applyCarouselTransforms() {
            val childCount = recyclerView.childCount
            if (childCount == 0) return

            val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
            if (lm.orientation != RecyclerView.HORIZONTAL) return

            if (!HorizontalCarouselPrefs.isEnabled(recyclerView.context, prefKey)) {
                updateExtraLayoutSpace(0)
                resetAllChildren()
                return
            }

            val rvWidth = recyclerView.width
            if (rvWidth <= 0) return

            val isRtl = recyclerView.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val viewportStart = recyclerView.paddingLeft.toFloat()
            val viewportEnd = (rvWidth - recyclerView.paddingRight).toFloat()
            val viewportWidth = viewportEnd - viewportStart
            if (viewportWidth <= 0f) return

            val sampleChild = recyclerView.getChildAt(0) ?: return
            val itemW = sampleChild.width.toFloat()
            if (itemW <= 0f) return

            val lp = sampleChild.layoutParams as? ViewGroup.MarginLayoutParams
            val gap = ((lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)).toFloat()
            val slot = itemW + gap
            if (slot <= 0f) return

            // Keep peeking pill cards pre-laid-out just past the trailing edge (no pop-in).
            updateExtraLayoutSpace((slot * 1.45f).roundToInt())

            val effectStrength = computeEffectStrength(
                lm = lm,
                isRtl = isRtl,
                viewportStart = viewportStart,
                viewportEnd = viewportEnd,
                slot = slot,
                halfGap = gap * 0.5f,
            )
            if (effectStrength <= 0.001f) {
                resetAllChildren()
                return
            }

            val useTwoStage = viewportWidth >= slot * 2.5f
            val anchor = if (useTwoStage) {
                viewportEnd - 2f * slot
            } else {
                viewportEnd - slot
            }
            val anchorRtl = viewportStart + (viewportEnd - anchor)

            for (i in 0 until childCount) {
                val child = recyclerView.getChildAt(i) ?: continue
                val childWInt = child.width
                if (childWInt <= 0) continue
                val childW = childWInt.toFloat()

                val state = getOrCreateState(child)

                val d = if (!isRtl) {
                    child.left.toFloat() - anchor
                } else {
                    anchorRtl - child.right.toFloat()
                }

                if (d <= 0.5f) {
                    state.reset()
                    continue
                }

                val targetWidth: Float
                val targetPackedLeading: Float

                if (useTwoStage) {
                    when {
                        d <= slot -> {
                            // Stage 1: Full (100%) -> Medium (64%)
                            val t = d / slot
                            targetWidth = lerp(childW, childW * MEDIUM_RATIO, t)
                            targetPackedLeading = if (!isRtl) anchor + d else anchorRtl - d
                        }

                        d <= 2f * slot -> {
                            // Stage 2: Medium (64%) -> Small Pill (36%)
                            val t = (d - slot) / slot
                            val mW = childW * MEDIUM_RATIO
                            val sW = childW * SMALL_RATIO
                            targetWidth = lerp(mW, sW, t)
                            val leadOffset = slot + t * (mW + gap)
                            targetPackedLeading = if (!isRtl) anchor + leadOffset else anchorRtl - leadOffset
                        }

                        else -> {
                            // Stage 3: Small Pill (36%) gliding smoothly off trailing edge -> 0
                            val t = ((d - 2f * slot) / slot).coerceIn(0f, 1.5f)
                            val mW = childW * MEDIUM_RATIO
                            val sW = childW * SMALL_RATIO
                            val leadOffset = slot + (mW + gap) + t * (sW + gap)
                            val edgeDist = (2f * slot) - leadOffset
                            targetWidth = edgeDist.coerceIn(0f, sW)
                            targetPackedLeading = if (!isRtl) anchor + leadOffset else anchorRtl - leadOffset
                        }
                    }
                } else {
                    // Single-stage fallback for very wide landscape cards on narrow screens.
                    val t = (d / slot).coerceIn(0f, 2f)
                    if (t <= 1f) {
                        targetPackedLeading = if (!isRtl) anchor + d else anchorRtl - d
                        val edgeDist = if (!isRtl) {
                            viewportEnd - targetPackedLeading
                        } else {
                            targetPackedLeading - viewportStart
                        }
                        targetWidth = edgeDist.coerceIn(0f, lerp(childW, childW * MEDIUM_RATIO, t))
                    } else {
                        val t2 = (t - 1f).coerceIn(0f, 1.5f)
                        val mW = childW * MEDIUM_RATIO
                        val leadOffset = slot + t2 * (mW + gap)
                        targetPackedLeading = if (!isRtl) anchor + leadOffset else anchorRtl - leadOffset
                        val edgeDist = if (!isRtl) {
                            viewportEnd - targetPackedLeading
                        } else {
                            targetPackedLeading - viewportStart
                        }
                        targetWidth = edgeDist.coerceIn(0f, mW)
                    }
                }

                // Affine blend keeps the inter-card gap exact even while blooming at row end.
                val finalWidth = lerp(childW, targetWidth, effectStrength).coerceIn(0f, childW)
                val visInt = finalWidth.roundToInt().coerceIn(0, childWInt)
                if (visInt >= childWInt) {
                    state.reset()
                    continue
                }

                // Exact 1px-stepped centered mask bounds (fixes 2px truncation jump!).
                val inset = ((childWInt - visInt) / 2).coerceIn(0, childWInt)
                val right = (inset + visInt).coerceIn(inset, childWInt)

                // Anchor shiftX to the exact mask edge (`inset` / `childWInt - right`) so
                // float translation and integer outline clip never drift relative to each other.
                val shiftX = if (!isRtl) {
                    val finalLeft = lerp(child.left.toFloat(), targetPackedLeading, effectStrength)
                    (finalLeft - child.left.toFloat()) - inset.toFloat()
                } else {
                    val finalRight = lerp(child.right.toFloat(), targetPackedLeading, effectStrength)
                    (finalRight - child.right.toFloat()) + (childWInt - right).toFloat()
                }

                val safeRatio = (finalWidth / childW).coerceIn(0f, 1f)
                state.applyContracted(visInt, inset, right, safeRatio, shiftX)
            }
        }
    }
}
