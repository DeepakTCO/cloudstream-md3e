package com.lagradost.cloudstream3.ui.home

import android.content.Context
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.AnimeSearchResponse
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LiveSearchResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Lightweight on-disk cache for every extension's Home screen rows.
 *
 * Stored in `cacheDir/home_page_cache` using explicit DTOs (since [SearchResponse] is a
 * polymorphic interface without Jackson type info). Enables instant cold-start Home rendering
 * across every extension while silently refreshing stale rows in the background.
 */
object HomeDiskCache {
    private const val DIR_NAME = "home_page_cache"
    const val STALE_AFTER_MS = 5L * 60L * 1000L // 5 min: show instantly, refresh silently in background
    private const val MAX_DISK_AGE_MS = 6L * 60L * 60L * 1000L // 6h hard expiration
    private const val MAX_ITEMS_PER_ROW = 40
    private val writerExecutor = Executors.newSingleThreadExecutor()

    data class CachedSearchItem(
        val kind: String,
        val name: String,
        val url: String,
        val apiName: String,
        val type: String? = null,
        val posterUrl: String? = null,
        val year: Int? = null,
        val episodes: Int? = null,
        val id: Int? = null,
        val quality: String? = null,
        val posterHeaders: Map<String, String>? = null,
        val score10: Double? = null,
        val lang: String? = null,
        val otherName: String? = null,
    )

    data class CachedHomeRow(
        val name: String,
        val isHorizontalImages: Boolean = false,
        val items: List<CachedSearchItem> = emptyList(),
    )

    data class CachedHomePage(
        val hasNext: Boolean = false,
        val rows: List<CachedHomeRow> = emptyList(),
    )

    data class DiskHomeEntry(
        val apiName: String,
        val pages: List<CachedHomePage> = emptyList(),
        val savedAtMs: Long = System.currentTimeMillis(),
    )

    data class LoadedHomeEntry(
        val pages: List<HomePageResponse>,
        val savedAtMs: Long,
        val isStale: Boolean,
    )

    private fun cacheDir(context: Context): File =
        File(context.applicationContext.cacheDir, DIR_NAME)

