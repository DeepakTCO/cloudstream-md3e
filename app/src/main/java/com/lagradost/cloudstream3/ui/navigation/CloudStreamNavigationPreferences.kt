package com.lagradost.cloudstream3.ui.navigation

import android.content.Context
import androidx.preference.PreferenceManager

/**
 * User-selectable navigation presentation. CloudStream continues to own destinations, menu items,
 * selection, focus behaviour and back-stack handling; this class resolves only visual preferences.
 */
data class CloudStreamNavigationPreferences(
    val placement: Int,
    val appearance: Int,
    val labels: Int,
    val showIcons: Boolean,
    val containerShape: Int,
    val indicatorShape: Int,
    val spacing: Int,
    val floatingMargin: Int,
    val elevation: Int,
    val contentPadding: Int,
) {
    companion object {
        fun read(context: Context): CloudStreamNavigationPreferences {
            val preferences = PreferenceManager.getDefaultSharedPreferences(context)
            return CloudStreamNavigationPreferences(
                placement = preferences.getInt("cs_nav_placement", 1).coerceIn(0, 1),
                appearance = preferences.getInt("cs_nav_appearance", 0).coerceIn(0, 2),
                labels = preferences.getInt("cs_nav_labels", 3).coerceIn(0, 3),
                showIcons = preferences.getBoolean("cs_nav_show_icons", true),
                containerShape = preferences.getInt("cs_nav_container_shape", 0).coerceIn(0, 3),
                indicatorShape = preferences.getInt("cs_nav_indicator_shape", 0).coerceIn(0, 3),
                spacing = preferences.getInt("cs_nav_spacing", 4).coerceIn(0, 16),
                floatingMargin = preferences.getInt("cs_nav_floating_margin", 12).coerceIn(0, 32),
                elevation = preferences.getInt("cs_nav_elevation", 6).coerceIn(0, 16),
                contentPadding = preferences.getInt("cs_nav_content_padding", 8).coerceIn(0, 24),
            )
        }
    }
}
