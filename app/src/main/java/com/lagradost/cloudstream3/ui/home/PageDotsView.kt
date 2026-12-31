package com.lagradost.cloudstream3.ui.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/** Page indicator: small dots, with the current page drawn as a pill. */
class PageDotsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var page = 0
    private var total = 0

    fun setPage(position: Int, count: Int) {
        page = position
        total = count
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (total < 2) return
        val shown = minOf(total, MAX_DOTS)
        // Long lists scroll through a fixed window of dots
        val start = (page - shown / 2).coerceIn(0, total - shown)
        val dot = 7.toPx.toFloat()
        val pill = 28.toPx.toFloat()
        var x = (width - ((shown - 1) * (dot + dot) + pill)) / 2f
        val top = (height - dot) / 2f
        val color = context.colorFromAttribute(R.attr.textColor)
        for (index in start until start + shown) {
            val selected = index == page
            val dotWidth = if (selected) pill else dot
            paint.color = color
            paint.alpha = if (selected) 255 else 100
            canvas.drawRoundRect(x, top, x + dotWidth, top + dot, dot / 2, dot / 2, paint)
            x += dotWidth + dot
        }
    }

    private companion object {
        const val MAX_DOTS = 8
    }
}
