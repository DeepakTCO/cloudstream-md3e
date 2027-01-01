package com.lagradost.cloudstream3.ui.player

import android.util.Log
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.settings.sources.SourceLoadCoordinatorRegistry
import com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
import com.lagradost.cloudstream3.utils.Coroutines.ioSafe
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.videoskip.SkipAPI
import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.annotations.Contract
import java.util.concurrent.ConcurrentHashMap

typealias VideoLink = Pair<ExtractorLink?, ExtractorUri?>

data class GeneratorState(
    val meta: Any?,
    val nextMeta: Any?,
    val allMeta: List<*>?,
    val response: LoadResponse?,
    val index: Int,
    val id: Int?,
)

data class DisplayLink(
    val link: VideoLink,
    // If the link should be displayed and used by the player
    val shouldUseLink: Boolean,
    val priority: Int
)

/** Immutable state of all current links relevant to displaying the video */
// @MustUseReturnValues
// @Immutable
data class VideoState(
    val subtitles: PersistentSet<SubtitleData> = persistentSetOf(),
    val links: PersistentSet<VideoLink> = persistentSetOf(),
    val erroredLinks: PersistentSet<VideoLink> = persistentSetOf(),
    val stamps: PersistentList<VideoSkipStamp> = persistentListOf(),
    val loading: Resource<Unit> = Resource.Loading(),
    val generatorState: GeneratorState? = null,
    val instance: Int,
) {
    /**
     * This acts as a local cache for sorted links that are not copied over by the copy constructor.
     *
     * sortedBy is not exactly expensive, but each hasNextMirror does it again, so this alleviates unnecessary recomputation
     * */
    private val sortedLinks: ConcurrentHashMap<String, List<DisplayLink>> = ConcurrentHashMap()

    /** Clears cached sorted links when source/quality priority changes. */
    fun clearSortedLinksCache() = sortedLinks.clear()

    private fun VideoLink.toDisplayLink(apiName: String?): DisplayLink {
        val priority = SourceSelectionStore.getLinkPriority(null, apiName, this.first)
        val blocked = SourceSelectionStore.isLinkBlocked(null, apiName, this.first)
        return DisplayLink(this, shouldUseLink = !blocked, priority = priority)
    }

    // Modifying sortedLinks is not considered a "visible" side effect, and rerunning it does not change the result
    // It is by all standards, idempotent and by extension also pure as it has no "visible" side effect
    /** Returns .links in the sorted order according to Sources Selection for [apiName].
     * Use .links if order is not needed */
    @Contract(pure = true)
    fun sortLinks(apiName: String? = null): List<DisplayLink> {
        val resolvedApi = apiName?.trim().orEmpty()
        val cacheKey = "$resolvedApi#${SourceSelectionStore.configVersion}"
        sortedLinks[cacheKey]?.let {
            return it
        }

        return links.map { link ->
            link.toDisplayLink(resolvedApi.ifBlank { null })
        }.sortedBy {
            // negative because we want to sort highest priority first
            -it.priority
        }.also { value ->
            sortedLinks[cacheKey] = value
        }
    }

    @Contract(pure = true)
    fun add(item: SubtitleData): VideoState = copy(subtitles = subtitles.add(item))

    @Contract(pure = true)
    fun add(item: VideoLink): VideoState = copy(links = links.add(item))

    @Contract(pure = true)
    fun add(item: VideoSkipStamp): VideoState = copy(stamps = stamps.add(item))

    @JvmName("addSubtitleData")
    @Contract(pure = true)
    fun add(items: Collection<SubtitleData>): VideoState = copy(subtitles = subtitles.addAll(items))

    @JvmName("addVideoLink")
    @Contract(pure = true)
    fun add(items: Collection<VideoLink>): VideoState = copy(links = links.addAll(items))

    @JvmName("addVideoSkipStamp")
    @Contract(pure = true)
    fun add(items: Collection<VideoSkipStamp>): VideoState = copy(stamps = stamps.addAll(items))

    @Contract(pure = true)
    fun set(item: SubtitleData): VideoState = copy(subtitles = persistentSetOf(item))

    @Contract(pure = true)
    fun set(item: VideoLink): VideoState = copy(links = persistentSetOf(item))

    @Contract(pure = true)
    fun set(item: VideoSkipStamp): VideoState = copy(stamps = persistentListOf(item))

    @JvmName("setSubtitleData")
    @Contract(pure = true)
    fun set(items: Collection<SubtitleData>): VideoState = copy(subtitles = items.toPersistentSet())

    @JvmName("setVideoLink")
    @Contract(pure = true)
    fun set(items: Collection<VideoLink>): VideoState = copy(links = items.toPersistentSet())

    @JvmName("setVideoSkipStamp")
    @Contract(pure = true)
    fun set(items: Collection<VideoSkipStamp>): VideoState = copy(stamps = items.toPersistentList())

    @Contract(pure = true)
    fun addError(item: VideoLink): VideoState = copy(erroredLinks = erroredLinks.add(item))

    @Contract(pure = true)
    fun setError(items: Collection<VideoLink>): VideoState = copy(erroredLinks = items.toPersistentSet())
}

