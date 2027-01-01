package com.lagradost.cloudstream3.ui

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.APIHolder.unixTimeMS
import com.lagradost.cloudstream3.CloudStreamApp.Companion.context
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainActivity.Companion.afterPluginsLoadedEvent
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.fixUrl
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.ui.home.HomeDiskCache
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

class APIRepository(val api: MainAPI) {
    companion object {
        // Sane per-operation timeouts so hung extensions never freeze screens for 2 minutes.
        private const val DEFAULT_TIMEOUT = 45_000L
        private const val DEFAULT_LOAD_TIMEOUT_MS = 20_000L
        private const val DEFAULT_SEARCH_TIMEOUT_MS = 18_000L
        private const val DEFAULT_MAIN_PAGE_TIMEOUT_MS = 25_000L
        private const val DEFAULT_LOAD_LINKS_TIMEOUT_MS = 45_000L
        private const val MAX_TIMEOUT = 4 * 120_000L
        private const val MIN_TIMEOUT = 5_000L

        var dubStatusActive = HashSet<DubStatus>()

        val noneApi = object : MainAPI() {
            override var name = "None"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }
        val randomApi = object : MainAPI() {
            override var name = "Random"
            override val supportedTypes = emptySet<TvType>()
            override var lang = ""
        }

        fun isInvalidData(data: String): Boolean {
            return data.isEmpty() || data == "[]" || data == "about:blank"
        }

        data class SavedLoadResponse(
            val unixTime: Long,
            val response: LoadResponse,
            val hash: Pair<String, String>
        )

        data class CachedLoadEntry(
            val response: LoadResponse,
            val isStale: Boolean,
        )

        private val cache = atomicListOf<SavedLoadResponse>()
        private val inFlightLoads = ConcurrentHashMap<Pair<String, String>, Deferred<LoadResponse>>()
        private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val prefetchSemaphore = Semaphore(2)
        private val lastPrefetchAtMs = ConcurrentHashMap<Pair<String, String>, Long>()
        private const val PREFETCH_DEDUPE_MS = 45_000L

        private data class SavedHomePage(
            val unixTime: Long,
            val pages: List<HomePageResponse?>,
        )
        private val homePageCache = ConcurrentHashMap<String, SavedHomePage>()

        init {
            afterPluginsLoadedEvent += { forceReload ->
                if (forceReload) {
                    cache.clear()
                    homePageCache.clear()
                    lastPrefetchAtMs.clear()
                    context?.let { HomeDiskCache.clearAll(it) }
                }
            }
        }

        private var cacheIndex: Int = 0
        const val CACHE_SIZE = 200
        private const val LOAD_CACHE_TTL_SEC = 60L * 30L // 30 minutes fresh
        private const val LOAD_STALE_MAX_SEC = 60L * 60L * 6L // 6 hours stale-while-revalidate
        private const val HOME_CACHE_TTL_SEC = 60L * 15L // 15 minutes
        private const val PER_HOME_ROW_TIMEOUT_MS = 8_000L
        private const val MAX_SEQUENTIAL_ROW_DELAY_MS = 250L

        fun getTimeout(desired: Long?, fallback: Long = DEFAULT_TIMEOUT): Long {
            return (desired ?: fallback).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT)
        }

        /** Returns a fresh or stale cached [LoadResponse] for instant 0ms details rendering. */
        fun getCachedLoad(apiName: String, url: String): CachedLoadEntry? {
            if (apiName.isBlank() || isInvalidData(url)) return null
            val api = getApiFromNameNull(apiName)
            val fixedUrl = api?.fixUrl(url) ?: url
            val lookingForHash = Pair(apiName, fixedUrl)
            val now = unixTime
            return cache.withLock {
                var found: CachedLoadEntry? = null
                for (item in cache) {
                    if (item.hash == lookingForHash) {
                        val age = now - item.unixTime
                        if (age <= LOAD_STALE_MAX_SEC) {
                            found = CachedLoadEntry(item.response, isStale = age >= LOAD_CACHE_TTL_SEC)
                        }
                        break
                    }
                }
                found
            }
        }

