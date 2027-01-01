package com.lagradost.cloudstream3.ui.player

import com.lagradost.cloudstream3.utils.videoskip.VideoSkipStamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin subtitle timing & alignment engine (0 MB native deps).
 *
 * - Tier 2: Fast cue-to-cue anchor cross-correlation (<10ms) with split-window drift detection.
 * - Tier 3 (Approach A): Cross-correlates ExoPlayer voice-band speech-activity bins with
 *   English subtitle cue intervals across ±15s in 50ms steps, skipping OP/ED stamp windows.
 *
 * Sign convention matches CustomDecoder & LibassSubtitleSupport:
 *   offsetMs = subtitleTimeMs - audioTimeMs
 *   (+2000ms means subtitles appeared 2s late and will be shifted 2s earlier.)
 */
object SubtitleSyncEngine {
    const val BIN_MS = 50L
    const val MAX_OFFSET_MS = 15_000L
    const val DEADZONE_MS = 150L
    const val DRIFT_THRESHOLD_MS = 600L

    private const val MAX_SUB_BYTES = 2 * 1024 * 1024 // 2 MiB safety limit
    private const val MAX_LAG_BINS = (MAX_OFFSET_MS / BIN_MS).toInt() // 300 steps
    private const val NEIGHBORHOOD_BINS = (600L / BIN_MS).toInt() // ignore peaks within ±600ms

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    data class CueInterval(
        val startMs: Long,
        val endMs: Long,
        val text: String = "",
    )

    data class SyncResult(
        val offsetMs: Long,
        val normalizedScore: Float,
        val marginRatio: Float,
        val hasDrift: Boolean,
        val confident: Boolean,
    )

    private val SRT_VTT_TIME_REGEX = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val VTT_SHORT_TIME_REGEX = Regex(
        """(\d{2}):(\d{2})\.(\d{1,3})\s*-->\s*(\d{2}):(\d{2})\.(\d{1,3})"""
    )
    private val ASS_TIME_REGEX = Regex(
        """^Dialogue:\s*\d+,(\d+):(\d{2}):(\d{2})\.(\d{2}),(\d+):(\d{2}):(\d{2})\.(\d{2}),[^,]*,[^,]*,\d*,\d*,\d*,[^,]*,(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val TAG_STRIP_REGEX = Regex("""\{[^}]*\}|<[^>]*>""")

    private val TTML_CUE_REGEX = Regex(
        """<p\b[^>]*\bbegin=["'](\d{1,2}):(\d{2}):(\d{2})(?:[.,](\d{1,3}))?["'][^>]*\bend=["'](\d{1,2}):(\d{2}):(\d{2})(?:[.,](\d{1,3}))?["'][^>]*>(.*?)</p>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun isBitmapSubtitleMime(mimeType: String?): Boolean {
        val m = mimeType?.lowercase().orEmpty()
        return m.contains("pgs") || m.contains("dvb") || m.contains("vobsub")
    }

    /** True when parsed subtitle has at least 3 non-blank dialogue cues (rejects empty/404/stub files). */
    fun isUsableDialogueTrack(cues: List<CueInterval>, minCues: Int = 3): Boolean {
        var count = 0
        for (cue in cues) {
            if (cue.text.isNotBlank()) {
                if (++count >= minCues) return true
            }
        }
        return false
    }

