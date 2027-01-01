package com.lagradost.cloudstream3.widget

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import kotlin.math.abs

/**
 * HorizontalScrollView that keeps horizontal drags from being stolen by parent
 * NestedScrollView or OverlappingPanelsLayout, including drags that begin on
 * clickable children such as MaterialButton.
 */
class NestedHorizontalScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : HorizontalScrollView(context, attrs, defStyleAttr) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var draggingAxis = AXIS_NONE

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                draggingAxis = AXIS_NONE
                // Reserve touch until we determine whether the user is dragging horizontally or vertically.
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (draggingAxis == AXIS_NONE) {
                    if (abs(dx) > touchSlop && abs(dx) >= abs(dy)) {
                        draggingAxis = AXIS_HORIZONTAL
                    } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                        draggingAxis = AXIS_VERTICAL
                    }
                }
                when (draggingAxis) {
                    AXIS_HORIZONTAL -> {
                        val scrollDir = if (dx > 0f) -1 else 1
                        parent?.requestDisallowInterceptTouchEvent(canScrollHorizontally(scrollDir))
                    }
                    AXIS_VERTICAL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    else -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
            }
            MotionEvent.ACTION_UP,
            MotionEvent.ACTION_CANCEL -> {
                draggingAxis = AXIS_NONE
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    companion object {
        private const val AXIS_NONE = 0
        private const val AXIS_HORIZONTAL = 1
        private const val AXIS_VERTICAL = 2
    }
}