data class VideoLive<T>(
    val value: T,
    val instance: Int,
)

class PlayerGeneratorViewModel : ViewModel() {
    companion object {
        const val TAG = "PlayViewGen"
    }

    @Volatile
    var generator: VideoGenerator<*>? = null

    @Volatile
    var episodeIndex: Int = 0

    @Volatile
    var sessionUuid: String? = null

    @Volatile
    var activeSelectedLink: VideoLink? = null

    @Volatile
    var activeSelectedSubtitle: SubtitleData? = null

    @Volatile
    var savedPositionMs: Long = 0L

    @Volatile
    var savedWasPlaying: Boolean = false

    @Volatile
    var restoredFromDiskCache: Boolean = false

    /**
     * The state of the video player, only modify it by modifyState to make sure observe is called,
     * and avoid concurrency issues.
     *
     * This value can be used without Synchronized or locking when reading, as all fields are immutable.
     * */
    @Volatile
    var state = VideoState(instance = 0)
        private set

    private val _currentLinks = MutableLiveData<VideoLive<Set<VideoLink>>>(null)
    val currentLinks: LiveData<VideoLive<Set<VideoLink>>> = _currentLinks

    private val _currentSubtitles = MutableLiveData<VideoLive<Set<SubtitleData>>>(null)
    val currentSubtitles: LiveData<VideoLive<Set<SubtitleData>>> = _currentSubtitles

    private val _loadingLinks = MutableLiveData<VideoLive<Resource<Unit>>>()
    val loadingLinks: LiveData<VideoLive<Resource<Unit>>> = _loadingLinks

    private val _currentStamps = MutableLiveData<VideoLive<List<VideoSkipStamp>>>(null)
    val currentStamps: LiveData<VideoLive<List<VideoSkipStamp>>> = _currentStamps

    private val linkPostHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val linkFlushLock = Any()
    private val bufferedLinks = java.util.concurrent.ConcurrentLinkedQueue<VideoLink>()
    private val bufferedLinksInstance = java.util.concurrent.atomic.AtomicInteger(-1)
    private var lastLinkPostMs: Long = 0L
    private var pendingLinkFlush: Boolean = false
    private val linkFlushRunnable = Runnable {
        synchronized(linkFlushLock) {
            pendingLinkFlush = false
            lastLinkPostMs = android.os.SystemClock.elapsedRealtime()
        }
        val drained = drainBufferedLinksAndApply()
        if (!drained) {
            val snap = state
            _currentLinks.postValue(VideoLive(snap.links, snap.instance))
        }
    }

