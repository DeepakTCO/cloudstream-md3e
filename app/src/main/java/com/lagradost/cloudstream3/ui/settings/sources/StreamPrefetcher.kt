package com.lagradost.cloudstream3.ui.settings.sources

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.ui.player.VideoLink
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Option A: Parallel hedged background pre-fetcher ("Happy Eyeballs" for playback).
 *
 * While ExoPlayer loads Stream #1, this walks all eligible unique backup mirrors in sets of 2:
 * - Strictly honors quality rules:
 *   - Auto modes (`INSTANT` / `BALANCED`): backups are **1080p+** only (never 720p/480p if 1080p+ exists).
 *   - `BEST_QUALITY`: backups are **2160p (4K)** first (opening to `1080p+` when no 4K backups exist or on fallback).
 * - Processes **2 backups at a time** (for both `1080p+` and `4K`), with **no 6-backup cap**.
 * - **Stops immediately** once **1 backup is warmed**, once Stream #1 renders its first frame, or
 *   once all unique eligible mirrors have been tried once.
 * - Skips Pixeldrain (saves daily quota), blocked sources, expired URLs/JWTs, and stalled CDN families.
 * - Writes opening bytes into ExoPlayer's shared [SimpleCache] (when range-safe) or warms OkHttp's
 *   connection pool + HLS manifest/first segment.
 */
@UnstableApi
object StreamPrefetcher {
    private const val TAG = "StreamPrefetcher"
    private const val STAGGER_DELAY_MS = 100L
    private const val BATCH_SIZE = 2
    private const val PREFETCH_BYTES_1080P = 393_216L // 384 KB per backup
    private const val PREFETCH_BYTES_4K = 196_608L    // 192 KB per backup (protects 4K bandwidth)
    private const val CONNECT_TIMEOUT_MS = 1_500L
    private const val READ_TIMEOUT_MS = 2_000L
    private const val CALL_TIMEOUT_MS = 2_800L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = CopyOnWriteArrayList<Job>()
    private val activeSessionToken = AtomicLong(0L)
    private val warmedLinks = CopyOnWriteArrayList<VideoLink>()
    private val hedgedSwapFired = AtomicBoolean(false)

