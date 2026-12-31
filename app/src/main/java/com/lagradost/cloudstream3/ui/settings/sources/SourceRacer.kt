package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import com.lagradost.cloudstream3.ui.player.VideoLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hedged / parallel candidate racer ("Happy Eyeballs" for streams).
 *
 * Deduplicates mirrors across sub-providers, skips cooling-down CDN hosts unless nothing else
 * exists, races up to 3 distinct healthy hosts concurrently, and picks the best verified link
 * according to the active [SmartSourceMode].
 */
object SourceRacer {
    private const val MAX_RACE_CANDIDATES = 3
    private const val BALANCED_WINDOW_MS = 1_200L
    private const val BEST_QUALITY_WINDOW_MS = 3_200L
    private const val OVERALL_RACE_TIMEOUT_MS = 4_500L

    data class RaceResult(
        val winner: VideoLink?,
        val winnerProbe: StreamProber.ProbeResult?,
        val verified: List<StreamProber.ProbeResult>,
        val failed: List<StreamProber.ProbeResult>,
    )

    /** Deduplicates and sorts candidate links by smart composite score (or manual order). */
    fun rankCandidates(
        context: Context?,
        apiName: String?,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        mode: SmartSourceMode,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        preferredUrl: String? = null,
    ): List<VideoLink> {
        val usable = candidates.filter { it !in erroredLinks && (it.first != null || it.second != null) }
        if (usable.isEmpty()) return emptyList()

        // Deduplicate HTTP mirrors by canonical final host+path/file ID so we don't double-probe.
        val seenKeys = LinkedHashSet<String>()
        val deduped = mutableListOf<VideoLink>()
        for (item in usable) {
            val link = item.first
            val key = if (link != null && StreamProber.isProbableHttpLink(link)) {
                StreamProber.canonicalDedupeKey(link)
            } else {
                "uri:${item.second?.uri}:${link?.url}"
            }
            if (seenKeys.add(key)) {
                deduped.add(item)
            }
        }

        if (mode == SmartSourceMode.MANUAL) {
            return deduped.sortedWith(
                compareBy<VideoLink>(
                    { if (preferredUrl != null && it.first?.url == preferredUrl) -1 else 0 },
                    { -SourceSelectionStore.getLinkPriority(context, apiName, it.first) },
                )
            )
        }

        return deduped.sortedWith(
            compareByDescending<VideoLink> { item ->
                val link = item.first
                if (link == null) return@compareByDescending 50.0
                val qRank = SourceSelectionStore.getQualityRank(link.quality)
                val mRank = SourceSelectionStore.getSourceRank(context, apiName, link)
                var score = SourceHealthStore.computeCompositeScore(
                    context = context,
                    apiName = apiName,
                    link = link,
                    qualityRank = qRank,
                    manualRank = mRank,
                    contentBucket = contentBucket,
                )
                if (preferredUrl != null && link.url == preferredUrl &&
                    !SourceHealthStore.isCoolingDown(context, apiName, link, contentBucket)
                ) {
                    score += 30.0
                }
                score
            }
        )
    }

    /** Selects up to [limit] candidates spread across distinct CDN groups so a single dead host doesn't fill all slots. */
    private fun selectDiverseCandidates(ranked: List<VideoLink>, limit: Int): List<VideoLink> {
        val chosen = mutableListOf<VideoLink>()
        val seenCdns = mutableSetOf<String>()
        // Pass 1: one per distinct CDN group.
        for (item in ranked) {
            if (chosen.size >= limit) break
            val cdn = SourceHealthStore.normalizeCdnGroup(item.first?.url)
            if (seenCdns.add(cdn)) {
                chosen.add(item)
            }
        }
        // Pass 2: fill any remaining slots if fewer distinct CDNs exist.
        if (chosen.size < limit) {
            for (item in ranked) {
                if (chosen.size >= limit) break
                if (item !in chosen) chosen.add(item)
            }
        }
        return chosen
    }

