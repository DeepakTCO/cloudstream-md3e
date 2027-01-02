package com.lagradost.cloudstream3.ui.home

import android.os.Build
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.CommonActivity.activity
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.APIRepository.Companion.noneApi
import com.lagradost.cloudstream3.ui.APIRepository.Companion.randomApi
import com.lagradost.cloudstream3.ui.WatchType
import com.lagradost.cloudstream3.ui.quicksearch.QuickSearchFragment
import com.lagradost.cloudstream3.ui.search.SEARCH_ACTION_FOCUSED
import com.lagradost.cloudstream3.ui.search.SearchClickCallback
import com.lagradost.cloudstream3.ui.search.SearchHelper
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.AppContextUtils.addProgramsToContinueWatching
import com.lagradost.cloudstream3.utils.AppContextUtils.filterHomePageListByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.filterSearchResultByFilmQuality
import com.lagradost.cloudstream3.utils.AppContextUtils.loadResult
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE
import com.lagradost.cloudstream3.utils.DOWNLOAD_HEADER_CACHE_BACKUP
import com.lagradost.cloudstream3.utils.DataStoreHelper
import com.lagradost.cloudstream3.utils.DataStoreHelper.deleteAllResumeStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllResumeStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getAllWatchStateIds
import com.lagradost.cloudstream3.utils.DataStoreHelper.getBookmarkedData
import com.lagradost.cloudstream3.utils.DataStoreHelper.getCurrentAccount
import com.lagradost.cloudstream3.utils.DataStoreHelper.getLastWatched
import com.lagradost.cloudstream3.utils.DataStoreHelper.getResultWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper.getViewPos
import com.lagradost.cloudstream3.utils.downloader.DownloadObjects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList

class HomeViewModel : ViewModel() {
    companion object {
        suspend fun getResumeWatching(): List<DataStoreHelper.ResumeWatchingResult>? {
            val resumeWatching = withContext(Dispatchers.IO) {
                getAllResumeStateIds()?.mapNotNull { id ->
                    getLastWatched(id)
                }?.sortedBy { -it.updateTime }
            }
            val resumeWatchingResult = withContext(Dispatchers.IO) {
                resumeWatching?.mapNotNull { resume ->
                    val headerCache = getKey<DownloadObjects.DownloadHeaderCached>(
                        DOWNLOAD_HEADER_CACHE,
                        resume.parentId.toString()
                    )

                    val data = if (headerCache == null) {
                        // We store resume watching data in download header cache
                        // Because downloads automatically pruned outdated download headers we
                        // removed resume watching data. We should restore the data for affected users.
                        val oldData = getKey<DownloadObjects.DownloadHeaderCached>(
                            DOWNLOAD_HEADER_CACHE_BACKUP,
                            resume.parentId.toString()
                        ) ?: return@mapNotNull null

                        // Restore data
                        setKey(DOWNLOAD_HEADER_CACHE, resume.parentId.toString(), oldData)
                        oldData
                    } else {
                        headerCache
                    }

                    val watchPos = getViewPos(resume.episodeId)

                    DataStoreHelper.ResumeWatchingResult(
                        data.name,
                        data.url,
                        data.apiName,
                        data.type,
                        data.poster,
                        watchPos,
                        resume.episodeId,
                        resume.parentId,
                        resume.episode,
                        resume.season,
                        resume.isFromDownload
                    )
                }
            }
            return resumeWatchingResult
        }
    }

    fun deleteResumeWatching() {
        deleteAllResumeStateIds()
        com.lagradost.cloudstream3.ui.player.ContinueWatchingCache.forgetAll(
            com.lagradost.cloudstream3.CloudStreamApp.context
        )
        loadResumeWatching()
    }

    fun deleteBookmarks(list: List<SearchResponse>) {
        list.forEach { DataStoreHelper.deleteBookmarkedData(it.id) }
        loadStoredData()
    }

    var repo: APIRepository? = null

    private val _apiName = MutableLiveData<String>()
    val apiName: LiveData<String> = _apiName

    private val _currentAccount = MutableLiveData<DataStoreHelper.Account?>()
    val currentAccount: MutableLiveData<DataStoreHelper.Account?> = _currentAccount

