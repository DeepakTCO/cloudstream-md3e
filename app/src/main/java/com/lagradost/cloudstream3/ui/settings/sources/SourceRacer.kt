package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import com.lagradost.cloudstream3.ui.player.VideoLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Hedged / parallel candidate racer ("Happy Eyeballs" for streams).
 *
 * Deduplicates mirrors across sub-providers, enforces English language priority / strict filtering,
 * skips cooling-down CDN hosts unless nothing else exists, applies sticky show winners,
 * bandwidth-aware 4K shaping, and hardware codec checks, then races up to 3 distinct healthy hosts
 * concurrently and logs why the winner was picked.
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
        val decision: SourceHealthStore.SelectionDecision? = null,
    )

    /**
     * Deduplicates, language-filters, and sorts candidate links by smart composite score
     * (or manual order when [mode] is [SmartSourceMode.MANUAL]).
     */
    fun rankCandidates(
        context: Context?,
        apiName: String?,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        mode: SmartSourceMode,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        preferredUrl: String? = null,
        showKey: String? = null,
        audioMode: AudioLanguageMode? = null,
        skippedReasons: MutableList<String>? = null,
    ): List<VideoLink> {
        val resolvedLangMode = audioMode ?: SourceSelectionStore.getAudioLanguageMode(context)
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

        // Strict English-only mode filters out explicitly non-English-only links whenever
        // at least one non-filtered candidate exists (or strictly returns empty if desired).
        val langFiltered = if (resolvedLangMode == AudioLanguageMode.ENGLISH_ONLY) {
            val kept = deduped.filter { item ->
                val drop = SourceLanguage.isExplicitNonEnglish(item.first)
                if (drop && skippedReasons != null && skippedReasons.size < 6) {
                    val nm = SourceSelectionStore.cleanSourceName(item.first?.source, item.first?.name) ?: "mirror"
                    skippedReasons.add("$nm: non-English filtered")
                }
                !drop
            }
            if (kept.isNotEmpty()) kept else emptyList()
        } else {
            deduped
        }
        if (langFiltered.isEmpty()) return emptyList()

        // Minimum 1080p floor in smart modes: drop known <1080p whenever any >=1080p or untagged link exists.
        val qualityFiltered = if (mode != SmartSourceMode.MANUAL) {
            val atLeast1080 = langFiltered.filter { item ->
                val q = item.first?.quality ?: 0
                q <= 0 || q >= Qualities.P1080.value
            }
            if (atLeast1080.isNotEmpty()) {
                if (skippedReasons != null && atLeast1080.size < langFiltered.size) {
                    val dropped = langFiltered.size - atLeast1080.size
                    skippedReasons.add("$dropped link(s) < 1080p skipped")
                }
                atLeast1080
            } else {
                langFiltered
            }
        } else {
            langFiltered
        }

        if (mode == SmartSourceMode.MANUAL) {
            return qualityFiltered.sortedWith(
                compareBy<VideoLink>(
                    { if (preferredUrl != null && it.first?.url == preferredUrl) -1 else 0 },
                    {
                        val tier = SourceLanguage.classifyLink(it.first)
                        if (resolvedLangMode == AudioLanguageMode.ENGLISH_PRIORITY && tier == LinkLanguageTier.NON_ENGLISH_ONLY) 1 else 0
                    },
                    { -SourceSelectionStore.getLinkPriority(context, apiName, it.first, contentBucket) },
                )
            )
        }

        return qualityFiltered.sortedWith(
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
                    showKey = showKey,
                    audioMode = resolvedLangMode,
                )
                if (preferredUrl != null && link.url == preferredUrl &&
                    !SourceHealthStore.isCoolingDown(context, apiName, link, contentBucket) &&
                    !(resolvedLangMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(link)) &&
                    (link.quality <= 0 || link.quality >= Qualities.P1080.value)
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
        for (item in ranked) {
            if (chosen.size >= limit) break
            val cdn = SourceHealthStore.normalizeCdnGroup(item.first?.url)
            if (seenCdns.add(cdn)) {
                chosen.add(item)
            }
        }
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
        showKey: String? = null,
        audioMode: AudioLanguageMode? = null,
    ): RaceResult {
        val resolvedLangMode = audioMode ?: SourceSelectionStore.getAudioLanguageMode(context)
        val skipped = mutableListOf<String>()
        val ranked = rankCandidates(
            context = context,
            apiName = apiName,
            candidates = candidates,
            erroredLinks = erroredLinks,
            mode = mode,
            contentBucket = contentBucket,
            preferredUrl = preferredUrl,
            showKey = showKey,
            audioMode = resolvedLangMode,
            skippedReasons = skipped,
        )
        if (ranked.isEmpty()) {
            return RaceResult(null, null, emptyList(), emptyList())
        }

        // Capture top skipped cooldown / non-English hints for the "Last Auto-Pick" sheet.
        for (item in candidates) {
            if (skipped.size >= 6) break
            val ext = item.first ?: continue
            val nm = SourceSelectionStore.cleanSourceName(ext.source, ext.name) ?: continue
            val cdMs = SourceHealthStore.getCooldownRemainingMs(context, apiName, ext, contentBucket)
            if (cdMs > 0L) {
                val mins = ((cdMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                val note = "$nm: cooldown ${mins}m"
                if (note !in skipped) skipped.add(note)
            } else if (resolvedLangMode == AudioLanguageMode.ENGLISH_PRIORITY &&
                SourceLanguage.isExplicitNonEnglish(ext)
            ) {
                val note = "$nm: deprioritized (non-English)"
                if (note !in skipped) skipped.add(note)
            }
        }

        // Manual mode: respect user's exact order without racing other sources.
        if (mode == SmartSourceMode.MANUAL) {
            val first = ranked.first()
            val decision = first.first?.let { ext ->
                SourceHealthStore.SelectionDecision(
                    apiName = apiName.orEmpty(),
                    sourceName = SourceSelectionStore.cleanSourceName(ext.source, ext.name) ?: ext.name,
                    qualityLabel = SourceSelectionStore.formatQualityLabel(ext.quality),
                    languageLabel = SourceLanguage.classifyLink(ext).label,
                    ttfbMs = 0L,
                    reason = "Manual order (${resolvedLangMode.label})",
                    skipped = skipped.take(6),
                )
            }
            if (decision != null) SourceHealthStore.recordDecision(decision)
            return RaceResult(first, null, emptyList(), emptyList(), decision)
        }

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
                    val isAtLeast1080 = next.link.quality >= Qualities.P1080.value || next.link.quality <= 0
                    val isGoodLang = resolvedLangMode == AudioLanguageMode.ANY ||
                        !SourceLanguage.isExplicitNonEnglish(next.link)
                    val mRank = SourceSelectionStore.getSourceRank(context, apiName, next.link)

                    val stopEarly = when (mode) {
                        SmartSourceMode.INSTANT -> isGoodLang && isAtLeast1080
                        SmartSourceMode.BALANCED -> isGoodLang && isTopQ && mRank in 0..1
                        SmartSourceMode.BEST_QUALITY -> isGoodLang && isTopQ && mRank == 0
                        SmartSourceMode.MANUAL -> true
                    }
                    if (stopEarly) break
                } else {
                    failed.add(next)
                    if (skipped.size < 6) {
                        val nm = SourceSelectionStore.cleanSourceName(next.link.source, next.link.name) ?: "mirror"
                        skipped.add("$nm: ${next.failureReason ?: "probe failed"}")
                    }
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
                    showKey = showKey,
                    audioMode = resolvedLangMode,
                )
                if (preferredUrl != null && probe.link.url == preferredUrl &&
                    !(resolvedLangMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(probe.link))
                ) {
                    score += 20.0
                }
                score
            }!!
            val winnerLink = probeMap[bestProbe.link] ?: (bestProbe.link to null)
            val langTier = SourceLanguage.classifyLink(bestProbe.link)
            val decision = SourceHealthStore.SelectionDecision(
                apiName = apiName.orEmpty(),
                sourceName = SourceSelectionStore.cleanSourceName(bestProbe.link.source, bestProbe.link.name) ?: bestProbe.link.name,
                qualityLabel = SourceSelectionStore.formatQualityLabel(bestProbe.link.quality),
                languageLabel = langTier.label,
                ttfbMs = bestProbe.ttfbMs,
                reason = "${mode.label} • ${verified.size}/${pool.size} verified • ${resolvedLangMode.label}",
                skipped = skipped.take(6),
            )
            SourceHealthStore.recordDecision(decision)
            return RaceResult(winnerLink, bestProbe, verified, failed, decision)
        }

        val tried = pool.toSet()
        val fallback = ranked.firstOrNull { it !in tried } ?: ranked.first()
        val decision = fallback.first?.let { ext ->
            SourceHealthStore.SelectionDecision(
                apiName = apiName.orEmpty(),
                sourceName = SourceSelectionStore.cleanSourceName(ext.source, ext.name) ?: ext.name,
                qualityLabel = SourceSelectionStore.formatQualityLabel(ext.quality),
                languageLabel = SourceLanguage.classifyLink(ext).label,
                ttfbMs = 0L,
                reason = "Fallback after ${failed.size} failed probes",
                skipped = skipped.take(6),
            )
        }
        if (decision != null) SourceHealthStore.recordDecision(decision)
        return RaceResult(fallback, null, verified, failed, decision)
    }

    /**
     * Checks whether a strictly better-quality healthy link exists compared to [activeLink]
     * while respecting [AudioLanguageMode] (never offering a 4K Telugu upgrade in English modes).
     */
    fun findBetterQualityUpgrade(
        context: Context?,
        apiName: String?,
        activeLink: VideoLink?,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        showKey: String? = null,
        audioMode: AudioLanguageMode? = null,
    ): VideoLink? {
        val current = activeLink?.first ?: return null
        val currentRank = SourceSelectionStore.getQualityRank(current.quality)
        if (currentRank <= 0) return null
        val resolvedLangMode = audioMode ?: SourceSelectionStore.getAudioLanguageMode(context)
        val currentCdnKey = StreamProber.canonicalDedupeKey(current)

        return candidates
            .asSequence()
            .filter { it !in erroredLinks && it != activeLink }
            .filter { item ->
                val link = item.first ?: return@filter false
                if (!StreamProber.isProbableHttpLink(link)) return@filter false
                if (StreamProber.canonicalDedupeKey(link) == currentCdnKey) return@filter false
                if (SourceHealthStore.isCoolingDown(context, apiName, link, contentBucket)) return@filter false
                if (resolvedLangMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(link)) {
                    return@filter false
                }
                if (SourceSelectionStore.getSmartMode(context) != SmartSourceMode.MANUAL &&
                    link.quality in 1 until Qualities.P1080.value
                ) {
                    return@filter false
                }
                val qRank = SourceSelectionStore.getQualityRank(link.quality)
                qRank in 0 until currentRank
            }
            .maxByOrNull { item ->
                val link = item.first!!
                val qRank = SourceSelectionStore.getQualityRank(link.quality)
                val mRank = SourceSelectionStore.getSourceRank(context, apiName, link)
                SourceHealthStore.computeCompositeScore(
                    context = context,
                    apiName = apiName,
                    link = link,
                    qualityRank = qRank,
                    manualRank = mRank,
                    contentBucket = contentBucket,
                    showKey = showKey,
                    audioMode = resolvedLangMode,
                )
            }
    }
}
