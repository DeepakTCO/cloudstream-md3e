package com.lagradost.cloudstream4.compose

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Applies the sheet's own surface color to the platform navigation area. */
@Composable
internal expect fun ConfigureSheetNavigationBar(color: Color)