    private fun drainBufferedLinksAndApply(): Boolean {
        val targetInstance = bufferedLinksInstance.get()
        if (bufferedLinks.isEmpty()) return false
        val batch = ArrayList<VideoLink>()
        while (true) {
            val item = bufferedLinks.poll() ?: break
            batch.add(item)
        }
        if (batch.isEmpty()) return false
        modifyState {
            if (targetInstance == -1 || instance == targetInstance) {
                add(batch)
            } else {
                this
            }
        }
        return true
    }

    private fun enqueueLinkBatched(link: VideoLink, instance: Int) {
        if (bufferedLinksInstance.get() != instance) {
            bufferedLinks.clear()
            bufferedLinksInstance.set(instance)
        }
        bufferedLinks.add(link)
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(linkFlushLock) {
            if (!pendingLinkFlush) {
                pendingLinkFlush = true
                val delayMs = (200L - (now - lastLinkPostMs)).coerceIn(30L, 200L)
                linkPostHandler.postDelayed(linkFlushRunnable, delayMs)
            }
        }
    }

    private fun postLinksCoalesced(links: Set<VideoLink>, instance: Int, force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        val shouldPostNow: Boolean
        synchronized(linkFlushLock) {
            if (force || links.size <= 12 || (now - lastLinkPostMs) >= 200L) {
                if (pendingLinkFlush) {
                    linkPostHandler.removeCallbacks(linkFlushRunnable)
                    pendingLinkFlush = false
                }
                lastLinkPostMs = now
                shouldPostNow = true
            } else {
                if (!pendingLinkFlush) {
                    pendingLinkFlush = true
                    val delayMs = (200L - (now - lastLinkPostMs)).coerceIn(20L, 200L)
                    linkPostHandler.postDelayed(linkFlushRunnable, delayMs)
                }
                shouldPostNow = false
            }
        }
        if (shouldPostNow) {
            _currentLinks.postValue(VideoLive(links, instance))
        }
    }

    private fun flushPendingLinksNow() {
        val shouldPost: Boolean
        synchronized(linkFlushLock) {
            shouldPost = pendingLinkFlush
            if (shouldPost) {
                linkPostHandler.removeCallbacks(linkFlushRunnable)
                pendingLinkFlush = false
                lastLinkPostMs = android.os.SystemClock.elapsedRealtime()
            }
        }
        val drained = drainBufferedLinksAndApply()
        if (shouldPost && !drained) {
            val snap = state
            _currentLinks.postValue(VideoLive(snap.links, snap.instance))
        }
    }

    override fun onCleared() {
        linkPostHandler.removeCallbacks(linkFlushRunnable)
        bufferedLinks.clear()
        super.onCleared()
    }

    /**
     * Modifies the `state` variable safely, and with the correct observe behavior.
     *
     * Synchronized to avoid concurrency issues, and make this operation atomic.
     * Otherwise, one update may be lost if they are done in parallel.
     * */
    @Synchronized
    fun modifyState(op: VideoState.() -> VideoState) {
        val oldState = state
        state = op.invoke(oldState)

        /** New instance, always push state */
        if (state.instance != oldState.instance) {
            _currentSubtitles.postValue(VideoLive(state.subtitles, state.instance))
            _currentStamps.postValue(VideoLive(state.stamps, state.instance))
            postLinksCoalesced(state.links, state.instance, force = true)
            _loadingLinks.postValue(VideoLive(state.loading, state.instance))
            return
        }

        /**
         * Only post the changed values, this makes sure we do not invoke the "observe"
         *
         * We do this by "Referential equality" https://kotlinlang.org/docs/equality.html#referential-equality
         * to avoid comparing the entire set or list as "Persistent" classes will hold the same reference if they are unchanged.
         * */
        if (state.links !== oldState.links)
            postLinksCoalesced(state.links, state.instance)
        if (state.stamps !== oldState.stamps)
            _currentStamps.postValue(VideoLive(state.stamps, state.instance))
        if (state.subtitles !== oldState.subtitles)
            _currentSubtitles.postValue(VideoLive(state.subtitles, state.instance))

        /** Normal equality here as it is not a collection */
        if (state.loading != oldState.loading)
            _loadingLinks.postValue(VideoLive(state.loading, state.instance))
    }