    suspend fun raceBestLink(
        context: Context?,
        apiName: String?,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        mode: SmartSourceMode,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        preferredUrl: String? = null,
    ): RaceResult {
        val ranked = rankCandidates(context, apiName, candidates, erroredLinks, mode, contentBucket, preferredUrl)
        if (ranked.isEmpty()) {
            return RaceResult(null, null, emptyList(), emptyList())
        }

        // Manual mode: respect user's exact order without racing other sources.
        if (mode == SmartSourceMode.MANUAL) {
            val first = ranked.first()
            return RaceResult(first, null, emptyList(), emptyList())
        }

        // Non-HTTP local URI links start immediately.
        val firstHttp = ranked.firstOrNull { StreamProber.isProbableHttpLink(it.first) }
        if (firstHttp == null) {
            return RaceResult(ranked.first(), null, emptyList(), emptyList())
        }

        val httpRanked = ranked.filter { StreamProber.isProbableHttpLink(it.first) }
        val pool = selectDiverseCandidates(httpRanked, MAX_RACE_CANDIDATES)
        val probeMap = pool.associateBy { it.first!! }
        val verified = mutableListOf<StreamProber.ProbeResult>()
        val failed = mutableListOf<StreamProber.ProbeResult>()

        val resultChannel = Channel<StreamProber.ProbeResult>(capacity = pool.size)

        coroutineScope {
            pool.forEach { videoLink ->
                val extLink = videoLink.first ?: return@forEach
                async {
                    val res = StreamProber.probe(context, apiName, extLink, contentBucket)
                    resultChannel.trySend(res)
                }
            }

            var received = 0
            var firstVerifiedAtMs: Long? = null
            val raceStartMs = System.currentTimeMillis()
            val windowMs = when (mode) {
                SmartSourceMode.INSTANT -> 0L
                SmartSourceMode.BALANCED -> BALANCED_WINDOW_MS
                SmartSourceMode.BEST_QUALITY -> BEST_QUALITY_WINDOW_MS
                SmartSourceMode.MANUAL -> 0L
            }

            while (received < pool.size) {
                val now = System.currentTimeMillis()
                val elapsedTotal = now - raceStartMs
                if (elapsedTotal >= OVERALL_RACE_TIMEOUT_MS) break

                val waitMs = if (firstVerifiedAtMs == null) {
                    (OVERALL_RACE_TIMEOUT_MS - elapsedTotal).coerceAtLeast(50L)
                } else {
                    val sinceFirst = now - firstVerifiedAtMs!!
                    val remainingWindow = windowMs - sinceFirst
                    if (remainingWindow <= 0L) break
                    minOf(remainingWindow, OVERALL_RACE_TIMEOUT_MS - elapsedTotal).coerceAtLeast(50L)
                }

                val next = withTimeoutOrNull(waitMs) { resultChannel.receive() } ?: break
                received++
                if (next.playable) {
                    verified.add(next)
                    if (firstVerifiedAtMs == null) {
                        firstVerifiedAtMs = System.currentTimeMillis()
                    }
                    val qRank = SourceSelectionStore.getQualityRank(next.link.quality)
                    val isTopQ = qRank == 0
                    val isDecentForInstant = next.link.quality >= Qualities.P720.value || next.link.quality <= 0
                    val mRank = SourceSelectionStore.getSourceRank(context, apiName, next.link)

                    val stopEarly = when (mode) {
                        SmartSourceMode.INSTANT -> isDecentForInstant || verified.isNotEmpty()
                        SmartSourceMode.BALANCED -> isTopQ && mRank in 0..1
                        SmartSourceMode.BEST_QUALITY -> isTopQ && mRank == 0
                        SmartSourceMode.MANUAL -> true
                    }
                    if (stopEarly) break
                } else {
                    failed.add(next)
                }
            }

            coroutineContext.cancelChildren()
        }

        if (verified.isNotEmpty()) {
            val bestProbe = verified.maxByOrNull { probe ->
                val qRank = SourceSelectionStore.getQualityRank(probe.link.quality)
                val mRank = SourceSelectionStore.getSourceRank(context, apiName, probe.link)
                var score = SourceHealthStore.computeCompositeScore(
                    context = context,
                    apiName = apiName,
                    link = probe.link,
                    qualityRank = qRank,
                    manualRank = mRank,
                    contentBucket = contentBucket,
                    measuredTtfbMs = probe.ttfbMs,
                )
                if (preferredUrl != null && probe.link.url == preferredUrl) score += 20.0
                score
            }!!
            val winnerLink = probeMap[bestProbe.link] ?: (bestProbe.link to null)
            return RaceResult(winnerLink, bestProbe, verified, failed)
        }

        // If all raced probes failed, try remaining unprobed links outside the initial top 3 before giving up.
        val tried = pool.toSet()
        val fallback = ranked.firstOrNull { it !in tried } ?: ranked.first()
        return RaceResult(fallback, null, verified, failed)
    }

    /**
     * Checks whether a strictly better-quality healthy link exists compared to [activeLink]
     * (used to display the MD3E "Switch to 4K / 1080p" floating pill).
     */
    fun findBetterQualityUpgrade(
        context: Context?,
        apiName: String?,
        activeLink: VideoLink?,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ): VideoLink? {
        val current = activeLink?.first ?: return null
        val currentRank = SourceSelectionStore.getQualityRank(current.quality)
        if (currentRank <= 0) return null // Already at top preferred quality.
        val currentCdnKey = StreamProber.canonicalDedupeKey(current)

        return candidates
            .asSequence()
            .filter { it !in erroredLinks && it != activeLink }
            .filter { item ->
                val link = item.first ?: return@filter false
                if (!StreamProber.isProbableHttpLink(link)) return@filter false
                if (StreamProber.canonicalDedupeKey(link) == currentCdnKey) return@filter false
                if (SourceHealthStore.isCoolingDown(context, apiName, link, contentBucket)) return@filter false
                val qRank = SourceSelectionStore.getQualityRank(link.quality)
                qRank in 0 until currentRank
            }
            .maxByOrNull { item ->
                val link = item.first!!
                val qRank = SourceSelectionStore.getQualityRank(link.quality)
                val mRank = SourceSelectionStore.getSourceRank(context, apiName, link)
                SourceHealthStore.computeCompositeScore(context, apiName, link, qRank, mRank, contentBucket)
            }
    }
}
