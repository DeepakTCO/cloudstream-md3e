package com.lagradost.cloudstream4.haptics

import android.content.Context
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import androidx.preference.PreferenceManager

fun initAppHaptics(context: Context) {
    val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    AppHapticsState.enabled = prefs.getBoolean(AppHapticsState.PREF_KEY, true)
}

fun HapticEvent.toCompatConstant(): Int =
    when (this) {
        HapticEvent.PRESS -> HapticFeedbackConstantsCompat.VIRTUAL_KEY
        HapticEvent.TOGGLE_ON -> HapticFeedbackConstantsCompat.TOGGLE_ON
        HapticEvent.TOGGLE_OFF -> HapticFeedbackConstantsCompat.TOGGLE_OFF
        HapticEvent.CONFIRM -> HapticFeedbackConstantsCompat.CONFIRM
        HapticEvent.REJECT -> HapticFeedbackConstantsCompat.REJECT
        HapticEvent.DRAG_START -> HapticFeedbackConstantsCompat.DRAG_START
        HapticEvent.DRAG_SNAP -> HapticFeedbackConstantsCompat.GESTURE_THRESHOLD_ACTIVATE
        HapticEvent.LONG_PRESS -> HapticFeedbackConstantsCompat.LONG_PRESS
        HapticEvent.SEGMENT_TICK -> HapticFeedbackConstantsCompat.SEGMENT_TICK
        HapticEvent.DICE_ROLL -> HapticFeedbackConstantsCompat.CONTEXT_CLICK
    }

/**
 * Triggers Metrolist's exact ViewCompat + HapticFeedbackConstantsCompat mechanism on any Android
 * View, gated by [AppHapticsState.enabled].
 */
fun View.performAppHaptic(event: HapticEvent) {
    if (!AppHapticsState.enabled) return
    ViewCompat.performHapticFeedback(this, event.toCompatConstant())
}

@Composable
internal actual fun rememberPlatformHaptics(): (HapticEvent) -> Unit {
    val view = LocalView.current
    return remember(view) {
        { event ->
            ViewCompat.performHapticFeedback(view, event.toCompatConstant())
        }
    }
}
