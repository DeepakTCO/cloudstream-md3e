package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors

/**
 * Independent Source Selection store and smart racing engine for Downloads.
 *
 * Uses the same mechanism as playback auto-select:
 * - **1 main + 2 rolling background probes** across eligible unique mirrors.
 * - **Strict 4K rule for Downloads:** when `BEST_QUALITY` is selected here, ONLY 4K (`>=2160p`)
 *   mirrors are accepted; if none exist or pass probing, [DownloadRaceResult.missing4k] is `true`
 *   so the user is notified instead of silently downloading 1080p.
 * - Other smart modes (`INSTANT` / `BALANCED`) aim for `>=1080p`.
 * - Returns the winning mirror first followed by ranked failover mirrors so server errors
 *   automatically switch to the next best source.
 */
object DownloadSourceSelectionStore {
    private const val DIR_NAME = "download_source_selection"
    private const val FILE_NAME = "config.json"
    private const val ROLLING_BATCH_SIZE = 3 // 1 main + 2 rolling background checks

    private val lock = Any()
    private val writerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var loaded = false

    data class DownloadSourceConfig(
        val smartMode: String = SmartSourceMode.BALANCED.id,
        val audioLanguageMode: String = AudioLanguageMode.ENGLISH_PRIORITY.id,
        val qualityOrder: List<Int> = SourceSelectionStore.DEFAULT_QUALITY_ORDER,
        val blockedSources: Map<String, Set<String>> = emptyMap(),
        val lastDecision: SourceHealthStore.SelectionDecision? = null,
    )

    data class DownloadRaceResult(
        val rankedLinks: List<ExtractorLink>,
        val missing4k: Boolean = false,
        val decision: SourceHealthStore.SelectionDecision? = null,
    )

    private val _configFlow = MutableStateFlow(DownloadSourceConfig())
    val configFlow: StateFlow<DownloadSourceConfig> = _configFlow.asStateFlow()

    private fun resolveContext(context: Context?): Context? =
        context?.applicationContext ?: CloudStreamApp.context?.applicationContext

    private fun configFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun ensureLoaded(context: Context? = null): DownloadSourceConfig {
        if (loaded) return _configFlow.value
        val ctx = resolveContext(context) ?: return _configFlow.value
        synchronized(lock) {
            if (loaded) return _configFlow.value
            val file = configFile(ctx)
            val parsed = if (file.exists()) {
                runCatching { mapper.readValue<DownloadSourceConfig>(file) }
                    .onFailure { logError(it) }
                    .getOrDefault(DownloadSourceConfig())
            } else {
                DownloadSourceConfig()
            }
            _configFlow.value = parsed
            loaded = true
            return parsed
        }
    }

    private fun update(context: Context?, transform: (DownloadSourceConfig) -> DownloadSourceConfig) {
        val ctx = resolveContext(context)
        val next = synchronized(lock) {
            val current = ensureLoaded(ctx)
            val updated = transform(current)
            _configFlow.value = updated
            loaded = true
            updated
        }
        if (ctx != null) {
            writerExecutor.execute {
                runCatching {
                    val file = configFile(ctx)
                    file.parentFile?.mkdirs()
                    file.writeText(mapper.writeValueAsString(next))
                }.onFailure { logError(it) }
            }
        }
    }

    fun getSmartMode(context: Context? = null): SmartSourceMode =
        SmartSourceMode.fromId(ensureLoaded(context).smartMode)

    fun setSmartMode(context: Context?, mode: SmartSourceMode) =
        update(context) { it.copy(smartMode = mode.id) }

    fun getAudioLanguageMode(context: Context? = null): AudioLanguageMode =
        AudioLanguageMode.fromId(ensureLoaded(context).audioLanguageMode)

    fun setAudioLanguageMode(context: Context?, mode: AudioLanguageMode) =
        update(context) { it.copy(audioLanguageMode = mode.id) }

    fun getQualityOrder(context: Context? = null): List<Int> {
        val allowed = SourceSelectionStore.DEFAULT_QUALITY_ORDER.toSet()
        val deduped = ensureLoaded(context).qualityOrder.filter { it in allowed }.distinct().toMutableList()
        for (q in SourceSelectionStore.DEFAULT_QUALITY_ORDER) {
            if (q !in deduped) deduped.add(q)
        }
        return deduped
    }

