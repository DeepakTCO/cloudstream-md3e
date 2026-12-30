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

    private const val CURRENT_SCHEMA_VERSION = 2

    data class SourceEntry(
        val name: String = "",
        val hosts: List<String> = emptyList(),
        val extractorNames: List<String> = emptyList(),
        val addedAtMs: Long = System.currentTimeMillis(),
    )

    data class ExtensionSourceConfig(
        val apiName: String = "",
        val sources: List<SourceEntry> = emptyList(),
    )

    data class SourceSelectionConfig(
        val schemaVersion: Int = 1,
        val qualityOrder: List<Int> = DEFAULT_QUALITY_ORDER,
        val extensions: Map<String, ExtensionSourceConfig> = emptyMap(),
        val bootstrappedFromDiskCache: Boolean = false,
    )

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
                        val updated = mergeSourceLocked(extensions, apiName, sourceName, emptyList(), null)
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

    private fun mergeSourceLocked(
        extensions: Map<String, ExtensionSourceConfig>,
        apiName: String,
        sourceName: String,
        newHosts: List<String>,
        extractorName: String?,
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
            val updatedExt = extConfig.copy(sources = extConfig.sources + entry)
            return extensions + (apiName to updatedExt)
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
     * for deliberate top-3 targeting on future loads). Never changes existing user ordering and
     * never records playback CDN/referer hosts.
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
                current.extensions,
                cleanApi,
                sourceName,
                hosts,
                cleanExtractor,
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
            if (reordered == ext.sources) return
            val updated = current.extensions + (cleanApi to ext.copy(sources = reordered))
            current.copy(extensions = updated).also {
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

    fun getTopSources(context: Context?, apiName: String?, limit: Int = 3): List<SourceEntry> {
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank()) return emptyList()
        return ensureLoaded(context).extensions[cleanApi]?.sources?.take(limit).orEmpty()
    }

    fun getSourceRank(context: Context?, apiName: String?, link: ExtractorLink?): Int {
        if (link == null) return Int.MAX_VALUE
        val cleanApi = apiName?.trim().orEmpty()
        if (cleanApi.isBlank()) return Int.MAX_VALUE
        val sources = ensureLoaded(context).extensions[cleanApi]?.sources ?: return Int.MAX_VALUE
        val name = cleanSourceName(link.source, link.name) ?: return Int.MAX_VALUE
        val idx = sources.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        return if (idx >= 0) idx else Int.MAX_VALUE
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

    /**
     * Higher integer = higher priority.
     * Ranked extension sources strictly precede unranked sources; ties break by quality priority.
     */
    fun getLinkPriority(context: Context?, apiName: String?, link: ExtractorLink?): Int {
        val config = ensureLoaded(context)
        val sourceRank = getSourceRank(context, apiName, link)
        val qualityScore = 50 - getQualityRank(link?.quality, config.qualityOrder)
        val sourceScore = if (sourceRank < 10_000) (10_000 - sourceRank) * 100 else 0
        return sourceScore + qualityScore
    }

    fun sortLinks(
        context: Context?,
        apiName: String?,
        links: Collection<ExtractorLink>,
    ): List<ExtractorLink> {
        val config = ensureLoaded(context)
        return links.sortedWith(
            compareBy<ExtractorLink>(
                { link -> getSourceRank(context, apiName, link) },
                { link -> getQualityRank(link.quality, config.qualityOrder) },
            )
        )
    }
}
