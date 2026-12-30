package com.eza.hyperglow.aod

import com.eza.hyperglow.bridge.SpicyBridgeState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class StaleProducerPollTest {
    @Test
    fun pollRunsOnlyWhileAStateIsHeldAndResumesWithTheNextOne() = runTest {
        val states = MutableStateFlow<SpicyBridgeState?>(null)
        var polls = 0
        val job = launch { expireWhileStateHeld(states) { polls++ } }

        advanceTimeBy(3_600_001L)
        assertEquals("idle process must not poll", 0, polls)

        states.value = state(sequence = 1L)
        advanceTimeBy(1_001L)
        assertEquals(1, polls)
        // Fresh samples arrive faster than the poll interval; they must not keep restarting it.
        repeat(8) { index ->
            states.value = state(sequence = 2L + index)
            advanceTimeBy(250L)
        }
        assertEquals(3, polls)

        states.value = null
        advanceTimeBy(60_000L)
        assertEquals(3, polls)
        states.value = state(sequence = 20L)
        advanceTimeBy(1_001L)
        assertEquals(4, polls)
        job.cancel()
    }

    @Test
    fun droppingTheStateFromInsideThePollEndsIt() = runTest {
        val states = MutableStateFlow<SpicyBridgeState?>(state(sequence = 1L))
        var polls = 0
        val job = launch {
            expireWhileStateHeld(states) {
                polls++
                states.value = null
            }
        }
        advanceTimeBy(60_000L)
        assertEquals(1, polls)
        job.cancel()
    }

    private fun state(sequence: Long) = SpicyBridgeState(
        producerId = "producer",
        generation = 1,
        sequence = sequence,
        status = "ready",
        trackUri = "spotify:track:one",
        title = "Title",
        artist = "Artist",
        album = "",
        imageId = "",
        line = "",
        romanizedLine = "",
        translatedLine = "",
        lineIndex = 0,
        positionMs = 0L,
        durationMs = 180_000L,
        sampledAtElapsedMs = 0L,
        speed = 1f,
        playing = true,
        receivedAtElapsedMs = 0L
    )
}
