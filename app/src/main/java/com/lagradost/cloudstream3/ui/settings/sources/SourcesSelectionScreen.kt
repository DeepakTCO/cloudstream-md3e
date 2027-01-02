package com.lagradost.cloudstream3.ui.settings.sources

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream4.compose.Screen
import com.lagradost.cloudstream4.compose.focusOutline
import com.lagradost.cloudstream4.haptics.HapticEvent
import com.lagradost.cloudstream4.haptics.rememberAppHaptics
import com.mihon.material.AppBar
import com.mihon.material.Scaffold
import com.mihon.presentation.LocalBackPress
import com.mihon.presentation.settings.LocalBottomObstruction
import kotlin.coroutines.cancellation.CancellationException

object SourcesSelectionScreen : Screen {

    private data class ExtensionItem(
        val apiName: String,
        val isInstalled: Boolean,
        val isPinned: Boolean,
        val sources: List<SourceSelectionStore.SourceEntry>,
    )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val haptics = rememberAppHaptics()
        val handleBack = LocalBackPress.current
        val bottomObstruction = LocalBottomObstruction.current

        LaunchedEffect(context) {
            SourceSelectionStore.ensureLoaded(context)
            SourceHealthStore.ensureLoaded(context)
        }

        val config by SourceSelectionStore.configFlow.collectAsState()
        val healthVersion by SourceHealthStore.versionFlow.collectAsState()
        val smartMode = remember(config.smartMode) {
            SmartSourceMode.fromId(config.smartMode)
        }
        val bestQualityBehavior = remember(config.bestQualityBehavior) {
            BestQualityBehavior.fromId(config.bestQualityBehavior)
        }
        val strict4kPatientTimers = config.strict4kPatientTimers
        val patientBuffering = config.patientBuffering
        val allowCropped1080p = config.allowCropped1080p
        val balancedBehavior = BalancedBehavior.fromId(config.balancedBehavior)
        val audioLanguageMode = remember(config.audioLanguageMode) {
            AudioLanguageMode.fromId(config.audioLanguageMode)
        }
        val lastDecision by SourceHealthStore.lastDecisionFlow.collectAsState()
        val healthSummary = remember(healthVersion) {
            SourceHealthStore.getHealthSummary(context)
        }
        var selectedApiName by remember { mutableStateOf<String?>(null) }
        var showQualitySheet by remember { mutableStateOf(false) }
        var extensionQuery by remember { mutableStateOf("") }
        var sourceQuery by remember { mutableStateOf("") }

        val installedApiNames = remember(config) {
            APIHolder.apis.withLock {
                APIHolder.apis.map { it.name }.distinct()
            }
        }
        val installedSet = remember(installedApiNames) { installedApiNames.toSet() }

        val extensionItems = remember(installedApiNames, config.extensions, config.pinnedExtensions) {
            val allNames = (installedApiNames + config.extensions.keys)
                .filter { it.isNotBlank() }
                .distinct()
            val byLower = allNames.associateBy { it.lowercase() }
            val pinnedOrdered = mutableListOf<String>()
            val pinnedKeys = mutableSetOf<String>()
            for (pinned in config.pinnedExtensions) {
                val key = pinned.trim().lowercase()
                val match = byLower[key]
                if (match != null && pinnedKeys.add(key)) {
                    pinnedOrdered.add(match)
                }
            }
            val unpinnedSorted = allNames
                .filter { it.lowercase() !in pinnedKeys }
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
            (pinnedOrdered + unpinnedSorted).map { name ->
                ExtensionItem(
                    apiName = name,
                    isInstalled = name in installedSet,
                    isPinned = name.lowercase() in pinnedKeys,
                    sources = config.extensions[name]?.sources.orEmpty(),
                )
            }
        }

        BackHandler(enabled = selectedApiName != null) {
            sourceQuery = ""
            selectedApiName = null
        }

