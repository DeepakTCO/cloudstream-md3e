package com.lagradost.cloudstream3.ui.navigation

import androidx.activity.compose.LocalActivity
import android.os.Build
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.navigation.CloudStreamNavigationPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.valhalla.asgard.navigation.AsgardNavItem
import com.valhalla.asgard.navigation.AsgardNavigationAppearance
import com.valhalla.asgard.navigation.AsgardNavigationBar
import com.valhalla.asgard.navigation.AsgardNavigationConfiguration
import com.valhalla.asgard.navigation.AsgardNavigationInsets
import com.valhalla.asgard.navigation.AsgardNavigationLabels
import com.valhalla.asgard.navigation.AsgardNavigationPlacement

/**
 * Phone navigation rendered by Asgard, the same navigation component family used by Thor.
 *
 * The Activity retains CloudStream's navigation graph and hidden menu view as a compatibility
 * bridge for deep links, destination IDs, tab selection and existing long-press actions.
 */
@Composable
fun MaterialStreamNavigationOverlay(
    visible: Boolean,
    selectedDestination: Int,
    preferences: CloudStreamNavigationPreferences,
    onDestinationSelected: (Int) -> Unit,
    onDestinationLongPress: (Int) -> Boolean,
    onHeightChanged: (Int) -> Unit,
) {
    if (!visible) return

    val destinationIds = listOf(
        R.id.navigation_home,
        R.id.navigation_search,
        R.id.navigation_library,
        R.id.navigation_settings,
    )

    val homeLabel = stringResource(R.string.title_home)
    val searchLabel = stringResource(R.string.title_search)
    val libraryLabel = stringResource(R.string.library)
    val settingsLabel = stringResource(R.string.title_settings)

    val items = listOf(
        AsgardNavItem(
            icon = ImageVector.vectorResource(R.drawable.home_icon_outline_24),
            selectedIcon = ImageVector.vectorResource(R.drawable.home_icon_filled_24),
            label = homeLabel,
            contentDescription = homeLabel,
        ),
        AsgardNavItem(
            icon = ImageVector.vectorResource(R.drawable.search_icon),
            selectedIcon = ImageVector.vectorResource(R.drawable.search_icon),
            label = searchLabel,
            contentDescription = searchLabel,
        ),
        AsgardNavItem(
            icon = ImageVector.vectorResource(R.drawable.library_icon),
            selectedIcon = ImageVector.vectorResource(R.drawable.library_icon_filled),
            label = libraryLabel,
            contentDescription = libraryLabel,
        ),
        AsgardNavItem(
            icon = ImageVector.vectorResource(R.drawable.settings_icon_outline),
            selectedIcon = ImageVector.vectorResource(R.drawable.settings_icon_filled),
            label = settingsLabel,
            contentDescription = settingsLabel,
        ),
    )

    val selectedIndex = destinationIds.indexOf(selectedDestination).coerceAtLeast(0)
    val floating = preferences.placement == 1
    val configuration = navigationConfiguration(preferences, floating)

    Box(modifier = Modifier.fillMaxSize()) {
        if (floating) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .onSizeChanged { onHeightChanged(it.height) }
                    .navigationBarsPadding(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                NavigationItems(
                    items = items,
                    destinationIds = destinationIds,
                    selectedIndex = selectedIndex,
                    configuration = configuration,
                    onDestinationSelected = onDestinationSelected,
                    onDestinationLongPress = onDestinationLongPress,
                )
            }
        } else {
            DockedNavigationBar(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
                onHeightChanged = onHeightChanged,
            ) {
                NavigationItems(
                    items = items,
                    destinationIds = destinationIds,
                    selectedIndex = selectedIndex,
                    configuration = configuration,
                    onDestinationSelected = onDestinationSelected,
                    onDestinationLongPress = onDestinationLongPress,
                )
            }
        }
    }
}

@Composable
private fun NavigationItems(
    items: List<AsgardNavItem>,
    destinationIds: List<Int>,
    selectedIndex: Int,
    configuration: AsgardNavigationConfiguration,
    onDestinationSelected: (Int) -> Unit,
    onDestinationLongPress: (Int) -> Boolean,
) {
    // Set while a long press is running, so the tap that comes with releasing it is ignored.
    val suppressTap = remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationLongPress(destinationIds, suppressTap, scope, onDestinationLongPress),
    ) {
        AsgardNavigationBar(
            items = items,
            selectedIndex = selectedIndex,
            onSelect = { index ->
                if (!suppressTap.value) {
                    destinationIds.getOrNull(index)?.let(onDestinationSelected)
                }
            },
            configuration = configuration,
        )
    }
}

