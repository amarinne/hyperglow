package com.eza.hyperglow.root.render

import kotlin.math.max

internal fun originalTextRuns(
    textLength: Int,
    rubyBaseRuns: List<OriginalTextRun>,
    widthBefore: (Int) -> Float
): List<OriginalTextRun> {
    if (textLength <= 0) return emptyList()
    if (rubyBaseRuns.isEmpty()) return listOf(OriginalTextRun(0, textLength, 0f))
    val runs = ArrayList<OriginalTextRun>(rubyBaseRuns.size * 2 + 1)
    var cursor = 0
    rubyBaseRuns.forEach { rubyRun ->
        val start = rubyRun.start.coerceIn(cursor, textLength)
        val end = rubyRun.end.coerceIn(start, textLength)
        if (cursor < start) runs += OriginalTextRun(cursor, start, widthBefore(cursor))
        if (start < end) runs += OriginalTextRun(start, end, rubyRun.x)
        cursor = end
    }
    if (cursor < textLength) runs += OriginalTextRun(cursor, textLength, widthBefore(cursor))
    return runs
}

internal fun transportedWordOffset(text: String, word: AodCanvasWord): IntRange? =
    if (word.sourceStart >= 0 && word.sourceStart < word.sourceEnd && word.sourceEnd <= text.length) {
        word.sourceStart until word.sourceEnd
    } else {
        null
    }

internal fun aodWordGapAfter(boundaryAfter: Boolean, gap: Float): Float =
    if (boundaryAfter) gap else 0f

internal fun attachedWordRanges(words: List<AodCanvasWord>): List<IntRange> {
    if (words.isEmpty()) return emptyList()
    val ranges = ArrayList<IntRange>()
    var start = 0
    words.forEachIndexed { index, word ->
        if (word.boundaryAfter || index == words.lastIndex) {
            ranges += start until index + 1
            start = index + 1
        }
    }
    return ranges
}

internal fun authoredWordSeparator(
    text: String,
    current: AodCanvasWord,
    next: AodCanvasWord
): String? {
    val currentRange = transportedWordOffset(text, current) ?: return null
    val nextRange = transportedWordOffset(text, next) ?: return null
    val currentEnd = currentRange.last + 1
    if (currentEnd > nextRange.first) return null
    return text.substring(currentEnd, nextRange.first).takeIf { separator ->
        separator.all(Char::isWhitespace)
    }
}

internal fun coalesceRubyWords(
    text: String,
    words: List<AodCanvasWord>,
    ruby: List<AodCanvasRuby>
): List<AodCanvasWord> {
    val crossings = ruby.asSequence()
        .filter { segment -> segment.start >= 0 && segment.start < segment.end && segment.end <= text.length }
        .mapNotNull { segment ->
        val covered = words.indices.filter { index ->
            val range = transportedWordOffset(text, words[index])
            range != null && segment.start < range.last + 1 && segment.end > range.first
        }
        if (covered.size > 1 && (covered.first()..covered.last()).all {
                transportedWordOffset(text, words[it]) != null
            }) covered.first()..covered.last() else null
    }.sortedBy { it.first }
        .toList()
    if (crossings.isEmpty()) return words

    val merged = ArrayList<IntRange>()
    crossings.forEach { range ->
        if (merged.isEmpty() || range.first > merged.last().last + 1) merged += range
        else merged[merged.lastIndex] = merged.last().first..maxOf(merged.last().last, range.last)
    }
    val output = ArrayList<AodCanvasWord>()
    var index = 0
    while (index < words.size) {
        val range = merged.firstOrNull { it.first == index }
        if (range == null) {
            output += words[index++]
            continue
        }
        val first = words[range.first]
        val last = words[range.last]
        val start = first.sourceStart
        val end = last.sourceEnd
        output += AodCanvasWord(
            text.substring(start, end),
            joinedRomanizedWords(words.subList(range.first, range.last + 1).map { it.romanized to it.boundaryAfter }),
            first.startMs,
            maxOf(first.startMs + 1L, last.endMs),
            last.boundaryAfter,
            start,
            end
        )
        index = range.last + 1
    }
    return output
}

internal fun splitContinuousFill(progress: Float, lineWidths: List<Float>): List<Float> {
    val totalWidth = lineWidths.sumOf { it.coerceAtLeast(0f).toDouble() }.toFloat()
    if (totalWidth <= 0f) return lineWidths.map { 0f }
    var precedingWidth = 0f
    return lineWidths.map { width ->
        val safeWidth = width.coerceAtLeast(0f)
        val local = continuousFillAt(progress, totalWidth, precedingWidth, safeWidth)
        precedingWidth += safeWidth
        local
    }
}

internal fun continuousFillAt(
    progress: Float,
    totalWidth: Float,
    precedingWidth: Float,
    width: Float
): Float = if (width <= 0f || totalWidth <= 0f) {
    0f
} else {
    ((progress.coerceIn(0f, 1f) * totalWidth - precedingWidth) / width).coerceIn(0f, 1f)
}