    private val _randomItems = MutableLiveData<List<SearchResponse>?>(null)
    val randomItems: LiveData<List<SearchResponse>?> = _randomItems

    private var currentShuffledList: List<SearchResponse> = listOf()

    private fun autoloadRepo(): APIRepository {
        return APIRepository(apis.withLock { apis.first { it.hasMainPage } })
    }

    private val _availableWatchStatusTypes =
        MutableLiveData<Pair<Set<WatchType>, Set<WatchType>>>()
    val availableWatchStatusTypes: LiveData<Pair<Set<WatchType>, Set<WatchType>>> =
        _availableWatchStatusTypes
    private val _bookmarks = MutableLiveData<Pair<Boolean, List<SearchResponse>>>()
    val bookmarks: LiveData<Pair<Boolean, List<SearchResponse>>> = _bookmarks

    private val _resumeWatching = MutableLiveData<List<SearchResponse>>()
    private val _preview = MutableLiveData<Resource<Pair<Boolean, List<LoadResponse>>>>()
    private val previewResponses = CopyOnWriteArrayList<LoadResponse>()
    private val previewResponsesAdded = mutableSetOf<String>()

    val resumeWatching: LiveData<List<SearchResponse>> = _resumeWatching
    val preview: LiveData<Resource<Pair<Boolean, List<LoadResponse>>>> = _preview

    private fun loadResumeWatching() = viewModelScope.launchSafe {
        val resumeWatchingResult = getResumeWatching()
        if (isLayout(TV) && resumeWatchingResult != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ioSafe {
                // this WILL crash on non tvs, so keep this inside a try catch
                activity?.addProgramsToContinueWatching(resumeWatchingResult)
            }
        }
        resumeWatchingResult?.let {
            _resumeWatching.postValue(it)
        }
    }

    fun loadStoredData(preferredWatchStatus: Set<WatchType>?) = viewModelScope.launchSafe {
        val watchStatusIds = withContext(Dispatchers.IO) {
            getAllWatchStateIds()?.map { id ->
                Pair(id, getResultWatchState(id))
            }
        }?.distinctBy { it.first } ?: return@launchSafe

        val length = WatchType.entries.size
        val currentWatchTypes = mutableSetOf<WatchType>()

        for (watch in watchStatusIds) {
            currentWatchTypes.add(watch.second)
            if (currentWatchTypes.size >= length) {
                break
            }
        }

        currentWatchTypes.remove(WatchType.NONE)

        if (currentWatchTypes.size <= 0) {
            DataStoreHelper.homeBookmarkedList = intArrayOf()
            _availableWatchStatusTypes.postValue(setOf<WatchType>() to setOf())
            _bookmarks.postValue(Pair(false, ArrayList()))
            return@launchSafe
        }

        val watchPrefNotNull = preferredWatchStatus ?: EnumSet.of(currentWatchTypes.first())
        //if (currentWatchTypes.any { watchPrefNotNull.contains(it) }) watchPrefNotNull else listOf(currentWatchTypes.first())

        DataStoreHelper.homeBookmarkedList = watchPrefNotNull.map { it.internalId }.toIntArray()
        _availableWatchStatusTypes.postValue(

            watchPrefNotNull to
                    currentWatchTypes,

            )

        val list = withContext(Dispatchers.IO) {
            watchStatusIds.filter { watchPrefNotNull.contains(it.second) }
                .mapNotNull { getBookmarkedData(it.first) }
                .sortedBy { -it.latestUpdatedTime }
        }
        _bookmarks.postValue(Pair(true, list))
    }

    private var onGoingLoad: Job? = null
    private var isCurrentlyLoadingName: String? = null
    private fun loadAndCancel(api: MainAPI) {
        //println("loaded ${api.name}")
        onGoingLoad?.cancel()
        isCurrentlyLoadingName = api.name
        onGoingLoad = load(api)
    }

    data class ExpandableHomepageList(
        var list: HomePageList,
        var currentPage: Int,
        var hasNext: Boolean,
    )

    private val expandable: MutableMap<String, ExpandableHomepageList> = mutableMapOf()
    private val _page =
        MutableLiveData<Resource<Map<String, ExpandableHomepageList>>>(Resource.Loading())
    val page: LiveData<Resource<Map<String, ExpandableHomepageList>>> = _page

