package com.eza.hyperglow.root.aod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FullscreenBurnInPolicyTest {
    @Test
    fun burnInRunsOnlyWhenFullscreenSuppressionIsActiveAttachedAndRenderable() {
        assertTrue(
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = true,
                stockContentHidden = true,
                surfaceAttached = true,
                renderable = true
            )
        )
        assertFalse(
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = false,
                stockContentHidden = true,
                surfaceAttached = true,
                renderable = true
            )
        )
        assertFalse(
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = true,
                stockContentHidden = false,
                surfaceAttached = true,
                renderable = true
            )
        )
        assertFalse(
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = true,
                stockContentHidden = true,
                surfaceAttached = false,
                renderable = true
            )
        )
        assertFalse(
            shouldRunFullscreenBurnIn(
                suppressStockAodContent = true,
                stockContentHidden = true,
                surfaceAttached = true,
                renderable = false
            )
        )
    }

    @Test
    fun intervalNormalizesDefaultsAndClampsExtremes() {
        assertEquals(FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS, resolveFullscreenBurnInIntervalMs(0L))
        assertEquals(FULLSCREEN_BURN_IN_DEFAULT_INTERVAL_MS, resolveFullscreenBurnInIntervalMs(-5_000L))
        assertEquals(FULLSCREEN_BURN_IN_MIN_INTERVAL_MS, resolveFullscreenBurnInIntervalMs(1_000L))
        assertEquals(60_000L, resolveFullscreenBurnInIntervalMs(60_000L))
        assertEquals(120_000L, resolveFullscreenBurnInIntervalMs(120_000L))
        assertEquals(FULLSCREEN_BURN_IN_MAX_INTERVAL_MS, resolveFullscreenBurnInIntervalMs(900_000L))
    }

    @Test
    fun periodicOrbitStartsCenteredMovesWithinEightPixelsAndWrapsCleanly() {
        val bounds = computeFullscreenBurnInBounds(
            overlayWidth = 1200,
            overlayHeight = 2670,
            surfacePadLeftPx = 24,
            surfacePadRightPx = 24,
            logicalPadXPx = 24,
            logicalPadYPx = 53,
            isSideOrientation = false
        )
        val first = fullscreenBurnInOffsetForStep(0, bounds)
        assertEquals(FullscreenBurnInOffset.ZERO, first)

        val visited = (0 until fullscreenBurnInStepCount()).map { step ->
            fullscreenBurnInOffsetForStep(step, bounds)
        }
        assertTrue(visited.all { abs(it.dxPx) <= FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertTrue(visited.all { abs(it.dyPx) <= FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertTrue(visited.any { it.dxPx == FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertTrue(visited.any { it.dxPx == -FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertTrue(visited.any { it.dyPx == FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertTrue(visited.any { it.dyPx == -FULLSCREEN_BURN_IN_MAX_SHIFT_PX })
        assertEquals(first, fullscreenBurnInOffsetForStep(fullscreenBurnInStepCount(), bounds))

        // Every consecutive transition moves the overlay so static strokes shift OLED subpixels.
        for (index in visited.indices) {
            val next = visited[(index + 1) % visited.size]
            assertTrue(
                "Step $index must differ from step ${index + 1}",
                visited[index] != next
            )
        }
    }

    @Test
    fun offsetsRespectTightOverlayBoundsAndZeroDimensions() {
        val tight = FullscreenBurnInBounds(
            overlayWidth = 1080,
            overlayHeight = 2400,
            slackLeftPx = 2,
            slackTopPx = 0,
            slackRightPx = 5,
            slackBottomPx = 3
        )
        for (step in 0 until fullscreenBurnInStepCount()) {
            val offset = fullscreenBurnInOffsetForStep(step, tight)
            assertTrue("dx=${offset.dxPx} out of [-2, 5]", offset.dxPx in -2..5)
            assertTrue("dy=${offset.dyPx} out of [0, 3]", offset.dyPx in 0..3)
        }

        val zeroOverlay = FullscreenBurnInBounds(0, 2400, 24, 24, 24, 24)
        for (step in 0 until fullscreenBurnInStepCount()) {
            assertEquals(FullscreenBurnInOffset.ZERO, fullscreenBurnInOffsetForStep(step, zeroOverlay))
        }
    }

    @Test
    fun sideOrientationMapsLogicalPaddingOntoPhysicalAxes() {
        val landscape = computeFullscreenBurnInBounds(
            overlayWidth = 1200,
            overlayHeight = 2670,
            surfacePadLeftPx = 20,
            surfacePadRightPx = 20,
            logicalPadXPx = 4,
            logicalPadYPx = 30,
            isSideOrientation = true
        )
        assertEquals(50, landscape.slackLeftPx)
        assertEquals(50, landscape.slackRightPx)
        assertEquals(4, landscape.slackTopPx)
        assertEquals(4, landscape.slackBottomPx)

        val peakDown = fullscreenBurnInOffsetForStep(4, landscape)
        assertEquals(0, peakDown.dxPx)
        assertEquals(4, peakDown.dyPx)
    }
}
