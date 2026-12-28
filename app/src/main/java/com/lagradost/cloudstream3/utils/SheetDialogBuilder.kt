package com.lagradost.cloudstream3.utils

import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout

/** An [AlertDialog] presented as a card sliding up from the bottom. TV keeps centred dialogs. */
class SheetDialogBuilder : AlertDialog.Builder {
    constructor(context: Context) : super(context)
    constructor(context: Context, themeResId: Int) : super(context, themeResId)

    override fun create(): AlertDialog {
        val dialog = super.create()
        if (isLayout(TV)) return dialog
        val window = dialog.window ?: return dialog
        window.setGravity(Gravity.BOTTOM)
        window.setWindowAnimations(com.google.android.material.R.style.Animation_Design_BottomSheetDialog)
        window.setBackgroundDrawableResource(R.drawable.rounded_dialog)
        val content = window.decorView.findViewById<View>(android.R.id.content) ?: window.decorView
        configureSheetWindow(dialog.context, window, content)
        window.decorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }

            override fun onViewDetachedFromWindow(view: View) = Unit
        })
        return dialog
    }
}

/**
 * Match the system navigation area to the sheet surface and keep controls above navigation insets.
 */
@Suppress("DEPRECATION")
private fun configureSheetWindow(context: Context, window: Window, insetTarget: View) {
    val attributes = context.obtainStyledAttributes(intArrayOf(R.attr.boxItemBackground))
    val surfaceColor = try {
        attributes.getColor(0, Color.BLACK)
    } finally {
        attributes.recycle()
    }

    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.navigationBarColor = surfaceColor
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
    }
    WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightNavigationBars =
        ColorUtils.calculateLuminance(surfaceColor) > 0.5

    val left = insetTarget.paddingLeft
    val top = insetTarget.paddingTop
    val right = insetTarget.paddingRight
    val bottom = insetTarget.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(insetTarget) { view, insets ->
        val navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        view.setPadding(left, top, right, maxOf(bottom, navigationBottom))
        insets
    }
    ViewCompat.requestApplyInsets(insetTarget)
}

/** Opens the sheet fully at [fraction] of the screen height, for popups with their own lists. */
fun BottomSheetDialog.expandTall(fraction: Float = 0.9f) {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    window?.let { configureSheetWindow(context, it, sheet) }
    val metrics = context.resources.displayMetrics
    sheet.layoutParams = sheet.layoutParams.apply { height = (metrics.heightPixels * fraction).toInt() }
    behavior.maxWidth = metrics.widthPixels
    behavior.skipCollapsed = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED

    // Lets lists scroll without dragging the sheet closed.
    fun enableNestedScrolling(view: View) {
        if (view is android.widget.AbsListView) view.isNestedScrollingEnabled = true
        if (view is ViewGroup) for (i in 0 until view.childCount) enableNestedScrolling(view.getChildAt(i))
    }
    enableNestedScrolling(sheet)
}
