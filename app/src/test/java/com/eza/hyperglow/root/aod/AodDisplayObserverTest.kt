package com.eza.hyperglow.root.aod

import android.view.Display
import com.eza.hyperglow.root.render.CadenceChange
import com.eza.hyperglow.root.render.EffectiveCadenceGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodDisplayObserverTest {
    @Test
    fun unknownAttachDisplayIdResolvesWhenRootGetsDisplay() {
        // Root attached before its window had a display (observed on Samsung hosts).
        val initial = AodObservedDisplay(displayId = -1, state = -1)

        // While root still has no display, events are ignored and state stays unknown.
        val stillUnknown = resolveAodDisplayChange(
            current = initial,
            eventDisplayId = 0,
            rootDisplayId = null,
            rootDisplayState = null
        )
        assertFalse(stillUnknown.matched)
        assertFalse(stillUnknown.syncCadence)
        assertEquals(initial, stillUnknown.observed)

        // Once the root exposes display 0, an event for another display resolves the target ID
        // without swallowing the initial state change for display 0.
        val otherDisplay = resolveAodDisplayChange(
            current = initial,
            eventDisplayId = 2,
            rootDisplayId = 0,
            rootDisplayState = Display.STATE_DOZE
        )
        assertFalse(otherDisplay.matched)
        assertFalse(otherDisplay.syncCadence)
        assertEquals(AodObservedDisplay(displayId = 0, state = -1), otherDisplay.observed)

        // The next event on display 0 now matches, records the state, and syncs cadence.
        val resolved = resolveAodDisplayChange(
            current = otherDisplay.observed,
            eventDisplayId = 0,
            rootDisplayId = 0,
            rootDisplayState = Display.STATE_DOZE
        )
        assertTrue(resolved.matched)
        assertTrue(resolved.stateChanged)
        assertTrue(resolved.syncCadence)
        assertEquals(AodObservedDisplay(displayId = 0, state = Display.STATE_DOZE), resolved.observed)
    }

    @Test
    fun quickPanelOffOnFlickerSyncsCadenceWithoutDoublePostingWhenActive() {
        val lit = AodObservedDisplay(displayId = 0, state = Display.STATE_DOZE)

        // Panel went STATE_OFF -> STATE_DOZE before onDisplayChanged ran, so display.state still
        // reads STATE_DOZE (stateChanged=false). Cadence must still be synced so a loop stopped by
        // the brief STATE_OFF restarts immediately.
        val sameStateEvent = resolveAodDisplayChange(
            current = lit,
            eventDisplayId = 0,
            rootDisplayId = 0,
            rootDisplayState = Display.STATE_DOZE
        )
        assertTrue(sameStateEvent.matched)
        assertFalse(sameStateEvent.stateChanged)
        assertTrue(sameStateEvent.syncCadence)

        // If the brief STATE_OFF stopped the cadence gate, syncing restarts it once.
        val gate = EffectiveCadenceGate()
        assertEquals(CadenceChange.START, gate.update(true))
        assertEquals(CadenceChange.STOP, gate.update(false))
        assertEquals(CadenceChange.START, gate.update(true))

        // If the gate stayed active through an unrelated display event, syncing is a no-op so no
        // duplicate frame callback is posted.
        assertEquals(CadenceChange.NONE, gate.update(true))
    }
}
