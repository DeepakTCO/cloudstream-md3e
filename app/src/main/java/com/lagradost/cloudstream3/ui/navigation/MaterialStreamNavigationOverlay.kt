package com.lagradost.cloudstream3.ui.navigation

import androidx.activity.compose.LocalActivity
import android.os.Build
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.ui.navigation.CloudStreamNavigationPreferences
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.rememberAppHaptics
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

    val destinationIds = remember {
        listOf(
            R.id.navigation_home,
            R.id.navigation_search,
            R.id.navigation_library,
            R.id.navigation_settings,
        )
    }

    val homeLabel = stringResource(R.string.title_home)
    val searchLabel = stringResource(R.string.title_search)
    val libraryLabel = stringResource(R.string.library)
    val settingsLabel = stringResource(R.string.title_settings)

    val homeOutline = ImageVector.vectorResource(R.drawable.home_icon_outline_24)
    val homeFilled = ImageVector.vectorResource(R.drawable.home_icon_filled_24)
    val searchIcon = ImageVector.vectorResource(R.drawable.search_icon)
    val libraryOutline = ImageVector.vectorResource(R.drawable.library_icon)
    val libraryFilled = ImageVector.vectorResource(R.drawable.library_icon_filled)
    val settingsOutline = ImageVector.vectorResource(R.drawable.settings_icon_outline)
    val settingsFilled = ImageVector.vectorResource(R.drawable.settings_icon_filled)

    val items = remember(homeLabel, searchLabel, libraryLabel, settingsLabel) {
        listOf(
            AsgardNavItem(
                icon = homeOutline,
                selectedIcon = homeFilled,
                label = homeLabel,
                contentDescription = homeLabel,
            ),
            AsgardNavItem(
                icon = searchIcon,
                selectedIcon = searchIcon,
                label = searchLabel,
                contentDescription = searchLabel,
            ),
            AsgardNavItem(
                icon = libraryOutline,
                selectedIcon = libraryFilled,
                label = libraryLabel,
                contentDescription = libraryLabel,
            ),
            AsgardNavItem(
                icon = settingsOutline,
                selectedIcon = settingsFilled,
                label = settingsLabel,
                contentDescription = settingsLabel,
            ),
        )
    }

    val selectedIndex = destinationIds.indexOf(selectedDestination).coerceAtLeast(0)
    val floating = preferences.placement == 1
    val shape = navigationShape(preferences.containerShape)
    val indicatorShape = navigationShape(preferences.indicatorShape)
    val configuration = remember(preferences, floating, shape, indicatorShape) {
        buildNavigationConfiguration(preferences, floating, shape, indicatorShape)
    }
    // The bar widens the selected item when it shows only that item's label (settings 0 and 1).
    val expandsSelected = preferences.showIcons && preferences.labels in 0..1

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
                    expandsSelected = expandsSelected,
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
                    expandsSelected = expandsSelected,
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
    expandsSelected: Boolean,
    onDestinationSelected: (Int) -> Unit,
    onDestinationLongPress: (Int) -> Boolean,
) {
    val haptics = rememberAppHaptics()
    val selectedWeight = if (expandsSelected) SELECTED_ITEM_WEIGHT else 1f
    val dockBounce = remember { androidx.compose.animation.core.Animatable(1f) }
    var lastSelectedIndex by remember { mutableStateOf(selectedIndex) }
    LaunchedEffect(selectedIndex) {
        if (selectedIndex == lastSelectedIndex) return@LaunchedEffect
        lastSelectedIndex = selectedIndex
        dockBounce.animateTo(
            targetValue = 0.985f,
            animationSpec = androidx.compose.animation.core.tween(durationMillis = 65),
        )
        dockBounce.animateTo(
            targetValue = 1f,
            animationSpec = androidx.compose.animation.core.spring(
                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
            ),
        )
    }
    val longPressWithHaptic = remember(onDestinationLongPress, haptics) {
        { id: Int ->
            haptics.perform(HapticEvent.LONG_PRESS)
            onDestinationLongPress(id)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = dockBounce.value
                scaleY = dockBounce.value
            }
            .navigationLongPress(destinationIds, selectedIndex, selectedWeight, longPressWithHaptic),
    ) {
        AsgardNavigationBar(
            items = items,
            selectedIndex = selectedIndex,
            onSelect = { index ->
                haptics.perform(HapticEvent.SEGMENT_TICK)
                destinationIds.getOrNull(index)?.let(onDestinationSelected)
            },
            configuration = configuration,
        )
    }
}

private const val SELECTED_ITEM_WEIGHT = 2.1f
private val NAVIGATION_BAR_SIDE_INSET = 11.dp

private fun Modifier.navigationLongPress(
    destinationIds: List<Int>,
    selectedIndex: Int,
    selectedWeight: Float,
    onDestinationLongPress: (Int) -> Boolean,
): Modifier = pointerInput(destinationIds, selectedIndex, selectedWeight, onDestinationLongPress) {
    awaitEachGesture {
        // Initial pass: see the events before the bar's own items do.
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
            while (true) {
                val change = awaitPointerEvent(PointerEventPass.Initial)
                    .changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
            }
            true
        }
        if (endedEarly == null) {
            val index = itemIndexAt(
                x = down.position.x - NAVIGATION_BAR_SIDE_INSET.toPx(),
                width = size.width - 2 * NAVIGATION_BAR_SIDE_INSET.toPx(),
                count = destinationIds.size,
                selectedIndex = selectedIndex,
                selectedWeight = selectedWeight,
            )
            destinationIds.getOrNull(index)?.let { onDestinationLongPress(it) }
            // Swallow the rest of the touch so lifting the finger is not also a tap.
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

private fun itemIndexAt(
    x: Float,
    width: Float,
    count: Int,
    selectedIndex: Int,
    selectedWeight: Float,
): Int {
    if (count <= 0 || width <= 0f) return -1
    val unit = width / (count - 1 + selectedWeight)
    var end = 0f
    for (index in 0 until count) {
        end += if (index == selectedIndex) unit * selectedWeight else unit
        if (x < end) return index
    }
    return count - 1
}

private fun buildNavigationConfiguration(
    preferences: CloudStreamNavigationPreferences,
    floating: Boolean,
    containerShape: Shape?,
    indicatorShape: Shape?,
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
        containerShape = containerShape,
        indicatorShape = indicatorShape,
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
