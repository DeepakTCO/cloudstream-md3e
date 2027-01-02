package com.lagradost.cloudstream3.ui.search

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeys
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKey
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.debugAssert
import com.lagradost.cloudstream3.mvvm.debugWarning
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.DataStoreHelper.currentAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


data class ExpandableSearchList(
    var list: List<SearchResponse>, var currentPage: Int, var hasNext: Boolean,
)

const val SEARCH_HISTORY_KEY = "search_history"

class SearchViewModel : ViewModel() {
    private val _searchResponse: MutableLiveData<Resource<ExpandableSearchList>> =
        MutableLiveData()
    val searchResponse: LiveData<Resource<ExpandableSearchList>> get() = _searchResponse

    private val _currentSearch: MutableLiveData<Map<String, ExpandableSearchList>> =
        MutableLiveData()
    val currentSearch: LiveData<Map<String, ExpandableSearchList>> get() = _currentSearch

    private val _currentHistory: MutableLiveData<List<SearchHistoryItem>> = MutableLiveData()
    val currentHistory: LiveData<List<SearchHistoryItem>> get() = _currentHistory

    private val _searchSuggestions: MutableLiveData<List<String>> = MutableLiveData()
    val searchSuggestions: LiveData<List<String>> get() = _searchSuggestions

    private var suggestionJob: Job? = null

    private var repos = apis.withLock { apis.map { APIRepository(it) } }

    fun clearSearch() {
        _searchResponse.postValue(Resource.Success(ExpandableSearchList(emptyList(), 0, false)))
        _currentSearch.postValue(emptyMap())
        expandableSearches.clear()
    }

    var lastQuery: String? = null

    /** Save which providers can searched again and which search result page they are on.
     * Maps provider name to search list.
     * @see [HomeViewModel.expandable] */
    private val expandableSearches: MutableMap<String, ExpandableSearchList> =
        java.util.concurrent.ConcurrentHashMap()

    private var currentSearchIndex = 0
    private var onGoingSearch: Job? = null

    fun reloadRepos() {
        repos = apis.withLock { apis.map { APIRepository(it) } }
    }

    fun searchAndCancel(
        query: String,
        providersActive: Set<String> = setOf(),
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) {
        currentSearchIndex++
        onGoingSearch?.cancel()
        onGoingSearch = search(query, providersActive, ignoreSettings, isQuickSearch)
    }

    fun updateHistory() = ioSafe {
        val items = getKeys("$currentAccount/$SEARCH_HISTORY_KEY")?.mapNotNull {
            getKey<SearchHistoryItem>(it)
        }?.sortedByDescending { it.searchedAt } ?: emptyList()
        _currentHistory.postValue(items)
    }

    /**
     * Fetches search suggestions with debouncing.
     * Waits 300ms before making the API call to avoid too many requests.
     * 
     * @param query The search query to get suggestions for
     */
    fun fetchSuggestions(query: String) {
        suggestionJob?.cancel()

        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _searchSuggestions.postValue(emptyList())
            return
        }