    val lock: MutableSet<String> = mutableSetOf()

    suspend fun expandAndReturn(name: String): ExpandableHomepageList? {
        if (lock.contains(name)) return null
        lock += name

        repo?.apply {
            waitForHomeDelay()

            expandable[name]?.let { current ->
                debugAssert({ !current.hasNext }) {
                    "Expand called when not needed"
                }

                val nextPage = current.currentPage + 1
                val next = getMainPage(nextPage, mainPage.indexOfFirst { it.name == name })
                if (next is Resource.Success) {
                    next.value.filterNotNull().forEach { main ->
                        main.items.forEach { newList ->
                            val key = newList.name
                            expandable[key]?.apply {
                                hasNext = main.hasNext
                                currentPage = nextPage

                                debugWarning({ newList.list.any { outer -> this.list.list.any { it.url == outer.url } } }) {
                                    "Expanded contained an item that was previously already in the list\n${list.name} = ${this.list.list}\n${newList.name} = ${newList.list}"
                                }

                                this.list.list += newList.list
                                this.list.list.distinctBy { it.url } // just to be sure we are not adding the same shit for some reason
                            } ?: debugWarning {
                                "Expanded an item not in main load named $key, current list is ${expandable.keys}"
                            }
                        }
                    }
                } else {
                    current.hasNext = false
                }
            }
            _page.postValue(Resource.Success(expandable))
        }

        lock -= name

        return expandable[name]
    }

    // this is soo over engineered, but idk how I can make it clean without making the main api harder to use :pensive:
    fun expand(name: String) = viewModelScope.launchSafe {
        expandAndReturn(name)
    }

    // returns the amount of items added and modifies current
    private suspend fun updatePreviewResponses(
        current: MutableList<LoadResponse>,
        alreadyAdded: MutableSet<String>,
        shuffledList: List<SearchResponse>,
        size: Int
    ): Int {
        var count = 0

        val addItems = arrayListOf<SearchResponse>()
        for (searchResponse in shuffledList) {
            if (!alreadyAdded.contains(searchResponse.url)) {
                addItems.add(searchResponse)
                previewResponsesAdded.add(searchResponse.url)
                if (++count >= size) {
                    break
                }
            }
        }

        val add = addItems.amap { searchResponse ->
            repo?.load(searchResponse.url)
        }.mapNotNull { if (it != null && it is Resource.Success) it.value else null }
        current.addAll(add)
        return add.size
    }

    private var addJob: Job? = null
    fun loadMoreHomeScrollResponses() {
        addJob = ioSafe {
            updatePreviewResponses(previewResponses, previewResponsesAdded, currentShuffledList, 1)
            _preview.postValue(
                Resource.Success(
                    (previewResponsesAdded.size < currentShuffledList.size) to previewResponses.toList()
                )
            )
        }
    }

    private var previewJob: Job? = null

    private fun populateExpandable(
        pages: List<com.lagradost.cloudstream3.HomePageResponse?>,
        replace: Boolean = false,
    ): List<HomePageList> {
        val addedLists = mutableListOf<HomePageList>()
        synchronized(expandable) {
            if (replace) expandable.clear()
            pages.forEach { home ->
                home?.items?.forEach { list ->
                    val filteredList =
                        context?.filterHomePageListByFilmQuality(list) ?: list
                    expandable[list.name] =
                        ExpandableHomepageList(
                            filteredList.copy(
                                list = CopyOnWriteArrayList(filteredList.list)
                            ),
                            1,
                            home.hasNext,
                        )
                    addedLists.add(filteredList)
                }
            }
        }
        return addedLists
    }

    private fun snapshotExpandable(): Map<String, ExpandableHomepageList> =
        synchronized(expandable) { LinkedHashMap(expandable) }

    private fun showCachedHeroIfAvailable(apiName: String): Boolean {
        val ctx = context ?: return false
        val cachedHero = HomeDiskCache.loadHero(ctx, apiName) ?: return false
        if (cachedHero.items.isEmpty()) return false
        previewResponses.clear()
        previewResponsesAdded.clear()
        previewResponses.addAll(cachedHero.items)
        cachedHero.items.forEach { previewResponsesAdded.add(it.url) }
        HomeDiskCache.preloadHeroImage(ctx, cachedHero.items.firstOrNull())
        _preview.postValue(Resource.Success(true to cachedHero.items.toList()))
        return !cachedHero.isStale
    }

