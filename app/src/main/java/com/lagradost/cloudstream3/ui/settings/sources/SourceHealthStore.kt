package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.roundToLong

enum class SmartSourceMode(val id: String, val label: String, val description: String) {
    INSTANT(
        id = "instant",
        label = "Instant",
        description = "First verified playable source starts right away",
    ),
    BALANCED(
        id = "balanced",
        label = "Balanced",
        description = "Quick ~1.2s race balancing speed, reliability, and quality",
    ),
    BEST_QUALITY(
        id = "best_quality",
        label = "Best",
        description = "Waits up to ~3.2s for healthy 4K / top preferred quality",
    ),
    MANUAL(
        id = "manual",
        label = "Manual",
        description = "Follows your exact dragged source order",
    );

    companion object {
        fun fromId(raw: String?): SmartSourceMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: BALANCED
    }
}

enum class BestQualityBehavior(val id: String, val label: String, val description: String) {
    FALLBACK_1080P(
        id = "fallback_1080p",
        label = "Allow 1080p",
        description = "Targets 4K first, then switches to 1080p if no fast 4K server is available",
    ),
    STRICT_4K(
        id = "strict_4k",
        label = "Strict 4K",
        description = "Only targets and plays 4K (2160p) streams — never falls back to 1080p",
    );

    companion object {
        fun fromId(raw: String?): BestQualityBehavior =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: FALLBACK_1080P
    }
}

enum class BalancedBehavior(val id: String, val label: String, val description: String) {
    ALLOW_720P(
        id = "allow_720p",
        label = "Allow 720p",
        description = "Prefers 1080p or higher, and drops lower only when nothing else is available",
    ),
    STRICT_1080P(
        id = "strict_1080p",
        label = "Strict 1080p",
        description = "Only auto-plays 1080p or higher (4K included), never 720p",
    );

    companion object {
        fun fromId(raw: String?): BalancedBehavior =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ALLOW_720P
    }
}

enum class ContentBucket(val id: String) {
    MOVIE("movie"),
    SERIES("series"),
    ANIME("anime"),
    ASIAN("asian"),
    BOLLYWOOD("bollywood"),
    OTHER("other");

    companion object {
        fun infer(
            apiName: String?,
            tvType: TvType?,
            tags: List<String>? = null,
            country: String? = null,
        ): ContentBucket {
            val tagHay = tags?.joinToString(" ")?.lowercase().orEmpty()
            val apiHay = apiName?.lowercase().orEmpty()
            val countryHay = country?.lowercase().orEmpty()
            return when {
                tvType == TvType.Anime || tvType == TvType.AnimeMovie || tvType == TvType.OVA -> ANIME
                tvType == TvType.AsianDrama || countryHay.contains("korea") || countryHay.contains("japan") -> ASIAN
                countryHay.contains("india") || tagHay.contains("bollywood") || apiHay.contains("bolly") -> BOLLYWOOD
                tvType == TvType.Movie || tvType == TvType.Torrent -> MOVIE
                tvType == TvType.TvSeries || tvType == TvType.Cartoon -> SERIES
                else -> OTHER
            }
        }
    }
}

enum class NetworkKind(val id: String) {
    WIFI("wifi"),
    CELLULAR("cell"),
    OTHER("other"),
}

/**
 * Persistent adaptive health store & global per-CDN circuit breaker.
 *
 * Stored separately in `filesDir/source_selection/health.json` so high-frequency probe/TTFB
 * updates never rewrite the user's ordering config (`config.json`).
 */
object SourceHealthStore {
    private const val DIR_NAME = "source_selection"
    private const val FILE_NAME = "health.json"
    private const val MAX_ENTRIES = 600