internal fun rubyLineIndex(start: Int, lineStarts: List<Int>, lineEnds: List<Int>): Int? =
    lineStarts.indices.firstOrNull { index -> start >= lineStarts[index] && start < lineEnds[index] }

internal fun lexicalGroupIds(
    wordOffsets: List<IntRange?>,
    groups: List<AodCanvasLayoutGroup>
): List<Int?> = wordOffsets.map { offset ->
    if (offset == null) null else groups.indexOfFirst { group ->
        group.keepTogether && group.end > offset.first && group.start <= offset.last
    }.takeIf { it >= 0 }
}

/** Attaches common Latin punctuation to its neighboring lexical chunk. */
internal fun attachAodPunctuationGroups(words: List<AodCanvasWord>, ids: List<Int?>): List<Int?> {
    if (words.size != ids.size) return ids
    val result = ids.mapIndexed { index, id -> id ?: -(index + 1) }.toMutableList()
    val openQuotes = mutableSetOf<Char>()
    words.forEachIndexed { index, word ->
        val text = word.text.trim()
        val neighbor = when {
            text.isEmpty() -> null
            text == "\"" || text == "'" -> {
                if (openQuotes.add(text.single())) index + 1
                else { openQuotes.remove(text.single()); index - 1 }
            }
            text.all { aodPunctuationAttachToPrevious(it.code) } -> index - 1
            text.all { aodPunctuationAttachToNext(it.code) } -> index + 1
            else -> null
        }
        if (neighbor != null && neighbor in result.indices) {
            val from = result[index]
            val to = result[neighbor]
            for (i in result.indices) if (result[i] == from) result[i] = to
        }
    }
    return result
}

internal fun coveredLayoutRanges(text: String, groups: List<AodCanvasLayoutGroup>): List<IntRange> {
    val valid = groups.asSequence()
        .filter { it.keepTogether && it.start >= 0 && it.end > it.start && it.end <= text.length }
        .sortedBy { it.start }
        .toList()
    val ranges = ArrayList<IntRange>()
    var cursor = 0
    var groupIndex = 0
    while (cursor < text.length) {
        while (groupIndex < valid.size && valid[groupIndex].end <= cursor) groupIndex++
        val group = valid.getOrNull(groupIndex)
        if (group != null && group.start < cursor) {
            groupIndex++
            continue
        }
        if (group != null && group.start == cursor) {
            ranges += group.start until group.end
            cursor = group.end
            groupIndex++
            continue
        }
        val stop = group?.start?.coerceAtLeast(cursor) ?: text.length
        while (cursor < stop) {
            while (cursor < stop && text[cursor].isWhitespace()) cursor++
            val start = cursor
            while (cursor < stop && !text[cursor].isWhitespace()) cursor++
            if (cursor > start) ranges += start until cursor
        }
    }
    return ranges
}

internal fun balancedChunkRanges(
    widths: List<Float>,
    available: Float,
    maxLines: Int,
    breakAfter: List<Boolean> = emptyList()
): List<IntRange> {
    if (widths.isEmpty() || maxLines <= 0) return emptyList()
    if (widths.size == 1 || available <= 0f) return listOf(widths.indices)
    val greedy = ArrayList<IntRange>()
    var start = 0
    var width = 0f
    widths.forEachIndexed { index, item ->
        if (index > start && width + item > available) {
            greedy += start until index
            start = index
            width = 0f
        }
        width += item
    }
    greedy += start until widths.size
    val lineCount = greedy.size.coerceAtMost(maxLines)
    if (lineCount <= 1) return listOf(widths.indices)
    val cappedGreedy = if (greedy.size <= maxLines) greedy else ArrayList<IntRange>(maxLines).apply {
        addAll(greedy.take(maxLines - 1))
        add(greedy[maxLines - 1].first until widths.size)
    }

    val prefix = FloatArray(widths.size + 1)
    widths.indices.forEach { index -> prefix[index + 1] = prefix[index] + widths[index] }
    val target = prefix.last() / lineCount
    // A line that ends at clause punctuation reads as a finished phrase, so
    // ending there is discounted by a fraction of the squared target width.
    // The line count is already minimal and every line must still fit, so
    // the discount only reorders breaks within the same compact layout.
    val breakBonus = if (target > 0f) {
        PUNCTUATION_BREAK_BONUS_FRACTION * target * target
    } else {
        0f
    }
    val infinity = Float.POSITIVE_INFINITY
    val costs = Array(lineCount + 1) { FloatArray(widths.size + 1) { infinity } }
    val previous = Array(lineCount + 1) { IntArray(widths.size + 1) { -1 } }
    costs[0][0] = 0f
    for (line in 1..lineCount) {
        for (end in line..widths.size) {
            for (candidate in line - 1 until end) {
                val lineWidth = prefix[end] - prefix[candidate]
                val allowOverflow = line == lineCount && end == widths.size && greedy.size > maxLines
                if (lineWidth > available && !allowOverflow) continue
                val previousCost = costs[line - 1][candidate]
                if (!previousCost.isFinite()) continue
                val delta = lineWidth - target
                val bonus = if (breakBonus > 0f && line < lineCount &&
                    breakAfter.getOrElse(end - 1) { false }
                ) {
                    breakBonus
                } else {
                    0f
                }
                val cost = previousCost + delta * delta - bonus
                if (cost < costs[line][end]) {
                    costs[line][end] = cost
                    previous[line][end] = candidate
                }
            }
        }
    }
    if (previous[lineCount][widths.size] < 0) return cappedGreedy
    val result = ArrayList<IntRange>(lineCount)
    var line = lineCount
    var end = widths.size
    while (line > 0) {
        val candidate = previous[line][end]
        result += candidate until end
        end = candidate
        line--
    }
    result.reverse()
    return result
}

