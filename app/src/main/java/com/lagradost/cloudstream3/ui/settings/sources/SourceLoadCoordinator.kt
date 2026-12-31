package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.SourceTargetHook
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates deliberate top-3 source targeting during a single `loadLinks` run.
 *
 * - Matched top-3 extractors execute immediately with zero waiting.
 * - Non-top-3 extractors briefly pause at [priorityGate] so top-3 extractors win network/CPU
 *   priority without starvation, then immediately run in the background once:
 *   - Playback starts early, OR
 *   - Top-3 extractors settle, OR
 *   - A short safety timeout expires (preventing deadlocks on sequential or stalling plugins).
 */
class SourceLoadCoordinator(
    private val context: Context?,
    val apiName: String,
    val topSources: List<SourceSelectionStore.SourceEntry>,
) : SourceTargetHook {
    companion object {
        // Balanced head-start windows so top-3 extractors get priority without stalling background sources.
        private const val NO_TOP_MATCH_GRACE_MS = 120L
        private const val TOP_HEAD_START_MS = 450L
        private val suffixTokens = setOf(
            "2160p", "1440p", "1080p", "720p", "480p", "360p", "240p", "144p",
            "4k", "uhd", "fhd", "hd", "sd", "hls", "mp4", "mkv", "sub", "dub",
            "eng", "en", "server", "auto", "stream", "backup", "mirror",
        )

        private val nonAlnumRegex = Regex("[^a-z0-9]+")

        private fun normalizeFast(value: String): String = buildString(value.length) {
            for (ch in value) {
                val c = ch.lowercaseChar()
                if (c in 'a'..'z' || c in '0'..'9') append(c)
            }
        }

        private fun baseNormalize(value: String): String {
            val parts = value.lowercase()
                .split(nonAlnumRegex)
                .filter { it.isNotBlank() }
                .toMutableList()
            while (parts.size > 1 && parts.last() in suffixTokens) {
                parts.removeAt(parts.lastIndex)
            }
            return parts.joinToString("")
        }
    }

    private class PreparedTopSource(
        val entry: SourceSelectionStore.SourceEntry,
        val normName: String,
        val baseNormName: String,
        val lowerExtractors: Set<String>,
    )

    private val preparedTop: List<PreparedTopSource> = topSources.map { entry ->
        PreparedTopSource(
            entry = entry,
            normName = normalizeFast(entry.name),
            baseNormName = baseNormalize(entry.name),
            lowerExtractors = entry.extractorNames
                .mapNotNull { it.trim().lowercase().takeIf(String::isNotBlank) }
                .toSet(),
        )
    }

    private val priorityGate = CompletableDeferred<Unit>()
    private val topStartedCount = AtomicInteger(0)
    private val topActiveCount = AtomicInteger(0)
    private val rankStarted = ConcurrentHashMap<Int, AtomicInteger>()
    private val rankActive = ConcurrentHashMap<Int, AtomicInteger>()
    private val rankCompleted = ConcurrentHashMap<Int, AtomicInteger>()
    private val rankEmitted = ConcurrentHashMap<Int, AtomicInteger>()

    private fun hostMatches(candidateHost: String?, savedHost: String): Boolean {
        if (candidateHost.isNullOrBlank()) return false
        return candidateHost == savedHost || candidateHost.endsWith(".$savedHost")
    }

    override fun matchTopPriority(extractorName: String, inputUrl: String, mainUrl: String): Int {
        if (preparedTop.isEmpty()) return -1
        val cleanExtractor = extractorName.trim().lowercase()
        val normExtractor = if (cleanExtractor.isNotEmpty()) normalizeFast(cleanExtractor) else ""
        val inputHost = SourceSelectionStore.extractHost(inputUrl)
        val mainHost = SourceSelectionStore.extractHost(mainUrl)
        val isAutoMode = SourceSelectionStore.getSmartMode(context) != SmartSourceMode.MANUAL

        preparedTop.forEachIndexed { index, prepared ->
            // In auto modes, skip gating on sources whose matched host is actively cooling down.
            if (isAutoMode && !inputHost.isNullOrBlank()) {
                val cdn = SourceHealthStore.normalizeCdnGroup(inputUrl)
                val snap = SourceHealthStore.ensureLoaded(context)
                val net = SourceHealthStore.detectNetworkKind(context)
                val until = snap.hostStats["$cdn|${net.id}"]?.cooldownUntilMs ?: 0L
                if (until > System.currentTimeMillis()) return@forEachIndexed
            }
            if (cleanExtractor.isNotEmpty() && cleanExtractor in prepared.lowerExtractors) {
                return index
            }
            if (prepared.entry.hosts.any { saved -> hostMatches(inputHost, saved) || hostMatches(mainHost, saved) }) {
                return index
            }
            if (normExtractor.length >= 3 && prepared.normName == normExtractor) {
                return index
            }
            if (normExtractor.length >= 4 && prepared.baseNormName == normExtractor) {
                return index
            }
        }
        return -1
    }

    override fun onExtractorStart(inputUrl: String, extractorName: String, priorityIndex: Int) {
        topStartedCount.incrementAndGet()
        topActiveCount.incrementAndGet()
        rankStarted.getOrPut(priorityIndex) { AtomicInteger(0) }.incrementAndGet()
        rankActive.getOrPut(priorityIndex) { AtomicInteger(0) }.incrementAndGet()
    }

    override fun onExtractorLink(inputUrl: String, extractorName: String, link: ExtractorLink) {
        SourceSelectionStore.recordSource(
            context = context,
            apiName = apiName,
            link = link,
            inputUrl = inputUrl,
            extractorName = extractorName,
        )
        val rank = SourceSelectionStore.getSourceRank(context, apiName, link)
        if (rank in 0..2) {
            rankEmitted.getOrPut(rank) { AtomicInteger(0) }.incrementAndGet()
            if (rank == 0) {
                releaseGate()
            }
        }
    }

    /** Notifies the coordinator when a plugin emits a link directly without calling `loadExtractor`. */
    fun onDirectLink(link: ExtractorLink) {
        val rank = SourceSelectionStore.getSourceRank(context, apiName, link)
        if (rank in 0..2) {
            rankEmitted.getOrPut(rank) { AtomicInteger(0) }.incrementAndGet()
            if (rank == 0) {
                releaseGate()
            }
        }
    }

    override fun onExtractorFinish(
        inputUrl: String,
        extractorName: String,
        priorityIndex: Int,
        emittedCount: Int,
    ) {
        if (emittedCount > 0) {
            rankEmitted.getOrPut(priorityIndex) { AtomicInteger(0) }.addAndGet(emittedCount)
        }
        rankCompleted.getOrPut(priorityIndex) { AtomicInteger(0) }.incrementAndGet()
        rankActive.getOrPut(priorityIndex) { AtomicInteger(0) }.decrementAndGet()
        val remainingActive = topActiveCount.decrementAndGet()

        val rank0Emitted = (rankEmitted[0]?.get() ?: 0) > 0
        // Release immediately once rank-0 emits OR all started top-3 extractors have finished
        // (even if they returned 0 links), so other sources never wait on an unavailable top-3 source.
        if (rank0Emitted || remainingActive <= 0) {
            releaseGate()
        }
    }

    override suspend fun awaitPriorityGate() {
        if (preparedTop.isEmpty() || priorityGate.isCompleted) return

        if (topStartedCount.get() == 0) {
            withTimeoutOrNull(NO_TOP_MATCH_GRACE_MS) {
                priorityGate.await()
            }
            if (priorityGate.isCompleted) return
            if (topStartedCount.get() > 0 && topActiveCount.get() > 0) {
                withTimeoutOrNull(TOP_HEAD_START_MS - NO_TOP_MATCH_GRACE_MS) {
                    priorityGate.await()
                }
            }
            releaseGate()
            return
        }

        if (topActiveCount.get() > 0) {
            withTimeoutOrNull(TOP_HEAD_START_MS) {
                priorityGate.await()
            }
        }
        releaseGate()
    }

    /** True if a matched extractor for [rank] is currently running. */
    fun isTopRankActive(rank: Int): Boolean =
        (rankActive[rank]?.get() ?: 0) > 0

    /** True once a matched top-rank extractor finished and none of that rank are still running. */
    fun isTopRankSettled(rank: Int): Boolean {
        val completed = rankCompleted[rank]?.get() ?: 0
        val active = rankActive[rank]?.get() ?: 0
        return completed > 0 && active <= 0
    }

    /** Immediately opens the gate so non-top-3 extractors continue loading in the background. */
    fun releaseGate() {
        priorityGate.complete(Unit)
    }
}

object SourceLoadCoordinatorRegistry {
    private val active = ConcurrentHashMap<Pair<String, Int>, SourceLoadCoordinator>()

    fun register(apiName: String, episodeId: Int, coordinator: SourceLoadCoordinator) {
        active[apiName to episodeId] = coordinator
    }

    fun get(apiName: String?, episodeId: Int?): SourceLoadCoordinator? {
        if (apiName.isNullOrBlank() || episodeId == null) return null
        return active[apiName to episodeId]
    }

    fun release(apiName: String?, episodeId: Int?) {
        get(apiName, episodeId)?.releaseGate()
    }

    fun remove(apiName: String, episodeId: Int, coordinator: SourceLoadCoordinator) {
        coordinator.releaseGate()
        active.remove(apiName to episodeId, coordinator)
    }
}
