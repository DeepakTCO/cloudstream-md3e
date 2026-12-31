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
        val isAmoled = useDark && (amoledDark || mode == CloudStreamThemeMode.Amoled || mode == CloudStreamThemeMode.AmoledLight)
        if (isAmoled) {
            base.copy(
                background = Color.Black,
                surfaceVariant = Color(0xFF1C1C20),
                surface = Color(0xFF121215),
                surfaceContainer = Color(0xFF1E1E22),
            )
        } else {
            base
        }
    }
}

private fun CloudStreamColorScheme.toMaterial3ColorScheme() = if (isLight) {
    // Every container and accent role must be set so Material 3's baseline purple/lavender
    // never leaks onto cards, icon circles, search bars, or dialogs.
    fun tone(amount: Float) = lerp(background, onBackground, amount)
    val lowest = background
    val low = lerp(background, surfaceVariant, 0.36f)
    val mid = lerp(background, surfaceVariant, 0.58f)
    val high = surfaceVariant
    val highest = lerp(surfaceVariant, onBackground, 0.08f)
    val accentContainer = lerp(background, primary, 0.16f)
    val onAccentContainer = lerp(primary, onBackground, 0.62f)
    lightColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = accentContainer,
        onPrimaryContainer = onAccentContainer,
        inversePrimary = lerp(primary, background, 0.55f),
        secondary = lerp(primary, onBackground, 0.28f),
        onSecondary = onPrimary,
        secondaryContainer = lerp(background, primary, 0.14f),
        onSecondaryContainer = onAccentContainer,
        tertiary = primary,
        onTertiary = onPrimary,
        tertiaryContainer = accentContainer,
        onTertiaryContainer = onAccentContainer,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onBackground,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary,
        inverseSurface = onBackground,
        inverseOnSurface = background,
        surfaceContainerLowest = lowest,
        surfaceContainerLow = low,
        surfaceContainer = mid,
        surfaceContainerHigh = high,
        surfaceContainerHighest = highest,
        outline = tone(0.42f),
        outlineVariant = tone(0.18f),
    )
} else {
    // Every container role must be set, otherwise Material's baseline purple-grey leaks through
    // and cards become the same colour as the page.
    fun tone(amount: Float) = lerp(background, onBackground, amount)
    val isPureBlack = background == Color.Black
    val low = if (isPureBlack) Color(0xFF18181C) else tone(0.08f)
    val mid = if (isPureBlack) Color(0xFF1E1E22) else lerp(background, surfaceVariant, 0.58f)
    val high = if (isPureBlack) Color(0xFF25252A) else surfaceVariant
    val highest = if (isPureBlack) Color(0xFF2E2E34) else tone(0.18f)
    val accentContainer = lerp(background, primary, 0.28f)
    darkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = accentContainer,
        onPrimaryContainer = onBackground,
        secondary = lerp(primary, onBackground, 0.25f),
        onSecondary = onPrimary,
        secondaryContainer = accentContainer,
        onSecondaryContainer = onBackground,
        tertiary = primary,
        onTertiary = onPrimary,
        tertiaryContainer = accentContainer,
        onTertiaryContainer = onBackground,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onBackground,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceTint = primary,
        surfaceContainerLowest = background,
        surfaceContainerLow = low,
        surfaceContainer = mid,
        surfaceContainerHigh = high,
        surfaceContainerHighest = highest,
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