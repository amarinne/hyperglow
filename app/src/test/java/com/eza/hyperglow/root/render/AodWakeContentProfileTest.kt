package com.eza.hyperglow.root.render

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodWakeContentProfileTest {
    @Test
    fun pureLineSweepCapsAodTo24FpsOnly() {
        val lineOnly = AodWakeContentProfile(lineSweep = true)
        assertTrue(lineOnly.continuousAnimation)
        assertTrue(lineOnly.lineSweepOnly)
        assertFalse(lineOnly.staticContent)
        assertEquals(
            LINE_SWEEP_ONLY_MIN_INTERVAL_NANOS,
            resolveContentAwareMinIntervalFloorNanos(isAodSurface = true, profile = lineOnly)
        )
        assertEquals(
            0L,
            resolveContentAwareMinIntervalFloorNanos(isAodSurface = false, profile = lineOnly)
        )
    }

    @Test
    fun wordKaraokeDotsAndTransitionsStayUncapped() {
        val word = AodWakeContentProfile(wordKaraoke = true, lineSweep = true)
        val dots = AodWakeContentProfile(interludeDots = true)
        val transition = AodWakeContentProfile(lineSweep = true, lineTransition = true)
        assertFalse(word.lineSweepOnly)
        assertFalse(dots.lineSweepOnly)
        assertFalse(transition.lineSweepOnly)
        assertEquals(0L, resolveContentAwareMinIntervalFloorNanos(true, word))
        assertEquals(0L, resolveContentAwareMinIntervalFloorNanos(true, dots))
        assertEquals(0L, resolveContentAwareMinIntervalFloorNanos(true, transition))
    }

    @Test
    fun pausedOrEmptyProfileIsStatic() {
        val empty = AodWakeContentProfile()
        val paused = AodWakeContentProfile(wordKaraoke = true, paused = true)
        assertTrue(empty.staticContent)
        assertFalse(empty.continuousAnimation)
        assertTrue(paused.staticContent)
        assertFalse(paused.continuousAnimation)
    }
}
