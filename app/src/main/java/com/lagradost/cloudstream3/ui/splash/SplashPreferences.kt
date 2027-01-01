package com.lagradost.cloudstream3.ui.splash

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.R

/**
 * Instant synchronous preference reader & Material You palette resolver for the animated splash.
 *
 * Supports:
 * - Theme mode: Follow app theme (default), Dark only, or Light only.
 * - Material You toggle (splash only): ON uses device wallpaper accent/surface on Android 12+;
 *   OFF uses the default cloud icon blue (#5A9BF8).
 */
object SplashPreferences {
    const val KEY_THEME_MODE = "splash_theme_mode"
    const val KEY_MATERIAL_YOU = "splash_material_you"

    const val MODE_FOLLOW = "follow"
    const val MODE_DARK = "dark"
    const val MODE_LIGHT = "light"

    private const val DEFAULT_CLOUD_BLUE = 0xFF5A9BF8.toInt()
    private const val DEFAULT_DARK_BG = 0xFF0E141B.toInt()
    private const val DEFAULT_DARK_TEXT = 0xFFE3E9F2.toInt()
    private const val DEFAULT_LIGHT_BG = 0xFFF4F8FD.toInt()
    private const val DEFAULT_LIGHT_TEXT = 0xFF141B23.toInt()

    /** In-memory cold-launch guard so rotation, recreate, or deep links never replay the splash. */
    @Volatile
    var hasPlayedColdSplash: Boolean = false

    data class SplashPalette(
        val backgroundInt: Int,
        val primaryInt: Int,
        val textInt: Int,
        val isDark: Boolean,
    ) {
        val background: Color get() = Color(backgroundInt)
        val primary: Color get() = Color(primaryInt)
        val text: Color get() = Color(textInt)
    }

    fun getThemeMode(context: Context): String {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_THEME_MODE, MODE_FOLLOW)
            ?.takeIf { it == MODE_FOLLOW || it == MODE_DARK || it == MODE_LIGHT }
            ?: MODE_FOLLOW
    }

    fun isMaterialYouEnabled(context: Context): Boolean {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(KEY_MATERIAL_YOU, true)
    }

    fun resolveUseDark(context: Context): Boolean {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return when (getThemeMode(context)) {
            MODE_DARK -> true
            MODE_LIGHT -> false
            else -> {
                val appTheme = prefs.getString(context.getString(R.string.app_theme_key), "System")
                val systemDark =
                    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                        Configuration.UI_MODE_NIGHT_YES
                when (appTheme) {
                    "Dark" -> true
                    "Light" -> false
                    else -> systemDark
                }
            }
        }
    }

    fun resolvePalette(context: Context): SplashPalette {
        val useDark = resolveUseDark(context)
        val useDynamic = isMaterialYouEnabled(context) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        return if (useDynamic) {
            if (useDark) {
                SplashPalette(
                    backgroundInt = ContextCompat.getColor(context, android.R.color.system_neutral1_900),
                    primaryInt = ContextCompat.getColor(context, android.R.color.system_accent1_200),
                    textInt = ContextCompat.getColor(context, android.R.color.system_neutral1_100),
                    isDark = true,
                )
            } else {
                SplashPalette(
                    backgroundInt = ContextCompat.getColor(context, android.R.color.system_neutral1_10),
                    primaryInt = ContextCompat.getColor(context, android.R.color.system_accent1_600),
                    textInt = ContextCompat.getColor(context, android.R.color.system_neutral1_900),
                    isDark = false,
                )
            }
        } else {
            if (useDark) {
                SplashPalette(
                    backgroundInt = DEFAULT_DARK_BG,
                    primaryInt = DEFAULT_CLOUD_BLUE,
                    textInt = DEFAULT_DARK_TEXT,
                    isDark = true,
                )
            } else {
                SplashPalette(
                    backgroundInt = DEFAULT_LIGHT_BG,
                    primaryInt = DEFAULT_CLOUD_BLUE,
                    textInt = DEFAULT_LIGHT_TEXT,
                    isDark = false,
                )
            }
        }
    }
}
