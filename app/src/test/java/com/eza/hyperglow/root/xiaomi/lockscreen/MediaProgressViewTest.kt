package com.eza.hyperglow.root.xiaomi.lockscreen

import com.eza.hyperglow.root.render.CadenceChange
import com.eza.hyperglow.root.render.EffectiveCadenceGate
import com.eza.hyperglow.root.render.EffectiveCadenceInputs
import com.eza.hyperglow.root.render.isEffectiveCadenceActive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaProgressViewTest {
    @Test
    fun projectedProgressUsesSharedElapsedTimeAnchorAndClamps() {
        assertEquals(0.25f, projectedMediaProgress(4_000, 500, 1_000, 1f, 1_500), 0.0001f)
        assertEquals(1f, projectedMediaProgress(4_000, 3_500, 1_000, 2f, 2_000), 0.0001f)
        assertEquals(0f, projectedMediaProgress(0, 500, 1_000, 1f, 1_500), 0.0001f)
    }

    @Test
    fun pausedOrZeroDurationPlaybackDisablesProgressCadence() {
        assertTrue(shouldAnimateMediaProgress(durationMs = 180_000L, speed = 1f))
        assertFalse(shouldAnimateMediaProgress(durationMs = 180_000L, speed = 0f))
        assertFalse(shouldAnimateMediaProgress(durationMs = 0L, speed = 1f))
        assertFalse(shouldAnimateMediaProgress(durationMs = 180_000L, speed = Float.NaN))
        assertFalse(shouldAnimateMediaProgress(durationMs = 180_000L, speed = Float.POSITIVE_INFINITY))
    }

    @Test
    fun progressCadenceRestartsAfterEffectiveVisibilityReturns() {
        val gate = EffectiveCadenceGate()

        assertEquals(CadenceChange.START, gate.update(true))
        assertEquals(CadenceChange.STOP, gate.update(false))
        assertEquals(CadenceChange.START, gate.update(true))
    }

    @Test
    fun revealFromZeroAlphaStopsThenRestartsCadenceWhenFullAlphaArrives() {
        val gate = EffectiveCadenceGate()
        val base = EffectiveCadenceInputs(
            attached = true,
            sceneActive = true,
            ownVisible = true,
            windowVisible = true,
            aggregatedVisible = true,
            effectiveAlpha = 1f,
            timedOrTransitionActive = true
        )

        assertEquals(CadenceChange.START, gate.update(isEffectiveCadenceActive(base)))
        assertEquals(
            CadenceChange.STOP,
            gate.update(isEffectiveCadenceActive(base.copy(effectiveAlpha = 0f)))
        )
        assertEquals(
            CadenceChange.START,
            gate.update(isEffectiveCadenceActive(base.copy(effectiveAlpha = 1f)))
        )
    }
}
