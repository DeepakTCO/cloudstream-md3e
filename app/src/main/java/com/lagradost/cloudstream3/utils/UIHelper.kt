package com.lagradost.cloudstream3.utils

import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.performAppHaptic
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import android.content.ContextWrapper
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AppOpsManager
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import android.os.TransactionTooLargeException
import android.util.Log
import com.lagradost.cloudstream3.CommonActivity
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.ListAdapter
import android.widget.ListView
import android.widget.Toast.LENGTH_LONG
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import androidx.annotation.DimenRes
import androidx.annotation.StyleRes
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.view.menu.MenuBuilder
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.content.withStyledAttributes
import androidx.core.graphics.alpha
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import androidx.core.view.marginBottom
import androidx.core.view.marginLeft
import androidx.core.view.marginRight
import androidx.core.view.marginTop
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavOptions
import androidx.navigation.fragment.NavHostFragment
import androidx.palette.graphics.Palette
import androidx.preference.PreferenceManager
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.CircularProgressIndicatorSpec
import com.google.android.material.progressindicator.IndeterminateDrawable
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.CommonActivity.showToast
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.navigation.NavigationMotion
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.PHONE
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.isRtl
import com.lagradost.cloudstream3.utils.Coroutines.main
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.disableBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.enableBackPressedCallback

object UIHelper {
    val Int.toPx: Int get() = (this * Resources.getSystem().displayMetrics.density).toInt()
    val Float.toPx: Float get() = (this * Resources.getSystem().displayMetrics.density)
    val Int.toDp: Int get() = (this / Resources.getSystem().displayMetrics.density).toInt()
    val Float.toDp: Float get() = (this / Resources.getSystem().displayMetrics.density)

    fun Context.checkWrite(): Boolean {
        return (ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        )
                == PackageManager.PERMISSION_GRANTED
                // Since Android 13, we can't request external storage permission,
                // so don't check it.
                || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    fun populateChips(
        view: ChipGroup?,
        tags: List<String>,
        @StyleRes style: Int = R.style.ChipFilled,
        @AttrRes textColor: Int? = R.attr.white,
    ) {
        if (view == null) return
        view.removeAllViews()
        val context = view.context ?: return
        val maxTags = tags.take(10) // Limited because they are too much

        maxTags.forEach { tag ->
            val chip = Chip(context)
            val chipDrawable = ChipDrawable.createFromAttributes(
                context,
                null,
                0,
                style
            )
            chip.setChipDrawable(chipDrawable)
            chip.text = tag
            chip.isChecked = false
            chip.isCheckable = false
            chip.isFocusable = false
            chip.isClickable = false
            textColor?.let {
                chip.setTextColor(context.colorFromAttribute(it))
            }
            view.addView(chip)
        }
    }

    fun Activity.requestRW() {
        ActivityCompat.requestPermissions(
            this,
            arrayOf(
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.MANAGE_EXTERNAL_STORAGE
            ),
            1337
        )
    }

    fun clipboardHelper(label: UiText, text: CharSequence) {
        val ctx = context ?: return
        try {
            ctx.let {
                val clip = ClipData.newPlainText(label.asString(ctx), text)
                val labelSuffix = txt(R.string.toast_copied).asString(ctx)
                ctx.getSystemService<ClipboardManager>()?.setPrimaryClip(clip)

                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                    showToast("${label.asString(ctx)} $labelSuffix")
                }
            }
        } catch (t: Throwable) {
            Log.e("ClipboardService", "$t")
            when (t) {
                is SecurityException -> {
                    showToast(R.string.clipboard_permission_error)
                }

                is TransactionTooLargeException -> {
                    showToast(R.string.clipboard_too_large)
                }

                else -> {
                    showToast(R.string.clipboard_unknown_error, LENGTH_LONG)
                }
            }
        }
    }

