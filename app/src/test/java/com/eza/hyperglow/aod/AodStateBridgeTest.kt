package com.eza.hyperglow.aod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AodStateBridgeTest {
    @Test
    fun normalizedPublicationPreservesBothSourceRowOrdinals() {
        val incoming = state().copy(sourceRowOrdinal = 0, secondLine = AodDisplaySecondLine(
            text = "other", lineStartMs = 100L, lineEndMs = 200L, sourceRowOrdinal = 1
        ))
        val normalized = normalizeAodDisplayState(incoming)
        val published = encodeNormalizedAodStatePublication(normalized, 9L, 10L).message
            as AodStateWireMessage.Snapshot
        assertEquals(0, published.value.sourceRowOrdinal)
        assertEquals(1, published.value.secondLine?.sourceRowOrdinal)
        assertTrue(shouldRepublish(incoming, incoming.copy(sourceRowOrdinal = 2)))
    }

    @Test
    fun identicalStateIsSuppressed() {
        val state = state()

        assertFalse(shouldRepublish(state, state.copy(positionMs = 1_100L, sampledAtElapsedMs = 1_100L)))
    }

    @Test
    fun discontinuousPositionForcesPublish() {
        val last = state(positionMs = 1_000L, sampledAtElapsedMs = 1_000L)
        val next = last.copy(positionMs = 1_851L, sampledAtElapsedMs = 1_100L)

        assertTrue(shouldRepublish(last, next))
    }

    @Test
    fun transportedRangesSurviveTrimmedDisplayMapping() {
        assertEquals(0 to 4, trimAodSourceRange(6, 4, 2, 2, 6))
        assertEquals(-1 to -1, trimAodSourceRange(6, 4, 2, -1, -1))
        assertEquals(-1 to -1, trimAodSourceRange(6, 4, 2, 4, 2))
    }

    @Test
    fun speedChangeForcesPublish() {
        val last = state()

        assertTrue(shouldRepublish(last, last.copy(speed = 1.25f)))
    }

    @Test
    fun adaptiveSectioningDefaultsOnAndChangesRepublishState() {
        val last = state()

        assertTrue(last.adaptiveSectioning)
        assertTrue(shouldRepublish(last, last.copy(adaptiveSectioning = false)))
    }

    @Test
    fun burnInScheduleChangesRepublishState() {
        val last = state()

        assertTrue(shouldRepublish(last, last.copy(burnInPattern = "four_corner")))
        assertTrue(shouldRepublish(last, last.copy(burnInIntervalMs = 120_000L)))
    }

    @Test
    fun pausedHiddenThenTerminalHiddenRepublishes() {
        val paused = AodDisplayState(visible = false, pauseRetentionEligible = true)

        assertTrue(shouldRepublish(paused, paused.copy(pauseRetentionEligible = false)))
    }

    @Test
    fun utf16TruncationNeverSplitsEmojiSurrogatePair() {
        val source = "x".repeat(AodStateWireLimits.MAX_LYRIC_CHARS - 1) + "😀"

        val normalized = normalizeAodDisplayState(state().copy(original = source))

        assertEquals(AodStateWireLimits.MAX_LYRIC_CHARS - 1, normalized.original.length)
        assertTrue(normalized.original.isNotEmpty())
        assertTrue(AodStateWireCodec.encode(
            encodeNormalizedAodStatePublication(normalized, 9L, 10L).message
        ) != null)
    }

    @Test
    fun keepAliveRefreshAlsoRefreshesReconnectReplayTimestamp() {
        val current = requireNotNull(
            encodeNormalizedAodStatePublication(
                normalizeAodDisplayState(state()),
                revision = 9L,
                updatedAtElapsedMs = 10L
            ).message as? AodStateWireMessage.Snapshot
        )

        val refreshed = refreshAodStateWireSnapshot(current, updatedAtElapsedMs = 4_010L)

        assertEquals(4_010L, refreshed.updatedAtElapsedMs)
        assertEquals(current.value, refreshed.value)
        assertEquals(current.revision, refreshed.revision)
    }

    @Test
    fun hiddenPlaybackRefreshOnlyRefreshesActiveProvisionalHiddenState() {
        val provisional = AodStateWireMessage.Hidden(
            revision = 8L,
            userId = 0,
            updatedAtElapsedMs = 1_000L,
            keepAlive = true,
            wakeSignal = 0L,
            playbackActive = true,
            pauseRetentionEligible = false
        )
        val confirmedPause = provisional.copy(playbackActive = false, pauseRetentionEligible = true)

        val refreshed = refreshHiddenPlaybackMessage(provisional, updatedAtElapsedMs = 2_500L)

        assertEquals(2_500L, refreshed?.updatedAtElapsedMs)
        assertEquals(provisional.revision, refreshed?.revision)
        assertEquals(true, refreshed?.playbackActive)
        assertEquals(null, refreshHiddenPlaybackMessage(confirmedPause, updatedAtElapsedMs = 2_500L))
    }

    @Test
    fun fullSnapshotIsRepublishedOnItsOwnCadence() {
        assertTrue(shouldRepublishFullSnapshot(nowElapsedMs = 10L, lastFullPublishAtElapsedMs = Long.MIN_VALUE))
        assertFalse(shouldRepublishFullSnapshot(nowElapsedMs = 4_000L, lastFullPublishAtElapsedMs = 0L))
        assertTrue(shouldRepublishFullSnapshot(nowElapsedMs = 4_500L, lastFullPublishAtElapsedMs = 0L))
        assertTrue(shouldRepublishFullSnapshot(nowElapsedMs = 9_000L, lastFullPublishAtElapsedMs = 0L))
    }

    @Test
    fun roundedDocumentTimestampsPastStateDurationStayVisibleAndEncode() {
        val state = state().copy(
            keepAlive = true,
            durationMs = 280_757L,
            positionMs = 280_500L,
            lineStartMs = 278_000L,
            lineEndMs = 280_950L,
            words = listOf(AodDisplayWord("end", "", 280_400L, 280_950L, true, 0, 3)),
            secondLine = AodDisplaySecondLine(
                text = "echo",
                lineStartMs = 279_000L,
                lineEndMs = 281_000L,
                words = listOf(AodDisplayWord("echo", "", 279_000L, 281_000L, true, 0, 4)),
                sourceRowOrdinal = 1
            ),
            sourceRowOrdinal = 0
        )

        val normalized = normalizeAodDisplayState(state)
        val publication = encodeNormalizedAodStatePublication(normalized, 12L, 1_000L)
        val snapshot = publication.message as AodStateWireMessage.Snapshot

        assertTrue(snapshot.keepAlive)
        assertEquals(280_757L, snapshot.value.lineEndMs)
        assertEquals(280_757L, snapshot.value.words.single().endMs)
        assertEquals(280_757L, snapshot.value.secondLine?.lineEndMs)
        assertEquals(280_757L, snapshot.value.secondLine?.words?.single()?.endMs)
        assertEquals(snapshot, AodStateWireCodec.decode(publication.envelope))
    }

    @Test
    fun nonFiniteLayoutGroupConfidenceAndLoneSurrogatesSanitizeInsteadOfDroppingSnapshot() {
        val state = state().copy(
            keepAlive = true,
            original = "ab\uD83Dcd",
            metadata = "song\uDC00title",
            words = listOf(AodDisplayWord("ab\uD83D", "r\uDC00", 0L, 1_000L, true, 0, 3)),
            ruby = listOf(AodDisplayRuby(0, 2, "fu\uD83D")),
            layoutGroups = listOf(AodDisplayLayoutGroup(0, 5, "phrase\uDC00", true, Double.NaN)),
            secondLine = AodDisplaySecondLine(
                text = "xy\uD83Dz",
                lineStartMs = 0L,
                lineEndMs = 1_000L,
                layoutGroups = listOf(AodDisplayLayoutGroup(0, 4, "bg", true, Double.POSITIVE_INFINITY)),
                sourceRowOrdinal = 1
            ),
            sourceRowOrdinal = 0
        )

        val normalized = normalizeAodDisplayState(state)
        val publication = encodeNormalizedAodStatePublication(normalized, 13L, 1_000L)
        val snapshot = publication.message as AodStateWireMessage.Snapshot

        assertEquals("ab\uFFFDcd", snapshot.value.original)
        assertEquals(0.0, snapshot.value.layoutGroups.single().confidence, 0.0)
        assertEquals("xy\uFFFDz", snapshot.value.secondLine?.text)
        assertEquals(0.0, snapshot.value.secondLine?.layoutGroups?.single()?.confidence ?: -1.0, 0.0)
        assertEquals(snapshot, AodStateWireCodec.decode(publication.envelope))
    }

    @Test
    fun aggregateOverflowPublishesHiddenFailClosedRevision() {
        val normalized = normalizeAodDisplayState(
            state().copy(
                keepAlive = true,
                words = List(100) {
                    AodDisplayWord("x".repeat(500), "", 0L, 1L, false)
                }
            )
        )

        val publication = encodeNormalizedAodStatePublication(normalized, 9L, 10L)

        assertTrue(publication.message is AodStateWireMessage.Hidden)
        assertFalse(publication.message.keepAlive)
        assertEquals(9L, publication.message.revision)
        assertEquals(publication.message, AodStateWireCodec.decode(publication.envelope))
    }

    private fun state(
        positionMs: Long = 1_000L,
        sampledAtElapsedMs: Long = 1_000L
    ) = AodDisplayState(
        visible = true,
        original = "line",
        lineStartMs = 0L,
        lineEndMs = 2_000L,
        durationMs = 2_000L,
        positionMs = positionMs,
        sampledAtElapsedMs = sampledAtElapsedMs
    )
}