        /** Returns cached Home rows (memory first, then persistent disk cache) for instant rendering. */
        fun getCachedHomePage(apiName: String): HomeDiskCache.LoadedHomeEntry? {
            val homeKey = "$apiName#1#-1"
            homePageCache[homeKey]?.let { saved ->
                val nonNull = saved.pages.filterNotNull().filter { it.items.isNotEmpty() }
                if (nonNull.isNotEmpty()) {
                    val ageSec = unixTime - saved.unixTime
                    return HomeDiskCache.LoadedHomeEntry(
                        pages = nonNull,
                        savedAtMs = saved.unixTime * 1000L,
                        isStale = ageSec >= HOME_CACHE_TTL_SEC,
                    )
                }
            }
            return context?.let { HomeDiskCache.load(it, apiName) }
        }

        /**
         * Silently prefetches a card's details page (e.g. on finger-down or top home row).
         * Shares the singleflight map with [load] so tapping the card joins the in-flight request.
         */
        fun prefetchCard(card: SearchResponse?) {
            if (card == null || isInvalidData(card.url)) return
            prefetchCard(card.apiName, card.url)
        }

        fun prefetchCard(apiName: String?, url: String?) {
            if (apiName.isNullOrBlank() || url.isNullOrBlank() || isInvalidData(url)) return
            val api = getApiFromNameNull(apiName) ?: return
            val fixedUrl = api.fixUrl(url)
            val key = Pair(api.name, fixedUrl)

            // Skip if freshly cached or already in flight / recently prefetched.
            val existing = getCachedLoad(api.name, fixedUrl)
            if (existing != null && !existing.isStale) return
            if (inFlightLoads.containsKey(key)) return
            val nowMs = System.currentTimeMillis()
            val prevMs = lastPrefetchAtMs[key]
            if (prevMs != null && nowMs - prevMs < PREFETCH_DEDUPE_MS) return
            lastPrefetchAtMs[key] = nowMs

            prefetchScope.launch {
                prefetchSemaphore.withPermit {
                    runCatching { APIRepository(api).load(fixedUrl, forceRefresh = false) }
                }
            }
        }
    }

    val hasMainPage = api.hasMainPage
    val providerType = api.providerType
    val name = api.name
    val mainUrl = api.mainUrl
    val mainPage = api.mainPage
    val hasQuickSearch = api.hasQuickSearch
    val vpnStatus = api.vpnStatus

    suspend fun load(url: String, forceRefresh: Boolean = false): Resource<LoadResponse> {
        return safeApiCall {
            withTimeout(getTimeout(api.loadTimeoutMs, DEFAULT_LOAD_TIMEOUT_MS)) {
                if (isInvalidData(url)) throw ErrorLoadingException()
                val fixedUrl = api.fixUrl(url)
                val lookingForHash = Pair(api.name, fixedUrl)

                if (!forceRefresh) {
                    val cached = cache.withLock {
                        var found: LoadResponse? = null
                        for (item in cache) {
                            if (item.hash == lookingForHash && (unixTime - item.unixTime) < LOAD_CACHE_TTL_SEC) {
                                found = item.response
                                break
                            }
                        }
                        found
                    }
                    if (cached != null) return@withTimeout cached
                }

                // Singleflight: if another caller (e.g. tap prefetch) is already loading this exact URL,
                // join that request instead of issuing a duplicate network round-trip.
                val deferred = inFlightLoads.computeIfAbsent(lookingForHash) {
                    prefetchScope.async {
                        try {
                            api.load(fixedUrl)?.also { response ->
                                // Remove all blank tags as early as possible
                                response.tags = response.tags?.filter { it.isNotBlank() }
                                val add = SavedLoadResponse(unixTime, response, lookingForHash)

                                cache.withLock {
                                    val existingIdx = cache.indexOfFirst { it.hash == lookingForHash }
                                    if (existingIdx >= 0) {
                                        cache[existingIdx] = add
                                    } else if (cache.size >= CACHE_SIZE) {
                                        cache[cacheIndex % CACHE_SIZE] = add // rolling cache
                                        cacheIndex = (cacheIndex + 1) % CACHE_SIZE
                                    } else {
                                        cache.add(add)
                                    }
                                }
                            } ?: throw ErrorLoadingException()
                        } finally {
                            inFlightLoads.remove(lookingForHash)
                        }
                    }
                }
                deferred.await()
            }
        }
    }

    suspend fun search(query: String, page: Int): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return safeApiCall {
            withTimeout(getTimeout(api.searchTimeoutMs, DEFAULT_SEARCH_TIMEOUT_MS)) {
                (api.search(query, page)
                    ?: throw ErrorLoadingException())
            }
        }
    }

    suspend fun quickSearch(query: String): Resource<SearchResponseList> {
        if (query.isEmpty())
            return Resource.Success(newSearchResponseList(emptyList()))

        return safeApiCall {
            withTimeout(getTimeout(api.quickSearchTimeoutMs, DEFAULT_SEARCH_TIMEOUT_MS)) {
                newSearchResponseList(
                    api.quickSearch(query) ?: throw ErrorLoadingException(),
                    false
                )
            }
        }
    }

    suspend fun waitForHomeDelay() {
        val delta = api.sequentialMainPageScrollDelay.coerceAtMost(MAX_SEQUENTIAL_ROW_DELAY_MS) +
            api.lastHomepageRequest - unixTimeMS
        if (delta < 0) return
        delay(delta)
    }

    suspend fun getMainPage(
        page: Int,
        nameIndex: Int? = null,
        forceRefresh: Boolean = false,
        onRowLoaded: ((HomePageResponse) -> Unit)? = null,
    ): Resource<List<HomePageResponse?>> {
        val homeKey = "${api.name}#$page#${nameIndex ?: -1}"
        if (page == 1 && nameIndex == null && !forceRefresh) {
            homePageCache[homeKey]?.let { saved ->
                if ((unixTime - saved.unixTime) < HOME_CACHE_TTL_SEC && saved.pages.any { it != null }) {
                    return Resource.Success(saved.pages)
                }
            }
        }
        return safeApiCall {
            withTimeout(getTimeout(api.getMainPageTimeoutMs, DEFAULT_MAIN_PAGE_TIMEOUT_MS)) {
                api.lastHomepageRequest = unixTimeMS

                val result = nameIndex?.let { api.mainPage.getOrNull(it) }?.let { data ->
                    val single = runCatching {
                        api.getMainPage(
                            page,
                            MainPageRequest(data.name, data.data, data.horizontalImages)
                        )
                    }.getOrNull()
                    if (single != null) onRowLoaded?.invoke(single)
                    listOf(single)
                } ?: run {
                    if (api.sequentialMainPage) {
                        var first = true
                        api.mainPage.map { data ->
                            if (!first) // dont want to sleep on first request
                                delay(api.sequentialMainPageDelay.coerceAtMost(MAX_SEQUENTIAL_ROW_DELAY_MS))
                            first = false

                            withTimeoutOrNull(PER_HOME_ROW_TIMEOUT_MS) {
                                runCatching {
                                    api.getMainPage(
                                        page,
                                        MainPageRequest(data.name, data.data, data.horizontalImages)
                                    )
                                }.getOrNull()
                            }?.also { row -> onRowLoaded?.invoke(row) }
                        }
                    } else {
                        with(CoroutineScope(coroutineContext)) {
                            api.mainPage.map { data ->
                                async {
                                    // Isolate slow/failing rows so one stalled catalog never blocks the Home screen.
                                    withTimeoutOrNull(PER_HOME_ROW_TIMEOUT_MS) {
                                        runCatching {
                                            api.getMainPage(
                                                page,
                                                MainPageRequest(data.name, data.data, data.horizontalImages)
                                            )
                                        }.getOrNull()
                                    }?.also { row -> onRowLoaded?.invoke(row) }
                                }
                            }.map { it.await() }
                        }
                    }
                }
                if (page == 1 && nameIndex == null && result.any { it != null }) {
                    homePageCache[homeKey] = SavedHomePage(unixTime, result)
                    context?.let { HomeDiskCache.save(it, api.name, result) }
                }
                result
            }
        }
    }

    suspend fun extractorVerifierJob(extractorData: String?) {
        safeApiCall {
            api.extractorVerifierJob(extractorData)
        }
    }

    suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (isInvalidData(data)) return false // this makes providers cleaner
        return try {
            withTimeout(getTimeout(api.loadLinksTimeoutMs, DEFAULT_LOAD_LINKS_TIMEOUT_MS)) {
                api.loadLinks(data, isCasting, subtitleCallback, callback)
            }
        } catch (throwable: Throwable) {
            logError(throwable)
            return false
        }
    }
}
