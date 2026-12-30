package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * Intercepts and suppresses promotional, donation, UPI, community, and countdown popups
 * injected by third-party extensions **before their first frame is rendered** so they never
 * flash on screen, while leaving all CloudStream dialogs and legitimate extension settings untouched.
 */
object PluginPopupBlocker {
    private const val TAG = "PluginPopupBlocker"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val inspectedRoots = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val attachedActivities = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var windowListHooked = false

    private val strongPromoPhrases = listOf(
        "buy me a coffee",
        "pay with upi",
        "not affiliated with cloudstream",
        "gpay • phonepe",
        "gpay · phonepe",
        "phonepe • paytm",
        "phonepe · paytm",
        "support desi repo",
        "maybe later (",
        "ko-fi.com",
        "buymeacoffee",
        "patreon.com",
        "upi://pay",
    )

    private val supportSignals = listOf(
        "support ",
        "donate",
        "donation",
        "small tip",
        "fuel daily",
        "built & fixed solo",
        "maintained solo",
        "join the community",
        "report broken links",
        "early plugin updates",
        "100% free",
        "no paywalls",
        "daily fixes",
        "maybe later",
        "pay with upi",
        "buy me a coffee",
        "gpay",
        "phonepe",
        "paytm",
        "telegram",
        "discord",
        "patreon",
        "ko-fi",
        "paypal",
    )

