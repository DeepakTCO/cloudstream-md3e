package com.lagradost.cloudstream3.ui.player

import android.content.Context
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Permanent on-disk cache of resolved stream links, subtitles, and the last-played
 * link for each episode/movie.
 *
 * Stored in `filesDir/video_links_cache` (not `cacheDir`) so Android will never evict
 * it automatically. Combined with [CS3IPlayer]'s `NoOpCacheEvictor` `SimpleCache` in
 * `filesDir/media_cache`, tapping Continue Watching after closing the app replays the
 * exact previously-cached video link immediately without waiting for link extraction.
 *
 * Cleared only when the user taps "Clear cached videos & links" in Player Settings
 * (or when refreshing an expired link with `clearCache = true`).
 */
object VideoLinksDiskCache {
    private const val DIR_NAME = "video_links_cache"
    private val writerExecutor = Executors.newSingleThreadExecutor()

    data class DiskLinkEntry(
        val apiName: String,
        val episodeId: Int,
        val links: List<PlayerSessionCache.CachedExtractorLink> = emptyList(),
        val subtitles: List<SubtitleData> = emptyList(),
        val lastPlayedUrl: String? = null,
        val lastPlayedSource: String? = null,
        val lastPlayedName: String? = null,
        val networkKind: String? = null,
        val updatedAtMs: Long = System.currentTimeMillis(),
        val parentId: Int? = null,
    )

    data class LastPlayedRef(
        val url: String,
        val source: String?,
        val name: String?,
    )

    fun cacheDir(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME)

    private fun entryFile(context: Context, apiName: String, episodeId: Int): File {
        val rawKey = "${apiName}_$episodeId"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(cacheDir(context), "$digest.json")
    }

