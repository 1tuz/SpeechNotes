package com.example.speechnotes.ai

/** Visual role of a span when rendering a proposed note edit against the original text. */
enum class DiffKind { UNCHANGED, INSERTION, DELETION }

/** A run of text in a diff. Concatenating UNCHANGED+DELETION spans rebuilds the original, UNCHANGED+INSERTION rebuilds the result. */
data class DiffSpan(val kind: DiffKind, val text: String)

/**
 * Word-level diff between a note's original text and a proposed edit. Pure and deterministic.
 *
 * Tokens are words (maximal letter/digit runs) plus every other code point individually, so
 * whitespace, punctuation, line breaks and emoji are preserved exactly and surrogate pairs are
 * never split. Work stays bounded on long notes: common token edges are trimmed first, the
 * remaining middles are aligned line-by-line with a linear-memory LCS (Hirschberg), and each
 * changed block is refined to word granularity only while it is small enough for the same algorithm.
 */
object TextDiff {
    /** Changed blocks above this token budget fall back to a coarse replacement instead of an O(N*M) token diff. */
    private const val MAX_TOKEN_DIFF_TOKENS = 1500

    /** Above this line count the line-level LCS is skipped; its O(N*M) time would dominate the whole diff. */
    private const val MAX_LINE_DIFF_LINES = 4000

    fun spans(original: String, result: String): List<DiffSpan> {
        if (original == result) {
            // An empty diff carries no spans so rendering never sees an empty text run.
            return if (original.isEmpty()) emptyList() else listOf(DiffSpan(DiffKind.UNCHANGED, original))
        }
        if (original.isEmpty()) return listOf(DiffSpan(DiffKind.INSERTION, result))
        if (result.isEmpty()) return listOf(DiffSpan(DiffKind.DELETION, original))

        val originalTokens = tokenize(original)
        val resultTokens = tokenize(result)
        val prefixLength = commonPrefixLength(originalTokens, resultTokens)
        // The overlap guard keeps the trimmed suffix from reaching into the trimmed prefix.
        var originalStart = originalTokens.size
        var resultStart = resultTokens.size
        while (originalStart > prefixLength && resultStart > prefixLength &&
            originalTokens[originalStart - 1] == resultTokens[resultStart - 1]
        ) {
            originalStart--
            resultStart--
        }
        val originalMiddle = originalTokens.subList(prefixLength, originalStart)
        val resultMiddle = resultTokens.subList(prefixLength, resultStart)

        val pieces = mutableListOf<DiffSpan>()
        appendSpan(pieces, DiffKind.UNCHANGED, originalTokens.subList(0, prefixLength).joinToString(""))
        val originalLines = splitKeepingLineBreaks(originalMiddle.joinToString(""))
        val resultLines = splitKeepingLineBreaks(resultMiddle.joinToString(""))
        if (originalLines.size > MAX_LINE_DIFF_LINES || resultLines.size > MAX_LINE_DIFF_LINES) {
            appendSpan(pieces, DiffKind.DELETION, originalMiddle.joinToString(""))
            appendSpan(pieces, DiffKind.INSERTION, resultMiddle.joinToString(""))
        } else {
            appendAlignedLines(pieces, originalLines, resultLines)
        }
        appendSpan(
            pieces,
            DiffKind.UNCHANGED,
            originalTokens.subList(originalStart, originalTokens.size).joinToString(""),
        )
        return mergeAdjacent(pieces)
    }

    /** Walks the line-level matches and refines each changed block to word granularity. */
    private fun appendAlignedLines(out: MutableList<DiffSpan>, a: List<String>, b: List<String>) {
        val matches = ArrayList<Pair<Int, Int>>()
        appendLcsMatches(a, 0, a.size, b, 0, b.size, matches)
        var aIndex = 0
        var bIndex = 0
        for ((i, j) in matches) {
            appendBlock(out, a.subList(aIndex, i), b.subList(bIndex, j))
            appendSpan(out, DiffKind.UNCHANGED, a[i])
            aIndex = i + 1
            bIndex = j + 1
        }
        appendBlock(out, a.subList(aIndex, a.size), b.subList(bIndex, b.size))
    }

    /** Emits one changed block: word-level spans while both sides are small, else a coarse replacement. */
    private fun appendBlock(out: MutableList<DiffSpan>, deletedLines: List<String>, insertedLines: List<String>) {
        if (deletedLines.isEmpty() && insertedLines.isEmpty()) return
        val deleted = deletedLines.joinToString("")
        val inserted = insertedLines.joinToString("")
        val deletedTokens = tokenize(deleted)
        val insertedTokens = tokenize(inserted)
        if (deletedTokens.size > MAX_TOKEN_DIFF_TOKENS || insertedTokens.size > MAX_TOKEN_DIFF_TOKENS) {
            appendSpan(out, DiffKind.DELETION, deleted)
            appendSpan(out, DiffKind.INSERTION, inserted)
            return
        }
        val matches = ArrayList<Pair<Int, Int>>()
        appendLcsMatches(deletedTokens, 0, deletedTokens.size, insertedTokens, 0, insertedTokens.size, matches)
        var aIndex = 0
        var bIndex = 0
        for ((i, j) in matches) {
            appendSpan(out, DiffKind.DELETION, deletedTokens.subList(aIndex, i).joinToString(""))
            appendSpan(out, DiffKind.INSERTION, insertedTokens.subList(bIndex, j).joinToString(""))
            appendSpan(out, DiffKind.UNCHANGED, deletedTokens[i])
            aIndex = i + 1
            bIndex = j + 1
        }
        appendSpan(out, DiffKind.DELETION, deletedTokens.subList(aIndex, deletedTokens.size).joinToString(""))
        appendSpan(out, DiffKind.INSERTION, insertedTokens.subList(bIndex, insertedTokens.size).joinToString(""))
    }

