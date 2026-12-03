// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 btm_m
package com.os4.musiccover.island

/**
 * Picks a compact subtitle from a focus notification's super-island payload
 * (`param_v2.param_island.bigIslandArea`) only when the card's full content would truncate
 * heavily inside the narrow lock-screen pill and the island summary adds shorter, distinct text.
 *
 * Gating on overflow and title-duplicate rejection leaves ordinary short subtitles (including
 * lockscreen-tailored copies such as live speeds, battery levels, or temperatures) untouched.
 */
internal object FocusCompactSummary {
    /** Content at or under this width (ASCII=1, CJK/full-width=2) stays readable in the pill. */
    private const val OVERFLOW_UNITS = 18

    /** A fallback summary must itself fit cleanly inside a narrow pill. */
    private const val SUMMARY_MAX_UNITS = 14

    /**
     * Returns [islandSummary] when [content] is empty or overflows a narrow pill and
     * [islandSummary] is a shorter, non-duplicate summary relative to [title]; otherwise returns
     * [content] unchanged.
     */
    fun chooseContent(
        title: CharSequence,
        content: CharSequence,
        islandSummary: CharSequence?,
    ): CharSequence {
        val summary = islandSummary?.toString()?.trim().orEmpty()
        if (summary.isEmpty()) return content
        val current = content.toString().trim()
        val currentUnits = displayUnits(current)
        if (current.isNotEmpty() && currentUnits <= OVERFLOW_UNITS) return content
        val summaryUnits = displayUnits(summary)
        if (summaryUnits > SUMMARY_MAX_UNITS) return content
        if (current.isNotEmpty() && summaryUnits >= currentUnits) return content
        if (duplicatesTitle(title.toString(), summary)) return content
        return islandSummary!!
    }

    internal fun displayUnits(text: String): Int {
        var units = 0
        for (ch in text.trim()) {
            units += if (ch.code <= 0x007F) 1 else 2
        }
        return units
    }

    private fun duplicatesTitle(title: String, summary: String): Boolean {
        val normTitle = normalizeKey(title)
        val normSummary = normalizeKey(summary)
        if (normSummary.isEmpty()) return true
        if (normTitle.isEmpty()) return false
        return normTitle == normSummary || normTitle.contains(normSummary) || normSummary.contains(normTitle)
    }

    private fun normalizeKey(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch.isWhitespace() || ch in SEPARATORS) continue
            sb.append(ch.lowercaseChar())
        }
        return sb.toString()
    }

    private val SEPARATORS = charArrayOf(
        '·', '•', '-', '—', '–', ':', '：', '、', '/', '|', ',', '，', '.', '。',
    )
}
