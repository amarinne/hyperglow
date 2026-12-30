package com.eza.hyperglow.root.xiaomi.model

import com.eza.hyperglow.root.aod.AodDrawWakePulseResult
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

    @Test
    fun handlerDozeCadenceRemovesPendingCallbackBeforeRescheduling() {
        val pending = ArrayList<Pair<Runnable, Long>>()
        val driver = XiaomiHandlerDozeCadence(
            postDelayed = { _, action, delay -> pending += action to delay },
            removeCallbacks = { _, action -> pending.removeAll { it.first === action } }
        )
        // Unsafe allocation avoids Android View constructor stubs on the JVM while satisfying View type.
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply {
            isAccessible = true
        }
        val unsafe = unsafeField.get(null) as sun.misc.Unsafe
        val stubView = unsafe.allocateInstance(android.view.View::class.java) as android.view.View
        var ticks = 0

        driver.scheduleNext(stubView, 16L, { true }, {}, { ticks++ })
        driver.scheduleNext(stubView, 42L, { true }, {}, { ticks++ })

        assertEquals(1, pending.size)
        assertEquals(42L, pending.single().second)
        pending.single().first.run()
        assertEquals(1, ticks)

        driver.cancel(stubView)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun hostDrawWakeLockReportsEveryUnusableShapeSoTheCallerTakesItsOwnLock() {
        val working = WorkingWakeLock()
        assertEquals(AodDrawWakePulseResult.SUCCESS, pulseHostDrawWakeLock(working, 5_500L).result)
        assertEquals(5_500L, working.maximum)
        assertEquals("HyperGlowUpdate", working.acquiredBy)

        assertEquals(
            AodDrawWakePulseResult.MISSING_METHOD,
            pulseHostDrawWakeLock(RenamedWakeLock(), 5_500L).result
        )
        val failed = pulseHostDrawWakeLock(ThrowingWakeLock(), 5_500L)
        assertEquals(AodDrawWakePulseResult.INVOCATION_FAILED, failed.result)
        assertTrue(failed.error != null)
    }

    @Suppress("unused")
    private class WorkingWakeLock {
        var maximum = 0L
        var acquiredBy = ""
        fun setMaxAcquireTime(value: Long) { maximum = value }
        fun acquire(reason: String) { acquiredBy = reason }
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    private class RenamedWakeLock {
        fun acquire(reason: String) = Unit
    }

    @Suppress("unused", "UNUSED_PARAMETER")
    private class ThrowingWakeLock {
        fun setMaxAcquireTime(value: Long): Unit = throw SecurityException("denied")
        fun acquire(reason: String) = Unit
    }
}
