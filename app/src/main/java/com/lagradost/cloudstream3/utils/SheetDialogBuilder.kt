package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.shape.MaterialShapeDrawable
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
private fun configureSheetWindow(
    context: Context,
    window: Window,
    insetTarget: View,
    baseSheetHeightPx: Int? = null,
) {
    val bottomSheet = window.decorView.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
    val shapeColor = (bottomSheet?.background as? MaterialShapeDrawable)?.fillColor?.defaultColor
        ?.takeIf { Color.alpha(it) > 0 }
    val tintColor = bottomSheet?.let { ViewCompat.getBackgroundTintList(it)?.defaultColor }
        ?.takeIf { Color.alpha(it) > 0 }
    val attributes = context.obtainStyledAttributes(
        intArrayOf(R.attr.boxItemBackground, R.attr.primaryBlackBackground)
    )
    @SuppressLint("ResourceType")
    val themeColor = try {
        attributes.getColor(0, attributes.getColor(1, Color.BLACK))
    } finally {
        attributes.recycle()
    }
    val surfaceColor = shapeColor ?: tintColor ?: themeColor

    // Preserve BottomSheetBehavior's listener on the sheet container itself.
    val sheetView = window.decorView.findViewById<View>(
        com.google.android.material.R.id.design_bottom_sheet
    )
    val contentInsetTarget =
        if (sheetView is ViewGroup && sheetView.childCount > 0) sheetView.getChildAt(0)
        else insetTarget

    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.navigationBarDividerColor = surfaceColor
    }

    fun updateNavigationBar() {
        // BottomSheetDialog can update its bars while starting; keep the bar tied to the sheet.
        window.navigationBarColor = surfaceColor
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightNavigationBars =
            ColorUtils.calculateLuminance(surfaceColor) > 0.5
    }
    updateNavigationBar()
    window.decorView.post { updateNavigationBar() }

    val left = contentInsetTarget.paddingLeft
    val top = contentInsetTarget.paddingTop
    val right = contentInsetTarget.paddingRight
    val bottom = contentInsetTarget.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(contentInsetTarget) { view, insets ->
        val navigationBottom =
            insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        if (baseSheetHeightPx != null) {
            val params = sheetView?.layoutParams
            val expectedHeight = baseSheetHeightPx + navigationBottom
            if (params != null && params.height != expectedHeight) {
                params.height = expectedHeight
                sheetView.layoutParams = params
            }
        }
        view.setPadding(left, top, right, maxOf(bottom, navigationBottom))
        insets
    }
    ViewCompat.requestApplyInsets(contentInsetTarget)
}

/** Apply sheet-colored system navigation and safe content insets without forcing a tall layout. */
fun BottomSheetDialog.applySheetNavigationBarInsets() {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    window?.let { configureSheetWindow(context, it, sheet) }
}

/** Opens the sheet fully at [fraction] of the screen height, for popups with their own lists. */
fun BottomSheetDialog.expandTall(fraction: Float = 0.9f) {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    val metrics = context.resources.displayMetrics
    val baseHeight = (metrics.heightPixels * fraction).toInt()
    window?.let { configureSheetWindow(context, it, sheet, baseHeight) }
    val navigationBottom = ViewCompat.getRootWindowInsets(sheet)
        ?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
    // The app window can stop above the gesture area; extend the sheet surface underneath it.
    sheet.layoutParams = sheet.layoutParams.apply { height = baseHeight + navigationBottom }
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
