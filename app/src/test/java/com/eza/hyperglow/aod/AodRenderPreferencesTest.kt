package com.eza.hyperglow.aod

import com.eza.hyperglow.customization.normalizePauseLingerMs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AodRenderPreferencesTest {
    @Test
    fun storedAutoValuesMigrateToConcreteDefaults() {
        assertEquals("Main only", normalizeAodSecondary("auto"))
        assertEquals("Wrap", normalizeAodOverflow("Scroll with lyric"))
        assertEquals("hide", normalizeAodMetadataVisible("auto"))
        assertEquals("top", normalizeAodMetadataAnchor("fixed"))
        assertEquals("Medium", normalizeAodWeight("auto"))
        assertEquals("normal", normalizeAodTextSize("auto"))
        assertEquals("spotify", normalizeAodFontFamily("auto"))
        assertEquals("noto", normalizeAodFontFamily("noto"))
        assertEquals("show", normalizeAodMetadataVisible("show"))
        assertEquals("Off", normalizeAodGlow("auto"))
        assertEquals("On", normalizeAodGlow("Word only"))
        assertEquals("On", normalizeAodGlow("Subtle line"))
    }

    @Test
    fun legacyAnimationNamesMigrateToGradient() {
        assertEquals("Gradient", normalizeAodAnimation("Spotlight word"))
        assertEquals("Gradient", normalizeAodAnimation("Karaoke fill"))
        assertEquals("Minimal", normalizeAodAnimation("Minimal"))
    }

    @Test
    fun burnInControlsNormalizeToBoundedPatternsAndIntervals() {
        assertEquals("static_bottom", normalizeAodBurnInPattern("unknown"))
        assertEquals("static_top", normalizeAodBurnInPattern("static_top"))
        assertEquals("static_bottom", normalizeAodBurnInPattern("static_bottom"))
        assertEquals("six_zone", normalizeAodBurnInPattern("six_zone"))
        assertEquals("four_corner", normalizeAodBurnInPattern("four_corner"))
        assertEquals("vertical_swap", normalizeAodBurnInPattern("vertical_swap"))
        assertEquals(30_000L, normalizeAodBurnInInterval(1L))
        assertEquals(60_000L, normalizeAodBurnInInterval(60_000L))
        assertEquals(120_000L, normalizeAodBurnInInterval(150_000L))
        assertEquals(300_000L, normalizeAodBurnInInterval(Long.MAX_VALUE))
    }

    @Test
    fun canvasAnchorNormalizesToUnitRange() {
        assertEquals(0.5f, normalizeAodCanvasAnchor(0.5f), 0f)
        assertEquals(0f, normalizeAodCanvasAnchor(0f), 0f)
        assertEquals(1f, normalizeAodCanvasAnchor(1f), 0f)
        assertEquals(0.5f, normalizeAodCanvasAnchor(-0.1f), 0f)
        assertEquals(0.5f, normalizeAodCanvasAnchor(1.1f), 0f)
        assertEquals(0.5f, normalizeAodCanvasAnchor(Float.NaN), 0f)
    }

    @Test
    fun landscapeFieldsNormalizeToBounds() {
        assertEquals(0.5f, normalizeAodCanvasAnchor(0.5f), 0f)
        assertEquals(AOD_ROTATION_MODE_PORTRAIT, normalizeAodRotationMode(null))
        assertEquals(AOD_ROTATION_MODE_PORTRAIT, normalizeAodRotationMode("unknown"))
        assertEquals(AOD_ROTATION_MODE_LANDSCAPE, normalizeAodRotationMode("landscape"))
        assertEquals(AOD_ROTATION_MODE_AUTO, normalizeAodRotationMode("auto"))
        assertEquals(1f, normalizeAodLandscapeTextScale(1f), 0f)
        assertEquals(2f, normalizeAodLandscapeTextScale(99f), 0f)
        assertEquals(0.5f, normalizeAodLandscapeTextScale(0f), 0f)
        assertEquals(1f, normalizeAodLandscapeTextScale(Float.NaN), 0f)
        assertEquals(8, normalizeAodCanvasPaddingDp(8))
        assertEquals(0, normalizeAodCanvasPaddingDp(-4))
        assertEquals(64, normalizeAodCanvasPaddingDp(99))
        assertEquals(2f, normalizeAodCanvasPaddingPercent(2f), 0f)
        assertEquals(0f, normalizeAodCanvasPaddingPercent(-4f), 0f)
        assertEquals(20f, normalizeAodCanvasPaddingPercent(99f), 0f)
        assertEquals(2f, normalizeAodCanvasPaddingPercent(Float.NaN), 0f)
        assertEquals(2f, legacyPaddingDpToPercent(8), 0f)
        assertEquals(0f, legacyPaddingDpToPercent(0), 0f)
    }

    @Test
    fun rotationSettleAllowsOnlyClosedDurations() {
        assertEquals(0L, normalizeAodRotationSettleMs(0L))
        assertEquals(500L, normalizeAodRotationSettleMs(500L))
        assertEquals(1_000L, normalizeAodRotationSettleMs(1_000L))
        assertEquals(2_000L, normalizeAodRotationSettleMs(2_000L))
        assertEquals(5_000L, normalizeAodRotationSettleMs(5_000L))
        assertEquals(10_000L, normalizeAodRotationSettleMs(10_000L))
        assertEquals(1_000L, normalizeAodRotationSettleMs(750L))
    }

    @Test
    fun pauseLingerAllowsOnlyClosedSharedDurations() {
        assertEquals(-1L, normalizePauseLingerMs(-1L))
        assertEquals(0L, normalizePauseLingerMs(0L))
        assertEquals(5_000L, normalizePauseLingerMs(5_000L))
        assertEquals(10_000L, normalizePauseLingerMs(10_000L))
        assertEquals(30_000L, normalizePauseLingerMs(30_000L))
        assertEquals(5_000L, normalizePauseLingerMs(1_000L))
    }

    @Test
    fun keepAwakeDurationAllowsOnlyOfferedSessionLengths() {
        assertEquals(-1L, normalizeKeepAwakeDurationMs(-1L))
        assertEquals(300_000L, normalizeKeepAwakeDurationMs(300_000L))
        assertEquals(600_000L, normalizeKeepAwakeDurationMs(600_000L))
        assertEquals(1_800_000L, normalizeKeepAwakeDurationMs(1_800_000L))
        assertEquals(3_600_000L, normalizeKeepAwakeDurationMs(3_600_000L))
        assertEquals(7_200_000L, normalizeKeepAwakeDurationMs(7_200_000L))
        assertEquals(-1L, normalizeKeepAwakeDurationMs(0L))
        assertEquals(-1L, normalizeKeepAwakeDurationMs(45_000L))
    }

    @Test
    fun songInfoLayoutAllowsOnlyStackedOrSingle() {
        assertEquals("stacked", normalizeAodMetadataLayout("stacked"))
        assertEquals("single", normalizeAodMetadataLayout("single"))
        assertEquals("stacked", normalizeAodMetadataLayout(null))
        assertEquals("stacked", normalizeAodMetadataLayout("two_line"))
    }

    @Test
    fun songIntroDurationAllowsTwoToThirtySecondsOrNoLimit() {
        assertEquals(-1L, normalizeSongIntroDurationMs(-1L))
        assertEquals(-1L, normalizeSongIntroDurationMs(-100L))
        assertEquals(2_000L, normalizeSongIntroDurationMs(2_000L))
        assertEquals(12_000L, normalizeSongIntroDurationMs(12_000L))
        assertEquals(30_000L, normalizeSongIntroDurationMs(30_000L))
        assertEquals(5_000L, normalizeSongIntroDurationMs(0L))
        assertEquals(5_000L, normalizeSongIntroDurationMs(1_000L))
        assertEquals(5_000L, normalizeSongIntroDurationMs(31_000L))
    }

    @Test
    fun configDefaultsAreConcreteExceptAlignment() {
        val config = AodRenderConfig()

        assertEquals(true, config.aodEnabled)
        assertEquals(false, config.lockscreenEnabled)
        assertEquals(true, config.seamlessTransitionEnabled)
        assertEquals("auto", config.alignment)
        assertEquals("Main only", config.secondaryMode)
        assertEquals("Wrap", config.overflowMode)
        assertEquals("hide", config.metadataVisible)
        assertEquals("top", config.metadataAnchor)
        assertEquals("stacked", config.metadataLayout)
        assertEquals(5_000L, config.songIntroDurationMs)
        assertEquals("Medium", config.weight)
        assertEquals("normal", config.textSize)
        assertEquals("spotify", config.fontFamily)
        assertEquals("Gradient", config.animation)
        assertEquals("Off", config.glow)
        assertEquals(true, config.adaptiveSectioning)
        assertFalse(config.keepAwakeUnsynced)
        assertEquals(-1L, config.keepAwakeDurationMs)
        assertEquals(false, config.experimentalPositionFollowing)
        assertEquals("static_bottom", config.burnInPattern)
        assertEquals(60_000L, config.burnInIntervalMs)
        assertEquals(5_000L, config.pauseLingerMs)
        assertFalse(config.lockscreenKeepAwake)
        assertFalse(config.raiseToAod)
        assertFalse(config.suppressLockscreenEditorLongPress)
    }
}
