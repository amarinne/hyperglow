package com.eza.hyperglow.root.xiaomi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapRetryQueueTest {
    private val queue = BootstrapRetryQueue<String, Int>()

    @Test
    fun earlyWorkIsDrainedOnce() {
        assertTrue(queue.enqueue("early", 1))
        assertEquals(listOf("early" to 1), queue.drainAtBootstrap())
        assertTrue(queue.drainAtBootstrap().isEmpty())
    }

    @Test
    fun workFinishingAfterTheDrainIsHandedBackInsteadOfStranded() {
        queue.drainAtBootstrap()
        assertFalse(queue.enqueue("late", 1))
    }

    @Test
    fun hotReloadWaitsForTheNextBootstrap() {
        queue.drainAtBootstrap()
        queue.reset()
        assertTrue(queue.enqueue("reloaded", 1))
    }
}
