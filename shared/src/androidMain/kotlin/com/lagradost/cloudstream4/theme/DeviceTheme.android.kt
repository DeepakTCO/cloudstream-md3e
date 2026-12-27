package com.lagradost.cloudstream4.theme

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource

internal actual object DeviceTheme {
    @Composable
    @ReadOnlyComposable
    @RequiresApi(Build.VERSION_CODES.S)
    private fun buildDynamicScheme(darkMode: Boolean): CloudStreamColorScheme {
        val context = LocalContext.current
        val scheme = if (darkMode) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        return CloudStreamColorScheme(
            background = scheme.background,
            surfaceVariant = scheme.surfaceVariant,
            surface = scheme.surface,
            surfaceContainer = scheme.surfaceContainer,
            onBackground = scheme.onBackground,
            onSurfaceVariant = scheme.onSurfaceVariant,
            icon = scheme.onSurface,
            primary = scheme.primary,
            ongoing = CloudStreamPalette.Ongoing,
            isLight = !darkMode,
            onPrimary = scheme.onPrimary,
        )
    }

    @Composable
    @ReadOnlyComposable
    actual fun resolveDynamicTheme(darkMode: Boolean): CloudStreamColorScheme {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            buildDynamicScheme(darkMode)
        } else if (darkMode) {
            darkScheme()
        } else {
            lightScheme()
        }
    }

    @Composable
    @ReadOnlyComposable
    actual fun resolveDynamicPrimaryColor(): Color {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            colorResource(android.R.color.system_accent1_200)
        } else {
            CloudStreamPrimaryColor.NORMAL.color
        }
    }

    @Composable
    @ReadOnlyComposable
    actual fun resolveDynamicSecondaryColor(): Color {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            colorResource(android.R.color.system_accent2_200)
        } else {
            CloudStreamPrimaryColor.NORMAL.color
        }
    }
}