package com.lagradost.cloudstream3.utils

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.lagradost.cloudstream3.plugins.PluginManager
import java.lang.ref.WeakReference

/**
 * Blocks promotional, donation, UPI, community, and countdown popups injected by
 * third-party extensions (both standalone Dialog windows and DecorView overlays)
 * while leaving all CloudStream dialogs and legitimate extension settings untouched.
 */
object PluginPopupBlocker {
    private const val TAG = "PluginPopupBlocker"
    private val mainHandler = Handler(Looper.getMainLooper())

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
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val activityRef = WeakReference(activity)
        val listener = object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                val act = activityRef.get() ?: return
                if (child == null) return
                // Never touch core window chrome or fragment containers.
                if (child.id == android.R.id.content ||
                    child.id == android.R.id.statusBarBackground ||
                    child.id == android.R.id.navigationBarBackground
                ) return
                // Delay one tick so inflated child TextViews exist before checking.
                child.postDelayed({
                    if (isPromoView(child)) {
                        Log.i(TAG, "Blocked plugin promo overlay in decorView")
                        (child.parent as? ViewGroup)?.removeView(child)
                        act.window?.decorView?.requestLayout()
                    }
                }, 100L)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        }
        decor.setOnHierarchyChangeListener(listener)

        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        content?.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                if (child == null) return
                child.postDelayed({
                    if (isPromoView(child)) {
                        Log.i(TAG, "Blocked plugin promo overlay in content")
                        (child.parent as? ViewGroup)?.removeView(child)
                    }
                }, 80L)
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
    }

    fun onWindowFocusLost(activity: Activity) {
        val ref = WeakReference(activity)
        // Re-check a few times because plugins often populate dialog text or countdowns after show().
        val delays = longArrayOf(40L, 160L, 400L, 900L, 1600L)
        delays.forEach { delayMs ->
            mainHandler.postDelayed({
                val act = ref.get() ?: return@postDelayed
                if (act.isFinishing || act.isDestroyed) return@postDelayed
                dismissPluginPromoWindows(act)
            }, delayMs)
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

                Log.i(TAG, "Dismissing extension promotional popup window")
                // First hide immediately so the user never sees it flash.
                root.visibility = View.GONE
                root.alpha = 0f

                val dismissed = tryDismissBackingDialog(root)
                if (!dismissed) {
                    runCatching {
                        activity.windowManager.removeViewImmediate(root)
                    }.onFailure {
                        runCatching {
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
        } catch (t: Throwable) {
            Log.w(TAG, "Could not inspect windows: ${t.message}")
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
            if (callback is android.app.Dialog) {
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