/** Writing-system line-break classes used by producers and tests. */
internal fun aodPunctuationAttachToPrevious(codePoint: Int): Boolean =
    codePoint.toChar() in ",.;:!?…，。！？：；、)]}」』】》〉》”’"

/**
 * Fraction of the squared balanced-line target discounted for ending a line
 * at clause punctuation. Large enough to prefer a phrase boundary over a
 * near-equal arbitrary split, small enough that a badly ragged phrase break
 * still loses to a balanced one.
 */
internal const val PUNCTUATION_BREAK_BONUS_FRACTION = 0.2f

/**
 * Whether [text] ends at a clause boundary that reads naturally as a line
 * break: sentence or clause punctuation, ignoring trailing closers. Uses the
 * same writing-system classes as the punctuation-attachment rules above.
 */
internal fun endsWithClausePunctuation(text: String): Boolean {
    var end = text.length
    while (end > 0 && (text[end - 1].isWhitespace() || text[end - 1] in "\"'’”«»()]}」』】》〉")) end--
    if (end <= 0) return false
    return text[end - 1] in ",.;:!?…，。！？：；、"
}

internal fun aodPunctuationAttachToNext(codePoint: Int): Boolean =
    codePoint.toChar() in "([{「『【《〈“‘"

internal fun legacyWordLineRanges(
    wordWidths: List<Float>,
    gapAfters: List<Float>,
    available: Float,
    maxLines: Int
): List<IntRange> {
    if (wordWidths.isEmpty() || wordWidths.size != gapAfters.size || maxLines <= 0) return emptyList()
    val lines = ArrayList<IntRange>(maxLines)
    var start = 0
    var currentWidth = 0f
    wordWidths.forEachIndexed { index, wordWidth ->
        if (index > start && currentWidth + wordWidth > available && lines.size < maxLines - 1) {
            lines += start until index
            start = index
            currentWidth = 0f
        }
        currentWidth += wordWidth + gapAfters[index]
    }
    lines += start until wordWidths.size
    return lines
}

internal fun legacyAttachedWordLineRanges(
    words: List<AodCanvasWord>,
    wordWidths: List<Float>,
    gapAfters: List<Float>,
    available: Float,
    maxLines: Int
): List<IntRange> {
    if (words.size != wordWidths.size || words.size != gapAfters.size) return emptyList()
    val chunks = attachedWordRanges(words)
    if (chunks.isEmpty()) return emptyList()
    val chunkWidths = chunks.map { range ->
        range.sumOf { index -> (wordWidths[index] + gapAfters[index]).toDouble() }.toFloat() -
            gapAfters[range.last]
    }
    val chunkGaps = chunks.map { range -> gapAfters[range.last] }
    return legacyWordLineRanges(chunkWidths, chunkGaps, available, maxLines).map { line ->
        chunks[line.first].first..chunks[line.last].last
    }
}

internal fun secondaryTokens(text: String): List<String> =
    text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

internal data class SecondaryTimedSegment(
    val text: String,
    val width: Float,
    val gapAfter: Float,
    val startMs: Long,
    val endMs: Long
)

internal fun secondaryTimedLineRanges(
    segments: List<SecondaryTimedSegment>,
    available: Float,
    maxLines: Int
): List<IntRange> = balancedChunkRanges(
    segments.map { it.width + it.gapAfter },
    available,
    maxLines,
    segments.map { endsWithClausePunctuation(it.text) }
)

internal fun secondaryTimedVisualRanges(
    segments: List<SecondaryTimedSegment>,
    available: Float,
    maxLines: Int,
    wrap: Boolean
): List<IntRange> = when {
    segments.isEmpty() || maxLines <= 0 -> emptyList()
    !wrap -> listOf(segments.indices)
    else -> secondaryTimedLineRanges(segments, available, maxLines)
}

internal fun timedRomanizedWordIndexes(words: List<AodCanvasWord>): List<Int> =
    words.indices.filter { words[it].romanized.isNotBlank() }

