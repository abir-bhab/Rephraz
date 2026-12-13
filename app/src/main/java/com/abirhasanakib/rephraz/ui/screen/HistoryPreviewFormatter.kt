// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/HistoryPreviewFormatter.kt
package com.abirhasanakib.rephraz.ui.screen

import java.text.BreakIterator
import java.util.Locale

/**
 * Pure-Kotlin grapheme-safe truncation helpers for History entry previews (Item 11).
 *
 * Ensures custom ~2.6-line truncation never splits:
 * - UTF-16 surrogate pairs (emoji, supplementary planes)
 * - Emoji ZWJ sequences, variation selectors, or regional indicator pairs
 * - Bangla/Indic combining marks, vowel signs (কার), or hasanta (্) conjuncts
 */
object HistoryPreviewFormatter {

    const val PREVIEW_ELLIPSIS = "..."
    const val THIRD_LINE_TARGET_FRACTION = 0.60f
    const val THIRD_LINE_TRIGGER_FRACTION = 0.62f
    const val THIRD_LINE_MAX_FRACTION = 0.68f

    /**
     * Snap [proposedEnd] backward to a safe extended grapheme cluster boundary within [text],
     * optionally preferring a clean word boundary on the third line (at or after [minWordSnapIndex])
     * so previews avoid chopping words in half when a space is nearby.
     */
    fun snapToSafeCutIndex(
        text: String,
        proposedEnd: Int,
        minWordSnapIndex: Int = 0
    ): Int {
        if (text.isEmpty() || proposedEnd <= 0) return 0
        if (proposedEnd >= text.length) return text.length

        var idx = snapToGraphemeBoundaryBackward(text, proposedEnd)
        if (idx <= 0) return 0

        // Prefer a clean whitespace word boundary if we landed mid-word and there is a space
        // on the same third line without shrinking the third line too far.
        if (idx < text.length && !text[idx - 1].isWhitespace() && !text[idx].isWhitespace()) {
            val floor = minWordSnapIndex.coerceIn(0, idx)
            var scan = idx - 1
            while (scan > floor) {
                if (text[scan].isWhitespace()) {
                    val snapped = snapToGraphemeBoundaryBackward(text, scan)
                    if (snapped > floor) {
                        idx = snapped
                    }
                    break
                }
                scan--
            }
        }

        // Trim trailing spaces/newlines before appending "..."
        while (idx > 0 && text[idx - 1].isWhitespace()) {
            idx--
        }
        return snapToGraphemeBoundaryBackward(text, idx)
    }

    /**
     * Step backward by one complete grapheme cluster from [currentEnd] in [text].
     */
    fun stepBackOneGrapheme(text: String, currentEnd: Int): Int {
        if (text.isEmpty() || currentEnd <= 0) return 0
        val start = snapToGraphemeBoundaryBackward(text, currentEnd.coerceAtMost(text.length))
        if (start <= 0) return 0
        return snapToGraphemeBoundaryBackward(text, start - 1)
    }

    /**
     * Build a preview string cut cleanly at or before [proposedEnd] with `"..."` appended.
     */
    fun buildTruncatedPreview(
        text: String,
        proposedEnd: Int,
        line3Start: Int
    ): String {
        val minWordFloor = line3Start + ((proposedEnd - line3Start) / 2).coerceAtLeast(0)
        val cut = snapToSafeCutIndex(text, proposedEnd, minWordSnapIndex = minWordFloor)
        val prefix = text.substring(0, cut).trimEnd()
        return "$prefix$PREVIEW_ELLIPSIS"
    }

    private fun snapToGraphemeBoundaryBackward(text: String, index: Int): Int {
        var idx = index.coerceIn(0, text.length)
        if (idx == 0 || idx == text.length) return idx

        // Never split a UTF-16 surrogate pair
        if (Character.isHighSurrogate(text[idx - 1]) && Character.isLowSurrogate(text[idx])) {
            idx--
        }

        val bi = BreakIterator.getCharacterInstance(Locale.ROOT)
        bi.setText(text)
        if (!bi.isBoundary(idx)) {
            val prev = bi.preceding(idx)
            idx = if (prev == BreakIterator.DONE) 0 else prev
        }

        // Guard against ZWJ emoji chains, Bangla/Indic hasanta conjuncts, variation selectors,
        // combining marks, and regional-indicator flag pairs.
        while (idx > 0) {
            val prevChar = text[idx - 1]
            val nextChar = if (idx < text.length) text[idx] else null
            val breaksJoiner = prevChar == '\u200D' || prevChar == '\u09CD' || prevChar == '\u09BC'
            val nextAttachesToPrev = nextChar != null && isTrailingClusterChar(text, idx)
            val oddRegionalIndicators = isRegionalIndicator(text, idx - 1) &&
                nextChar != null && isRegionalIndicator(text, idx) &&
                countPrecedingRegionalIndicators(text, idx) % 2 == 1

            if (breaksJoiner || nextAttachesToPrev || oddRegionalIndicators) {
                val prev = bi.preceding(idx)
                idx = if (prev == BreakIterator.DONE) 0 else prev
            } else {
                break
            }
        }

        return idx.coerceIn(0, text.length)
    }

    private fun isTrailingClusterChar(text: String, index: Int): Boolean {
        if (index < 0 || index >= text.length) return false
        val ch = text[index]
        if (ch == '\u200D' || ch == '\u200C' || ch == '\uFE0F' || ch == '\uFE0E') return true
        val cp = Character.codePointAt(text, index)
        val type = Character.getType(cp)
        if (type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        ) {
            return true
        }
        // Emoji Fitzpatrick skin-tone modifiers (U+1F3FB..U+1F3FF)
        if (cp in 0x1F3FB..0x1F3FF) return true
        return false
    }

    private fun isRegionalIndicator(text: String, charIndex: Int): Boolean {
        if (charIndex < 0 || charIndex >= text.length) return false
        val cp = if (Character.isLowSurrogate(text[charIndex]) && charIndex > 0 && Character.isHighSurrogate(text[charIndex - 1])) {
            Character.codePointAt(text, charIndex - 1)
        } else {
            Character.codePointAt(text, charIndex)
        }
        return cp in 0x1F1E6..0x1F1FF
    }

    private fun countPrecedingRegionalIndicators(text: String, index: Int): Int {
        var count = 0
        var pos = index
        while (pos >= 2) {
            val cp = Character.codePointBefore(text, pos)
            if (cp in 0x1F1E6..0x1F1FF) {
                count++
                pos -= Character.charCount(cp)
            } else {
                break
            }
        }
        return count
    }
}
