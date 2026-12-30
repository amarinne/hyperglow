package com.eza.hyperglow.root.xiaomi.power

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodPanelStateTest {
    @Test
    fun onlyTheFirstOffReportIsAnEdge() {
        val panel = AodPanelState()
        assertTrue(panel.onDisplayState(off = true))
        assertFalse(panel.onDisplayState(off = true))
        assertTrue(panel.displayOff)
        assertFalse(panel.onDisplayState(off = false))
        assertTrue(panel.onDisplayState(off = true))
    }

    @Test
    fun displayTurningOnEndsAHideButARepeatedOnReportDoesNot() {
        val panel = AodPanelState()
        panel.onHostVisibility(visible = false)
        panel.onDisplayState(off = false)
        assertTrue(panel.hostHidden)
        panel.onDisplayState(off = true)
        panel.onDisplayState(off = false)
        assertFalse(panel.hostHidden)
    }

    @Test
    fun detachForgetsThePanel() {
        val panel = AodPanelState()
        panel.onDisplayState(off = true)
        panel.onHostVisibility(visible = false)
        panel.onSurfaceDetached()
        assertFalse(panel.displayOff)
        assertFalse(panel.hostHidden)
    }
}
