package com.eza.hyperglow.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LongScreenshotDragAccumulatorTest {
    @Test
    fun accumulatesUpwardDragsAcrossStepsAndCapsAtMax() {
        val drag = LongScreenshotDragAccumulator(maxScrollPx = 1_000)
        drag.onMove(100f, 10L)
        assertEquals(0, drag.scrollY)

        drag.onDown(900f, 100L)
        drag.onMove(400f, 120L)
        drag.onEnd(140L)
        assertEquals(500, drag.scrollY)

        drag.onDown(900f, 200L)
        drag.onMove(100f, 220L)
        drag.onEnd(240L)
        assertEquals(1_000, drag.scrollY)

        // New capture after idle gap resets the cap.
        drag.onDown(800f, 3_000L)
        drag.onMove(600f, 3_020L)
        assertEquals(200, drag.scrollY)
    }
}
