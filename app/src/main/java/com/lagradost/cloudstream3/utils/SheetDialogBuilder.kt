package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.widget.ListView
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
import com.lagradost.cloudstream3.utils.UIHelper.getStatusBarHeight
import com.lagradost.cloudstream3.utils.UIHelper.toPx

/** An [AlertDialog] presented as a card sliding up from the bottom. TV keeps centred dialogs. */
class SheetDialogBuilder : AlertDialog.Builder {
    constructor(context: Context) : super(context)
    constructor(context: Context, themeResId: Int) : super(context, themeResId)

    override fun create(): AlertDialog {
        val dialog = super.create()
        if (isLayout(TV)) return dialog
        val window = dialog.window ?: return dialog
        window.setGravity(Gravity.BOTTOM)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                fitInsetsTypes = WindowInsets.Type.statusBars()
            }
        }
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

    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    // Let the sheet window reach the navigation bar so its colour continues into the sheet.
    window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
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

    val left = insetTarget.paddingLeft
    val top = insetTarget.paddingTop
    val right = insetTarget.paddingRight
    val bottom = insetTarget.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(insetTarget) { view, insets ->
        val navigationBottom =
            insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        val sides = insets.getInsets(
            WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val side = maxOf(sides.left, sides.right)
        view.setPadding(left + side, top, right + side, maxOf(bottom, navigationBottom))
        insets
    }
    ViewCompat.requestApplyInsets(insetTarget)
}

/**
 * The sheet theme already draws the sheet underneath a transparent navigation bar and pads it.
 * This keeps the bar icons readable and the content centred when a cutout is on one side only.
 */
@Suppress("DEPRECATION")
fun BottomSheetDialog.applySheetNavigationBarInsets(scrollView: View? = null) {
    val sheet = findViewById<ViewGroup>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    val window = window ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
    val attributes = context.obtainStyledAttributes(intArrayOf(R.attr.primaryBlackBackground))
    val surfaceColor = try {
        attributes.getColor(0, Color.BLACK)
    } finally {
        attributes.recycle()
    }
    window.decorView.post {
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightNavigationBars =
            ColorUtils.calculateLuminance(surfaceColor) > 0.5
    }

    val content = sheet.getChildAt(0) ?: return
    val left = content.paddingLeft
    val top = content.paddingTop
    val right = content.paddingRight
    val bottom = content.paddingBottom
    val scrollBottom = scrollView?.paddingBottom ?: 0
    if (scrollView is ViewGroup) {
        scrollView.clipToPadding = false
    }
    ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
        val sides = insets.getInsets(
            WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val side = maxOf(sides.left, sides.right)
        val navigationBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        if (scrollView != null) {
            view.setPadding(left + side, top, right + side, bottom)
            scrollView.setPadding(
                scrollView.paddingLeft,
                scrollView.paddingTop,
                scrollView.paddingRight,
                scrollBottom + navigationBottom,
            )
        } else {
            // Without this the bottom rows of sheets (last options, Apply/Cancel) sit under the navigation bar.
            view.setPadding(left + side, top, right + side, maxOf(bottom, navigationBottom))
        }
        insets
    }
    behavior.isDraggable = true
    behavior.isHideable = true
    prepareScrollableSheets(sheet)
    ViewCompat.requestApplyInsets(content)
}

/**
 * Configures fullscreen player dialogs (Source Priority, Priority editor, Profile settings)
 * to follow the same display-cutout centering and blended navigation bar behavior as player sheets.
 */
@Suppress("DEPRECATION")
fun configureFullscreenPlayerDialog(context: Context, window: Window?, root: View) {
    if (window == null) return
    val attributes = context.obtainStyledAttributes(intArrayOf(R.attr.primaryBlackBackground))
    val surfaceColor = try {
        attributes.getColor(0, Color.BLACK)
    } finally {
        attributes.recycle()
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
    WindowCompat.setDecorFitsSystemWindows(window, false)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.navigationBarDividerColor = surfaceColor
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        window.isNavigationBarContrastEnforced = false
    }
    window.statusBarColor = surfaceColor
    window.navigationBarColor = surfaceColor
    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(surfaceColor))
    val lightBars = ColorUtils.calculateLuminance(surfaceColor) > 0.5
    WindowInsetsControllerCompat(window, window.decorView).apply {
        isAppearanceLightStatusBars = lightBars
        isAppearanceLightNavigationBars = lightBars
    }
    val left = root.paddingLeft
    val top = root.paddingTop
    val right = root.paddingRight
    val bottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val sides = insets.getInsets(
            WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val side = maxOf(sides.left, sides.right)
        view.setPadding(left + side, top + sys.top, right + side, bottom + sys.bottom)
        insets
    }
    ViewCompat.requestApplyInsets(root)
}

