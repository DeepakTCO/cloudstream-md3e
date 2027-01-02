package com.lagradost.cloudstream4.search

import kotlin.math.abs
import kotlin.math.min

/**
 * Lightweight, zero-dependency fuzzy search matcher for both local filtering
 * (settings, sources, library, extensions) and remote query ranking/correction.
 *
 * Handles:
 * - Missing letters ("infinty" -> "infinity")
 * - Extra letters ("infiinity" -> "infinity")
 * - Wrong letters ("infynyty" -> "infinity")
 * - Transposed adjacent letters ("infintiy" -> "infinity", Damerau-Levenshtein)
 * - Partial / multi-word queries ("infinyty war" -> "Avengers: Infinity War")
 */
object FuzzySearch {
    private fun normalize(input: String): String {
        val sb = StringBuilder(input.length)
        var lastWasSpace = true
        for (ch in input) {
            if (ch.isLetterOrDigit()) {
                sb.append(ch.lowercaseChar())
                lastWasSpace = false
            } else if (!lastWasSpace) {
                sb.append(' ')
                lastWasSpace = true
            }
        }
        val len = sb.length
        return if (len > 0 && sb[len - 1] == ' ') sb.substring(0, len - 1) else sb.toString()
    }

    private fun tokenize(input: String): List<String> =
        normalize(input).split(' ').filter { it.isNotEmpty() }

    /**
     * Optimal string alignment distance (Damerau-Levenshtein variant):
     * treats insertion, deletion, substitution, and adjacent transposition as cost 1.
     */
    fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m
        if (a == b) return 0

        val prevPrev = IntArray(n + 1)
        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)

        for (i in 1..m) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..n) {
                val cb = b[j - 1]
                val cost = if (ca == cb) 0 else 1
                var best = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
                if (i > 1 && j > 1 && ca == b[j - 2] && a[i - 2] == cb) {
                    best = min(best, prevPrev[j - 2] + 1)
                }
                curr[j] = best
            }
            for (j in 0..n) {
                prevPrev[j] = prev[j]
                prev[j] = curr[j]
            }
        }
        return prev[n]
    }

    /** Max allowed edits for a single token of length [len]. */
    private fun maxEditsForLength(len: Int): Int = when {
        len <= 2 -> 0
        len <= 4 -> 1
        len <= 8 -> 2
        else -> (len * 0.35f).toInt().coerceIn(2, 4)
    }

    /**
     * Scores how well [query] matches [target] on a 0..100 scale.
     * Exact/prefix matches score 92..100; strong typo matches score 60..90; non-matches return 0.
     */
    fun score(query: String, target: String): Int {
        val q = normalize(query)
        val t = normalize(target)
        if (q.isEmpty()) return 100
        if (t.isEmpty()) return 0

        if (t == q) return 100
        if (t.startsWith(q)) return 97
        if (t.contains(q)) return 92

        // For very short queries (1-2 chars), avoid noisy fuzzy hits.
        if (q.length <= 2) return 0

        // Compact substring check handles missing/extra spaces ("infinitywar" vs "infinity war").
        val qCompact = q.replace(" ", "")
        val tCompact = t.replace(" ", "")
        if (tCompact.contains(qCompact)) return 90

        val qTokens = q.split(' ').filter { it.isNotEmpty() }
        val tTokens = t.split(' ').filter { it.isNotEmpty() }
        if (qTokens.isEmpty() || tTokens.isEmpty()) return 0

        // Whole-string similarity (useful for single-word queries or full-title typos).
        val fullMaxLen = maxOf(qCompact.length, tCompact.length)
        val fullScore = if (abs(qCompact.length - tCompact.length) <= maxEditsForLength(fullMaxLen) + 1) {
            val dist = damerauLevenshtein(qCompact, tCompact)
            val sim = ((1f - dist.toFloat() / fullMaxLen.toFloat()) * 100f).toInt()
            if (dist <= maxEditsForLength(maxOf(qCompact.length, 4))) sim.coerceIn(0, 89) else 0
        } else {
            0
        }

        // Token-by-token best match (handles extra words like "Avengers: Infinity War").
        var tokenScoreSum = 0
        var matchedTokens = 0
        for (qt in qTokens) {
            var bestToken = 0
            val allowed = maxEditsForLength(qt.length)
            for (tt in tTokens) {
                val s = when {
                    tt == qt -> 100
                    tt.startsWith(qt) -> 95
                    qt.length >= 3 && tt.contains(qt) -> 88
                    allowed == 0 -> 0
                    abs(tt.length - qt.length) > allowed + 1 -> 0
                    else -> {
                        val dist = damerauLevenshtein(qt, tt)
                        val maxLen = maxOf(qt.length, tt.length)
                        if (dist <= allowed) {
                            ((1f - dist.toFloat() / maxLen.toFloat()) * 90f).toInt()
                        } else {
                            // Also check prefix window of target token for partial typing with typo ("infiny" vs "infinity").
                            if (tt.length > qt.length) {
                                val prefix = tt.substring(0, qt.length)
                                val pDist = damerauLevenshtein(qt, prefix)
                                if (pDist <= allowed) {
                                    ((1f - pDist.toFloat() / qt.length.toFloat()) * 84f).toInt()
                                } else {
                                    0
                                }
                            } else {
                                0
                            }
                        }
                    }
                }
                if (s > bestToken) bestToken = s
                if (bestToken == 100) break
            }
            if (bestToken > 0) matchedTokens++
            tokenScoreSum += bestToken
        }

        val tokenAvg = if (matchedTokens == qTokens.size) {
            tokenScoreSum / qTokens.size
        } else if (qTokens.size >= 2 && matchedTokens >= qTokens.size - 1 && matchedTokens > 0) {
            // Allow one heavily mistyped or omitted word in multi-word queries.
            ((tokenScoreSum / qTokens.size) * 0.85f).toInt()
        } else {
            0
        }

        return maxOf(fullScore, tokenAvg)
    }

    /** Returns true if [query] fuzzy-matches [target] at or above [minScore]. */
    fun matches(query: String, target: String, minScore: Int = 55): Boolean {
        if (query.isBlank()) return true
        return score(query, target) >= minScore
    }

    /** Highest fuzzy score across multiple searchable fields (e.g. title + subtitle). */
    fun bestScore(query: String, vararg fields: String?): Int {
        if (query.isBlank()) return 100
        var best = 0
        for (field in fields) {
            if (field.isNullOrBlank()) continue
            val s = score(query, field)
            if (s > best) best = s
            if (best == 100) break
        }
        return best
    }
}
