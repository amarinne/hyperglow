package com.eza.hyperglow.root.render

import com.eza.hyperglow.customization.CompiledSurfaceProfile
import com.eza.hyperglow.customization.DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT
import com.eza.hyperglow.root.projection.LyricSnapshot

/**
 * Snapshot-to-canvas mapping shared by both surfaces. The lockscreen card is
 * too cramped for concurrent sections, so it always maps solo: the overlap
 * stays an AOD-only presentation and lockscreen transitions, identity, and
 * collision geometry keep their single-line behavior.
 */
internal fun LyricSnapshot.toAodCanvasContent(
    profile: CompiledSurfaceProfile? = null,
    includeSecondLine: Boolean = true
): AodCanvasContent = AodCanvasContent(
    sourceRowOrdinal = sourceRowOrdinal,
    trackGeneration = trackGeneration,
    metadata = metadata,
    original = original,
    romanized = romanized,
    translated = translated,
    alignedRight = alignedRight,
    lineLevelSync = lineLevelSync,
    lineStartMs = lineStartMs,
    lineEndMs = lineEndMs,
    positionMs = positionMs,
    sampledAtElapsedMs = sampledAtElapsedMs,
    speed = speed,
    words = words.map {
        AodCanvasWord(
            it.text,
            it.romanized,
            it.startMs,
            it.endMs,
            it.boundaryAfter,
            it.sourceStart,
            it.sourceEnd
        )
    },
    ruby = if (profile?.rubyVisible == false) {
        emptyList()
    } else {
        ruby.map { AodCanvasRuby(it.start, it.end, it.reading) }
    },
    layoutGroups = layoutGroups.map {
        AodCanvasLayoutGroup(it.start, it.end, it.kind, it.keepTogether, it.confidence)
    },
    weight = profile?.weight ?: weight,
    isCredit = textSizeMode == "credit",
    textSizeMode = profile?.textSize ?: textSizeMode.takeUnless { it == "credit" } ?: "normal",
    textSizeCustom = profile?.textSizeCustom ?: textSizeCustom,
    secondaryMode = profile?.secondaryMode ?: secondaryMode,
    secondaryTextBright = profile?.secondaryTextBright ?: true,
    lyricLineLimit = profile?.lyricLineLimit ?: 3,
    animationMode = if (textSizeMode == "credit") "Minimal" else profile?.animation ?: animationMode,
    glowMode = if (textSizeMode == "credit") "Off" else profile?.glow ?: glowMode,
    motionMode = normalizeAodMotion(motionMode),
    lyricFps = profile?.lyricFps ?: 0,
    lineSyncFillMode = when (profile?.lineSyncFillMode) {
        "None",
        "Top to bottom",
        "Left to right (main only)",
        "Left to right (whole block)" -> profile.lineSyncFillMode
        "Left to right" -> "Left to right (main only)"
        else -> lineSyncFillMode
    },
    overflowMode = if (textSizeMode == "credit") "Wrap" else profile?.overflow ?: overflowMode,
    transitionMode = transitionMode,
    fontFamily = profile?.fontFamily ?: fontFamily,
    alignmentMode = profile?.alignment ?: alignmentMode,
    secondLine = if (!includeSecondLine) {
        null
    } else secondLine?.let { second ->
        AodCanvasSecondLine(
            sourceRowOrdinal = second.sourceRowOrdinal,
            text = second.text,
            romanized = second.romanized,
            translated = second.translated,
            alignedRight = second.alignedRight,
            lineStartMs = second.lineStartMs,
            lineEndMs = second.lineEndMs,
            words = second.words.map {
                AodCanvasWord(
                    it.text,
                    it.romanized,
                    it.startMs,
                    it.endMs,
                    it.boundaryAfter,
                    it.sourceStart,
                    it.sourceEnd
                )
            },
            ruby = if (profile?.rubyVisible == false) {
                emptyList()
            } else {
                second.ruby.map { AodCanvasRuby(it.start, it.end, it.reading) }
            },
            layoutGroups = second.layoutGroups.map {
                AodCanvasLayoutGroup(it.start, it.end, it.kind, it.keepTogether, it.confidence)
            }
        )
    },
    metadataVisible = textSizeMode != "credit" && (profile?.metadataVisible ?: metadataVisible),
    metadataAnchor = if ((profile?.metadataAnchor ?: metadataAnchor) == "bottom") "bottom" else "top",
    metadataLayout = (profile?.metadataLayout ?: metadataLayout).takeIf { it == "single" }
        ?: "stacked",
    metadataSizePercent = profile?.metadataSizePercent ?: 100,
    metadataArtistSizePercent = profile?.metadataArtistSizePercent
        ?: DEFAULT_SONG_INFO_ARTIST_SIZE_PERCENT,
    adaptiveSectioning = profile?.adaptiveSectioning ?: adaptiveSectioning,
    palette = profile?.palette.orEmpty()
)