    fun save(
        context: Context,
        apiName: String,
        episodeId: Int,
        links: Collection<ExtractorLink>,
        subtitles: Collection<SubtitleData>,
        lastPlayed: ExtractorLink? = null,
        parentId: Int? = null,
    ) {
        if (apiName.isBlank() || (links.isEmpty() && lastPlayed == null)) return
        val appContext = context.applicationContext
        val cachedLinks = links.map(PlayerSessionCache.CachedExtractorLink::from)
        val cachedSubs = subtitles.toList()
        val lastUrl = lastPlayed?.url
        val lastSource = lastPlayed?.source
        val lastName = lastPlayed?.name
        val currentNet = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore
            .detectNetworkKind(appContext).id

        writerExecutor.execute {
            try {
                val dir = cacheDir(appContext)
                if (!dir.exists()) dir.mkdirs()
                val file = entryFile(appContext, apiName, episodeId)
                val existing = runCatching {
                    if (file.exists()) mapper.readValue<DiskLinkEntry>(file.readText()) else null
                }.getOrNull()

                val mergedLinks = if (cachedLinks.isNotEmpty()) cachedLinks else existing?.links.orEmpty()
                val mergedSubs = if (cachedSubs.isNotEmpty()) cachedSubs else existing?.subtitles.orEmpty()
                val entry = DiskLinkEntry(
                    apiName = apiName,
                    episodeId = episodeId,
                    links = mergedLinks,
                    subtitles = mergedSubs,
                    lastPlayedUrl = lastUrl ?: existing?.lastPlayedUrl,
                    lastPlayedSource = lastSource ?: existing?.lastPlayedSource,
                    lastPlayedName = lastName ?: existing?.lastPlayedName,
                    networkKind = currentNet,
                    updatedAtMs = System.currentTimeMillis(),
                    parentId = parentId ?: existing?.parentId,
                )
                val json = mapper.writeValueAsString(entry)
                val tmp = File(dir, "${file.name}.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(file)) {
                    file.writeText(json)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L

    fun load(context: Context, apiName: String, episodeId: Int): DiskLinkEntry? {
        if (apiName.isBlank()) return null
        return try {
            val file = entryFile(context.applicationContext, apiName, episodeId)
            if (!file.exists()) return null
            val raw = file.readText()
            if (raw.isBlank()) return null
            val entry = mapper.readValue<DiskLinkEntry>(raw)
            val maxAgeDays = CS3IPlayer.getCacheRetentionDays(context)
            if (System.currentTimeMillis() - entry.updatedAtMs > maxAgeDays * ONE_DAY_MS) {
                runCatching { file.delete() }
                return null
            }
            entry
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    fun getLastPlayed(context: Context, apiName: String, episodeId: Int): LastPlayedRef? {
        val entry = load(context, apiName, episodeId) ?: return null
        val url = entry.lastPlayedUrl ?: return null
        return LastPlayedRef(url, entry.lastPlayedSource, entry.lastPlayedName)
    }

    /** True when the user switched networks (e.g. Wi-Fi <-> 5G) since these links were scraped. */
    fun isNetworkChanged(context: Context, entry: DiskLinkEntry?): Boolean {
        val savedNet = entry?.networkKind ?: return false
        val currentNet = com.lagradost.cloudstream3.ui.settings.sources.SourceHealthStore
            .detectNetworkKind(context).id
        return savedNet != currentNet
    }

    /**
     * Soft TTL check for proactive background refresh without deleting cached links.
     * Expiring/signed hosts (FSL, HubCloud, Pixeldrain, R2) trigger background refresh much sooner
     * than stable direct/HLS links.
     */
    fun isNearExpiry(context: Context, entry: DiskLinkEntry?, targetUrl: String?): Boolean {
        if (entry == null) return false
        val maxDays = CS3IPlayer.getCacheRetentionDays(context)
        val softTtlMs = com.lagradost.cloudstream3.ui.settings.sources.StreamProber
            .recommendedCacheTtlMs(targetUrl ?: entry.lastPlayedUrl, maxDays)
        val ageMs = (System.currentTimeMillis() - entry.updatedAtMs).coerceAtLeast(0L)
        return ageMs >= softTtlMs
    }

    fun remove(context: Context, apiName: String, episodeId: Int) {
        val appContext = context.applicationContext
        writerExecutor.execute {
            try {
                entryFile(appContext, apiName, episodeId).delete()
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    /**
     * Deletes every entry belonging to a title. Runs after any pending save, then hands the
     * deleted entries to [onRemoved].
     */
    fun removeTitle(
        context: Context,
        parentId: Int,
        episodeIds: Set<Int>,
        onRemoved: (List<DiskLinkEntry>) -> Unit,
    ) {
        val appContext = context.applicationContext
        writerExecutor.execute {
            try {
                val removed = cacheDir(appContext).listFiles().orEmpty().mapNotNull { file ->
                    if (file.extension != "json") return@mapNotNull null
                    val entry = runCatching { mapper.readValue<DiskLinkEntry>(file.readText()) }
                        .getOrNull() ?: return@mapNotNull null
                    if (entry.parentId != parentId && entry.episodeId !in episodeIds) {
                        return@mapNotNull null
                    }
                    file.delete()
                    entry
                }
                onRemoved(removed)
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    fun pruneExpired(context: Context, maxAgeDays: Int) {
        val clampedDays = maxAgeDays.coerceIn(1, 7)
        val cutoff = System.currentTimeMillis() - clampedDays * ONE_DAY_MS
        val dir = cacheDir(context.applicationContext)
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            try {
                if (file.extension != "json") return@forEach
                val expired = runCatching {
                    val entry = mapper.readValue<DiskLinkEntry>(file.readText())
                    entry.updatedAtMs < cutoff
                }.getOrElse { file.lastModified() < cutoff }
                if (expired) {
                    file.delete()
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
    }

    fun clearAll(context: Context) {
        val dir = cacheDir(context.applicationContext)
        try {
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        } catch (t: Throwable) {
            logError(t)
        }
    }
}