    fun setQualityOrder(context: Context?, order: List<Int>) =
        update(context) { it.copy(qualityOrder = order.distinct()) }

    fun getBlockedSources(context: Context?, apiName: String): Set<String> =
        ensureLoaded(context).blockedSources[apiName].orEmpty()

    fun toggleBlockedSource(context: Context?, apiName: String, sourceName: String) {
        val clean = sourceName.trim().lowercase()
        if (apiName.isBlank() || clean.isBlank()) return
        update(context) { cfg ->
            val current = cfg.blockedSources[apiName].orEmpty().toMutableSet()
            if (!current.add(clean)) current.remove(clean)
            val nextMap = cfg.blockedSources.toMutableMap()
            if (current.isEmpty()) nextMap.remove(apiName) else nextMap[apiName] = current
            cfg.copy(blockedSources = nextMap)
        }
    }

    fun isLinkBlocked(context: Context?, apiName: String?, link: ExtractorLink?): Boolean {
        if (apiName.isNullOrBlank() || link == null) return false
        val blocked = getBlockedSources(context, apiName)
        if (blocked.isEmpty()) return false
        val name = SourceSelectionStore.cleanSourceName(link.source, link.name)?.trim()?.lowercase().orEmpty()
        return name.isNotBlank() && name in blocked
    }

    private fun recordDecision(context: Context?, decision: SourceHealthStore.SelectionDecision) =
        update(context) { it.copy(lastDecision = decision) }

    private fun qualityRank(order: List<Int>, quality: Int): Int {
        val idx = order.indexOf(quality)
        return if (idx >= 0) idx else order.size
    }