/**
 * Lets every scrollable list/view inside a [BottomSheetDialog] scroll independently without
 * BottomSheetBehavior stealing vertical drags, while allowing swipe-down-to-dismiss when at the top edge.
 */
@SuppressLint("ClickableViewAccessibility")
private fun prepareScrollableSheets(root: View) {
    fun walk(view: View) {
        if (view is ListView ||
            view is android.widget.ScrollView ||
            view is androidx.core.widget.NestedScrollView ||
            view is androidx.recyclerview.widget.RecyclerView
        ) {
            view.isNestedScrollingEnabled = true
            var downY = 0f
            view.setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downY = event.y
                        v.parent?.requestDisallowInterceptTouchEvent(
                            v.canScrollVertically(-1) || v.canScrollVertically(1)
                        )
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val draggingDown = event.y > downY
                        val canScroll = if (draggingDown) {
                            v.canScrollVertically(-1)
                        } else {
                            v.canScrollVertically(1)
                        }
                        v.parent?.requestDisallowInterceptTouchEvent(canScroll)
                    }
                    android.view.MotionEvent.ACTION_UP,
                    android.view.MotionEvent.ACTION_CANCEL,
                    -> v.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
            if (view is ListView) {
                view.roundAsGroup()
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) walk(view.getChildAt(i))
        }
    }
    walk(root)
}

/** Opens the sheet fully at [fraction] of the screen height, for popups with their own lists. */
fun BottomSheetDialog.expandTall(fraction: Float = 0.9f) {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    applySheetNavigationBarInsets()
    val metrics = context.resources.displayMetrics
    sheet.layoutParams = sheet.layoutParams.apply { height = (metrics.heightPixels * fraction).toInt() }
    behavior.maxWidth = metrics.widthPixels
    behavior.skipCollapsed = true
    behavior.isHideable = true
    behavior.isDraggable = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED
    prepareScrollableSheets(sheet)
}

/**
 * Lets the sheet wrap its content dynamically as items grow, capping its height at the top of
 * the screen (below the status bar) where its internal ListView smoothly becomes scrollable.
 */
fun BottomSheetDialog.expandDynamic(topMarginDp: Int = 12) {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
    applySheetNavigationBarInsets()
    val metrics = context.resources.displayMetrics
    val statusBar = androidx.core.view.ViewCompat.getRootWindowInsets(sheet)
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top
        ?: context.getStatusBarHeight()
    val maxHeight = (metrics.heightPixels - statusBar - topMarginDp.toPx).coerceAtLeast(320.toPx)
    sheet.layoutParams = sheet.layoutParams.apply {
        height = ViewGroup.LayoutParams.WRAP_CONTENT
    }
    behavior.maxWidth = metrics.widthPixels
    behavior.maxHeight = maxHeight
    behavior.skipCollapsed = true
    behavior.isHideable = true
    behavior.isDraggable = true
    behavior.state = BottomSheetBehavior.STATE_EXPANDED
    prepareScrollableSheets(sheet)
}

/** Rounds the outer corners of the visible options, like Material 3 Expressive lists. */
fun ListView.roundAsGroup() {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val first = getChildAt(0)
            val last = getChildAt(childCount - 1)
            val top = if (first != null && firstVisiblePosition == 0) maxOf(0, first.top) else 0
            val bottom =
                if (last != null && lastVisiblePosition == count - 1) minOf(height, last.bottom)
                else height
            outline.setRoundRect(0, top, width, bottom, 24.toPx.toFloat())
        }
    }
    clipToOutline = true
    setOnScrollListener(object : android.widget.AbsListView.OnScrollListener {
        override fun onScrollStateChanged(view: android.widget.AbsListView?, scrollState: Int) = Unit
        override fun onScroll(
            view: android.widget.AbsListView?,
            firstVisibleItem: Int,
            visibleItemCount: Int,
            totalItemCount: Int,
        ) {
            invalidateOutline()
        }
    })
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidateOutline() }
    post { invalidateOutline() }
}
