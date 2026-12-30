package com.eza.hyperglow.aod

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodPowerSessionPolicyTest {
    private val first = SpicyPowerSessionState(
        session = ProjectionSessionIdentity("producer", 1, "track:1"),
        playing = true,
        aodEnabled = true,
        keepAwake = true
    )

    @Test
    fun songChangeLeaseBridgesLoadingUntilTimedLyricsArrive() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)

        assertTrue(policy.resolve(first, 1_000L, persistentKeepAlive = false).keepAlive)
        assertTrue(policy.resolve(first, 7_000L, persistentKeepAlive = false).keepAlive)
        assertTrue(policy.resolve(first, 7_500L, persistentKeepAlive = true).keepAlive)
        assertTrue(policy.resolve(first, 20_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun untimedSongExpiresNaturallyAfterPresentationLease() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)

        assertTrue(policy.resolve(first, 1_000L, persistentKeepAlive = false).keepAlive)
        val expired = policy.resolve(first, 9_000L, persistentKeepAlive = false)
        assertFalse(expired.keepAlive)
        assertFalse(expired.presentationLeaseActive)
    }

    @Test
    fun newGenerationStartsFreshLeaseAfterPreviousSongExpired() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        policy.resolve(first, 1_000L, persistentKeepAlive = false)
        assertFalse(policy.resolve(first, 9_000L, persistentKeepAlive = false).keepAlive)

        val next = first.copy(
            session = ProjectionSessionIdentity("producer", 2, "track:2")
        )
        assertTrue(policy.resolve(next, 9_001L, persistentKeepAlive = false).keepAlive)
    }

    @Test
    fun finiteDurationBoundsOneContinuousPlayingSession() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)

        assertTrue(policy.resolve(bounded, 1_000L, persistentKeepAlive = true).keepAlive)
        assertTrue(policy.resolve(bounded, 300_000L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(bounded, 301_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun songChangeDoesNotResetFiniteDuration() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)
        assertTrue(policy.resolve(bounded, 1_000L, persistentKeepAlive = true).keepAlive)

        val next = bounded.copy(session = ProjectionSessionIdentity("producer", 2, "track:2"))
        assertFalse(policy.resolve(next, 302_000L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(next, 303_000L, persistentKeepAlive = false).keepAlive)
    }

    @Test
    fun nonPlayingEdgeStartsNewFiniteDuration() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)
        assertTrue(policy.resolve(bounded, 1_000L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(bounded, 302_000L, persistentKeepAlive = true).keepAlive)

        assertFalse(
            policy.resolve(bounded.copy(playing = false), 303_000L, persistentKeepAlive = true)
                .keepAlive
        )
        assertTrue(policy.resolve(bounded, 304_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun indefiniteDurationKeepsSessionAlive() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)

        assertTrue(policy.resolve(first, 1_000L, persistentKeepAlive = true).keepAlive)
        assertTrue(policy.resolve(first, 10_800_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun disabledMasterPolicyNeverStartsLease() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)

        assertFalse(policy.resolve(first.copy(keepAwake = false), 1_000L, false).keepAlive)
        assertFalse(policy.resolve(first.copy(aodEnabled = false), 1_000L, false).keepAlive)
        assertFalse(policy.resolve(first.copy(playing = false), 1_000L, false).keepAlive)
    }

    @Test
    fun unsyncedSongDoesNotSpendTheFiniteDurationOnceItsLeaseEnds() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)
        assertTrue(policy.resolve(bounded, 0L, persistentKeepAlive = false).keepAlive)
        assertFalse(policy.resolve(bounded, 8_000L, persistentKeepAlive = false).keepAlive)
        assertFalse(policy.resolve(bounded, 299_000L, persistentKeepAlive = false).keepAlive)

        val synced = bounded.copy(session = ProjectionSessionIdentity("producer", 2, "track:2"))
        assertTrue(policy.resolve(synced, 300_000L, persistentKeepAlive = true).keepAlive)
        // 8 s of lease were really held, so 292 s remain.
        assertTrue(policy.resolve(synced, 591_999L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(synced, 592_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun unsyncedSongDoesNotRefillASpentDuration() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)
        assertTrue(policy.resolve(bounded, 0L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(bounded, 300_000L, persistentKeepAlive = true).keepAlive)

        val unsynced = bounded.copy(session = ProjectionSessionIdentity("producer", 2, "track:2"))
        assertFalse(policy.resolve(unsynced, 301_000L, persistentKeepAlive = false).keepAlive)
        assertFalse(policy.resolve(unsynced, 320_000L, persistentKeepAlive = false).keepAlive)
        val synced = bounded.copy(session = ProjectionSessionIdentity("producer", 3, "track:3"))
        assertFalse(policy.resolve(synced, 330_000L, persistentKeepAlive = true).keepAlive)
    }

    @Test
    fun leaseCountsOnlyToItsEndWhenNoDecisionArrivesUntilMuchLater() {
        val policy = AodPowerSessionPolicy(songChangeLeaseMs = 8_000L)
        val bounded = first.copy(keepAliveDurationMs = 300_000L)
        assertTrue(policy.resolve(bounded, 0L, persistentKeepAlive = false).keepAlive)

        val synced = bounded.copy(session = ProjectionSessionIdentity("producer", 2, "track:2"))
        assertTrue(policy.resolve(synced, 400_000L, persistentKeepAlive = true).keepAlive)
        assertTrue(policy.resolve(synced, 691_999L, persistentKeepAlive = true).keepAlive)
        assertFalse(policy.resolve(synced, 692_000L, persistentKeepAlive = true).keepAlive)
    }
}
