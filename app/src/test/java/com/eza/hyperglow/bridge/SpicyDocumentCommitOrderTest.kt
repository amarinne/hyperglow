package com.eza.hyperglow.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpicyDocumentCommitOrderTest {
    private val identity =
        SpicyDocumentSessionIdentity("spicy", 12, "spotify:track:4uLU6hMCjMI75M1A2tKUQC")

    @Test
    fun successiveArrivalsCommitInOrder() {
        val order = SpicyDocumentCommitOrder()
        val revisions = (1..3).map { index ->
            order.nextArrivalRevision().also { revision ->
                assertTrue("arrival $index", order.accept(identity, revision))
            }
        }

        assertEquals(listOf(1L, 2L, 3L), revisions)
    }

    @Test
    fun anArrivalThatDoesNotAdvanceTheSameSessionIsRejected() {
        val order = SpicyDocumentCommitOrder()
        val committed = order.nextArrivalRevision()
        assertTrue(order.accept(identity, committed))

        assertFalse(order.accept(identity, committed))
        assertFalse(order.accept(identity, committed - 1L))
    }

    @Test
    fun aDifferentSessionStartsItsOwnOrder() {
        val order = SpicyDocumentCommitOrder()
        val first = order.nextArrivalRevision()
        assertTrue(order.accept(identity, first))

        val nextTrack = identity.copy(trackUri = "spotify:track:next")
        assertTrue(order.accept(nextTrack, order.nextArrivalRevision()))
        // A session that differs at all is not compared against the previous session's order.
        assertTrue(order.accept(nextTrack.copy(generation = 13), first))
    }

    /**
     * The bridge is switched off and on again: Android destroys the service and creates a new one in
     * the same process, while the store keeps the committed order. A revision counter owned by the
     * service restarted at 1 against a committed revision of 7 for the same producer, generation and
     * track, so the document the producer replays on reconnect — same payload — was refused as stale
     * with `commit-order revision=1`, and that song ran untimed because nothing re-requests it.
     */
    @Test
    fun aRecreatedServiceCanCommitTheSameDocumentAgain() {
        val order = SpicyDocumentCommitOrder()
        var committed = 0L
        repeat(7) {
            committed = order.nextArrivalRevision().also { revision ->
                assertTrue(order.accept(identity, revision))
            }
        }
        assertEquals(7L, committed)

        // The shape that broke: a counter scoped to the service instance.
        var serviceScopedRevision = 0L
        assertFalse(order.accept(identity, ++serviceScopedRevision))

        // The revision now comes from the order that compares it, so recreation cannot rewind it.
        assertTrue(order.accept(identity, order.nextArrivalRevision()))
    }

    @Test
    fun aStaleArrivalIsStillRejectedAfterTheServiceIsRecreated() {
        val order = SpicyDocumentCommitOrder()
        val before = order.nextArrivalRevision()
        assertTrue(order.accept(identity, before))

        // The recreated service accepts a fresh document, then drains a parse queued by the previous
        // instance. Out-of-order parses stay rejected rather than overwriting the newer document.
        val after = order.nextArrivalRevision()
        assertTrue(order.accept(identity, after))
        assertFalse(order.accept(identity, before))
    }

    @Test
    fun clearFencesInFlightPreClearDocumentWhileAllowingPostClearAndNewerGenerations() {
        val order = SpicyDocumentCommitOrder()
        val inFlightOld = order.nextArrivalRevision()
        val inFlightNewerGen = order.nextArrivalRevision()

        order.recordClear(identity.producerId, identity.generation.toLong())

        assertFalse(
            "Pre-clear arrival at or below the cleared generation must not commit after clear",
            order.accept(identity, inFlightOld)
        )
        assertTrue(
            "Pre-clear arrival for a newer generation survives an older generation clear",
            order.accept(identity.copy(generation = identity.generation + 1), inFlightNewerGen)
        )
        val afterClear = order.nextArrivalRevision()
        assertTrue(
            "A fresh document arriving after clear for the same generation still commits",
            order.accept(identity, afterClear)
        )
    }

    @Test
    fun staleLowerGenerationClearDoesNotFenceNewerGenerationArrival() {
        val order = SpicyDocumentCommitOrder()
        order.recordClear(identity.producerId, 12L)
        val freshGen12 = order.nextArrivalRevision()
        // A late clear for an older generation arrives after freshGen12 was queued.
        order.recordClear(identity.producerId, 5L)

        assertTrue(order.accept(identity, freshGen12))
    }

    @Test
    fun theStoreAllocatesArrivalRevisionsForEveryServiceInstance() {
        val first = SpicyBridgeDocumentStore.nextArrivalRevision()
        val second = SpicyBridgeDocumentStore.nextArrivalRevision()

        assertEquals(first + 1L, second)
    }
}
