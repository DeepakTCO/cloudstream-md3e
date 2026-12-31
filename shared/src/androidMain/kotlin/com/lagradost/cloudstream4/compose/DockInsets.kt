package com.lagradost.cloudstream4.compose

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Pixels covered by the floating navigation dock, 0 when it is hidden or docked. */
object DockInsets {
    var heightPx by mutableIntStateOf(0)
}
