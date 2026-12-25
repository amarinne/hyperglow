package com.eza.hyperglow.root.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowListenerRegistrationTest {
    private class Observer(var alive: Boolean = true) { var listeners = 0 }

    private fun registration() = WindowListenerRegistration<Observer>(
        isAlive = { it.alive },
        add = { it.listeners++ },
        remove = { it.listeners-- }
    )

    /** A detached AOD root answers with a fresh floating observer while the shade window lives on. */
    @Test
    fun repeatedSessionsLeaveNothingOnTheLongLivedWindow() {
        val window = Observer()
        val registration = registration()
        repeat(5) {
            registration.register(window)
            registration.unregister(current = Observer())
        }
        assertEquals(0, window.listeners)
        assertFalse(registration.isRegistered)
    }

    @Test
    fun observerMergedOnAttachIsRemovedFromTheOneThatInheritedIt() {
        val floating = Observer()
        val window = Observer()
        val registration = registration()
        registration.register(floating)
        floating.alive = false
        window.listeners = floating.listeners

        registration.unregister(current = window)

        assertEquals(0, window.listeners)
    }

    @Test
    fun reRegisteringMovesTheListenerAndDeadObserversAreIgnored() {
        val first = Observer()
        val second = Observer()
        val registration = registration()
        registration.register(first)
        registration.register(second)
        assertEquals(0, first.listeners)
        assertEquals(1, second.listeners)

        registration.register(Observer(alive = false))
        assertFalse(registration.isRegistered)
        registration.register(null)
        registration.unregister(current = second)
        assertEquals(0, second.listeners)
        assertTrue(second.alive)
    }
}
