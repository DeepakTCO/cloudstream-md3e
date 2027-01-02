package com.lagradost.cloudstream3.ui.player

import android.util.Log
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.APIHolder.unixTime
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.settings.sources.SourceLoadCoordinator
import com.lagradost.cloudstream3.ui.settings.sources.SourceLoadCoordinatorRegistry
import com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
import com.lagradost.cloudstream3.utils.AppContextUtils.html
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.SourceTargetContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class Cache(
    val linkCache: MutableSet<ExtractorLink>,
    val subtitleCache: MutableSet<SubtitleData>,
    /** When it was last updated */
    var lastCachedTimestamp: Long = unixTime,
    /** If it has fully loaded */
    var saturated: Boolean,
)

class RepoLinkGenerator(
    episodes: List<ResultEpisode>,
    val page: LoadResponse? = null,
) : VideoGenerator<ResultEpisode>(episodes) {
    companion object {
        const val TAG = "RepoLink"
        val cache: HashMap<Pair<String, Int>, Cache> =
            hashMapOf()
    }

    override val hasCache = true
    override val canSkipLoading = true
    override fun getId(index: Int): Int? = videos.getOrNull(index)?.id

    // this is a simple array that is used to instantly load links if they are already loaded
    //var linkCache = Array<Set<ExtractorLink>>(size = episodes.size, init = { setOf() })
    //var subsCache = Array<Set<SubtitleData>>(size = episodes.size, init = { setOf() })

    @Throws
    override suspend fun generateLinks(
        clearCache: Boolean,
        sourceTypes: Set<ExtractorLinkType>,
        callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
        subtitleCallback: (SubtitleData) -> Unit,
        offset: Int,
        isCasting: Boolean,
    ): Boolean {
        val current = videos.getOrNull(offset) ?: return false
        val appCtx = com.lagradost.cloudstream3.CloudStreamApp.context

        val currentCache = synchronized(cache) {
            cache[current.apiName to current.id] ?: Cache(
                mutableSetOf(),
                mutableSetOf(),
                unixTime,
                false
            ).also {
                cache[current.apiName to current.id] = it
            }
        }

        // These act as a general filter to prevent duplication of links or names
        // Avoid any possible ConcurrentModificationException
        val currentLinksUrls = ConcurrentHashMap.newKeySet<String>()
        val currentSubsUrls = ConcurrentHashMap.newKeySet<String>()
        // Use atomics as otherwise we get race conditions when incrementing, while rare it did actually happen!
        val lastCountedSuffix = ConcurrentHashMap<String, AtomicInteger>()

        synchronized(currentCache) {
            if (clearCache) {
                currentCache.linkCache.clear()
                currentCache.subtitleCache.clear()
                currentCache.saturated = false
            } else if (currentCache.linkCache.isNotEmpty()) {
                Log.d(
                    TAG,
                    "Resumed previous loading from ${unixTime - currentCache.lastCachedTimestamp}s ago"
                )
            }

            // call all callbacks
            currentCache.linkCache.forEach { link ->
                SourceSelectionStore.recordSource(appCtx, current.apiName, link)
                currentLinksUrls.add(link.url)
                if (sourceTypes.contains(link.type)) {
                    callback(link to null)
                }
            }

            currentCache.subtitleCache.forEach { sub ->
                currentSubsUrls.add(sub.url)
                lastCountedSuffix.getOrPut(sub.originalName) { AtomicInteger(0) }.incrementAndGet()
                subtitleCallback(sub)
            }

            // this stops all execution if links are cached
            // no extra get requests
            if (currentCache.saturated) {
                return true
            }
        }

        val result = APIRepository(
            getApiFromNameNull(current.apiName) ?: throw Exception("This provider does not exist")
        )

        if (clearCache && appCtx != null) {
            VideoLinksDiskCache.remove(appCtx, current.apiName, current.id)
        } else if (!clearCache && appCtx != null) {
            val shouldLoadFromDisk = synchronized(currentCache) {
                currentCache.linkCache.isEmpty()
            }
            if (shouldLoadFromDisk) {
                val diskEntry = VideoLinksDiskCache.load(appCtx, current.apiName, current.id)
                if (diskEntry != null && diskEntry.links.isNotEmpty()) {
                    val diskLinks = diskEntry.links.map { it.toExtractorLink() }
                    val diskSubs = diskEntry.subtitles
                    synchronized(currentCache) {
                        currentCache.linkCache.addAll(diskLinks)
                        currentCache.subtitleCache.addAll(diskSubs)
                        currentCache.lastCachedTimestamp = unixTime
                        currentCache.saturated = true
                        currentCache.linkCache.forEach { link ->
                            SourceSelectionStore.recordSource(appCtx, current.apiName, link)
                            if (currentLinksUrls.add(link.url) && sourceTypes.contains(link.type)) {
                                callback(link to null)
                            }
                        }
                        currentCache.subtitleCache.forEach { sub ->
                            if (currentSubsUrls.add(sub.url)) {
                                lastCountedSuffix.getOrPut(sub.originalName) { AtomicInteger(0) }
                                    .incrementAndGet()
                                subtitleCallback(sub)
                            }
                        }
                    }
                    return true
                }
            }
        }

        val topSources = appCtx?.let {
            SourceSelectionStore.getTopSources(it, current.apiName, 3)
        }.orEmpty()
        val coordinator = if (topSources.isNotEmpty()) {
            SourceLoadCoordinator(appCtx, current.apiName, topSources)
        } else {
            null
        }
        if (coordinator != null) {
            SourceLoadCoordinatorRegistry.register(current.apiName, current.id, coordinator)
        }

        val loaded = try {
            val activeJob = currentCoroutineContext()[Job]
            val runLoad: suspend () -> Boolean = {
                result.loadLinks(
                    current.data,
                    isCasting = isCasting,
                    subtitleCallback = { file ->
                        if (activeJob?.isActive == false) return@loadLinks
                        Log.d(TAG, "Loaded SubtitleFile: $file")
                        val correctFile = PlayerSubtitleHelper.getSubtitleData(file)
                        if (correctFile.url.isBlank() || !currentSubsUrls.add(correctFile.url)) {
                            return@loadLinks
                        }

                        // this part makes sure that all names are unique for UX
                        val nameDecoded = correctFile.originalName.html().toString()
                            .trim() // `%3Ch1%3Esub%20name…` → `<h1>sub name…` → `sub name…`
                        val suffixCount =
                            lastCountedSuffix.getOrPut(nameDecoded) { AtomicInteger(0) }.incrementAndGet()

                        val updatedFile =
                            correctFile.copy(originalName = nameDecoded, nameSuffix = "$suffixCount")

                        synchronized(currentCache) {
                            if (currentCache.subtitleCache.add(updatedFile)) {
                                subtitleCallback(updatedFile)
                                currentCache.lastCachedTimestamp = unixTime
                            }
                        }
                    },
                    callback = { link ->
                        if (activeJob?.isActive == false) return@loadLinks
                        if (currentLinksUrls.size < 20) {
                            Log.d(TAG, "Loaded ExtractorLink: $link")
                        }
                        SourceSelectionStore.recordSource(appCtx, current.apiName, link)
                        coordinator?.onDirectLink(link)
                        if (link.url.isBlank() || !currentLinksUrls.add(link.url)) {
                            return@loadLinks
                        }

                        synchronized(currentCache) {
                            if (currentCache.linkCache.add(link)) {
                                if (sourceTypes.contains(link.type)) {
                                    callback(Pair(link, null))
                                }
                                currentCache.lastCachedTimestamp = unixTime
                            }
                        }
                    }
                )
            }
            if (coordinator != null) {
                withContext(SourceTargetContext(current.apiName, coordinator)) {
                    runLoad()
                }
            } else {
                runLoad()
            }
        } finally {
            if (coordinator != null) {
                SourceLoadCoordinatorRegistry.remove(current.apiName, current.id, coordinator)
            }
        }

        synchronized(currentCache) {
            currentCache.saturated = currentCache.linkCache.isNotEmpty()
            currentCache.lastCachedTimestamp = unixTime
            if (appCtx != null && currentCache.linkCache.isNotEmpty()) {
                VideoLinksDiskCache.save(
                    context = appCtx,
                    apiName = current.apiName,
                    episodeId = current.id,
                    links = currentCache.linkCache,
                    subtitles = currentCache.subtitleCache,
                    parentId = current.parentId,
                )
            }
        }

        return loaded
    }
}