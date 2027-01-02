package com.lagradost.cloudstream3.ui.search

import android.content.Context
import android.content.DialogInterface
import android.util.TypedValue
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed as lazyItemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKeys
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.home.HomeChildItemAdapter
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.AppContextUtils.setDefaultFocus
import com.lagradost.cloudstream3.utils.BaseComposeFragment
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import com.lagradost.cloudstream3.utils.SheetDialogBuilder
import com.lagradost.cloudstream4.compose.DockInsets

/**
 * Search for the source selected on Home, styled identically to the main multisource Search page:
 * floating pill search bar (no back button, no chip strip, no source filter), MD3 Expressive
 * grouped search history containers, and a Clear history button below.
 */
class SourceSearchFragment : BaseComposeFragment() {
    private val homeViewModel: HomeViewModel by activityViewModels()
    private val searchViewModel: SearchViewModel by lazy {
        ViewModelProvider(this)[SearchViewModel::class.java]
    }
    private val focusRequestCounter = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Focuses the single-source search text field and opens the soft keyboard. */
    fun focusSearchInput() {
        focusRequestCounter.value += 1
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val view = LocalView.current
        val focusManager = LocalFocusManager.current
        val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val searchFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
        val focusTick by focusRequestCounter.collectAsState()
        val density = LocalDensity.current.density
        val haptics = com.lagradost.cloudstream4.haptics.rememberAppHaptics()

        LaunchedEffect(focusTick) {
            if (focusTick > 0) {
                runCatching { searchFocusRequester.requestFocus() }
                keyboardController?.show()
            }
        }

        // Match exact XML theme colors used by multisource Search and bottom sheets.
        val pageBg = remember(context) { context.resolveThemeColor(R.attr.primaryBlackBackground) }
        val pillBg = remember(context) { context.resolveThemeColor(R.attr.primaryGrayBackground) }
        val historyItemBg = remember(context) { context.resolveThemeColor(R.attr.popupItemColor) }
        val textColor = remember(context) { context.resolveThemeColor(R.attr.textColor) }

        val posterDims = remember(context, density) {
            HomeChildItemAdapter.updatePosterSize(context)
            val ratio = HomeChildItemAdapter.minPosterSize.toFloat() /
                HomeChildItemAdapter.maxPosterSize.coerceAtLeast(1)
            ratio to (HomeChildItemAdapter.minPosterSize / density).dp
        }
        val posterRatio = posterDims.first
        val cellWidth = posterDims.second

        val apiName by homeViewModel.apiName.observeAsState()
        val providerName = apiName?.takeIf { it != noneApi.name }
        val response by searchViewModel.searchResponse.observeAsState()
        val history by searchViewModel.currentHistory.observeAsState()
        val historyItems = history.orEmpty()
        val suggestionsState by searchViewModel.searchSuggestions.observeAsState()
        val suggestionItems = suggestionsState.orEmpty()
        val isSearchSuggestionsEnabled = remember(context) {
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("search_suggestions_enabled", true)
        }
        var query by rememberSaveable { mutableStateOf("") }
        var showSuggestionsOverlay by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            searchViewModel.updateHistory()
        }

        val results: List<SearchResponse> =
            (response as? Resource.Success)?.value?.list.orEmpty()
        val loading = response is Resource.Loading
        val showHistory = query.isBlank()
        val bottomObstruction = (DockInsets.heightPx / density).dp

        fun runSearch(rawQuery: String = query) {
            val text = rawQuery.trim()
            if (text.isEmpty()) return
            showSuggestionsOverlay = false
            searchViewModel.clearSuggestions()
            focusManager.clearFocus()
            searchViewModel.searchAndCancel(
                query = text,
                providersActive = providerName?.let { setOf(it) } ?: emptySet(),
            )
            searchViewModel.updateHistory()
        }

