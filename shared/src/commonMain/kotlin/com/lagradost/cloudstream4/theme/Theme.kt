package com.lagradost.cloudstream4.theme

import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class CloudStreamThemeMode {
    /** "Black" standard dark, #111111 backgrounds */
    Dark,

    /** "Amoled" / "AmoledLight" pure black (#000000) */
    Amoled,

    /** "AmoledLight" pure black (#000000) */
    AmoledLight,

    /** "Light" white/gray backgrounds, dark text */
    Light,

    /** "Dracula" */
    Dracula,

    /** "Lavender" */
    Lavender,

    /** "SilentBlue" */
    SilentBlue,

    /** "System" resolved on each platform via [isSystemInDarkTheme] */
    FollowSystem,

    /**
     * Uses platform dynamic color system, Material You on Android 12+,
     * falls back to [Dark] on unsupported platforms.
     */
    Dynamic,
}

@Composable
fun modeToTheme(
    mode: CloudStreamThemeMode,
    dynamicColors: Boolean,
    amoledDark: Boolean,
): CloudStreamColorScheme {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (mode) {
        CloudStreamThemeMode.Light, CloudStreamThemeMode.Lavender -> false
        CloudStreamThemeMode.Dark,
        CloudStreamThemeMode.Amoled,
        CloudStreamThemeMode.AmoledLight,
        CloudStreamThemeMode.Dracula,
        CloudStreamThemeMode.SilentBlue -> true
        CloudStreamThemeMode.FollowSystem,
        CloudStreamThemeMode.Dynamic -> systemDark
    }
    val dynamicScheme = if (dynamicColors) DeviceTheme.resolveDynamicTheme(useDark) else null
    val base = when {
        dynamicScheme != null -> dynamicScheme
        useDark -> darkScheme()
        else -> lightScheme()
    }
    return remember(mode, dynamicColors, amoledDark, systemDark, base) {
        if (useDark && amoledDark) {
            base.copy(
                background = Color.Black,
                surfaceVariant = Color.Black,
                surface = Color(0xFF101010),
                surfaceContainer = Color(0xFF191919),
            )
        } else {
            base
        }
    }
}

private fun CloudStreamColorScheme.toMaterial3ColorScheme() = if (isLight) {
    lightColorScheme(
        primary = primary,
        background = background,
        surface = surface,
        surfaceVariant = surfaceVariant,
        surfaceContainer = surfaceContainer,
        onBackground = onBackground,
        onSurface = onBackground,
        onSurfaceVariant = onSurfaceVariant,
        onPrimary = onPrimary,
    )
} else {
    // Every container role must be set, otherwise Material's baseline purple-grey leaks through
    // and cards become the same colour as the page.
    fun tone(amount: Float) = lerp(background, onBackground, amount)
    val accentContainer = lerp(background, primary, 0.28f)
    darkColorScheme(
        primary = primary,
        background = background,
        surface = surface,
        surfaceVariant = surfaceVariant,
        surfaceContainer = surfaceContainer,
        onBackground = onBackground,
        onSurface = onBackground,
        onSurfaceVariant = onSurfaceVariant,
        onPrimary = onPrimary,
        surfaceContainerLowest = background,
        surfaceContainerLow = tone(0.06f),
        surfaceContainerHigh = tone(0.11f),
        surfaceContainerHighest = tone(0.15f),
        primaryContainer = accentContainer,
        onPrimaryContainer = onBackground,
        secondaryContainer = accentContainer,
        onSecondaryContainer = onBackground,
        outline = tone(0.45f),
        outlineVariant = tone(0.22f),
    )
}

internal val LocalSharedInfiniteTransition = staticCompositionLocalOf<InfiniteTransition> { throw NotImplementedError() }

/**
 * Global synchronized animation, so many items in e.g. a LazyList can animate at the same time,
 * even if they appeared at different times
 * */
@Composable
@ReadOnlyComposable
fun MaterialTheme.infiniteSharedTransition() = LocalSharedInfiniteTransition.current

@Composable
fun CloudStreamPreviewTheme(content: @Composable () -> Unit) {
    CloudStreamTheme(content = content)
}

@Composable
fun CloudStreamTheme(
    mode: CloudStreamThemeMode = CloudStreamThemeMode.FollowSystem,
    dynamicColors: Boolean = false,
    amoledDark: Boolean = false,
    content: @Composable () -> Unit,
) {
    val csColors = modeToTheme(mode, dynamicColors, amoledDark)
    val globalTransition = rememberInfiniteTransition(label = "GlobalSharedTransition")
    // We do not provide csColors as a global, because people should use MaterialTheme directly instead
    CompositionLocalProvider(LocalSharedInfiniteTransition provides globalTransition) {
        MaterialTheme(
            colorScheme = csColors.toMaterial3ColorScheme(),
            content = content,
            typography = AppFont.typography
        )
    }
}