internal fun secondaryTimedProgress(positionMs: Long, startMs: Long, endMs: Long): Float =
    timedWordProgress(positionMs, startMs, endMs)

internal fun timedWordProgress(positionMs: Long, startMs: Long, endMs: Long): Float = when {
    endMs <= startMs -> if (positionMs >= endMs) 1f else 0f
    positionMs <= startMs -> 0f
    positionMs >= endMs -> 1f
    else -> (positionMs - startMs).toFloat() / (endMs - startMs).toFloat()
}

internal fun timedWordDrawX(
    lineStartX: Float,
    lineWidth: Float,
    precedingWidth: Float,
    wordWidth: Float,
    direction: AodTextDirection
): Float = if (direction == AodTextDirection.RTL) {
    lineStartX + lineWidth - precedingWidth - wordWidth
} else {
    lineStartX + precedingWidth
}

internal data class GradientSweepZone(val start: Float, val end: Float)

internal fun gradientSweepZone(
    progress: Float,
    extent: Float,
    bandFraction: Float = 0.4f,
    direction: AodTextDirection = AodTextDirection.LTR
): GradientSweepZone {
    val safeExtent = extent.coerceAtLeast(0f)
    val band = (safeExtent * bandFraction.coerceIn(0.1f, 1f)).coerceAtLeast(1f)
    val value = progress.coerceIn(0f, 1f)
    val start = if (direction == AodTextDirection.RTL) {
        safeExtent - (safeExtent + band) * value
    } else {
        -band + (safeExtent + band) * value
    }
    return GradientSweepZone(start, start + band)
}

internal fun balancedTokenLineTexts(
    tokens: List<String>,
    tokenWidths: List<Float>,
    spaceWidth: Float,
    available: Float,
    maxLines: Int
): List<String> {
    if (tokens.isEmpty() || tokens.size != tokenWidths.size) return emptyList()
    val effectiveWidths = tokenWidths.map { it + spaceWidth }
    return balancedChunkRanges(
        effectiveWidths,
        available + spaceWidth,
        maxLines,
        tokens.map(::endsWithClausePunctuation)
    ).map { range -> range.joinToString(" ") { tokens[it] } }
}

internal fun joinedRomanizedWords(words: List<Pair<String, Boolean>>): String = buildString {
    words.forEachIndexed { index, (text, boundaryAfter) ->
        if (text.isBlank()) return@forEachIndexed
        append(text)
        if (boundaryAfter && words.drop(index + 1).any { it.first.isNotBlank() }) append(' ')
    }
}

/** Static credits and song info wrap independently of lyric overflow and line limits. */
internal fun staticTextLineRanges(text: String, fitCharacters: (String) -> Int): List<IntRange> {
    val lines = ArrayList<IntRange>()
    var cursor = 0
    while (cursor < text.length) {
        val paragraphEnd = text.indexOf('\n', cursor).let { if (it < 0) text.length else it }
        while (cursor < paragraphEnd) {
            while (cursor < paragraphEnd && text[cursor].isWhitespace()) cursor++
            if (cursor == paragraphEnd) break
            val remaining = text.substring(cursor, paragraphEnd)
            var count = fitCharacters(remaining).coerceIn(1, remaining.length)
            if (count < remaining.length) {
                val space = (count downTo 1).firstOrNull { remaining[it].isWhitespace() } ?: -1
                if (space > 0) count = space
                if (Character.isHighSurrogate(remaining[count - 1]) &&
                    Character.isLowSurrogate(remaining[count])) count = if (count == 1) 2 else count - 1
            }
            var end = cursor + count
            while (end > cursor && text[end - 1].isWhitespace()) end--
            if (end > cursor) lines.add(cursor until end)
            cursor += count
        }
        cursor = paragraphEnd + 1
    }
    return lines
}

internal fun rubyReservation(baseTextSizePx: Float, rubyAscent: Float): Float =
    -rubyAscent + baseTextSizePx * 0.12f

internal fun rubySpanGeometry(
    baseX: Float,
    baseWidth: Float,
    rubyWidth: Float
): RubySpanGeometry {
    val spanWidth = max(baseWidth, rubyWidth)
    val spanX = baseX - (spanWidth - baseWidth) / 2f
    return RubySpanGeometry(
        spanX = spanX,
        spanWidth = spanWidth,
        baseX = baseX,
        baseWidth = baseWidth,
        extraWidth = 0f,
        rubyCenterX = baseX + baseWidth / 2f
    )
}

internal fun rubyTopShift(rubyClipTop: Float, logicalPadTop: Float): Float =
    max(0f, logicalPadTop - rubyClipTop)