        suggestionJob = ioSafe {
            delay(250) // Debounce
            val localHistory = getKeys("$currentAccount/$SEARCH_HISTORY_KEY")?.mapNotNull {
                getKey<SearchHistoryItem>(it)?.searchText
            }?.filter {
                com.lagradost.cloudstream4.search.FuzzySearch.score(trimmed, it) >= 60
            }?.sortedByDescending {
                com.lagradost.cloudstream4.search.FuzzySearch.score(trimmed, it)
            }?.take(3).orEmpty()

            val remoteSuggestions = SearchSuggestionApi.getSuggestions(trimmed)
            val merged = (remoteSuggestions + localHistory)
                .distinctBy { it.lowercase() }
                .sortedByDescending {
                    com.lagradost.cloudstream4.search.FuzzySearch.score(trimmed, it)
                }
                .take(10)
            _searchSuggestions.postValue(merged)
        }
    }

    /**
     * Clears the current search suggestions.
     */
    fun clearSuggestions() {
        suggestionJob?.cancel()
        _searchSuggestions.postValue(emptyList())
    }

    private val lock: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // ExpandableHomepageList because the home adapter is reused in the search fragment
    suspend fun expandAndReturn(name: String): HomeViewModel.ExpandableHomepageList? {
        if (!lock.add(name)) return null
        val query = lastQuery ?: run {
            lock -= name
            return null
        }
        val repo = repos.find { it.name == name } ?: run {
            lock -= name
            return null
        }

        expandableSearches[name]?.let { current ->
            debugAssert({ !current.hasNext }) {
                "Expand called when not needed"
            }

            val nextPage = current.currentPage + 1
            val next = repo.search(query, nextPage)
            if (next is Resource.Success) {
                val nextValue = next.value
                expandableSearches[name]?.apply {
                    this.hasNext = nextValue.hasNext
                    this.currentPage = nextPage

                    debugWarning({ nextValue.items.any { outer -> this.list.any { it.url == outer.url } } }) {
                        "Expanded search contained an item that was previously already in the list.\nQuery = $query, ${nextValue.items} = ${this.list}"
                    }

                    // just to be sure we are not adding the same shit for some reason
                    // Avoids weird behavior in the recyclerview by recreating the list
                    this.list = (this.list + nextValue.items).distinctBy { it.url }
                } ?: debugWarning {
                    "Expanded an item not in search load named $name, current list is ${expandableSearches.keys}"
                }
            } else {
                current.hasNext = false
            }

            val snapshot = LinkedHashMap(expandableSearches)
            _searchResponse.postValue(Resource.Success(bundleSearch(snapshot)))
            _currentSearch.postValue(snapshot)
        }

        lock -= name

        val item = expandableSearches[name] ?: return null
        return HomeViewModel.ExpandableHomepageList(
            HomePageList(name, item.list),
            item.currentPage,
            item.hasNext
        )
    }

    private fun bundleSearch(lists: MutableMap<String, ExpandableSearchList>): ExpandableSearchList {
        if (lists.size == 1) {
            return lists.values.first()
        }

        val list = ArrayList<SearchResponse>()
        val nestedList =
            lists.map { it.value.list }

        // I do it this way to move the relevant search results to the top
        var index = 0
        while (true) {
            var added = 0
            for (sublist in nestedList) {
                if (sublist.size > index) {
                    list.add(sublist[index])
                    added++
                }
            }
            if (added == 0) break
            index++
        }

        return ExpandableSearchList(list, 1, false)
    }

    private fun search(
        query: String,
        providersActive: Set<String>,
        ignoreSettings: Boolean = false,
        isQuickSearch: Boolean = false,
    ) =
        viewModelScope.launchSafe {
            val currentIndex = currentSearchIndex
            if (query.length <= 1) {
                clearSearch()
                return@launchSafe
            }

            _searchResponse.postValue(Resource.Loading())
            _currentSearch.postValue(emptyMap())
            expandableSearches.clear()

            lastQuery = query

            withContext(Dispatchers.IO) { // This interrupts UI otherwise
                if (!isQuickSearch) {
                    val key = query.hashCode().toString()
                    setKey(
                        "$currentAccount/$SEARCH_HISTORY_KEY",
                        key,
                        SearchHistoryItem(
                            searchedAt = System.currentTimeMillis(),
                            searchText = query,
                            type = emptyList(), // TODO implement tv type
                            key = key,
                        )
                    )
                }

                // Resolve a typo-corrected title in parallel (e.g. "infinyty war" -> "Avengers: Infinity War")
                // so providers that miss the raw typo immediately retry with the best matching title.
                val correctionDeferred = async {
                    SearchSuggestionApi.findBestTitleCorrection(query)
                }

                // Bound concurrent provider searches so MegaRepo doesn't saturate CPU/GC/OkHttp.
                val searchLimiter = kotlinx.coroutines.sync.Semaphore(6)
                val targetRepos = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }
                val emptyRepos = java.util.Collections.synchronizedList(mutableListOf<APIRepository>())

                targetRepos.amap { a -> // Parallel (bounded)
                    searchLimiter.acquire()
                    try {
                        if (currentSearchIndex != currentIndex) return@amap
                        val search = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                        if (currentSearchIndex != currentIndex) return@amap
                        val items = (search as? Resource.Success)?.value?.items.orEmpty()
                        if (items.isNotEmpty()) {
                            val ranked = items.sortedByDescending {
                                com.lagradost.cloudstream4.search.FuzzySearch.score(query, it.name)
                            }
                            expandableSearches[a.name] =
                                ExpandableSearchList(ranked, 1, (search as Resource.Success).value.hasNext)
                            _currentSearch.postValue(LinkedHashMap(expandableSearches))
                        } else {
                            emptyRepos.add(a)
                        }
                    } finally {
                        searchLimiter.release()
                    }
                }

                if (currentSearchIndex != currentIndex) return@withContext

                // Retry any provider that returned 0 hits with the fuzzy-corrected title.
                val bestCorrection = correctionDeferred.await()
                if (bestCorrection != null && emptyRepos.isNotEmpty()) {
                    // Also handle queries that returned only irrelevant weak hits.
                    emptyRepos.toList().amap { a ->
                        searchLimiter.acquire()
                        try {
                            if (currentSearchIndex != currentIndex) return@amap
                            val retry = if (isQuickSearch) a.quickSearch(bestCorrection) else a.search(bestCorrection, 1)
                            if (currentSearchIndex != currentIndex) return@amap
                            val items = (retry as? Resource.Success)?.value?.items.orEmpty()
                            if (items.isNotEmpty()) {
                                val ranked = items.sortedByDescending {
                                    maxOf(
                                        com.lagradost.cloudstream4.search.FuzzySearch.score(query, it.name),
                                        com.lagradost.cloudstream4.search.FuzzySearch.score(bestCorrection, it.name),
                                    )
                                }
                                expandableSearches[a.name] =
                                    ExpandableSearchList(ranked, 1, (retry as Resource.Success).value.hasNext)
                                _currentSearch.postValue(LinkedHashMap(expandableSearches))
                            }
                        } finally {
                            searchLimiter.release()
                        }
                    }
                }

                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug

                val snapshot = LinkedHashMap(expandableSearches)
                _currentSearch.postValue(snapshot)
                val list = bundleSearch(snapshot)

                _searchResponse.postValue(Resource.Success(list))
            }
        }
}
