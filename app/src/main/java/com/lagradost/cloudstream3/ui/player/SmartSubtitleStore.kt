package com.lagradost.cloudstream3.ui.player

import android.content.Context
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mapper
import com.lagradost.cloudstream3.mvvm.logError
import java.io.File
import java.util.concurrent.Executors

/**
 * Persistent preferences, show winner memory, per-episode offset memory, and
 * Tier 1 English-only smart subtitle ranker (language-agnostic for audio,
 * including anime / Japanese / Chinese / non-English videos).
 */
object SmartSubtitleStore {
    const val SMART_AUTO_SUB_KEY = "smart_english_auto_sub"
    const val AUTO_SYNC_SUB_KEY = "auto_sync_subtitle_timing"

    private const val DIR_NAME = "smart_subtitles"
    private const val FILE_NAME = "state.json"
    private const val MAX_OFFSETS = 300
    private const val MAX_SHOW_WINNERS = 200
    private const val OFFSET_TTL_MS = 30L * 24L * 60L * 60L * 1000L // 30 days

    data class SubtitleWinner(
        val originalName: String = "",
        val originName: String = "",
        val releaseGroup: String? = null,
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    data class SavedOffset(
        val offsetMs: Long = 0L,
        val subtitleKey: String = "",
        val updatedAtMs: Long = System.currentTimeMillis(),
    )

    data class Snapshot(
        val showWinners: Map<String, SubtitleWinner> = emptyMap(),
        val episodeOffsets: Map<String, SavedOffset> = emptyMap(),
    )

    private val lock = Any()
    private val writerExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var loaded = false

    @Volatile
    private var snapshot = Snapshot()

    private fun resolveContext(context: Context?): Context? =
        context?.applicationContext ?: CloudStreamApp.context?.applicationContext

    private fun stateFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME), FILE_NAME)

    fun isSmartAutoSubEnabled(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return true
        return PreferenceManager.getDefaultSharedPreferences(ctx)
            .getBoolean(SMART_AUTO_SUB_KEY, true)
    }

    fun isAutoSyncEnabled(context: Context?): Boolean {
        val ctx = resolveContext(context) ?: return true
        return PreferenceManager.getDefaultSharedPreferences(ctx)
            .getBoolean(AUTO_SYNC_SUB_KEY, true)
    }

    fun ensureLoaded(context: Context?): Snapshot {
        if (loaded) return snapshot
        val ctx = resolveContext(context) ?: return snapshot
        synchronized(lock) {
            if (loaded) return snapshot
            val file = stateFile(ctx)
            snapshot = if (file.exists()) {
                runCatching { mapper.readValue<Snapshot>(file.readText()) }
                    .onFailure { logError(it) }
                    .getOrDefault(Snapshot())
            } else {
                Snapshot()
            }
            loaded = true
            return snapshot
        }
    }

    private fun persistAsync(context: Context, data: Snapshot) {
        writerExecutor.execute {
            runCatching {
                val file = stateFile(context)
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, "$FILE_NAME.tmp")
                tmp.writeText(mapper.writeValueAsString(data))
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
            }.onFailure { logError(it) }
        }
    }

    fun subtitleKey(sub: SubtitleData?): String {
        if (sub == null) return ""
        val cleanUrl = sub.url.substringBefore('?').substringBefore('#').trim().lowercase()
        val cleanName = sub.originalName.trim().lowercase()
        return "${sub.origin.name}|$cleanName|$cleanUrl"
    }

    fun getSavedOffset(context: Context?, episodeKey: String?, sub: SubtitleData?): Long? {
        if (episodeKey.isNullOrBlank()) return null
        val snap = ensureLoaded(context)
        val entry = snap.episodeOffsets[episodeKey] ?: return null
        if (System.currentTimeMillis() - entry.updatedAtMs > OFFSET_TTL_MS) return null
        val subKey = subtitleKey(sub)
        if (entry.subtitleKey.isNotBlank() && subKey.isNotBlank() && entry.subtitleKey != subKey) {
            return null
        }
        return entry.offsetMs
    }

    /** Forgets this episode's offset. It is written to disk by the next save. */
    fun clearOffset(context: Context?, episodeKey: String?) {
        if (episodeKey.isNullOrBlank()) return
        ensureLoaded(context)
        synchronized(lock) {
            snapshot = snapshot.copy(episodeOffsets = snapshot.episodeOffsets - episodeKey)
        }
    }

    fun saveOffset(context: Context?, episodeKey: String?, sub: SubtitleData?, offsetMs: Long) {
        val ctx = resolveContext(context) ?: return
        if (episodeKey.isNullOrBlank()) return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val updated = synchronized(lock) {
            val map = LinkedHashMap(snapshot.episodeOffsets)
            map[episodeKey] = SavedOffset(
                offsetMs = offsetMs,
                subtitleKey = subtitleKey(sub),
                updatedAtMs = now,
            )
            // Trim oldest entries if above cap
            if (map.size > MAX_OFFSETS) {
                val keysToDrop = map.entries
                    .sortedBy { it.value.updatedAtMs }
                    .take(map.size - MAX_OFFSETS)
                    .map { it.key }
                keysToDrop.forEach { map.remove(it) }
            }
            snapshot.copy(episodeOffsets = map).also { snapshot = it }
        }
        persistAsync(ctx, updated)
    }

    fun saveShowWinner(context: Context?, showKey: String?, sub: SubtitleData?) {
        val ctx = resolveContext(context) ?: return
        val cleanShow = showKey?.trim()?.lowercase().orEmpty()
        if (cleanShow.isBlank() || sub == null) return
        ensureLoaded(ctx)
        val now = System.currentTimeMillis()
        val group = extractReleaseGroup(sub.originalName)
        val updated = synchronized(lock) {
            val map = LinkedHashMap(snapshot.showWinners)
            map[cleanShow] = SubtitleWinner(
                originalName = sub.originalName.trim().lowercase(),
                originName = sub.origin.name,
                releaseGroup = group,
                updatedAtMs = now,
            )
            if (map.size > MAX_SHOW_WINNERS) {
                val keysToDrop = map.entries
                    .sortedBy { it.value.updatedAtMs }
                    .take(map.size - MAX_SHOW_WINNERS)
                    .map { it.key }
                keysToDrop.forEach { map.remove(it) }
            }
            snapshot.copy(showWinners = map).also { snapshot = it }
        }
        persistAsync(ctx, updated)
    }

    // ── Language & Anime / Release Tag Classification ────────────────────────

    private val NON_ENGLISH_NAME_REGEX = Regex(
        """\b(hindi|hin|tamil|tam|telugu|tel|malayalam|mal|kannada|kan|bengali|ben|punjabi|marathi|urdu|spanish|espa[nñ]ol|spa|french|fran[cç]ais|fre|fra|german|deutsch|ger|deu|italian|italiano|ita|portuguese|portugu[eê]s|por|pt-br|brazilian|russian|rus|arabic|ara|turkish|tur|japanese|jpn|jap|chinese|chi|zho|mandarin|cantonese|korean|kor|thai|tha|vietnamese|vie|indonesian|ind|filipino|tagalog|polish|pol|dutch|nld|dut|romanian|ron|rum|czech|ces|cze|greek|ell|gre|swedish|swe|norwegian|danish|finnish|hebrew|heb|persian|farsi|fas|per|ukrainian|ukr|hungarian|bulgarian|serbian|croatian|slovak)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ENGLISH_NAME_REGEX = Regex(
        """\b(english|eng|en-us|en-gb|en-au|en-ca|en)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SIGNS_SONGS_REGEX = Regex(
        """\b(signs\s*(&|and)\s*songs|signs\s*only|songs\s*only|signs|s&s|forced)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val SDH_HI_REGEX = Regex(
        """\b(sdh|hi|hearing[\s._-]*impaired|closed[\s._-]*captions?|\bcc\b)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MACHINE_SUB_REGEX = Regex(
        """\b(auto[\s._-]*translat\w*|machine[\s._-]*translat\w*|google[\s._-]*translat\w*|ai[\s._-]*sub\w*|deepl|mt\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val SOURCE_TYPES = listOf(
        "web-dl" to Regex("""web[\s._-]*dl""", RegexOption.IGNORE_CASE),
        "webrip" to Regex("""web[\s._-]*rip""", RegexOption.IGNORE_CASE),
        "bluray" to Regex("""blu[\s._-]*ray|bdrip|brrip|\bbd\b""", RegexOption.IGNORE_CASE),
        "remux" to Regex("""\bremux\b""", RegexOption.IGNORE_CASE),
        "hdrip" to Regex("""\bhdrip\b""", RegexOption.IGNORE_CASE),
        "hdtv" to Regex("""\bhdtv\b""", RegexOption.IGNORE_CASE),
        "dvdrip" to Regex("""\bdvdrip\b""", RegexOption.IGNORE_CASE),
        "cam" to Regex("""\b(hdcam|camrip|hdts|telesync|cam|ts)\b""", RegexOption.IGNORE_CASE),
    )
    private val RESOLUTION_REGEX = Regex("""\b(2160p|4k|uhd|1080p|720p|480p)\b""", RegexOption.IGNORE_CASE)
    private val KNOWN_GROUPS = listOf(
        "subsplease", "erai-raws", "judas", "ember", "asw", "dkb", "kitsune", "varyg1001",
        "yts", "yify", "rarbg", "psa", "ntb", "flux", "ethel", "megusta", "qxr", "cmrg",
        "tigole", "sparks", "evo", "ntg", "apex", "cakes", "ggez", "successfulcrab", "playweb",
        "bone", "galaxyrg", "pahe", "moviesmod", "hdhub4u", "vega", "cinevood",
    )
    private val NON_LATIN_SCRIPT_REGEX = Regex(
        """[\u0400-\u04FF\u0590-\u05FF\u0600-\u06FF\u0900-\u097F\u0C00-\u0C7F\u0B80-\u0BFF\u0E00-\u0E7F\u3040-\u30FF\u4E00-\u9FFF\uAC00-\uD7AF\u0370-\u03FF]"""
    )

    fun isLikelyNonEnglishVideo(
        tvType: TvType?,
        tags: List<String>? = null,
        apiName: String? = null,
    ): Boolean {
        if (tvType == TvType.Anime || tvType == TvType.AnimeMovie || tvType == TvType.OVA) {
            return true
        }
        val tagHay = tags?.joinToString(" ").orEmpty().lowercase()
        val apiHay = apiName?.lowercase().orEmpty()
        return tagHay.contains("anime") ||
            tagHay.contains("k-drama") || tagHay.contains("kdrama") ||
            tagHay.contains("c-drama") || tagHay.contains("cdrama") ||
            tagHay.contains("japanese") || tagHay.contains("korean") ||
            tagHay.contains("chinese") || tagHay.contains("bollywood") ||
            apiHay.contains("anime") || apiHay.contains("ani") ||
            apiHay.contains("dramacool") || apiHay.contains("kissasian")
    }

    /** Strictly identifies English subtitles while never hiding non-English items in the manual sheet. */
    fun isEnglishSubtitle(sub: SubtitleData): Boolean {
        val code = sub.languageCode?.trim()?.lowercase().orEmpty()
        if (code.isNotBlank()) {
            if (code == "en" || code == "eng" || code.startsWith("en-") || code.startsWith("en_")) {
                // Guard against mislabeled names like "en (Hindi)" only if English isn't also present
                val name = sub.originalName
                if (NON_ENGLISH_NAME_REGEX.containsMatchIn(name) && !ENGLISH_NAME_REGEX.containsMatchIn(name)) {
                    return false
                }
                return true
            }
            // Explicit non-English language code
            if (code != "und" && code != "unknown" && code != "none") {
                return false
            }
        }
        val name = sub.originalName
        if (ENGLISH_NAME_REGEX.containsMatchIn(name)) {
            return true
        }
        if (NON_ENGLISH_NAME_REGEX.containsMatchIn(name)) {
            return false
        }
        return false
    }

    /** Verifies sampled cue text is predominantly Latin/English (catches mislabeled foreign subs). */
    fun isStrictEnglishText(sampleText: String): Boolean {
        val trimmed = sampleText.trim()
        if (trimmed.length < 10) return true
        val nonLatinCount = NON_LATIN_SCRIPT_REGEX.findAll(trimmed).count()
        val letterCount = trimmed.count { it.isLetter() }.coerceAtLeast(1)
        return (nonLatinCount.toFloat() / letterCount.toFloat()) < 0.15f
    }

    fun isSignsOrForced(sub: SubtitleData): Boolean =
        SIGNS_SONGS_REGEX.containsMatchIn(sub.originalName) ||
            SIGNS_SONGS_REGEX.containsMatchIn(sub.url.substringBefore('?'))

    private fun extractSourceType(text: String): String? {
        for ((key, regex) in SOURCE_TYPES) {
            if (regex.containsMatchIn(text)) return key
        }
        return null
    }

    private fun extractResolution(text: String): String? {
        val m = RESOLUTION_REGEX.find(text)?.value?.lowercase() ?: return null
        return if (m == "4k" || m == "uhd") "2160p" else m
    }

    private fun extractReleaseGroup(text: String): String? {
        val lower = text.lowercase()
        for (group in KNOWN_GROUPS) {
            if (lower.contains(group)) return group
        }
        return null
    }

    fun scoreEnglishCandidate(
        context: Context?,
        sub: SubtitleData,
        videoTitle: String? = null,
        videoUrl: String? = null,
        isNonEnglishAudio: Boolean = false,
        showKey: String? = null,
    ): Double {
        val snap = ensureLoaded(context)
        val subName = sub.originalName
        val subMeta = "$subName ${sub.url.substringBefore('?')}"
        val videoMeta = "${videoTitle.orEmpty()} ${videoUrl.orEmpty()}"
        var score = 0.0

        // 1. Origin reliability (embedded tracks are usually muxed directly with this exact video cut)
        score += when (sub.origin) {
            SubtitleOrigin.EMBEDDED_IN_VIDEO -> 55.0
            SubtitleOrigin.DOWNLOADED_FILE -> 42.0
            SubtitleOrigin.URL -> 12.0
        }

        // Styled ASS/SSA tracks are usually fansub originals for anime (great timing & typography)
        val isAss = sub.mimeType.contains("ssa", ignoreCase = true) ||
            sub.mimeType.contains("ass", ignoreCase = true) ||
            sub.url.substringBefore('?').endsWith(".ass", ignoreCase = true) ||
            sub.url.substringBefore('?').endsWith(".ssa", ignoreCase = true)
        if (isAss && isNonEnglishAudio) score += 22.0
        else if (isAss) score += 6.0

        // 2. Source type matching (WEB-DL vs BluRay vs WEBRip vs HDTV)
        val videoSource = extractSourceType(videoMeta)
        val subSource = extractSourceType(subMeta)
        if (videoSource != null && subSource != null) {
            score += if (videoSource == subSource) 38.0 else -18.0
        }

        // 3. Resolution match
        val videoRes = extractResolution(videoMeta)
        val subRes = extractResolution(subMeta)
        if (videoRes != null && subRes != null && videoRes == subRes) {
            score += 10.0
        }

        // 4. Release group match
        val videoGroup = extractReleaseGroup(videoMeta)
        val subGroup = extractReleaseGroup(subMeta)
        if (videoGroup != null && subGroup != null && videoGroup == subGroup) {
            score += 32.0
        }

        // 5. Full dialogue vs Signs & Songs / Forced (critical for anime & non-English audio!)
        if (isSignsOrForced(sub)) {
            score -= if (isNonEnglishAudio) 95.0 else 45.0
        }

        // 6. Clean dialogue over SDH/HI & human over machine/AI translations
        if (SDH_HI_REGEX.containsMatchIn(subName)) {
            score -= 10.0
        }
        if (MACHINE_SUB_REGEX.containsMatchIn(subMeta)) {
            score -= 45.0
        }

        // 7. Trusted online provider hint
        val subLower = subName.lowercase()
        if (subLower.contains("subdl") || subLower.contains("opensubtitles") || subLower.contains("subsource")) {
            score += 6.0
        }

        // 8. Remembered winner for this show
        val cleanShow = showKey?.trim()?.lowercase().orEmpty()
        if (cleanShow.isNotBlank()) {
            val winner = snap.showWinners[cleanShow]
            if (winner != null) {
                if (winner.originName == sub.origin.name && winner.originalName == subLower) {
                    score += 24.0
                } else if (!winner.releaseGroup.isNullOrBlank() && winner.releaseGroup == subGroup) {
                    score += 16.0
                }
            }
        }

        return score
    }

    /** Returns strictly English candidates ranked from best to worst. */
    fun rankEnglishSubtitles(
        context: Context?,
        subtitles: Collection<SubtitleData>,
        videoTitle: String? = null,
        videoUrl: String? = null,
        isNonEnglishAudio: Boolean = false,
        showKey: String? = null,
    ): List<SubtitleData> {
        return subtitles
            .filter { isEnglishSubtitle(it) }
            .sortedByDescending { sub ->
                scoreEnglishCandidate(
                    context = context,
                    sub = sub,
                    videoTitle = videoTitle,
                    videoUrl = videoUrl,
                    isNonEnglishAudio = isNonEnglishAudio,
                    showKey = showKey,
                )
            }
    }
}