    private val _currentSubtitleYear = MutableLiveData<Int?>(null)
    val currentSubtitleYear: LiveData<Int?> = _currentSubtitleYear

    /**
     * Save the Episode ID to prevent starting multiple link loading Jobs when preloading links.
     */
    private var currentLoadingEpisodeId: Int? = null

    var forceClearCache = false

    fun setSubtitleYear(year: Int?) {
        _currentSubtitleYear.postValue(year)
    }

    fun loadLinksPrev() {
        Log.i(TAG, "loadLinksPrev")
        val newEpisodeIndex = episodeIndex
        if (generator?.hasPrev(newEpisodeIndex) == true) {
            episodeIndex = newEpisodeIndex - 1
            loadLinks()
        }
    }

    fun loadLinksNext() {
        Log.i(TAG, "loadLinksNext")
        val newEpisodeIndex = episodeIndex
        if (generator?.hasNext(newEpisodeIndex) == true) {
            episodeIndex = newEpisodeIndex + 1
            loadLinks()
        }
    }

    fun hasNextEpisode(): Boolean? {
        return generator?.hasNext(episodeIndex)
    }

    fun hasPrevEpisode(): Boolean? {
        return generator?.hasPrev(episodeIndex)
    }

    fun preLoadNextLinks() {
        val id = generator?.getId(episodeIndex)
        // Do not preload if already loading
        if (id == currentLoadingEpisodeId) return

        Log.i(TAG, "preLoadNextLinks")
        currentJob?.cancel()
        currentLoadingEpisodeId = id

        currentJob = viewModelScope.launch {
            try {
                if (generator?.hasCache == true && generator?.hasNext(episodeIndex) == true) {
                    safeApiCall {
                        generator?.generateLinks(
                            sourceTypes = LOADTYPE_INAPP,
                            clearCache = false,
                            isCasting = false,
                            callback = {},
                            subtitleCallback = {},
                            offset = episodeIndex + 1
                        )
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            } finally {
                if (currentLoadingEpisodeId == id) {
                    currentLoadingEpisodeId = null
                }
            }
        }
    }

    fun loadThisEpisode(index: Int) {
        episodeIndex = index
        loadLinks()
    }

    fun attachGenerator(newGenerator: VideoGenerator<*>, index: Int) {
        Log.i(TAG, "attachGenerator with generator=$newGenerator and index=$index")
        generator = newGenerator
        episodeIndex = index
    }

    /**
     * Restores cached links/subtitles/metadata from [PlayerSessionCache] without emitting
     * [Resource.Loading], which would otherwise release the player and reset UI state.
     */
    @Synchronized
    fun restoreCachedState(
        newGenerator: VideoGenerator<*>,
        index: Int,
        cachedLinks: Set<VideoLink>,
        cachedSubtitles: Set<SubtitleData>,
    ) {
        generator = newGenerator
        episodeIndex = index
        restoredFromDiskCache = true
        val newInstance = state.instance + 1
        state = VideoState(
            subtitles = cachedSubtitles.toPersistentSet(),
            links = cachedLinks.toPersistentSet(),
            loading = Resource.Success(Unit),
            generatorState = GeneratorState(
                meta = newGenerator.videos.getOrNull(index),
                nextMeta = newGenerator.videos.getOrNull(index + 1),
                id = newGenerator.getId(index),
                response = (newGenerator as? RepoLinkGenerator)?.page,
                index = index,
                allMeta = newGenerator.videos,
            ),
            instance = newInstance,
        )
        _currentSubtitles.postValue(VideoLive(state.subtitles, newInstance))
        _currentStamps.postValue(VideoLive(state.stamps, newInstance))
        _currentLinks.postValue(VideoLive(state.links, newInstance))
        _loadingLinks.postValue(VideoLive(state.loading, newInstance))
    }

    /**
     * If duplicate nothing will happen
     * */
    fun addSubtitles(file: Set<SubtitleData>) {
        val validFile = file.filter(::isValidSubtitle)
        if (validFile.isNotEmpty())
            modifyState {
                add(validFile)
            }
    }

    private var currentJob: Job? = null
    private var currentStampJob: Job? = null

    fun loadStamps(duration: Long) {
        currentStampJob = ioSafe {
            val genState = state.generatorState ?: return@ioSafe
            val meta = genState.meta
            val page = genState.response
            val id = genState.id
            if (page == null || meta !is ResultEpisode) {
                return@ioSafe
            }
            val stamps = SkipAPI.videoStamps(
                page,
                meta,
                duration,
                hasNextEpisode() ?: false
            )

            /** Avoid adding stamps to the wrong video */
            modifyState {
                if (id != this.generatorState?.id) {
                    this
                } else {
                    set(stamps)
                }
            }
        }
    }

    var langFilterList = listOf<String>()
    var filterSubByLang = false

    fun isValidSubtitle(subtitle: SubtitleData): Boolean {
        if (langFilterList.isEmpty() || !filterSubByLang) {
            return true
        }

        /** Only filter out subtitles fetched online */
        if (subtitle.origin != SubtitleOrigin.URL) {
            return true
        }

        return langFilterList.any { lang ->
            subtitle.originalName.contains(lang, ignoreCase = true)
        }
    }

    fun currentApiName(): String? =
        (state.generatorState?.meta as? ResultEpisode)?.apiName

    fun currentShowKey(): String? {
        val resp = state.generatorState?.response
        val ep = state.generatorState?.meta as? ResultEpisode
        val api = ep?.apiName ?: resp?.apiName ?: return null
        val title = resp?.name ?: ep?.headerName ?: return null
        return "$api|${title.trim().lowercase()}"
    }

    fun currentContentBucket(): com.lagradost.cloudstream3.ui.settings.sources.ContentBucket {
        val resp = state.generatorState?.response
        val ep = state.generatorState?.meta as? ResultEpisode
        return com.lagradost.cloudstream3.ui.settings.sources.ContentBucket.infer(
            apiName = ep?.apiName ?: resp?.apiName,
            tvType = ep?.tvType ?: resp?.type,
            tags = resp?.tags,
        )
    }

    suspend fun raceAndPickLink(
        context: android.content.Context?,
        preferredUrl: String? = null,
        stalledCdns: Set<String> = emptySet(),
        allowNon4kFallback: Boolean = false,
    ): com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.RaceResult {
        flushPendingLinksNow()
        val mode = SourceSelectionStore.getSmartMode(context)
        val audioMode = SourceSelectionStore.getAudioLanguageMode(context)
        return com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.raceBestLink(
            context = context,
            apiName = currentApiName(),
            candidates = state.links,
            erroredLinks = state.erroredLinks,
            mode = mode,
            contentBucket = currentContentBucket(),
            preferredUrl = preferredUrl,
            showKey = currentShowKey(),
            audioMode = audioMode,
            stalledCdns = stalledCdns,
            allowNon4kFallback = allowNon4kFallback,
        )
    }

    fun findQualityUpgrade(
        context: android.content.Context?,
        activeLink: VideoLink?,
    ): VideoLink? {
        flushPendingLinksNow()
        return com.lagradost.cloudstream3.ui.settings.sources.SourceRacer.findBetterQualityUpgrade(
            context = context,
            apiName = currentApiName(),
            activeLink = activeLink,
            candidates = state.links,
            erroredLinks = state.erroredLinks,
            contentBucket = currentContentBucket(),
            showKey = currentShowKey(),
            audioMode = SourceSelectionStore.getAudioLanguageMode(context),
        )
    }

    private val streamedProbeCount = java.util.concurrent.atomic.AtomicInteger(0)

    private fun triggerStreamingProbeIfEligible(link: VideoLink) {
        val ext = link.first ?: return
        val ctx = com.lagradost.cloudstream3.CloudStreamApp.context ?: return
        if (!com.lagradost.cloudstream3.ui.settings.sources.StreamProber.isProbableHttpLink(ext)) return
        if (SourceSelectionStore.getSmartMode(ctx) == com.lagradost.cloudstream3.ui.settings.sources.SmartSourceMode.MANUAL) return
        val audioMode = SourceSelectionStore.getAudioLanguageMode(ctx)
        if (audioMode != com.lagradost.cloudstream3.ui.settings.sources.AudioLanguageMode.ANY &&
            com.lagradost.cloudstream3.ui.settings.sources.SourceLanguage.isExplicitNonEnglish(ext)
        ) {
            return
        }
        if (streamedProbeCount.incrementAndGet() > 6) return
        val apiName = currentApiName()
        val bucket = currentContentBucket()
        viewModelScope.launch {
            com.lagradost.cloudstream3.ui.settings.sources.StreamProber.probe(
                context = ctx,
                apiName = apiName,
                link = ext,
                contentBucket = bucket,
            )
        }
    }

    fun releasePriorityGate() {
        SourceLoadCoordinatorRegistry.release(currentApiName(), state.generatorState?.id)
    }

    fun isTopRankActive(rank: Int): Boolean =
        SourceLoadCoordinatorRegistry.get(currentApiName(), state.generatorState?.id)
            ?.isTopRankActive(rank) == true

    fun isTopRankSettled(rank: Int): Boolean =
        SourceLoadCoordinatorRegistry.get(currentApiName(), state.generatorState?.id)
            ?.isTopRankSettled(rank) == true

    @Volatile
    private var pausedForHealthyPlayback: Boolean = false

    @Volatile
    private var linksFinishedNaturally: Boolean = false

    @Volatile
    private var acceptLinks: Boolean = true

    /**
     * Stops loading extra stream links as soon as playback renders its first healthy frame.
     * Prevents extensions like StreamPlay from flooding 400+ links and lagging the player
     * (including on Continue Watching). Never affects smart auto-selection before playback starts.
     */
    fun pauseBackgroundLinkLoading() {
        acceptLinks = false
        val job = currentJob
        if (job != null && job.isActive) {
            Log.i(TAG, "Playback healthy — stopping background link loading (${state.links.size} links collected)")
            pausedForHealthyPlayback = true
            job.cancel()
            currentJob = null
            flushPendingLinksNow()
            modifyState {
                when (loading) {
                    is Resource.Loading -> copy(loading = Resource.Success(Unit))
                    else -> this
                }
            }
        } else {
            flushPendingLinksNow()
        }
    }

    /**
     * Lifts the healthy-playback pause if the active stream stalls or fails, resuming link
     * extraction in the background without resetting the player or clearing errored links.
     */
    fun resumeBackgroundLinkLoading() {
        if (!pausedForHealthyPlayback || linksFinishedNaturally) return
        if (currentJob?.isActive == true) return
        pausedForHealthyPlayback = false
        acceptLinks = true
        Log.i(TAG, "Stream failed/stalled — resuming background link loading")
        refreshLinksInBackground(clearCache = false)
    }

    fun loadLinks(sourceTypes: Set<ExtractorLinkType> = LOADTYPE_INAPP) {
        Log.i(TAG, "loadLinks with generator=$generator and index=$episodeIndex")
        currentJob?.cancel()
        streamedProbeCount.set(0)
        pausedForHealthyPlayback = false
        linksFinishedNaturally = false
        acceptLinks = true
        bufferedLinks.clear()
        val index = episodeIndex

        // Clear old data and reset the state
        modifyState {
            VideoState(
                loading = Resource.Loading(),
                generatorState = generator?.let { gen ->
                    GeneratorState(
                        meta = gen.videos.getOrNull(index),
                        nextMeta = gen.videos.getOrNull(index + 1),
                        id = gen.getId(index),
                        response = (gen as? RepoLinkGenerator)?.page,
                        index = index,
                        allMeta = gen.videos
                    )
                },
                instance = instance + 1
            )
        }
        val activeInstance = state.instance
        bufferedLinksInstance.set(activeInstance)

        currentJob = viewModelScope.launchSafe {
            // Load more data
            val loadingState = safeApiCall {
                generator?.generateLinks(
                    sourceTypes = sourceTypes,
                    clearCache = forceClearCache,
                    callback = { link ->
                        if (!acceptLinks || pausedForHealthyPlayback || !isActive) return@generateLinks
                        if (state.links.size < 12) {
                            modifyState {
                                if (instance == activeInstance) add(link) else this
                            }
                        } else {
                            enqueueLinkBatched(link, activeInstance)
                        }
                        triggerStreamingProbeIfEligible(link)
                    },
                    isCasting = false,
                    offset = index,
                    subtitleCallback = { link ->
                        if (!acceptLinks || pausedForHealthyPlayback || !isActive) return@generateLinks
                        if (isValidSubtitle(link))
                            modifyState {
                                if (instance == activeInstance) add(link) else this
                            }
                    })
                Unit
            }

            if (!isActive) {
                return@launchSafe
            }

            linksFinishedNaturally = true
            flushPendingLinksNow()

            /** Only mark as success if we have not skipped loading */
            modifyState {
                if (!isActive) {
                    this
                } else {
                    when (loading) {
                        is Resource.Loading -> copy(loading = loadingState)
                        else -> this
                    }
                }
            }
        }
    }

    /**
     * Re-fetches links without emitting [Resource.Loading], so an active player never snaps back
     * to the full-screen Skip Loading overlay.
     */
    fun refreshLinksInBackground(
        sourceTypes: Set<ExtractorLinkType> = LOADTYPE_INAPP,
        clearCache: Boolean = true,
        onFinished: ((foundNewLink: Boolean) -> Unit)? = null,
    ) {
        Log.i(TAG, "refreshLinksInBackground with generator=$generator and index=$episodeIndex (clearCache=$clearCache)")
        currentJob?.cancel()
        pausedForHealthyPlayback = false
        acceptLinks = true
        val index = episodeIndex
        val activeInstance = state.instance
        val existingCount = state.links.size
        var addedNew = false
        currentJob = viewModelScope.launchSafe {
            safeApiCall {
                generator?.generateLinks(
                    sourceTypes = sourceTypes,
                    clearCache = clearCache,
                    callback = { link ->
                        if (!acceptLinks || pausedForHealthyPlayback || !isActive) return@generateLinks
                        if (!addedNew && (link !in state.erroredLinks)) {
                            addedNew = true
                        }
                        if (state.links.size < 12) {
                            modifyState {
                                if (instance != activeInstance) {
                                    this
                                } else {
                                    val updated = add(link)
                                    if (updated.links.size > existingCount || link !in erroredLinks) {
                                        addedNew = true
                                    }
                                    updated
                                }
                            }
                        } else {
                            enqueueLinkBatched(link, activeInstance)
                        }
                    },
                    isCasting = false,
                    offset = index,
                    subtitleCallback = { sub ->
                        if (!acceptLinks || pausedForHealthyPlayback || !isActive) return@generateLinks
                        if (isValidSubtitle(sub)) {
                            modifyState {
                                if (instance != activeInstance) this else add(sub)
                            }
                        }
                    },
                )
                Unit
            }
            if (isActive && state.instance == activeInstance) {
                linksFinishedNaturally = true
                flushPendingLinksNow()
                onFinished?.invoke(addedNew)
            }
        }
    }
}