    private fun entryFile(context: Context, apiName: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(apiName.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(cacheDir(context), "$digest.json")
    }

    fun save(context: Context, apiName: String, pages: List<HomePageResponse?>) {
        val nonNull = pages.filterNotNull().filter { it.items.isNotEmpty() }
        if (apiName.isBlank() || nonNull.isEmpty()) return
        val appContext = context.applicationContext
        val snapshot = DiskHomeEntry(
            apiName = apiName,
            pages = nonNull.map { page ->
                CachedHomePage(
                    hasNext = page.hasNext,
                    rows = page.items.map { row ->
                        CachedHomeRow(
                            name = row.name,
                            isHorizontalImages = row.isHorizontalImages,
                            items = row.list.take(MAX_ITEMS_PER_ROW).map { it.toCachedItem() },
                        )
                    },
                )
            },
            savedAtMs = System.currentTimeMillis(),
        )
        writerExecutor.execute {
            runCatching {
                val dir = cacheDir(appContext)
                if (!dir.exists()) dir.mkdirs()
                val file = entryFile(appContext, apiName)
                val tmp = File(dir, "${file.name}.tmp")
                tmp.writeText(mapper.writeValueAsString(snapshot))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }.onFailure { logError(it) }
        }
    }

    fun load(context: Context, apiName: String): LoadedHomeEntry? {
        if (apiName.isBlank()) return null
        return runCatching {
            val file = entryFile(context.applicationContext, apiName)
            if (!file.exists()) return null
            val entry = mapper.readValue<DiskHomeEntry>(file.readText())
            val ageMs = System.currentTimeMillis() - entry.savedAtMs
            if (ageMs > MAX_DISK_AGE_MS || entry.pages.isEmpty()) {
                file.delete()
                return null
            }
            @Suppress("DEPRECATION_ERROR")
            val restored = entry.pages.map { page ->
                HomePageResponse(
                    items = page.rows.map { row ->
                        HomePageList(
                            name = row.name,
                            list = row.items.map { it.toSearchResponse() },
                            isHorizontalImages = row.isHorizontalImages,
                        )
                    },
                    hasNext = page.hasNext,
                )
            }.filter { it.items.isNotEmpty() }
            if (restored.isEmpty()) return null
            LoadedHomeEntry(
                pages = restored,
                savedAtMs = entry.savedAtMs,
                isStale = ageMs >= STALE_AFTER_MS,
            )
        }.onFailure {
            runCatching { entryFile(context.applicationContext, apiName).delete() }
        }.getOrNull()
    }

    data class CachedHeroItem(
        val isSeries: Boolean,
        val name: String,
        val url: String,
        val apiName: String,
        val type: String,
        val posterUrl: String? = null,
        val backgroundPosterUrl: String? = null,
        val logoUrl: String? = null,
        val year: Int? = null,
        val plot: String? = null,
        val tags: List<String>? = null,
        val duration: Int? = null,
        val score10: Double? = null,
        val contentRating: String? = null,
        val posterHeaders: Map<String, String>? = null,
    )

    data class DiskHeroEntry(
        val apiName: String,
        val items: List<CachedHeroItem> = emptyList(),
        val savedAtMs: Long = System.currentTimeMillis(),
    )

    data class LoadedHeroEntry(
        val items: List<LoadResponse>,
        val savedAtMs: Long,
        val isStale: Boolean,
    )

    private fun heroFile(context: Context, apiName: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(apiName.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(cacheDir(context), "hero_$digest.json")
    }

    fun saveHero(context: Context, apiName: String, items: List<LoadResponse>) {
        if (apiName.isBlank() || items.isEmpty()) return
        val appContext = context.applicationContext
        val snapshot = DiskHeroEntry(
            apiName = apiName,
            items = items.take(5).map { item ->
                CachedHeroItem(
                    isSeries = item is TvSeriesLoadResponse,
                    name = item.name,
                    url = item.url,
                    apiName = item.apiName,
                    type = item.type.name,
                    posterUrl = item.posterUrl,
                    backgroundPosterUrl = item.backgroundPosterUrl,
                    logoUrl = item.logoUrl,
                    year = item.year,
                    plot = item.plot,
                    tags = item.tags,
                    duration = item.duration,
                    score10 = item.score?.toDouble(10),
                    contentRating = item.contentRating,
                    posterHeaders = item.posterHeaders,
                )
            },
            savedAtMs = System.currentTimeMillis(),
        )
        writerExecutor.execute {
            runCatching {
                val dir = cacheDir(appContext)
                if (!dir.exists()) dir.mkdirs()
                val file = heroFile(appContext, apiName)
                val tmp = File(dir, "${file.name}.tmp")
                tmp.writeText(mapper.writeValueAsString(snapshot))
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }.onFailure { logError(it) }
        }
    }

    fun loadHero(context: Context, apiName: String): LoadedHeroEntry? {
        if (apiName.isBlank()) return null
        return runCatching {
            val file = heroFile(context.applicationContext, apiName)
            if (!file.exists()) return null
            val entry = mapper.readValue<DiskHeroEntry>(file.readText())
            val ageMs = System.currentTimeMillis() - entry.savedAtMs
            if (ageMs > MAX_DISK_AGE_MS || entry.items.isEmpty()) {
                file.delete()
                return null
            }
            @Suppress("DEPRECATION_ERROR")
            val restored = entry.items.map { item ->
                val tvType = runCatching { TvType.valueOf(item.type) }.getOrDefault(
                    if (item.isSeries) TvType.TvSeries else TvType.Movie
                )
                val parsedScore = item.score10?.let { Score.from10(it) }
                if (item.isSeries) {
                    TvSeriesLoadResponse(
                        name = item.name,
                        url = item.url,
                        apiName = item.apiName,
                        type = tvType,
                        episodes = emptyList(),
                        posterUrl = item.posterUrl,
                        year = item.year,
                        plot = item.plot,
                        score = parsedScore,
                        tags = item.tags,
                        duration = item.duration,
                        posterHeaders = item.posterHeaders,
                        backgroundPosterUrl = item.backgroundPosterUrl,
                        logoUrl = item.logoUrl,
                        contentRating = item.contentRating,
                    )
                } else {
                    MovieLoadResponse(
                        name = item.name,
                        url = item.url,
                        apiName = item.apiName,
                        type = tvType,
                        dataUrl = item.url,
                        posterUrl = item.posterUrl,
                        year = item.year,
                        plot = item.plot,
                        score = parsedScore,
                        tags = item.tags,
                        duration = item.duration,
                        posterHeaders = item.posterHeaders,
                        backgroundPosterUrl = item.backgroundPosterUrl,
                        logoUrl = item.logoUrl,
                        contentRating = item.contentRating,
                    )
                }
            }
            if (restored.isEmpty()) return null
            LoadedHeroEntry(
                items = restored,
                savedAtMs = entry.savedAtMs,
                isStale = ageMs >= STALE_AFTER_MS,
            )
        }.onFailure {
            runCatching { heroFile(context.applicationContext, apiName).delete() }
        }.getOrNull()
    }

    /** Warms Coil's image cache for the hero backdrop & logo so the first banner renders without blank pop-in. */
    fun preloadHeroImage(context: Context?, item: LoadResponse?) {
        val appContext = context?.applicationContext ?: return
        if (item == null || !item.posterHeaders.isNullOrEmpty()) return
        runCatching {
            val loader = SingletonImageLoader.get(appContext)
            val heroUrl = item.backgroundPosterUrl ?: item.posterUrl
            if (!heroUrl.isNullOrBlank()) {
                loader.enqueue(ImageRequest.Builder(appContext).data(heroUrl).build())
            }
            val logoUrl = item.logoUrl
            if (!logoUrl.isNullOrBlank()) {
                loader.enqueue(ImageRequest.Builder(appContext).data(logoUrl).build())
            }
        }
    }

    fun clearAll(context: Context) {
        writerExecutor.execute {
            runCatching {
                cacheDir(context.applicationContext).listFiles()?.forEach { it.delete() }
            }
        }
    }

    private fun SearchResponse.toCachedItem(): CachedSearchItem = when (this) {
        is AnimeSearchResponse -> CachedSearchItem(
            kind = "anime",
            name = name,
            url = url,
            apiName = apiName,
            type = type?.name,
            posterUrl = posterUrl,
            year = year,
            id = id,
            quality = quality?.name,
            posterHeaders = posterHeaders,
            score10 = score?.toDouble(10),
            otherName = otherName,
        )
        is TvSeriesSearchResponse -> CachedSearchItem(
            kind = "tv",
            name = name,
            url = url,
            apiName = apiName,
            type = type?.name,
            posterUrl = posterUrl,
            year = year,
            episodes = episodes,
            id = id,
            quality = quality?.name,
            posterHeaders = posterHeaders,
            score10 = score?.toDouble(10),
        )
        is LiveSearchResponse -> CachedSearchItem(
            kind = "live",
            name = name,
            url = url,
            apiName = apiName,
            type = type?.name,
            posterUrl = posterUrl,
            id = id,
            quality = quality?.name,
            posterHeaders = posterHeaders,
            score10 = score?.toDouble(10),
            lang = lang,
        )
        is MovieSearchResponse -> CachedSearchItem(
            kind = "movie",
            name = name,
            url = url,
            apiName = apiName,
            type = type?.name,
            posterUrl = posterUrl,
            year = year,
            id = id,
            quality = quality?.name,
            posterHeaders = posterHeaders,
            score10 = score?.toDouble(10),
        )
        else -> CachedSearchItem(
            kind = "movie",
            name = name,
            url = url,
            apiName = apiName,
            type = type?.name,
            posterUrl = posterUrl,
            id = id,
            quality = quality?.name,
            posterHeaders = posterHeaders,
            score10 = score?.toDouble(10),
        )
    }

    @Suppress("DEPRECATION_ERROR")
    private fun CachedSearchItem.toSearchResponse(): SearchResponse {
        val tvType = type?.let { raw -> runCatching { TvType.valueOf(raw) }.getOrNull() }
        val searchQuality = quality?.let { raw -> runCatching { SearchQuality.valueOf(raw) }.getOrNull() }
        val parsedScore = score10?.let { Score.from10(it) }
        return when (kind) {
            "anime" -> AnimeSearchResponse(
                name = name,
                url = url,
                apiName = apiName,
                type = tvType,
                posterUrl = posterUrl,
                year = year,
                otherName = otherName,
                id = id,
                quality = searchQuality,
                posterHeaders = posterHeaders,
                score = parsedScore,
            )
            "tv" -> TvSeriesSearchResponse(
                name = name,
                url = url,
                apiName = apiName,
                type = tvType,
                posterUrl = posterUrl,
                year = year,
                episodes = episodes,
                id = id,
                quality = searchQuality,
                posterHeaders = posterHeaders,
                score = parsedScore,
            )
            "live" -> LiveSearchResponse(
                name = name,
                url = url,
                apiName = apiName,
                type = tvType,
                posterUrl = posterUrl,
                id = id,
                quality = searchQuality,
                posterHeaders = posterHeaders,
                lang = lang,
                score = parsedScore,
            )
            else -> MovieSearchResponse(
                name = name,
                url = url,
                apiName = apiName,
                type = tvType,
                posterUrl = posterUrl,
                year = year,
                id = id,
                quality = searchQuality,
                posterHeaders = posterHeaders,
                score = parsedScore,
            )
        }
    }
}