    private fun launchPreviewAndPrefetch(items: List<HomePageList>, apiName: String) {
        previewJob?.cancel()
        // Silently prefetch top 3 cards in the first row so tapping them opens Details in 0ms.
        val topRowCards = items.firstOrNull()?.list?.take(3).orEmpty()
        topRowCards.forEach { card ->
            APIRepository.prefetchCard(card)
        }
        if (items.isEmpty()) {
            previewResponses.clear()
            previewResponsesAdded.clear()
            _preview.postValue(Resource.Failure(false, "No homepage responses"))
            return
        }
        val currentList = items.filter { it.list.isNotEmpty() }
            .flatMap { it.list }
            .distinctBy { it.url }
            .toList()
        if (currentList.isEmpty()) {
            previewResponses.clear()
            previewResponsesAdded.clear()
            _preview.postValue(Resource.Failure(false, "No homepage responses"))
            return
        }
        val filteredAll = context?.filterSearchResultByFilmQuality(currentList) ?: currentList
        // Put already memory-cached items first so hero #1 can resolve in 0ms, then top-row cards, then shuffled rest.
        val cachedUrls = filteredAll.filter { APIRepository.getCachedLoad(apiName, it.url) != null }
        val topRowUrls = topRowCards.map { it.url }.toSet()
        val cachedSet = cachedUrls.map { it.url }.toSet()
        val prioritizedTop = filteredAll.filter { it.url in topRowUrls && it.url !in cachedSet }
        val restShuffled = filteredAll.filter { it.url !in cachedSet && it.url !in topRowUrls }.shuffled()
        val randomItems = cachedUrls + prioritizedTop + restShuffled

        _randomItems.postValue(randomItems)
        currentShuffledList = randomItems

        // Render cached hero banner immediately on frame 1; skip network refetch if still fresh.
        val heroIsFresh = if (previewResponses.isEmpty()) {
            showCachedHeroIfAvailable(apiName)
        } else {
            val cachedHero = context?.let { HomeDiskCache.loadHero(it, apiName) }
            cachedHero != null && !cachedHero.isStale
        }
        if (heroIsFresh) return

        val activeRepo = repo ?: return
        val targets = randomItems.take(3)
        if (targets.isEmpty()) return

        val keepExisting = previewResponses.isNotEmpty()
        previewJob = ioSafe {
            val freshLoaded = CopyOnWriteArrayList<LoadResponse>()
            val postedFirst = java.util.concurrent.atomic.AtomicBoolean(false)
            kotlinx.coroutines.coroutineScope {
                targets.forEach { card ->
                    launch {
                        val res = runCatching { activeRepo.load(card.url) }.getOrNull()
                        val loaded = (res as? Resource.Success)?.value ?: return@launch
                        freshLoaded.add(loaded)
                        if (postedFirst.compareAndSet(false, true)) {
                            HomeDiskCache.preloadHeroImage(context, loaded)
                            // Replace placeholder/stale hero immediately as soon as the FIRST item arrives!
                            previewResponses.clear()
                            previewResponsesAdded.clear()
                            previewResponses.add(loaded)
                            previewResponsesAdded.add(loaded.url)
                            _preview.postValue(
                                Resource.Success(
                                    (previewResponsesAdded.size < currentShuffledList.size) to previewResponses.toList()
                                )
                            )
                        } else {
                            if (previewResponsesAdded.add(loaded.url)) {
                                previewResponses.add(loaded)
                                _preview.postValue(
                                    Resource.Success(
                                        (previewResponsesAdded.size < currentShuffledList.size) to previewResponses.toList()
                                    )
                                )
                            }
                        }
                    }
                }
            }
            if (freshLoaded.isNotEmpty()) {
                context?.let { ctx ->
                    HomeDiskCache.saveHero(ctx, apiName, freshLoaded.toList())
                }
            } else if (!keepExisting && previewResponses.isEmpty()) {
                _preview.postValue(Resource.Failure(false, "No homepage responses"))
            }
        }
    }

