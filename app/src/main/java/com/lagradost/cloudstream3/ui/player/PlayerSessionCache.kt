package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.concurrent.Executors

/**
 * Lightweight on-disk snapshot of the active [GeneratorPlayer] session.
 *
 * When Android kills CloudStream's background process while the player is paused,
 * [GeneratorPlayer]'s in-memory `generators` map is wiped and reopening the app
 * used to exit the player back to the details page and reload everything.
 * Saving the current link, cached mirrors/subtitles, episodes, and exact playback
 * position lets the player restore directly to the paused video frame until the
 * user explicitly closes the player or removes the app.
 */
object PlayerSessionCache {
    private const val TAG = "PlayerSessionCache"
    private const val FILE_NAME = "active_player_session.json"
    private val writerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var lastSavedUuid: String? = null

    data class CachedAudioFile(
        val url: String,
        val headers: Map<String, String>? = null,
    )

    data class CachedExtractorLink(
        val source: String,
        val name: String,
        val url: String,
        val referer: String = "",
        val quality: Int = 0,
        val headers: Map<String, String> = emptyMap(),
        val extractorData: String? = null,
        val type: ExtractorLinkType = ExtractorLinkType.VIDEO,
        val audioTracks: List<CachedAudioFile> = emptyList(),
    ) {
        @Suppress("DEPRECATION")
        fun toExtractorLink(): ExtractorLink {
            val tracks = if (audioTracks.isEmpty()) {
                emptyList()
            } else {
                audioTracks.mapNotNull { track ->
                    runCatching {
                        runBlocking {
                            newAudioFile(track.url) {
                                this.headers = track.headers
                            }
                        }
                    }.getOrNull()
                }
            }
            return ExtractorLink(
                source = source,
                name = name,
                url = url,
                referer = referer,
                quality = quality,
                headers = headers,
                extractorData = extractorData,
                type = type,
                audioTracks = tracks,
            )
        }

        companion object {
            fun from(link: ExtractorLink): CachedExtractorLink = CachedExtractorLink(
                source = link.source,
                name = link.name,
                url = link.url,
                referer = link.referer,
                quality = link.quality,
                headers = link.headers,
                extractorData = link.extractorData,
                type = link.type,
                audioTracks = link.audioTracks.map { CachedAudioFile(it.url, it.headers) },
            )
        }
    }

    data class CachedExtractorUri(
        val uri: String,
        val name: String,
        val basePath: String? = null,
        val relativePath: String? = null,
        val displayName: String? = null,
        val id: Int? = null,
        val parentId: Int? = null,
        val episode: Int? = null,
        val season: Int? = null,
        val headerName: String? = null,
        val tvType: TvType? = null,
    ) {
        fun toExtractorUri(): ExtractorUri = ExtractorUri(
            uri = uri.toUri(),
            name = name,
            basePath = basePath,
            relativePath = relativePath,
            displayName = displayName,
            id = id,
            parentId = parentId,
            episode = episode,
            season = season,
            headerName = headerName,
            tvType = tvType,
        )

        companion object {
            fun from(value: ExtractorUri): CachedExtractorUri = CachedExtractorUri(
                uri = value.uri.toString(),
                name = value.name,
                basePath = value.basePath,
                relativePath = value.relativePath,
                displayName = value.displayName,
                id = value.id,
                parentId = value.parentId,
                episode = value.episode,
                season = value.season,
                headerName = value.headerName,
                tvType = value.tvType,
            )
        }
    }

    data class CachedVideoLink(
        val link: CachedExtractorLink? = null,
        val uri: CachedExtractorUri? = null,
    ) {
        fun toVideoLink(): VideoLink = link?.toExtractorLink() to uri?.toExtractorUri()

        companion object {
            fun from(videoLink: VideoLink): CachedVideoLink? {
                val cachedLink = videoLink.first?.let(CachedExtractorLink::from)
                val cachedUri = videoLink.second?.let(CachedExtractorUri::from)
                if (cachedLink == null && cachedUri == null) return null
                return CachedVideoLink(cachedLink, cachedUri)
            }
        }
    }

