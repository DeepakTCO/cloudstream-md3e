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
    private const val WAVE_SIZE = 5
    private const val MAX_WAVES = 2
    private const val BALANCED_WINDOW_MS = 350L
    private const val BEST_QUALITY_WINDOW_MS = 650L
    private const val OVERALL_RACE_TIMEOUT_MS = 2_000L
    private const val PROBED_4K_RECOMMENDED_MBPS = 10.0

    data class RaceResult(
        val winner: VideoLink?,
        val winnerProbe: StreamProber.ProbeResult?,
        val verified: List<StreamProber.ProbeResult>,
        val failed: List<StreamProber.ProbeResult>,
        val decision: SourceHealthStore.SelectionDecision? = null,
        val runnerUps: List<VideoLink> = emptyList(),
        val allProbesFailed: Boolean = false,
    )

    private fun isLinkStalled(link: com.lagradost.cloudstream3.utils.ExtractorLink?, stalledCdns: Set<String>): Boolean {
        if (link == null || stalledCdns.isEmpty()) return false
        val cdn = SourceHealthStore.normalizeCdnGroup(link.url)
        if (cdn in stalledCdns) return true
        val family = SourceHealthStore.stallFamilyKey(link)
        return family != null && family in stalledCdns
    }

    /**
     * Deduplicates, filters blocked sources & language, and sorts candidate links by smart composite
     * score (or manual order when [mode] is [SmartSourceMode.MANUAL]).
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
        stalledCdns: Set<String> = emptySet(),
        allowNon4kFallback: Boolean = false,
    ): List<VideoLink> {
        val resolvedLangMode = audioMode ?: SourceSelectionStore.getAudioLanguageMode(context)
        val usable = candidates.filter { item ->
            if (item in erroredLinks || (item.first == null && item.second == null)) return@filter false
            val blocked = SourceSelectionStore.isLinkBlocked(context, apiName, item.first)
            if (blocked && skippedReasons != null && skippedReasons.size < 6) {
                val nm = SourceSelectionStore.cleanSourceName(item.first?.source, item.first?.name) ?: "mirror"
                val note = "$nm: blocked by you"
                if (note !in skippedReasons) skippedReasons.add(note)
            }
            !blocked
        }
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

        // In BEST_QUALITY, prefer 4K streams when non-stalled 4K exists and the hard 5s budget
        // hasn't forced fast >=1080p fallback. In all other smart modes, enforce >=1080p floor.
        val qualityFiltered = if (mode == SmartSourceMode.BEST_QUALITY && !allowNon4kFallback) {
            val only4k = langFiltered.filter { item ->
                (item.first?.quality ?: 0) >= Qualities.P2160.value
            }
            val hasUnstalled4k = only4k.any { !isLinkStalled(it.first, stalledCdns) }
            if (only4k.isNotEmpty() && hasUnstalled4k) {
                if (skippedReasons != null && only4k.size < langFiltered.size) {
                    val dropped = langFiltered.size - only4k.size
                    skippedReasons.add("$dropped non-4K link(s) skipped (Best = 4K)")
                }
                only4k
            } else {
                val atLeast1080 = langFiltered.filter { item ->
                    val q = item.first?.quality ?: 0
                    q <= 0 || q >= Qualities.P1080.value
                }
                atLeast1080.ifEmpty { langFiltered }
            }
        } else if (mode != SmartSourceMode.MANUAL) {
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
            compareBy<VideoLink>(
                { item -> if (isLinkStalled(item.first, stalledCdns)) 1 else 0 },
                { item ->
                    val link = item.first
                    if (link == null) return@compareBy -50.0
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
                        !isLinkStalled(link, stalledCdns) &&
                        !SourceHealthStore.isCoolingDown(context, apiName, link, contentBucket) &&
                        !(resolvedLangMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(link)) &&
                        (link.quality <= 0 || link.quality >= Qualities.P1080.value)
                    ) {
                        score += 30.0
                    }
                    -score
                },
            )
        )
    }

    /** Selects up to [limit] candidates spread across distinct CDN groups so a single dead host doesn't fill all slots. */
    private fun selectDiverseCandidates(
        ranked: List<VideoLink>,
        limit: Int,
        alreadyTried: Set<VideoLink> = emptySet(),
        stalledCdns: Set<String> = emptySet(),
    ): List<VideoLink> {
        val remaining = ranked.filter { it !in alreadyTried }
        if (remaining.isEmpty()) return emptyList()
        val chosen = mutableListOf<VideoLink>()
        val seenFamilies = mutableSetOf<String>()
        val seenCdns = mutableSetOf<String>()

        // Pass 1: distinct non-stalled host families/CDNs (ensures Pixeldrain, Hub-Cloud, FSL, etc. all race together).
        for (item in remaining) {
            if (chosen.size >= limit) break
            val link = item.first
            if (isLinkStalled(link, stalledCdns)) continue
            val cdn = SourceHealthStore.normalizeCdnGroup(link?.url)
            val family = SourceHealthStore.stallFamilyKey(link) ?: cdn
            if (seenFamilies.add(family)) {
                seenCdns.add(cdn)
                chosen.add(item)
            }
        }
        // Pass 2: remaining distinct non-stalled CDN groups.
        if (chosen.size < limit) {
            for (item in remaining) {
                if (chosen.size >= limit) break
                val link = item.first
                if (isLinkStalled(link, stalledCdns)) continue
                val cdn = SourceHealthStore.normalizeCdnGroup(link?.url)
                if (seenCdns.add(cdn)) {
                    chosen.add(item)
                }
            }
        }
        // Pass 3: fill any leftover slots (including stalled families only if nothing else exists).
        if (chosen.size < limit) {
            for (item in remaining) {
                if (chosen.size >= limit) break
                if (item !in chosen) chosen.add(item)
            }
        }
        return chosen
    }

    private fun scoreVerifiedProbe(
        context: Context?,
        apiName: String?,
        probe: StreamProber.ProbeResult,
        contentBucket: ContentBucket,
        showKey: String?,
        resolvedLangMode: AudioLanguageMode,
        preferredUrl: String?,
        stalledCdns: Set<String>,
        allowNon4kFallback: Boolean,
    ): Double {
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
        val mbps = probe.throughputMbps
        if (mbps != null) {
            // Reward genuinely fast throughput (capped so quality still matters).
            score += (mbps.coerceAtMost(25.0) * 1.1)
            // Avoid auto-picking heavy 4K remuxes when measured burst speed can't sustain them smoothly.
            if (probe.link.quality >= Qualities.P2160.value && mbps < PROBED_4K_RECOMMENDED_MBPS) {
                score -= 24.0
            }
        } else if (com.lagradost.cloudstream3.ui.player.CS3IPlayer.isPixeldrainUrl(probe.link.url)) {
            // Pixeldrain uses a lightweight 2-byte probe to protect daily quota; score it fairly
            // from its TTFB instead of giving it 0 throughput points behind slower hosts.
            score += when {
                probe.ttfbMs <= 250L -> 22.0
                probe.ttfbMs <= 450L -> 16.0
                probe.ttfbMs <= 750L -> 10.0
                else -> 4.0
            }
        }
        if (allowNon4kFallback && probe.link.quality in Qualities.P1080.value until Qualities.P2160.value) {
            // Under the 5s emergency fallback, prefer crisp fast 1080p over heavy slow 4K.
            score += 18.0
        }
        if (isLinkStalled(probe.link, stalledCdns)) {
            score -= 45.0
        }
        if (preferredUrl != null && probe.link.url == preferredUrl &&
            !(resolvedLangMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(probe.link))
        ) {
            score += 20.0
        }
        return score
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
        stalledCdns: Set<String> = emptySet(),
        allowNon4kFallback: Boolean = false,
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
            stalledCdns = stalledCdns,
            allowNon4kFallback = allowNon4kFallback,
        )
        if (ranked.isEmpty()) {
            return RaceResult(null, null, emptyList(), emptyList(), allProbesFailed = false)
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

        // Manual mode: respect user's exact order without racing other sources (still excluding blocked).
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
            return RaceResult(first, null, emptyList(), emptyList(), decision, runnerUps = ranked.drop(1))
        }

        // For wave 2 fallback when BEST_QUALITY 4K links all fail, also prepare the >=1080p pool.
        val broader1080Pool = if (mode == SmartSourceMode.BEST_QUALITY && !allowNon4kFallback) {
            rankCandidates(
                context = context,
                apiName = apiName,
                candidates = candidates,
                erroredLinks = erroredLinks,
                mode = SmartSourceMode.INSTANT,
                contentBucket = contentBucket,
                preferredUrl = preferredUrl,
                showKey = showKey,
                audioMode = resolvedLangMode,
                stalledCdns = stalledCdns,
                allowNon4kFallback = true,
            ).filter { StreamProber.isProbableHttpLink(it.first) }
        } else {
            emptyList()
        }

        val httpRanked = ranked.filter { StreamProber.isProbableHttpLink(it.first) }
        if (httpRanked.isEmpty()) {
            return RaceResult(ranked.first(), null, emptyList(), emptyList(), runnerUps = ranked.drop(1))
        }

        val probeMap = (httpRanked + broader1080Pool).associateBy { it.first!! }
        val verified = mutableListOf<StreamProber.ProbeResult>()
        val failed = mutableListOf<StreamProber.ProbeResult>()
        val tried = mutableSetOf<VideoLink>()
        val raceStartMs = System.currentTimeMillis()
        val raceCapMs = if (allowNon4kFallback) 1_400L else OVERALL_RACE_TIMEOUT_MS
        val windowMs = when {
            allowNon4kFallback -> 0L
            mode == SmartSourceMode.INSTANT -> 0L
            mode == SmartSourceMode.BALANCED -> BALANCED_WINDOW_MS
            mode == SmartSourceMode.BEST_QUALITY -> BEST_QUALITY_WINDOW_MS
            else -> 0L
        }

        for (waveIdx in 0 until MAX_WAVES) {
            val elapsedBeforeWave = System.currentTimeMillis() - raceStartMs
            if (elapsedBeforeWave >= raceCapMs) break
            // If wave 1 failed on 4K-only, immediately widen wave 2 to >=1080p so we never miss the 5s budget.
            val activePoolSource = if (waveIdx > 0 && verified.isEmpty() && broader1080Pool.isNotEmpty()) {
                broader1080Pool
            } else {
                httpRanked
            }
            val wavePool = selectDiverseCandidates(activePoolSource, WAVE_SIZE, alreadyTried = tried, stalledCdns = stalledCdns)
            if (wavePool.isEmpty()) break
            tried.addAll(wavePool)

            val resultChannel = Channel<StreamProber.ProbeResult>(capacity = wavePool.size)
            var shouldStopAllWaves = false

            coroutineScope {
                wavePool.forEach { videoLink ->
                    val extLink = videoLink.first ?: return@forEach
                    async {
                        val res = StreamProber.probe(context, apiName, extLink, contentBucket)
                        resultChannel.trySend(res)
                    }
                }

                var received = 0
                var firstVerifiedAtMs: Long? = null

                while (received < wavePool.size) {
                    val now = System.currentTimeMillis()
                    val elapsedTotal = now - raceStartMs
                    if (elapsedTotal >= raceCapMs) {
                        shouldStopAllWaves = true
                        break
                    }

                    val waitMs = if (firstVerifiedAtMs == null) {
                        (raceCapMs - elapsedTotal).coerceAtLeast(50L)
                    } else {
                        val sinceFirst = now - firstVerifiedAtMs!!
                        val remainingWindow = windowMs - sinceFirst
                        if (remainingWindow <= 0L) {
                            shouldStopAllWaves = true
                            break
                        }
                        minOf(remainingWindow, raceCapMs - elapsedTotal).coerceAtLeast(50L)
                    }

                    val next = withTimeoutOrNull(waitMs) { resultChannel.receive() } ?: run {
                        shouldStopAllWaves = firstVerifiedAtMs != null || (System.currentTimeMillis() - raceStartMs) >= raceCapMs
                        break
                    }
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

                        val is4k = next.link.quality >= Qualities.P2160.value
                        val stopEarly = when {
                            allowNon4kFallback -> isGoodLang && isAtLeast1080
                            mode == SmartSourceMode.INSTANT -> isGoodLang && isAtLeast1080
                            mode == SmartSourceMode.BALANCED -> isGoodLang && isTopQ && mRank in 0..1
                            mode == SmartSourceMode.BEST_QUALITY -> isGoodLang && is4k
                            else -> true
                        }
                        if (stopEarly) {
                            shouldStopAllWaves = true
                            break
                        }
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

            if (shouldStopAllWaves || verified.isNotEmpty()) break
        }

        if (verified.isNotEmpty()) {
            val rankedVerified = verified.sortedByDescending { probe ->
                scoreVerifiedProbe(
                    context = context,
                    apiName = apiName,
                    probe = probe,
                    contentBucket = contentBucket,
                    showKey = showKey,
                    resolvedLangMode = resolvedLangMode,
                    preferredUrl = preferredUrl,
                    stalledCdns = stalledCdns,
                    allowNon4kFallback = allowNon4kFallback,
                )
            }
            val bestProbe = rankedVerified.first()
            val winnerLink = probeMap[bestProbe.link] ?: (bestProbe.link to null)
            val runnerUps = rankedVerified.drop(1).mapNotNull { probeMap[it.link] ?: (it.link to null) }
            val langTier = SourceLanguage.classifyLink(bestProbe.link)
            val speedSuffix = bestProbe.throughputMbps?.let { " • %.1f Mbps".format(it) }.orEmpty()
            val decision = SourceHealthStore.SelectionDecision(
                apiName = apiName.orEmpty(),
                sourceName = SourceSelectionStore.cleanSourceName(bestProbe.link.source, bestProbe.link.name) ?: bestProbe.link.name,
                qualityLabel = SourceSelectionStore.formatQualityLabel(bestProbe.link.quality),
                languageLabel = langTier.label,
                ttfbMs = bestProbe.ttfbMs,
                reason = "${mode.label} • ${verified.size}/${tried.size} verified$speedSuffix • ${resolvedLangMode.label}",
                skipped = skipped.take(6),
            )
            SourceHealthStore.recordDecision(decision)
            return RaceResult(
                winner = winnerLink,
                winnerProbe = bestProbe,
                verified = rankedVerified,
                failed = failed,
                decision = decision,
                runnerUps = runnerUps,
                allProbesFailed = false,
            )
        }

        val unprobed = httpRanked.firstOrNull { it !in tried }
        val nonHttp = ranked.firstOrNull { !StreamProber.isProbableHttpLink(it.first) }
        val fallback = unprobed ?: nonHttp
        val allFailed = fallback == null
        val decision = fallback?.first?.let { ext ->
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
        return RaceResult(
            winner = fallback,
            winnerProbe = null,
            verified = emptyList(),
            failed = failed,
            decision = decision,
            runnerUps = emptyList(),
            allProbesFailed = allFailed,
        )
    }

    /**
     * Checks whether a strictly better-quality healthy link exists compared to [activeLink]
     * while respecting [AudioLanguageMode] and user-blocked sources.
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
                if (SourceSelectionStore.isLinkBlocked(context, apiName, link)) return@filter false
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