        val qualitySummary = remember(config.qualityOrder) {
            config.qualityOrder.joinToString(" → ") { SourceSelectionStore.formatQualityLabel(it) }
        }

        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = { scrollBehavior ->
                AppBar(
                    title = selectedApiName ?: stringResource(R.string.category_sources_selection),
                    navigateUp = {
                        haptics.perform(HapticEvent.PRESS)
                        if (selectedApiName != null) {
                            sourceQuery = ""
                            selectedApiName = null
                        } else {
                            handleBack?.invoke()
                        }
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    modifier = Modifier.padding(bottom = bottomObstruction + 8.dp),
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    elevation = FloatingActionButtonDefaults.elevation(
                        defaultElevation = 2.dp,
                        pressedElevation = 4.dp,
                    ),
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_hd_24),
                            contentDescription = stringResource(R.string.sources_selection_quality_button),
                        )
                    },
                    text = {
                        Text(
                            text = stringResource(R.string.sources_selection_quality_button),
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    onClick = {
                        haptics.perform(HapticEvent.PRESS)
                        showQualitySheet = true
                    },
                )
            },
            content = { contentPadding ->
                AnimatedContent(
                    targetState = selectedApiName,
                    transitionSpec = {
                        if (targetState != null) {
                            (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                                (slideOutHorizontally { -it / 4 } + fadeOut())
                        } else {
                            (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
                                (slideOutHorizontally { it / 4 } + fadeOut())
                        }
                    },
                    label = "sources_selection_nav",
                ) { activeApi ->
                    if (activeApi == null) {
                        ExtensionsListContent(
                            contentPadding = contentPadding,
                            bottomClearance = 16.dp,
                            qualitySummary = qualitySummary,
                            smartMode = smartMode,
                            onSmartModeChange = { newMode ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setSmartMode(context, newMode)
                            },
                            balancedBehavior = balancedBehavior,
                            onBalancedBehaviorChange = { SourceSelectionStore.setBalancedBehavior(context, it) },
                            bestQualityBehavior = bestQualityBehavior,
                            onBestQualityBehaviorChange = { newBehavior ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setBestQualityBehavior(context, newBehavior)
                            },
                            patientBuffering = patientBuffering,
                            onPatientBufferingChange = { enabled ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setPatientBuffering(context, enabled)
                            },
                            allowCropped1080p = allowCropped1080p,
                            onAllowCropped1080pChange = { enabled ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setAllowCropped1080p(context, enabled)
                            },
                            strict4kPatientTimers = strict4kPatientTimers,
                            onStrict4kPatientTimersChange = { enabled ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setStrict4kPatientTimersEnabled(context, enabled)
                            },
                            audioLanguageMode = audioLanguageMode,
                            onAudioLanguageModeChange = { newMode ->
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                SourceSelectionStore.setAudioLanguageMode(context, newMode)
                            },
                            lastDecision = lastDecision,
                            healthSummary = healthSummary,
                            onResetCooldowns = {
                                haptics.perform(HapticEvent.CONFIRM)
                                SourceHealthStore.resetAllCooldowns(context)
                                StreamProber.clearCache()
                            },
                            hasCineStream = extensionItems.any { it.apiName.contains("cinestream", ignoreCase = true) },
                            searchQuery = extensionQuery,
                            onSearchQueryChange = { extensionQuery = it },
                            extensions = extensionItems,
                            onOpenQuality = {
                                haptics.perform(HapticEvent.PRESS)
                                showQualitySheet = true
                            },
                            onTogglePin = { apiName, wasPinned ->
                                haptics.perform(
                                    if (wasPinned) HapticEvent.PRESS else HapticEvent.CONFIRM
                                )
                                SourceSelectionStore.togglePinnedExtension(context, apiName)
                            },
                            onCommitPinnedOrder = { orderedPinned ->
                                SourceSelectionStore.setPinnedExtensionsOrder(context, orderedPinned)
                            },
                            onSelectExtension = { apiName ->
                                haptics.perform(HapticEvent.PRESS)
                                sourceQuery = ""
                                selectedApiName = apiName
                            },
                        )
                    } else {
                        val extConfig = config.extensions[activeApi]
                        val extSources = extConfig?.sources.orEmpty()
                        val blockedSources = extConfig?.blockedSources.orEmpty()
                        ExtensionSourcesReorderContent(
                            contentPadding = contentPadding,
                            bottomClearance = 16.dp,
                            apiName = activeApi,
                            healthVersion = healthVersion,
                            searchQuery = sourceQuery,
                            onSearchQueryChange = { sourceQuery = it },
                            sources = extSources,
                            blockedSources = blockedSources,
                            onToggleBlock = { sourceName ->
                                val nowBlocked = SourceSelectionStore.toggleSourceBlocked(context, activeApi, sourceName)
                                haptics.perform(if (nowBlocked) HapticEvent.PRESS else HapticEvent.CONFIRM)
                            },
                            onMove = { from, to ->
                                SourceSelectionStore.moveExtensionSource(context, activeApi, from, to)
                            },
                            onCommitOrder = { orderedNames ->
                                SourceSelectionStore.setExtensionSourcesOrder(context, activeApi, orderedNames)
                            },
                        )
                    }
                }
            },
        )

        if (showQualitySheet) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { showQualitySheet = false },
                sheetState = sheetState,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                QualityPrioritySheetContent(
                    qualityOrder = config.qualityOrder,
                    onMove = { from, to ->
                        SourceSelectionStore.moveQuality(context, from, to)
                    },
                    onCommitOrder = { ordered ->
                        SourceSelectionStore.setQualityOrder(context, ordered)
                    },
                )
            }
        }
    }

    @Composable
    private fun SourcesSearchBar(
        query: String,
        onQueryChange: (String) -> Unit,
        placeholder: String,
        modifier: Modifier = Modifier,
    ) {
        val haptics = rememberAppHaptics()
        val focusManager = LocalFocusManager.current
        val textColor = MaterialTheme.colorScheme.onSurface

        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(52.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 16.dp, end = 6.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.search_icon),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = textColor,
                            fontSize = 16.sp,
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { focusManager.clearFocus() },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .clickable {
                                haptics.perform(HapticEvent.PRESS)
                                onQueryChange("")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.np_ic_close),
                            contentDescription = stringResource(R.string.cancel),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun ExtensionsListContent(
        contentPadding: PaddingValues,
        bottomClearance: androidx.compose.ui.unit.Dp,
        qualitySummary: String,
        smartMode: SmartSourceMode,
        onSmartModeChange: (SmartSourceMode) -> Unit,
        balancedBehavior: BalancedBehavior,
        onBalancedBehaviorChange: (BalancedBehavior) -> Unit,
        bestQualityBehavior: BestQualityBehavior,
        onBestQualityBehaviorChange: (BestQualityBehavior) -> Unit,
        patientBuffering: Boolean,
        onPatientBufferingChange: (Boolean) -> Unit,
        allowCropped1080p: Boolean,
        onAllowCropped1080pChange: (Boolean) -> Unit,
        strict4kPatientTimers: Boolean,
        onStrict4kPatientTimersChange: (Boolean) -> Unit,
        audioLanguageMode: AudioLanguageMode,
        onAudioLanguageModeChange: (AudioLanguageMode) -> Unit,
        lastDecision: SourceHealthStore.SelectionDecision?,
        healthSummary: SourceHealthStore.HealthSummary,
        onResetCooldowns: () -> Unit,
        hasCineStream: Boolean,
        searchQuery: String,
        onSearchQueryChange: (String) -> Unit,
        extensions: List<ExtensionItem>,
        onOpenQuality: () -> Unit,
        onTogglePin: (apiName: String, wasPinned: Boolean) -> Unit,
        onCommitPinnedOrder: (List<String>) -> Unit,
        onSelectExtension: (String) -> Unit,
    ) {
        val haptics = rememberAppHaptics()
        val density = LocalDensity.current
        val listState = rememberLazyListState()
        val currentExtensions by rememberUpdatedState(extensions)
        val currentOnCommitPinned by rememberUpdatedState(onCommitPinnedOrder)

        val trimmedQuery = searchQuery.trim()
        val isFiltering = trimmedQuery.isNotEmpty()

        val topClearPx = with(density) { contentPadding.calculateTopPadding().toPx() }
        val bottomClearPx = with(density) { contentPadding.calculateBottomPadding().toPx() }
        val currentTopClearPx by rememberUpdatedState(topClearPx)
        val currentBottomClearPx by rememberUpdatedState(bottomClearPx)
        val edgeZonePx = with(density) { 88.dp.toPx() }
        val minSpeedPx = with(density) { 4.dp.toPx() }
        val maxSpeedPx = with(density) { 18.dp.toPx() }
        val fallbackItemHeightPx = with(density) { 72.dp.toPx() }

        var localExtensions by remember { mutableStateOf(extensions) }
        var draggingKey by remember { mutableStateOf<String?>(null) }
        var desiredItemTop by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(extensions, draggingKey) {
            if (draggingKey == null) {
                localExtensions = extensions
            }
        }

        val filteredExtensions = remember(localExtensions, trimmedQuery) {
            if (trimmedQuery.isEmpty()) {
                localExtensions
            } else {
                localExtensions.mapNotNull { item ->
                    val apiScore = com.lagradost.cloudstream4.search.FuzzySearch.score(trimmedQuery, item.apiName)
                    val srcScore = item.sources.maxOfOrNull {
                        com.lagradost.cloudstream4.search.FuzzySearch.score(trimmedQuery, it.name)
                    } ?: 0
                    val best = maxOf(apiScore, srcScore)
                    if (best >= 55) best to item else null
                }.sortedByDescending { it.first }.map { it.second }
            }
        }

        val pinnedCount = remember(localExtensions) {
            localExtensions.count { it.isPinned }
        }

        fun trySwapDraggedExtension(key: String) {
            val visible = listState.layoutInfo.visibleItemsInfo
            val fullKey = "ext_$key"
            val currentVisiblePos = visible.indexOfFirst { it.key == fullKey }
            if (currentVisiblePos == -1) return
            val currentItem = visible[currentVisiblePos]
            val currentIdx = localExtensions.indexOfFirst { it.apiName.equals(key, ignoreCase = true) }
            if (currentIdx == -1 || !localExtensions[currentIdx].isPinned) return

            val itemCenter = desiredItemTop + currentItem.size * 0.5f
            val prevItem = visible.getOrNull(currentVisiblePos - 1)?.takeIf {
                (it.key as? String)?.startsWith("ext_") == true
            }
            val nextItem = visible.getOrNull(currentVisiblePos + 1)?.takeIf {
                (it.key as? String)?.startsWith("ext_") == true
            }

            val targetIdx = when {
                currentIdx > 0 &&
                    localExtensions.getOrNull(currentIdx - 1)?.isPinned == true &&
                    prevItem != null &&
                    itemCenter < prevItem.offset + prevItem.size * 0.5f -> currentIdx - 1
                currentIdx < localExtensions.lastIndex &&
                    localExtensions.getOrNull(currentIdx + 1)?.isPinned == true &&
                    nextItem != null &&
                    itemCenter > nextItem.offset + nextItem.size * 0.5f -> currentIdx + 1
                else -> return
            }

            val firstIdx = listState.firstVisibleItemIndex
            val firstOffset = listState.firstVisibleItemScrollOffset
            val mutable = localExtensions.toMutableList()
            val moved = mutable.removeAt(currentIdx)
            mutable.add(targetIdx, moved)
            localExtensions = mutable
            // Preserve slot anchor when swapping across the top visible item so LazyColumn does not
            // scroll away chasing the displaced key.
            if (targetIdx + 2 <= firstIdx || currentIdx + 2 <= firstIdx) {
                listState.requestScrollToItem(firstIdx, firstOffset)
            }
            haptics.perform(HapticEvent.SEGMENT_TICK)
        }

        LaunchedEffect(draggingKey) {
            val activeKey = draggingKey ?: return@LaunchedEffect
            var lastFrameNanos = 0L
            while (draggingKey == activeKey) {
                val frameNanos = withFrameNanos { it }
                val dtScale = if (lastFrameNanos == 0L) 1f else {
                    ((frameNanos - lastFrameNanos) / 16_666_667f).coerceIn(0.5f, 2.5f)
                }
                lastFrameNanos = frameNanos

                val layoutInfo = listState.layoutInfo
                val currentItem = layoutInfo.visibleItemsInfo
                    .firstOrNull { it.key == "ext_$activeKey" }
                val itemHeight = currentItem?.size?.toFloat() ?: fallbackItemHeightPx
                val topBound = layoutInfo.viewportStartOffset + currentTopClearPx
                val bottomBound = (layoutInfo.viewportEndOffset - currentBottomClearPx)
                    .coerceAtLeast(topBound + edgeZonePx * 2f)

                val itemTop = desiredItemTop
                val itemBottom = desiredItemTop + itemHeight

                val scrollDelta = when {
                    itemTop < topBound + edgeZonePx && listState.canScrollBackward -> {
                        val depth = ((topBound + edgeZonePx - itemTop) / edgeZonePx).coerceIn(0f, 1.35f)
                        -(minSpeedPx + (maxSpeedPx - minSpeedPx) * depth) * dtScale
                    }
                    itemBottom > bottomBound - edgeZonePx && listState.canScrollForward -> {
                        val depth = ((itemBottom - (bottomBound - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1.35f)
                        (minSpeedPx + (maxSpeedPx - minSpeedPx) * depth) * dtScale
                    }
                    else -> 0f
                }

                if (scrollDelta != 0f) {
                    listState.scrollBy(scrollDelta)
                    trySwapDraggedExtension(activeKey)
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + bottomClearance,
                start = 16.dp,
                end = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "extensions_search_bar") {
                SourcesSearchBar(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    placeholder = stringResource(R.string.sources_selection_search_extensions),
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }

            if (trimmedQuery.isEmpty()) {
                item(key = "quality_summary_card") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                            .clickable(onClick = onOpenQuality)
                            .focusOutline()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_hd_24),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.sources_selection_quality_title),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = qualitySummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                item(key = "smart_mode_card") {
                    val revealEnter = remember {
                        expandVertically(
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                            expandFrom = Alignment.Top,
                            clip = true,
                        ) + fadeIn(
                            animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
                        )
                    }
                    val revealExit = remember {
                        shrinkVertically(
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            shrinkTowards = Alignment.Top,
                            clip = true,
                        ) + fadeOut(
                            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(16.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Smart Auto-Select",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (smartMode == SmartSourceMode.BEST_QUALITY &&
                                    bestQualityBehavior == BestQualityBehavior.STRICT_4K
                                ) {
                                    "Strictly targets and plays 4K (2160p) streams only"
                                } else {
                                    smartMode.description
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            SmartSourceMode.entries.forEach { mode ->
                                val selected = mode == smartMode
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else androidx.compose.ui.graphics.Color.Transparent
                                        )
                                        .clickable { onSmartModeChange(mode) }
                                        .padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = smartMode == SmartSourceMode.BALANCED,
                            enter = revealEnter,
                            exit = revealExit,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(12.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "1080p Behavior",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = balancedBehavior.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    BalancedBehavior.entries.forEach { behavior ->
                                        val selected = behavior == balancedBehavior
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(CircleShape)
                                                .background(
                                                    if (selected) MaterialTheme.colorScheme.primary
                                                    else androidx.compose.ui.graphics.Color.Transparent
                                                )
                                                .clickable { onBalancedBehaviorChange(behavior) }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = behavior.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = balancedBehavior == BalancedBehavior.STRICT_1080P,
                                    enter = revealEnter,
                                    exit = revealExit,
                                ) {
                                    Box(modifier = Modifier.padding(top = 10.dp)) {
                                        AllowCropped1080pToggle(
                                            checked = allowCropped1080p,
                                            onCheckedChange = onAllowCropped1080pChange,
                                        )
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = smartMode == SmartSourceMode.INSTANT || smartMode == SmartSourceMode.BALANCED,
                            enter = revealEnter,
                            exit = revealExit,
                        ) {
                            Box(modifier = Modifier.padding(top = 12.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .clickable { onPatientBufferingChange(!patientBuffering) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = "Patient Buffering",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = if (patientBuffering) {
                                                "Waits longer before switching servers, and longer still while data is arriving"
                                            } else {
                                                "Uses the fast timers (1.8s swap, 2.8s startup, 7.5s stall)"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = patientBuffering,
                                        onCheckedChange = onPatientBufferingChange,
                                    )
                                }
                            }
                        }
                        AnimatedVisibility(
                            visible = smartMode == SmartSourceMode.BEST_QUALITY,
                            enter = revealEnter,
                            exit = revealExit,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainer)
                                    .padding(12.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "4K Behavior",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = bestQualityBehavior.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 10.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    BestQualityBehavior.entries.forEach { behavior ->
                                        val selected = behavior == bestQualityBehavior
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(CircleShape)
                                                .background(
                                                    if (selected) MaterialTheme.colorScheme.primary
                                                    else androidx.compose.ui.graphics.Color.Transparent
                                                )
                                                .clickable { onBestQualityBehaviorChange(behavior) }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Text(
                                                text = behavior.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) MaterialTheme.colorScheme.onPrimary
                                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                AnimatedVisibility(
                                    visible = bestQualityBehavior == BestQualityBehavior.FALLBACK_1080P,
                                    enter = revealEnter,
                                    exit = revealExit,
                                ) {
                                    Box(modifier = Modifier.padding(top = 10.dp)) {
                                        AllowCropped1080pToggle(
                                            checked = allowCropped1080p,
                                            onCheckedChange = onAllowCropped1080pChange,
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = bestQualityBehavior == BestQualityBehavior.STRICT_4K,
                                    enter = revealEnter,
                                    exit = revealExit,
                                ) {
                                    Box(modifier = Modifier.padding(top = 10.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(14.dp))
                                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                                .clickable { onStrict4kPatientTimersChange(!strict4kPatientTimers) }
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Column(
                                                modifier = Modifier.weight(1f),
                                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                            ) {
                                                Text(
                                                    text = "Patient 4K Buffering",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                                Text(
                                                    text = if (strict4kPatientTimers) {
                                                        "Longer stall/swap timers, subtitle-reload grace, and active-buffer extensions"
                                                    } else {
                                                        "Uses the original fast timers (1.8s swap, 2.8s startup, 7.5s stall)"
                                                    },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Switch(
                                                checked = strict4kPatientTimers,
                                                onCheckedChange = onStrict4kPatientTimersChange,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "audio_language_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(24.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "Audio Language Priority",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = audioLanguageMode.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            AudioLanguageMode.entries.forEach { mode ->
                                val selected = mode == audioLanguageMode
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.primary
                                            else androidx.compose.ui.graphics.Color.Transparent
                                        )
                                        .clickable { onAudioLanguageModeChange(mode) }
                                        .padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = mode.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                if (lastDecision != null) {
                    item(key = "last_decision_card") {
                        var expanded by remember { mutableStateOf(false) }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f))
                                .clickable { expanded = !expanded }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Last Auto-Pick",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    val ttfbPart = if (lastDecision.ttfbMs > 0L) " • ${lastDecision.ttfbMs}ms" else ""
                                    Text(
                                        text = "${lastDecision.sourceName} • ${lastDecision.qualityLabel} • ${lastDecision.languageLabel}$ttfbPart",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    painter = painterResource(
                                        if (expanded) R.drawable.round_keyboard_arrow_up_24
                                        else R.drawable.ic_baseline_keyboard_arrow_down_24
                                    ),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (expanded) {
                                Text(
                                    text = lastDecision.reason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                if (lastDecision.skipped.isNotEmpty()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = "Skipped:",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        lastDecision.skipped.forEach { line ->
                                            Text(
                                                text = "• $line",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (healthSummary.healthyHosts > 0 || healthSummary.coolingDownHosts > 0) {
                    item(key = "health_summary_card") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Server Health",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                val ttfbLabel = if (healthSummary.avgTtfbMs > 0L) " • avg ${healthSummary.avgTtfbMs}ms" else ""
                                Text(
                                    text = "${healthSummary.healthyHosts} healthy • ${healthSummary.coolingDownHosts} cooling down$ttfbLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (healthSummary.coolingDownHosts > 0) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (healthSummary.coolingDownHosts > 0) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.secondaryContainer)
                                        .clickable(onClick = onResetCooldowns)
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = "Reset",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                    }
                }

                if (hasCineStream) {
                    item(key = "cinestream_tune_card") {
                        var cineTuned by remember {
                            val currentConc = com.lagradost.cloudstream3.CloudStreamApp.getKey<Int>("ScrapeConcurrency")
                            val torrentOff = com.lagradost.cloudstream3.CloudStreamApp.getKey<Boolean>("p_torrentio") == false
                            mutableStateOf(currentConc == 8 && torrentOff)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f))
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "CineStream Quick-Tune",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (cineTuned) "Concurrency 8 • torrents disabled for faster HTTP start"
                                    else "Cap concurrency to 8 and turn off torrent scrapers",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (cineTuned) MaterialTheme.colorScheme.surfaceContainerHigh
                                        else MaterialTheme.colorScheme.primary
                                    )
                                    .clickable {
                                        com.lagradost.cloudstream3.CloudStreamApp.setKey("ScrapeConcurrency", 8)
                                        com.lagradost.cloudstream3.CloudStreamApp.setKey("p_torrentio", false)
                                        com.lagradost.cloudstream3.CloudStreamApp.setKey("p_torrentsdb", false)
                                        com.lagradost.cloudstream3.CloudStreamApp.setKey("p_animetosho", false)
                                        cineTuned = true
                                        haptics.perform(HapticEvent.CONFIRM)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = if (cineTuned) "Tuned" else "Optimize",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (cineTuned) MaterialTheme.colorScheme.onSurfaceVariant
                                    else MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                        }
                    }
                }
            }

            if (localExtensions.isEmpty()) {
                item(key = "empty_extensions") {
                    InfoCard(
                        text = stringResource(R.string.sources_selection_empty_extensions),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            } else if (filteredExtensions.isEmpty()) {
                item(key = "no_matching_extensions") {
                    InfoCard(
                        text = stringResource(R.string.sources_selection_no_matches, trimmedQuery),
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = filteredExtensions,
                    key = { _, item -> "ext_${item.apiName}" },
                ) { _, item ->
                    val itemKey = item.apiName
                    val fullItemKey = "ext_$itemKey"
                    val isDragging = draggingKey == itemKey
                    val canDrag = item.isPinned && !isFiltering && pinnedCount > 1
                    val scale by animateFloatAsState(
                        targetValue = if (isDragging) 1.03f else 1f,
                        label = "extension_drag_scale",
                    )

                    val pinnedPrefix = if (item.isPinned) {
                        stringResource(R.string.sources_selection_pinned_badge) + " • "
                    } else {
                        ""
                    }
                    val subtitle = when {
                        item.sources.isNotEmpty() -> {
                            val topPreview = item.sources.take(3).joinToString(" → ") { it.name }
                            val statusPrefix = if (item.isInstalled) {
                                "$pinnedPrefix${item.sources.size} captured"
                            } else {
                                "$pinnedPrefix${item.sources.size} captured • ${stringResource(R.string.sources_selection_unloaded)}"
                            }
                            "$statusPrefix\nTop: $topPreview"
                        }
                        item.isInstalled -> "${pinnedPrefix}No sources captured yet • Play something to capture"
                        else -> pinnedPrefix + stringResource(R.string.sources_selection_unloaded)
                    }

                    Row(
                        modifier = Modifier
                            .then(if (isDragging) Modifier else Modifier.animateItem())
                            .fillMaxWidth()
                            .zIndex(if (isDragging) 2f else 0f)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationY = if (isDragging) {
                                    val layoutOffset = listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.key == fullItemKey }?.offset
                                    if (layoutOffset != null) desiredItemTop - layoutOffset else 0f
                                } else {
                                    0f
                                }
                                shadowElevation = if (isDragging) 14f else 0f
                                shape = RoundedCornerShape(24.dp)
                                clip = true
                            }
                            .clip(RoundedCornerShape(24.dp))
                            .background(
                                if (item.isPinned) {
                                    MaterialTheme.colorScheme.primaryContainer
                                        .copy(alpha = 0.30f)
                                        .compositeOver(MaterialTheme.colorScheme.surface)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                }
                            )
                            .clickable { onSelectExtension(item.apiName) }
                            .focusOutline()
                            .padding(
                                start = 16.dp,
                                end = if (canDrag) 4.dp else 8.dp,
                                top = 14.dp,
                                bottom = 14.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (item.isPinned) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.secondaryContainer
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.extension_24px),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.apiName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(
                                    if (item.isPinned) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                                )
                                .clickable { onTogglePin(item.apiName, item.isPinned) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.pin_ic),
                                contentDescription = stringResource(
                                    if (item.isPinned) R.string.sources_selection_unpin
                                    else R.string.sources_selection_pin
                                ),
                                tint = if (item.isPinned) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        if (canDrag) {
                            Box(
                                modifier = Modifier
                                    .size(width = 40.dp, height = 40.dp)
                                    .pointerInput(itemKey) {
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                val startOffset = listState.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == fullItemKey }?.offset?.toFloat()
                                                    ?: return@detectVerticalDragGestures
                                                draggingKey = itemKey
                                                desiredItemTop = startOffset
                                                haptics.perform(HapticEvent.DRAG_START)
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                change.consume()
                                                if (draggingKey != itemKey) return@detectVerticalDragGestures
                                                val layoutInfo = listState.layoutInfo
                                                val itemHeight = layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == fullItemKey }?.size?.toFloat()
                                                    ?: fallbackItemHeightPx
                                                val topBound = layoutInfo.viewportStartOffset + currentTopClearPx
                                                val bottomBound = (layoutInfo.viewportEndOffset - currentBottomClearPx)
                                                    .coerceAtLeast(topBound + itemHeight)
                                                desiredItemTop = (desiredItemTop + dragAmount).coerceIn(
                                                    topBound - itemHeight * 0.2f,
                                                    bottomBound - itemHeight * 0.8f,
                                                )
                                                trySwapDraggedExtension(itemKey)
                                            },
                                            onDragEnd = {
                                                val finalPinnedOrder = localExtensions
                                                    .filter { it.isPinned }
                                                    .map { it.apiName }
                                                draggingKey = null
                                                currentOnCommitPinned(finalPinnedOrder)
                                                haptics.perform(HapticEvent.CONFIRM)
                                            },
                                            onDragCancel = {
                                                draggingKey = null
                                                localExtensions = currentExtensions
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_drag_handle_24),
                                    contentDescription = "Drag to reorder",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        } else {
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_right_24),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ExtensionSourcesReorderContent(
        contentPadding: PaddingValues,
        bottomClearance: androidx.compose.ui.unit.Dp,
        apiName: String,
        healthVersion: Long,
        searchQuery: String,
        onSearchQueryChange: (String) -> Unit,
        sources: List<SourceSelectionStore.SourceEntry>,
        blockedSources: Set<String>,
        onToggleBlock: (sourceName: String) -> Unit,
        onMove: (from: Int, to: Int) -> Unit,
        onCommitOrder: (List<String>) -> Unit,
    ) {
        val haptics = rememberAppHaptics()
        val density = LocalDensity.current
        val listState = rememberLazyListState()
        val currentSources by rememberUpdatedState(sources)
        val currentOnCommit by rememberUpdatedState(onCommitOrder)
        val sourceKeyRegex = remember { Regex("[^a-z0-9]") }
        val trimmedQuery = searchQuery.trim()
        val isFiltering = trimmedQuery.isNotEmpty()

        val topClearPx = with(density) { contentPadding.calculateTopPadding().toPx() }
        val bottomClearPx = with(density) { contentPadding.calculateBottomPadding().toPx() }
        val currentTopClearPx by rememberUpdatedState(topClearPx)
        val currentBottomClearPx by rememberUpdatedState(bottomClearPx)
        val edgeZonePx = with(density) { 88.dp.toPx() }
        val minSpeedPx = with(density) { 4.dp.toPx() }
        val maxSpeedPx = with(density) { 18.dp.toPx() }
        val fallbackItemHeightPx = with(density) { 64.dp.toPx() }

        var localSources by remember { mutableStateOf(sources) }
        var draggingKey by remember { mutableStateOf<String?>(null) }
        var desiredItemTop by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(sources, draggingKey) {
            if (draggingKey == null) {
                localSources = sources
            }
        }

        val displayedSources = remember(localSources, trimmedQuery) {
            val indexed = localSources.mapIndexed { realIndex, entry -> realIndex to entry }
            if (trimmedQuery.isEmpty()) {
                indexed
            } else {
                indexed.mapNotNull { pair ->
                    val score = com.lagradost.cloudstream4.search.FuzzySearch.score(trimmedQuery, pair.second.name)
                    if (score >= 55) score to pair else null
                }.sortedByDescending { it.first }.map { it.second }
            }
        }

        fun trySwapDraggedItem(key: String) {
            val visible = listState.layoutInfo.visibleItemsInfo
            val fullKey = "src_$key"
            val currentVisiblePos = visible.indexOfFirst { it.key == fullKey }
            if (currentVisiblePos == -1) return
            val currentItem = visible[currentVisiblePos]
            val currentIdx = localSources.indexOfFirst { it.name.equals(key, ignoreCase = true) }
            if (currentIdx == -1) return

            val itemCenter = desiredItemTop + currentItem.size * 0.5f
            val prevItem = visible.getOrNull(currentVisiblePos - 1)?.takeIf {
                (it.key as? String)?.startsWith("src_") == true
            }
            val nextItem = visible.getOrNull(currentVisiblePos + 1)?.takeIf {
                (it.key as? String)?.startsWith("src_") == true
            }

            val targetIdx = when {
                currentIdx > 0 && prevItem != null &&
                    itemCenter < prevItem.offset + prevItem.size * 0.5f -> currentIdx - 1
                currentIdx < localSources.lastIndex && nextItem != null &&
                    itemCenter > nextItem.offset + nextItem.size * 0.5f -> currentIdx + 1
                else -> return
            }

            val firstIdx = listState.firstVisibleItemIndex
            val firstOffset = listState.firstVisibleItemScrollOffset
            val mutable = localSources.toMutableList()
            val moved = mutable.removeAt(currentIdx)
            mutable.add(targetIdx, moved)
            localSources = mutable
            // Preserve slot anchor when swapping across the top visible item so LazyColumn does not
            // scroll away chasing the displaced key.
            if (targetIdx + 2 <= firstIdx || currentIdx + 2 <= firstIdx) {
                listState.requestScrollToItem(firstIdx, firstOffset)
            }
            haptics.perform(HapticEvent.SEGMENT_TICK)
        }

        LaunchedEffect(draggingKey) {
            val activeKey = draggingKey ?: return@LaunchedEffect
            var lastFrameNanos = 0L
            while (draggingKey == activeKey) {
                val frameNanos = withFrameNanos { it }
                val dtScale = if (lastFrameNanos == 0L) 1f else {
                    ((frameNanos - lastFrameNanos) / 16_666_667f).coerceIn(0.5f, 2.5f)
                }
                lastFrameNanos = frameNanos

                val layoutInfo = listState.layoutInfo
                val currentItem = layoutInfo.visibleItemsInfo
                    .firstOrNull { it.key == "src_$activeKey" }
                val itemHeight = currentItem?.size?.toFloat() ?: fallbackItemHeightPx
                val topBound = layoutInfo.viewportStartOffset + currentTopClearPx
                val bottomBound = (layoutInfo.viewportEndOffset - currentBottomClearPx)
                    .coerceAtLeast(topBound + edgeZonePx * 2f)

                val itemTop = desiredItemTop
                val itemBottom = desiredItemTop + itemHeight

                val scrollDelta = when {
                    itemTop < topBound + edgeZonePx && listState.canScrollBackward -> {
                        val depth = ((topBound + edgeZonePx - itemTop) / edgeZonePx).coerceIn(0f, 1.35f)
                        -(minSpeedPx + (maxSpeedPx - minSpeedPx) * depth) * dtScale
                    }
                    itemBottom > bottomBound - edgeZonePx && listState.canScrollForward -> {
                        val depth = ((itemBottom - (bottomBound - edgeZonePx)) / edgeZonePx).coerceIn(0f, 1.35f)
                        (minSpeedPx + (maxSpeedPx - minSpeedPx) * depth) * dtScale
                    }
                    else -> 0f
                }

                if (scrollDelta != 0f) {
                    listState.scrollBy(scrollDelta)
                    trySwapDraggedItem(activeKey)
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = contentPadding.calculateTopPadding() + 8.dp,
                bottom = contentPadding.calculateBottomPadding() + bottomClearance,
                start = 16.dp,
                end = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "sources_search_bar") {
                SourcesSearchBar(
                    query = searchQuery,
                    onQueryChange = onSearchQueryChange,
                    placeholder = stringResource(R.string.sources_selection_search_sources),
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }

            if (!isFiltering) {
                item(key = "extension_help") {
                    InfoCard(text = stringResource(R.string.sources_selection_extension_help))
                }
            }

            if (localSources.isEmpty()) {
                item(key = "empty_sources") {
                    InfoCard(
                        text = stringResource(R.string.sources_selection_empty_sources, apiName),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else if (displayedSources.isEmpty()) {
                item(key = "no_matching_sources") {
                    InfoCard(
                        text = stringResource(R.string.sources_selection_no_matches, trimmedQuery),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                itemsIndexed(
                    items = displayedSources,
                    key = { _, pair -> "src_${pair.second.name.lowercase()}" },
                ) { _, (realIndex, entry) ->
                    val itemKey = entry.name.lowercase()
                    val fullItemKey = "src_$itemKey"
                    val isDragging = draggingKey == itemKey
                    val isBlocked = remember(blockedSources, entry.name) {
                        entry.name.trim().lowercase().replace(sourceKeyRegex, "") in blockedSources
                    }
                    val isTop3 = realIndex < 3 && !isBlocked
                    val scale by animateFloatAsState(
                        targetValue = if (isDragging) 1.03f else 1f,
                        label = "source_drag_scale",
                    )

                    Row(
                        modifier = Modifier
                            .then(if (isDragging) Modifier else Modifier.animateItem())
                            .fillMaxWidth()
                            .zIndex(if (isDragging) 2f else 0f)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                alpha = if (isBlocked && !isDragging) 0.62f else 1f
                                translationY = if (isDragging) {
                                    val layoutOffset = listState.layoutInfo.visibleItemsInfo
                                        .firstOrNull { it.key == fullItemKey }?.offset
                                    if (layoutOffset != null) desiredItemTop - layoutOffset else 0f
                                } else {
                                    0f
                                }
                                shadowElevation = if (isDragging) 14f else 0f
                                shape = RoundedCornerShape(22.dp)
                                clip = true
                            }
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                when {
                                    isBlocked -> MaterialTheme.colorScheme.surfaceContainerLow
                                    isTop3 -> MaterialTheme.colorScheme.primaryContainer
                                        .copy(alpha = 0.50f)
                                        .compositeOver(MaterialTheme.colorScheme.surface)
                                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                                }
                            )
                            .padding(
                                start = 12.dp,
                                end = if (isFiltering) 10.dp else 6.dp,
                                top = 10.dp,
                                bottom = 10.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isBlocked -> MaterialTheme.colorScheme.errorContainer
                                        isTop3 -> MaterialTheme.colorScheme.primary
                                        else -> MaterialTheme.colorScheme.secondaryContainer
                                    }
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${realIndex + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = when {
                                    isBlocked -> MaterialTheme.colorScheme.onErrorContainer
                                    isTop3 -> MaterialTheme.colorScheme.onPrimary
                                    else -> MaterialTheme.colorScheme.onSecondaryContainer
                                },
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (isTop3) FontWeight.Bold else FontWeight.Medium,
                                color = if (isBlocked) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val rowBadge = remember(healthVersion, apiName, entry.name, entry.hosts) {
                                SourceHealthStore.getBestRowBadge(null, apiName, entry.name, entry.hosts)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (isBlocked) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.errorContainer)
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "Blocked",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            maxLines = 1,
                                        )
                                    }
                                } else if (isTop3) {
                                    Text(
                                        text = stringResource(R.string.sources_selection_top_badge, realIndex + 1) + " • Targeted first",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                if (!isBlocked && rowBadge != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    rowBadge.isCooldown -> MaterialTheme.colorScheme.errorContainer
                                                    rowBadge.isHealthy -> MaterialTheme.colorScheme.secondaryContainer
                                                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                                                }
                                            )
                                            .padding(horizontal = 7.dp, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = rowBadge.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = when {
                                                rowBadge.isCooldown -> MaterialTheme.colorScheme.onErrorContainer
                                                rowBadge.isHealthy -> MaterialTheme.colorScheme.onSecondaryContainer
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            },
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isBlocked) MaterialTheme.colorScheme.errorContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)
                                )
                                .clickable { onToggleBlock(entry.name) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (isBlocked) R.drawable.visibility_off_24px
                                    else R.drawable.ic_outline_remove_red_eye_24
                                ),
                                contentDescription = if (isBlocked) "Unblock source" else "Block source",
                                tint = if (isBlocked) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(Modifier.width(2.dp))
                        IconButton(
                            enabled = realIndex > 0,
                            onClick = {
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                onMove(realIndex, realIndex - 1)
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.round_keyboard_arrow_up_24),
                                contentDescription = "Move up",
                                tint = if (realIndex > 0) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            enabled = realIndex < localSources.lastIndex,
                            onClick = {
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                onMove(realIndex, realIndex + 1)
                            },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_down_24),
                                contentDescription = "Move down",
                                tint = if (realIndex < localSources.lastIndex) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (!isFiltering) {
                            Box(
                                modifier = Modifier
                                    .size(width = 42.dp, height = 42.dp)
                                    .pointerInput(itemKey) {
                                        detectVerticalDragGestures(
                                            onDragStart = {
                                                val startOffset = listState.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == fullItemKey }?.offset?.toFloat()
                                                    ?: return@detectVerticalDragGestures
                                                draggingKey = itemKey
                                                desiredItemTop = startOffset
                                                haptics.perform(HapticEvent.DRAG_START)
                                            },
                                            onVerticalDrag = { change, dragAmount ->
                                                change.consume()
                                                if (draggingKey != itemKey) return@detectVerticalDragGestures
                                                val layoutInfo = listState.layoutInfo
                                                val itemHeight = layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == fullItemKey }?.size?.toFloat()
                                                    ?: fallbackItemHeightPx
                                                val topBound = layoutInfo.viewportStartOffset + currentTopClearPx
                                                val bottomBound = (layoutInfo.viewportEndOffset - currentBottomClearPx)
                                                    .coerceAtLeast(topBound + itemHeight)
                                                desiredItemTop = (desiredItemTop + dragAmount).coerceIn(
                                                    topBound - itemHeight * 0.2f,
                                                    bottomBound - itemHeight * 0.8f,
                                                )
                                                trySwapDraggedItem(itemKey)
                                            },
                                            onDragEnd = {
                                                val finalOrder = localSources.map { it.name }
                                                draggingKey = null
                                                currentOnCommit(finalOrder)
                                                haptics.perform(HapticEvent.CONFIRM)
                                            },
                                            onDragCancel = {
                                                draggingKey = null
                                                localSources = currentSources
                                            },
                                        )
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_drag_handle_24),
                                    contentDescription = "Drag to reorder",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun QualityPrioritySheetContent(
        qualityOrder: List<Int>,
        onMove: (from: Int, to: Int) -> Unit,
        onCommitOrder: (List<Int>) -> Unit,
    ) {
        val haptics = rememberAppHaptics()
        val density = LocalDensity.current
        val spacingPx = with(density) { 10.dp.toPx() }
        val fallbackRowStepPx = with(density) { 68.dp.toPx() }
        val currentQualityOrder by rememberUpdatedState(qualityOrder)
        val currentOnCommit by rememberUpdatedState(onCommitOrder)

        var localOrder by remember { mutableStateOf(qualityOrder) }
        var draggingQuality by remember { mutableIntStateOf(-1) }
        var activeTranslationY by remember { mutableFloatStateOf(0f) }
        var measuredRowHeightPx by remember { mutableIntStateOf(0) }
        val rowStepPx = if (measuredRowHeightPx > 0) measuredRowHeightPx + spacingPx else fallbackRowStepPx
        val currentRowStepPx by rememberUpdatedState(rowStepPx)

        LaunchedEffect(qualityOrder, draggingQuality) {
            if (draggingQuality == -1) {
                localOrder = qualityOrder
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.sources_selection_quality_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 2.dp),
            )

            localOrder.forEachIndexed { index, quality ->
                // key(quality) keeps pointerInput attached to the dragged quality across swaps so
                // dragging does not get cancelled/stuck on the first reorder.
                key(quality) {
                    val isDragging = draggingQuality == quality
                    val scale by animateFloatAsState(
                        targetValue = if (isDragging) 1.03f else 1f,
                        label = "quality_drag_scale",
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { size ->
                                if (size.height > 0 && measuredRowHeightPx != size.height) {
                                    measuredRowHeightPx = size.height
                                }
                            }
                            .zIndex(if (isDragging) 2f else 0f)
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationY = if (isDragging) activeTranslationY else 0f
                                shadowElevation = if (isDragging) 14f else 0f
                                shape = RoundedCornerShape(22.dp)
                                clip = true
                            }
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                if (index == 0) {
                                    MaterialTheme.colorScheme.primaryContainer
                                        .copy(alpha = 0.65f)
                                        .compositeOver(MaterialTheme.colorScheme.surface)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                }
                            )
                            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (index == 0) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.secondaryContainer
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (index == 0) MaterialTheme.colorScheme.onPrimary
                                else MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = SourceSelectionStore.formatQualityTitle(quality),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            enabled = index > 0,
                            onClick = {
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                onMove(index, index - 1)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.round_keyboard_arrow_up_24),
                                contentDescription = "Move up",
                                tint = if (index > 0) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        IconButton(
                            enabled = index < localOrder.lastIndex,
                            onClick = {
                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                onMove(index, index + 1)
                            },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_down_24),
                                contentDescription = "Move down",
                                tint = if (index < localOrder.lastIndex) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 44.dp, height = 42.dp)
                                .pointerInput(quality) {
                                    var dragStartIndex = -1
                                    var totalDragY = 0f
                                    detectVerticalDragGestures(
                                        onDragStart = {
                                            val startIdx = localOrder.indexOf(quality)
                                            if (startIdx == -1) return@detectVerticalDragGestures
                                            dragStartIndex = startIdx
                                            totalDragY = 0f
                                            draggingQuality = quality
                                            activeTranslationY = 0f
                                            haptics.perform(HapticEvent.DRAG_START)
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            if (dragStartIndex == -1 || draggingQuality != quality) {
                                                return@detectVerticalDragGestures
                                            }
                                            totalDragY += dragAmount
                                            val step = currentRowStepPx
                                            val lastIdx = localOrder.lastIndex
                                            val targetTop = (dragStartIndex * step + totalDragY)
                                                .coerceIn(0f, lastIdx * step)
                                            val currentIdx = localOrder.indexOf(quality)
                                            if (currentIdx == -1) return@detectVerticalDragGestures
                                            val targetIdx = ((targetTop + step * 0.5f) / step)
                                                .toInt()
                                                .coerceIn(0, lastIdx)
                                            if (targetIdx != currentIdx) {
                                                val mutable = localOrder.toMutableList()
                                                val moved = mutable.removeAt(currentIdx)
                                                mutable.add(targetIdx, moved)
                                                localOrder = mutable
                                                haptics.perform(HapticEvent.SEGMENT_TICK)
                                            }
                                            activeTranslationY = targetTop - targetIdx * step
                                        },
                                        onDragEnd = {
                                            val finalOrder = localOrder.toList()
                                            dragStartIndex = -1
                                            totalDragY = 0f
                                            draggingQuality = -1
                                            activeTranslationY = 0f
                                            currentOnCommit(finalOrder)
                                            haptics.perform(HapticEvent.CONFIRM)
                                        },
                                        onDragCancel = {
                                            dragStartIndex = -1
                                            totalDragY = 0f
                                            draggingQuality = -1
                                            activeTranslationY = 0f
                                            localOrder = currentQualityOrder
                                        },
                                    )
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_drag_handle_24),
                                contentDescription = "Drag to reorder",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.sources_selection_quality_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }

    @Composable
    private fun AllowCropped1080pToggle(
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .clickable { onCheckedChange(!checked) }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Allow Cropped 1080p",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = if (checked) {
                        "Accepts widescreen 1080p (e.g. 1920×800); rejects 1280×720 and below"
                    } else {
                        "Requires full 1920×1080 or higher — rejects cropped and 720p streams"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
            )
        }
    }

    @Composable
    private fun InfoCard(
        text: String,
        modifier: Modifier = Modifier,
    ) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(14.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