    /**
     * Automatically races download links using 1 main + 2 rolling background checks.
     * Strictly enforces 4K (`>=2160p`) when Download `BEST_QUALITY` is selected.
     */
    suspend fun resolveAndRankDownloadLinks(
        context: Context?,
        apiName: String?,
        links: Set<ExtractorLink>,
    ): DownloadRaceResult {
        if (links.isEmpty()) return DownloadRaceResult(emptyList())
        val cfg = ensureLoaded(context)
        val mode = SmartSourceMode.fromId(cfg.smartMode)
        val audioMode = AudioLanguageMode.fromId(cfg.audioLanguageMode)
        val qualityOrder = getQualityOrder(context)

        val unblocked = links.filter { !isLinkBlocked(context, apiName, it) }
        val pool = unblocked.ifEmpty { links.toList() }

        // Deduplicate identical canonical URLs.
        val seenKeys = LinkedHashSet<String>()
        val deduped = mutableListOf<ExtractorLink>()
        for (link in pool) {
            val key = if (StreamProber.isProbableHttpLink(link)) {
                StreamProber.canonicalDedupeKey(link)
            } else {
                link.url
            }
            if (seenKeys.add(key)) deduped.add(link)
        }

        val langFiltered = if (audioMode == AudioLanguageMode.ENGLISH_ONLY) {
            deduped.filter { !SourceLanguage.isExplicitNonEnglish(it) }.ifEmpty { emptyList() }
        } else {
            deduped
        }
        if (langFiltered.isEmpty()) return DownloadRaceResult(emptyList())

        // Strict 4K rule for Download BEST_QUALITY mode.
        val qualityFiltered = if (mode == SmartSourceMode.BEST_QUALITY) {
            val only4k = langFiltered.filter { it.quality >= Qualities.P2160.value }
            if (only4k.isEmpty()) {
                return DownloadRaceResult(rankedLinks = emptyList(), missing4k = true)
            }
            only4k
        } else if (mode != SmartSourceMode.MANUAL) {
            val atLeast1080 = langFiltered.filter { it.quality >= Qualities.P1080.value || it.quality <= 0 }
            atLeast1080.ifEmpty { langFiltered }
        } else {
            langFiltered
        }

        // Initial ranking favoring quality order, English priority, and server health.
        val rankedInitial = qualityFiltered.sortedByDescending { link ->
            val qRank = qualityRank(qualityOrder, link.quality)
            val mRank = SourceSelectionStore.getSourceRank(context, apiName, link)
            SourceHealthStore.computeCompositeScore(
                context = context,
                apiName = apiName,
                link = link,
                qualityRank = qRank,
                manualRank = mRank,
                contentBucket = ContentBucket.OTHER,
                audioMode = audioMode,
            )
        }

        if (mode == SmartSourceMode.MANUAL) {
            val top = rankedInitial.first()
            val decision = SourceHealthStore.SelectionDecision(
                apiName = apiName.orEmpty(),
                sourceName = SourceSelectionStore.cleanSourceName(top.source, top.name) ?: top.name,
                qualityLabel = SourceSelectionStore.formatQualityLabel(top.quality),
                languageLabel = SourceLanguage.classifyLink(top).label,
                ttfbMs = 0L,
                reason = "Download Manual order",
                skipped = emptyList(),
            )
            recordDecision(context, decision)
            return DownloadRaceResult(rankedInitial, missing4k = false, decision = decision)
        }

        // Rolling probe in sets of 3 (1 main + 2 rolling background checks).
        val verified = mutableListOf<StreamProber.ProbeResult>()
        val skipped = mutableListOf<String>()
        val batches = rankedInitial.chunked(ROLLING_BATCH_SIZE)
        for (batch in batches) {
            val results = coroutineScope {
                batch.map { link ->
                    async {
                        StreamProber.probe(
                            context = context,
                            apiName = apiName,
                            link = link,
                            contentBucket = ContentBucket.OTHER,
                            patient = false,
                        )
                    }
                }.awaitAll()
            }
            for (res in results) {
                if (res.playable) {
                    verified.add(res)
                } else if (skipped.size < 6) {
                    val nm = SourceSelectionStore.cleanSourceName(res.link.source, res.link.name) ?: "mirror"
                    skipped.add("$nm: ${res.failureReason ?: "failed"}")
                }
            }
            // Stop probing once we have a strong verified winner (+ backups) for instant start.
            if (mode == SmartSourceMode.INSTANT && verified.isNotEmpty()) break
            if (verified.size >= 2) break
        }

        if (verified.isEmpty()) {
            if (mode == SmartSourceMode.BEST_QUALITY) {
                return DownloadRaceResult(rankedLinks = emptyList(), missing4k = true)
            }
            // Fall back to initial ranked list so download still attempts non-probed mirrors.
            return DownloadRaceResult(rankedInitial, missing4k = false)
        }

        val rankedVerified = verified.sortedByDescending { probe ->
            val qRank = qualityRank(qualityOrder, probe.link.quality)
            val mRank = SourceSelectionStore.getSourceRank(context, apiName, probe.link)
            var score = SourceHealthStore.computeCompositeScore(
                context = context,
                apiName = apiName,
                link = probe.link,
                qualityRank = qRank,
                manualRank = mRank,
                contentBucket = ContentBucket.OTHER,
                measuredTtfbMs = probe.ttfbMs,
                audioMode = audioMode,
            )
            probe.throughputMbps?.let { mbps -> score += (mbps.coerceAtMost(40.0) * 1.4) }
            if (com.lagradost.cloudstream3.ui.player.CS3IPlayer.isPixeldrainUrl(probe.link.url)) {
                score += when {
                    probe.ttfbMs <= 250L -> 24.0
                    probe.ttfbMs <= 450L -> 16.0
                    else -> 8.0
                }
            }
            score
        }

        val winner = rankedVerified.first()
        val verifiedLinks = rankedVerified.map { it.link }
        val remainder = rankedInitial.filter { it !in verifiedLinks }
        val finalOrder = verifiedLinks + remainder
        val speedNote = winner.throughputMbps?.let { " • %.1f Mbps".format(it) }.orEmpty()
        val decision = SourceHealthStore.SelectionDecision(
            apiName = apiName.orEmpty(),
            sourceName = SourceSelectionStore.cleanSourceName(winner.link.source, winner.link.name) ?: winner.link.name,
            qualityLabel = SourceSelectionStore.formatQualityLabel(winner.link.quality),
            languageLabel = SourceLanguage.classifyLink(winner.link).label,
            ttfbMs = winner.ttfbMs,
            reason = "Download ${mode.label}$speedNote • ${verified.size} verified",
            skipped = skipped,
        )
        recordDecision(context, decision)
        return DownloadRaceResult(finalOrder, missing4k = false, decision = decision)
    }
}
