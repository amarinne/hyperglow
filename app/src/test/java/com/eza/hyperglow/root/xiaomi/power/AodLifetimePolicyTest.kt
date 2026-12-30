package com.eza.hyperglow.root.xiaomi.power

import com.eza.hyperglow.root.aod.expirePausedAodKeepAlive
import com.eza.hyperglow.root.aod.hasTransportRetentionExpired
import com.eza.hyperglow.root.aod.isNewAodWakeSignal
import com.eza.hyperglow.root.aod.retainedAodSnapshotAfterUpdate
import com.eza.hyperglow.root.aod.retainedKeepAliveFromSignal
import com.eza.hyperglow.root.aod.shouldClearAodForMediaPlayerRemoval
import com.eza.hyperglow.root.aod.shouldRenderAodSnapshot
import com.eza.hyperglow.root.xiaomi.aod.shouldAnimateAodPosition
import com.eza.hyperglow.root.xiaomi.model.shouldRetryManagedAodPosition

import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.nextLyricRetentionAnchor
import com.eza.hyperglow.root.projection.stampTransportGapEdge
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AodLifetimePolicyTest {
    @Test
    fun stockMediaPlayerRemovalClearsLiveAndRetainedAodScenes() {
        assertTrue(shouldClearAodForMediaPlayerRemoval(wasPresent = true, isPresent = false))
        assertFalse(shouldClearAodForMediaPlayerRemoval(wasPresent = false, isPresent = false))
        assertFalse(shouldClearAodForMediaPlayerRemoval(wasPresent = true, isPresent = true))
    }

    @Test
    fun powerLifetimeDoesNotDependOnCanvasVisibility() {
        assertTrue(shouldActivateAodPowerLifetime(true, true, true))
        assertFalse(shouldActivateAodPowerLifetime(false, true, true))
        assertFalse(shouldActivateAodPowerLifetime(true, false, true))
        assertFalse(shouldActivateAodPowerLifetime(true, true, false))
    }

    @Test
    fun projectionStaleRetainsOnlyExistingKeepalive() {
        assertTrue(shouldRetainAodPowerOnProjectionStale(true))
        assertFalse(shouldRetainAodPowerOnProjectionStale(false))
    }

    @Test
    fun wakeSignalOnlyFiresForNewContentEvents() {
        assertFalse(isNewAodWakeSignal(9L, 0L))
        assertFalse(isNewAodWakeSignal(9L, 9L))
        assertTrue(isNewAodWakeSignal(0L, 9L))
        assertTrue(isNewAodWakeSignal(8L, 9L))
    }

    @Test
    fun newSongWakesOnlyWhileKeepaliveIsWanted() {
        fun wakes(keepAlive: Boolean, retry: Boolean = false, resume: Boolean = false) =
            shouldDispatchAodWake(newSignal = true, keepAlive, forceRetry = retry, resumeWake = resume)

        assertTrue(wakes(keepAlive = true))
        assertFalse(wakes(keepAlive = false))
        // Pressing play again is the user's own request and keeps its wake.
        assertTrue(wakes(keepAlive = false, resume = true))
        assertFalse(shouldDispatchAodWake(false, true, forceRetry = false, resumeWake = false))
        assertTrue(shouldDispatchAodWake(false, true, forceRetry = true, resumeWake = false))
    }

    @Test
    fun rejectedWakeStillConsumesIdentityBeforeOneDetachedRetry() {
        // The broker result does not define identity. A rejected first request must not become a
        // fresh normal request on every heartbeat; only the separate detached retry may re-arm it.
        assertTrue(isNewAodWakeSignal(Long.MIN_VALUE, 9L))
        assertFalse(isNewAodWakeSignal(9L, 9L))
        assertTrue(shouldRetryDetachedAodWake(false, true, 9L, Long.MIN_VALUE))
        assertFalse(shouldRetryDetachedAodWake(false, true, 9L, 9L))
    }

    @Test
    fun keepAlivePowerSessionSurvivesTransientHiddenEdgeAndRetriesDetachedWake() {
        val timed = LyricSnapshot(
            visible = true,
            playbackActive = true,
            keepAlive = true,
            lineStartMs = 1_000L,
            lineEndMs = 4_000L,
            original = "line"
        )
        val untimedKeepAlive = timed.copy(lineStartMs = 0L, lineEndMs = 0L)

        assertTrue(hasPersistentAodPowerIntent(timed))
        assertTrue(hasPersistentAodPowerIntent(untimedKeepAlive))
        assertFalse(hasPersistentAodPowerIntent(untimedKeepAlive.copy(keepAlive = false)))
        assertFalse(hasPersistentAodPowerIntent(untimedKeepAlive.copy(playbackActive = false)))
        assertTrue(shouldStartAodPowerGrace(true, true, true, true))
        assertFalse(shouldStartAodPowerGrace(true, false, true, true))
        assertFalse(shouldStartAodPowerGrace(true, true, true, false))
        assertTrue(shouldRetryDetachedAodWake(false, true, 9L, Long.MIN_VALUE))
        assertFalse(shouldRetryDetachedAodWake(false, true, 9L, 9L))
        assertFalse(shouldRetryDetachedAodWake(true, true, 9L, Long.MIN_VALUE))
        assertFalse(shouldRetryDetachedAodWake(false, false, 9L, Long.MIN_VALUE))
        assertFalse(shouldRetryDetachedAodWake(false, true, 0L, Long.MIN_VALUE))
        assertFalse(shouldAcceptKeepAliveHeartbeat(projectionVisible = false, graceActive = true))
        assertTrue(shouldAcceptKeepAliveHeartbeat(projectionVisible = true, graceActive = true))
        assertFalse(shouldAcceptKeepAliveHeartbeat(projectionVisible = false, graceActive = false))
    }

    @Test
    fun racedHideRecoversOnceAndNeverFightsXiaomiOwnedDisplayPower() {
        assertTrue(isAodDisplayOffState(1))
        assertFalse(isAodDisplayOffState(2))
        assertFalse(isAodDisplayOffState(3))
        assertFalse(isAodDisplayOffState(4))

        // The captured race: guard activates, presenting AOD vanishes 1.79 s later.
        assertTrue(
            shouldRecoverRacedAodHide(
                surfaceAttached = true,
                keepAliveRequested = true,
                recoveryPending = true,
                lifetimeActiveSinceElapsedMs = 1_000L,
                nowElapsedMs = 2_790L
            )
        )
        // One shot per activation: a second off edge in the same window does not re-wake.
        assertFalse(
            shouldRecoverRacedAodHide(
                surfaceAttached = true,
                keepAliveRequested = true,
                recoveryPending = false,
                lifetimeActiveSinceElapsedMs = 1_000L,
                nowElapsedMs = 2_790L
            )
        )
        // Past the hide animation, the off edge is Xiaomi's decision to keep.
        assertFalse(
            shouldRecoverRacedAodHide(
                surfaceAttached = true,
                keepAliveRequested = true,
                recoveryPending = true,
                lifetimeActiveSinceElapsedMs = 1_000L,
                nowElapsedMs = 1_000L + HIDE_RACE_RECOVERY_WINDOW_MS + 1L
            )
        )
        // Released keepalive, detached surface, and an unarmed guard never recover.
        assertFalse(
            shouldRecoverRacedAodHide(true, false, true, 1_000L, 2_000L)
        )
        assertFalse(
            shouldRecoverRacedAodHide(false, true, true, 1_000L, 2_000L)
        )
        assertFalse(
            shouldRecoverRacedAodHide(true, true, true, Long.MIN_VALUE, 2_000L)
        )
    }

    @Test
    fun managedPositionFallbackStopsRetryingAfterBoundedAttempts() {
        assertTrue(shouldRetryManagedAodPosition(0, 5))
        assertTrue(shouldRetryManagedAodPosition(4, 5))
        assertFalse(shouldRetryManagedAodPosition(5, 5))
    }

    @Test
    fun pausedAodSnapshotStaysVisibleButReleasesKeepAliveImmediately() {
        val live = LyricSnapshot(
            visible = true,
            playbackActive = true,
            keepAlive = true,
            positionFollowingEnabled = true,
            durationMs = 20_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val hidden = live.copy(
            visible = false,
            playbackActive = false,
            pauseRetentionEligible = true,
            updatedAtElapsedMs = 3_000L,
            keepAlive = false
        )
        val retained = retainedAodSnapshotAfterUpdate(hidden, live, null, null, true, 3_000L, 30_000L)!!

        assertTrue(retained.visible)
        assertFalse(retained.keepAlive)
        assertTrue(retained.positionFollowingEnabled)
        assertEquals(6_000L, retained.positionMs)
        assertEquals(0f, retained.speed)
        assertEquals(
            retained,
            retainedAodSnapshotAfterUpdate(hidden, null, retained, null, true, 8_000L, 30_000L)
        )
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(hidden, null, retained, null, true, 33_000L, 30_000L)
        )
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(hidden, live, retained, null, false, 8_000L, 30_000L)
        )
    }

    @Test
    fun sharedPauseLingerSupportsImmediateBoundedAndIndefiniteModes() {
        val live = LyricSnapshot(
            visible = true,
            playbackActive = true,
            durationMs = 20_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val paused = live.copy(
            visible = false,
            playbackActive = false,
            pauseRetentionEligible = true,
            updatedAtElapsedMs = 3_000L
        )

        assertEquals(null, retainedAodSnapshotAfterUpdate(paused, live, null, null, true, 3_000L, 0L))
        listOf(5_000L, 10_000L, 30_000L).forEach { duration ->
            val retained = retainedAodSnapshotAfterUpdate(
                paused, live, null, null, true, 3_000L, duration
            )!!
            assertTrue(retainedAodSnapshotAfterUpdate(
                paused, null, retained, null, true, 3_000L + duration - 1L, duration
            ) != null)
            assertEquals(null, retainedAodSnapshotAfterUpdate(
                paused, null, retained, null, true, 3_000L + duration, duration
            ))
        }
        val indefinite = retainedAodSnapshotAfterUpdate(paused, live, null, null, true, 3_000L, -1L)!!
        assertEquals(
            indefinite,
            retainedAodSnapshotAfterUpdate(paused, null, indefinite, null, true, Long.MAX_VALUE, -1L)
        )
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(paused, live, null, null, true, 8_000L, 5_000L)
        )
    }

    @Test
    fun replayedPausedStateCannotRestartTheLingerFromItsOwnPublishTime() {
        // The producer republishes the same paused state whenever Spotify revises it, and every
        // publish carries a fresh updatedAtElapsedMs. Anchoring to the message re-froze the lyric
        // each time, so a track paused minutes ago came back for another full linger the moment
        // another player touched the media session — a stale lyric over someone else's AOD.
        val live = LyricSnapshot(
            visible = true,
            playbackActive = true,
            durationMs = 300_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val pausedAt = 3_000L
        val paused = live.copy(
            visible = false,
            playbackActive = false,
            pauseRetentionEligible = true,
            updatedAtElapsedMs = pausedAt
        )
        val anchor = nextLyricRetentionAnchor(paused, null, pausedAt)!!
        assertEquals(pausedAt, anchor.atElapsedMs)
        assertTrue(anchor.pauseRetentionEligible)

        val retained = retainedAodSnapshotAfterUpdate(
            paused, live, null, anchor, true, pausedAt, 5_000L
        )!!
        assertEquals(pausedAt, retained.sampledAtElapsedMs)

        // 60 s later the producer republishes the pause with a current timestamp. The anchor is
        // unchanged, so the linger stays expired instead of restarting.
        val republished = paused.copy(updatedAtElapsedMs = 63_000L)
        val replayedAnchor = nextLyricRetentionAnchor(republished, anchor, 63_000L)
        assertEquals(anchor, replayedAnchor)
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(
                republished, live, null, replayedAnchor, true, 63_000L, 5_000L
            )
        )

        // Playback resuming ends the episode, and the next real pause anchors afresh.
        assertEquals(null, nextLyricRetentionAnchor(live, anchor, 64_000L))
        assertEquals(
            65_000L,
            nextLyricRetentionAnchor(
                paused.copy(updatedAtElapsedMs = 65_000L), null, 65_000L
            )?.atElapsedMs
        )
    }

    @Test
    fun stillPlayingTransportGapRetentionIsBoundedByThePowerGrace() {
        // A hidden edge marked still playing is a transport gap. Nothing else measures it once the
        // producer keeps republishing the gap, so the frozen lyric has to expire on the gap's own
        // bound rather than living on an edge that keeps moving forward.
        val live = LyricSnapshot(
            visible = true,
            playbackActive = true,
            keepAlive = true,
            durationMs = 300_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val gap = live.copy(visible = false, updatedAtElapsedMs = 2_000L)
        val anchor = nextLyricRetentionAnchor(gap, null, 2_000L)!!
        assertFalse(anchor.pauseRetentionEligible)

        assertTrue(
            retainedAodSnapshotAfterUpdate(gap, live, null, anchor, true, 2_000L, 5_000L) != null
        )
        assertEquals(
            anchor,
            nextLyricRetentionAnchor(gap.copy(updatedAtElapsedMs = 40_000L), anchor, 40_000L)
        )
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(
                gap.copy(updatedAtElapsedMs = 40_000L), live, null, anchor, true, 40_000L, 5_000L
            )
        )
    }

    @Test
    fun transportRetentionAnchorUsesTheProjectionStampedEdgeAfterReattach() {
        val live = LyricSnapshot(
            revision = 7L,
            trackGeneration = 3L,
            visible = true,
            playbackActive = true,
            keepAlive = true,
            updatedAtElapsedMs = 1_000L,
            sampledAtElapsedMs = 1_000L,
            original = "line"
        )
        val firstGap = stampTransportGapEdge(
            live,
            live.copy(visible = false, updatedAtElapsedMs = 2_000L)
        )
        val heartbeatRefreshed = firstGap.copy(updatedAtElapsedMs = 40_000L)
        val rebuiltAnchor = nextLyricRetentionAnchor(heartbeatRefreshed, null, 40_000L)

        assertEquals(2_000L, firstGap.transportGapStartedAtElapsedMs)
        assertEquals(2_000L, rebuiltAnchor?.atElapsedMs)
        assertEquals(
            null,
            retainedAodSnapshotAfterUpdate(
                heartbeatRefreshed,
                live,
                null,
                rebuiltAnchor,
                true,
                40_000L,
                5_000L
            )
        )
    }

    @Test
    fun authoritativeHeartbeatRestoresRetainedPowerOnlyBeforeAbsoluteExpiry() {
        val retained = LyricSnapshot(
            revision = 9L,
            visible = true,
            playbackActive = true,
            keepAlive = false,
            sampledAtElapsedMs = 1_000L,
            original = "line"
        )

        assertTrue(retainedKeepAliveFromSignal(retained, authoritativeKeepAlive = true))
        assertFalse(retainedKeepAliveFromSignal(retained, authoritativeKeepAlive = false))
        assertFalse(hasTransportRetentionExpired(retained, 30_999L))
        assertTrue(hasTransportRetentionExpired(retained, 31_000L))

        val paused = retained.copy(playbackActive = false, pauseRetentionEligible = true)
        assertFalse(retainedKeepAliveFromSignal(paused, authoritativeKeepAlive = true))
    }

    @Test
    fun delayedHideReplaysOnlyForInactiveCurrentControllerGeneration() {
        assertTrue(shouldReplaySuppressedPolicyHide(false, 4L, 4L, true))
        assertFalse(shouldReplaySuppressedPolicyHide(true, 4L, 4L, true))
        assertFalse(shouldReplaySuppressedPolicyHide(false, 3L, 4L, true))
        assertFalse(shouldReplaySuppressedPolicyHide(false, 4L, 4L, false))
        assertFalse(shouldReplaySuppressedPolicyHide(false, -1L, 4L, true))
    }

    @Test
    fun unchangedManagedPositionIsReassertedWithoutAnimation() {
        assertFalse(shouldAnimateAodPosition(true, overridden = true, placementChanged = false))
        assertTrue(shouldAnimateAodPosition(true, overridden = true, placementChanged = true))
        assertTrue(shouldAnimateAodPosition(true, overridden = false, placementChanged = false))
        assertFalse(shouldAnimateAodPosition(false, overridden = true, placementChanged = true))
    }

    @Test
    fun sameSongResumeAfterPauseTurnsAodOffWakesWithBoundedCooldown() {
        // First resume of the same song after a pause turned AOD off wakes immediately.
        assertTrue(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )

        // Rapid pocket/double-tap pause-resume inside the cooldown window is suppressed.
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = 10_000L,
                nowElapsedMs = 10_000L + SAME_SONG_RESUME_WAKE_COOLDOWN_MS - 1L
            )
        )

        // Once the bounded cooldown elapses, another same-song resume after AOD turned off wakes.
        assertTrue(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = 10_000L,
                nowElapsedMs = 10_000L + SAME_SONG_RESUME_WAKE_COOLDOWN_MS
            )
        )

        // If AOD stayed on, or no pause preceded resume, or the signal is new/zero/disallowed,
        // same-song resume wake stays off.
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = true,
                aodOff = false,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = false,
                aodOff = true,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 42L,
                incomingSignal = 99L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = true,
                previousSignal = 0L,
                incomingSignal = 0L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )
        assertFalse(
            shouldWakeOnSameSongResume(
                allowed = false,
                previousSignal = 42L,
                incomingSignal = 42L,
                pausedBeforeResume = true,
                aodOff = true,
                lastResumeWakeElapsedMs = Long.MIN_VALUE,
                nowElapsedMs = 10_000L
            )
        )
    }

    /**
     * Pause, resume, pause, resume within the cooldown on a detached AOD. The refused second resume
     * used to be granted 1.5 s later by the first keepalive heartbeat.
     */
    @Test
    fun refusedResumeStaysRefusedOnTheRetryAndRecoveryPaths() {
        val signal = 42L
        fun resume(lastResume: Long, now: Long) = shouldWakeOnSameSongResume(
            allowed = true,
            previousSignal = signal,
            incomingSignal = signal,
            pausedBeforeResume = true,
            aodOff = true,
            lastResumeWakeElapsedMs = lastResume,
            nowElapsedMs = now
        )
        assertTrue(resume(Long.MIN_VALUE, 20_000L))
        assertFalse(resume(20_000L, 35_000L))

        // Before: the retry identity was untouched, so the heartbeat dispatched. After: consumed.
        assertTrue(shouldRetryDetachedAodWake(false, true, signal, Long.MIN_VALUE))
        assertFalse(shouldRetryDetachedAodWake(false, true, signal, lastRetriedSignal = signal))

        assertTrue(isSameSongResumeCooldownActive(20_000L, 35_000L))
        assertFalse(isSameSongResumeCooldownActive(20_000L, 50_000L))
        assertFalse(isSameSongResumeCooldownActive(Long.MIN_VALUE, 0L))
        assertTrue(settlesSameSongResume(true, aodOff = true, cooldownActive = true))
        assertTrue(settlesSameSongResume(true, aodOff = false, cooldownActive = true))
    }

    /** The hide after a confirmed pause starts 500 ms later, so the resume can still see a lit AOD. */
    @Test
    fun resumeThatBeatsTheHideKeepsItsRecoveryPaths() {
        assertFalse(settlesSameSongResume(true, aodOff = false, cooldownActive = false))
        assertTrue(settlesSameSongResume(true, aodOff = true, cooldownActive = false))
        assertFalse(settlesSameSongResume(false, aodOff = true, cooldownActive = true))
    }
}