    suspend fun fetchAndParseSubtitles(sub: SubtitleData): List<CueInterval> =
        withContext(Dispatchers.IO) {
            val url = sub.getFixedUrl()
            if (url.isBlank() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
                return@withContext emptyList()
            }
            runCatching {
                val reqBuilder = Request.Builder().url(url)
                sub.headers.forEach { (k, v) ->
                    if (k.isNotBlank() && v.isNotBlank()) reqBuilder.header(k, v)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) return@use emptyList()
                    val body = resp.body ?: return@use emptyList()
                    val bytes = body.byteStream().use { stream ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (total < MAX_SUB_BYTES) {
                            val read = stream.read(buf, 0, min(buf.size, MAX_SUB_BYTES - total))
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            total += read
                        }
                        out.toByteArray()
                    }
                    val text = bytes.toString(Charsets.UTF_8)
                    parseCueIntervals(text)
                }
            }.getOrDefault(emptyList())
        }

    fun fromPlayerCues(cues: List<SubtitleCue>): List<CueInterval> =
        cues.mapNotNull { cue ->
            if (cue.endTimeMs <= cue.startTimeMs) return@mapNotNull null
            CueInterval(
                startMs = cue.startTimeMs,
                endMs = cue.endTimeMs,
                text = cue.text.joinToString(" "),
            )
        }.sortedBy { it.startMs }

    fun sampleTextForLanguageCheck(cues: List<CueInterval>, maxCues: Int = 25): String {
        val sb = StringBuilder()
        var count = 0
        for (cue in cues) {
            if (cue.text.isBlank()) continue
            sb.append(cue.text).append(' ')
            if (++count >= maxCues) break
        }
        return sb.toString()
    }

    fun parseCueIntervals(rawText: String): List<CueInterval> {
        if (rawText.isBlank()) return emptyList()
        val lines = rawText.lineSequence().iterator()
        val result = ArrayList<CueInterval>(512)
        val isAss = rawText.contains("[Events]", ignoreCase = true) ||
            rawText.contains("Dialogue:", ignoreCase = true)
        val isTtml = !isAss && rawText.contains("<tt", ignoreCase = true) &&
            rawText.contains("begin=", ignoreCase = true)

        if (isTtml) {
            TTML_CUE_REGEX.findAll(rawText).forEach { m ->
                val startMs = toMs(
                    m.groupValues[1].toLong(),
                    m.groupValues[2].toLong(),
                    m.groupValues[3].toLong(),
                    padMs(m.groupValues[4].ifEmpty { "0" }),
                )
                val endMs = toMs(
                    m.groupValues[5].toLong(),
                    m.groupValues[6].toLong(),
                    m.groupValues[7].toLong(),
                    padMs(m.groupValues[8].ifEmpty { "0" }),
                )
                if (endMs <= startMs || endMs - startMs > 20_000L) return@forEach
                val cleaned = m.groupValues[9].replace(TAG_STRIP_REGEX, " ").replace(Regex("""\s+"""), " ").trim()
                result.add(CueInterval(startMs, endMs, cleaned))
            }
            result.sortBy { it.startMs }
            return result
        }

        if (isAss) {
            while (lines.hasNext()) {
                val line = lines.next().trim()
                if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
                val m = ASS_TIME_REGEX.find(line) ?: continue
                val startMs = toMs(
                    m.groupValues[1].toLong(),
                    m.groupValues[2].toLong(),
                    m.groupValues[3].toLong(),
                    m.groupValues[4].toLong() * 10L,
                )
                val endMs = toMs(
                    m.groupValues[5].toLong(),
                    m.groupValues[6].toLong(),
                    m.groupValues[7].toLong(),
                    m.groupValues[8].toLong() * 10L,
                )
                if (endMs <= startMs || endMs - startMs > 20_000L) continue
                val cleaned = m.groupValues[9].replace("\\N", " ").replace(TAG_STRIP_REGEX, "").trim()
                result.add(CueInterval(startMs, endMs, cleaned))
            }
        } else {
            while (lines.hasNext()) {
                val line = lines.next().trim()
                if (!line.contains("-->")) continue
                val full = SRT_VTT_TIME_REGEX.find(line)
                val pair = if (full != null) {
                    val s = toMs(
                        full.groupValues[1].toLong(),
                        full.groupValues[2].toLong(),
                        full.groupValues[3].toLong(),
                        padMs(full.groupValues[4]),
                    )
                    val e = toMs(
                        full.groupValues[5].toLong(),
                        full.groupValues[6].toLong(),
                        full.groupValues[7].toLong(),
                        padMs(full.groupValues[8]),
                    )
                    s to e
                } else {
                    val short = VTT_SHORT_TIME_REGEX.find(line) ?: continue
                    val s = toMs(
                        0L,
                        short.groupValues[1].toLong(),
                        short.groupValues[2].toLong(),
                        padMs(short.groupValues[3]),
                    )
                    val e = toMs(
                        0L,
                        short.groupValues[4].toLong(),
                        short.groupValues[5].toLong(),
                        padMs(short.groupValues[6]),
                    )
                    s to e
                }
                if (pair.second <= pair.first || pair.second - pair.first > 20_000L) continue
                val textBuilder = StringBuilder()
                while (lines.hasNext()) {
                    val textLine = lines.next().trim()
                    if (textLine.isEmpty()) break
                    if (textBuilder.isNotEmpty()) textBuilder.append(' ')
                    textBuilder.append(textLine.replace(TAG_STRIP_REGEX, ""))
                }
                result.add(CueInterval(pair.first, pair.second, textBuilder.toString().trim()))
            }
        }
        result.sortBy { it.startMs }
        return result
    }

    private fun padMs(raw: String): Long = when (raw.length) {
        1 -> raw.toLong() * 100L
        2 -> raw.toLong() * 10L
        else -> raw.take(3).toLong()
    }

    private fun toMs(h: Long, m: Long, s: Long, ms: Long): Long =
        (((h * 60L) + m) * 60L + s) * 1000L + ms

    // ── Tier 2: Fast Reference-Cue Anchor Cross-Correlation ──────────────────

    fun correlateCueTimelines(
        anchorCues: List<CueInterval>,
        candidateCues: List<CueInterval>,
    ): SyncResult {
        if (anchorCues.size < 12 || candidateCues.size < 12) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }
        val windowStart = max(0L, min(anchorCues.first().startMs, candidateCues.first().startMs))
        val anchorEnd = anchorCues.last().endMs
        val candEnd = candidateCues.last().endMs
        val maxEnd = min(min(anchorEnd, candEnd), windowStart + 25L * 60L * 1000L) // cap 25 min for speed
        val totalBins = ((maxEnd - windowStart) / BIN_MS).toInt().coerceAtMost(30_000)
        if (totalBins < 400) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }

        val anchorVec = rasterizeCues(anchorCues, windowStart, totalBins)
        val candVec = rasterizeCues(candidateCues, windowStart, totalBins)

        val full = correlateVectors(anchorVec, candVec, MAX_LAG_BINS)

        // Split-window drift check (early 35% vs late 35%) to detect 23.976 vs 24/25fps or wrong cuts
        val earlyLen = (totalBins * 35) / 100
        var hasDrift = false
        if (earlyLen >= 300 && totalBins > earlyLen * 2) {
            val lateStart = totalBins - earlyLen
            val early = correlateVectors(
                anchorVec.copyOfRange(0, earlyLen),
                candVec.copyOfRange(0, earlyLen),
                MAX_LAG_BINS,
            )
            val late = correlateVectors(
                anchorVec.copyOfRange(lateStart, totalBins),
                candVec.copyOfRange(lateStart, totalBins),
                MAX_LAG_BINS,
            )
            if (early.normalizedScore >= 0.30f && late.normalizedScore >= 0.30f) {
                val shiftDiff = abs(early.offsetMs - late.offsetMs)
                if (shiftDiff >= 1_200L) {
                    hasDrift = true
                }
            }
        }

        val snappedOffset = if (abs(full.offsetMs) <= DEADZONE_MS) 0L else full.offsetMs
        val confident = !hasDrift && full.normalizedScore >= 0.30f && full.marginRatio >= 1.15f
        return full.copy(
            offsetMs = snappedOffset,
            hasDrift = hasDrift,
            confident = confident,
        )
    }

    // ── Tier 3 (Approach A): Audio Voice-Band Activity Correlation ───────────

    fun correlateAudioWithCues(
        rawAudioBins: FloatArray,
        windowStartMs: Long,
        candidateCues: List<CueInterval>,
        skipStamps: List<VideoSkipStamp> = emptyList(),
        maxOffsetMs: Long = MAX_OFFSET_MS,
    ): SyncResult {
        val len = rawAudioBins.size
        if (len < 240 || candidateCues.size < 4) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }
        // Adaptive noise-floor thresholding: highlight bins noticeably above local median
        val audioVec = normalizeAudioActivity(rawAudioBins, windowStartMs, skipStamps)
        val activeCount = audioVec.count { it > 0.25f }
        val activeRatio = activeCount.toFloat() / len.toFloat()
        if (activeRatio < 0.08f) {
            // Mostly silent or music-masked — don't risk shifting a good subtitle
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }

        val maxLag = (maxOffsetMs / BIN_MS).toInt().coerceIn(20, MAX_LAG_BINS)
        val paddedStartMs = windowStartMs - maxLag * BIN_MS
        val candTotalBins = len + 2 * maxLag
        val candVec = rasterizeCues(candidateCues, paddedStartMs, candTotalBins)

        // Check that candidate subtitle actually has dialogue near this window
        val candActive = candVec.count { it > 0.5f }
        if (candActive < 15) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }

        // Cross-correlate: lag l means candVec[i + maxLag + l] aligns with audioVec[i]
        // Positive l => cue occurs AFTER audio => offsetMs = +l * BIN_MS shifts cue earlier!
        var audioNormSq = 0.0
        for (i in 0 until len) {
            val v = audioVec[i].toDouble()
            audioNormSq += v * v
        }
        val audioNorm = sqrt(audioNormSq)
        if (audioNorm < 1e-4) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }

        val scores = FloatArray(2 * maxLag + 1)
        var bestIdx = maxLag
        var bestScore = -1f
        for (l in -maxLag..maxLag) {
            val candBase = maxLag + l
            var dot = 0.0
            var candNormSq = 0.0
            for (i in 0 until len) {
                val c = candVec[candBase + i].toDouble()
                if (c > 0.0) {
                    dot += audioVec[i].toDouble() * c
                    candNormSq += c * c
                }
            }
            val score = if (candNormSq > 1e-4) {
                (dot / (audioNorm * sqrt(candNormSq))).toFloat()
            } else 0f
            val idx = l + maxLag
            scores[idx] = score
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }

        var runnerUp = 0.0001f
        for (idx in scores.indices) {
            if (abs(idx - bestIdx) <= NEIGHBORHOOD_BINS) continue
            if (scores[idx] > runnerUp) runnerUp = scores[idx]
        }

        val marginRatio = bestScore / runnerUp
        val rawOffsetMs = (bestIdx - maxLag).toLong() * BIN_MS
        val snappedOffset = if (abs(rawOffsetMs) <= DEADZONE_MS) 0L else rawOffsetMs
        val confident = bestScore >= 0.24f && marginRatio >= 1.18f

        return SyncResult(
            offsetMs = snappedOffset,
            normalizedScore = bestScore,
            marginRatio = marginRatio,
            hasDrift = false,
            confident = confident,
        )
    }

    private fun rasterizeCues(
        cues: List<CueInterval>,
        windowStartMs: Long,
        totalBins: Int,
    ): FloatArray {
        val vec = FloatArray(totalBins)
        val windowEndMs = windowStartMs + totalBins * BIN_MS
        for (cue in cues) {
            if (cue.endMs <= windowStartMs) continue
            if (cue.startMs >= windowEndMs) break
            val startIdx = ((cue.startMs - windowStartMs) / BIN_MS).toInt().coerceIn(0, totalBins - 1)
            val endIdx = ((cue.endMs - windowStartMs) / BIN_MS).toInt().coerceIn(startIdx, totalBins - 1)
            for (i in startIdx..endIdx) {
                vec[i] = 1f
            }
        }
        return vec
    }

    private fun normalizeAudioActivity(
        raw: FloatArray,
        windowStartMs: Long,
        skipStamps: List<VideoSkipStamp>,
    ): FloatArray {
        val len = raw.size
        val sorted = raw.copyOf()
        sorted.sort()
        val floor = sorted[(len * 25) / 100] // 25th percentile noise floor
        val high = sorted[(len * 90) / 100] // 90th percentile speech peak
        val span = (high - floor).coerceAtLeast(1e-4f)

        val out = FloatArray(len)
        for (i in 0 until len) {
            val tMs = windowStartMs + i * BIN_MS
            val inSkipStamp = skipStamps.any { stamp ->
                val s = stamp.timestamp.startMs
                val e = stamp.timestamp.endMs
                e > s && tMs in s..e
            }
            if (inSkipStamp) {
                out[i] = 0f
                continue
            }
            val norm = ((raw[i] - floor) / span).coerceIn(0f, 1.5f)
            // Soft threshold to suppress quiet BGM while retaining clear speech bursts
            out[i] = if (norm >= 0.25f) norm.coerceAtMost(1f) else 0f
        }
        return out
    }

    private fun correlateVectors(
        anchor: FloatArray,
        cand: FloatArray,
        maxLag: Int,
    ): SyncResult {
        val len = min(anchor.size, cand.size)
        if (len <= 2 * maxLag + 20) {
            return SyncResult(0L, 0f, 1f, hasDrift = false, confident = false)
        }
        val scores = FloatArray(2 * maxLag + 1)
        var bestIdx = maxLag
        var bestScore = -1f

        for (l in -maxLag..maxLag) {
            val start = max(0, -l)
            val end = min(len, len - l)
            var dot = 0.0
            var aSq = 0.0
            var cSq = 0.0
            for (i in start until end) {
                val a = anchor[i].toDouble()
                val c = cand[i + l].toDouble()
                if (a > 0.0 && c > 0.0) dot += a * c
                if (a > 0.0) aSq += a * a
                if (c > 0.0) cSq += c * c
            }
            val denom = sqrt(aSq) * sqrt(cSq)
            val score = if (denom > 1e-4) (dot / denom).toFloat() else 0f
            val idx = l + maxLag
            scores[idx] = score
            if (score > bestScore) {
                bestScore = score
                bestIdx = idx
            }
        }

        var runnerUp = 0.0001f
        for (idx in scores.indices) {
            if (abs(idx - bestIdx) <= NEIGHBORHOOD_BINS) continue
            if (scores[idx] > runnerUp) runnerUp = scores[idx]
        }
        val rawOffsetMs = (bestIdx - maxLag).toLong() * BIN_MS
        return SyncResult(
            offsetMs = rawOffsetMs,
            normalizedScore = bestScore,
            marginRatio = bestScore / runnerUp,
            hasDrift = false,
            confident = false,
        )
    }
}