internal fun metadataLayoutBounds(
    anchor: String,
    height: Float,
    logicalPadTop: Float,
    logicalPadBottom: Float,
    metadataAscent: Float,
    metadataDescent: Float,
    gap: Float,
    extraLineHeight: Float = 0f
): MetadataLayoutBounds {
    val metadataBaseline = if (anchor == "bottom") {
        height - logicalPadBottom - metadataDescent - extraLineHeight
    } else {
        logicalPadTop - metadataAscent
    }
    return if (anchor == "bottom") {
        MetadataLayoutBounds(metadataBaseline, logicalPadTop, metadataBaseline + metadataAscent - gap)
    } else {
        MetadataLayoutBounds(metadataBaseline, metadataBaseline + metadataDescent + extraLineHeight + gap, height - logicalPadBottom)
    }
}

/**
 * Baseline offsets for a stack of lines that may carry different font sizes, the way document
 * layout builds a line box from the runs it actually holds: every line advances by its own
 * descent plus the next line's ascent. Stepping by one uniform box sized by the largest line —
 * what a single-size stack does — instead pushes a small line down by the big line's leading
 * and leaves a gap that reads as two separate blocks.
 *
 * Offsets are relative to the first line's baseline. A uniform stack reproduces the single-size
 * result exactly, so mixed-size support costs nothing when every line shares one size.
 */
internal fun mixedSizeLineBaselineOffsets(
    ascents: FloatArray,
    descents: FloatArray,
    gap: Float = 0f
): FloatArray {
    val count = minOf(ascents.size, descents.size)
    val offsets = FloatArray(count)
    for (index in 1 until count) {
        // Ascents are negative (distance above the baseline), so the step is the previous
        // line's descent minus the next line's ascent.
        offsets[index] = offsets[index - 1] + descents[index - 1] + gap - ascents[index]
    }
    return offsets
}

/** Total stack height for [offsets]: from the first line's ascent to the last line's descent. */
internal fun mixedSizeLineStackHeight(
    offsets: FloatArray,
    ascents: FloatArray,
    descents: FloatArray
): Float {
    val count = minOf(offsets.size, ascents.size, descents.size)
    if (count == 0) return 0f
    return offsets[count - 1] + descents[count - 1] - ascents[0]
}

internal fun originalLineBaseline(
    rowBaseline: Float,
    lineIndex: Int,
    lineHeight: Float,
    precedingRuby: Float,
    rubyHeight: Float,
    lineGap: Float = 0f
): Float = rowBaseline + lineIndex * lineHeight + precedingRuby + rubyHeight +
    lineIndex * lineGap

internal fun originalRowHeight(
    lineHeight: Float,
    lineCount: Int,
    rubyHeight: Float,
    lineGap: Float = 0f
): Float = lineHeight * lineCount + rubyHeight + (lineCount - 1).coerceAtLeast(0) * lineGap

internal fun safeSecondaryLineHeight(ascent: Float, descent: Float, bottom: Float): Float =
    descent - ascent + max(0f, bottom - descent)

internal fun rubyDrawCenterX(lineStartX: Float, rubyCenterX: Float): Float =
    lineStartX + rubyCenterX

internal fun rubyClipTop(baseBaseline: Float, baseAscent: Float, rubyHeight: Float): Float =
    baseBaseline + baseAscent - rubyHeight

internal fun edgeSafeAlignedStart(
    canvasWidth: Float,
    paddingLeft: Float,
    paddingRight: Float,
    visualLeft: Float,
    visualRight: Float,
    alignment: String,
    safetyInset: Float = 0f
): Float {
    val leftEdge = paddingLeft + safetyInset
    val rightEdge = canvasWidth - paddingRight - safetyInset
    return when (alignment) {
        "end" -> rightEdge - visualRight
        "center" -> (leftEdge + rightEdge - visualLeft - visualRight) / 2f
        else -> leftEdge - visualLeft
    }
}

internal fun sharedBlockClipBottom(progress: Float, top: Float, bottom: Float): Float =
    top + (bottom - top).coerceAtLeast(0f) * progress.coerceIn(0f, 1f)

/**
 * Free-anchor shift for a laid-out row span. Null bias and overfull spans
 * return zero, so legacy placement is preserved exactly. The result is
 * clamped to keep the whole span inside the padded bounds.
 */
internal fun resolveVerticalBiasShift(
    spanTop: Float,
    spanBottom: Float,
    topBound: Float,
    bottomBound: Float,
    bias: Float?
): Float {
    if (bias == null || !bias.isFinite()) return 0f
    val free = (bottomBound - topBound) - (spanBottom - spanTop)
    if (free <= 0f) return 0f
    return (free * (bias.coerceIn(0f, 1f) - 0.5f))
        .coerceIn(topBound - spanTop, bottomBound - spanBottom)
}

/**
 * Visual section order by slot: lines present in the previous build keep
 * their slot, so a continuing line never moves between sections; newcomers
 * inherit vacated slots in current-list order, so a replacement takes the
 * exiting line's position instead of appending below. A full swap (nothing
 * continues) keeps current order. At most two sections exist.
 */
