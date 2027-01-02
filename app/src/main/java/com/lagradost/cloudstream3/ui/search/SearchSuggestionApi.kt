package com.lagradost.cloudstream3.ui.search

import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream4.search.FuzzySearch
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URLEncoder

/**
 * API for fetching typo-tolerant search suggestions and fuzzy title corrections.
 * Combines TheMovieDB multi-search with IMDb's fast suggestion endpoint and ranks
 * candidates with [FuzzySearch].
 */
object SearchSuggestionApi {
    private const val TMDB_API_URL = "https://api.themoviedb.org/3/search/multi"
    private const val TMDB_API_KEY = "e6333b32409e02a4a6eba6fb7ff866bb"
    private const val IMDB_SUGGESTION_BASE = "https://v3.sg.media-imdb.com/suggestion/x"

    @Serializable
    data class TmdbSearchResult(
        @JsonProperty("results") @SerialName("results") val results: List<TmdbSearchItem>?,
    )

    @Serializable
    data class TmdbSearchItem(
        @JsonProperty("media_type") @SerialName("media_type") val mediaType: String?,
        @JsonProperty("title") @SerialName("title") val title: String?,
        @JsonProperty("name") @SerialName("name") val name: String?,
        @JsonProperty("original_title") @SerialName("original_title") val originalTitle: String?,
        @JsonProperty("original_name") @SerialName("original_name") val originalName: String?,
    )

    @Serializable
    data class ImdbSuggestionResult(
        @JsonProperty("d") @SerialName("d") val items: List<ImdbSuggestionItem>? = null,
    )

    @Serializable
    data class ImdbSuggestionItem(
        @JsonProperty("l") @SerialName("l") val label: String? = null,
        @JsonProperty("qid") @SerialName("qid") val kind: String? = null,
    )

    private val allowedImdbKinds = setOf("feature", "movie", "tvSeries", "tvMiniSeries", "tvMovie", "tvSpecial", "short", "video")

    /**
     * Fetches fuzzy-ranked suggestions for [query] from TMDB + IMDb fallback.
     */
    suspend fun getSuggestions(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.length < 2) return emptyList()

        return coroutineScope {
            val tmdbDeferred = async { fetchTmdbSuggestions(trimmed) }
            val imdbDeferred = async { fetchImdbSuggestions(trimmed) }
            val tmdb = tmdbDeferred.await()
            val imdb = imdbDeferred.await()

            val merged = (tmdb + imdb)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }

            if (merged.isEmpty()) return@coroutineScope emptyList()

            merged.sortedByDescending { candidate ->
                val fScore = FuzzySearch.score(trimmed, candidate)
                val tmdbBonus = if (tmdb.any { it.equals(candidate, ignoreCase = true) }) 4 else 0
                fScore + tmdbBonus
            }.take(10)
        }
    }

    /**
     * Returns the best typo-corrected movie/TV title for [query], or null if no strong
     * correction differs from [query].
     */
    suspend fun findBestTitleCorrection(query: String): String? {
        val trimmed = query.trim()
        if (trimmed.length < 3) return null
        val candidates = getSuggestions(trimmed)
        if (candidates.isEmpty()) return null

        val best = candidates.firstOrNull { candidate ->
            !candidate.equals(trimmed, ignoreCase = true) &&
                FuzzySearch.score(trimmed, candidate) >= 58
        } ?: candidates.firstOrNull { !it.equals(trimmed, ignoreCase = true) }

        return best?.takeIf { !it.equals(trimmed, ignoreCase = true) }
    }

    private suspend fun fetchTmdbSuggestions(query: String): List<String> = try {
        val response = app.get(
            TMDB_API_URL,
            params = mapOf(
                "api_key" to TMDB_API_KEY,
                "query" to query,
                "language" to "en-US",
            ),
            cacheTime = 60 * 24,
        )
        parseSuggestions(response)
    } catch (e: Exception) {
        logError(e)
        emptyList()
    }

    private suspend fun fetchImdbSuggestions(query: String): List<String> = try {
        val encoded = URLEncoder.encode(query.lowercase(), "UTF-8").replace("+", "%20")
        val response = app.get(
            "$IMDB_SUGGESTION_BASE/$encoded.json",
            cacheTime = 60 * 24,
        )
        val parsed = response.parsed<ImdbSuggestionResult>()
        parsed.items
            ?.filter { it.kind == null || it.kind in allowedImdbKinds }
            ?.mapNotNull { it.label }
            ?.distinctBy { it.lowercase() }
            ?.take(8)
            ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun parseSuggestions(response: NiceResponse): List<String> {
        return try {
            val parsed = response.parsed<TmdbSearchResult>()
            parsed.results
                ?.filter { it.mediaType == "movie" || it.mediaType == "tv" }
                ?.mapNotNull { it.title ?: it.name }
                ?.distinct()
                ?.take(10)
                ?: emptyList()
        } catch (e: Exception) {
            logError(e)
            emptyList()
        }
    }
}
