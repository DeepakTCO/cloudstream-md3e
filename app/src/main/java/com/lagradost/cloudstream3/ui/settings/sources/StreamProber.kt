package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.webkit.CookieManager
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
import org.json.JSONObject
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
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
    private const val PROBE_CONCURRENCY = 8
    private const val CONNECT_TIMEOUT_MS = 1_100L
    private const val READ_TIMEOUT_MS = 1_200L
    private const val CALL_TIMEOUT_MS = 1_600L

    private const val SPEED_BURST_BYTES = 49_152 // 48 KB burst: catches stalled/crawling servers inside ~1.6s
    private const val SPEED_BURST_MIN_SAMPLE_BYTES = 8_192 // 8 KB minimum before judging stall
    private const val SPEED_BURST_MAX_MS = 650L
    private const val MIN_ACCEPTABLE_MBPS = 1.0 // Reject links crawling below ~125 KB/s
    private const val PATIENT_CONNECT_TIMEOUT_MS = 2_600L
    private const val PATIENT_READ_TIMEOUT_MS = 3_000L
    private const val PATIENT_CALL_TIMEOUT_MS = 3_800L
    private const val PATIENT_BURST_MAX_MS = 1_200L
    private const val PATIENT_MIN_ACCEPTABLE_MBPS = 0.5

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

    private val patientProbeClient: OkHttpClient by lazy {
        app.baseClient.newBuilder()
            .cache(null)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .connectTimeout(PATIENT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PATIENT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PATIENT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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
        val throughputMbps: Double? = null,
        val maxWidth: Int = 0,
        val maxHeight: Int = 0,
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

    /**
     * Decodes a JWT payload's `exp` claim (without verifying signature) and returns true if
     * the token is already expired or within [leewaySeconds] of expiring.
     */
    fun isJwtExpired(token: String?, leewaySeconds: Long = 60L): Boolean {
        val raw = token?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim() ?: return false
        val parts = raw.split('.')
        if (parts.size < 2) return false
        return runCatching {
            val decoded = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            val json = JSONObject(String(decoded, Charsets.UTF_8))
            if (!json.has("exp")) return@runCatching false
            val expSec = json.optLong("exp", 0L)
            if (expSec <= 0L) return@runCatching false
            val nowSec = System.currentTimeMillis() / 1000L
            expSec <= nowSec + leewaySeconds
        }.getOrDefault(false)
    }

    /**
     * Parses common signed-URL expiration timestamps (`expires`, `exp`, `e`, or S3/R2
     * `X-Amz-Date` + `X-Amz-Expires`) into epoch milliseconds, or null if none found.
     */
    fun parseUrlExpiryMs(url: String?): Long? {
        if (url.isNullOrBlank()) return null
        val httpUrl = url.toHttpUrlOrNull() ?: return null

        val directParam = listOf("expires", "exp", "e")
            .firstNotNullOfOrNull { name -> httpUrl.queryParameter(name)?.trim() }
        if (!directParam.isNullOrEmpty()) {
            val num = directParam.toLongOrNull()
            if (num != null) {
                return when {
                    num in 1_000_000_000L..9_999_999_999L -> num * 1000L
                    num in 1_000_000_000_000L..9_999_999_999_999L -> num
                    else -> null
                }
            }
        }

        val amzDate = httpUrl.queryParameter("X-Amz-Date") ?: httpUrl.queryParameter("x-amz-date")
        val amzExpires = (httpUrl.queryParameter("X-Amz-Expires") ?: httpUrl.queryParameter("x-amz-expires"))
            ?.toLongOrNull()
        if (!amzDate.isNullOrBlank() && amzExpires != null && amzExpires > 0L) {
            return runCatching {
                val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                val startMs = fmt.parse(amzDate)?.time ?: return@runCatching null
                startMs + amzExpires * 1000L
            }.getOrNull()
        }
        return null
    }

    /** True when either the URL signature timestamp or a Bearer JWT header is expired/imminent. */
    fun isAuthOrUrlExpired(
        url: String?,
        headers: Map<String, String> = emptyMap(),
        leewayMs: Long = 60_000L,
    ): Boolean {
        val nowMs = System.currentTimeMillis()
        val urlExpMs = parseUrlExpiryMs(url)
        if (urlExpMs != null && urlExpMs <= nowMs + leewayMs) {
            return true
        }
        val authValue = headers.entries.firstOrNull {
            it.key.equals("Authorization", ignoreCase = true)
        }?.value
        if (!authValue.isNullOrBlank() && authValue.startsWith("Bearer ", ignoreCase = true)) {
            if (isJwtExpired(authValue, leewaySeconds = leewayMs / 1000L)) {
                return true
            }
        }
        return false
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
        extraCookie: String? = null,
    ): Request {
        val builder = Request.Builder().url(targetUrl)
        val isPixeldrain = CS3IPlayer.isPixeldrainUrl(targetUrl)
        val headers = link.headers
        var hasUserAgent = false
        var hasAuthorization = false
        var hasCookie = false

        if (headers.isNotEmpty()) {
            for ((k, v) in headers) {
                val lower = k.trim().lowercase()
                if (lower in STRIPPED_HEADERS || v.isBlank()) continue
                if (isPixeldrain && (lower == "referer" || lower == "origin" || lower == "cookie")) continue
                if (lower == "user-agent") hasUserAgent = true
                if (lower == "authorization") hasAuthorization = true
                if (lower == "cookie") hasCookie = true
                builder.header(k.trim(), v)
            }
        }
        // Extract HTTP Basic Auth from URI userInfo (matching CS3IPlayer.createVideoSource).
        if (!hasAuthorization) {
            runCatching {
                val userInfo = URI(targetUrl).rawUserInfo
                if (!userInfo.isNullOrEmpty() && userInfo.contains(':')) {
                    val decoded = java.net.URLDecoder.decode(userInfo, Charsets.UTF_8.name())
                    val encoded = Base64.encodeToString(decoded.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    builder.header("Authorization", "Basic $encoded")
                }
            }
        }
        if (!isPixeldrain && !hasCookie) {
            val cookieValue = extraCookie?.takeIf { it.isNotBlank() }
                ?: runCatching { CookieManager.getInstance().getCookie(targetUrl) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
            if (cookieValue != null) {
                builder.header("Cookie", cookieValue)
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
            val endByte = if (isPixeldrain) 1 else (SPEED_BURST_BYTES - 1)
            builder.header("Range", "bytes=0-$endByte")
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
        patient: Boolean = false,
    ): ProbeResult = withContext(Dispatchers.IO) {
        val targetUrl = CS3IPlayer.normalizePlaybackUrl(link.url.trim())
        if (!isProbableHttpLink(link)) {
            return@withContext ProbeResult(
                link = link,
                playable = false,
                httpCode = null,
                ttfbMs = 0L,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
            )
        }

        if (isAuthOrUrlExpired(targetUrl, link.headers)) {
            return@withContext ProbeResult(
                link = link,
                playable = false,
                httpCode = 401,
                ttfbMs = 1L,
                finalUrl = targetUrl,
                contentType = null,
                supportsRanges = null,
                failureReason = "Token/URL expired",
            )
        }

        val now = System.currentTimeMillis()
        verdictCache[targetUrl]?.let { cached ->
            val skipCachedTimeout = patient && !cached.result.playable && cached.result.isTimeout
            val ttl = if (cached.result.playable) HEALTHY_CACHE_TTL_MS else FAILED_CACHE_TTL_MS
            if (!skipCachedTimeout && now - cached.cachedAtMs <= ttl) {
                return@withContext cached.result.copy(link = link)
            }
        }

        probeSemaphore.withPermit {
            // Re-check cache after waiting for permit.
            val afterWait = System.currentTimeMillis()
            verdictCache[targetUrl]?.let { cached ->
                val skipCachedTimeout = patient && !cached.result.playable && cached.result.isTimeout
                val ttl = if (cached.result.playable) HEALTHY_CACHE_TTL_MS else FAILED_CACHE_TTL_MS
                if (!skipCachedTimeout && afterWait - cached.cachedAtMs <= ttl) {
                    return@withPermit cached.result.copy(link = link)
                }
            }

            val isPixeldrain = CS3IPlayer.isPixeldrainUrl(targetUrl)
            val isM3u8 = link.type == ExtractorLinkType.M3U8 || targetUrl.contains(".m3u8", ignoreCase = true)

            // Pixeldrain uses a single 2-byte GET Range probe to avoid burning quota.
            // Other direct links run a burst GET to measure real throughput
            // and reject servers that return 200 OK headers then stall or crawl.
            var result = if (isPixeldrain || isM3u8) {
                executeProbe(targetUrl, link, method = "GET", withRange = !isM3u8, isM3u8 = isM3u8, patient = patient)
            } else {
                val getBurst = executeProbe(targetUrl, link, method = "GET", withRange = true, isM3u8 = false, patient = patient)
                when {
                    getBurst.playable -> getBurst
                    getBurst.httpCode == 416 -> {
                        executeProbe(targetUrl, link, method = "HEAD", withRange = false, isM3u8 = false, patient = patient)
                    }
                    else -> getBurst
                }
            }

            if (result.playable || !patient) {
                verdictCache[targetUrl] = CachedVerdict(result, System.currentTimeMillis())
            }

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
        patient: Boolean = false,
    ): ProbeResult {
        val client = if (patient) patientProbeClient else probeClient
        val start = SystemClock.elapsedRealtime()
        return try {
            val req = buildRequest(targetUrl, link, method, withRange)
            client.newCall(req).execute().use { resp ->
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
                    val reason = if (code == 401) {
                        val scheme = resp.header("WWW-Authenticate")
                            ?.substringBefore(' ')
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        if (scheme != null) "HTTP 401 ($scheme)" else "HTTP 401"
                    } else {
                        "HTTP $code"
                    }
                    return ProbeResult(
                        link = link,
                        playable = false,
                        httpCode = code,
                        ttfbMs = ttfb,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        supportsRanges = supportsRanges,
                        failureReason = reason,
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
                var hlsMaxWidth = 0
                var hlsMaxHeight = 0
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
                        if (hlsIsMaster) {
                            val maxRes = extractMaxHlsResolution(trimmed)
                            hlsMaxWidth = maxRes.first
                            hlsMaxHeight = maxRes.second
                        }
                    }
                }

                // Return the parsed HLS target to probe after `resp.use` closes this connection.
                if (hlsFirstUrl != null) {
                    val setCookies = resp.headers("Set-Cookie")
                        .mapNotNull { it.substringBefore(';').trim().takeIf { p -> p.contains('=') } }
                        .joinToString("; ")
                        .takeIf { it.isNotBlank() }
                    val cookieSuffix = setCookies?.let { "\nCOOKIE:$it" }.orEmpty()
                    return@use ProbeResult(
                        link = link,
                        playable = true,
                        httpCode = code,
                        ttfbMs = ttfb,
                        finalUrl = finalUrl,
                        contentType = contentType,
                        supportsRanges = supportsRanges,
                        failureReason = (if (hlsIsMaster) "HLS_MASTER:$hlsFirstUrl" else "HLS_SEG:$hlsFirstUrl") + cookieSuffix,
                        maxWidth = hlsMaxWidth,
                        maxHeight = hlsMaxHeight,
                    )
                }

                // For non-Pixeldrain direct/video GET probes, read up to 256 KB to verify real
                // sustained throughput and reject servers that answer 200 OK then stall or crawl.
                var measuredMbps: Double? = null
                val isPixeldrainLink = CS3IPlayer.isPixeldrainUrl(finalUrl)
                if (method == "GET" && withRange && !isM3u8 && !isPixeldrainLink &&
                    contentType?.contains("mpegurl", ignoreCase = true) != true
                ) {
                    val burst = measureBurstThroughput(resp.body, patient = patient)
                    if (burst.failureReason != null) {
                        return ProbeResult(
                            link = link,
                            playable = false,
                            httpCode = code,
                            ttfbMs = ttfb,
                            finalUrl = finalUrl,
                            contentType = contentType,
                            supportsRanges = supportsRanges,
                            isTimeout = burst.stalled,
                            failureReason = burst.failureReason,
                            throughputMbps = burst.mbps,
                        )
                    }
                    measuredMbps = burst.mbps
                }

                ProbeResult(
                    link = link,
                    playable = true,
                    httpCode = code,
                    ttfbMs = ttfb,
                    finalUrl = finalUrl,
                    contentType = contentType,
                    supportsRanges = supportsRanges,
                    throughputMbps = measuredMbps,
                )
            }.let { baseResult ->
                val marker = baseResult.failureReason
                if (!baseResult.playable || marker == null ||
                    (!marker.startsWith("HLS_MASTER:") && !marker.startsWith("HLS_SEG:"))
                ) {
                    return@let baseResult
                }
                val isMaster = marker.startsWith("HLS_MASTER:")
                val mainPart = marker.substringBefore("\nCOOKIE:")
                val forwardedCookie = if (marker.contains("\nCOOKIE:")) marker.substringAfter("\nCOOKIE:") else null
                val target = mainPart.substringAfter(':')
                val cleanBase = baseResult.copy(failureReason = null)
                probeHlsFirstSegment(
                    initialUrl = target,
                    isMaster = isMaster,
                    link = link,
                    baseResult = cleanBase,
                    forwardedCookie = forwardedCookie,
                    patient = patient,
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

    private data class BurstMeasurement(
        val mbps: Double?,
        val stalled: Boolean = false,
        val failureReason: String? = null,
    )

    private fun measureBurstThroughput(body: okhttp3.ResponseBody?, patient: Boolean = false): BurstMeasurement {
        if (body == null) return BurstMeasurement(mbps = null)
        val maxBurstMs = if (patient) PATIENT_BURST_MAX_MS else SPEED_BURST_MAX_MS
        val minMbps = if (patient) PATIENT_MIN_ACCEPTABLE_MBPS else MIN_ACCEPTABLE_MBPS
        val buffer = ByteArray(16_384)
        var totalBytes = 0L
        var reachedEof = false
        val startMs = SystemClock.elapsedRealtime()
        try {
            body.byteStream().use { stream ->
                while (totalBytes < SPEED_BURST_BYTES) {
                    val remaining = (SPEED_BURST_BYTES - totalBytes).coerceAtMost(buffer.size.toLong()).toInt()
                    val read = stream.read(buffer, 0, remaining)
                    if (read == -1) {
                        reachedEof = true
                        break
                    }
                    if (read > 0) {
                        totalBytes += read
                    }
                    if (SystemClock.elapsedRealtime() - startMs >= maxBurstMs) {
                        break
                    }
                }
            }
        } catch (_: InterruptedIOException) {
            // Timed out mid-burst; evaluate whatever bytes arrived below.
        } catch (_: Throwable) {
            if (totalBytes < SPEED_BURST_MIN_SAMPLE_BYTES) {
                return BurstMeasurement(mbps = null, stalled = true, failureReason = "Stalled after headers")
            }
        }

        val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
        if (totalBytes <= 0L) {
            return BurstMeasurement(mbps = 0.0, stalled = true, failureReason = "Empty stream body")
        }
        if (reachedEof && totalBytes < SPEED_BURST_MIN_SAMPLE_BYTES) {
            // Tiny valid file/segment completed cleanly.
            return BurstMeasurement(mbps = null)
        }
        val mbps = (totalBytes * 8.0) / (elapsedMs * 1000.0)
        if (totalBytes < SPEED_BURST_MIN_SAMPLE_BYTES && elapsedMs >= (if (patient) 1_400L else 900L)) {
            return BurstMeasurement(mbps = mbps, stalled = true, failureReason = "Stalled after headers")
        }
        if (elapsedMs >= 400L && mbps < minMbps) {
            return BurstMeasurement(
                mbps = mbps,
                stalled = true,
                failureReason = "Too slow (%.1f Mbps)".format(mbps),
            )
        }
        return BurstMeasurement(mbps = mbps)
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

    private val hlsResolutionRegex = Regex("""RESOLUTION\s*=\s*(\d+)\s*x\s*(\d+)""", RegexOption.IGNORE_CASE)

    /** Returns the highest (width, height) advertised by #EXT-X-STREAM-INF lines, or (0, 0). */
    private fun extractMaxHlsResolution(manifest: String): Pair<Int, Int> {
        var bestW = 0
        var bestH = 0
        var bestArea = 0L
        for (rawLine in manifest.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) continue
            val match = hlsResolutionRegex.find(line) ?: continue
            val w = match.groupValues[1].toIntOrNull() ?: continue
            val h = match.groupValues[2].toIntOrNull() ?: continue
            val area = w.toLong() * h.toLong()
            if (area > bestArea) {
                bestArea = area
                bestW = w
                bestH = h
            }
        }
        return bestW to bestH
    }

    private fun probeHlsFirstSegment(
        initialUrl: String,
        isMaster: Boolean,
        link: ExtractorLink,
        baseResult: ProbeResult,
        forwardedCookie: String? = null,
        patient: Boolean = false,
    ): ProbeResult {
        val client = if (patient) patientProbeClient else probeClient
        var segmentUrl: String? = if (isMaster) null else initialUrl
        var activeCookie: String? = forwardedCookie

        if (isMaster) {
            val variantResult = runCatching {
                val req = buildRequest(initialUrl, link, method = "GET", withRangeHeader = false, extraCookie = activeCookie)
                client.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val finalUrl = resp.request.url.toString()
                    val newCookies = resp.headers("Set-Cookie")
                        .mapNotNull { it.substringBefore(';').trim().takeIf { p -> p.contains('=') } }
                        .joinToString("; ")
                        .takeIf { it.isNotBlank() }
                    if (newCookies != null) {
                        activeCookie = if (activeCookie.isNullOrBlank()) newCookies else "$activeCookie; $newCookies"
                    }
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
            val segReq = buildRequest(targetSeg, link, method = "GET", withRangeHeader = true, extraCookie = activeCookie)
            client.newCall(segReq).execute().use { resp ->
                val segCode = resp.code
                if (segCode !in 200..299 && segCode != 206) {
                    val reason = if (segCode == 401) {
                        val scheme = resp.header("WWW-Authenticate")
                            ?.substringBefore(' ')
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        if (scheme != null) "HLS segment HTTP 401 ($scheme)" else "HLS segment HTTP 401"
                    } else {
                        "HLS segment HTTP $segCode"
                    }
                    baseResult.copy(
                        playable = false,
                        httpCode = segCode,
                        failureReason = reason,
                    )
                } else {
                    val burst = measureBurstThroughput(resp.body, patient = patient)
                    if (burst.failureReason != null) {
                        baseResult.copy(
                            playable = false,
                            httpCode = segCode,
                            isTimeout = burst.stalled,
                            failureReason = "HLS ${burst.failureReason}",
                            throughputMbps = burst.mbps,
                        )
                    } else {
                        baseResult.copy(throughputMbps = burst.mbps)
                    }
                }
            }
        }.getOrDefault(baseResult)
    }
}