internal fun assignDuetSlots(
    current: List<DuetSectionId>,
    previous: List<DuetSectionId>
): List<DuetSectionId> {
    if (current.size <= 1) return current
    val previousSlot = HashMap<DuetSectionId, Int>(previous.size)
    previous.forEachIndexed { index, id -> previousSlot.putIfAbsent(id, index) }
    val taken = BooleanArray(current.size)
    val slotted = arrayOfNulls<DuetSectionId>(current.size)
    for (index in current.indices) {
        val id = current[index]
        val slot = previousSlot[id]
        if (slot != null && slot < slotted.size && slotted[slot] == null) {
            slotted[slot] = id
            taken[index] = true
        }
    }
    var free = 0
    for (index in current.indices) {
        if (taken[index]) continue
        while (free < slotted.size && slotted[free] != null) free++
        if (free < slotted.size) {
            slotted[free] = current[index]
            free++
        }
    }
    return slotted.filterNotNull()
}

/**
 * Visual block indices whose first sung word still lies ahead of the playhead:
 * prerender placeholders that reserve layout, shrink, and slot space but stay
 * invisible until their window starts. Solo scenes never defer.
 */
internal fun deferredDuetBlockIndices(
    blockStartMs: List<Long>,
    positionMs: Long
): Set<Int> =
    if (blockStartMs.size <= 1) {
        emptySet()
    } else {
        blockStartMs.indices.filter { blockStartMs[it] > positionMs }.toSet()
    }

/**
 * Frozen range owning most of [offset]. Word segmentations flap across
 * publications for the same text, so strict containment would abort the
 * freeze on every resegmentation; majority overlap keeps every word placed
 * and the sentence shape frozen.
 */
internal fun majorityRangeIndex(ranges: List<IntRange>, offset: IntRange): Int {
    var best = 0
    var bestOverlap = Int.MIN_VALUE
    for (index in ranges.indices) {
        val overlap = minOf(offset.last, ranges[index].last) -
            maxOf(offset.first, ranges[index].first) + 1
        if (overlap > bestOverlap) {
            bestOverlap = overlap
            best = index
        }
    }
    return best
}

/**
 * Secondary-row cap for one lyric section: landscape anchored sections
 * (duets and chain solos) keep one pinyin/translation line each so the pair
 * fits without shrinking the survivor; fresh solos and portrait keep legacy
 * multi-line secondaries.
 */
internal fun duetSecondaryLineCap(anchored: Boolean, sideStep: Boolean): Int =
    if (anchored && sideStep) 1 else AodLyricCanvasView.MAX_SECONDARY_LINES

/**
 * Usable frozen breaks for [text], or null when the cache misses or the
 * ranges do not cover the text. Ranges may leave a one-character separator
 * (the authored space between wrapped words) uncited between lines; every
 * other character must be covered exactly once.
 */
internal fun validFrozenWrap(cached: FrozenLineWrap?, text: String): List<IntRange>? {
    if (cached == null || cached.textLength != text.length || cached.ranges.isEmpty()) return null
    var cursor = 0
    for (range in cached.ranges) {
        if (range.isEmpty() || range.first < cursor || range.last >= text.length) return null
        if (range.first - cursor > 1) return null
        cursor = range.last + 1
    }
    if (cursor != text.length && cursor + 1 != text.length) return null
    return cached.ranges
}

/** Frozen breaks derived from laid-out lines, or null when any line lacks offsets. */
internal fun frozenRangesFrom(
    lineBounds: List<Pair<Int?, Int?>>,
    text: String
): FrozenLineWrap? {
    if (text.isEmpty()) return null
    val ranges = ArrayList<IntRange>(lineBounds.size)
    for ((start, end) in lineBounds) {
        if (start == null || end == null || end <= start) return null
        ranges += IntRange(start, end - 1)
    }
    return validFrozenWrap(FrozenLineWrap(text.length, ranges), text)?.let {
        FrozenLineWrap(text.length, it)
    }
}

/**
 * Minimum visual lines needed to lay out unit widths within [available]:
 * greedy packing of indivisible units. Contiguous fixed-width units pack
 * optimally greedily, so this is the true minimum for a chunk sequence.
 */
internal fun minimalLineCount(widths: List<Float>, available: Float): Int {
    if (widths.isEmpty() || available <= 0f) return widths.size.coerceAtLeast(1)
    var count = 1
    var width = 0f
    for (item in widths) {
        if (width > 0f && width + item > available) {
            count++
            width = item
        } else {
            width += item
        }
    }
    return count
}

/**
 * Whether frozen breaks are still the minimal wrap under the current
 * geometry: each frozen line measured at its current width, packed greedily.
 * Fewer packed lines than frozen lines means the freeze came from a smaller
 * frame (pre-layout, portrait step, metadata-present area) and must be
 * repaired once instead of locking a bloated wrap in forever.
 */
