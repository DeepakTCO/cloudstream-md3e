package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.player.VideoLinksDiskCache
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URI
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Permanent per-extension source capture, ordering, and global quality priority store.
 *
 * Stored in `filesDir/source_selection/config.json` so captured sources and user ordering
 * survive app restarts, cache clears, and retention pruning forever.
 */
object SourceSelectionStore {
    private const val DIR_NAME = "source_selection"
    private const val FILE_NAME = "config.json"
    private const val MAX_HOSTS_PER_SOURCE = 16
    private const val MAX_EXTRACTORS_PER_SOURCE = 8

    val DEFAULT_QUALITY_ORDER: List<Int> = listOf(
        Qualities.P2160.value,
        Qualities.P1080.value,
        Qualities.P720.value,
    )

    private val lock = Any()
    private val writerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var loaded = false

    @Volatile
    var configVersion: Long = 0L
        private set

    private val _configFlow = MutableStateFlow(SourceSelectionConfig())
    val configFlow: StateFlow<SourceSelectionConfig> = _configFlow.asStateFlow()

    private const val CURRENT_SCHEMA_VERSION = 4

    data class SourcePerfStat(
        val successCount: Int = 0,
        val failureCount: Int = 0,
        val avgStartMs: Long = 0L,
        val lastUpdatedMs: Long = System.currentTimeMillis(),
    )

    data class SourceEntry(
        val name: String = "",
        val hosts: List<String> = emptyList(),
        val extractorNames: List<String> = emptyList(),
        val addedAtMs: Long = System.currentTimeMillis(),
    )

    data class ExtensionSourceConfig(
        val apiName: String = "",
        val sources: List<SourceEntry> = emptyList(),
        val manuallyOrdered: Boolean = false,
        val autoOrderTail: Boolean = true,
        val blockedSources: Set<String> = emptySet(),
    )

    data class SourceSelectionConfig(
        val schemaVersion: Int = 1,
        val qualityOrder: List<Int> = DEFAULT_QUALITY_ORDER,
        val extensions: Map<String, ExtensionSourceConfig> = emptyMap(),
        val bootstrappedFromDiskCache: Boolean = false,
        val globalSourcePreference: List<String> = emptyList(),
        val sourceStats: Map<String, SourcePerfStat> = emptyMap(),
        val pinnedExtensions: List<String> = emptyList(),
        val smartMode: String = SmartSourceMode.BALANCED.id,
        val bestQualityBehavior: String = BestQualityBehavior.FALLBACK_1080P.id,
        val strict4kPatientTimers: Boolean = true,
        val balancedBehavior: String = BalancedBehavior.ALLOW_720P.id,
        val patientBuffering: Boolean = true,
        val allowCropped1080p: Boolean = true,
        val audioLanguageMode: String = AudioLanguageMode.ENGLISH_PRIORITY.id,
    )

    private val sourceNormRegex = Regex("[^a-z0-9]")

    private fun normalizeSourceKey(name: String): String =
        name.trim().lowercase().replace(sourceNormRegex, "")

    private fun configFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    private fun resolveContext(context: Context?): Context? =
        context?.applicationContext ?: CloudStreamApp.context?.applicationContext

    private fun normalizeQualityOrder(raw: List<Int>): List<Int> {
        val allowed = DEFAULT_QUALITY_ORDER.toSet()
        val deduped = raw.filter { it in allowed }.distinct().toMutableList()
        for (q in DEFAULT_QUALITY_ORDER) {
            if (q !in deduped) deduped.add(q)
        }
        return deduped
    }

    fun formatQualityLabel(quality: Int): String = when (quality) {
        Qualities.P2160.value -> "4K"
        Qualities.P1080.value -> "1080p"
        Qualities.P720.value -> "720p"
        else -> Qualities.getStringByIntFull(quality)
    }

    fun formatQualityTitle(quality: Int): String = when (quality) {
        Qualities.P2160.value -> "4K (2160p)"
        Qualities.P1080.value -> "1080p (Full HD)"
        Qualities.P720.value -> "720p (HD)"
        else -> Qualities.getStringByIntFull(quality)
    }

    fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val host = URI(url.trim()).host?.lowercase()?.removePrefix("www.")?.trim()
            host?.takeIf { it.isNotBlank() && it.contains('.') }
        } catch (_: Exception) {
            null
        }
    }

    fun ensureLoaded(context: Context? = null): SourceSelectionConfig {
        if (loaded) return _configFlow.value
        val ctx = resolveContext(context) ?: return _configFlow.value
        synchronized(lock) {
            if (loaded) return _configFlow.value
            val file = configFile(ctx)
            var migrated = false
            val parsed = if (file.exists()) {
                try {
                    val raw = mapper.readValue<SourceSelectionConfig>(file)
                    val normalizedQuality = normalizeQualityOrder(raw.qualityOrder)
                    if (raw.schemaVersion < CURRENT_SCHEMA_VERSION) {
                        // Preserve every captured source name, extractor hint, and exact user order,
                        // but clear v1 hosts which mixed shared streaming CDN/referer hosts.
                        val cleanedExtensions = raw.extensions.mapValues { (_, ext) ->
                            ext.copy(sources = ext.sources.map { it.copy(hosts = emptyList()) })
                        }
                        migrated = true
                        raw.copy(
                            schemaVersion = CURRENT_SCHEMA_VERSION,
                            qualityOrder = normalizedQuality,
                            extensions = cleanedExtensions,
                        )
                    } else {
                        raw.copy(qualityOrder = normalizedQuality)
                    }
                } catch (e: Exception) {
                    logError(e)
                    SourceSelectionConfig(schemaVersion = CURRENT_SCHEMA_VERSION)
                }
            } else {
                SourceSelectionConfig(schemaVersion = CURRENT_SCHEMA_VERSION)
            }
            _configFlow.value = parsed
            configVersion++
            loaded = true
            if (migrated) {
                persistAsync(ctx, parsed)
            }
            if (!parsed.bootstrappedFromDiskCache) {
                bootstrapFromDiskCacheAsync(ctx)
            }
            return parsed
        }
    }

    private fun bootstrapFromDiskCacheAsync(context: Context) {
        writerExecutor.execute {
            try {
                val dir = VideoLinksDiskCache.cacheDir(context)
                val files = dir.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty()
                val discovered = mutableListOf<Pair<String, String>>()
                for (file in files) {
                    try {
                        val entry = mapper.readValue<VideoLinksDiskCache.DiskLinkEntry>(file)
                        val apiName = entry.apiName.trim()
                        if (apiName.isBlank()) continue
                        for (link in entry.links) {
                            val name = cleanSourceName(link.source, link.name) ?: continue
                            // Never seed hosts from cached playback CDN URLs or referers.
                            discovered.add(apiName to name)
                        }
                    } catch (_: Exception) {
                        // Skip unreadable cache files safely.
                    }
                }
                synchronized(lock) {
                    val current = _configFlow.value
                    var extensions = current.extensions
                    var changed = false
                    for ((apiName, sourceName) in discovered) {
                        val updated = mergeSourceLocked(
                            extensions = extensions,
                            apiName = apiName,
                            sourceName = sourceName,
                            newHosts = emptyList(),
                            extractorName = null,
                            globalPref = current.globalSourcePreference,
                            stats = current.sourceStats,
                        )
                        if (updated !== extensions) {
                            extensions = updated
                            changed = true
                        }
                    }
                    val next = current.copy(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        extensions = extensions,
                        bootstrappedFromDiskCache = true,
                    )
                    if (changed || !current.bootstrappedFromDiskCache) {
                        _configFlow.value = next
                        configVersion++
                        writeSync(context, next)
                    }
                }
            } catch (e: Exception) {
                logError(e)
            }
        }
    }

    private fun persistAsync(context: Context, snapshot: SourceSelectionConfig) {
        writerExecutor.execute {
            writeSync(context, snapshot)
        }
    }

    private fun writeSync(context: Context, snapshot: SourceSelectionConfig) {
        try {
            val file = configFile(context)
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

    fun cleanSourceName(source: String?, fallbackName: String?): String? {
        val primary = source?.trim().orEmpty()
        if (primary.isNotBlank()) return primary
        val fallback = fallbackName?.trim().orEmpty()
        return fallback.takeIf { it.isNotBlank() }
    }

    /**
     * Lower score = ranked higher.
     * - 0: Matches user's global cross-extension preference order (sub-ordered by that index).
     * - 1: Proven working & fast sources (ordered by reliability then startup latency).
     * - 2: Unseen / neutral sources (keep discovery order).
     * - 3: Consistently failing sources (sunk to the bottom).
     */
    private fun sortAutoSegment(
        entries: List<SourceEntry>,
        globalPref: List<String>,
        stats: Map<String, SourcePerfStat>,
    ): List<SourceEntry> {
        if (entries.size <= 1) return entries
        val prefIndexByKey = HashMap<String, Int>(globalPref.size)
        globalPref.forEachIndexed { idx, prefName ->
            val key = normalizeSourceKey(prefName)
            if (key.isNotBlank() && key !in prefIndexByKey) {
                prefIndexByKey[key] = idx
            }
        }
        return entries.withIndex().sortedWith(
            compareBy<IndexedValue<SourceEntry>>(
                { indexed ->
                    val key = normalizeSourceKey(indexed.value.name)
                    if (key in prefIndexByKey) 0 else {
                        val st = stats[key]
                        when {
                            st != null && st.successCount > 0 -> 1
                            st != null && st.failureCount >= 2 && st.successCount == 0 -> 3
                            else -> 2
                        }
                    }
                },
                { indexed ->
                    val key = normalizeSourceKey(indexed.value.name)
                    prefIndexByKey[key] ?: Int.MAX_VALUE
                },
                { indexed ->
                    val key = normalizeSourceKey(indexed.value.name)
                    val st = stats[key]
                    if (st != null && st.successCount > 0) {
                        val total = (st.successCount + st.failureCount).coerceAtLeast(1)
                        val failPenalty = ((st.failureCount.toDouble() / total) * 10_000.0).toLong()
                        failPenalty + st.avgStartMs.coerceIn(0L, 60_000L)
                    } else {
                        0L
                    }
                },
                { indexed -> indexed.index },
            )
        ).map { it.value }
    }

    private fun applyAutoOrderLocked(
        extConfig: ExtensionSourceConfig,
        globalPref: List<String>,
        stats: Map<String, SourcePerfStat>,
    ): ExtensionSourceConfig {
        val sources = extConfig.sources
        if (sources.size <= 1) return extConfig

        val updatedSources = if (!extConfig.manuallyOrdered) {
            // New / never manually overridden extension: apply global preference + learned speed/reliability.
            sortAutoSegment(sources, globalPref, stats)
        } else if (extConfig.autoOrderTail && sources.size > 3) {
            // User locked top 3 manually; auto-rank sources after top 3 unless user overrides tail order.
            val pinnedTop3 = sources.take(3)
            val tail = sortAutoSegment(sources.drop(3), globalPref, stats)
            pinnedTop3 + tail
        } else {
            sources
        }
        return if (updatedSources == sources) extConfig else extConfig.copy(sources = updatedSources)
    }

    private fun mergeSourceLocked(
        extensions: Map<String, ExtensionSourceConfig>,
        apiName: String,
        sourceName: String,
        newHosts: List<String>,
        extractorName: String?,
        globalPref: List<String>,
        stats: Map<String, SourcePerfStat>,
    ): Map<String, ExtensionSourceConfig> {
        val extConfig = extensions[apiName] ?: ExtensionSourceConfig(apiName = apiName)
        val existingIdx = extConfig.sources.indexOfFirst { it.name.equals(sourceName, ignoreCase = true) }
        val cleanExtractor = extractorName?.trim()?.takeIf { it.isNotBlank() }

        if (existingIdx == -1) {
            val entry = SourceEntry(
                name = sourceName,
                hosts = newHosts.distinct().take(MAX_HOSTS_PER_SOURCE),
                extractorNames = listOfNotNull(cleanExtractor).take(MAX_EXTRACTORS_PER_SOURCE),
            )
            val appended = extConfig.copy(sources = extConfig.sources + entry)
            val ordered = applyAutoOrderLocked(appended, globalPref, stats)
            return extensions + (apiName to ordered)
        }

        val existing = extConfig.sources[existingIdx]
        val mergedHosts = (existing.hosts + newHosts).distinct().take(MAX_HOSTS_PER_SOURCE)
        val mergedExtractors = (
            existing.extractorNames + listOfNotNull(cleanExtractor)
            ).distinctBy { it.lowercase() }.take(MAX_EXTRACTORS_PER_SOURCE)

        if (mergedHosts == existing.hosts && mergedExtractors == existing.extractorNames) {
            return extensions
        }

        val updatedList = extConfig.sources.toMutableList()
        updatedList[existingIdx] = existing.copy(
            hosts = mergedHosts,
            extractorNames = mergedExtractors,
        )
        return extensions + (apiName to extConfig.copy(sources = updatedList))
    }

    /**
     * Permanently records a captured source (plus optional extractor name/input-URL host hint
     * for deliberate top-3 targeting on future loads). Automatically applies cross-extension
     * preference ordering and learned playback-speed ranking without overriding manual choices.
     */
    fun recordSource(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        inputUrl: String? = null,
        extractorName: String? = null,
    ) {
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank() || link == null) return
        val sourceName = cleanSourceName(link.source, link.name) ?: return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)

        val cleanExtractor = extractorName?.trim()?.takeIf { it.isNotBlank() }
        val cleanInputHost = if (cleanExtractor != null) extractHost(inputUrl) else null

        // Lock-free fast path so concurrent 30-source loads do not contend on already-known sources.
        val existingEntry = _configFlow.value.extensions[cleanApi]?.sources
            ?.firstOrNull { it.name.equals(sourceName, ignoreCase = true) }
        if (existingEntry != null) {
            val hostKnown = cleanInputHost == null ||
                existingEntry.hosts.size >= MAX_HOSTS_PER_SOURCE ||
                existingEntry.hosts.contains(cleanInputHost)
            val extractorKnown = cleanExtractor == null ||
                existingEntry.extractorNames.size >= MAX_EXTRACTORS_PER_SOURCE ||
                existingEntry.extractorNames.any { it.equals(cleanExtractor, ignoreCase = true) }
            if (hostKnown && extractorKnown) return
        }

        val hosts = listOfNotNull(cleanInputHost)

        val snapshotToSave = synchronized(lock) {
            val current = _configFlow.value
            val updatedExtensions = mergeSourceLocked(
                extensions = current.extensions,
                apiName = cleanApi,
                sourceName = sourceName,
                newHosts = hosts,
                extractorName = cleanExtractor,
                globalPref = current.globalSourcePreference,
                stats = current.sourceStats,
            )
            if (updatedExtensions === current.extensions) {
                null
            } else {
                current.copy(extensions = updatedExtensions).also {
                    _configFlow.value = it
                    configVersion++
                }
            }
        }
        if (snapshotToSave != null) {
            persistAsync(ctx, snapshotToSave)
        }
    }

    /** Records that [link] started playing in [elapsedMs] ms and re-ranks eligible tails. */
    fun recordPlaybackSuccess(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        elapsedMs: Long,
    ) {
        val ctx = resolveContext(context) ?: return
        val sourceName = cleanSourceName(link?.source, link?.name) ?: return
        val key = normalizeSourceKey(sourceName)
        if (key.isBlank()) return
        ensureLoaded(ctx)

        val clampedMs = elapsedMs.coerceIn(1L, 60_000L)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val prev = current.sourceStats[key] ?: SourcePerfStat()
            val newSuccess = (prev.successCount + 1).coerceAtMost(1_000)
            val newAvg = if (prev.successCount == 0) {
                clampedMs
            } else {
                ((prev.avgStartMs * 3L) + clampedMs) / 4L
            }
            val updatedStats = current.sourceStats + (key to prev.copy(
                successCount = newSuccess,
                avgStartMs = newAvg,
                lastUpdatedMs = System.currentTimeMillis(),
            ))
            val updatedExtensions = current.extensions.mapValues { (_, ext) ->
                applyAutoOrderLocked(ext, current.globalSourcePreference, updatedStats)
            }
            current.copy(
                sourceStats = updatedStats,
                extensions = updatedExtensions,
            ).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    /** Records a playback failure for [link] and sinks consistently failing sources after top 3. */
    fun recordPlaybackFailure(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
    ) {
        val ctx = resolveContext(context) ?: return
        val sourceName = cleanSourceName(link?.source, link?.name) ?: return
        val key = normalizeSourceKey(sourceName)
        if (key.isBlank()) return
        ensureLoaded(ctx)

        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val prev = current.sourceStats[key] ?: SourcePerfStat()
            val updatedStats = current.sourceStats + (key to prev.copy(
                failureCount = (prev.failureCount + 1).coerceAtMost(1_000),
                lastUpdatedMs = System.currentTimeMillis(),
            ))
            val updatedExtensions = current.extensions.mapValues { (_, ext) ->
                applyAutoOrderLocked(ext, current.globalSourcePreference, updatedStats)
            }
            current.copy(
                sourceStats = updatedStats,
                extensions = updatedExtensions,
            ).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun setQualityOrder(context: Context, newOrder: List<Int>) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val normalized = normalizeQualityOrder(newOrder)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.qualityOrder == normalized) return
            current.copy(qualityOrder = normalized).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun moveQuality(context: Context, fromIndex: Int, toIndex: Int) {
        val ctx = resolveContext(context) ?: return
        val current = ensureLoaded(ctx).qualityOrder.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        setQualityOrder(ctx, current)
    }

    /**
     * Merges a manually ordered extension's source list into the global cross-extension preference
     * order so newly discovered extensions automatically adopt the user's preferred ordering.
     */
    private fun mergeGlobalPreference(
        existing: List<String>,
        reordered: List<SourceEntry>,
    ): List<String> {
        val result = mutableListOf<String>()
        val seenKeys = mutableSetOf<String>()
        for (entry in reordered) {
            val key = normalizeSourceKey(entry.name)
            if (key.isNotBlank() && seenKeys.add(key)) {
                result.add(entry.name)
            }
        }
        for (prevName in existing) {
            val key = normalizeSourceKey(prevName)
            if (key.isNotBlank() && seenKeys.add(key)) {
                result.add(prevName)
            }
        }
        return result.take(128)
    }

    fun setExtensionSourcesOrder(context: Context, apiName: String, orderedNames: List<String>) {
        val cleanApi = apiName.trim()
        if (cleanApi.isBlank()) return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val ext = current.extensions[cleanApi] ?: return
            val byLower = ext.sources.associateBy { it.name.lowercase() }
            val reordered = mutableListOf<SourceEntry>()
            val used = mutableSetOf<String>()
            for (name in orderedNames) {
                val key = name.lowercase()
                val entry = byLower[key]
                if (entry != null && used.add(key)) {
                    reordered.add(entry)
                }
            }
            // Append any source captured concurrently while reordering so nothing is ever lost.
            for (entry in ext.sources) {
                if (used.add(entry.name.lowercase())) {
                    reordered.add(entry)
                }
            }
            if (reordered == ext.sources && ext.manuallyOrdered) return

            // Once a user manually orders an extension, keep every position strictly matching Source Selection.
            val keepAutoTail = false

            val updatedGlobalPref = mergeGlobalPreference(current.globalSourcePreference, reordered)
            val updatedExt = ext.copy(
                sources = reordered,
                manuallyOrdered = true,
                autoOrderTail = keepAutoTail,
            )
            // Immediately propagate the new global preference to other extensions that haven't been manually ordered.
            val updatedExtensions = current.extensions.mapValues { (name, otherExt) ->
                if (name == cleanApi) {
                    updatedExt
                } else {
                    applyAutoOrderLocked(otherExt, updatedGlobalPref, current.sourceStats)
                }
            }
            current.copy(
                extensions = updatedExtensions,
                globalSourcePreference = updatedGlobalPref,
            ).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun moveExtensionSource(context: Context, apiName: String, fromIndex: Int, toIndex: Int) {
        val cleanApi = apiName.trim()
        if (cleanApi.isBlank()) return
        val ctx = resolveContext(context) ?: return
        val current = ensureLoaded(ctx).extensions[cleanApi]?.sources ?: return
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val mutable = current.map { it.name }.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        setExtensionSourcesOrder(ctx, cleanApi, mutable)
    }

    fun togglePinnedExtension(context: Context, apiName: String) {
        val cleanApi = apiName.trim()
        if (cleanApi.isBlank()) return
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val existing = current.pinnedExtensions.toMutableList()
            val idx = existing.indexOfFirst { it.equals(cleanApi, ignoreCase = true) }
            if (idx >= 0) {
                existing.removeAt(idx)
            } else {
                existing.add(0, cleanApi)
            }
            current.copy(pinnedExtensions = existing).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun setPinnedExtensionsOrder(context: Context, orderedApiNames: List<String>) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val existing = current.pinnedExtensions
            if (existing.isEmpty()) return
            val existingByLower = existing.associateBy { it.trim().lowercase() }
            val reordered = mutableListOf<String>()
            val used = mutableSetOf<String>()
            for (name in orderedApiNames) {
                val key = name.trim().lowercase()
                val match = existingByLower[key]
                if (match != null && used.add(key)) {
                    reordered.add(match)
                }
            }
            // Keep any extension pinned concurrently while dragging so nothing is dropped.
            for (name in existing) {
                val key = name.trim().lowercase()
                if (used.add(key)) {
                    reordered.add(name)
                }
            }
            if (reordered == existing) return
            current.copy(pinnedExtensions = reordered).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun movePinnedExtension(context: Context, fromIndex: Int, toIndex: Int) {
        val ctx = resolveContext(context) ?: return
        val current = ensureLoaded(ctx).pinnedExtensions
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val mutable = current.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        setPinnedExtensionsOrder(ctx, mutable)
    }

    private fun findExtensionConfig(
        extensions: Map<String, ExtensionSourceConfig>,
        apiName: String,
    ): ExtensionSourceConfig? =
        extensions[apiName]
            ?: extensions.entries.firstOrNull { it.key.equals(apiName, ignoreCase = true) }?.value

    fun isSourceBlocked(context: Context?, apiName: String?, sourceName: String?): Boolean {
        val cleanApi = apiName?.trim().orEmpty()
        val key = sourceName?.let { normalizeSourceKey(it) }.orEmpty()
        if (cleanApi.isBlank() || key.isBlank()) return false
        val ext = findExtensionConfig(ensureLoaded(context).extensions, cleanApi) ?: return false
        return key in ext.blockedSources
    }

    fun isLinkBlocked(context: Context?, apiName: String?, link: ExtractorLink?): Boolean {
        if (link == null) return false
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank()) return false
        val ext = findExtensionConfig(ensureLoaded(context).extensions, cleanApi) ?: return false
        if (ext.blockedSources.isEmpty()) return false
        val primary = cleanSourceName(link.source, link.name)?.let { normalizeSourceKey(it) }
        if (!primary.isNullOrBlank() && primary in ext.blockedSources) return true
        val fallback = normalizeSourceKey(link.name)
        return fallback.isNotBlank() && fallback in ext.blockedSources
    }

    /** Toggles block state for [sourceName] inside [apiName]; returns true if now blocked. */
    fun toggleSourceBlocked(context: Context, apiName: String, sourceName: String): Boolean {
        val cleanApi = apiName.trim()
        val key = normalizeSourceKey(sourceName)
        if (cleanApi.isBlank() || key.isBlank()) return false
        val ctx = resolveContext(context) ?: return false
        ensureLoaded(ctx)
        var nowBlocked = false
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            val ext = findExtensionConfig(current.extensions, cleanApi)
                ?: ExtensionSourceConfig(apiName = cleanApi)
            val extMapKey = current.extensions.keys.firstOrNull { it.equals(cleanApi, ignoreCase = true) }
                ?: cleanApi
            val nextBlocked = ext.blockedSources.toMutableSet()
            if (!nextBlocked.add(key)) {
                nextBlocked.remove(key)
                nowBlocked = false
            } else {
                nowBlocked = true
            }
            val updatedExt = ext.copy(blockedSources = nextBlocked)
            current.copy(extensions = current.extensions + (extMapKey to updatedExt)).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
        return nowBlocked
    }

    fun getTopSources(context: Context?, apiName: String?, limit: Int = 3): List<SourceEntry> {
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank()) return emptyList()
        val ext = findExtensionConfig(ensureLoaded(context).extensions, cleanApi) ?: return emptyList()
        return ext.sources
            .filter { normalizeSourceKey(it.name) !in ext.blockedSources }
            .take(limit)
    }

    fun getSourceRank(context: Context?, apiName: String?, link: ExtractorLink?): Int {
        if (link == null) return Int.MAX_VALUE
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank()) return Int.MAX_VALUE
        val extensions = ensureLoaded(context).extensions
        val ext = extensions[cleanApi]
            ?: extensions.entries.firstOrNull { it.key.equals(cleanApi, ignoreCase = true) }?.value
            ?: return Int.MAX_VALUE
        val sources = ext.sources
        if (sources.isEmpty()) return Int.MAX_VALUE

        val primaryName = cleanSourceName(link.source, link.name)
        if (!primaryName.isNullOrBlank()) {
            val exactIdx = sources.indexOfFirst { it.name.equals(primaryName, ignoreCase = true) }
            if (exactIdx >= 0) return exactIdx
            val normPrimary = normalizeSourceKey(primaryName)
            if (normPrimary.isNotBlank()) {
                val normIdx = sources.indexOfFirst { normalizeSourceKey(it.name) == normPrimary }
                if (normIdx >= 0) return normIdx
            }
        }
        val fallbackName = link.name.trim()
        if (fallbackName.isNotBlank() && !fallbackName.equals(primaryName, ignoreCase = true)) {
            val exactIdx = sources.indexOfFirst { it.name.equals(fallbackName, ignoreCase = true) }
            if (exactIdx >= 0) return exactIdx
            val normFallback = normalizeSourceKey(fallbackName)
            if (normFallback.isNotBlank()) {
                val normIdx = sources.indexOfFirst { normalizeSourceKey(it.name) == normFallback }
                if (normIdx >= 0) return normIdx
            }
        }
        return Int.MAX_VALUE
    }

    private fun bucketQuality(rawQuality: Int?): Qualities {
        if (rawQuality == null || rawQuality <= 0) return Qualities.Unknown
        return Qualities.entries.minBy { abs(it.value - rawQuality) }
    }

    /**
     * Lower rank = higher priority.
     * Ranks 0..2 correspond strictly to the user's ordered [4K, 1080p, 720p].
     * All other qualities appear below them in descending resolution order.
     */
    fun getQualityRank(quality: Int?, order: List<Int> = ensureLoaded(null).qualityOrder): Int {
        if (quality == null || quality <= 0) return 9
        val bucket = bucketQuality(quality)
        val configuredIdx = order.indexOf(bucket.value)
        if (configuredIdx >= 0) return configuredIdx
        return when (bucket) {
            Qualities.P1440 -> 3
            Qualities.P480 -> 4
            Qualities.P360 -> 5
            Qualities.P240 -> 6
            Qualities.P144 -> 7
            Qualities.Unknown -> 8
            else -> 8
        }
    }

    fun isTopQuality(context: Context?, quality: Int?): Boolean {
        val order = ensureLoaded(context).qualityOrder
        return getQualityRank(quality, order) == 0
    }

    fun getSmartMode(context: Context?): SmartSourceMode =
        SmartSourceMode.fromId(ensureLoaded(context).smartMode)

    fun setSmartMode(context: Context?, mode: SmartSourceMode) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.smartMode == mode.id) return
            current.copy(smartMode = mode.id).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun getBestQualityBehavior(context: Context?): BestQualityBehavior =
        BestQualityBehavior.fromId(ensureLoaded(context).bestQualityBehavior)

    fun setBestQualityBehavior(context: Context?, behavior: BestQualityBehavior) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.bestQualityBehavior == behavior.id) return
            current.copy(bestQualityBehavior = behavior.id).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun getBalancedBehavior(context: Context?): BalancedBehavior =
        BalancedBehavior.fromId(ensureLoaded(context).balancedBehavior)

    fun setBalancedBehavior(context: Context?, behavior: BalancedBehavior) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.balancedBehavior == behavior.id) return
            current.copy(balancedBehavior = behavior.id).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun isStrict1080pEnabled(context: Context?): Boolean =
        getSmartMode(context) == SmartSourceMode.BALANCED &&
            getBalancedBehavior(context) == BalancedBehavior.STRICT_1080P

    /** True when Strict 1080p rules this quality out of auto-selection. Unknown counts as out. */
    fun isBelowStrict1080p(context: Context?, quality: Int?): Boolean =
        isStrict1080pEnabled(context) && (quality ?: 0) < com.lagradost.cloudstream3.utils.Qualities.P1080.value

    fun getAllowCropped1080p(context: Context?): Boolean = ensureLoaded(context).allowCropped1080p

    fun setAllowCropped1080p(context: Context?, enabled: Boolean) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.allowCropped1080p == enabled) return
            current.copy(allowCropped1080p = enabled).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    /**
     * Real-resolution 1080p verification applies strictly in:
     * 1. Balanced + Strict 1080p
     * 2. Best Quality + Allow 1080p (when falling back to 1080p)
     */
    fun isResolutionCheck1080pActive(context: Context?): Boolean = when (getSmartMode(context)) {
        SmartSourceMode.BALANCED -> getBalancedBehavior(context) == BalancedBehavior.STRICT_1080P
        SmartSourceMode.BEST_QUALITY -> getBestQualityBehavior(context) == BestQualityBehavior.FALLBACK_1080P
        else -> false
    }

    /** Returns true when [width]x[height] satisfies the active 1080p check (unknown <= 0 returns true). */
    fun isReal1080pResolution(context: Context?, width: Int, height: Int): Boolean {
        if (width <= 0 || height <= 0) return true
        return if (getAllowCropped1080p(context)) {
            width >= 1920 || height >= 1080
        } else {
            width >= 1920 && height >= 1080
        }
    }

    fun getPatientBuffering(context: Context?): Boolean = ensureLoaded(context).patientBuffering

    fun setPatientBuffering(context: Context?, enabled: Boolean) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.patientBuffering == enabled) return
            current.copy(patientBuffering = enabled).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    /** Patient buffering only applies to the Instant and Balanced modes. */
    fun isPatientBufferingActive(context: Context?): Boolean =
        getSmartMode(context).let { it == SmartSourceMode.INSTANT || it == SmartSourceMode.BALANCED } &&
            getPatientBuffering(context)

    fun isStrict4kEnabled(context: Context?): Boolean =
        getSmartMode(context) == SmartSourceMode.BEST_QUALITY &&
            getBestQualityBehavior(context) == BestQualityBehavior.STRICT_4K

    fun isStrict4kPatientTimersEnabled(context: Context?): Boolean =
        ensureLoaded(context).strict4kPatientTimers

    fun setStrict4kPatientTimersEnabled(context: Context?, enabled: Boolean) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.strict4kPatientTimers == enabled) return
            current.copy(strict4kPatientTimers = enabled).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    fun getAudioLanguageMode(context: Context?): AudioLanguageMode =
        AudioLanguageMode.fromId(ensureLoaded(context).audioLanguageMode)

    fun setAudioLanguageMode(context: Context?, mode: AudioLanguageMode) {
        val ctx = resolveContext(context) ?: return
        ensureLoaded(ctx)
        val snapshot = synchronized(lock) {
            val current = _configFlow.value
            if (current.audioLanguageMode == mode.id) return
            current.copy(audioLanguageMode = mode.id).also {
                _configFlow.value = it
                configVersion++
            }
        }
        persistAsync(ctx, snapshot)
    }

    /**
     * Higher integer = higher priority.
     * In [SmartSourceMode.MANUAL], ranked extension sources strictly precede unranked sources.
     * In automatic modes (`Instant` / `Balanced` / `Best`), blends adaptive health, TTFB,
     * cooldown circuit-breakers, quality, and gentle manual boost.
     */
    fun getLinkPriority(
        context: Context?,
        apiName: String?,
        link: ExtractorLink?,
        contentBucket: ContentBucket = ContentBucket.OTHER,
    ): Int {
        val config = ensureLoaded(context)
        val sourceRank = getSourceRank(context, apiName, link)
        val qualityRank = getQualityRank(link?.quality, config.qualityOrder)
        val mode = SmartSourceMode.fromId(config.smartMode)
        if (mode == SmartSourceMode.MANUAL || link == null) {
            val qualityScore = 50 - qualityRank
            val sourceScore = if (sourceRank < 10_000) (10_000 - sourceRank) * 100 else 0
            return sourceScore + qualityScore
        }
        val composite = SourceHealthStore.computeCompositeScore(
            context = context,
            apiName = apiName,
            link = link,
            qualityRank = qualityRank,
            manualRank = sourceRank,
            contentBucket = contentBucket,
        )
        return (composite * 100.0).toInt()
    }

    fun sortLinks(
        context: Context?,
        apiName: String?,
        links: Collection<ExtractorLink>,
    ): List<ExtractorLink> {
        val config = ensureLoaded(context)
        val mode = SmartSourceMode.fromId(config.smartMode)
        return if (mode == SmartSourceMode.MANUAL) {
            links.sortedWith(
                compareBy<ExtractorLink>(
                    { link -> getSourceRank(context, apiName, link) },
                    { link -> getQualityRank(link.quality, config.qualityOrder) },
                )
            )
        } else {
            links.sortedByDescending { link -> getLinkPriority(context, apiName, link) }
        }
    }
}