    private val prefetchClient: OkHttpClient by lazy {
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

    /**
     * Selects all unique eligible backup candidates (preferring distinct CDN hosts and host
     * families first, then filling remaining positions with other unique mirrors) with no hard cap:
     * - `BEST_QUALITY`: **2160p (4K)** first (opens to `1080p+` only if no 4K backups exist or [allow1080pFallback] is true).
     * - `INSTANT` / `BALANCED`: **1080p+** only.
     */
    fun selectBackupCandidates(
        context: Context?,
        apiName: String?,
        activeLink: VideoLink,
        candidates: Collection<VideoLink>,
        erroredLinks: Set<VideoLink>,
        stalledCdns: Set<String>,
        mode: SmartSourceMode,
        audioMode: AudioLanguageMode,
        contentBucket: ContentBucket,
        allow1080pFallback: Boolean = false,
        strict4k: Boolean = (mode == SmartSourceMode.BEST_QUALITY && SourceSelectionStore.getBestQualityBehavior(context) == BestQualityBehavior.STRICT_4K),
    ): List<VideoLink> {
        if (mode == SmartSourceMode.MANUAL) return emptyList()
        val activeUrl = activeLink.first?.url?.trim().orEmpty()
        val activeCdn = SourceHealthStore.normalizeCdnGroup(activeUrl)
        val activeFamily = SourceHealthStore.stallFamilyKey(activeLink.first)
        val activeCanonical = activeLink.first?.let { StreamProber.canonicalDedupeKey(it) }

        val eligible = candidates.filter { item ->
            if (item == activeLink || item in erroredLinks) return@filter false
            val link = item.first ?: return@filter false
            if (!StreamProber.isProbableHttpLink(link)) return@filter false
            if (CS3IPlayer.isPixeldrainUrl(link.url)) return@filter false // Never waste quota on speculative backups
            if (SourceSelectionStore.isLinkBlocked(context, apiName, link)) return@filter false
            if (StreamProber.isAuthOrUrlExpired(link.url, link.headers)) return@filter false
            if (activeCanonical != null && StreamProber.canonicalDedupeKey(link) == activeCanonical) return@filter false
            if (audioMode != AudioLanguageMode.ANY && SourceLanguage.isExplicitNonEnglish(link)) return@filter false
            val cdn = SourceHealthStore.normalizeCdnGroup(link.url)
            val family = SourceHealthStore.stallFamilyKey(link)
            if (cdn == activeCdn || cdn in stalledCdns || (family != null && family in stalledCdns)) return@filter false
            true
        }
        if (eligible.isEmpty()) return emptyList()

        // In Strict 4K, only ever prefetch 4K (2160p) backups. Otherwise allow 1080p+ safety-net backups
        // if no 4K backups exist or the fast startup budget has elapsed.
        val qualityMatched = if (strict4k) {
            eligible.filter { (it.first?.quality ?: 0) >= Qualities.P2160.value }
        } else if (mode == SmartSourceMode.BEST_QUALITY && !allow1080pFallback) {
            val only4k = eligible.filter { (it.first?.quality ?: 0) >= Qualities.P2160.value }
            only4k.ifEmpty {
                eligible.filter {
                    val q = it.first?.quality ?: 0
                    q >= Qualities.P1080.value || q <= 0
                }
            }
        } else {
            eligible.filter {
                val q = it.first?.quality ?: 0
                q >= Qualities.P1080.value || q <= 0
            }
        }
        val allowed = qualityMatched.filterNot {
            SourceSelectionStore.isBelowStrict1080p(context, it.first?.quality)
        }
        if (allowed.isEmpty()) return emptyList()

        val ranked = allowed.sortedByDescending { item ->
            val link = item.first!!
            val qRank = SourceSelectionStore.getQualityRank(link.quality)
            val mRank = SourceSelectionStore.getSourceRank(context, apiName, link)
            var score = SourceHealthStore.computeCompositeScore(
                context = context,
                apiName = apiName,
                link = link,
                qualityRank = qRank,
                manualRank = mRank,
                contentBucket = contentBucket,
                audioMode = audioMode,
            )
            // Prefer different host family from the active stream (avoid Hub-Cloud -> V-Cloud).
            val family = SourceHealthStore.stallFamilyKey(link)
            if (activeFamily != null && family == activeFamily) {
                score -= 25.0
            }
            // Prefer fast 1080p backups for quickest possible swap in Auto/fallback.
            if (!strict4k &&
                (mode != SmartSourceMode.BEST_QUALITY || allow1080pFallback) &&
                link.quality in Qualities.P1080.value until Qualities.P2160.value
            ) {
                score += 12.0
            }
            score
        }

        val chosen = mutableListOf<VideoLink>()
        val usedCdns = mutableSetOf(activeCdn)
        val usedCanonical = mutableSetOf<String>()
        if (activeCanonical != null) usedCanonical.add(activeCanonical)

        // Pass 1: pick distinct CDN hosts first (different family from active first).
        for (item in ranked) {
            val link = item.first ?: continue
            val cdn = SourceHealthStore.normalizeCdnGroup(link.url)
            val canon = StreamProber.canonicalDedupeKey(link)
            if (cdn in usedCdns || canon in usedCanonical) continue
            usedCdns.add(cdn)
            usedCanonical.add(canon)
            chosen.add(item)
        }
        // Pass 2: append remaining unique mirrors with no hard cap so sets of 2 keep walking.
        for (item in ranked) {
            val link = item.first ?: continue
            val canon = StreamProber.canonicalDedupeKey(link)
            if (item !in chosen && usedCanonical.add(canon)) {
                chosen.add(item)
            }
        }
        return chosen
    }

    /**
     * Walks [backups] in sequential pairs of 2 (for both `1080p+` and `4K` `BEST_QUALITY`).
     * Stops immediately as soon as **1 backup finishes warming** (cancelling its in-flight sibling
     * to save bandwidth and battery), or when all unique backups have been tried once.
     */
    fun startPrefetch(
        context: Context?,
        apiName: String?,
        activeLink: VideoLink,
        backups: List<VideoLink>,
        sharedCache: SimpleCache?,
        mode: SmartSourceMode,
        onBackupWarmed: (VideoLink) -> Unit,
    ) {
        cancelAll()
        if (backups.isEmpty()) return
        val sessionId = activeSessionToken.incrementAndGet()
        hedgedSwapFired.set(false)
        warmedLinks.clear()
        val byteBudget = if (mode == SmartSourceMode.BEST_QUALITY) PREFETCH_BYTES_4K else PREFETCH_BYTES_1080P

        val coordinatorJob = scope.launch {
            delay(STAGGER_DELAY_MS)
            if (activeSessionToken.get() != sessionId) return@launch

            val pairs = backups.chunked(BATCH_SIZE)
            for ((pairIdx, pair) in pairs.withIndex()) {
                if (activeSessionToken.get() != sessionId || warmedLinks.isNotEmpty()) break
                val foundInPair = AtomicBoolean(false)
                coroutineScope {
                    val pairJobs = CopyOnWriteArrayList<Job>()
                    val jobs = pair.map { backup ->
                        async {
                            if (activeSessionToken.get() != sessionId || foundInPair.get()) return@async
                            val ext = backup.first ?: return@async
                            val ok = runCatching {
                                warmLink(context, ext, sharedCache, byteBudget)
                            }.getOrElse { t ->
                                if (t is CancellationException) throw t
                                Log.d(TAG, "Prefetch skipped for ${ext.url}: ${t.message}")
                                false
                            }
                            if (ok && activeSessionToken.get() == sessionId && foundInPair.compareAndSet(false, true)) {
                                warmedLinks.addIfAbsent(backup)
                                Log.i(
                                    TAG,
                                    "Backup warmed in pair ${pairIdx + 1}/${pairs.size} (${ext.quality}p): ${ext.source}"
                                )
                                onBackupWarmed(backup)
                                // Cancel only the sibling in this pair once 1 backup is ready.
                                val selfJob = coroutineContext[Job]
                                pairJobs.forEach { if (it !== selfJob) it.cancel() }
                            }
                        }.also { job ->
                            pairJobs.add(job)
                            activeJobs.add(job)
                        }
                    }
                    runCatching { jobs.awaitAll() }
                    activeJobs.removeAll(jobs.toSet())
                }
                if (foundInPair.get() || warmedLinks.isNotEmpty()) break
            }
        }
        activeJobs.add(coordinatorJob)
    }

    /** Pops the first already-warmed backup (if any) excluding [exclude] and blocked/stalled links/families. */
    fun popWarmedBackup(
        context: Context?,
        apiName: String?,
        exclude: VideoLink?,
        erroredLinks: Set<VideoLink>,
        stalledCdns: Set<String>,
    ): VideoLink? {
        val strict4k = SourceSelectionStore.isStrict4kEnabled(context)
        for (cand in warmedLinks) {
            val link = cand.first
            if (cand == exclude || cand in erroredLinks || link == null) continue
            if (strict4k && link.quality < Qualities.P2160.value) continue
            if (SourceSelectionStore.isBelowStrict1080p(context, link.quality)) continue
            if (SourceSelectionStore.isLinkBlocked(context, apiName, link)) continue
            val cdn = SourceHealthStore.normalizeCdnGroup(link.url)
            val family = SourceHealthStore.stallFamilyKey(link)
            if (cdn in stalledCdns || (family != null && family in stalledCdns)) continue
            warmedLinks.remove(cand)
            return cand
        }
        return null
    }

    /** Cancels all active background prefetches immediately (e.g. once first frame renders). */
    fun cancelAll() {
        activeSessionToken.incrementAndGet()
        for (job in activeJobs) {
            job.cancel()
        }
        activeJobs.clear()
        warmedLinks.clear()
    }

    fun markHedgedSwapAllowed(): Boolean = hedgedSwapFired.compareAndSet(false, true)

    private fun warmLink(
        context: Context?,
        link: ExtractorLink,
        sharedCache: SimpleCache?,
        maxBytes: Long,
    ): Boolean {
        val url = CS3IPlayer.normalizePlaybackUrl(link.url.trim())
        val isM3u8 = link.type == ExtractorLinkType.M3U8 || url.contains(".m3u8", ignoreCase = true)
        return if (isM3u8) {
            warmHls(url, link, maxBytes)
        } else {
            warmDirect(context, url, link, sharedCache, maxBytes)
        }
    }

    private fun buildHeaders(targetUrl: String, link: ExtractorLink): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val seen = HashSet<String>()
        for ((k, v) in link.headers) {
            val lower = k.trim().lowercase()
            if (lower in setOf("host", "range", "content-length", "connection", "accept-encoding") || v.isBlank()) {
                continue
            }
            if (seen.add(lower)) out[k.trim()] = v
        }
        if ("authorization" !in seen) {
            runCatching {
                val userInfo = URI(targetUrl).rawUserInfo
                if (!userInfo.isNullOrEmpty() && userInfo.contains(':')) {
                    val decoded = URLDecoder.decode(userInfo, Charsets.UTF_8.name())
                    val encoded = Base64.encodeToString(decoded.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    out["Authorization"] = "Basic $encoded"
                    seen.add("authorization")
                }
            }
        }
        if ("cookie" !in seen) {
            runCatching { CookieManager.getInstance().getCookie(targetUrl) }
                ?.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    out["Cookie"] = it
                    seen.add("cookie")
                }
        }
        if ("referer" !in seen && link.referer.isNotBlank()) {
            out["Referer"] = link.referer
            seen.add("referer")
        }
        if ("user-agent" !in seen) {
            out["User-Agent"] = USER_AGENT
        }
        out["Accept-Encoding"] = "identity"
        return out
    }

