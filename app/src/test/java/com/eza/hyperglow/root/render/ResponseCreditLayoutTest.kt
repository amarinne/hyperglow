package com.eza.hyperglow.root.render

import com.eza.hyperglow.aod.normalizeAodTextSize
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.customization.CustomizationDocument
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.SurfaceProfile
import org.junit.Assert.*
import org.junit.Test

class ResponseCreditLayoutTest {
    @Test fun creditMatchesTheSongIntroArtistSizeOnEachSurface() {
        assertEquals("credit", normalizeAodTextSize("credit"))
        val profiles = SceneCompiler.compile(CustomizationDocument(profiles = mapOf(
            SceneCompiler.SURFACE_AOD to SurfaceProfile(
                textSize = "custom", textSizeCustom = 205, metadataArtistSizePercent = 75
            ),
            SceneCompiler.SURFACE_LOCKSCREEN to SurfaceProfile(
                textSize = "large", metadataArtistSizePercent = 60
            )
        ))).profiles
        val credit = LyricSnapshot(original = "Provider\nUploader\nMaker", textSizeMode = "credit")
        val intro = LyricSnapshot(original = "Song · Artist", metadata = "Song · Artist")

        for (surface in listOf(SceneCompiler.SURFACE_AOD, SceneCompiler.SURFACE_LOCKSCREEN)) {
            val profile = profiles.getValue(surface).copy(overflow = "Clip")
            val creditContent = credit.toAodCanvasContent(profile)
            val introContent = intro.toAodCanvasContent(profile)
            assertTrue(creditContent.isCredit)
            val artistScale = profile.metadataArtistSizePercent / 100f
            for (landscapeScale in listOf(1f, 1.25f)) {
                assertEquals(
                    introContent.primaryTextSizeSp(landscapeScale) * artistScale,
                    creditContent.primaryTextSizeSp(landscapeScale),
                    0f
                )
            }
        }
    }

    @Test fun creditTypographySurvivesSurfaceProfileOverrides() {
        val profile = SceneCompiler.compile(CustomizationDocument(profiles = mapOf(
            SceneCompiler.SURFACE_AOD to SurfaceProfile(textSize = "custom", textSizeCustom = 240,
                overflow = "Clip", lyricLineLimit = 1)
        ))).profiles.getValue(SceneCompiler.SURFACE_AOD)
        val content = LyricSnapshot(original = "provider\nuploader\nmaker", textSizeMode = "credit")
            .toAodCanvasContent(profile)
        assertTrue(content.isCredit)
        assertEquals("custom", content.textSizeMode)
        assertEquals(240, content.textSizeCustom)
        assertEquals("Wrap", content.overflowMode)
        assertEquals("Minimal", content.animationMode)
        assertFalse(content.metadataVisible)
    }

    @Test fun longIntroKeepsTheConfiguredSizeEvenInClipMode() {
        val short = LyricSnapshot(original = "Song · Artist", metadata = "Song · Artist")
            .toAodCanvasContent().copy(overflowMode = "Clip", textSizeMode = "large")
        val long = short.copy(original = "A very long song title · Many contributing artists",
            metadata = "A very long song title · Many contributing artists")
        assertEquals(short.primaryTextSizeSp(1f), long.primaryTextSizeSp(1f), 0f)
        assertEquals(originalTextSizeSp("", "Wrap", "large", 100, 1f),
            long.primaryTextSizeSp(1f), 0f)
    }

    @Test fun staticBlocksWrapAtFullSizeAndShrinkOnlyWhenTheWrappedHeightExceedsTheArea() {
        val intro = LyricSnapshot(original = "Song · Artist", metadata = "Song · Artist")
            .toAodCanvasContent()
        val credit = LyricSnapshot(original = "Writer\nProvider\nUploader\nMaker",
            textSizeMode = "credit").toAodCanvasContent()
        val heightFit = resolveSharedDuetScale(900f, 180f)
        assertTrue(heightFit < 1f)
        for (content in listOf(intro, credit)) {
            val fitsAfterWrapping = resolveSharedDuetScale(150f, 180f)
            assertEquals(1f, content.sectionFitScale(fitsAfterWrapping, 500f, 200f), 0f)
            assertEquals(heightFit, content.sectionFitScale(heightFit, 100f, 200f), 0f)
        }
        val timedLyric = intro.copy(lineStartMs = 1000L, lineEndMs = 2000L)
        assertEquals(heightFit, timedLyric.sectionFitScale(heightFit, 100f, 200f), 0f)
        assertEquals(0.4f, timedLyric.sectionFitScale(1f, 500f, 200f), 0f)
    }

    @Test fun explicitCreditRowsAreNeverFlattenedOrLimitedToThreeLines() {
        val text = "Written by: Writer\nLyrics from Spicy Lyrics\nuploaded by Uploader\nmade by Maker"
        val rows = staticTextLineRanges(text) { it.length }.map { text.substring(it) }
        assertEquals(listOf("Written by: Writer", "Lyrics from Spicy Lyrics", "uploaded by Uploader", "made by Maker"), rows)
    }

    @Test fun longNamesWrapWithinTheirOwnRowAtWordBoundaries() {
        val text = "uploaded by Long Contributor Name\nmade by Maker"
        val rows = staticTextLineRanges(text) { 18 }.map { text.substring(it) }
        assertEquals(listOf("uploaded by Long", "Contributor Name", "made by Maker"), rows)
    }

    @Test fun longSongInfoWrapsBeyondTheLyricAndSecondaryLineCaps() {
        val text = "A long song title with many words and several contributing artists"
        val rows = staticTextLineRanges(text) { 12 }.map { text.substring(it) }

        assertTrue(rows.size > 3)
        assertTrue(rows.all { it.length <= 12 })
        assertEquals(text, rows.joinToString(" "))
    }

    @Test fun creditNamesWrapAtUnicodeWordBoundaries() {
        val text = "Writer One\tWriter Two\nProvider"
        val rows = staticTextLineRanges(text) { 12 }.map { text.substring(it) }

        assertEquals(listOf("Writer One", "Writer Two", "Provider"), rows)
    }

    @Test fun narrowWrapDoesNotSplitSurrogatePairs() {
        val text = "😀😀\nMaker"
        val rows = staticTextLineRanges(text) { 1 }.map { text.substring(it) }
        assertEquals(listOf("😀", "😀", "M", "a", "k", "e", "r"), rows)
    }
}
