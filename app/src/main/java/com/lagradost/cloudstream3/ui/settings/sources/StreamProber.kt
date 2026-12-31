package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import android.os.SystemClock
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lightweight pre-flight stream health prober.
 *
 * Verifies HTTP status, video/playlist Content-Type (rejecting Cloudflare/HTML error pages),
 * HLS `#EXTM3U` signature, redirects, `Accept-Ranges` support, and TTFB latency *before*
 * ExoPlayer spends seconds connecting and retrying.
 */
object StreamProber {
    private const val PROBE_CONCURRENCY = 4
    private const val CONNECT_TIMEOUT_MS = 1_800L
    private const val READ_TIMEOUT_MS = 2_000L
    private const val CALL_TIMEOUT_MS = 2_400L

    private const val HEALTHY_CACHE_TTL_MS = 90_000L
    private const val FAILED_CACHE_TTL_MS = 35_000L

    private const val EXPIRING_HOST_TTL_MS = 3L * 60L * 60L * 1000L // 3h for signed/ephemeral hosts
    private const val STABLE_HOST_TTL_MS = 48L * 60L * 60L * 1000L // 48h for stable direct/HLS hosts

    private val STRIPPED_HEADERS = setOf(
        "host",
        "range",
        "content-length",
        "connection",
        "keep-alive",
        "accept-encoding",
        "transfer-encoding",
    )

    private val EXPIRING_KEYWORDS = listOf(
        "fsl",
        "fastdl",
        "hubcloud",
        "hub-cloud",
        "hubdrive",
        "pixeldrain",
        "r2.cloudflarestorage",
        "workers.dev",
        "sig=",
        "signature=",
        "expires=",
        "x-amz-expires",
        "token=",
    )

    private val probeSemaphore = Semaphore(PROBE_CONCURRENCY)

    private data class CachedVerdict(
        val result: ProbeResult,
        val cachedAtMs: Long,
    )

    private val verdictCache = ConcurrentHashMap<String, CachedVerdict>()

    private val probeClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    data class ProbeResult(
        val link: ExtractorLink,
        val playable: Boolean,
        val httpCode: Int?,
        val ttfbMs: Long,
        val finalUrl: String,
        val contentType: String?,
        val supportsRanges: Boolean?,
        val isHtmlError: Boolean = false,
        val isTimeout: Boolean = false,
        val failureReason: String? = null,
    )