    private const val HALF_LIFE_MS = 12L * 60L * 60L * 1000L // 12 hours
    private const val COOLDOWN_TRANSIENT_MIN_MS = 15L * 60L * 1000L // 15 min
    private const val COOLDOWN_TRANSIENT_MAX_MS = 30L * 60L * 1000L // 30 min
    private const val COOLDOWN_BLOCK_MS = 45L * 60L * 1000L // 45 min (403/404/HTML)
    private const val COOLDOWN_QUOTA_MS = 2L * 60L * 60L * 1000L // 2 hr (429 quota)
    private val THEATER_PRINT_REGEX = Regex(
        """\b(hdcam|camrip|hdts|telesync|telecine|dvdscr|cam|ts|tc)\b|theater\s*print|theatre\s*print|predvd""",
        RegexOption.IGNORE_CASE,
    )
    private val THEATER_PRINT_URL_REGEX = Regex(
        """\b(hdcam|camrip|hdts|telesync|telecine|dvdscr|predvd)\b|theater\s*print|theatre\s*print""",
        RegexOption.IGNORE_CASE,
    )

    private val lock = Any()
    private val writerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var loaded = false

    private val _versionFlow = MutableStateFlow(0L)
    val versionFlow: StateFlow<Long> = _versionFlow.asStateFlow()

    private val _lastDecisionFlow = MutableStateFlow<SelectionDecision?>(null)
    val lastDecisionFlow: StateFlow<SelectionDecision?> = _lastDecisionFlow.asStateFlow()

    @Volatile
    private var state = HealthSnapshot()