    private fun warmDirect(
        context: Context?,
        targetUrl: String,
        link: ExtractorLink,
        sharedCache: SimpleCache?,
        maxBytes: Long,
    ): Boolean {
        val headers = buildHeaders(targetUrl, link)
        val allowCacheWrite = sharedCache != null &&
            context != null &&
            SourceHealthStore.knownSupportsRanges(context, targetUrl) != false &&
            !CS3IPlayer.isUrlCacheBypassed(targetUrl)

        if (allowCacheWrite && sharedCache != null) {
            val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value ?: USER_AGENT
            val upstream = OkHttpDataSource.Factory(prefetchClient)
                .setUserAgent(userAgent)
                .setDefaultRequestProperties(headers)
            val cacheDs = CacheDataSource.Factory()
                .setCache(sharedCache)
                .setUpstreamDataSourceFactory(upstream)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
            val spec = DataSpec.Builder()
                .setUri(targetUrl)
                .setPosition(0L)
                .setLength(maxBytes)
                .build()
            val writer = CacheWriter(cacheDs, spec, ByteArray(16_384), null)
            return runCatching {
                writer.cache()
                true
            }.getOrDefault(false)
        }

        // Fallback: warm DNS/TLS + opening bytes via OkHttp connection pool.
        val reqBuilder = Request.Builder().url(targetUrl).get()
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        reqBuilder.header("Range", "bytes=0-${maxBytes - 1}")
        val startMs = SystemClock.elapsedRealtime()
        prefetchClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code !in 200..299 && resp.code != 206) return false
            val stream = resp.body?.byteStream() ?: return false
            val buf = ByteArray(16_384)
            var total = 0L
            while (total < maxBytes && SystemClock.elapsedRealtime() - startMs < 2_400L) {
                val read = stream.read(buf, 0, minOf(buf.size.toLong(), maxBytes - total).toInt())
                if (read <= 0) break
                total += read
            }
            return total >= 32_768L
        }
    }

    private fun warmHls(targetUrl: String, link: ExtractorLink, maxBytes: Long): Boolean {
        val headers = buildHeaders(targetUrl, link)
        val reqBuilder = Request.Builder().url(targetUrl).get()
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val manifestPair = prefetchClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code !in 200..299 && resp.code != 206) return false
            val text = resp.body?.string().orEmpty()
            if (!text.trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("#EXTM3U")) return false
            resp.request.url.toString() to text
        }
        var (baseUrl, manifest) = manifestPair
        var nextUrl = firstHlsLineUrl(manifest, baseUrl) ?: return true

        // Follow one master -> variant hop so we warm an actual media segment.
        if (manifest.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
            val varReq = Request.Builder().url(nextUrl).get()
            headers.forEach { (k, v) -> varReq.header(k, v) }
            val varPair = prefetchClient.newCall(varReq.build()).execute().use { resp ->
                if (resp.code !in 200..299 && resp.code != 206) return false
                val text = resp.body?.string().orEmpty()
                resp.request.url.toString() to text
            }
            nextUrl = firstHlsLineUrl(varPair.second, varPair.first) ?: return true
        }

        val segReq = Request.Builder().url(nextUrl).get()
        headers.forEach { (k, v) -> segReq.header(k, v) }
        segReq.header("Range", "bytes=0-${minOf(maxBytes, 262_144L) - 1}")
        return prefetchClient.newCall(segReq.build()).execute().use { resp ->
            if (resp.code !in 200..299 && resp.code != 206) return@use false
            val stream = resp.body?.byteStream() ?: return@use false
            val buf = ByteArray(16_384)
            var total = 0L
            val cap = minOf(maxBytes, 262_144L)
            while (total < cap) {
                val read = stream.read(buf, 0, minOf(buf.size.toLong(), cap - total).toInt())
                if (read <= 0) break
                total += read
            }
            total >= 16_384L
        }
    }

    private fun firstHlsLineUrl(manifest: String, baseUrl: String): String? {
        val base = baseUrl.toHttpUrlOrNull() ?: return null
        val isMaster = manifest.contains("#EXT-X-STREAM-INF", ignoreCase = true)
        var afterStreamInf = false
        for (raw in manifest.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (isMaster && line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    afterStreamInf = true
                }
                continue
            }
            if (isMaster && !afterStreamInf) continue
            val resolved = base.resolve(line)?.toString()
            if (resolved != null && (resolved.startsWith("http://") || resolved.startsWith("https://"))) {
                return resolved
            }
        }
        return null
    }
}