    fun attach(activity: Activity) {
        activeActivityRef = WeakReference(activity)
        installWindowListHook()
        if (!attachedActivities.add(activity)) return

        val decor = activity.window?.decorView as? ViewGroup ?: return
        val activityRef = WeakReference(activity)
        val listener = object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                val act = activityRef.get() ?: return
                if (child == null) return
                if (child.id == android.R.id.content ||
                    child.id == android.R.id.statusBarBackground ||
                    child.id == android.R.id.navigationBarBackground
                ) return
                guardOverlayView(act, child, isSeparateWindow = false)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        }
        decor.setOnHierarchyChangeListener(listener)

        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content?.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                val act = activityRef.get() ?: return
                if (child == null) return
                guardOverlayView(act, child, isSeparateWindow = false)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }

    /**
     * Hooks WindowManagerGlobal.mViews so newly added Dialog windows are inspected synchronously
     * inside Dialog.show() and blocked via OnPreDrawListener BEFORE a single pixel or dim layer
     * reaches the screen.
     */
    @SuppressLint("PrivateApi")
    private fun installWindowListHook() {
        if (windowListHooked) return
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            val current = mViewsField.get(wmg)
            if (current is HookedWindowList) {
                windowListHooked = true
                return
            }
            @Suppress("UNCHECKED_CAST")
            val existing = current as? ArrayList<View> ?: return
            val hooked = HookedWindowList(existing)
            mViewsField.set(wmg, hooked)
            windowListHooked = true
        } catch (t: Throwable) {
            Log.w(TAG, "WindowManagerGlobal hook unavailable, using fallback: ${t.message}")
        }
    }

    private class HookedWindowList(initial: List<View>) : ArrayList<View>(initial) {
        override fun add(element: View): Boolean {
            val added = super.add(element)
            onWindowRootAdded(element)
            return added
        }

        override fun add(index: Int, element: View) {
            super.add(index, element)
            onWindowRootAdded(element)
        }
    }

    private fun onWindowRootAdded(root: View) {
        val act = activeActivityRef?.get() ?: return
        if (act.isFinishing || act.isDestroyed) return
        if (root === act.window?.decorView) return

        val checkNow = {
            if (isPromoView(root)) {
                suppressWindowRoot(act, root)
            } else {
                guardOverlayView(act, root, isSeparateWindow = true)
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            checkNow()
        } else {
            mainHandler.post(checkNow)
        }
    }

    /**
     * Checks immediately and attaches a pre-draw guard so even if a plugin populates its dialog
     * text right after `show()`, the promo frame is cancelled (`return false`) and never drawn.
     */
    private fun guardOverlayView(activity: Activity, root: View, isSeparateWindow: Boolean) {
        if (isPromoView(root)) {
            if (isSeparateWindow) {
                suppressWindowRoot(activity, root)
            } else {
                suppressOverlayChild(activity, root)
            }
            return
        }
        if (!inspectedRoots.add(root)) return

        val activityRef = WeakReference(activity)
        val rootRef = WeakReference(root)
        var checksRemaining = 6
        val preDrawListener = object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val r = rootRef.get() ?: return true
                val act = activityRef.get() ?: return true
                if (isPromoView(r)) {
                    r.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                    if (isSeparateWindow) {
                        suppressWindowRoot(act, r)
                    } else {
                        suppressOverlayChild(act, r)
                    }
                    // Returning false cancels this draw pass completely so zero pixels flash.
                    return false
                }
                checksRemaining--
                if (checksRemaining <= 0) {
                    r.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                }
                return true
            }
        }
        root.viewTreeObserver.takeIf { it.isAlive }?.addOnPreDrawListener(preDrawListener)
    }

    fun onWindowFocusLost(activity: Activity) {
        activeActivityRef = WeakReference(activity)
        val ref = WeakReference(activity)
        // Run immediately first, then re-check briefly in case text is populated asynchronously.
        dismissPluginPromoWindows(activity)
        val delays = longArrayOf(0L, 16L, 50L, 150L, 400L)
        delays.forEach { delayMs ->
            mainHandler.postDelayed({
                val act = ref.get() ?: return@postDelayed
                if (act.isFinishing || act.isDestroyed) return@postDelayed
                dismissPluginPromoWindows(act)
            }, delayMs)
        }
    }

    private fun suppressOverlayChild(activity: Activity, child: View) {
        Log.i(TAG, "Blocked plugin promo overlay before draw")
        child.visibility = View.GONE
        child.alpha = 0f
        child.post {
            (child.parent as? ViewGroup)?.removeView(child)
            activity.window?.decorView?.requestLayout()
        }
    }

    @SuppressLint("PrivateApi")
    private fun suppressWindowRoot(activity: Activity, root: View) {
        Log.i(TAG, "Blocked extension promotional popup before draw")
        root.visibility = View.GONE
        root.alpha = 0f
        // Immediately strip dim-behind from the backing window so the screen doesn't even flicker dark.
        clearWindowDim(root)
        mainHandler.post {
            val dismissed = tryDismissBackingDialog(root)
            if (!dismissed) {
                runCatching {
                    activity.windowManager.removeViewImmediate(root)
                }.onFailure {
                    runCatching {
                        val wmgClass = Class.forName("android.view.WindowManagerGlobal")
                        val wmg = wmgClass.getMethod("getInstance").invoke(null) ?: return@runCatching
                        val removeView = wmgClass.getMethod(
                            "removeView",
                            View::class.java,
                            Boolean::class.javaPrimitiveType,
                        )
                        removeView.invoke(wmg, root, true)
                    }
                }
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun dismissPluginPromoWindows(activity: Activity) {
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val getInstance = wmgClass.getMethod("getInstance")
            val wmg = getInstance.invoke(null) ?: return
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val views = (mViewsField.get(wmg) as? List<View>)?.toList() ?: return

            val activityDecor = activity.window?.decorView
            for (root in views) {
                if (root === activityDecor) continue
                if (!isPromoView(root)) continue
                suppressWindowRoot(activity, root)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not inspect windows: ${t.message}")
        }
    }

    private fun clearWindowDim(decorRoot: View) {
        runCatching {
            val windowField = decorRoot.javaClass.getDeclaredField("mWindow").apply {
                isAccessible = true
            }
            val window = windowField.get(decorRoot) as? android.view.Window ?: return
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setDimAmount(0f)
            window.setWindowAnimations(0)
        }
    }

    private fun tryDismissBackingDialog(decorRoot: View): Boolean {
        return try {
            val windowField = decorRoot.javaClass.getDeclaredField("mWindow").apply {
                isAccessible = true
            }
            val window = windowField.get(decorRoot) ?: return false
            val callbackMethod = window.javaClass.getMethod("getCallback")
            val callback = callbackMethod.invoke(window)
            if (callback is Dialog) {
                callback.window?.setWindowAnimations(0)
                callback.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                callback.setOnCancelListener(null)
                callback.setOnDismissListener(null)
                callback.dismiss()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isPromoView(root: View): Boolean {
        val sb = StringBuilder()
        collectText(root, sb, 0)
        if (sb.isEmpty()) return false
        val text = sb.toString().lowercase()

        if (strongPromoPhrases.any { text.contains(it) }) {
            return true
        }
        val hits = supportSignals.count { text.contains(it) }
        return hits >= 3
    }

    private fun collectText(view: View, out: StringBuilder, depth: Int) {
        if (depth > 18 || out.length > 4000) return
        if (view is TextView) {
            view.text?.takeIf { it.isNotBlank() }?.let {
                out.append(it).append('\n')
            }
            view.contentDescription?.takeIf { it.isNotBlank() }?.let {
                out.append(it).append('\n')
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectText(view.getChildAt(i), out, depth + 1)
            }
        }
    }
}
