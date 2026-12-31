package com.lagradost.cloudstream3.ui.settings.sources

import android.media.MediaCodecList
import android.media.MediaFormat
import com.lagradost.cloudstream3.utils.ExtractorLink
import java.net.URLDecoder

enum class AudioLanguageMode(val id: String, val label: String, val description: String) {
    ENGLISH_PRIORITY(
        id = "english_priority",
        label = "English",
        description = "Prioritizes English / Dual / Multi audio; regional-only is last resort",
    ),
    ENGLISH_ONLY(
        id = "english_only",
        label = "Eng Only",
        description = "Strictly skips links tagged only with non-English languages",
    ),
    ANY(
        id = "any",
        label = "Any",
        description = "No audio language preference during auto-selection",
    );

    companion object {
        fun fromId(raw: String?): AudioLanguageMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ENGLISH_PRIORITY
    }
}

enum class LinkLanguageTier(val label: String) {
    ENGLISH_EXPLICIT("English"),
    DUAL_OR_MULTI("Dual/Multi"),
    NEUTRAL("Untagged"),
    NON_ENGLISH_ONLY("Non-English"),
}

/**
 * Classifies stream links and player audio tracks for English-first selection while preserving
 * Dual Audio / Multi Audio releases that normally include an English track.
 */
object SourceLanguage {
    private val ENGLISH_NAME_REGEX = Regex(
        """\b(english|eng|en-us|en-gb|en_us|en_gb)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val DUAL_MULTI_REGEX = Regex(
        """\b(dual[\s._-]*audio|multi[\s._-]*audio|multi[\s._-]*lang(?:uage)?|dual|multi)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val NON_ENGLISH_REGEX = Regex(
        """\b(telugu|tel|tamil|tam|hindi|hindiv\d*|hin|malayalam|mal|kannada|kan|bengali|bangla|punjabi|marathi|gujarati|urdu|bhojpuri|odia|oriya|turkish|turkce|russian|rus|spanish|latino|castellano|french|german|italian|portuguese|arabic|korean|japanese|mandarin|cantonese|indonesian|thai|vietnamese|filipino|tagalog|persian|farsi)\b""",
        RegexOption.IGNORE_CASE,
    )
    // Short ISO codes must only match clearly delimited tokens in metadata/labels (avoiding URL noise).
    private val ENGLISH_ISO_EXACT = setOf("en", "eng", "en-us", "en-gb", "en-au", "en-ca", "en-in")
    private val NON_ENGLISH_ISO_PREFIXES = setOf(
        "te", "tel", "ta", "tam", "hi", "hin", "ml", "mal", "kn", "kan",
        "bn", "ben", "pa", "pan", "mr", "mar", "gu", "guj", "ur", "urd",
        "tr", "tur", "ru", "rus", "es", "spa", "fr", "fra", "fre", "de", "deu", "ger",
        "it", "ita", "pt", "por", "ar", "ara", "ko", "kor", "ja", "jpn", "zh", "zho", "chi",
        "id", "ind", "th", "tha", "vi", "vie", "tl", "tgl", "fa", "fas", "per",
    )

    private fun extractDecodedFilename(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val noQuery = url.substringBefore('?').substringBefore('#')
        val seg = noQuery.substringAfterLast('/', missingDelimiterValue = "")
        return try {
            URLDecoder.decode(seg, "UTF-8")
        } catch (_: Throwable) {
            seg
        }
    }

    /** Removes subtitle hints like "English Subs" / "ESub" so they aren't mistaken for English audio. */
    private fun stripSubtitleHints(text: String): String =
        text.replace(
            Regex("""\b(english|eng)\s*(sub|subs|subtitle|subtitles)\b""", RegexOption.IGNORE_CASE),
            " ",
        ).replace(
            Regex("""\b(esub|esubs|msub|msubs)\b""", RegexOption.IGNORE_CASE),
            " ",
        )

    fun classifyLink(link: ExtractorLink?): LinkLanguageTier {
        if (link == null) return LinkLanguageTier.NEUTRAL
        val fileName = extractDecodedFilename(link.url)
        val raw = "${link.name} ${link.source} $fileName"
        val cleaned = stripSubtitleHints(raw)
        val hasEnglish = ENGLISH_NAME_REGEX.containsMatchIn(cleaned) ||
            Regex("""\bEN\b""").containsMatchIn(link.name)
        val hasDualMulti = DUAL_MULTI_REGEX.containsMatchIn(cleaned)
        val hasNonEnglish = NON_ENGLISH_REGEX.containsMatchIn(cleaned)

        return when {
            hasDualMulti -> LinkLanguageTier.DUAL_OR_MULTI
            hasEnglish && hasNonEnglish -> LinkLanguageTier.DUAL_OR_MULTI
            hasEnglish -> LinkLanguageTier.ENGLISH_EXPLICIT
            hasNonEnglish -> LinkLanguageTier.NON_ENGLISH_ONLY
            else -> LinkLanguageTier.NEUTRAL
        }
    }

    fun isExplicitNonEnglish(link: ExtractorLink?): Boolean =
        classifyLink(link) == LinkLanguageTier.NON_ENGLISH_ONLY

    fun languageScoreAdjustment(tier: LinkLanguageTier, mode: AudioLanguageMode): Double =
        when (mode) {
            AudioLanguageMode.ANY -> 0.0
            AudioLanguageMode.ENGLISH_PRIORITY -> when (tier) {
                LinkLanguageTier.ENGLISH_EXPLICIT -> 32.0
                LinkLanguageTier.DUAL_OR_MULTI -> 24.0
                LinkLanguageTier.NEUTRAL -> 0.0
                LinkLanguageTier.NON_ENGLISH_ONLY -> -95.0
            }
            AudioLanguageMode.ENGLISH_ONLY -> when (tier) {
                LinkLanguageTier.ENGLISH_EXPLICIT -> 36.0
                LinkLanguageTier.DUAL_OR_MULTI -> 24.0
                LinkLanguageTier.NEUTRAL -> 0.0
                LinkLanguageTier.NON_ENGLISH_ONLY -> -500.0
            }
        }

    fun isEnglishAudioTrack(language: String?, label: String?): Boolean {
        val lang = language?.trim()?.lowercase()?.replace('_', '-').orEmpty()
        if (lang in ENGLISH_ISO_EXACT || lang.startsWith("en-")) return true
        val lbl = label?.trim().orEmpty()
        if (lbl.isNotEmpty() && ENGLISH_NAME_REGEX.containsMatchIn(stripSubtitleHints(lbl))) {
            return true
        }
        return false
    }

    fun isExplicitNonEnglishAudioTrack(language: String?, label: String?): Boolean {
        if (isEnglishAudioTrack(language, label)) return false
        val lang = language?.trim()?.lowercase()?.replace('_', '-').orEmpty()
        if (lang.isNotEmpty() && lang != "und" && lang != "mul") {
            val primary = lang.substringBefore('-')
            if (primary in NON_ENGLISH_ISO_PREFIXES) return true
        }
        val lbl = label?.trim().orEmpty()
        if (lbl.isNotEmpty() && NON_ENGLISH_REGEX.containsMatchIn(stripSubtitleHints(lbl))) {
            return true
        }
        return false
    }

    /** Cached hardware video codec capability checks to penalize unplayable DV/AV1/HEVC links. */
    object DeviceCodecCaps {
        private fun hasDecoder(mime: String): Boolean = try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
            }
        } catch (_: Throwable) {
            true
        }

        val supportsHevc: Boolean by lazy { hasDecoder(MediaFormat.MIMETYPE_VIDEO_HEVC) }
        val supportsAv1: Boolean by lazy { hasDecoder("video/av01") }
        val supportsDolbyVision: Boolean by lazy { hasDecoder(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) }

        fun codecPenalty(link: ExtractorLink?): Double {
            if (link == null) return 0.0
            val hay = "${link.name} ${link.source} ${extractDecodedFilename(link.url)}".lowercase()
            var penalty = 0.0
            if (!supportsDolbyVision && (hay.contains("dolby vision") || Regex("""\b(dovi|dv)\b""").containsMatchIn(hay))) {
                penalty += 45.0
            }
            if (!supportsAv1 && Regex("""\bav1\b""").containsMatchIn(hay)) {
                penalty += 40.0
            }
            if (!supportsHevc && Regex("""\b(hevc|x265|h\.?265)\b""").containsMatchIn(hay)) {
                penalty += 30.0
            }
            return penalty
        }
    }
}
