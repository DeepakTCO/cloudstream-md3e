package com.lagradost.cloudstream3.utils

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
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
        window.decorView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }

            override fun onViewDetachedFromWindow(view: View) = Unit
        })
        return dialog
    }
}

/** Opens the sheet fully at [fraction] of the screen height, for popups with their own lists. */
fun BottomSheetDialog.expandTall(fraction: Float = 0.9f) {
    val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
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