    fun isProbableHttpLink(link: ExtractorLink?): Boolean {
        if (link == null) return false
        val url = link.url.trim()
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return false
        }
        return link.type != ExtractorLinkType.MAGNET && link.type != ExtractorLinkType.TORRENT
    }

    fun isExpiringUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        return EXPIRING_KEYWORDS.any { lower.contains(it) }
    }

    /** Returns recommended soft TTL for a cached link without deleting the user's disk cache. */
    fun recommendedCacheTtlMs(url: String?, maxRetentionDays: Int): Long {
        val maxMs = maxRetentionDays.coerceIn(1, 7) * 24L * 60L * 60L * 1000L
        val target = if (isExpiringUrl(url)) EXPIRING_HOST_TTL_MS else STABLE_HOST_TTL_MS
        return minOf(target, maxMs)
    }

    /**
     * Canonical deduplication key collapsing identical underlying mirrors emitted under
     * different CineStream sub-provider names.
     */
    fun canonicalDedupeKey(link: ExtractorLink): String {
        val normalizedUrl = CS3IPlayer.normalizePlaybackUrl(link.url.trim())
        return try {
            val uri = URI(normalizedUrl)
            val host = uri.host?.lowercase()?.removePrefix("www.").orEmpty()
            val path = uri.path.orEmpty().trimEnd('/').lowercase()
            val idParam = uri.rawQuery
                ?.split('&')
                ?.firstOrNull { it.startsWith("id=", ignoreCase = true) || it.startsWith("file=", ignoreCase = true) }
                ?.lowercase()
                .orEmpty()
            if (host.isBlank()) normalizedUrl.lowercase() else "$host$path|$idParam"
        } catch (_: Throwable) {
            normalizedUrl.lowercase()
        }
    }

    fun clearCache() {
        verdictCache.clear()
    }

    fun invalidateUrl(url: String?) {
        if (url.isNullOrBlank()) return
        val normalized = CS3IPlayer.normalizePlaybackUrl(url.trim())
        verdictCache.remove(normalized)
    }

    private fun buildRequest(
        targetUrl: String,
        link: ExtractorLink,
        method: String,
        withRangeHeader: Boolean,
    ): Request {
        val builder = Request.Builder().url(targetUrl)
        val isPixeldrain = CS3IPlayer.isPixeldrainUrl(targetUrl)
        val headers = link.headers
        var hasUserAgent = false

        if (headers.isNotEmpty()) {
            for ((k, v) in headers) {
                val lower = k.trim().lowercase()
                if (lower in STRIPPED_HEADERS || v.isBlank()) continue
                if (isPixeldrain && (lower == "referer" || lower == "origin" || lower == "cookie")) continue
                if (lower == "user-agent") hasUserAgent = true
                builder.header(k.trim(), v)
            }
        }
        if (!isPixeldrain && link.referer.isNotBlank() && headers.keys.none { it.equals("referer", ignoreCase = true) }) {
            builder.header("Referer", link.referer)
        }
        if (!hasUserAgent) {
            builder.header("User-Agent", USER_AGENT)
        }
        builder.header("Accept-Encoding", "identity")
        if (withRangeHeader) {
            builder.header("Range", "bytes=0-1")
        }
        if (method == "HEAD") {
            builder.head()
        } else {
            builder.get()
        }
        return builder.build()
    }

    private fun isPlayableContentType(
        contentType: String?,
        url: String,
        isM3u8Link: Boolean,
    ): Boolean {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (ct.isEmpty()) return true // Many raw MP4 CDNs omit Content-Type on HEAD/206.
        if (ct.startsWith("text/html") || ct == "application/xhtml+xml" || ct == "application/json") {
            return false
        }
        if (ct.startsWith("video/") || ct.startsWith("audio/")) return true
        if (ct.contains("mpegurl") || ct.contains("dash+xml")) return true
        if (ct == "application/octet-stream" || ct == "binary/octet-stream") return true
        if (ct == "application/vnd.ms-sstr+xml") return true
        if (isM3u8Link || url.contains(".m3u8", ignoreCase = true)) {
            return ct.startsWith("text/plain")
        }
        // Reject unknown plain text error pages.
        return !ct.startsWith("text/")
    }

    suspend fun probe(
        context: Context?,
        apiName: String?,
        link: ExtractorLink,
        contentBucket: ContentBucket = ContentBucket.OTHER,
        recordHealth: Boolean = true,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val targetUrl = CS3IPlayer.normalizePlaybackUrl(link.url.trim())
        if (!isProbableHttpLink(link)) {
            return@withContext ProbeResult(
                link = link,
                playable = true,
                httpCode = null,
                ttfbMs = 0L,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
            )
        }

        val now = System.currentTimeMillis()
        verdictCache[targetUrl]?.let { cached ->
            val ttl = if (cached.result.playable) HEALTHY_CACHE_TTL_MS else FAILED_CACHE_TTL_MS
            if (now - cached.cachedAtMs <= ttl) {
                return@withContext cached.result.copy(link = link)
            }
        }

        probeSemaphore.withPermit {
            // Re-check cache after waiting for permit.
            val afterWait = System.currentTimeMillis()
            verdictCache[targetUrl]?.let { cached ->
                val ttl = if (cached.result.playable) HEALTHY_CACHE_TTL_MS else FAILED_CACHE_TTL_MS
                if (afterWait - cached.cachedAtMs <= ttl) {
                    return@withPermit cached.result.copy(link = link)
                }
            }

            val isPixeldrain = CS3IPlayer.isPixeldrainUrl(targetUrl)
            val isM3u8 = link.type == ExtractorLinkType.M3U8 || targetUrl.contains(".m3u8", ignoreCase = true)

            // Pixeldrain uses a single GET Range probe to avoid wasting quota with HEAD+GET.
            var result = if (isPixeldrain || isM3u8) {
                executeProbe(targetUrl, link, method = "GET", withRange = !isM3u8, isM3u8 = isM3u8)
            } else {
                val headResult = executeProbe(targetUrl, link, method = "HEAD", withRange = false, isM3u8 = false)
                when {
                    headResult.playable -> headResult
                    headResult.httpCode in setOf(400, 403, 405, 501) -> {
                        // Many CDNs reject HEAD while happily serving ranged GETs.
                        executeProbe(targetUrl, link, method = "GET", withRange = true, isM3u8 = false)
                    }
                    else -> headResult
                }
            }

            verdictCache[targetUrl] = CachedVerdict(result, System.currentTimeMillis())

            if (recordHealth) {
                if (result.playable) {
                    SourceHealthStore.recordProbeSuccess(
                        context = context,
                        apiName = apiName,
                        link = link,
                        ttfbMs = result.ttfbMs,
                        supportsRanges = result.supportsRanges,
                        contentBucket = contentBucket,
                    )
                } else {
                    SourceHealthStore.recordProbeFailure(
                        context = context,
                        apiName = apiName,
                        link = link,
                        httpCode = result.httpCode,
                        isTimeout = result.isTimeout,
                        isHtmlError = result.isHtmlError,
                        contentBucket = contentBucket,
                    )
                }
            }
            result
        }
    }

    private fun executeProbe(
        targetUrl: String,
        link: ExtractorLink,
        method: String,
        withRange: Boolean,
        isM3u8: Boolean,
    ): ProbeResult {
        val start = SystemClock.elapsedRealtime()
        return try {
            val req = buildRequest(targetUrl, link, method, withRange)
            probeClient.newCall(req).execute().use { resp ->
                val ttfb = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                val code = resp.code
                val finalUrl = resp.request.url.toString()
                val contentType = resp.header("Content-Type")
                val acceptRanges = resp.header("Accept-Ranges")
                val supportsRanges = when {
                    code == 206 -> true
                    acceptRanges.equals("bytes", ignoreCase = true) -> true
                    acceptRanges.equals("none", ignoreCase = true) -> false
                    else -> null
                }

                if (code !in 200..299 && code != 206) {
                    return ProbeResult(
                        link = link,
                        playable = false,
                        httpCode = code,
                        ttfbMs = ttfb,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        supportsRanges = supportsRanges,
                        failureReason = "HTTP $code",
                    )
                }

                if (!isPlayableContentType(contentType, finalUrl, isM3u8)) {
                    val html = contentType?.contains("html", ignoreCase = true) == true
                    return ProbeResult(
                        link = link,
                        playable = false,
                        httpCode = code,
                        ttfbMs = ttfb,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        supportsRanges = supportsRanges,
                        isHtmlError = html,
                        failureReason = "Invalid content-type: $contentType",
                    )
                }

                // For HLS playlists, peek up to 16KB to verify #EXTM3U and capture the first
                // variant/segment URL so we can catch playlist-200 / segment-403 traps before playback.
                var hlsFirstUrl: String? = null
                var hlsIsMaster = false
                if (method == "GET" && (isM3u8 || contentType?.contains("mpegurl", ignoreCase = true) == true)) {
                    val body = resp.body
                    val manifestText = if (body != null) {
                        val src = body.source()
                        runCatching { src.request(16_384L) }
                        val size = minOf(src.buffer.size, 16_384L).toInt()
                        if (size > 0) src.buffer.snapshot(size).utf8() else ""
                    } else ""
                    val trimmed = manifestText.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#EXTM3U")) {
                        val looksHtml = trimmed.startsWith("<!DOCTYPE", ignoreCase = true) ||
                            trimmed.startsWith("<html", ignoreCase = true)
                        return ProbeResult(
                            link = link,
                            playable = false,
                            httpCode = code,
                            ttfbMs = ttfb,
                            finalUrl = finalUrl,
                            contentType = contentType,
                            supportsRanges = supportsRanges,
                            isHtmlError = looksHtml,
                            failureReason = if (looksHtml) "HTML returned for m3u8" else "Not an m3u8 playlist",
                        )
                    }
                    if (trimmed.startsWith("#EXTM3U")) {
                        val parsed = extractFirstHlsUrl(trimmed, finalUrl)
                        hlsIsMaster = parsed.first
                        hlsFirstUrl = parsed.second
                    }
                }

                // Return the parsed HLS target to probe after `resp.use` closes this connection.
                if (hlsFirstUrl != null) {
                    return@use ProbeResult(
                        link = link,
                        playable = true,
                        httpCode = code,
                        ttfbMs = ttfb,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        supportsRanges = supportsRanges,
                        failureReason = if (hlsIsMaster) "HLS_MASTER:$hlsFirstUrl" else "HLS_SEG:$hlsFirstUrl",
                    )
                }

                ProbeResult(
                    link = link,
                    playable = true,
                    httpCode = code,
                    ttfbMs = ttfb,
                    finalUrl = finalUrl,
                    contentType = contentType,
                    supportsRanges = supportsRanges,
                )
            }.let { baseResult ->
                val marker = baseResult.failureReason
                if (!baseResult.playable || marker == null ||
                    (!marker.startsWith("HLS_MASTER:") && !marker.startsWith("HLS_SEG:"))
                ) {
                    return@let baseResult
                }
                val isMaster = marker.startsWith("HLS_MASTER:")
                val target = marker.substringAfter(':')
                val cleanBase = baseResult.copy(failureReason = null)
                probeHlsFirstSegment(
                    initialUrl = target,
                    isMaster = isMaster,
                    link = link,
                    baseResult = cleanBase,
                )
            }
        } catch (t: SocketTimeoutException) {
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            ProbeResult(
                link = link,
                playable = false,
                httpCode = null,
                ttfbMs = elapsed,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
                isTimeout = true,
                failureReason = "Timeout",
            )
        } catch (t: InterruptedIOException) {
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            ProbeResult(
                link = link,
                playable = false,
                httpCode = null,
                ttfbMs = elapsed,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
                isTimeout = true,
                failureReason = t.message ?: "Interrupted timeout",
            )
        } catch (t: Throwable) {
            val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
            ProbeResult(
                link = link,
                playable = false,
                httpCode = null,
                ttfbMs = elapsed,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
                failureReason = t.message ?: t::class.java.simpleName,
            )
        }
    }

    private fun extractFirstHlsUrl(manifest: String, baseUrl: String): Pair<Boolean, String?> {
        val baseHttpUrl = baseUrl.toHttpUrlOrNull() ?: return false to null
        val isMaster = manifest.contains("#EXT-X-STREAM-INF", ignoreCase = true)
        var afterStreamInf = false

        for (rawLine in manifest.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (!isMaster && line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                val uriMatch = Regex("""URI\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(line)
                val mapUri = uriMatch?.groupValues?.getOrNull(1)?.trim()
                if (!mapUri.isNullOrEmpty()) {
                    val resolved = baseHttpUrl.resolve(mapUri)?.toString()
                    if (resolved != null && (resolved.startsWith("http://") || resolved.startsWith("https://"))) {
                        return false to resolved
                    }
                }
                continue
            }

            if (line.startsWith("#")) {
                if (isMaster && line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    afterStreamInf = true
                }
                continue
            }

            if (isMaster && !afterStreamInf) continue

            val resolved = baseHttpUrl.resolve(line)?.toString()
            if (resolved != null && (resolved.startsWith("http://") || resolved.startsWith("https://"))) {
                return isMaster to resolved
            }
        }
        return isMaster to null
    }

    private fun probeHlsFirstSegment(
        initialUrl: String,
        isMaster: Boolean,
        link: ExtractorLink,
        baseResult: ProbeResult,
    ): ProbeResult {
        var segmentUrl: String? = if (isMaster) null else initialUrl

        if (isMaster) {
            val variantResult = runCatching {
                val req = buildRequest(initialUrl, link, method = "GET", withRangeHeader = false)
                probeClient.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val finalUrl = resp.request.url.toString()
                    if (code !in 200..299 && code != 206) {
                        return@use code to null
                    }
                    val body = resp.body
                    val text = if (body != null) {
                        val src = body.source()
                        runCatching { src.request(16_384L) }
                        val size = minOf(src.buffer.size, 16_384L).toInt()
                        if (size > 0) src.buffer.snapshot(size).utf8() else ""
                    } else ""
                    val trimmed = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
                    if (trimmed.startsWith("#EXTM3U")) {
                        code to extractFirstHlsUrl(trimmed, finalUrl).second
                    } else {
                        code to null
                    }
                }
            }.getOrNull() ?: return baseResult

            val (varCode, firstSeg) = variantResult
            if (varCode !in 200..299 && varCode != 206) {
                return baseResult.copy(
                    playable = false,
                    httpCode = varCode,
                    failureReason = "HLS variant HTTP $varCode",
                )
            }
            segmentUrl = firstSeg
        }

        val targetSeg = segmentUrl ?: return baseResult
        return runCatching {
            val segReq = buildRequest(targetSeg, link, method = "GET", withRangeHeader = true)
            probeClient.newCall(segReq).execute().use { resp ->
                val segCode = resp.code
                if (segCode !in 200..299 && segCode != 206) {
                    baseResult.copy(
                        playable = false,
                        httpCode = segCode,
                        failureReason = "HLS segment HTTP $segCode",
                    )
                } else {
                    baseResult
                }
            }
        }.getOrDefault(baseResult)
    }
}
