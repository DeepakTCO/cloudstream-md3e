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
import kotlin.math.roundToInt

/**
 * Applies a Metrolist-style Material 3 Expressive horizontal carousel mask & caption fade
 * to any horizontal [RecyclerView] without altering full-size poster widths or heights.
 *
 * How it works:
 * - Cards fully inside the viewport remain 100% untouched (exact original size, radius, alpha).
 * - Cards entering the trailing edge zone smoothly contract into narrower rounded-rectangle /
 *   pill masks (keeping full height and unscaled centered artwork), packed tightly with the
 *   exact same spacing as resting items.
 * - Captions/titles fade using Metrolist's CarouselCaption formula:
 *   `alpha = ((visibleWidth / itemWidth - 0.5f) * 2f).coerceIn(0f, 1f)`.
 * - As the user scrolls to the very end of a row, contracted items smoothly bloom back to
 *   full width so the final item is always fully readable.
 * - Performs zero layout-param mutations and zero per-frame allocations during scroll.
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
        var lastInset = -1
        var lastMaskW = -1
        var lastRadius = -1f
        var lastClipW = -1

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
            ).toTypedArray()
        } else {
            listOfNotNull<View>(
                itemView.findViewById(R.id.actor_name),
                itemView.findViewById(R.id.voice_actor_name),
                itemView.findViewById(R.id.actor_extra),
            ).toTypedArray()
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

        fun applyContracted(visibleWidth: Float, fullWidth: Float, shiftX: Float) {
            val safeRatio = (visibleWidth / fullWidth).coerceIn(0f, 1f)
            val visInt = visibleWidth.roundToInt().coerceIn(0, fullWidth.roundToInt())
            val alpha = captionAlpha(safeRatio)

            itemView.translationX = shiftX

            if (mode == CardMode.POSTER) {
                val card = backgroundCard ?: return
                val cardW = card.width
                val cardH = card.height
                if (cardW <= 0 || cardH <= 0) return

                val inset = ((cardW - visInt) / 2).coerceIn(0, cardW / 2)
                val right = (cardW - inset).coerceAtLeast(inset)
                val radius = posterCornerRadius.coerceAtMost((right - inset) * 0.5f)

                if (!isModified || card.outlineProvider !== maskOutline) {
                    card.outlineProvider = maskOutline
                    card.clipToOutline = true
                }
                if (inset != lastInset || right != lastMaskW || radius != lastRadius) {
                    maskOutline.left = inset
                    maskOutline.right = right
                    maskOutline.height = cardH
                    maskOutline.cornerRadius = radius
                    card.invalidateOutline()
                    lastInset = inset
                    lastMaskW = right
                    lastRadius = radius
                }

                // For expanded layout (title below poster), clip outer itemView horizontally too
                // so fading text stays neatly aligned with the pill edges.
                if (!posterMaskIsRoot) {
                    val outerW = itemView.width
                    val outerH = itemView.height
                    val outerInset = ((outerW - visInt) / 2).coerceIn(0, outerW / 2)
                    val outerRight = (outerW - outerInset).coerceAtLeast(outerInset)
                    if (outerRight != lastClipW) {
                        clipRect.set(outerInset, 0, outerRight, outerH)
                        itemView.clipBounds = clipRect
                        lastClipW = outerRight
                    }
                }

                for (v in captionViews) {
                    if (v.alpha != alpha) v.alpha = alpha
                }
            } else {
                // CAST mode: shrink circular avatar smoothly into a vertical rounded pill.
                val primary = castPrimaryHolder
                if (primary != null && primary.width > 0 && primary.height > 0) {
                    val pw = primary.width
                    val ph = primary.height
                    val pVis = (pw * safeRatio).roundToInt().coerceIn(0, pw)
                    val pInset = ((pw - pVis) / 2).coerceIn(0, pw / 2)
                    val pRight = (pw - pInset).coerceAtLeast(pInset)
                    val pRadius = ph * 0.5f

                    if (!isModified || primary.outlineProvider !== maskOutline) {
                        primary.outlineProvider = maskOutline
                        primary.clipToOutline = true
                    }
                    if (pInset != lastInset || pRight != lastMaskW || pRadius != lastRadius) {
                        maskOutline.left = pInset
                        maskOutline.right = pRight
                        maskOutline.height = ph
                        maskOutline.cornerRadius = pRadius
                        primary.invalidateOutline()
                        lastInset = pInset
                        lastMaskW = pRight
                        lastRadius = pRadius
                    }
                }

                val secondary = castSecondaryHolder
                if (secondary != null && secondary.visibility == View.VISIBLE && secondary.width > 0 && secondary.height > 0) {
                    val sw = secondary.width
                    val sh = secondary.height
                    val sVis = (sw * safeRatio).roundToInt().coerceIn(0, sw)
                    val sInset = ((sw - sVis) / 2).coerceIn(0, sw / 2)
                    val sRight = (sw - sInset).coerceAtLeast(sInset)
                    if (!isModified || secondary.outlineProvider !== secondaryMaskOutline) {
                        secondary.outlineProvider = secondaryMaskOutline
                        secondary.clipToOutline = true
                    }
                    secondaryMaskOutline.left = sInset
                    secondaryMaskOutline.right = sRight
                    secondaryMaskOutline.height = sh
                    secondaryMaskOutline.cornerRadius = sh * 0.5f
                    secondary.invalidateOutline()
                }

                for (v in captionViews) {
                    if (v.alpha != alpha) v.alpha = alpha
                }
            }

            isModified = true
        }

        fun reset() {
            if (!isModified) return
            itemView.translationX = 0f
            itemView.clipBounds = null

            if (mode == CardMode.POSTER) {
                backgroundCard?.let { card ->
                    card.outlineProvider = originalMaskOutline ?: ViewOutlineProvider.BACKGROUND
                    card.clipToOutline = originalMaskClip
                    card.invalidateOutline()
                }
            } else {
                castPrimaryHolder?.let { primary ->
                    primary.outlineProvider = originalMaskOutline ?: ViewOutlineProvider.BACKGROUND
                    primary.clipToOutline = originalMaskClip
                    primary.invalidateOutline()
                }
                castSecondaryHolder?.let { secondary ->
                    secondary.outlineProvider = originalSecondaryOutline ?: ViewOutlineProvider.BACKGROUND
                    secondary.clipToOutline = originalSecondaryClip
                    secondary.invalidateOutline()
                }
            }

            for (v in captionViews) {
                if (v.alpha != 1f) v.alpha = 1f
            }

            lastInset = -1
            lastMaskW = -1
            lastRadius = -1f
            lastClipW = -1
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
            scheduleApply()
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

            // Sample first laid-out item to get exact native card width & spacing.
            val sampleChild = recyclerView.getChildAt(0) ?: return
            val itemW = sampleChild.width.toFloat()
            if (itemW <= 0f) return

            val lp = sampleChild.layoutParams as? ViewGroup.MarginLayoutParams
            val gap = ((lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)).toFloat()
            val slot = itemW + gap
            if (slot <= 0f) return

            // Keep peeking pill cards pre-laid-out just past the trailing edge (no pop-in).
            updateExtraLayoutSpace((slot * 1.45f).roundToInt())

            // Non-scrollable lists keep every card at 100% full width.
            val scrollRange = recyclerView.computeHorizontalScrollRange()
            val scrollExtent = recyclerView.computeHorizontalScrollExtent()
            val maxScroll = (scrollRange - scrollExtent).coerceAtLeast(0)
            if (maxScroll <= 0) {
                resetAllChildren()
                return
            }

            val scrollOffset = recyclerView.computeHorizontalScrollOffset().coerceIn(0, maxScroll)
            val remainingScroll = (maxScroll - scrollOffset).coerceAtLeast(0)

            // Smoothly bloom the final cards back to 100% full width when reaching the row end.
            val rawEndBlend = (remainingScroll.toFloat() / slot).coerceIn(0f, 1f)
            val effectStrength = rawEndBlend * rawEndBlend * (3f - 2f * rawEndBlend)
            if (effectStrength <= 0.001f) {
                resetAllChildren()
                return
            }

            // Use 2-stage contraction (full -> medium -> small pill) whenever at least ~2.5 slots
            // fit in the viewport; otherwise fall back to a clean 1-stage trailing pill contraction
            // so even huge landscape cards never shrink the leading card.
            val useTwoStage = viewportWidth >= slot * 2.5f
            val anchor = if (useTwoStage) {
                viewportEnd - 2f * slot
            } else {
                viewportEnd - slot
            }

            for (i in 0 until childCount) {
                val child = recyclerView.getChildAt(i) ?: continue
                val childW = child.width.toFloat()
                if (childW <= 0f) continue

                val state = getOrCreateState(child)

                val d = if (!isRtl) {
                    child.left.toFloat() - anchor
                } else {
                    (viewportStart + (viewportEnd - anchor)) - child.right.toFloat()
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
                            targetPackedLeading = if (!isRtl) anchor + d else (viewportStart + (viewportEnd - anchor)) - d
                        }

                        d <= 2f * slot -> {
                            // Stage 2: Medium (64%) -> Small Pill (36%)
                            val t = (d - slot) / slot
                            val mW = childW * MEDIUM_RATIO
                            val sW = childW * SMALL_RATIO
                            targetWidth = lerp(mW, sW, t)
                            val leadOffset = slot + t * (mW + gap)
                            targetPackedLeading = if (!isRtl) anchor + leadOffset else (viewportStart + (viewportEnd - anchor)) - leadOffset
                        }

                        else -> {
                            // Stage 3: Small Pill (36%) gliding smoothly off trailing edge -> 0
                            val t = ((d - 2f * slot) / slot).coerceIn(0f, 1.5f)
                            val mW = childW * MEDIUM_RATIO
                            val sW = childW * SMALL_RATIO
                            val leadOffset = slot + (mW + gap) + t * (sW + gap)
                            val edgeDist = (2f * slot) - leadOffset
                            targetWidth = edgeDist.coerceIn(0f, sW)
                            targetPackedLeading = if (!isRtl) anchor + leadOffset else (viewportStart + (viewportEnd - anchor)) - leadOffset
                        }
                    }
                } else {
                    // Single-stage fallback for very wide landscape cards on narrow screens.
                    val t = (d / slot).coerceIn(0f, 2f)
                    if (t <= 1f) {
                        targetPackedLeading = if (!isRtl) anchor + d else (viewportStart + (viewportEnd - anchor)) - d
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
                        targetPackedLeading = if (!isRtl) anchor + leadOffset else (viewportStart + (viewportEnd - anchor)) - leadOffset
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
                if (finalWidth >= childW - 0.5f) {
                    state.reset()
                    continue
                }

                // Because the rounded pill outline is CENTERED inside the view (keeping artwork
                // dead-center & unscaled with zero image translation!), compensate by `centerInset`.
                val centerInset = (childW - finalWidth) * 0.5f
                val shiftX = if (!isRtl) {
                    val finalLeft = lerp(child.left.toFloat(), targetPackedLeading, effectStrength)
                    (finalLeft - child.left.toFloat()) - centerInset
                } else {
                    val finalRight = lerp(child.right.toFloat(), targetPackedLeading, effectStrength)
                    (finalRight - child.right.toFloat()) + centerInset
                }

                state.applyContracted(finalWidth, childW, shiftX)
            }
        }
    }
}
