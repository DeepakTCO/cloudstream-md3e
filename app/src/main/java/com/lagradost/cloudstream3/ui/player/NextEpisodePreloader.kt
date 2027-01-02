package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.util.Log
import com.lagradost.cloudstream3.mvvm.safeApiCall
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.ui.settings.sources.ContentBucket
import com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore
import com.lagradost.cloudstream3.ui.settings.sources.SourceRacer
import com.lagradost.cloudstream3.ui.settings.sources.SourceSelectionStore
import com.lagradost.cloudstream3.ui.settings.sources.StreamProber
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Predictive next-episode link pre-extractor and pre-prober.
 *
 * Triggered around 75% playback of the current episode. Saves verified links into
 * [VideoLinksDiskCache] so tapping Next Episode starts instantaneously without waiting
 * for scrapers or hitting dead mirrors.
 */
object NextEpisodePreloader {
    private const val TAG = "NextEpPreloader"
    const val PRELOAD_TRIGGER_PERCENT = 75L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<Int, Job>()
    private val completedIds: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap())

    fun preloadIfNeeded(
        context: Context?,
        generator: VideoGenerator<*>?,
        currentEpisodeIndex: Int,
        percentage: Long,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ) {
        if (percentage < PRELOAD_TRIGGER_PERCENT) return
        val ctx = context?.applicationContext ?: return
        val gen = generator ?: return
        if (!gen.hasNext(currentEpisodeIndex)) return

        val nextIndex = currentEpisodeIndex + 1
        val nextId = gen.getId(nextIndex) ?: return
        val nextMeta = gen.videos.getOrNull(nextIndex) as? ResultEpisode ?: return
        if (nextId in completedIds || activeJobs.containsKey(nextId)) return

        // Avoid burning cellular data on background pre-extraction unless user is on unmetered/Wi-Fi.
        if (SourceHealthStore.isMeteredConnection(ctx)) return

        val collectedLinks = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val collectedSubs = Collections.synchronizedList(mutableListOf<SubtitleData>())

        val job = scope.launch {
            try {
                Log.d(TAG, "Pre-extracting next episode id=$nextId (${nextMeta.apiName})")
                safeApiCall {
                    gen.generateLinks(
                        sourceTypes = LOADTYPE_INAPP,
                        clearCache = false,
                        isCasting = false,
                        callback = { link ->
                            link.first?.let { collectedLinks.add(it) }
                        },
                        subtitleCallback = { sub ->
                            collectedSubs.add(sub)
                        },
                        offset = nextIndex,
                    )
                }

                if (!isActive || collectedLinks.isEmpty()) return@launch

                // Pre-probe top diverse candidates so the winner is warmed and dead mirrors are quarantined early.
                val mode = SourceSelectionStore.getSmartMode(ctx)
                val audioMode = SourceSelectionStore.getAudioLanguageMode(ctx)
                val showKey = "${nextMeta.apiName}|${nextMeta.headerName}"
                val race = SourceRacer.raceBestLink(
                    context = ctx,
                    apiName = nextMeta.apiName,
                    candidates = collectedLinks.map { it to null },
                    erroredLinks = emptySet(),
                    mode = mode,
                    contentBucket = contentBucket,
                    showKey = showKey,
                    audioMode = audioMode,
                )

                val preferredWinner = race.winner?.first
                VideoLinksDiskCache.save(
                    context = ctx,
                    apiName = nextMeta.apiName,
                    episodeId = nextId,
                    links = collectedLinks.toList(),
                    subtitles = collectedSubs.toList(),
                    lastPlayed = preferredWinner,
                    parentId = nextMeta.parentId,
                )
                completedIds.add(nextId)
                Log.d(TAG, "Preloaded & probed next episode id=$nextId winner=${preferredWinner?.source}")
            } catch (t: Throwable) {
                Log.w(TAG, "Next episode preload failed for id=$nextId: ${t.message}")
            } finally {
                activeJobs.remove(nextId)
            }
        }
        activeJobs[nextId] = job
    }

    /**
     * Silently warms the target episode's links + probe cache on Wi-Fi when opening a Details screen
     * so tapping Play starts almost instantaneously.
     */
    fun warmUpFromDetails(
        context: Context?,
        episode: ResultEpisode?,
        tvType: com.lagradost.cloudstream3.TvType? = null,
    ) {
        val ctx = context?.applicationContext ?: return
        val ep = episode ?: return
        if (SourceHealthStore.isMeteredConnection(ctx)) return
        if (ep.id in completedIds || activeJobs.containsKey(ep.id)) return
        // Skip if already freshly cached on disk.
        val existing = VideoLinksDiskCache.load(ctx, ep.apiName, ep.id)
        if (existing != null && !VideoLinksDiskCache.isNearExpiry(ctx, existing, existing.lastPlayedUrl)) return

        val collectedLinks = Collections.synchronizedList(mutableListOf<ExtractorLink>())
        val collectedSubs = Collections.synchronizedList(mutableListOf<SubtitleData>())
        val job = scope.launch {
            try {
                val api = com.lagradost.cloudstream3.APIHolder.getApiFromNameNull(ep.apiName) ?: return@launch
                Log.d(TAG, "Warming details episode id=${ep.id} (${ep.apiName})")
                safeApiCall {
                    api.loadLinks(
                        data = ep.data,
                        isCasting = false,
                        subtitleCallback = { sub ->
                            collectedSubs.add(
                                SubtitleData(
                                    originalName = sub.lang,
                                    nameSuffix = "",
                                    url = sub.url,
                                    origin = SubtitleOrigin.URL,
                                    mimeType = "",
                                    headers = sub.headers ?: emptyMap(),
                                    languageCode = sub.lang,
                                )
                            )
                        },
                        callback = { link ->
                            if (link.type != com.lagradost.cloudstream3.utils.ExtractorLinkType.MAGNET &&
                                link.type != com.lagradost.cloudstream3.utils.ExtractorLinkType.TORRENT
                            ) {
                                collectedLinks.add(link)
                            }
                        },
                    )
                }
                if (!isActive || collectedLinks.isEmpty()) return@launch
                val bucket = ContentBucket.infer(ep.apiName, tvType ?: ep.tvType)
                val race = SourceRacer.raceBestLink(
                    context = ctx,
                    apiName = ep.apiName,
                    candidates = collectedLinks.map { it to null },
                    erroredLinks = emptySet(),
                    mode = SourceSelectionStore.getSmartMode(ctx),
                    contentBucket = bucket,
                    showKey = "${ep.apiName}|${ep.headerName}",
                    audioMode = SourceSelectionStore.getAudioLanguageMode(ctx),
                )
                VideoLinksDiskCache.save(
                    context = ctx,
                    apiName = ep.apiName,
                    episodeId = ep.id,
                    links = collectedLinks.toList(),
                    subtitles = collectedSubs.toList(),
                    lastPlayed = race.winner?.first,
                    parentId = ep.parentId,
                )
                completedIds.add(ep.id)
            } catch (t: Throwable) {
                Log.w(TAG, "Details warm-up failed for id=${ep.id}: ${t.message}")
            } finally {
                activeJobs.remove(ep.id)
            }
        }
        activeJobs[ep.id] = job
    }

    fun cancelAll() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