    @Volatile
    private var earlyDiskCacheApiName: String? = null

    private fun load(api: MainAPI): Job = ioSafe {
        earlyDiskCacheApiName = null
        val currentRepo = APIRepository(api)
        repo = currentRepo

        _apiName.postValue(currentRepo.name)
        _randomItems.postValue(listOf())

        if (!currentRepo.hasMainPage) {
            _page.postValue(Resource.Success(emptyMap()))
            _preview.postValue(Resource.Failure(false, "No homepage"))
            return@ioSafe
        }

        // cancel previous preview work as that is no longer relevant
        addJob?.cancel()
        previewJob?.cancel()

        // 1. Instant stale-while-revalidate render from memory or persistent disk cache.
        val cachedHome = APIRepository.getCachedHomePage(currentRepo.name)
        val showedCached = if (cachedHome != null && cachedHome.pages.isNotEmpty()) {
            val cachedItems = populateExpandable(cachedHome.pages, replace = true)
            if (cachedItems.isNotEmpty()) {
                _page.postValue(Resource.Success(snapshotExpandable()))
                launchPreviewAndPrefetch(cachedItems, currentRepo.name)
                true
            } else {
                false
            }
        } else {
            false
        }

        if (!showedCached) {
            synchronized(expandable) { expandable.clear() }
            previewResponses.clear()
            previewResponsesAdded.clear()
            _page.postValue(Resource.Loading())
            if (!showCachedHeroIfAvailable(currentRepo.name)) {
                _preview.postValue(Resource.Loading())
            }
        } else if (!cachedHome!!.isStale) {
            // Fresh cache already displayed — no unnecessary network wait!
            isCurrentlyLoadingName = null
            return@ioSafe
        }

        // 2. Fetch fresh homepage with progressive row streaming so row 1 appears immediately.
        var streamedAnyRow = false
        val onRowLoaded: ((com.lagradost.cloudstream3.HomePageResponse) -> Unit)? = if (!showedCached) {
            { row ->
                if (row.items.isNotEmpty()) {
                    streamedAnyRow = true
                    populateExpandable(listOf(row), replace = false)
                    _page.postValue(Resource.Success(snapshotExpandable()))
                }
            }
        } else {
            null
        }

        when (val data = currentRepo.getMainPage(
            page = 1,
            nameIndex = null,
            forceRefresh = showedCached,
            onRowLoaded = onRowLoaded,
        )) {
            is Resource.Success -> {
                try {
                    val freshItems = if (data.value.any { it != null }) {
                        populateExpandable(data.value, replace = true)
                    } else {
                        emptyList()
                    }
                    if (freshItems.isNotEmpty()) {
                        _page.postValue(Resource.Success(snapshotExpandable()))
                        launchPreviewAndPrefetch(freshItems, currentRepo.name)
                    } else if (!showedCached && !streamedAnyRow) {
                        _page.postValue(Resource.Success(snapshotExpandable()))
                        _preview.postValue(Resource.Failure(false, "No homepage responses"))
                    }
                } catch (e: Exception) {
                    _randomItems.postValue(emptyList())
                    logError(e)
                }
            }

            is Resource.Failure -> {
                // Keep cached/streamed rows on screen instead of blanking out on transient network errors.
                if (!showedCached && !streamedAnyRow) {
                    @Suppress("UNNECESSARY_NOT_NULL_ASSERTION")
                    _page.postValue(data!!)
                    @Suppress("UNNECESSARY_NOT_NULL_ASSERTION")
                    _preview.postValue(data!!)
                }
            }

            else -> Unit
        }
        isCurrentlyLoadingName = null
    }

    @Volatile
    private var lastSilentRefreshMs: Long = 0L
    private var silentRefreshJob: Job? = null

