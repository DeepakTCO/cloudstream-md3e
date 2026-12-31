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
                val race = SourceRacer.raceBestLink(
                    context = ctx,
                    apiName = nextMeta.apiName,
                    candidates = collectedLinks.map { it to null },
                    erroredLinks = emptySet(),
                    mode = mode,
                    contentBucket = contentBucket,
                )

                val preferredWinner = race.winner?.first
                VideoLinksDiskCache.save(
                    context = ctx,
                    apiName = nextMeta.apiName,
                    episodeId = nextId,
                    links = collectedLinks.toList(),
                    subtitles = collectedSubs.toList(),
                    lastPlayed = preferredWinner,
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

    fun cancelAll() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
    }
}
