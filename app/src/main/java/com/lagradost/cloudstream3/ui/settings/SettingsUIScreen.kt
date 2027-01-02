package com.lagradost.cloudstream3.ui.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.integerArrayResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.mvvm.safe
import com.lagradost.cloudstream3.ui.clear
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.home.HorizontalCarouselPrefs
import com.lagradost.cloudstream3.ui.home.ParentItemAdapter
import com.lagradost.cloudstream3.ui.search.SearchAdapter
import com.lagradost.cloudstream3.ui.settings.Globals.updateTv
import com.lagradost.cloudstream3.ui.splash.SplashPreferences
import com.lagradost.cloudstream3.utils.UIHelper.toPx
import com.lagradost.cloudstream4.compose.TV
import com.lagradost.cloudstream4.compose.isLayout
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.theme.CloudStreamPrimaryColor
import com.lagradost.cloudstream4.theme.modeToTheme
import com.lagradost.cloudstream4.theme.perfToColor
import com.lagradost.cloudstream4.theme.perfToMode
import com.mihon.common.preference.AndroidPreferenceStore
import com.mihon.presentation.settings.Preference
import com.mihon.presentation.settings.SearchableSettings
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentMap

object SettingsUIScreen : SearchableSettings {
    @Composable
    override fun getTitleRes(): String = stringResource(R.string.category_ui)

    fun SearchQuality.toStringRes() = when (this) {
        SearchQuality.BlueRay -> R.string.quality_blueray
        SearchQuality.Cam -> R.string.quality_cam
        SearchQuality.CamRip -> R.string.quality_cam_rip
        SearchQuality.DVD -> R.string.quality_dvd
        SearchQuality.HD -> R.string.quality_hd
        SearchQuality.HQ -> R.string.quality_hq
        SearchQuality.HdCam -> R.string.quality_cam_hd
        SearchQuality.Telecine -> R.string.quality_tc
        SearchQuality.Telesync -> R.string.quality_ts
        SearchQuality.WorkPrint -> R.string.quality_workprint
        SearchQuality.SD -> R.string.quality_sd
        SearchQuality.FourK -> R.string.quality_4k
        SearchQuality.UHD -> R.string.quality_uhd
        SearchQuality.SDR -> R.string.quality_sdr
        SearchQuality.HDR -> R.string.quality_hdr
        SearchQuality.WebRip -> R.string.quality_webrip
    }

