package com.lagradost.cloudstream4.haptics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@Composable
internal actual fun rememberPlatformHaptics(): (HapticEvent) -> Unit = remember { {} }