internal fun frozenWrapIsMinimal(
    ranges: List<IntRange>,
    measureLine: (IntRange) -> Float,
    gap: Float,
    available: Float
): Boolean {
    if (ranges.isEmpty()) return true
    val widths = ranges.map(measureLine)
    if (widths.any { it > available }) return false
    var count = 1
    var width = 0f
    widths.forEachIndexed { index, item ->
        val effective = if (index == 0) item else item + gap
        if (width > 0f && width + effective > available) {
            count++
            width = item
        } else {
            width += effective
        }
    }
    return count >= ranges.size
}

/**
 * Alignment-aware horizontal pivot for one section's draw-scale transform.
 * Scaling around the same reference `alignedStart` positions text with
 * preserves the section's alignment after the shrink: START keeps its
 * physical left edge, END its physical right edge, CENTER its drawn
 * center. A center pivot on a start-aligned section would inset the left
 * edge by (1 - scale) * width / 2 — the one-sided gap.
 */
internal fun resolveDuetSectionPivotX(
    alignment: AodLyricCanvasView.Alignment,
    extentLeft: Float,
    extentRight: Float
): Float = when (alignment) {
    AodLyricCanvasView.Alignment.START -> extentLeft
    AodLyricCanvasView.Alignment.END -> extentRight
    AodLyricCanvasView.Alignment.CENTER -> (extentLeft + extentRight) / 2f
}

internal fun resolveDuetTransitionPasses(
    exitIds: List<DuetSectionId>,
    enterIds: List<DuetSectionId>,
    exitLineCounts: List<Int> = emptyList(),
    enterLineCounts: List<Int> = emptyList()
): DuetTransitionPasses {
    val exitSet = exitIds.toSet()
    val enterSet = enterIds.toSet()
    // A continuing section whose wrapped-line count changed re-presented
    // (e.g. the unwrap-on-floor upgrade at a duet join). Survivor-once
    // would swap it instantly; instead it crossfades — drawn fading out in
    // the exit pass and fading in with the enter pass. Without line-count
    // inputs the classification falls back to pure section identity.
    val continuing = buildSet {
        enterIds.forEachIndexed { enterIndex, id ->
            if (id !in exitSet) return@forEachIndexed
            val exitIndex = exitIds.indexOf(id)
            val presentationChanged = exitLineCounts.getOrNull(exitIndex) != null &&
                enterLineCounts.getOrNull(enterIndex) != null &&
                exitLineCounts[exitIndex] != enterLineCounts[enterIndex]
            if (!presentationChanged) add(id)
        }
    }
    return DuetTransitionPasses(
        continuingEnterBlocks = enterIds.indices.filter { enterIds[it] in continuing }.toSet(),
        departingExitBlocks = exitIds.indices.filter { exitIds[it] !in continuing }.toSet(),
        arrivingEnterBlocks = enterIds.indices.filter { enterIds[it] !in continuing }.toSet()
    )
}

/** Floor for shrink-to-fit: below half size the canvas clips instead. */
internal const val MIN_OVERFLOW_SHRINK_SCALE = 0.5f

/**
 * Unwrap-on-floor tolerance: the single-line presentation must come within
 * this much of the wrapped scale to replace it, so wide lines that would
 * unwrap into a far tinier single line stay wrapped while genuinely shrunk
 * sections upgrade to the cleaner one-line form.
 */
internal const val UNWRAP_SCALE_TOLERANCE = 0.15f

/**
 * Whether the unwrapped single-line presentation replaces the shrunk
 * wrapped one.
 */
internal fun shouldUnwrapShrunkSection(
    wrappedScale: Float,
    singleLineScale: Float,
    tolerance: Float = UNWRAP_SCALE_TOLERANCE
): Boolean =
    wrappedScale.isFinite() && singleLineScale.isFinite() &&
        singleLineScale + tolerance >= wrappedScale

/**
 * Exact fit for one-line presentation from drawn (ink) extents — the same
 * bounds drawing uses, so a wide single line shrinks instead of clipping.
 * Unusable inputs contribute 1f: no NaN or zero transform.
 */
internal fun resolveVisualWidthFitScale(
    widestDrawnWidth: Float,
    availableWidth: Float
): Float = when {
    !widestDrawnWidth.isFinite() || !availableWidth.isFinite() ||
        widestDrawnWidth <= 0f || availableWidth <= 0f -> 1f
    widestDrawnWidth <= availableWidth -> 1f
    else -> availableWidth / widestDrawnWidth
}

/**
 * Low absolute floor for the shared duet fit: below this the canvas clips,
 * but a clipped section reads worse than any small scale, so the shared
 * fit stays exact far below the solo shrink floor.
 */
internal const val MIN_SHARED_DUET_SCALE = 0.3f

/**
 * Shared fit for the combined duet stack: full size when it fits, the exact
 * ratio otherwise — floored only at the deep absolute minimum, because a
 * floored overflow clips a section's bottom rows mid-draw.
 */
internal fun resolveSharedDuetScale(
    combinedHeight: Float,
    areaHeight: Float
): Float {
    if (!combinedHeight.isFinite() || !areaHeight.isFinite()) return 1f
    if (combinedHeight <= 0f || areaHeight <= 0f) return 1f
    if (combinedHeight <= areaHeight) return 1f
    return (areaHeight / combinedHeight)
        .coerceIn(MIN_SHARED_DUET_SCALE.coerceIn(0f, 1f), 1f)
}