    @Composable
    override fun getPreferences(): List<Preference> {
        val settings = rememberAppSettings()
        val androidStore = AndroidPreferenceStore(LocalContext.current)
        val splashThemeMode = androidStore.getString(
            SplashPreferences.KEY_THEME_MODE,
            SplashPreferences.MODE_FOLLOW,
        )
        val splashMaterialYou = androidStore.getBoolean(
            SplashPreferences.KEY_MATERIAL_YOU,
            true,
        )
        val carouselHeroBanner = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_HERO_BANNER,
            true,
        )
        val carouselContinueWatching = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_HOME_CONTINUE_WATCHING,
            true,
        )
        val carouselHomeBookmarks = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_HOME_BOOKMARKS,
            true,
        )
        val carouselHomeRows = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_HOME_ROWS,
            true,
        )
        val carouselMultiSourceSearch = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_MULTI_SOURCE_SEARCH,
            true,
        )
        val carouselResultCast = androidStore.getBoolean(
            HorizontalCarouselPrefs.KEY_RESULT_CAST,
            true,
        )

        return persistentListOf(
            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_looks),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.theme,
                        icon = painterResource(R.drawable.palette_24px),
                        title = stringResource(R.string.app_theme_settings),
                        entries = mapOf(
                            "System" to "Follow system",
                            "Light" to "Light",
                            "Dark" to "Dark",
                        ).toPersistentMap(),
                        onValueChanged = { newValue ->
                            settings.ui.theme.set(newValue)
                            safe { activity?.recreate() }
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.dynamicColors,
                        icon = painterResource(R.drawable.colors_24px),
                        title = "Dynamic colour",
                        subtitle = "Use colours from your system wallpaper",
                        onValueChanged = { newValue ->
                            settings.ui.dynamicColors.set(newValue)
                            safe { activity?.recreate() }
                            return@SwitchPreference false
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.amoledDark,
                        icon = painterResource(R.drawable.palette_24px),
                        title = "AMOLED dark",
                        subtitle = "Use black backgrounds when the system is in dark mode",
                        onValueChanged = { newValue ->
                            settings.ui.amoledDark.set(newValue)
                            safe { activity?.recreate() }
                            return@SwitchPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.layout,
                        icon = painterResource(R.drawable.responsive_layout_24px),
                        title = stringResource(R.string.app_layout),
                        entries = integerArrayResource(R.array.app_layout_values).zip(
                            stringArrayResource(R.array.app_layout)
                        ).toMap().toPersistentMap(),
                        onValueChanged = { newValue ->
                            settings.ui.layout.set(newValue) // We need to set before we recreate
                            safe {
                                activity?.updateTv()
                                activity?.recreate()
                            }
                            return@ListPreference false
                        }),
                )
            ),

            Preference.PreferenceGroup(
                title = "Splash screen",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = splashThemeMode,
                        icon = painterResource(R.drawable.palette_24px),
                        title = "Splash theme",
                        entries = mapOf(
                            SplashPreferences.MODE_FOLLOW to "Follow app theme",
                            SplashPreferences.MODE_DARK to "Dark only",
                            SplashPreferences.MODE_LIGHT to "Light only",
                        ).toPersistentMap(),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = splashMaterialYou,
                        icon = painterResource(R.drawable.colors_24px),
                        title = "Material You splash",
                        subtitle = "Use wallpaper colours for the splash screen (off uses default icon blue)",
                    ),
                )
            ),

            Preference.PreferenceGroup(
                title = "Horizontal carousel",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselHeroBanner,
                        icon = painterResource(R.drawable.baseline_theaters_24),
                        title = "Hero banner",
                        subtitle = "Contract and fade the hero banner smoothly while swiping",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselContinueWatching,
                        icon = painterResource(R.drawable.ic_baseline_play_arrow_24),
                        title = "Continue watching",
                        subtitle = "Contract trailing cards into rounded pills with fading titles",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselHomeBookmarks,
                        icon = painterResource(R.drawable.ic_baseline_bookmark_24),
                        title = "Home bookmarks",
                        subtitle = "Apply carousel animation to the bookmarked row on Home",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselHomeRows,
                        icon = painterResource(R.drawable.ic_outline_home_24),
                        title = "Home content rows",
                        subtitle = "Apply carousel animation to movie, series, and anime rows",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselMultiSourceSearch,
                        icon = painterResource(R.drawable.search_icon),
                        title = "Multi-source search",
                        subtitle = "Apply carousel animation to multi-source search rows only",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = carouselResultCast,
                        icon = painterResource(R.drawable.face_24px),
                        title = "Cast & crew",
                        subtitle = "Apply carousel animation to the cast row on details pages",
                    ),
                )
            ),

            Preference.PreferenceGroup(
                title = stringResource(R.string.navigation_bar_customization),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationPlacement,
                        title = stringResource(R.string.navigation_placement),
                        subtitle = stringResource(R.string.navigation_placement_desc),
                        icon = painterResource(R.drawable.responsive_layout_24px),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_docked),
                            1 to stringResource(R.string.navigation_floating),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationPlacement.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationAppearance,
                        title = stringResource(R.string.navigation_appearance),
                        subtitle = stringResource(R.string.navigation_appearance_desc),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_expanding),
                            1 to stringResource(R.string.navigation_segmented),
                            2 to stringResource(R.string.navigation_standard),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationAppearance.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationLabels,
                        title = stringResource(R.string.navigation_labels),
                        subtitle = stringResource(R.string.navigation_labels_desc),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_automatic),
                            1 to stringResource(R.string.navigation_selected),
                            2 to stringResource(R.string.navigation_always),
                            3 to stringResource(R.string.navigation_hidden),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationLabels.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.navigationShowIcons,
                        title = stringResource(R.string.navigation_show_icons),
                        subtitle = stringResource(R.string.navigation_show_icons_desc),
                        icon = painterResource(R.drawable.ic_outline_settings_24),
                        onValueChanged = { newValue ->
                            settings.ui.navigationShowIcons.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@SwitchPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationContainerShape,
                        title = stringResource(R.string.navigation_container_shape),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_shape_default),
                            1 to stringResource(R.string.navigation_shape_round),
                            2 to stringResource(R.string.navigation_shape_soft),
                            3 to stringResource(R.string.navigation_shape_square),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationContainerShape.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationIndicatorShape,
                        title = stringResource(R.string.navigation_indicator_shape),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_shape_default),
                            1 to stringResource(R.string.navigation_shape_round),
                            2 to stringResource(R.string.navigation_shape_soft),
                            3 to stringResource(R.string.navigation_shape_square),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationIndicatorShape.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@ListPreference false
                        }
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.navigationSpacing,
                        title = stringResource(R.string.navigation_spacing),
                        subtitle = stringResource(R.string.navigation_spacing_desc),
                        valueRange = 0..16,
                        icon = painterResource(R.drawable.arrows_input_24px),
                        onValueChanged = { newValue ->
                            settings.ui.navigationSpacing.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@SliderPreference false
                        }
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.navigationContentPadding,
                        title = stringResource(R.string.navigation_content_padding),
                        subtitle = stringResource(R.string.navigation_content_padding_desc),
                        valueRange = 0..24,
                        icon = painterResource(R.drawable.arrows_input_24px),
                        onValueChanged = { newValue ->
                            settings.ui.navigationContentPadding.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@SliderPreference false
                        }
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.navigationFloatingMargin,
                        title = stringResource(R.string.navigation_floating_margin),
                        subtitle = stringResource(R.string.navigation_floating_margin_desc),
                        valueRange = 0..32,
                        icon = painterResource(R.drawable.arrows_input_24px),
                        onValueChanged = { newValue ->
                            settings.ui.navigationFloatingMargin.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@SliderPreference false
                        }
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.navigationElevation,
                        title = stringResource(R.string.navigation_elevation),
                        subtitle = stringResource(R.string.navigation_elevation_desc),
                        valueRange = 0..16,
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        onValueChanged = { newValue ->
                            settings.ui.navigationElevation.set(newValue)
                            (activity as? MainActivity)?.applyNavigationPreferences()
                            return@SliderPreference false
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.navigationAnimationIntensity,
                        title = stringResource(R.string.navigation_animation_intensity),
                        subtitle = stringResource(R.string.navigation_animation_intensity_desc),
                        icon = painterResource(R.drawable.ic_baseline_tune_24),
                        entries = mapOf(
                            0 to stringResource(R.string.navigation_animation_low),
                            1 to stringResource(R.string.navigation_animation_medium),
                            2 to stringResource(R.string.navigation_animation_high),
                        ),
                        onValueChanged = { newValue ->
                            settings.ui.navigationAnimationIntensity.set(newValue)
                            com.lagradost.cloudstream3.ui.navigation.NavigationMotion.invalidateCache()
                            return@ListPreference false
                        }
                    )
                )
            ),

            Preference.PreferenceGroup(
                title = stringResource(R.string.pref_category_ui_features),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.overscanDp,
                        title = stringResource(R.string.overscan_settings),
                        subtitle = stringResource(R.string.overscan_settings_des),
                        valueRange = 0..100,
                        icon = painterResource(R.drawable.arrows_input_24px),
                        enabled = isLayout(TV),
                        onValueChanged = { newValue ->
                            settings.ui.overscanDp.set(newValue)
                            val padding = newValue.toPx
                            (activity as? MainActivity)?.binding?.homeRoot?.setPadding(
                                padding, padding, padding, padding
                            )
                            return@SliderPreference false
                        }),

                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.advancedSearch,
                        title = stringResource(R.string.advanced_search),
                        subtitle = stringResource(R.string.advanced_search_des),
                        icon = painterResource(R.drawable.search_icon)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.searchSuggestions,
                        title = stringResource(R.string.search_suggestions),
                        subtitle = stringResource(R.string.search_suggestions_des),
                        icon = painterResource(R.drawable.tooltip_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.trailersEnabled,
                        title = stringResource(R.string.show_trailers_settings),
                        icon = painterResource(R.drawable.baseline_theaters_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.kitsuPostersEnabled,
                        title = stringResource(R.string.kitsu_settings),
                        icon = painterResource(R.drawable.kitsu_icon)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.castEnabled,
                        title = stringResource(R.string.show_cast_in_details),
                        icon = painterResource(R.drawable.face_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.fillersEnabled,
                        title = stringResource(R.string.show_fillers_settings),
                        icon = painterResource(R.drawable.skip_next_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.showMetadataOverlay,
                        title = stringResource(R.string.show_player_metadata_overlay),
                        icon = painterResource(R.drawable.metadata_overlay_icon)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.showClock,
                        title = stringResource(R.string.tv_layout_clock_settings),
                        subtitle = stringResource(R.string.tv_layout_clock_settings_des),
                        icon = painterResource(R.drawable.ic_baseline_clock_24),
                        enabled = isLayout(TV),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.randomButtonEnabled,
                        title = stringResource(R.string.random_button_settings),
                        subtitle = stringResource(R.string.random_button_settings_desc),
                        icon = painterResource(R.drawable.shuffle_24px)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.homeSourceFabEnabled,
                        title = "Home source button",
                        subtitle = "Show the floating source button on Home. When off, hold a hero banner to switch sources.",
                        icon = painterResource(R.drawable.ic_baseline_filter_list_24)
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.hapticFeedback,
                        title = "Haptic feedback",
                        subtitle = "Vibrate subtly on taps, switches, and navigation",
                        icon = painterResource(R.drawable.ic_baseline_touch_app_24),
                        onValueChanged = { newValue ->
                            com.lagradost.cloudstream4.haptics.AppHapticsState.enabled = newValue
                            return@SwitchPreference true
                        }
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = settings.ui.confirmExit,
                        title = stringResource(R.string.confirm_before_exiting_title),
                        subtitle = stringResource(R.string.confirm_before_exiting_desc),
                        icon = painterResource(R.drawable.ic_baseline_exit_24),
                        entries = integerArrayResource(R.array.confirm_exit_values).zip(
                            stringArrayResource(R.array.confirm_exit)
                        ).toMap()
                    ),
                )
            ),

            Preference.PreferenceGroup(
                title = stringResource(R.string.search_poster_img_des),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.MultiSelectListPreference(
                        preference = settings.ui.filterQuality,
                        title = stringResource(R.string.pref_filter_search_quality),
                        icon = painterResource(R.drawable.filter_alt_24px),
                        entries = SearchQuality.entries.associateWith { stringResource(it.toStringRes()) }),
                    Preference.PreferenceItem.MultiSelectListPreference(
                        title = stringResource(R.string.display_subbed_dubbed_settings),
                        icon = painterResource(R.drawable.audio_capture_24px),
                        preference = settings.provider.displayDubSub,
                        entries = mapOf(
                            DubStatus.None.name to stringResource(R.string.none),
                            DubStatus.Dubbed.name to stringResource(R.string.app_dubbed_text),
                            DubStatus.Subbed.name to stringResource(R.string.app_subbed_text),
                        )),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.bottomTitle,
                        title = stringResource(R.string.bottom_title_settings),
                        subtitle = stringResource(R.string.bottom_title_settings_des),
                        icon = painterResource(R.drawable.title_24px)
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        preference = settings.ui.posterSize,
                        title = stringResource(R.string.poster_size_settings),
                        subtitle = stringResource(R.string.poster_size_settings_des),
                        valueRange = 0..15,
                        icon = painterResource(R.drawable.baseline_grid_view_24),
                        onValueChanged = { newValue ->
                            HomeChildItemAdapter.sharedPool.clear()
                            ParentItemAdapter.sharedPool.clear()
                            SearchAdapter.sharedPool.clear()
                            activity?.let { HomeChildItemAdapter.updatePosterSize(it, newValue) }
                            settings.ui.posterSize.set(newValue)
                            return@SliderPreference false
                        }),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(R.string.poster_ui_settings),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowRating,
                        title = stringResource(R.string.show_rating),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowEpisode,
                        title = stringResource(R.string.show_episode_text),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowTitle,
                        title = stringResource(R.string.show_title),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowHd,
                        title = stringResource(R.string.show_hd),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowDub,
                        title = stringResource(R.string.show_dub),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = settings.ui.posterShowSub,
                        title = stringResource(R.string.show_sub),
                    ),
                )
            )
        )
    }
}