package com.lagradost.cloudstream3.ui.home

import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import androidx.cardview.widget.CardView
import androidx.viewpager2.widget.ViewPager2
import com.lagradost.cloudstream3.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure GPU 120Hz [ViewPager2.PageTransformer] for the Home hero banner.
 *
 * Replaces the legacy `page.setPadding(...)` approach (which triggered `requestLayout()` on
 * every swipe frame) with a cached rounded-mask [ViewOutlineProvider], smooth unscaled image
 * parallax, and caption fade gated by [HorizontalCarouselPrefs.KEY_HERO_BANNER].
 */
class HomeScrollTransformer : ViewPager2.PageTransformer {

    private class BannerOutlineProvider : ViewOutlineProvider() {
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

    private class PageState(page: View) {
        val imageView: View? = page.findViewById(R.id.home_scroll_preview)
        val cardView: CardView? = imageView?.parent as? CardView
        val logoView: View? = page.findViewById(R.id.home_preview_logo)
        val titleView: View? = page.findViewById(R.id.home_scroll_preview_title)
        val tagsView: View? = page.findViewById(R.id.home_scroll_preview_tags)
        val baseRadius: Float = cardView?.radius ?: (28f * page.resources.displayMetrics.density)
        val originalOutline: ViewOutlineProvider? = cardView?.outlineProvider
        val originalClip: Boolean = cardView?.clipToOutline ?: false
        val outline = BannerOutlineProvider()

        var isModified = false
        var lastInset = -1
        var lastRight = -1
        var lastAlpha = 1f

        init {
            // Avoid saveLayerAlpha offscreen passes during 120Hz banner swipes.
            logoView?.takeIf { it.background == null }?.forceHasOverlappingRendering(false)
            titleView?.takeIf { it.background == null }?.forceHasOverlappingRendering(false)
            tagsView?.takeIf { it.background == null }?.forceHasOverlappingRendering(false)
        }

        fun reset() {
            if (!isModified) return
            cardView?.let { card ->
                card.translationX = 0f
                card.outlineProvider = originalOutline ?: ViewOutlineProvider.BACKGROUND
                card.clipToOutline = originalClip
                card.invalidateOutline()
            }
            imageView?.translationX = 0f
            if (lastAlpha < 1f) {
                logoView?.alpha = 1f
                titleView?.alpha = 1f
                tagsView?.alpha = 1f
                lastAlpha = 1f
            }
            lastInset = -1
            lastRight = -1
            isModified = false
        }
    }

    override fun transformPage(page: View, position: Float) {
        val state = (page.getTag(R.id.horizontal_carousel_view_state) as? PageState)
            ?: PageState(page).also { page.setTag(R.id.horizontal_carousel_view_state, it) }

        if (!HorizontalCarouselPrefs.isEnabled(page.context, HorizontalCarouselPrefs.KEY_HERO_BANNER)) {
            state.reset()
            return
        }

        val card = state.cardView
        val cardW = card?.width ?: 0
        val cardH = card?.height ?: 0
        if (card == null || cardW <= 0 || cardH <= 0) {
            // TV layout or not yet laid out: pure GPU parallax only.
            state.imageView?.translationX = -position * page.width * 0.2f
            state.isModified = true
            return
        }

        val clampedPos = position.coerceIn(-1f, 1f)
        val absPos = abs(clampedPos)
        if (absPos <= 0.001f) {
            state.reset()
            return
        }

        // Smooth horizontal rounded-mask contraction (keeps exact height & unscaled artwork).
        val visibleW = (cardW * (1f - 0.14f * absPos)).roundToInt().coerceIn(0, cardW)
        val inset = ((cardW - visibleW) / 2).coerceIn(0, cardW)
        val right = (inset + visibleW).coerceIn(inset, cardW)

        if (!state.isModified || card.outlineProvider !== state.outline) {
            card.outlineProvider = state.outline
            card.clipToOutline = true
        }
        if (inset != state.lastInset || right != state.lastRight) {
            state.outline.left = inset
            state.outline.right = right
            state.outline.height = cardH
            state.outline.cornerRadius = state.baseRadius
            card.invalidateOutline()
            state.lastInset = inset
            state.lastRight = right
        }

        card.translationX = -clampedPos * cardW * 0.06f
        state.imageView?.translationX = -clampedPos * cardW * 0.14f

        val captionAlpha = (1f - absPos * 1.6f).coerceIn(0f, 1f)
        if (abs(captionAlpha - state.lastAlpha) > 0.004f) {
            state.logoView?.let { if (it.visibility == View.VISIBLE) it.alpha = captionAlpha }
            state.titleView?.let { if (it.visibility == View.VISIBLE) it.alpha = captionAlpha }
            state.tagsView?.let { if (it.visibility == View.VISIBLE) it.alpha = captionAlpha }
            state.lastAlpha = captionAlpha
        }

        state.isModified = true
    }
}