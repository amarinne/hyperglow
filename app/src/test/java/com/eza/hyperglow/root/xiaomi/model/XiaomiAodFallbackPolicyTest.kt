package com.eza.hyperglow.root.xiaomi.model

import com.eza.hyperglow.root.render.PacedVsyncCadence
import com.eza.hyperglow.root.surface.LyricSurfaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XiaomiAodFallbackPolicyTest {

    @Test
    fun xiaomiWithoutLifetimeGuardRetainsSurfaceOnlyDrawWakeRenewalFallback() {
        assertTrue(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = true,
                playbackActive = true,
                animationActive = false
            )
        )
        assertTrue(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = false,
                playbackActive = true,
                animationActive = true
            )
        )
        assertFalse(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = false,
                playbackActive = true,
                animationActive = false
            )
        )
        assertFalse(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = true,
                playbackActive = false,
                animationActive = true
            )
        )
        assertFalse(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = false,
                pendingStockMotion = true,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
        assertFalse(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = false,
                hasLifetimeGuard = false,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = true,
                playbackActive = true,
                animationActive = true
            )
        )
    }

    @Test
    fun xiaomiWithLifetimeGuardKeepsExactKeepAliveAndPendingStockMotionContract() {
        assertTrue(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = false,
                pendingStockMotion = true,
                keepAlive = true,
                playbackActive = false,
                animationActive = false
            )
        )
        assertFalse(
            shouldActivateXiaomiDrawWakeRenewal(
                surfaceKind = LyricSurfaceKind.AOD,
                hasAodSurface = true,
                hasLifetimeGuard = true,
                attached = true,
                sceneActive = true,
                effectivelyVisible = true,
                pendingStockMotion = false,
                keepAlive = false,
                playbackActive = true,
                animationActive = true
            )
        )
    }

    @Test
    fun xiaomiFallsBackToPacedVsyncOnlyWhenBothHostWakeLockAndLifetimeGuardAreMissing() {
        assertTrue(shouldUseXiaomiDozeHandlerCadence(hasHostWakeLock = true, hasLifetimeGuard = true))
        assertTrue(shouldUseXiaomiDozeHandlerCadence(hasHostWakeLock = true, hasLifetimeGuard = false))
        assertTrue(shouldUseXiaomiDozeHandlerCadence(hasHostWakeLock = false, hasLifetimeGuard = true))
        assertFalse(shouldUseXiaomiDozeHandlerCadence(hasHostWakeLock = false, hasLifetimeGuard = false))

        val handlerDriver = createXiaomiCadenceDriver(
            hasHostWakeLock = true,
            hasLifetimeGuard = false
        )
        assertTrue(handlerDriver is XiaomiHandlerDozeCadence)
        assertEquals("handler", handlerDriver.modeTag)
        assertFalse(handlerDriver.suppressesOffBeatInvalidation)

        val fallbackDriver = createXiaomiCadenceDriver(
            hasHostWakeLock = false,
            hasLifetimeGuard = false
        )
        assertTrue(fallbackDriver is PacedVsyncCadence)
        assertEquals("vsync30", fallbackDriver.modeTag)
        assertTrue(fallbackDriver.suppressesOffBeatInvalidation)
    }

    @Test
    fun xiaomiFullscreenSuppressionRequiresPopulatedContainer() {
        assertFalse(shouldSuppressXiaomiContainer(0))
        assertFalse(shouldSuppressXiaomiContainer(-1))
        assertTrue(shouldSuppressXiaomiContainer(1))
        assertTrue(shouldSuppressXiaomiContainer(3))
    }
}