    data class PlayerSessionSnapshot(
        val uuid: String,
        val episodeIndex: Int = 0,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val selectedLink: CachedVideoLink? = null,
        val selectedSubtitle: SubtitleData? = null,
        val links: List<CachedVideoLink> = emptyList(),
        val subtitles: List<SubtitleData> = emptyList(),
        val episodes: List<ResultEpisode> = emptyList(),
        val fallbackId: Int? = null,
        val savedAtMs: Long = System.currentTimeMillis(),
    )

    private fun sessionFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun save(context: Context, snapshot: PlayerSessionSnapshot, sync: Boolean = false) {
        val file = sessionFile(context)
        val writeTask = Runnable {
            try {
                lastSavedUuid = snapshot.uuid
                val json = mapper.writeValueAsString(snapshot)
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(json)
                if (!tmp.renameTo(file)) {
                    file.writeText(json)
                    tmp.delete()
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
        if (sync) {
            writeTask.run()
        } else {
            writerExecutor.execute(writeTask)
        }
    }

    fun load(context: Context, expectedUuid: String? = null): PlayerSessionSnapshot? {
        return try {
            val file = sessionFile(context)
            if (!file.exists()) return null
            val raw = file.readText()
            if (raw.isBlank()) return null
            val snapshot: PlayerSessionSnapshot = mapper.readValue(raw)
            if (expectedUuid != null && snapshot.uuid != expectedUuid) {
                Log.w(TAG, "Ignoring stale session uuid=${snapshot.uuid}, expected=$expectedUuid")
                return null
            }
            snapshot
        } catch (t: Throwable) {
            logError(t)
            null
        }
    }

    fun clear(context: Context, onlyUuid: String? = null) {
        val file = sessionFile(context)
        val clearTask = Runnable {
            try {
                if (onlyUuid != null && lastSavedUuid != null && lastSavedUuid != onlyUuid) {
                    return@Runnable
                }
                if (file.exists()) {
                    file.delete()
                }
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                if (tmp.exists()) {
                    tmp.delete()
                }
                if (onlyUuid == null || lastSavedUuid == onlyUuid) {
                    lastSavedUuid = null
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }
        writerExecutor.execute(clearTask)
    }

    /**
     * Reconstructs a [VideoGenerator] from a persisted [PlayerSessionSnapshot].
     * For [RepoLinkGenerator]-backed sessions we also seed [RepoLinkGenerator.cache]
     * so cached mirrors/subtitles remain immediately available while still allowing
     * future link refreshes if a CDN URL expires.
     */
    fun buildRestoredGenerator(
        snapshot: PlayerSessionSnapshot,
        links: Set<VideoLink>,
        subtitles: Set<SubtitleData>,
    ): VideoGenerator<*> {
        if (snapshot.episodes.isNotEmpty()) {
            val ep = snapshot.episodes.getOrNull(snapshot.episodeIndex)
            if (ep != null && links.isNotEmpty()) {
                val extractorLinks = links.mapNotNull { it.first }.toMutableSet()
                synchronized(RepoLinkGenerator.cache) {
                    RepoLinkGenerator.cache[ep.apiName to ep.id] = Cache(
                        linkCache = extractorLinks,
                        subtitleCache = subtitles.toMutableSet(),
                        saturated = true,
                    )
                }
            }
            return RepoLinkGenerator(episodes = snapshot.episodes, page = null)
        }
        return CachedVideoGenerator(
            id = snapshot.fallbackId,
            cachedLinks = links,
            cachedSubtitles = subtitles,
        )
    }

    private class CachedVideoGenerator(
        id: Int?,
        private val cachedLinks: Set<VideoLink>,
        private val cachedSubtitles: Set<SubtitleData>,
    ) : NoVideoGenerator(id) {
        override val hasCache: Boolean = true
        override val canSkipLoading: Boolean = true

        override suspend fun generateLinks(
            clearCache: Boolean,
            sourceTypes: Set<ExtractorLinkType>,
            callback: (Pair<ExtractorLink?, ExtractorUri?>) -> Unit,
            subtitleCallback: (SubtitleData) -> Unit,
            offset: Int,
            isCasting: Boolean,
        ): Boolean {
            cachedLinks.forEach { link ->
                val linkType = link.first?.type
                if (linkType == null || sourceTypes.contains(linkType)) {
                    callback(link)
                }
            }
            cachedSubtitles.forEach(subtitleCallback)
            return true
        }
    }
}
