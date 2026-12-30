package com.eza.hyperglow.root.render

import com.eza.hyperglow.root.samsung.SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS
import com.eza.hyperglow.root.samsung.SamsungAlpmVsyncCadence
import com.eza.hyperglow.root.xiaomi.model.XiaomiHandlerDozeCadence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasCadenceDriverTest {
    @Test
    fun explicitRateOverridesLineSweepAndAlsoLimitsKaraoke() {
        val line = AodWakeContentProfile(lineSweep = true)
        val words = AodWakeContentProfile(wordKaraoke = true)
        assertEquals(41_666_667L, resolveContentAwareMinIntervalFloorNanos(true, line))
        assertEquals(16_666_666L, resolveContentAwareMinIntervalFloorNanos(true, line, 60))
        for (aod in listOf(true, false)) {
            assertEquals(0L, resolveContentAwareMinIntervalFloorNanos(aod, words))
            assertEquals(100_000_000L, resolveContentAwareMinIntervalFloorNanos(aod, words, 10))
        }
    }

    @Test
    fun unthrottledAndXiaomiHandlerDriversKeepExpectedModeTagsAndInvalidationPolicy() {
        val vsync = InteractiveVsyncCadence()
        assertEquals("vsync", vsync.modeTag)
        assertFalse(vsync.suppressesOffBeatInvalidation)
        assertEquals("", vsync.consumeDiagnosticSuffix())

        val handler = XiaomiHandlerDozeCadence()
        assertEquals("handler", handler.modeTag)
        assertFalse(handler.suppressesOffBeatInvalidation)
        assertEquals("", handler.consumeDiagnosticSuffix())
    }

    @Test
    fun samsungAlpmVsyncDriverSuppressesOffBeatInvalidationAndFormatsDrainDiagnostics() {
        val paced = SamsungAlpmVsyncCadence(SAMSUNG_DOZE_MIN_VSYNC_INTERVAL_NANOS)
        assertEquals("vsync30", paced.modeTag)
        assertTrue(paced.suppressesOffBeatInvalidation)
        assertEquals(" drains=0", paced.consumeDiagnosticSuffix())

        val unpaced = SamsungAlpmVsyncCadence(0L, modeTag = "vsync")
        assertEquals("vsync", unpaced.modeTag)
        assertFalse(unpaced.suppressesOffBeatInvalidation)
        assertEquals("", unpaced.consumeDiagnosticSuffix())
    }

    @Test
    fun handlerDriverChecksActiveOncePerTickAndStopsWithoutTickWhenInactive() {
        val pending = ArrayList<Runnable>()
        val driver = XiaomiHandlerDozeCadence(
            postDelayed = { _, action, _ -> pending += action },
            removeCallbacks = { _, action -> pending.removeAll { it === action } }
        )
        val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply {
            isAccessible = true
        }
        val stubView = (unsafeField.get(null) as sun.misc.Unsafe)
            .allocateInstance(android.view.View::class.java) as android.view.View
        var active = true
        var checks = 0
        var ticks = 0
        var inactives = 0

        driver.scheduleNext(
            view = stubView,
            delayMs = 16L,
            isActive = {
                checks++
                active
            },
            onInactive = { inactives++ },
            onTick = { ticks++ }
        )
        pending.removeAt(0).run()
        assertEquals(1, checks)
        assertEquals(1, ticks)
        assertEquals(0, inactives)

        active = false
        driver.scheduleNext(
            view = stubView,
            delayMs = 16L,
            isActive = {
                checks++
                active
            },
            onInactive = { inactives++ },
            onTick = { ticks++ }
        )
        pending.removeAt(0).run()
        assertEquals(2, checks)
        assertEquals(1, ticks)
        assertEquals(1, inactives)
    }

    @Test
    fun drawSkipsCadenceResyncOnlyWhenRequestedByAnActiveCadenceTick() {
        assertFalse(shouldSyncCadenceOnDraw(fromCadenceTick = true, cadenceActive = true))
        assertTrue(shouldSyncCadenceOnDraw(fromCadenceTick = false, cadenceActive = true))
        assertTrue(shouldSyncCadenceOnDraw(fromCadenceTick = true, cadenceActive = false))
        assertTrue(shouldSyncCadenceOnDraw(fromCadenceTick = false, cadenceActive = false))
    }
}
