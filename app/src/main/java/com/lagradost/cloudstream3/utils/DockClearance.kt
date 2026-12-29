package com.lagradost.cloudstream3.utils

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lagradost.cloudstream3.R

/**
 * Keeps page content clear of the floating navigation dock, based on where views really are:
 * - vertical lists get just enough bottom padding to scroll their last row above the dock,
 * - bottom bars sit directly on top of the dock,
 * - floating buttons sit on top of the dock, or on top of a bottom bar if the page has one.
 *
 * Safe to run on every layout pass. A dock top below the screen restores the original values.
 */
object DockClearance {
    fun apply(page: ViewGroup, dockTop: Int, gap: Int) {
        val bars = mutableListOf<View>()
        val floating = mutableListOf<View>()
        val lists = mutableListOf<ViewGroup>()
        visit(page, bars, floating, lists)

        var floatingLimit = dockTop - gap
        bars.forEach { bar ->
            // A floating tray keeps its declared bottom margin as the gap above the dock,
            // ignoring any insets.bottom already added by fixSystemBarsPadding.
            val paramsMargin = (bar.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
            val margin = bar.getTag(R.id.edge_to_edge_base_bottom_margin) as? Int ?: paramsMargin
            val barTop = lift(bar, dockTop - margin) - bar.height
            if (barTop < dockTop) floatingLimit = minOf(floatingLimit, barTop - gap)
        }
        floating.forEach { lift(it, floatingLimit) }
        // Lists scroll under the dock and any tray, but their last row can scroll above both.
        lists.forEach { padList(it, floatingLimit) }
    }

    private fun visit(
        group: ViewGroup,
        bars: MutableList<View>,
        floating: MutableList<View>,
        lists: MutableList<ViewGroup>,
    ) {
        for (index in 0 until group.childCount) {
            val child = group.getChildAt(index)
            if (!child.isVisible || child.height == 0) continue
            val isButton =
                child is FloatingActionButton || child is ExtendedFloatingActionButton
            val fillsHeight = child.height >= group.height
            when {
                child.isVerticalList() -> lists.add(child as ViewGroup)
                // Horizontal carousels and their posters are left alone.
                child is RecyclerView -> if (group is ViewPager2) visit(child, bars, floating, lists)
                !fillsHeight && child.isBottomAnchored() ->
                    if (!isButton && child.spansWidthOf(group)) bars.add(child)
                    else floating.add(child)
                isButton && child.isBottomAnchored() -> floating.add(child)
                child is ViewGroup -> visit(child, bars, floating, lists)
            }
        }
    }

    /** Full width, counting margins, so an inset floating tray still counts as a bar. */
    private fun View.spansWidthOf(group: ViewGroup): Boolean {
        val margins = (layoutParams as? ViewGroup.MarginLayoutParams)
            ?.let { it.leftMargin + it.rightMargin } ?: 0
        return width + margins >= group.width - group.paddingLeft - group.paddingRight
    }

    private fun View.isVerticalList(): Boolean = when (this) {
        is RecyclerView -> when (val manager = layoutManager) {
            is LinearLayoutManager -> manager.orientation == RecyclerView.VERTICAL
            is StaggeredGridLayoutManager -> manager.orientation == RecyclerView.VERTICAL
            else -> false
        }
        is AbsListView, is ScrollView, is NestedScrollView -> true
        else -> false
    }

    private fun View.isBottomAnchored(): Boolean {
        fun bottom(gravity: Int) =
            gravity > 0 && (gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM
        return when (val params = layoutParams) {
            is CoordinatorLayout.LayoutParams -> bottom(params.gravity)
            is ConstraintLayout.LayoutParams ->
                params.bottomToBottom == ConstraintLayout.LayoutParams.PARENT_ID &&
                    params.topToTop == ConstraintLayout.LayoutParams.UNSET
            is FrameLayout.LayoutParams -> bottom(params.gravity)
            else -> false
        }
    }

    /** Bottom edge of the view in the window, ignoring any translation. */
    private fun View.layoutBottomInWindow(): Int {
        val parentView = parent as View
        val location = IntArray(2)
        parentView.getLocationInWindow(location)
        return location[1] - parentView.scrollY + bottom
    }

    /** Moves the view up so it ends at [limit]. Returns its resulting bottom edge. */
    private fun lift(view: View, limit: Int): Int {
        val base = view.getTag(R.id.edge_to_edge_base_bottom_translation) as? Float
            ?: view.translationY.also {
                view.setTag(R.id.edge_to_edge_base_bottom_translation, it)
            }
        val bottom = view.layoutBottomInWindow() + base.toInt()
        val overlap = (bottom - limit).coerceAtLeast(0)
        val target = base - overlap
        if (view.translationY != target) view.translationY = target
        return bottom - overlap
    }

    private fun padList(list: ViewGroup, dockTop: Int) {
        // Shared with fixSystemBarsPadding so both work from the padding declared in XML.
        val base = list.getTag(R.id.edge_to_edge_base_padding) as? IntArray
            ?: intArrayOf(list.paddingLeft, list.paddingTop, list.paddingRight, list.paddingBottom)
                .also { list.setTag(R.id.edge_to_edge_base_padding, it) }
        val location = IntArray(2)
        list.getLocationInWindow(location)
        val overlap = location[1] + list.height - dockTop
        val padded = list.getTag(R.id.edge_to_edge_dock_padded) == true
        if (overlap <= 0 && !padded) return

        val target = base[3] + overlap.coerceAtLeast(0)
        list.setTag(R.id.edge_to_edge_dock_padded, overlap > 0)
        if (overlap > 0) list.clipToPadding = false
        if (list.paddingBottom != target) list.updatePadding(bottom = target)
    }
}