/** Drawn-space anchor tolerance: within this, a stored top equals the
 * chained position and the anchor holds; outside it, the survivor's height
 * changed after the anchor was committed and the dependent re-chains. */
internal const val ANCHOR_CONSISTENCY_PX = 2f

/**
 * Uniform lyric text scale so an overfull stack fits its area. Returns 1
 * when the stack fits or the inputs are unusable; otherwise the exact fit
 * ratio clamped to the readable floor.
 */
internal fun resolveOverflowShrinkScale(
    totalHeight: Float,
    availableHeight: Float,
    minScale: Float = MIN_OVERFLOW_SHRINK_SCALE
): Float {
    if (!totalHeight.isFinite() || !availableHeight.isFinite()) return 1f
    if (totalHeight <= 0f || availableHeight <= 0f) return 1f
    if (totalHeight <= availableHeight) return 1f
    return (availableHeight / totalHeight).coerceIn(minScale.coerceIn(0f, 1f), 1f)
}

internal fun shouldRecenterAfterDuet(wasDuet: Boolean, sectionCount: Int): Boolean =
    wasDuet && sectionCount == 1

/**
 * Shift that keeps a laid-out lyric block inside its area. A fitting block
 * never moves. An overfull block pins its top and clips at the bottom, so
 * the current line stays visible; a fitting overhang re-pins to the nearest
 * edge instead of running off-screen.
 */
internal fun resolveBlockClampShift(
    spanTop: Float,
    spanBottom: Float,
    areaTop: Float,
    areaBottom: Float
): Float {
    if (!spanTop.isFinite() || !spanBottom.isFinite() ||
        !areaTop.isFinite() || !areaBottom.isFinite()
    ) return 0f
    if (spanBottom <= spanTop || areaBottom <= areaTop) return 0f
    if (spanBottom - spanTop > areaBottom - areaTop) return areaTop - spanTop
    if (spanTop < areaTop) return areaTop - spanTop
    if (spanBottom > areaBottom) return areaBottom - spanBottom
    return 0f
}

/**
 * Whether a layout pass may commit episode state (anchors, order, scale,
 * generation). Blank gap/hidden snapshots, degenerate placeholder timings,
 * and pre-layout zero-size frames still clear the screen, but they must not
 * wipe the episode: the next real build would otherwise re-place and
 * re-settle everything, reading as a resize on every gap. Placeholder
 * snapshots carry the real generation with an empty timing window, so the
 * window check (not the generation) tells them apart.
 */
internal fun shouldCommitLayoutState(
    hasLyricRows: Boolean,
    frameUsable: Boolean,
    timingValid: Boolean
): Boolean = hasLyricRows && frameUsable && timingValid

/**
 * Duet slot tops for one layout pass, in lyric-area coordinates. Sections
 * the canvas already shows keep their exact tops, so a joining, leaving, or
 * changing partner never moves the survivor; newcomers stack adjacently
 * above or below their nearest placed neighbor, keeping the sections
 * connected instead of spread across the frame. With no anchor at all (full
 * swap) the block centers on the last known center so the motion is minimal.
 * Consumed heights include each section's leading gap, matching the row
 * stacking loop exactly.
 */
internal fun placeDuetSectionTops(
    order: List<DuetSectionId>,
    consumed: Map<DuetSectionId, Float>,
    areaCenter: Float,
    lastTops: Map<DuetSectionId, Float>,
    lastBlockCenter: Float?
): Map<DuetSectionId, Float> {
    if (order.isEmpty()) return emptyMap()
    val result = LinkedHashMap<DuetSectionId, Float>()
    for (id in order) {
        lastTops[id]?.let { result[id] = it }
    }
    if (result.size == order.size) return result
    val unplaced = order.filter { it !in result }.toMutableList()
    var progressed = true
    while (unplaced.isNotEmpty() && progressed) {
        progressed = false
        val iterator = unplaced.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            val index = order.indexOf(id)
            val previous = order.subList(0, index).lastOrNull { it in result }
            if (previous != null) {
                result[id] = result.getValue(previous) + (consumed[previous] ?: 0f)
                iterator.remove()
                progressed = true
                continue
            }
            val next = order.subList(index + 1, order.size).firstOrNull { it in result }
            if (next != null) {
                result[id] = result.getValue(next) - (consumed[id] ?: 0f)
                iterator.remove()
                progressed = true
            }
        }
    }
    if (unplaced.isNotEmpty()) {
        val total = order.sumOf { (consumed[it] ?: 0f).toDouble() }.toFloat()
        var cursor = (lastBlockCenter ?: areaCenter) - total / 2f
        for (id in order) {
            result[id] = cursor
            cursor += consumed[id] ?: 0f
        }
    }
    return result
}
