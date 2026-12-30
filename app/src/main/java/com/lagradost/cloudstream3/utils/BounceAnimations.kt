package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.activity.BackEventCompat
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.performAppHaptic
import kotlin.math.abs

/**
 * Lightweight tap-only haptic helper. All bouncing/scale/predictive-back animations have been
 * removed so scrolling, tapping, and navigating remain crisp and instantaneous.
 */
object BounceAnimations {

    /**
     * Attaches tap-only Metrolist haptic press feedback without any scale/bounce animation.
     * Haptics fire only on confirmed taps (never on scrolls or drags).
     */
    @SuppressLint("ClickableViewAccessibility")
    fun View.attachBounceOnTouch(
        @Suppress("UNUSED_PARAMETER") pressedScale: Float = 1f,
        @Suppress("UNUSED_PARAMETER") overshootTension: Float = 0f,
    ) {
        if (getTag(R.id.bounce_touch_attached) == true) return
        setTag(R.id.bounce_touch_attached, true)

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
                }

                MotionEvent.ACTION_MOVE -> {
                    if (!movedBeyondSlop) {
                        val dx = abs(event.rawX - downRawX)
                        val dy = abs(event.rawY - downRawY)
                        if (dx > touchSlop || dy > touchSlop) {
                            movedBeyondSlop = true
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
                }

                MotionEvent.ACTION_CANCEL -> {
                    movedBeyondSlop = true
                }
            }
            false
        }
    }

    /** No-op: bounce pop animations removed. */
    fun View.bouncePop(
        @Suppress("UNUSED_PARAMETER") fromScale: Float = 1f,
        @Suppress("UNUSED_PARAMETER") durationMs: Long = 0L,
    ) = Unit

    /** No-op: predictive back visual animations removed. */
    fun View.applyPredictiveBackProgress(
        @Suppress("UNUSED_PARAMETER") backEvent: BackEventCompat,
        @Suppress("UNUSED_PARAMETER") maxTranslationDp: Float = 0f,
        @Suppress("UNUSED_PARAMETER") minScale: Float = 1f,
    ) = Unit

    /** No-op: predictive back spring reset removed. */
    fun View.resetPredictiveBackSpring() = Unit
}