        fun confirmClearHistory() {
            val act = activity ?: return
            val builder: AlertDialog.Builder = SheetDialogBuilder(act)
            val listener = DialogInterface.OnClickListener { _, which ->
                if (which == DialogInterface.BUTTON_POSITIVE) {
                    removeKeys("$currentAccount/$SEARCH_HISTORY_KEY")
                    searchViewModel.updateHistory()
                }
            }
            try {
                builder.setTitle(R.string.clear_history)
                    .setMessage(
                        act.getString(R.string.delete_message).format(
                            act.getString(R.string.history)
                        )
                    )
                    .setPositiveButton(R.string.sort_clear, listener)
                    .setNegativeButton(R.string.cancel, listener)
                    .show().setDefaultFocus()
            } catch (e: Exception) {
                logError(e)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(pageBg),
        ) {
            // Floating pill search bar (no back button, no filter button, no shadow).
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .height(52.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(pillBg),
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
                        tint = textColor,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = if (providerName != null) {
                                    stringResource(R.string.search_hint_site, providerName)
                                } else {
                                    stringResource(R.string.search_hint)
                                },
                                color = textColor.copy(alpha = 0.6f),
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = {
                                query = it
                                if (it.isBlank()) {
                                    showSuggestionsOverlay = false
                                    searchViewModel.clearSuggestions()
                                    searchViewModel.clearSearch()
                                    searchViewModel.updateHistory()
                                } else if (isSearchSuggestionsEnabled) {
                                    showSuggestionsOverlay = true
                                    searchViewModel.fetchSuggestions(it)
                                }
                            },
                            singleLine = true,
                            textStyle = TextStyle(color = textColor, fontSize = 16.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable {
                                    haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                    query = ""
                                    showSuggestionsOverlay = false
                                    searchViewModel.clearSuggestions()
                                    searchViewModel.clearSearch()
                                    searchViewModel.updateHistory()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.np_ic_close),
                                contentDescription = stringResource(R.string.cancel),
                                tint = textColor,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }

            if (showSuggestionsOverlay && isSearchSuggestionsEnabled && suggestionItems.isNotEmpty() && !showHistory) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(historyItemBg),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                    ) {
                        lazyItemsIndexed(
                            items = suggestionItems,
                            key = { idx, s -> "$s#$idx" },
                        ) { _, suggestion ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                        query = suggestion
                                        runSearch(suggestion)
                                    }
                                    .padding(start = 16.dp, end = 8.dp),
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.search_icon),
                                    contentDescription = null,
                                    tint = textColor,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Text(
                                    text = suggestion,
                                    color = textColor,
                                    fontSize = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                            query = suggestion
                                            if (isSearchSuggestionsEnabled) {
                                                searchViewModel.fetchSuggestions(suggestion)
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_baseline_north_west_24),
                                        contentDescription = stringResource(R.string.search_hint),
                                        tint = textColor,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Button(
                            onClick = {
                                haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                showSuggestionsOverlay = false
                                searchViewModel.clearSuggestions()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                            shape = RoundedCornerShape(100.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ),
                            elevation = ButtonDefaults.buttonElevation(
                                defaultElevation = 0.dp,
                                pressedElevation = 0.dp,
                                focusedElevation = 0.dp,
                                hoveredElevation = 0.dp,
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.clear_suggestions),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }

            if (loading && !showHistory) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    com.lagradost.cloudstream4.compose.ExpressiveLoadingIndicator()
                }
            }

            if (showHistory) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = 4.dp,
                        bottom = 24.dp + bottomObstruction,
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    lazyItemsIndexed(
                        items = historyItems,
                        key = { index, item -> "${item.key}#$index" },
                    ) { index, item ->
                        val topRadius = if (index == 0) 24.dp else 6.dp
                        val bottomRadius = if (index == historyItems.lastIndex) 24.dp else 6.dp
                        val itemShape = RoundedCornerShape(
                            topStart = topRadius,
                            topEnd = topRadius,
                            bottomStart = bottomRadius,
                            bottomEnd = bottomRadius,
                        )
                        val rowInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        val rowPressed by rowInteraction.collectIsPressedAsState()
                        val rowScale by androidx.compose.animation.core.animateFloatAsState(
                            targetValue = if (rowPressed) 0.96f else 1f,
                            animationSpec = androidx.compose.animation.core.spring(
                                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                                stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                            ),
                            label = "historyBounce",
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .graphicsLayer {
                                    scaleX = rowScale
                                    scaleY = rowScale
                                }
                                .heightIn(min = 52.dp)
                                .clip(itemShape)
                                .background(historyItemBg)
                                .clickable(interactionSource = rowInteraction, indication = androidx.compose.foundation.LocalIndication.current) {
                                    haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                    query = item.searchText
                                    runSearch(item.searchText)
                                }
                                .padding(start = 20.dp, end = 8.dp),
                        ) {
                            Text(
                                text = item.searchText,
                                color = textColor,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = 14.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.REJECT)
                                        removeKey("$currentAccount/$SEARCH_HISTORY_KEY", item.key)
                                        searchViewModel.updateHistory()
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painter = painterResource(R.drawable.np_ic_close),
                                    contentDescription = stringResource(R.string.delete),
                                    tint = textColor,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }

                    if (historyItems.isNotEmpty()) {
                        item(key = "clear_history_footer") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val btnInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                                val btnPressed by btnInteraction.collectIsPressedAsState()
                                val btnScale by androidx.compose.animation.core.animateFloatAsState(
                                    targetValue = if (btnPressed) 0.92f else 1f,
                                    animationSpec = androidx.compose.animation.core.spring(
                                        dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
                                        stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                                    ),
                                    label = "clearBtnBounce",
                                )
                                Button(
                                    onClick = {
                                        haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                        confirmClearHistory()
                                    },
                                    interactionSource = btnInteraction,
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = btnScale
                                        scaleY = btnScale
                                    },
                                    shape = RoundedCornerShape(28.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = pillBg,
                                        contentColor = textColor,
                                    ),
                                    elevation = ButtonDefaults.buttonElevation(
                                        defaultElevation = 0.dp,
                                        pressedElevation = 0.dp,
                                    ),
                                    contentPadding = PaddingValues(
                                        horizontal = 24.dp,
                                        vertical = 12.dp,
                                    ),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.delete_all),
                                        contentDescription = null,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = stringResource(R.string.clear_history),
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    // Posters scroll under the floating dock; the extra bottom space frees the last row.
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = 12.dp,
                        end = 12.dp,
                        bottom = 12.dp + bottomObstruction,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    itemsIndexed(
                        results,
                        key = { index, card -> "${card.url}#$index" },
                    ) { index, card ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    haptics.perform(com.lagradost.cloudstream4.haptics.HapticEvent.PRESS)
                                    SearchHelper.handleSearchClickCallback(
                                        SearchClickCallback(SEARCH_ACTION_LOAD, view, index, card)
                                    )
                                },
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(posterRatio)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                            ) {
                                AsyncImage(
                                    model = card.posterUrl,
                                    contentDescription = card.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Text(
                                text = card.name,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Context.resolveThemeColor(attrRes: Int): Color =
    com.lagradost.cloudstream3.utils.UIHelper.run {
        Color(this@resolveThemeColor.colorFromAttribute(attrRes))
    }

/** Mirrors a LiveData into Compose state, without tying it to a lifecycle owner. */
@Composable
private fun <T> LiveData<T>.observeAsState(): State<T?> {
    val state = remember(this) { mutableStateOf(value) }
    DisposableEffect(this) {
        val observer = Observer<T> { state.value = it }
        observeForever(observer)
        onDispose { removeObserver(observer) }
    }
    return state
}
