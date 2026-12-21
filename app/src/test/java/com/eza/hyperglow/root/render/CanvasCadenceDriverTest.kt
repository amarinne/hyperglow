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
}
