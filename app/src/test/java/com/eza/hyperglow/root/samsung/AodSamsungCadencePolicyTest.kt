package com.eza.hyperglow.root.samsung

import com.eza.hyperglow.root.aod.AodDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.didLayoutBoundsChange
import com.eza.hyperglow.root.aod.resolveDrawWakeReleaseMode
import com.eza.hyperglow.root.aod.shouldReuseAodSurfaceLayout
import com.eza.hyperglow.root.aod.shouldSkipRedundantSystemDrawWakePulse
import com.eza.hyperglow.root.projection.shouldRenewAodDraw
import com.eza.hyperglow.root.render.CadenceChange
import com.eza.hyperglow.root.render.EffectiveCadenceGate
import com.eza.hyperglow.root.render.VsyncBackpressureTracker
import com.eza.hyperglow.root.render.shouldDrawOnVsyncFrame
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import com.eza.hyperglow.root.xiaomi.model.XiaomiHandlerDozeCadence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodSamsungCadencePolicyTest {
    @Test
    fun samsungSurfaceOnlyHostActivatesDrawWakeRenewalForPlayingLyricsAndReleasesWhenPausedOrIdle() {
        assertTrue(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
        // Playing timed lyrics still renew draw wake on Samsung even when a restored backup
        // disabled keepAwake (whose settings toggle is hidden on surface-only hosts).
        assertTrue(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = false,
                playbackActive = true,
                animationActive = true
            )
        )
        // Instrumental interlude of a timed song keeps keepAlive=true so AP does not suspend
        // before the next lyric row arrives.
        assertTrue(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = true,
                playbackActive = true,
                animationActive = false
            )
        )
        // Post-lease static unsynced song (keepAlive=false, no animation) drops back to doze suspend.
        assertFalse(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = false,
                playbackActive = true,
                animationActive = false
            )
        )
        // Paused playback (including frozen pause linger) releases draw wake.
        assertFalse(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = false,
                playbackActive = false,
                animationActive = false
            )
        )
        assertFalse(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = false,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
        assertFalse(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
        assertFalse(
            shouldActivateSamsungDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.LOCKSCREEN,
                hasAodSurface = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
    }

    @Test
    fun xiaomiHostWithLifetimeGuardRetainsExactKeepAliveAndStockMotionContract() {
        assertTrue(
            shouldRenewAodDraw(
                surfaceKind = LyricSurfaceKind.AOD,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = true
            )
        )
        assertTrue(
            shouldRenewAodDraw(
                surfaceKind = LyricSurfaceKind.AOD,
                attached = true,
                sceneActive = true,
                effectivelyVisible = false,
                pendingStockMotion = true,
                keepAlive = true
            )
        )
        assertFalse(
            shouldRenewAodDraw(
                surfaceKind = LyricSurfaceKind.AOD,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = false
            )
        )
    }

    @Test
    fun handlerCadenceStaysOnXiaomiWhileSamsungUsesAlpmVsyncCadence() {
        val xiaomiDriver = XiaomiHandlerDozeCadence()
        val samsungDriver = SamsungAlpmVsyncCadence()
        assertEquals("handler", xiaomiDriver.modeTag)
        assertFalse(xiaomiDriver.suppressesOffBeatInvalidation)
        assertEquals("vsync30", samsungDriver.modeTag)
        assertTrue(samsungDriver.suppressesOffBeatInvalidation)
    }

    @Test
    fun drawWakeReleaseSettlesOnlyWhenAttachedSceneWasVisible() {
        assertEquals(
            AodDrawWakeReleaseMode.SETTLE_PULSE,
            resolveDrawWakeReleaseMode(attached = true, sceneActive = true, surfaceWasVisible = true)
        )
        assertEquals(
            AodDrawWakeReleaseMode.RELEASE_IMMEDIATELY,
            resolveDrawWakeReleaseMode(attached = false, sceneActive = true, surfaceWasVisible = true)
        )
        assertEquals(
            AodDrawWakeReleaseMode.RELEASE_IMMEDIATELY,
            resolveDrawWakeReleaseMode(attached = true, sceneActive = false, surfaceWasVisible = true)
        )
        assertEquals(
            AodDrawWakeReleaseMode.RELEASE_IMMEDIATELY,
            resolveDrawWakeReleaseMode(attached = true, sceneActive = true, surfaceWasVisible = false)
        )
    }

    @Test
    fun layoutBoundsAndReuseGuardsIgnoreNoOpRelayouts() {
        assertFalse(didLayoutBoundsChange(0, 0, 840, 2289, 0, 0, 840, 2289))
        assertTrue(didLayoutBoundsChange(0, 0, 1768, 2208, 0, 0, 840, 2289))
        assertTrue(didLayoutBoundsChange(0, 10, 840, 2289, 0, 0, 840, 2289))

        assertTrue(
            shouldReuseAodSurfaceLayout(
                surfaceVisible = true,
                surfaceLeft = 0,
                surfaceTop = 0,
                surfaceRight = 840,
                surfaceBottom = 2289,
                rootWidth = 840,
                rootHeight = 2289,
                canvasWidth = 798,
                canvasHeight = 2289,
                expectedCanvasWidth = 798,
                layoutRequested = false
            )
        )
        assertFalse(
            shouldReuseAodSurfaceLayout(
                surfaceVisible = false,
                surfaceLeft = 0,
                surfaceTop = 0,
                surfaceRight = 840,
                surfaceBottom = 2289,
                rootWidth = 840,
                rootHeight = 2289,
                canvasWidth = 798,
                canvasHeight = 2289,
                expectedCanvasWidth = 798,
                layoutRequested = false
            )
        )
        assertFalse(
            shouldReuseAodSurfaceLayout(
                surfaceVisible = true,
                surfaceLeft = 0,
                surfaceTop = 0,
                surfaceRight = 840,
                surfaceBottom = 2289,
                rootWidth = 1768,
                rootHeight = 2208,
                canvasWidth = 798,
                canvasHeight = 2289,
                expectedCanvasWidth = 1726,
                layoutRequested = false
            )
        )
        assertFalse(
            shouldReuseAodSurfaceLayout(
                surfaceVisible = true,
                surfaceLeft = 0,
                surfaceTop = 0,
                surfaceRight = 840,
                surfaceBottom = 2289,
                rootWidth = 840,
                rootHeight = 2289,
                canvasWidth = 798,
                canvasHeight = 2289,
                expectedCanvasWidth = 798,
                layoutRequested = true
            )
        )
    }

    @Test
    fun effectiveCadenceGateReportsLiveStateAcrossTransitions() {
        val gate = EffectiveCadenceGate()

        assertFalse(gate.isActive)
        assertEquals(CadenceChange.START, gate.update(true))
        assertTrue(gate.isActive)
        assertEquals(CadenceChange.NONE, gate.update(true))
        assertTrue(gate.isActive)
        assertEquals(CadenceChange.STOP, gate.update(false))
        assertFalse(gate.isActive)
    }

    @Test
    fun vsyncAlpmPacingLocks30_60_120HzClocksTo30HzWithoutSkippingNative30Hz() {
        // 60 Hz Choreographer (16.67 ms): draw every 2nd VSync -> exact 30.0 Hz.
        val t0 = 1_000_000_000L
        val period60 = 16_666_667L
        assertTrue(shouldDrawOnVsyncFrame(t0, 0L, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
        assertFalse(shouldDrawOnVsyncFrame(t0 + period60, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
        assertTrue(shouldDrawOnVsyncFrame(t0 + 2 * period60, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))

        // 120 Hz Choreographer (8.33 ms): draw every 4th VSync -> exact 30.0 Hz.
        val period120 = 8_333_333L
        assertFalse(shouldDrawOnVsyncFrame(t0 + period120, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
        assertFalse(shouldDrawOnVsyncFrame(t0 + 2 * period120, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
        assertFalse(shouldDrawOnVsyncFrame(t0 + 3 * period120, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
        assertTrue(shouldDrawOnVsyncFrame(t0 + 4 * period120, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))

        // 30 Hz Choreographer (33.33 ms, e.g. AOD_FULLSCREEN 30 Hz cap): draw every VSync.
        val period30 = 33_333_333L
        assertTrue(shouldDrawOnVsyncFrame(t0 + period30, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))

        // Lockscreen / unlocked VSync (minIntervalNanos = 0): draw every VSync.
        assertTrue(shouldDrawOnVsyncFrame(t0 + period120, t0, 0L))

        // Clock jump backwards safety resets rather than stalling.
        assertTrue(shouldDrawOnVsyncFrame(t0 - 1_000L, t0, SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS))
    }

    @Test
    fun redundantSystemDrawWakePulseIsSkippedOnlyWhenFreshRenewalHoldsLock() {
        assertTrue(
            shouldSkipRedundantSystemDrawWakePulse(
                wakeRequired = false,
                drawWakeRenewalActive = true,
                systemWakeLockHeld = true,
                lastPulseElapsedMs = 10_000L,
                nowElapsedMs = 11_500L,
                renewIntervalMs = 2_750L
            )
        )
        assertFalse(
            shouldSkipRedundantSystemDrawWakePulse(
                wakeRequired = true,
                drawWakeRenewalActive = true,
                systemWakeLockHeld = true,
                lastPulseElapsedMs = 10_000L,
                nowElapsedMs = 11_500L,
                renewIntervalMs = 2_750L
            )
        )
        assertFalse(
            shouldSkipRedundantSystemDrawWakePulse(
                wakeRequired = false,
                drawWakeRenewalActive = true,
                systemWakeLockHeld = true,
                lastPulseElapsedMs = 10_000L,
                nowElapsedMs = 13_000L,
                renewIntervalMs = 2_750L
            )
        )
        assertFalse(
            shouldSkipRedundantSystemDrawWakePulse(
                wakeRequired = false,
                drawWakeRenewalActive = true,
                systemWakeLockHeld = false,
                lastPulseElapsedMs = 10_000L,
                nowElapsedMs = 11_500L,
                renewIntervalMs = 2_750L
            )
        )
    }

    @Test
    fun backpressureTrackerDrainsSingleBeatOnlyAfterConsecutiveSyncStalls() {
        val tracker = VsyncBackpressureTracker(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS)
        assertEquals(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS, tracker.effectiveMinIntervalNanos())

        // Single GC/Binder blip does not trigger a drain.
        assertFalse(tracker.recordPostDrawSyncNanos(8_000_000L))
        assertEquals(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS, tracker.effectiveMinIntervalNanos())
        assertFalse(tracker.recordPostDrawSyncNanos(1_000_000L))
        assertEquals(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS, tracker.effectiveMinIntervalNanos())

        // Two consecutive sync stalls double the VSync interval for exactly one draw to drain BLAST.
        assertFalse(tracker.recordPostDrawSyncNanos(6_000_000L))
        assertTrue(tracker.recordPostDrawSyncNanos(7_000_000L))
        assertEquals(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS * 2L, tracker.effectiveMinIntervalNanos())

        // Consuming the drain on the next drawn frame restores 30 Hz cadence and counts the drain.
        tracker.onFrameDrawn()
        assertEquals(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS, tracker.effectiveMinIntervalNanos())
        assertEquals(1, tracker.consumeDrainCount())
        assertEquals(0, tracker.consumeDrainCount())

        // Disabled tracker never triggers.
        val disabled = VsyncBackpressureTracker(0L)
        assertFalse(disabled.recordPostDrawSyncNanos(30_000_000L))
        assertFalse(disabled.recordPostDrawSyncNanos(30_000_000L))
        assertEquals(0L, disabled.effectiveMinIntervalNanos())
    }
}