    /**
     * Sets ListView height dynamically based on the height of the items.
     *
     * @param listView to be resized
     * @return true if the listView is successfully resized, false otherwise
     */
    fun setListViewHeightBasedOnItems(listView: ListView?) {
        val listAdapter: ListAdapter = listView?.adapter ?: return
        val numberOfItems: Int = listAdapter.count

        // Get total height of all items.
        var totalItemsHeight = 0
        for (itemPos in 0 until numberOfItems) {
            val item: View = listAdapter.getView(itemPos, null, listView)
            item.measure(0, 0)
            totalItemsHeight += item.measuredHeight
        }

        // Get total height of all item dividers.
        val totalDividersHeight: Int = listView.dividerHeight *
                (numberOfItems - 1)

        // Set list height.
        val params: ViewGroup.LayoutParams = listView.layoutParams
        params.height = totalItemsHeight + totalDividersHeight
        listView.layoutParams = params
        listView.requestLayout()
    }

    fun Context.getSpanCount(isHorizontal:Boolean=false): Int {
//        val compactView = false
        val spanCountLandscape = if (isHorizontal) 3 else 6
        val spanCountPortrait = if (isHorizontal) 2 else 3
        val orientation = resources.configuration.orientation

        return if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            spanCountLandscape
        } else spanCountPortrait
    }

    fun Fragment.hideKeyboard() {
        activity?.window?.decorView?.clearFocus()
        view?.let {
            hideKeyboard(it)
        }
    }

    fun View?.setAppBarNoScrollFlagsOnTV() {
        if (isLayout(TV or EMULATOR)) {
            this?.updateLayoutParams<AppBarLayout.LayoutParams> {
                scrollFlags = AppBarLayout.LayoutParams.SCROLL_FLAG_NO_SCROLL
            }
        }
    }

    fun Activity.hideKeyboard() {
        window?.decorView?.clearFocus()
        this.findViewById<View>(android.R.id.content)?.rootView?.let {
            hideKeyboard(it)
        }
    }

    fun Activity?.navigate(
        navigationId: Int,
        args: Bundle? = null,
        navOptions: NavOptions? = null // To control nav graph & manage back stack
    ) {
        val tag = "NavComponent"
        if (this is FragmentActivity) {
            try {
                runOnUiThread {
                    // Navigate using navigation ID
                    val navHostFragment =
                        supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as? NavHostFragment
                    Log.i(tag, "Navigating to fragment: $navigationId")
                    navHostFragment?.navController?.let { controller ->
                        val actionOptions = controller.currentDestination
                            ?.getAction(navigationId)
                            ?.navOptions
                        val animatedOptions = NavigationMotion.withAnimations(
                            this,
                            navOptions ?: actionOptions,
                        )
                        controller.navigate(navigationId, args, animatedOptions)
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    // Open activities from an activity outside the nav graph
    fun Context.openActivity(activity: Class<*>, args: Bundle? = null, baseIntent: Intent? = null) {
        val tag = "NavComponent"
        try {
            val intent = baseIntent ?: Intent()
            intent.setClass(this, activity)

            if (args != null) {
                intent.putExtras(args)
            }
            Log.i(tag, "Navigating to Activity: ${activity.simpleName}")
            startActivity(intent)
        } catch (t: Throwable) {
            logError(t)
        }
    }

    /** If you want to call this from a BackPressedCallback, pass the name of the callback to temporarily disable it */
    fun FragmentActivity.popCurrentPage(fromBackPressedCallback: String? = null) {
        // Use the main looper handler to post actions on the main thread
        main {
            // Post the back press action to the main thread handler to ensure it executes
            // after any currently pending UI updates or fragment transactions.
            if (fromBackPressedCallback != null) {
                disableBackPressedCallback(fromBackPressedCallback)
            }
            if (!supportFragmentManager.isStateSaved) {
                // Get the top fragment from the back stack
                Log.d("popFragment", "Destroying Fragment")
                // If the state is not saved, it's safe to perform the back press action.
                onBackPressedDispatcher.onBackPressed()
            } else {
                // If the state is saved, retry the back press action after a slight delay.
                // This gives the FragmentManager time to complete any ongoing state-saving
                // operations or transactions, ensuring that we do not encounter an IllegalStateException.
                delay(100)
                if (!supportFragmentManager.isStateSaved) {
                    Log.d("popFragment", "Destroying after delay")
                    onBackPressedDispatcher.onBackPressed()
                }
            }
            if (fromBackPressedCallback != null) {
                enableBackPressedCallback(fromBackPressedCallback)
            }
        }
    }

    @ColorInt
    fun Context.getResourceColor(@AttrRes resource: Int, alphaFactor: Float = 1f): Int {
        val color = colorFromAttribute(resource)
        return if (alphaFactor < 1f) adjustAlpha(color, alphaFactor) else color
    }

    @ColorInt
    fun Context.colorFromAttribute(@AttrRes attribute: Int): Int {
        var color = 0
        withStyledAttributes(attrs = intArrayOf(attribute)) {
            color = getColor(0, 0)
        }
        return color
    }

    @ColorInt
    fun adjustAlpha(@ColorInt color: Int, factor: Float): Int {
        val alpha = (color.alpha * factor).roundToInt()
        return Color.argb(alpha, color.red, color.green, color.blue)
    }

    var createPaletteAsyncCache: HashMap<String, Palette> = hashMapOf()
    fun createPaletteAsync(url: String, bitmap: Bitmap, callback: (Palette) -> Unit) {
        createPaletteAsyncCache[url]?.let { palette ->
            callback.invoke(palette)
            return
        }
        Palette.from(bitmap).generate { paletteNull ->
            paletteNull?.let { palette ->
                createPaletteAsyncCache[url] = palette
                callback(palette)
            }
        }
    }

    fun Activity.hideSystemUI() {
        // Enables regular immersive mode.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            return
        }

        // For "lean back" mode, remove SYSTEM_UI_FLAG_IMMERSIVE.
        // Or for "sticky immersive," replace it with SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        // Set the content to appear under the system bars so that the
                        // content doesn't resize when the system bars hide and show.
                        or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        // Hide the nav bar and status bar
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
    }

    fun Activity.enableEdgeToEdgeCompat() {
        // WindowCompat handles the API-level differences on all supported Android versions.
        WindowCompat.enableEdgeToEdge(window)
    }

    fun Activity.setNavigationBarColorCompat(@AttrRes resourceId: Int) {
        // edge-to-edge handles this
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return

        @Suppress("DEPRECATION")
        window?.navigationBarColor = colorFromAttribute(resourceId)
    }

    fun Context.getStatusBarHeight(): Int {
        if (isLayout(TV or EMULATOR)) {
            return 0
        }

        var result = 0
        val resourceId = resources.getIdentifier("status_bar_height", "dimen", "android")
        if (resourceId > 0) {
            result = resources.getDimensionPixelSize(resourceId)
        }
        return result
    }

    fun fixPaddingStatusbarMargin(v: View?) {
        if (v == null) return
        val ctx = v.context ?: return

        v.layoutParams = v.layoutParams.apply {
            if (this is MarginLayoutParams) {
                setMargins(
                    v.marginLeft,
                    v.marginTop + ctx.getStatusBarHeight(),
                    v.marginRight,
                    v.marginBottom
                )
            }
        }
    }

    fun fixPaddingStatusbarView(v: View?) {
        if (v == null) return
        val ctx = v.context ?: return
        val params = v.layoutParams
        params.height = ctx.getStatusBarHeight()
        v.layoutParams = params
    }

    private fun View.basePaddingForInsets(): IntArray {
        (getTag(R.id.edge_to_edge_base_padding) as? IntArray)?.let { return it }
        return intArrayOf(paddingLeft, paddingTop, paddingRight, paddingBottom).also {
            setTag(R.id.edge_to_edge_base_padding, it)
        }
    }

    private fun View.isVerticalScrollContainer(): Boolean = when (this) {
        is RecyclerView -> when (val manager = layoutManager) {
            is LinearLayoutManager -> manager.orientation == RecyclerView.VERTICAL
            is StaggeredGridLayoutManager -> manager.orientation == RecyclerView.VERTICAL
            else -> false
        }
        is AbsListView, is ScrollView, is NestedScrollView -> true
        else -> false
    }

    private fun ViewGroup.applyBottomClearanceToChildren(clearance: Int) {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child is RecyclerView || child is AbsListView ||
                child is ScrollView || child is NestedScrollView
            ) {
                if (child.isVerticalScrollContainer()) {
                    val base = child.basePaddingForInsets()
                    child.updatePadding(bottom = base[3] + clearance)
                    (child as? ViewGroup)?.clipToPadding = false
                }
                // Never modify individual card/poster descendants inside any scrolling container.
                continue
            }

            val params = child.layoutParams
            val bottomAnchored = when (params) {
                is FrameLayout.LayoutParams ->
                    params.gravity != -1 &&
                        (params.gravity and Gravity.BOTTOM) == Gravity.BOTTOM
                is ConstraintLayout.LayoutParams ->
                    params.bottomToBottom == 0
                is CoordinatorLayout.LayoutParams ->
                    (params.gravity != -1 &&
                        params.gravity != Gravity.NO_GRAVITY &&
                        (params.gravity and Gravity.BOTTOM) == Gravity.BOTTOM) ||
                        (params.anchorGravity != -1 &&
                            (params.anchorGravity and Gravity.BOTTOM) == Gravity.BOTTOM)
                is android.widget.LinearLayout.LayoutParams ->
                    params.gravity != -1 &&
                        (params.gravity and Gravity.BOTTOM) == Gravity.BOTTOM
                else -> false
            }

            if (bottomAnchored && params is MarginLayoutParams) {
                val baseMargin = child.getTag(R.id.edge_to_edge_base_bottom_margin) as? Int
                    ?: params.bottomMargin.also {
                        child.setTag(R.id.edge_to_edge_base_bottom_margin, it)
                    }
                params.bottomMargin = baseMargin + clearance
                child.layoutParams = params
                // Its children move with it, so lifting them too would double the gap.
                continue
            }

            if (child is ViewGroup) child.applyBottomClearanceToChildren(clearance)
        }
    }

    fun fixSystemBarsPadding(
        v: View,
        @DimenRes heightResId: Int? = null,
        @DimenRes widthResId: Int? = null,
        padTop: Boolean = true,
        padBottom: Boolean = true,
        padLeft: Boolean = true,
        padRight: Boolean = true,
        overlayCutout: Boolean = true,
        fixIme: Boolean = false
    ) {
        // WindowInsetsCompat supports edge-to-edge on all supported Android versions.
        ViewCompat.setOnApplyWindowInsetsListener(v) { view, windowInsets ->
            val leftCheck = if (view.isRtl()) padRight else padLeft
            val rightCheck = if (view.isRtl()) padLeft else padRight
            val insetTypes = WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                if (fixIme) WindowInsetsCompat.Type.ime() else 0
            val insets = windowInsets.getInsets(insetTypes)
            val base = view.basePaddingForInsets()
            val homeRoot = view.rootView.findViewById<View>(R.id.homeRoot)
            val rootObstruction = homeRoot?.getTag(R.id.edge_to_edge_nav_obstruction) as? Int
            val activityObstruction = CommonActivity.activity?.window?.decorView
                ?.getTag(R.id.edge_to_edge_nav_obstruction) as? Int
            val dockObstruction = rootObstruction ?: activityObstruction ?: 0
            // A docked bar already reserves its space. A floating dock is handled by DockClearance.
            val bottomClearance = if (dockObstruction < 0) 0 else insets.bottom

            view.updatePadding(
                left = base[0] + (if (leftCheck) insets.left else 0),
                top = base[1] + (if (padTop) insets.top else 0),
                right = base[2] + (if (rightCheck) insets.right else 0),
            )

            // Keep lists drawing under the dock while letting their final rows scroll above it.
            // Bottom-anchored actions are lifted clear of the dock/system gesture region.
            if (view.isVerticalScrollContainer()) {
                val original = view.basePaddingForInsets()
                view.updatePadding(bottom = original[3] + bottomClearance)
                (view as? ViewGroup)?.clipToPadding = false
            } else {
                (view as? ViewGroup)?.applyBottomClearanceToChildren(bottomClearance)
            }

            heightResId?.let {
                val heightPx = view.resources.getDimensionPixelSize(it)
                view.updateLayoutParams { height = heightPx + if (padBottom) bottomClearance else 0 }
            }

            widthResId?.let {
                val widthPx = view.resources.getDimensionPixelSize(it)
                view.updateLayoutParams {
                    val startInset = if (view.isRtl()) insets.right else insets.left
                    width = if (startInset > 0) widthPx + startInset else widthPx
                }
            }

            if (overlayCutout && isLayout(PHONE)) {
                val cutout = windowInsets.displayCutout
                if (cutout != null) {
                    val left = if (!leftCheck) 0 else cutout.safeInsetLeft
                    val right = if (!rightCheck) 0 else cutout.safeInsetRight
                    view.overlay.clear()
                    if (left > 0 || right > 0) {
                        view.overlay.add(
                            CutoutOverlayDrawable(view, leftCutout = left, rightCutout = right)
                        )
                    }
                }
            }
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(v)
    }

    fun Context.getNavigationBarHeight(): Int {
        var result = 0
        val resourceId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (resourceId > 0) {
            result = resources.getDimensionPixelSize(resourceId)
        }
        return result
    }

    fun Context?.isBottomLayout(): Boolean {
        if (this == null) return true
        val settingsManager = PreferenceManager.getDefaultSharedPreferences(this)
        return settingsManager.getBoolean(getString(R.string.bottom_title_key), true)
    }

    fun Activity.changeStatusBarState(hide: Boolean) {
        try {
            if (hide) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.hide(WindowInsetsCompat.Type.statusBars())
                } else {
                    @Suppress("DEPRECATION")
                    window.setFlags(
                        WindowManager.LayoutParams.FLAG_FULLSCREEN,
                        WindowManager.LayoutParams.FLAG_FULLSCREEN
                    )
                }
            } else {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.show(WindowInsetsCompat.Type.statusBars())
                } else {
                    @Suppress("DEPRECATION")
                    window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                }
            }
        } catch (t: Throwable) {
            logError(t)
        }
    }

    // Shows the system bars by removing all the flags
    // except for the ones that make the content appear under the system bars.
    fun Activity.showSystemUI() {
        @Suppress("DEPRECATION")
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                )
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            if (isLayout(EMULATOR)) {
                controller.show(WindowInsetsCompat.Type.navigationBars())
                controller.hide(WindowInsetsCompat.Type.statusBars())
            } else controller.show(WindowInsetsCompat.Type.systemBars())
            ViewCompat.requestApplyInsets(window.decorView)
            return
        }

        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)

        changeStatusBarState(isLayout(EMULATOR))
        ViewCompat.requestApplyInsets(window.decorView)
    }

    fun hideKeyboard(view: View?) {
        if (view == null) return

        val inputMethodManager =
            view.context.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager?
        inputMethodManager?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun showInputMethod(view: View?) {
        if (view == null) return
        val inputMethodManager =
            view.context.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager?
        inputMethodManager?.showSoftInput(view, 0)
    }

    fun Dialog?.dismissSafe(activity: Activity?) {
        if (this?.isShowing == true && activity?.isFinishing == false) {
            this.dismiss()
        }
    }

    fun Dialog?.dismissSafe() {
        if (this?.isShowing == true && activity?.isFinishing != true) {
            this.dismiss()
        }
    }

    /**
     * Source: https://stackoverflow.com/questions/70954321/circular-progress-indicator-inside-buttons-android-material-design
     *
     * Shows indeterminate progress bar on this button in place of where icon would be.
     * By default the tint of progress bar is the same as iconTint.
     *
     * @param tintColor (@ColorInt Int) Sets custom progress bar tint color.
     */
    fun MaterialButton.showProgress(@ColorInt tintColor: Int = this.iconTint.defaultColor) =
        // Use runOnMainThreadNative to allow process on io threads, to make the code a bit cleaner
        runOnMainThreadNative {
            // No need to set it again, as then it will reset the animation
            if(this.icon is IndeterminateDrawable<*>) {
                return@runOnMainThreadNative
            }
            val spec = CircularProgressIndicatorSpec(
                context, null, 0,
                com.google.android.material.R.style.Widget_Material3_CircularProgressIndicator_ExtraSmall
            )

            spec.indicatorColors = intArrayOf(tintColor)

            val progressIndicatorDrawable =
                IndeterminateDrawable.createCircularDrawable(context, spec)

            this.icon = progressIndicatorDrawable
            if (this.getTag(R.id.text1) == null)
                this.setTag(R.id.text1, this.text)
            this.text = ""
        }

    fun MaterialButton.hideProgress() =
        runOnMainThreadNative {
            this.text = this.getTag(R.id.text1) as? String
            this.icon = null
        }

    /**id, stringRes */
    @SuppressLint("RestrictedApi")
    fun View.popupMenuNoIcons(
        items: List<Pair<Int, Int>>,
        onMenuItemClick: MenuItem.() -> Unit,
    ): PopupMenu {
        val ctw = ContextThemeWrapper(context, R.style.PopupMenu)
        val popup = PopupMenu(
            ctw,
            this,
            Gravity.NO_GRAVITY,
            androidx.appcompat.R.attr.actionOverflowMenuStyle,
            0
        )

        items.forEach { (id, stringRes) ->
            popup.menu.add(0, id, 0, stringRes)
        }

        (popup.menu as? MenuBuilder)?.setOptionalIconsVisible(true)

        popup.setOnMenuItemClickListener {
            it.onMenuItemClick()
            true
        }

        showAsSheet(popup, onMenuItemClick)
        return popup
    }

    private fun View.showAsSheet(popup: PopupMenu, onMenuItemClick: MenuItem.() -> Unit) {
        var owner = context
        while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
        val activity = owner as? Activity ?: CommonActivity.activity
        if (activity == null || isLayout(TV)) {
            popup.show()
            return
        }
        val items = (0 until popup.menu.size()).map { popup.menu.getItem(it) }
        activity.showBottomDialog(
            items.map { it.title.toString() }, -1, "", false, {}
        ) { items[it].onMenuItemClick() }
    }

    /**id, string */
    @SuppressLint("RestrictedApi")
    fun View.popupMenuNoIconsAndNoStringRes(
        items: List<Pair<Int, String>>,
        onMenuItemClick: MenuItem.() -> Unit,
    ): PopupMenu {
        val ctw = ContextThemeWrapper(context, R.style.PopupMenu)
        val popup = PopupMenu(
            ctw,
            this,
            Gravity.NO_GRAVITY,
            androidx.appcompat.R.attr.actionOverflowMenuStyle,
            0
        )

        items.forEach { (id, string) ->
            popup.menu.add(0, id, 0, string)
        }

        (popup.menu as? MenuBuilder)?.setOptionalIconsVisible(true)

        popup.setOnMenuItemClickListener {
            it.onMenuItemClick()
            true
        }

        showAsSheet(popup, onMenuItemClick)
        return popup
    }

    /**
     * Shows a solid-opaque, symmetrical, text-only Material 3 Expressive grouped overflow menu
     * anchored to this View. Uses a shadow-padded wrapper + solid rounded LinearLayout outline so
     * hardware shadows, corners, and anchor alignment are exact across every OEM ROM and theme.
     */
    fun View.showExpressivePopupMenu(
        items: List<Pair<Int, String>>,
        onItemClick: (id: Int) -> Unit,
    ): android.widget.PopupWindow? {
        if (items.isEmpty()) return null
        val ctx = context
        val dm = ctx.resources.displayMetrics
        val dp = dm.density

        val pageBg = ctx.colorFromAttribute(R.attr.primaryBlackBackground) or 0xFF000000.toInt()
        val rawItemBg = ctx.colorFromAttribute(R.attr.popupItemColor) or 0xFF000000.toInt()
        val textColor = ctx.colorFromAttribute(R.attr.textColor) or 0xFF000000.toInt()
        val isLight = androidx.core.graphics.ColorUtils.calculateLuminance(pageBg) > 0.5

        val containerColor = if (isLight) {
            Color.WHITE
        } else {
            androidx.core.graphics.ColorUtils.blendARGB(pageBg, Color.WHITE, 0.06f) or 0xFF000000.toInt()
        }
        val rowBgColor = if (isLight) {
            rawItemBg
        } else {
            androidx.core.graphics.ColorUtils.blendARGB(rawItemBg, Color.WHITE, 0.04f) or 0xFF000000.toInt()
        }
        val rippleColor = androidx.core.graphics.ColorUtils.setAlphaComponent(textColor, if (isLight) 24 else 36)

        val typeface = androidx.core.content.res.ResourcesCompat.getFont(ctx, R.font.nunito_medium)
        val containerRadius = 26f * dp
        val outerRowRadius = 18f * dp
        val innerRowRadius = 6f * dp
        val containerPad = (8f * dp).toInt()
        val rowGap = (3f * dp).toInt()
        val rowPadH = (20f * dp).toInt()
        val rowPadV = (10f * dp).toInt()
        val rowMinH = (46f * dp).toInt()
        val minMenuWidth = (208f * dp).toInt()
        val screenMargin = (12f * dp).toInt()
        val maxMenuWidth = (dm.widthPixels - screenMargin * 2).coerceAtLeast(minMenuWidth)
        val shadowPad = (14f * dp).toInt()
        val anchorGap = (8f * dp).toInt()

        val outerWrapper = FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
        }

        val card = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(containerPad, containerPad, containerPad, containerPad)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = containerRadius
                setColor(containerColor)
            }
            elevation = 10f * dp
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, containerRadius)
                }
            }
            clipToOutline = true
        }

        val popup = android.widget.PopupWindow(
            outerWrapper,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            isClippingEnabled = false
            elevation = 0f
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            animationStyle = 0
        }

        // Measure the widest label so every pill row shares one crisp symmetrical width.
        val probe = android.widget.TextView(ctx).apply {
            textSize = 14.5f
            if (typeface != null) this.typeface = typeface
        }
        val widestTextPx = items.maxOf { (_, title) -> probe.paint.measureText(title) }.toInt()
        val targetCardWidth = (widestTextPx + rowPadH * 2 + containerPad * 2 + (8f * dp).toInt())
            .coerceIn(minMenuWidth, maxMenuWidth)

        items.forEachIndexed { index, (id, title) ->
            val topR = if (index == 0) outerRowRadius else innerRowRadius
            val bottomR = if (index == items.lastIndex) outerRowRadius else innerRowRadius
            val radii = floatArrayOf(topR, topR, topR, topR, bottomR, bottomR, bottomR, bottomR)

            val fill = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadii = radii
                setColor(rowBgColor)
            }
            val mask = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadii = radii
                setColor(Color.WHITE)
            }
            val ripple = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(rippleColor),
                fill,
                mask
            )

            val tv = android.widget.TextView(ctx).apply {
                text = title
                textSize = 14.5f
                setTextColor(textColor)
                if (typeface != null) this.typeface = typeface
                gravity = Gravity.CENTER
                minHeight = rowMinH
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(rowPadH, rowPadV, rowPadH, rowPadV)
                isClickable = true
                isFocusable = true
                background = ripple
                setOnClickListener { view ->
                    view.performAppHaptic(HapticEvent.PRESS)
                    popup.dismiss()
                    onItemClick(id)
                }
            }
            val lp = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                if (index < items.lastIndex) bottomMargin = rowGap
            }
            card.addView(tv, lp)
        }

        outerWrapper.addView(
            card,
            FrameLayout.LayoutParams(
                targetCardWidth,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        outerWrapper.measure(
            View.MeasureSpec.makeMeasureSpec(targetCardWidth + shadowPad * 2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val totalW = outerWrapper.measuredWidth
        val totalH = outerWrapper.measuredHeight
        val cardH = totalH - shadowPad * 2

        val loc = IntArray(2)
        getLocationInWindow(loc)
        // Align visible card right edge with anchor right edge.
        val visibleLeft = (loc[0] + width - targetCardWidth)
            .coerceIn(screenMargin, (dm.widthPixels - targetCardWidth - screenMargin).coerceAtLeast(screenMargin))
        val belowVisibleTop = loc[1] + height + anchorGap
        val visibleTop = if (belowVisibleTop + cardH > dm.heightPixels - (24f * dp).toInt()) {
            (loc[1] - cardH - anchorGap).coerceAtLeast(screenMargin)
        } else {
            belowVisibleTop
        }

        val x = visibleLeft - shadowPad
        val y = visibleTop - shadowPad

        card.pivotX = targetCardWidth.toFloat()
        card.pivotY = 0f
        card.scaleX = 0.92f
        card.scaleY = 0.92f
        card.alpha = 1f
        popup.width = totalW
        popup.height = totalH
        popup.showAtLocation(rootView, Gravity.TOP or Gravity.START, x, y)
        card.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f))
            .start()
        return popup
    }
}

private class CutoutOverlayDrawable(
    private val view: View,
    private val leftCutout: Int,
    private val rightCutout: Int,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    override fun draw(canvas: Canvas) {
        if (leftCutout > 0) canvas.drawRect(
            0f,
            0f,
            leftCutout.toFloat(),
            view.height.toFloat(),
            paint
        )
        if (rightCutout > 0) {
            canvas.drawRect(
                view.width - rightCutout.toFloat(),
                0f, view.width.toFloat(),
                view.height.toFloat(),
                paint
            )
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.OPAQUE
}