    /** Maximal letter/digit runs are words; every other code point (space, punctuation, emoji) is a single token. */
    private fun tokenize(text: String): List<String> {
        val tokens = mutableListOf<String>()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val tokenLength = if (Character.isLetterOrDigit(codePoint)) {
                var end = index + Character.charCount(codePoint)
                while (end < text.length) {
                    val next = text.codePointAt(end)
                    if (!Character.isLetterOrDigit(next)) break
                    end += Character.charCount(next)
                }
                end - index
            } else {
                Character.charCount(codePoint)
            }
            tokens += text.substring(index, index + tokenLength)
            index += tokenLength
        }
        return tokens
    }

    /** Each line keeps its trailing line break, so joining lines always rebuilds the text exactly. */
    private fun splitKeepingLineBreaks(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        if (!text.contains('\n')) return listOf(text)
        val lines = mutableListOf<String>()
        var start = 0
        while (start < text.length) {
            val breakIndex = text.indexOf('\n', start)
            if (breakIndex < 0) {
                lines += text.substring(start)
                break
            }
            lines += text.substring(start, breakIndex + 1)
            start = breakIndex + 1
        }
        return lines
    }

    private fun commonPrefixLength(a: List<String>, b: List<String>): Int {
        var length = 0
        val limit = minOf(a.size, b.size)
        while (length < limit && a[length] == b[length]) length++
        return length
    }

    /**
     * Linear-memory LCS alignment (Hirschberg's divide and conquer): appends matched index pairs,
     * increasing in both lists. Only the two O(min(N, M)) DP rows of the current split are alive
     * at once, so aligning thousands of lines or tokens never allocates an N by M table.
     */
    private fun <T> appendLcsMatches(
        a: List<T>,
        aLo: Int,
        aHi: Int,
        b: List<T>,
        bLo: Int,
        bHi: Int,
        out: MutableList<Pair<Int, Int>>,
    ) {
        val tail = mutableListOf<Pair<Int, Int>>()
        var lo = aLo
        var hi = aHi
        var blo = bLo
        var bhi = bHi
        while (lo < hi && blo < bhi && a[lo] == b[blo]) {
            out += lo to blo
            lo++
            blo++
        }
        while (lo < hi && blo < bhi && a[hi - 1] == b[bhi - 1]) {
            hi--
            bhi--
            tail += hi to bhi
        }
        if (lo == hi || blo == bhi) {
            appendReversed(tail, out)
            return
        }
        if (hi - lo == 1) {
            val match = (blo until bhi).firstOrNull { b[it] == a[lo] }
            if (match != null) out += lo to match
            appendReversed(tail, out)
            return
        }
        val mid = (lo + hi) / 2
        val forward = forwardLcsRow(a, lo, mid, b, blo, bhi)
        val backward = backwardLcsRow(a, mid, hi, b, blo, bhi)
        var bestK = blo
        var bestScore = -1
        for (k in blo..bhi) {
            val score = forward[k - blo] + backward[k - blo]
            // Ties keep the smaller k so the alignment stays deterministic.
            if (score > bestScore) {
                bestScore = score
                bestK = k
            }
        }
        appendLcsMatches(a, lo, mid, b, blo, bestK, out)
        appendLcsMatches(a, mid, hi, b, bestK, bhi, out)
        appendReversed(tail, out)
    }

    /** Entry k holds LCS(a[aLo until aHi], b[bLo until bLo + k]). */
    private fun <T> forwardLcsRow(a: List<T>, aLo: Int, aHi: Int, b: List<T>, bLo: Int, bHi: Int): IntArray {
        val width = bHi - bLo
        val row = IntArray(width + 1)
        for (i in aLo until aHi) {
            var diagonal = 0
            for (k in 1..width) {
                val previous = row[k]
                row[k] = if (a[i] == b[bLo + k - 1]) diagonal + 1 else maxOf(row[k - 1], previous)
                diagonal = previous
            }
        }
        return row
    }

    /** Entry k holds LCS(a[aLo until aHi], b[bLo + k until bHi]); built right-to-left. */
    private fun <T> backwardLcsRow(a: List<T>, aLo: Int, aHi: Int, b: List<T>, bLo: Int, bHi: Int): IntArray {
        val width = bHi - bLo
        val row = IntArray(width + 1)
        for (i in aHi - 1 downTo aLo) {
            var diagonal = 0
            for (k in width - 1 downTo 0) {
                val previous = row[k]
                row[k] = if (a[i] == b[bLo + k]) diagonal + 1 else maxOf(previous, row[k + 1])
                diagonal = previous
            }
        }
        return row
    }

    private fun appendReversed(source: List<Pair<Int, Int>>, out: MutableList<Pair<Int, Int>>) {
        for (index in source.indices.reversed()) out += source[index]
    }

    private fun appendSpan(out: MutableList<DiffSpan>, kind: DiffKind, text: String) {
        if (text.isNotEmpty()) out += DiffSpan(kind, text)
    }

    /** Collapses neighbouring pieces of one kind into single spans; pieces are never empty. */
    private fun mergeAdjacent(pieces: List<DiffSpan>): List<DiffSpan> {
        val merged = mutableListOf<DiffSpan>()
        var currentKind: DiffKind? = null
        var currentText = StringBuilder()
        for (piece in pieces) {
            if (currentKind != null && currentKind != piece.kind) {
                merged += DiffSpan(currentKind, currentText.toString())
                currentText = StringBuilder()
            }
            currentKind = piece.kind
            currentText.append(piece.text)
        }
        if (currentKind != null) merged += DiffSpan(currentKind, currentText.toString())
        return merged
    }
}