    /**
     * Silently refreshes the active Home extension's cached rows and hero banners in the
     * background while the user is on a detail page or watching a video in the player.
     * Cold starts still read instantly from [HomeDiskCache].
     */
    fun refreshHomeCacheInBackground(delayMs: Long = 2_500L) {
        val apiName = DataStoreHelper.currentHomePage ?: return
        if (apiName == noneApi.name || apiName == randomApi.name) return
        val now = System.currentTimeMillis()
        if (now - lastSilentRefreshMs < HomeDiskCache.STALE_AFTER_MS) return
        if (silentRefreshJob?.isActive == true) return
        val api = getApiFromNameNull(apiName) ?: return
        if (!api.hasMainPage) return

        silentRefreshJob = ioSafe {
            try {
                if (delayMs > 0L) kotlinx.coroutines.delay(delayMs)
                val cachedHome = APIRepository.getCachedHomePage(apiName)
                val cachedHero = context?.let { HomeDiskCache.loadHero(it, apiName) }
                // Refresh if either rows or hero cache is missing or stale.
                val needsRefresh = cachedHome == null || cachedHome.isStale || cachedHero == null || cachedHero.isStale
                if (!needsRefresh) return@ioSafe
                if (DataStoreHelper.currentHomePage != apiName) return@ioSafe

                lastSilentRefreshMs = System.currentTimeMillis()
                val bgRepo = APIRepository(api)
                val res = bgRepo.getMainPage(page = 1, nameIndex = null, forceRefresh = true)
                if (res is Resource.Success) {
                    val freshRows = res.value.filterNotNull().flatMap { it.items }.filter { it.list.isNotEmpty() }
                    if (freshRows.isEmpty()) return@ioSafe

                    // Also refresh hero banner cache silently (up to 3 items in parallel).
                    val candidates = freshRows.flatMap { it.list }.distinctBy { it.url }
                    val filtered = context?.filterSearchResultByFilmQuality(candidates) ?: candidates
                    val targets = filtered.take(3)
                    if (targets.isNotEmpty()) {
                        val loadedHeroes = CopyOnWriteArrayList<LoadResponse>()
                        kotlinx.coroutines.coroutineScope {
                            targets.forEach { card ->
                                launch {
                                    val loadRes = runCatching { bgRepo.load(card.url) }.getOrNull()
                                    val hero = (loadRes as? Resource.Success)?.value ?: return@launch
                                    loadedHeroes.add(hero)
                                }
                            }
                        }
                        if (loadedHeroes.isNotEmpty()) {
                            context?.let { ctx ->
                                HomeDiskCache.saveHero(ctx, apiName, loadedHeroes.toList())
                                HomeDiskCache.preloadHeroImage(ctx, loadedHeroes.firstOrNull())
                            }
                        }
                    }

                    // If this HomeViewModel is still on the same extension, update live state silently too.
                    if (DataStoreHelper.currentHomePage == apiName && (_apiName.value == null || _apiName.value == apiName)) {
                        val updated = populateExpandable(res.value, replace = true)
                        if (updated.isNotEmpty()) {
                            _page.postValue(Resource.Success(snapshotExpandable()))
                        }
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    fun click(callback: SearchClickCallback) {
        if (callback.action != SEARCH_ACTION_FOCUSED) {
            SearchHelper.handleSearchClickCallback(callback)
        }
    }

    private val _popup = MutableLiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?>(null)
    val popup: LiveData<Pair<ExpandableHomepageList, (() -> Unit)?>?> = _popup

    fun popup(list: ExpandableHomepageList?, deleteCallback: (() -> Unit)? = null) {
        if (list == null)
            _popup.postValue(null)
        else
            _popup.postValue(list to deleteCallback)
    }

    private fun bookmarksUpdated(unused: Boolean) {
        reloadStored()
    }

    private fun afterPluginsLoaded(forceReload: Boolean) {
        loadAndCancel(DataStoreHelper.currentHomePage, forceReload)
    }

    private fun afterMainPluginsLoaded(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, false)
    }

    private fun reloadHome(unused: Boolean = false) {
        loadAndCancel(DataStoreHelper.currentHomePage, true)
    }

    private fun reloadAccount(unused: Boolean = false) {
        _currentAccount.postValue(
            getCurrentAccount()
        )
    }

    init {
        MainActivity.bookmarksUpdatedEvent += ::bookmarksUpdated
        MainActivity.afterPluginsLoadedEvent += ::afterPluginsLoaded
        MainActivity.mainPluginsLoadedEvent += ::afterMainPluginsLoaded
        MainActivity.reloadHomeEvent += ::reloadHome
        MainActivity.reloadAccountEvent += ::reloadAccount
    }

    override fun onCleared() {
        MainActivity.bookmarksUpdatedEvent -= ::bookmarksUpdated
        MainActivity.afterPluginsLoadedEvent -= ::afterPluginsLoaded
        MainActivity.mainPluginsLoadedEvent -= ::afterMainPluginsLoaded
        MainActivity.reloadHomeEvent -= ::reloadHome
        MainActivity.reloadAccountEvent -= ::reloadAccount
        super.onCleared()
    }

    fun queryTextSubmit(query: String) {
        QuickSearchFragment.pushSearch(
            query,
            repo?.name?.let { arrayOf(it) })
    }

    fun queryTextChange(newText: String) {
        // do nothing
    }

    fun loadStoredData() {
        val list = EnumSet.noneOf(WatchType::class.java)
        DataStoreHelper.homeBookmarkedList.map { WatchType.fromInternalId(it) }.let {
            list.addAll(it)
        }
        loadStoredData(list)
    }

    fun reloadStored() {
        loadResumeWatching()
        loadStoredData()
    }

    fun click(load: LoadClickCallback) {
        loadResult(load.response.url, load.response.apiName, load.response.name, load.action)
    }

    // only save the key if it is from UI, as we don't want internal functions changing the setting
    fun loadAndCancel(
        preferredApiName: String?,
        forceReload: Boolean = true,
        fromUI: Boolean = false
    ) =
        ioSafe {
            //println("trying to load $preferredApiName")
            // Since plugins are loaded in stages this function can get called multiple times.
            // The issue with this is that the homepage may be fetched multiple times while the first request is loading
            // api?.let { expandable[it.name]?.list?.list?.isNotEmpty() } == true
            val currentPage = page.value

            // if we don't need to reload and we have a valid homepage or currently loading the same thing then return
            val currentLoading = isCurrentlyLoadingName
            if (!forceReload &&
                earlyDiskCacheApiName == null &&
                (currentPage is Resource.Success && currentPage.value.isNotEmpty() || (currentLoading != null && currentLoading == preferredApiName))
            ) {
                return@ioSafe
            }

            val api = getApiFromNameNull(preferredApiName)
            if (preferredApiName == noneApi.name) {
                // just set to random
                if (fromUI) DataStoreHelper.currentHomePage = noneApi.name
                loadAndCancel(noneApi)
            } else if (preferredApiName == randomApi.name) {
                // randomize the api, if none exist like if not loaded or not installed
                // then use nothing
                val validAPIs = context?.filterProviderByPreferredMedia()
                if (validAPIs.isNullOrEmpty()) {
                    loadAndCancel(noneApi)
                } else {
                    val apiRandom = validAPIs.random()
                    loadAndCancel(apiRandom)
                    if (fromUI) DataStoreHelper.currentHomePage = apiRandom.name
                }
            } else if (api == null) {
                // API is not found aka not loaded or removed, post the loading
                // progress if waiting for plugins, otherwise nothing
                if (PluginManager.loadedOnlinePlugins || PluginManager.isSafeMode()) {
                    loadAndCancel(noneApi)
                } else {
                    // Instant cold-start render: show cached Home rows & hero banner BEFORE plugin dex finishes loading!
                    val cachedShown = if (!preferredApiName.isNullOrBlank()) {
                        val cachedHome = APIRepository.getCachedHomePage(preferredApiName)
                        val rowsOk = if (cachedHome != null && cachedHome.pages.isNotEmpty()) {
                            val cachedItems = populateExpandable(cachedHome.pages, replace = true)
                            if (cachedItems.isNotEmpty()) {
                                earlyDiskCacheApiName = preferredApiName
                                _apiName.postValue(preferredApiName)
                                _page.postValue(Resource.Success(snapshotExpandable()))
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }
                        if (rowsOk) {
                            showCachedHeroIfAvailable(preferredApiName)
                        }
                        rowsOk
                    } else {
                        false
                    }
                    if (!cachedShown) {
                        _page.postValue(Resource.Loading())
                        if (preferredApiName != null)
                            _apiName.postValue(preferredApiName)
                    }
                }
            } else {
                // if the api is found, then set it to it and save key
                if (fromUI) DataStoreHelper.currentHomePage = api.name
                loadAndCancel(api)
            }
            reloadAccount()
        }
}