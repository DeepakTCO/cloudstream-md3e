package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.activity.BackEventCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.performAppHaptic
import kotlin.math.abs

/**
 * Lightweight, zero-dependency bouncy spring and predictive-back view animation helpers.
 * These never consume touch events or alter layout, colors, or click behavior.
 */
object BounceAnimations {
    private val pressInterpolator = DecelerateInterpolator(1.5f)
    private val releaseInterpolator = OvershootInterpolator(1.7f)
    private val cancelBackInterpolator = OvershootInterpolator(1.6f)

    /**
     * Attaches a playful press-squeeze, bouncy spring-release animation, and Metrolist haptic
     * press feedback to any View. Haptics fire only on confirmed taps (not scrolls or drags).
     * Always returns false so clicks, long-presses, ripples, and scroll gestures work identically.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun View.attachBounceOnTouch(
        pressedScale: Float = 0.94f,
        overshootTension: Float = 1.7f,
    ) {
        // Avoid stacking listeners when ViewHolders are recycled/rebound.
        if (getTag(R.id.bounce_touch_attached) == true) return
        setTag(R.id.bounce_touch_attached, true)

        val springUp = if (overshootTension == 1.7f) {
            releaseInterpolator
        } else {
            OvershootInterpolator(overshootTension)
        }
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var downRawX = 0f
        var downRawY = 0f
        var movedBeyondSlop = false

        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    movedBeyondSlop = false
                    v.animate().cancel()
                    v.animate()
                        .scaleX(pressedScale)
                        .scaleY(pressedScale)
                        .setDuration(85L)
                        .setInterpolator(pressInterpolator)
                        .start()
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!movedBeyondSlop) {
                        val dx = abs(event.rawX - downRawX)
                        val dy = abs(event.rawY - downRawY)
                        if (dx > touchSlop || dy > touchSlop) {
                            movedBeyondSlop = true
                            v.animate().cancel()
                            v.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(180L)
                                .setInterpolator(springUp)
                                .start()
                        }
                    }
                }

                MotionEvent.ACTION_UP -> {
                    val isTap = !movedBeyondSlop &&
                        v.isEnabled &&
                        (v.isClickable || v.isLongClickable) &&
                        event.x >= 0f && event.x <= v.width &&
                        event.y >= 0f && event.y <= v.height &&
                        (event.eventTime - event.downTime) < longPressTimeout
                    if (isTap) {
                        v.performAppHaptic(HapticEvent.PRESS)
                    }
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(springUp)
                        .start()
                }

                MotionEvent.ACTION_CANCEL -> {
                    movedBeyondSlop = true
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(220L)
                        .setInterpolator(springUp)
                        .start()
                }
            }
            false
        }
    }

    /** Plays a quick bouncy pop-in animation without changing final layout/state. */
    fun View.bouncePop(fromScale: Float = 0.90f, durationMs: Long = 320L) {
        animate().cancel()
        scaleX = fromScale
        scaleY = fromScale
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(durationMs)
            .setInterpolator(releaseInterpolator)
            .start()
    }

    private val nextPlayerPopInterpolator =
        android.view.animation.PathInterpolator(0.3f, 0.3f, 0.3f, 1f)

    /**
     * Updates live predictive-back scale, directional parallax slide (Next Player 0.25x ratio),
     * and temporary rounded corner clipping during the gesture.
     */
    fun View.applyPredictiveBackProgress(
        backEvent: BackEventCompat,
        maxTranslationDp: Float = 0f,
        minScale: Float = 0.94f,
    ) {
        animate().cancel()
        val p = backEvent.progress.coerceIn(0f, 1f)
        val scale = 1f - (1f - minScale) * p
        val dir = if (backEvent.swipeEdge == BackEventCompat.EDGE_LEFT) 1f else -1f
        val maxPx = if (maxTranslationDp > 0f) {
            maxTranslationDp * resources.displayMetrics.density
        } else {
            width.coerceAtLeast(1) * 0.25f
        }
        scaleX = scale
        scaleY = scale
        translationX = dir * maxPx * p
        if (p > 0.01f && !clipToOutline) {
            val radius = 28f * resources.displayMetrics.density
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
    }

    /** Settles a view back using Next Player's cubic-bezier pop easing when predictive back cancels. */
    fun View.resetPredictiveBackSpring() {
        animate().cancel()
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .translationX(0f)
            .setDuration(300L)
            .setInterpolator(nextPlayerPopInterpolator)
            .withEndAction {
                clipToOutline = false
                outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            }
            .start()
    }
}
