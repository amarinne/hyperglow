package com.eza.hyperglow.aod

import com.eza.hyperglow.bridge.SpicyBridgeState
import com.eza.hyperglow.bridge.SpicyBridgeStore
import com.eza.hyperglow.bridge.SpicyBridgeDocument
import com.eza.hyperglow.bridge.SpicyBridgeRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class AodProjectionLifecycleTest {
    @Test
    fun supersededSameSessionSampleKeepsTheTickerButCannotPublishOldContent() {
        val sample = state()
        val current = sample.copy(sequence = 2L, receivedAtElapsedMs = 20L)
        val guard = ProjectionPublicationGuard()
        val token = requireNotNull(guard.begin(sample))

        assertTrue(shouldSkipSupersededProjectionSample(sample, current, 20L))
        assertTrue(isFreshProjectionSession(current, token.session, 20L))
        assertNotNull(guard.current(current))
        assertFalse(guard.canPublish(token, sample, current, null, null))
        assertTrue(guard.canPublish(token, current, current, null, null))
    }

    @Test
    fun supersededPauseAndResumeEdgesDeferToTheCurrentSameSessionSample() {
        val playing = state()
        val paused = playing.copy(sequence = 2L, playing = false)
        assertTrue(shouldSkipSupersededProjectionSample(playing, paused, 20L))
        assertTrue(shouldSkipSupersededProjectionSample(paused, playing, 20L))
        assertFalse(shouldSkipSupersededProjectionSample(paused, paused, 20L))
    }

    @Test
    fun changedOrMissingSessionsCannotSoftSkipOrContinueTheTicker() {
        val sample = state()
        val session = ProjectionSessionIdentity.from(sample)
        val replacements = listOf(
            null,
            sample.copy(producerId = "other"),
            sample.copy(generation = sample.generation + 1),
            sample.copy(trackUri = "spotify:track:other")
        )
        for (current in replacements) {
            assertFalse(shouldSkipSupersededProjectionSample(sample, current, 20L))
            assertFalse(isFreshProjectionSession(current, session, 20L))
        }
    }

    @Test
    fun expiredSameSessionSamplesCannotSoftSkipOrContinueTheTicker() {
        val sample = state()
        val current = sample.copy(sequence = 2L)
        val boundary = current.receivedAtElapsedMs + SpicyBridgeStore.STALE_AFTER_MS
        val session = ProjectionSessionIdentity.from(sample)

        assertTrue(shouldSkipSupersededProjectionSample(sample, current, boundary))
        assertTrue(isFreshProjectionSession(current, session, boundary))
        assertFalse(shouldSkipSupersededProjectionSample(sample, current, boundary + 1L))
        assertFalse(isFreshProjectionSession(current, session, boundary + 1L))
        assertFalse(shouldSkipSupersededProjectionSample(current, current, boundary))
    }

    @Test
    fun releaseBetweenValidationAndCommitWinsOverTheVisiblePublication() {
        val guard = ProjectionPublicationGuard()
        val state = state()
        val token = requireNotNull(guard.begin(state))
        val validated = CountDownLatch(1)
        val commit = CountDownLatch(1)
        val releasing = CountDownLatch(1)
        val released = CountDownLatch(1)
        val publication = AtomicReference("initial")
        val failure = AtomicReference<Throwable?>()
        val publisher = Thread {
            try {
                guard.publishIfCurrent(
                    validate = {
                        guard.canPublish(token, state, state, null, null).also {
                            assertTrue(it)
                            validated.countDown()
                        }
                    },
                    publish = {
                        assertTrue(commit.await(5, TimeUnit.SECONDS))
                        publication.set("visible")
                    }
                )
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        val release = Thread {
            try {
                releasing.countDown()
                guard.invalidate()
                publication.set("hidden")
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                released.countDown()
            }
        }
        publisher.start()
        try {
            assertTrue(validated.await(5, TimeUnit.SECONDS))
            release.start()
            assertTrue(releasing.await(5, TimeUnit.SECONDS))
            // Resume only after release has finished or is blocked by the in-progress commit.
            // This forces the old check/commit gap without relying on a scheduling delay.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (released.count != 0L && release.state != Thread.State.BLOCKED) {
                assertTrue("Release must reach invalidation", System.nanoTime() < deadline)
                Thread.yield()
            }
        } finally {
            commit.countDown()
            publisher.join(5_000)
            if (release.state != Thread.State.NEW) release.join(5_000)
        }
        assertFalse(publisher.isAlive)
        assertFalse(release.isAlive)
        failure.get()?.let { throw AssertionError("Publication worker failed", it) }
        assertEquals("hidden", publication.get())
    }

    @Test
    fun releaseAfterPreliminaryValidationRejectsThePendingCommit() {
        val guard = ProjectionPublicationGuard()
        val state = state()
        val token = requireNotNull(guard.begin(state))
        assertTrue(guard.canPublish(token, state, state, null, null))
        guard.invalidate()
        var published = false

        assertFalse(guard.publishIfCurrent(
            validate = { guard.canPublish(token, state, state, null, null) },
            publish = { published = true }
        ))
        assertFalse(published)
    }

    @Test
    fun currentPublicationCommitsNormally() {
        val guard = ProjectionPublicationGuard()
        val state = state()
        val token = requireNotNull(guard.begin(state))
        var published = false
        assertTrue(guard.publishIfCurrent(
            validate = { guard.canPublish(token, state, state, null, null) },
            publish = { published = true }
        ))
        assertTrue(published)
    }

    @Test
    fun pauseConfirmationCoversTrackChangeGap() {
        assertEquals(5_000L, AodProjectionEngine.pauseConfirmWindowMs())
    }

    @Test
    fun pauseConfirmationHeartbeatsKeepProvisionalStateFreshUntilConfirmation() {
        val steps = AodProjectionEngine.pauseConfirmDelayStepsMs()
        assertEquals(AodProjectionEngine.pauseConfirmWindowMs(), steps.sum())
        assertTrue(steps.size > 1)
        assertTrue(steps.all { it < 5_000L })
        assertEquals(listOf(1_500L, 1_500L, 1_500L, 500L), steps)
    }

    @Test
    fun terminalInvalidationRejectsInFlightVisiblePublication() {
        val guard = ProjectionPublicationGuard()
        val state = state()
        val document = Any()
        val token = requireNotNull(guard.begin(state))

        guard.invalidate()

        assertFalse(guard.canPublish(token, state, state, document, document))
    }

    @Test
    fun newerSameSessionStateRejectsOlderCandidate() {
        val guard = ProjectionPublicationGuard()
        val first = state(sequence = 1L)
        val firstToken = requireNotNull(guard.begin(first))
        val newer = first.copy(sequence = 2L, receivedAtElapsedMs = 20L)
        val newerToken = requireNotNull(guard.begin(newer))
        val document = Any()

        assertFalse(guard.canPublish(firstToken, first, newer, document, document))
        assertTrue(guard.canPublish(newerToken, newer, newer, document, document))
    }

    @Test
    fun documentReplacementRejectsLayoutBuiltFromOldDocument() {
        val guard = ProjectionPublicationGuard()
        val state = state()
        val token = requireNotNull(guard.begin(state))
        val oldDocument = Any()
        val newDocument = Any()

        assertFalse(guard.canPublish(token, state, state, oldDocument, newDocument))
    }

    @Test
    fun sessionIdentityIncludesTrackAndCurrentTokenRejectsOldScheduler() {
        val guard = ProjectionPublicationGuard()
        val first = state(trackUri = "spotify:track:first")
        guard.begin(first)
        val switched = first.copy(trackUri = "spotify:track:second")

        guard.begin(switched)

        assertNotNull(guard.current(switched))
        assertTrue(guard.current(first) == null)
    }

    @Test
    fun cancelledDelayedReleaseCannotRetireNewSession() {
        val gate = ProjectionReleaseGate()
        val oldRelease = gate.schedule()

        gate.cancel()
        val newRelease = gate.schedule()

        assertFalse(gate.isCurrent(oldRelease))
        assertTrue(gate.isCurrent(newRelease))
    }

    @Test
    fun keepAliveTimingRequiresTimedTypeAndPositiveRowDuration() {
        assertTrue(AodProjectionEngine.hasActualLyricTiming(document("Line", 100L, 200L)))
        assertTrue(AodProjectionEngine.hasActualLyricTiming(document("Word", 100L, 200L)))
        assertTrue(AodProjectionEngine.hasActualLyricTiming(document("Syllable", 100L, 200L)))
        assertFalse(AodProjectionEngine.hasActualLyricTiming(document("Static", 100L, 200L)))
        assertFalse(AodProjectionEngine.hasActualLyricTiming(document("Line", 100L, 100L)))
        assertFalse(AodProjectionEngine.hasActualLyricTiming(document("Syllable", 0L, 0L)))
        assertFalse(
            AodProjectionEngine.hasActualLyricTiming(
                document("Line", 100L, 200L).copy(
                    rows = listOf(
                        SpicyBridgeRow(
                            role = "INTERLUDE",
                            startMs = 100L,
                            endMs = 200L,
                            fillEndMs = 200L,
                            alignedRight = false,
                            text = "...",
                            romanized = "",
                            translated = "",
                            words = emptyList()
                        )
                    )
                )
            )
        )
    }

    @Test
    fun keepAlivePolicyDefaultsToTimedButAllowsExplicitUnsyncedOverride() {
        assertTrue(AodProjectionEngine.shouldKeepAodAlive(true, true, true, false, true))
        assertFalse(AodProjectionEngine.shouldKeepAodAlive(true, true, true, false, false))
        assertTrue(AodProjectionEngine.shouldKeepAodAlive(true, true, true, true, false))
        assertFalse(AodProjectionEngine.shouldKeepAodAlive(false, true, true, true, true))
        assertFalse(AodProjectionEngine.shouldKeepAodAlive(true, false, true, true, true))
        assertFalse(AodProjectionEngine.shouldKeepAodAlive(true, true, false, true, true))
    }

    @Test
    fun songChangeAndLaterTimedAvailabilityHaveDistinctWakeSignals() {
        val state = state()
        val songChange = AodProjectionEngine.sessionWakeSignal(state, hasTimedLyrics = false)
        val timedAvailable = AodProjectionEngine.sessionWakeSignal(state, hasTimedLyrics = true)

        assertTrue(songChange != 0L)
        assertTrue(timedAvailable != 0L)
        assertTrue(songChange != timedAvailable)
    }

    @Test
    fun loadingPresentationPrefersCurrentMetadataOverAnyStaleLine() {
        assertEquals(
            "New song · Artist",
            AodProjectionEngine.playbackFallback(
                "loading",
                "previous lyric",
                "New song · Artist"
            )
        )
        assertEquals(
            "current lyric",
            AodProjectionEngine.playbackFallback("ready", "current lyric", "Song · Artist")
        )
    }

    @Test
    fun stillPlayingTransportGapKeepsTheKeepAliveIntentAsserted() {
        // A song change publishes a release that is still playing. Dropping keepalive there let the
        // SystemUI coordinator withdraw Xiaomi lifetime suppression for the length of the gap, and
        // a long boundary lost the panel inside that window.
        assertEquals(
            true,
            AodProjectionEngine.retainedTransportGapKeepAlive(
                playbackActive = true,
                lastKeepAliveIntent = true
            )
        )
    }

    @Test
    fun aRealReleaseCarriesNoKeepAliveIntent() {
        assertEquals(
            false,
            AodProjectionEngine.retainedTransportGapKeepAlive(
                playbackActive = false,
                lastKeepAliveIntent = true
            )
        )
        assertEquals(
            false,
            AodProjectionEngine.retainedTransportGapKeepAlive(
                playbackActive = true,
                lastKeepAliveIntent = false
            )
        )
    }

    @Test
    fun preservedTimedDocumentIsReusedWhileTheTrackStillMatches() {
        val document = document("Syllable", 100L, 200L)
        val sameSession = state()

        assertFalse(AodProjectionEngine.shouldClearMismatchedDocument(document, sameSession))
        // The producer advances its session bookkeeping while the previous document is still in
        // flight. Clearing there discarded a document nothing re-requests, and the rest of the song
        // projected untimed: no animated fill, keepalive reduced to the song-change lease.
        assertFalse(
            AodProjectionEngine.shouldClearMismatchedDocument(
                document,
                sameSession.copy(generation = sameSession.generation + 1)
            )
        )
        assertFalse(
            AodProjectionEngine.shouldClearMismatchedDocument(
                document,
                sameSession.copy(producerId = "producer-2")
            )
        )
        // A whole-second producer duration against a measured state duration is rounding, not a fault.
        assertFalse(
            AodProjectionEngine.shouldClearMismatchedDocument(
                document,
                sameSession.copy(durationMs = sameSession.durationMs + 243L)
            )
        )
        assertTrue(
            AodProjectionEngine.shouldClearMismatchedDocument(
                document,
                sameSession.copy(trackUri = "spotify:track:next")
            )
        )
        assertTrue(
            AodProjectionEngine.shouldClearMismatchedDocument(
                document,
                sameSession.copy(durationMs = sameSession.durationMs + 5_000L)
            )
        )
        assertFalse(AodProjectionEngine.shouldClearMismatchedDocument(null, sameSession))
    }

    @Test
    fun abandonedGapClearsOnlyTheDocumentCapturedWhenTheGapBegan() {
        val retained = document("Syllable", 100L, 200L)
        val replacement = retained.copy(processingVersion = 2)

        assertTrue(AodProjectionEngine.shouldClearRetainedDocument(retained, retained, null))
        assertFalse(AodProjectionEngine.shouldClearRetainedDocument(retained, replacement, null))
        assertFalse(AodProjectionEngine.shouldClearRetainedDocument(retained, retained, state()))
        assertFalse(AodProjectionEngine.shouldClearRetainedDocument(null, null, null))
    }

    private fun document(type: String, startMs: Long, endMs: Long) = SpicyBridgeDocument(
        producerId = "producer",
        generation = 7,
        trackUri = "spotify:track:test",
        provider = "test",
        language = "en",
        type = type,
        durationMs = 1_000L,
        processingVersion = 1,
        rows = listOf(
            SpicyBridgeRow(
                role = "LEAD",
                startMs = startMs,
                endMs = endMs,
                fillEndMs = endMs,
                alignedRight = false,
                text = "line",
                romanized = "",
                translated = "",
                words = emptyList()
            )
        )
    )

    private fun state(
        sequence: Long = 1L,
        trackUri: String = "spotify:track:test"
    ) = SpicyBridgeState(
        producerId = "producer",
        generation = 7,
        sequence = sequence,
        status = "ready",
        trackUri = trackUri,
        title = "title",
        artist = "artist",
        album = "album",
        imageId = "image",
        line = "line",
        romanizedLine = "reading",
        translatedLine = "translation",
        lineIndex = 0,
        positionMs = 100L,
        durationMs = 1_000L,
        sampledAtElapsedMs = 10L,
        speed = 1f,
        playing = true,
        receivedAtElapsedMs = 10L
    )
}