    data class ShowWinner(
        val sourceName: String = "",
        val cdnGroup: String = "",
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    data class SelectionDecision(
        val apiName: String = "",
        val sourceName: String = "",
        val qualityLabel: String = "",
        val languageLabel: String = "",
        val ttfbMs: Long = 0L,
        val reason: String = "",
        val skipped: List<String> = emptyList(),
        val timestampMs: Long = System.currentTimeMillis(),
    )

    data class HealthStat(
        val successCount: Int = 0,
        val failureCount: Int = 0,
        val consecutiveFailures: Int = 0,
        val ewmaSuccessRate: Double = 0.75,
        val ewmaTtfbMs: Long = 0L,
        val ewmaStartMs: Long = 0L,
        val cooldownUntilMs: Long = 0L,
        val cooldownReason: String? = null,
        val lastHttpCode: Int? = null,
        val supportsRanges: Boolean? = null,
        val lastUpdatedMs: Long = System.currentTimeMillis(),
    )

    data class HealthSnapshot(
        val hostStats: Map<String, HealthStat> = emptyMap(),
        val sourceStats: Map<String, HealthStat> = emptyMap(),
        val showWinners: Map<String, ShowWinner> = emptyMap(),
        val estimatedBitrateBps: Long = 0L,
    )

    data class HealthSummary(
        val healthyHosts: Int,
        val coolingDownHosts: Int,
        val avgTtfbMs: Long,
        val topCoolingHosts: List<Pair<String, Long>>, // (host, remainingMs)
    )

    data class SourceHealthBadge(
        val label: String,
        val isCooldown: Boolean,
        val isHealthy: Boolean,
        val successRatePercent: Int,
        val ttfbMs: Long,
        val remainingCooldownMs: Long,
    )

    private fun resolveContext(context: Context?): Context? =
        context?.applicationContext ?: CloudStreamApp.context?.applicationContext

    private fun healthFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    private fun normalizeToken(value: String?): String =
        value.orEmpty().trim().lowercase().replace(Regex("[^a-z0-9]"), "")

    fun normalizeCdnGroup(url: String?): String {
        val rawHost = SourceSelectionStore.extractHost(url) ?: return "unknown"
        return when {
            rawHost.contains("pixeldrain.") -> "pixeldrain"
            rawHost.contains("fsl") || rawHost.contains("fastdl") -> "fsl:$rawHost"
            rawHost.contains("hubcloud") || rawHost.contains("hub-cloud") -> "hubcloud:$rawHost"
            rawHost.contains("hubdrive") -> "hubdrive:$rawHost"
            rawHost.endsWith(".r2.cloudflarestorage.com") -> "r2.cloudflarestorage"
            rawHost.endsWith(".r2.dev") -> "r2.dev"
            rawHost.endsWith(".workers.dev") -> "workers:$rawHost"
            else -> rawHost
        }
    }

    /**
     * Groups mirror labels that commonly share the same backend farm (notably Hub-Cloud / V-Cloud)
     * so a stall on one immediately jumps to a genuinely different host family (e.g. Pixeldrain).
     */
    fun stallFamilyKey(link: ExtractorLink?): String? {
        if (link == null) return null
        val combined = "${link.source} ${link.name} ${link.url}".lowercase()
        return when {
            combined.contains("hub-cloud") || combined.contains("hubcloud") ||
                combined.contains("v-cloud") || combined.contains("vcloud") -> "family:hub_vcloud"
            combined.contains("pixeldrain") -> "family:pixeldrain"
            combined.contains("fsl") || combined.contains("fastdl") -> "family:fsl"
            else -> null
        }
    }

    @Volatile
    private var cachedNetworkKind: NetworkKind = NetworkKind.OTHER
    @Volatile
    private var cachedNetworkKindAtMs: Long = 0L

    fun detectNetworkKind(context: Context?): NetworkKind {
        val now = android.os.SystemClock.elapsedRealtime()
        if (cachedNetworkKindAtMs > 0L && (now - cachedNetworkKindAtMs) < 4_000L) {
            return cachedNetworkKind
        }
        val ctx = resolveContext(context) ?: return NetworkKind.OTHER
        val kind = try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return NetworkKind.OTHER
            val net = cm.activeNetwork ?: return NetworkKind.OTHER
            val caps = cm.getNetworkCapabilities(net) ?: return NetworkKind.OTHER
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkKind.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkCapabilities.CELLULAR
                else -> NetworkKind.OTHER
            }
        } catch (_: Throwable) {
            NetworkKind.OTHER
        }
        cachedNetworkKind = kind
        cachedNetworkKindAtMs = now
        return kind
    }

    fun isMeteredConnection(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return false
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            cm.isActiveNetworkMetered
        } catch (_: Throwable) {
            false
        }
    }

    private fun hostKey(cdnGroup: String, net: NetworkKind): String = "$cdnGroup|${net.id}"

    private fun sourceKey(
        apiName: String?,
        sourceName: String?,
        cdnGroup: String,
        bucket: ContentBucket,
        net: NetworkKind,
    ): String = "${normalizeToken(apiName)}|${normalizeToken(sourceName)}|$cdnGroup|${bucket.id}|${net.id}"

    fun ensureLoaded(context: Context?): HealthSnapshot {
        if (loaded) return state
        val ctx = resolveContext(context) ?: return state
        synchronized(lock) {
            if (loaded) return state
            val file = healthFile(ctx)
            state = if (file.exists()) {
                try {
                    mapper.readValue<HealthSnapshot>(file.readText())
                } catch (e: Exception) {
                    logError(e)
                    HealthSnapshot()
                }
            } else {
                HealthSnapshot()
            }
            loaded = true
            _versionFlow.value = _versionFlow.value + 1L
            return state
        }
    }

    private fun persistAsync(context: Context, snapshot: HealthSnapshot) {
        writerExecutor.execute {
            try {
                val file = healthFile(context)
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                mapper.writeValue(tmp, snapshot)
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            } catch (e: Exception) {
                logError(e)
            }
        }
    }

    private fun decayedSuccessRate(stat: HealthStat, nowMs: Long): Double {
        val ageMs = (nowMs - stat.lastUpdatedMs).coerceAtLeast(0L).toDouble()
        val weight = exp(-ageMs / HALF_LIFE_MS.toDouble()).coerceIn(0.05, 1.0)
        // Gently pull stale stats back toward neutral prior (0.72) so recovered hosts get retried.
        return stat.ewmaSuccessRate * weight + 0.72 * (1.0 - weight)
    }

    private fun pruneMap(map: Map<String, HealthStat>): Map<String, HealthStat> {
        if (map.size <= MAX_ENTRIES) return map
        return map.entries
            .sortedByDescending { it.value.lastUpdatedMs }
            .take(MAX_ENTRIES)
            .associate { it.key to it.value }
    }

    private fun applySuccess(
        prev: HealthStat?,
        ttfbMs: Long?,
        startMs: Long?,
        supportsRanges: Boolean?,
        nowMs: Long,
    ): HealthStat {
        val base = prev ?: HealthStat(lastUpdatedMs = nowMs)
        val alpha = 0.30
        val prior = decayedSuccessRate(base, nowMs)
        val nextRate = (prior * (1.0 - alpha) + 1.0 * alpha).coerceIn(0.0, 1.0)
        val nextTtfb = when {
            ttfbMs == null || ttfbMs <= 0L -> base.ewmaTtfbMs
            base.ewmaTtfbMs <= 0L -> ttfbMs.coerceIn(1L, 30_000L)
            else -> ((base.ewmaTtfbMs * 0.7) + (ttfbMs.coerceIn(1L, 30_000L) * 0.3)).roundToLong()
        }
        val nextStart = when {
            startMs == null || startMs <= 0L -> base.ewmaStartMs
            base.ewmaStartMs <= 0L -> startMs.coerceIn(1L, 60_000L)
            else -> ((base.ewmaStartMs * 0.7) + (startMs.coerceIn(1L, 60_000L) * 0.3)).roundToLong()
        }
        return base.copy(
            successCount = (base.successCount + 1).coerceAtMost(5_000),
            consecutiveFailures = 0,
            ewmaSuccessRate = nextRate,
            ewmaTtfbMs = nextTtfb,
            ewmaStartMs = nextStart,
            cooldownUntilMs = 0L,
            cooldownReason = null,
            lastHttpCode = 200,
            supportsRanges = supportsRanges ?: base.supportsRanges,
            lastUpdatedMs = nowMs,
        )
    }

    private fun applyFailure(
        prev: HealthStat?,
        httpCode: Int?,
        isTimeout: Boolean,
        isHtmlError: Boolean,
        isHostLevel: Boolean,
        nowMs: Long,
    ): HealthStat {
        val base = prev ?: HealthStat(lastUpdatedMs = nowMs)
        val nextStreak = (base.consecutiveFailures + 1).coerceAtMost(100)
        val prior = decayedSuccessRate(base, nowMs)
        val penaltyWeight = when {
            httpCode == 429 -> 0.50
            httpCode == 403 || httpCode == 404 || httpCode == 410 || isHtmlError -> 0.45
            httpCode == 401 -> 0.40
            httpCode != null && httpCode >= 500 -> 0.35
            isTimeout -> 0.25
            else -> 0.25
        }
        val nextRate = (prior * (1.0 - penaltyWeight)).coerceIn(0.0, 1.0)

        val (cooldownMs, reason) = when {
            httpCode == 429 -> COOLDOWN_QUOTA_MS to "HTTP 429 quota"
            isHtmlError -> COOLDOWN_BLOCK_MS to "Cloudflare / HTML block"
            httpCode == 401 -> {
                if (!isHostLevel && nextStreak >= 2) COOLDOWN_BLOCK_MS to "HTTP 401 auth"
                else 0L to null
            }
            httpCode == 403 || httpCode == 404 || httpCode == 410 -> {
                if (!isHostLevel || nextStreak >= 2) COOLDOWN_BLOCK_MS to "HTTP $httpCode"
                else 0L to null
            }
            httpCode != null && httpCode >= 500 -> {
                if (nextStreak >= 2) COOLDOWN_TRANSIENT_MIN_MS to "HTTP $httpCode"
                else 0L to null
            }
            isTimeout -> {
                if (nextStreak >= 3) COOLDOWN_TRANSIENT_MAX_MS to "Repeated timeouts"
                else if (nextStreak == 2 && !isHostLevel) COOLDOWN_TRANSIENT_MIN_MS to "Timeouts"
                else 0L to null
            }
            nextStreak >= 3 -> COOLDOWN_TRANSIENT_MIN_MS to "Repeated errors"
            else -> 0L to null
        }

        val until = if (cooldownMs > 0L) maxOf(base.cooldownUntilMs, nowMs + cooldownMs) else base.cooldownUntilMs
        return base.copy(
            failureCount = (base.failureCount + 1).coerceAtMost(5_000),
            consecutiveFailures = nextStreak,
            ewmaSuccessRate = nextRate,
            cooldownUntilMs = until,
            cooldownReason = reason ?: base.cooldownReason,
            lastHttpCode = httpCode ?: base.lastHttpCode,
            lastUpdatedMs = nowMs,
        )
    }

    fun recordProbeSuccess(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        ttfbMs: Long,
        supportsRanges: Boolean?,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ) {
        val url = link?.url ?: return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val net = detectNetworkKind(ctx)
        val cdn = normalizeCdnGroup(url)
        val hKey = hostKey(cdn, net)
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name)
        val sKey = sourceKey(apiName, srcName, cdn, contentBucket, net)

        val snapshot = synchronized(lock) {
            val nextHost = pruneMap(state.hostStats + (hKey to applySuccess(state.hostStats[hKey], ttfbMs, null, supportsRanges, now)))
            val nextSrc = pruneMap(state.sourceStats + (sKey to applySuccess(state.sourceStats[sKey], ttfbMs, null, supportsRanges, now)))
            state.copy(hostStats = nextHost, sourceStats = nextSrc).also {
                state = it
                _versionFlow.value = _versionFlow.value + 1L
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun recordProbeFailure(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        httpCode: Int?,
        isTimeout: Boolean,
        isHtmlError: Boolean,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ) {
        val url = link?.url ?: return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val net = detectNetworkKind(ctx)
        val cdn = normalizeCdnGroup(url)
        val hKey = hostKey(cdn, net)
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name)
        val sKey = sourceKey(apiName, srcName, cdn, contentBucket, net)

        // Single 401/404/410 on a tokenized or file URL shouldn't quarantine the whole CDN.
        val propagateToHost = httpCode == 429 || isHtmlError || (httpCode != 401 && httpCode != 404 && httpCode != 410)
        val snapshot = synchronized(lock) {
            val nextHost = if (propagateToHost) {
                pruneMap(state.hostStats + (hKey to applyFailure(state.hostStats[hKey], httpCode, isTimeout, isHtmlError, true, now)))
            } else {
                state.hostStats
            }
            val nextSrc = pruneMap(state.sourceStats + (sKey to applyFailure(state.sourceStats[sKey], httpCode, isTimeout, isHtmlError, false, now)))
            state.copy(hostStats = nextHost, sourceStats = nextSrc).also {
                state = it
                _versionFlow.value = _versionFlow.value + 1L
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun recordPlaybackSuccess(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        startMs: Long,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ) {
        val url = link?.url ?: return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val net = detectNetworkKind(ctx)
        val cdn = normalizeCdnGroup(url)
        val hKey = hostKey(cdn, net)
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name)
        val sKey = sourceKey(apiName, srcName, cdn, contentBucket, net)

        val snapshot = synchronized(lock) {
            val nextHost = pruneMap(state.hostStats + (hKey to applySuccess(state.hostStats[hKey], null, startMs, null, now)))
            val nextSrc = pruneMap(state.sourceStats + (sKey to applySuccess(state.sourceStats[sKey], null, startMs, null, now)))
            state.copy(hostStats = nextHost, sourceStats = nextSrc).also {
                state = it
                _versionFlow.value = _versionFlow.value + 1L
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun recordPlaybackFailure(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        httpCode: Int?,
        isTimeout: Boolean,
        isByteRangeError: Boolean,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ) {
        val url = link?.url ?: return
        // Byte-range 2008 / 416 errors mean cache mismatch / non-range server, NOT a dead server.
        if (isByteRangeError) {
            val ctx = resolveContext(context) ?: return
            ensureLoaded(ctx)
            val net = detectNetworkKind(ctx)
            val cdn = normalizeCdnGroup(url)
            val hKey = hostKey(cdn, net)
            val snapshot = synchronized(lock) {
                val prev = state.hostStats[hKey] ?: HealthStat()
                val nextHost = state.hostStats + (hKey to prev.copy(supportsRanges = false, lastUpdatedMs = System.currentTimeMillis()))
                state.copy(hostStats = pruneMap(nextHost)).also {
                    state = it
                    _versionFlow.value = _versionFlow.value + 1L
                }
            }
            persistAsync(ctx, snapshot)
            return
        }
        recordProbeFailure(
            context = context,
            apiName = apiName,
            link = link,
            httpCode = httpCode,
            isTimeout = isTimeout,
            isHtmlError = false,
            contentBucket = contentBucket,
        )
    }

    /** Returns remaining cooldown ms (> 0 if cooling down), or 0L if healthy / half-open. */
    fun getCooldownRemainingMs(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ): Long {
        val url = link?.url ?: return 0L
        val ctx = resolveContext(context)
        val snap = ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val net = detectNetworkKind(ctx)
        val cdn = normalizeCdnGroup(url)
        val hostCooldown = (snap.hostStats[hostKey(cdn, net)]?.cooldownUntilMs ?: 0L) - now
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name)
        val srcCooldown = (snap.sourceStats[sourceKey(apiName, srcName, cdn, contentBucket, net)]?.cooldownUntilMs ?: 0L) - now
        return maxOf(hostCooldown, srcCooldown, 0L)
    }

    fun isCoolingDown(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ): Boolean = getCooldownRemainingMs(context, apiName, link, contentBucket) > 0L

    fun knownSupportsRanges(context: Context?, url: String?): Boolean? {
        if (url.isNullOrBlank()) return null
        val ctx = resolveContext(context)
        val snap = ensureLoaded(ctx)
        val net = detectNetworkKind(ctx)
        return snap.hostStats[hostKey(normalizeCdnGroup(url), net)]?.supportsRanges
    }

    fun recordShowWinner(
        context: Context?,
        showKey: String?,
        link: ExtractorLink?,
    ) {
        val cleanKey = showKey?.trim()?.lowercase().orEmpty()
        val url = link?.url ?: return
        if (cleanKey.isBlank()) return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name).orEmpty()
        val cdn = normalizeCdnGroup(url)
        val winner = ShowWinner(sourceName = srcName, cdnGroup = cdn, updatedAtMs = System.currentTimeMillis())
        val snapshot = synchronized(lock) {
            val pruned = (state.showWinners + (cleanKey to winner))
                .entries
                .sortedByDescending { it.value.updatedAtMs }
                .take(150)
                .associate { it.key to it.value }
            state.copy(showWinners = pruned).also {
                state = it
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun recordBandwidthEstimate(context: Context?, bitrateBps: Long) {
        if (bitrateBps <= 100_000L) return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val clamped = bitrateBps.coerceIn(100_000L, 500_000_000L)
        val snapshot = synchronized(lock) {
            val prev = state.estimatedBitrateBps
            val next = if (prev <= 0L) clamped else ((prev * 0.65) + (clamped * 0.35)).roundToLong()
            state.copy(estimatedBitrateBps = next).also {
                state = it
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun getEstimatedBitrateBps(context: Context?): Long =
        ensureLoaded(resolveContext(context)).estimatedBitrateBps

    fun recordDecision(decision: SelectionDecision) {
        _lastDecisionFlow.value = decision
    }

    /**
     * Higher score = better candidate.
     * Combines language priority, decayed reliability, latency (TTFB/start), quality preference
     * (bandwidth-aware for 4K), sticky show winner, hardware codec check, manual boost,
     * and heavy penalty for hosts currently in circuit-breaker cooldown.
     */
    fun computeCompositeScore(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        qualityRank: Int,
        manualRank: Int,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        measuredTtfbMs: Long? = null,
        showKey: String? = null,
        audioMode: AudioLanguageMode? = null,
    ): Double {
        if (link == null) return -1_000.0
        val ctx = resolveContext(context)
        val snap = ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val net = detectNetworkKind(ctx)
        val cdn = normalizeCdnGroup(link.url)
        val srcName = SourceSelectionStore.cleanSourceName(link.source, link.name)

        val hStat = snap.hostStats[hostKey(cdn, net)]
        val sStat = snap.sourceStats[sourceKey(apiName, srcName, cdn, contentBucket, net)]

        val hostRate = hStat?.let { decayedSuccessRate(it, now) } ?: 0.72
        val srcRate = sStat?.let { decayedSuccessRate(it, now) } ?: hostRate
        val combinedRate = (srcRate * 0.60) + (hostRate * 0.40)

        val latencyMs = (measuredTtfbMs?.takeIf { it > 0L })
            ?: sStat?.ewmaTtfbMs?.takeIf { it > 0L }
            ?: hStat?.ewmaTtfbMs?.takeIf { it > 0L }
            ?: sStat?.ewmaStartMs?.takeIf { it > 0L }?.let { it / 2L }
            ?: 700L

        // Quality score: 0..35 points based on user's quality priority order
        var qualityScore = ((9 - qualityRank.coerceIn(0, 9)) / 9.0) * 35.0
        val resolvedSmartMode = SourceSelectionStore.getSmartMode(ctx)
        // Minimum 1080p floor when smart selection is enabled: strongly push known <1080p below
        // every >=1080p or untagged stream so smart modes never pick 720p/480p if 1080p+ exists.
        if (resolvedSmartMode != SmartSourceMode.MANUAL && link.quality in 1 until 1080) {
            qualityScore -= 95.0
        }
        // Bandwidth-aware shaping: on slow connections (<6.5 Mbps) or cellular under 12 Mbps,
        // nudge 1080p gently above heavy 4K remuxes to avoid buffering loops.
        val isSlowLink = (snap.estimatedBitrateBps in 100_000L..6_500_000L) ||
            (net == NetworkKind.CELLULAR && snap.estimatedBitrateBps in 0L..12_000_000L)
        if (isSlowLink) {
            if (link.quality >= 2160) qualityScore -= 16.0
            else if (link.quality == 1080) qualityScore += 8.0
        }

        // Language score: English Priority / English Only / Any
        val resolvedLangMode = audioMode ?: SourceSelectionStore.getAudioLanguageMode(ctx)
        val langTier = SourceLanguage.classifyLink(link)
        val langScore = SourceLanguage.languageScoreAdjustment(langTier, resolvedLangMode)

        // Sticky winner boost for episodes of the same show
        val cleanShow = showKey?.trim()?.lowercase().orEmpty()
        val stickyBoost = if (cleanShow.isNotBlank()) {
            val winner = snap.showWinners[cleanShow]
            if (winner != null && winner.cdnGroup == cdn &&
                (winner.sourceName.isBlank() || winner.sourceName.equals(srcName, ignoreCase = true))
            ) 14.0 else 0.0
        } else 0.0

        // Hardware codec/HDR safety check
        val codecPenalty = SourceLanguage.DeviceCodecCaps.codecPenalty(link)

        // Reliability score: 0..40 points
        val reliabilityScore = combinedRate * 40.0
        // Latency score: 0..18 points (faster TTFB wins ties cleanly)
        val latencyScore = (1.0 - (latencyMs.coerceIn(50L, 4_000L) - 50.0) / 3_950.0) * 18.0
        // Gentle boost for user's ordered sources without letting a broken source win blindly
        val manualBoost = if (manualRank in 0..9) ((10 - manualRank) * 1.4) else 0.0
        // Heavy circuit-breaker penalty if currently cooling down
        val cooldownMs = maxOf(
            (hStat?.cooldownUntilMs ?: 0L) - now,
            (sStat?.cooldownUntilMs ?: 0L) - now,
            0L,
        )
        val cooldownPenalty = if (cooldownMs > 0L) 120.0 else 0.0

        // Deprioritize obvious theater-print / CAM releases when clean digital mirrors exist
        val isTheaterPrint = THEATER_PRINT_REGEX.containsMatchIn(link.source) ||
            THEATER_PRINT_REGEX.containsMatchIn(link.name) ||
            THEATER_PRINT_URL_REGEX.containsMatchIn(link.url)
        val theaterPenalty = if (isTheaterPrint) 32.0 else 0.0

        return qualityScore + langScore + stickyBoost + reliabilityScore + latencyScore + manualBoost - codecPenalty - cooldownPenalty - theaterPenalty
    }

    fun getHealthSummary(context: Context?): HealthSummary {
        val snap = ensureLoaded(context)
        val now = System.currentTimeMillis()
        var healthy = 0
        val cooling = mutableListOf<Pair<String, Long>>()
        var ttfbSum = 0L
        var ttfbCount = 0

        for ((rawKey, stat) in snap.hostStats) {
            val hostLabel = rawKey.substringBefore('|')
            val remaining = stat.cooldownUntilMs - now
            if (remaining > 0L) {
                cooling.add(hostLabel to remaining)
            } else if (stat.successCount > 0) {
                healthy++
            }
            if (stat.ewmaTtfbMs > 0L && remaining <= 0L) {
                ttfbSum += stat.ewmaTtfbMs
                ttfbCount++
            }
        }
        val avgTtfb = if (ttfbCount > 0) ttfbSum / ttfbCount else 0L
        return HealthSummary(
            healthyHosts = healthy,
            coolingDownHosts = cooling.size,
            avgTtfbMs = avgTtfb,
            topCoolingHosts = cooling.sortedByDescending { it.second }.take(5),
        )
    }

    fun getBestRowBadge(
        context: Context?,
        apiName: String?,
        sourceName: String,
        hosts: List<String>,
    ): SourceHealthBadge? {
        val snap = ensureLoaded(context)
        val now = System.currentTimeMillis()
        val normApi = normalizeToken(apiName)
        val normSrc = normalizeToken(sourceName)
        val matches = snap.sourceStats.entries.filter { (key, _) ->
            key.startsWith("$normApi|$normSrc|")
        }.map { it.value }

        val hostMatches = hosts.flatMap { h ->
            snap.hostStats.entries.filter { it.key.startsWith("$h|") }.map { it.value }
        }
        val candidate = (matches + hostMatches).maxByOrNull { it.lastUpdatedMs } ?: return null
        val remaining = (candidate.cooldownUntilMs - now).coerceAtLeast(0L)
        if (remaining > 0L) {
            val mins = ((remaining + 59_999L) / 60_000L).coerceAtLeast(1L)
            return SourceHealthBadge(
                label = "Cooldown ${mins}m",
                isCooldown = true,
                isHealthy = false,
                successRatePercent = (decayedSuccessRate(candidate, now) * 100).toInt().coerceIn(0, 100),
                ttfbMs = candidate.ewmaTtfbMs,
                remainingCooldownMs = remaining,
            )
        }
        if (candidate.successCount + candidate.failureCount < 2) return null
        val pct = (decayedSuccessRate(candidate, now) * 100).toInt().coerceIn(0, 100)
        val ttfb = candidate.ewmaTtfbMs
        val text = if (ttfb > 0L) "$pct% • ${ttfb}ms" else "$pct%"
        return SourceHealthBadge(
            label = text,
            isCooldown = false,
            isHealthy = pct >= 70,
            successRatePercent = pct,
            ttfbMs = ttfb,
            remainingCooldownMs = 0L,
        )
    }

    fun resetAllCooldowns(context: Context?) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val clearedHosts = state.hostStats.mapValues { (_, st) ->
                if (st.cooldownUntilMs > 0L || st.consecutiveFailures > 0) {
                    st.copy(cooldownUntilMs = 0L, cooldownReason = null, consecutiveFailures = 0)
                } else st
            }
            val clearedSrcs = state.sourceStats.mapValues { (_, st) ->
                if (st.cooldownUntilMs > 0L || st.consecutiveFailures > 0) {
                    st.copy(cooldownUntilMs = 0L, cooldownReason = null, consecutiveFailures = 0)
                } else st
            }
            state.copy(hostStats = clearedHosts, sourceStats = clearedSrcs).also {
                state = it
                _versionFlow.value = _versionFlow.value + 1L
            }
        }
        persistAsync(ctx, snapshot)
    }
}