private const val NAVIGATION_TAP_GUARD_MS = 300L

private fun Modifier.navigationLongPress(
    destinationIds: List<Int>,
    suppressTap: MutableState<Boolean>,
    scope: CoroutineScope,
    onDestinationLongPress: (Int) -> Boolean,
): Modifier = pointerInput(destinationIds, onDestinationLongPress) {
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        val longPress = awaitLongPressOrCancellation(down.id)
        if (longPress != null) {
            val index = ((down.position.x / size.width.coerceAtLeast(1)) * destinationIds.size)
                .toInt()
                .coerceIn(destinationIds.indices)
            longPress.consume()
            suppressTap.value = true
            onDestinationLongPress(destinationIds[index])
            // Wait for the finger to lift, then keep the tap guard a moment so the release is ignored.
            waitForUpOrCancellation()
            // Launched outside the restricted gesture scope, so it can delay.
            scope.launch {
                delay(NAVIGATION_TAP_GUARD_MS)
                suppressTap.value = false
            }
        }
    }
}

@Composable
private fun navigationConfiguration(
    preferences: CloudStreamNavigationPreferences,
    floating: Boolean,
): AsgardNavigationConfiguration {
    val labels = if (!preferences.showIcons) {
        AsgardNavigationLabels.Always
    } else {
        when (preferences.labels) {
            0 -> AsgardNavigationLabels.SelectedCaptionWhenNeeded
            1 -> AsgardNavigationLabels.Selected
            2 -> AsgardNavigationLabels.Always
            else -> AsgardNavigationLabels.Hidden
        }
    }

    return AsgardNavigationConfiguration(
        placement = if (floating) {
            AsgardNavigationPlacement.Floating
        } else {
            AsgardNavigationPlacement.Docked
        },
        appearance = when (preferences.appearance) {
            1 -> AsgardNavigationAppearance.Segmented
            2 -> AsgardNavigationAppearance.Standard
            else -> AsgardNavigationAppearance.Expanding
        },
        labels = labels,
        showIcons = preferences.showIcons,
        containerShape = navigationShape(preferences.containerShape),
        indicatorShape = navigationShape(preferences.indicatorShape),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(preferences.contentPadding.dp),
        floatingMargin = preferences.floatingMargin.dp,
        spacing = preferences.spacing.dp,
        elevation = preferences.elevation.dp,
        insets = if (floating) {
            AsgardNavigationInsets.None
        } else {
            AsgardNavigationInsets.NavigationBars
        },
    )
}

@Composable
private fun navigationShape(shape: Int): Shape? = when (shape) {
    1 -> RoundedCornerShape(50)
    2 -> MaterialTheme.shapes.small
    3 -> RectangleShape
    else -> null
}

/** Extends the docked surface behind system navigation without double-padding the bar content. */
@Composable
private fun DockedNavigationBar(
    modifier: Modifier = Modifier,
    onHeightChanged: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val window = LocalActivity.current?.window
    val systemBar = remember(window) { window?.let(::DockedNavigationSystemBar) }
    DisposableEffect(systemBar) {
        onDispose { systemBar?.restore() }
    }
    SideEffect { systemBar?.apply() }

    Box(modifier = modifier.onSizeChanged { onHeightChanged(it.height) }) {
        androidx.compose.foundation.layout.Spacer(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        )
        content()
    }
}

@Suppress("DEPRECATION")
private class DockedNavigationSystemBar(private val window: Window) {
    private var previousColor: Int? = null
    private var previousContrast: Boolean? = null

    fun apply() {
        val color = window.navigationBarColor
        if (previousColor == null || color != android.graphics.Color.TRANSPARENT) {
            previousColor = color
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contrast = window.isNavigationBarContrastEnforced
            if (previousContrast == null || contrast) previousContrast = contrast
            window.isNavigationBarContrastEnforced = false
        }
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
    }

    fun restore() {
        previousColor?.let { window.navigationBarColor = it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            previousContrast?.let { window.isNavigationBarContrastEnforced = it }
        }
    }
}
