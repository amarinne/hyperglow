package com.eza.hyperglow.aod

import java.nio.ByteBuffer
import com.eza.hyperglow.root.projection.LyricProjectionMessage
import com.eza.hyperglow.root.projection.toLyricProjectionMessage
import com.eza.hyperglow.root.projection.normalizeLyricSnapshot
import com.eza.hyperglow.root.render.toAodCanvasContent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AodStateWireCodecTest {
    @Test
    fun absentCompanionRejectsKnownCompanionOrdinal() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val body = requireNotNull(envelope.body).copyOf()
        ByteBuffer.wrap(body).putInt(body.size - 4, 0)
        assertNull(AodStateWireCodec.decode(envelope.copy(body = body)))
    }

    @Test
    fun coTimedRowIdentitySurvivesCodecProjectionNormalizationAndMapping() {
        val base = snapshotValue().copy(sourceRowOrdinal = 0)
        val message = snapshotMessage(base.copy(secondLine = AodStateWireSecondLine(
            "other", "", "", false, base.lineStartMs, base.lineEndMs,
            emptyList(), emptyList(), emptyList(), 1
        )))
        val decoded = requireNotNull(AodStateWireCodec.encode(message))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot
        assertEquals(message, decoded)
        val projected = decoded.toLyricProjectionMessage() as LyricProjectionMessage.Snapshot
        val normalized = normalizeLyricSnapshot(projected.value)
        assertEquals(0, normalized.sourceRowOrdinal)
        assertEquals(1, normalized.secondLine?.sourceRowOrdinal)
        val canvas = normalized.toAodCanvasContent()
        assertEquals(0, canvas.sourceRowOrdinal)
        assertEquals(1, canvas.secondLine?.sourceRowOrdinal)
    }

    @Test
    fun sourceRowOrdinalBoundsAndDuplicateKnownIdentityAreRejected() {
        val base = snapshotValue().copy(sourceRowOrdinal = 4999)
        val second = AodStateWireSecondLine(
            "second", "", "", false, base.lineStartMs, base.lineEndMs,
            emptyList(), emptyList(), emptyList(), 0
        )
        val valid = requireNotNull(AodStateWireCodec.encode(snapshotMessage(base.copy(secondLine = second))))
        for (ordinal in listOf(-2, 5000)) {
            assertNull(AodStateWireCodec.encode(snapshotMessage(base.copy(sourceRowOrdinal = ordinal))))
            assertNull(AodStateWireCodec.encode(snapshotMessage(base.copy(secondLine = second.copy(sourceRowOrdinal = ordinal)))))
            for (offset in listOf(8, 4)) {
                val body = requireNotNull(valid.body).copyOf()
                ByteBuffer.wrap(body).putInt(body.size - offset, ordinal)
                assertNull(AodStateWireCodec.decode(valid.copy(body = body)))
            }
        }
        assertNull(AodStateWireCodec.encode(snapshotMessage(base.copy(secondLine = second.copy(sourceRowOrdinal = 4999)))))
        val duplicateBody = requireNotNull(valid.body).copyOf()
        ByteBuffer.wrap(duplicateBody).putInt(duplicateBody.size - 4, 4999)
        assertNull(AodStateWireCodec.decode(valid.copy(body = duplicateBody)))
    }

    @Test
    fun bodyVersionTenPreservesMetadataLayoutAndDefaultsOrdinals() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage(
            snapshotValue().copy(sourceRowOrdinal = 3, metadataLayout = "single")
        )))
        val current = requireNotNull(envelope.body)
        val old = current.copyOf(current.size - 8)
        ByteBuffer.wrap(old).putInt(4, 10)
        val decoded = AodStateWireCodec.decode(envelope.copy(body = old)) as AodStateWireMessage.Snapshot
        assertEquals("single", decoded.value.metadataLayout)
        assertEquals(-1, decoded.value.sourceRowOrdinal)
    }

    @Test
    fun validSnapshotAndKeepAliveRoundTripWithoutAndroidBundle() {
        val snapshot = snapshotMessage(
            value = snapshotValue(
                original = "line",
                romanized = "romanized",
                translated = "translated",
                metadata = "track · artist",
                words = listOf(AodStateWireWord("li", "ri", 10L, 20L, true, 0, 2)),
                ruby = listOf(AodStateWireRuby(0, 2, "reading")),
                layoutGroups = listOf(AodStateWireLayoutGroup(0, 4, "phrase", true, 0.75))
            )
        )
        val snapshotEnvelope = AodStateWireCodec.encode(snapshot)

        assertEquals(snapshot, snapshotEnvelope?.let(AodStateWireCodec::decode))

        val keepAlive = AodStateWireMessage.KeepAlive(
            revision = 7L,
            userId = 10,
            updatedAtElapsedMs = 900L,
            keepAlive = true,
            wakeSignal = 44L,
            playbackActive = true
        )
        val keepAliveEnvelope = AodStateWireCodec.encode(keepAlive)
            ?.copy(body = byteArrayOf(1, 2, 3))

        assertEquals(keepAlive, keepAliveEnvelope?.let(AodStateWireCodec::decode))

        val paused = AodStateWireMessage.Hidden(
            revision = 8L,
            userId = 10,
            updatedAtElapsedMs = 901L,
            keepAlive = false,
            wakeSignal = 0L,
            pauseRetentionEligible = true
        )
        assertEquals(paused, AodStateWireCodec.encode(paused)?.let(AodStateWireCodec::decode))
    }

    @Test
    fun suppressAndRotateFlagsRoundTrip() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(
                suppressStockAodContent = true,
                aodRotateWithDevice = true,
                aodRotationMode = AOD_ROTATION_MODE_AUTO
            )
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertTrue(decoded.value.suppressStockAodContent)
        assertTrue(decoded.value.aodRotateWithDevice)
        assertEquals(AOD_ROTATION_MODE_AUTO, decoded.value.aodRotationMode)
    }

    @Test
    fun canvasAnchorRoundTrip() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(aodCanvasAnchor = 0.2f)
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals(0.2f, decoded.value.aodCanvasAnchor, 0f)
    }

    @Test
    fun rotationSettleRoundTrip() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(aodRotationSettleMs = 5_000L)
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals(5_000L, decoded.value.aodRotationSettleMs)
    }

    @Test
    fun landscapeFieldsRoundTrip() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(
                aodCanvasAnchorLandscape = 0.2f,
                aodLandscapeTextScale = 1.5f,
                aodCanvasPaddingDp = 16,
                aodCanvasPaddingXPercent = 5f,
                aodCanvasPaddingYPercent = 10f,
                aodCanvasPaddingPortraitXPercent = 3f,
                aodCanvasPaddingPortraitYPercent = 4f,
                aodCanvasPaddingLandscapeXPercent = 6f,
                aodCanvasPaddingLandscapeYPercent = 7f
            )
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals(0.2f, decoded.value.aodCanvasAnchorLandscape, 0f)
        assertEquals(1.5f, decoded.value.aodLandscapeTextScale, 0f)
        assertEquals(16, decoded.value.aodCanvasPaddingDp)
        assertEquals(5f, decoded.value.aodCanvasPaddingXPercent, 0f)
        assertEquals(10f, decoded.value.aodCanvasPaddingYPercent, 0f)
        assertEquals(3f, decoded.value.aodCanvasPaddingPortraitXPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingPortraitYPercent, 0f)
        assertEquals(6f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
        assertEquals(7f, decoded.value.aodCanvasPaddingLandscapeYPercent, 0f)
    }

    @Test
    fun secondLineInvalidRangesConfidenceAndBudgetOverflowFailClosed() {
        val validSecond = AodStateWireSecondLine(
            text = "second",
            romanized = "rom",
            translated = "tr",
            alignedRight = false,
            lineStartMs = 15L,
            lineEndMs = 25L,
            words = listOf(AodStateWireWord("sec", "", 15L, 25L, false, 0, 3)),
            ruby = listOf(AodStateWireRuby(0, 3, "r")),
            layoutGroups = listOf(AodStateWireLayoutGroup(0, 6, "word", true, 0.5)),
            sourceRowOrdinal = 1
        )
        val base = snapshotValue().copy(sourceRowOrdinal = 0, secondLine = validSecond)
        assertTrue(AodStateWireCodec.encode(snapshotMessage(base)) != null)

        val invalidSeconds = listOf(
            validSecond.copy(text = " second "),
            validSecond.copy(romanized = "rom\uD83D"),
            validSecond.copy(words = listOf(AodStateWireWord("sec", "", 15L, 1_001L, false, 0, 3))),
            validSecond.copy(words = listOf(AodStateWireWord("sec", "", 15L, 25L, false, 0, 9))),
            validSecond.copy(ruby = listOf(AodStateWireRuby(0, 9, "r"))),
            validSecond.copy(ruby = listOf(AodStateWireRuby(2, 2, "r"))),
            validSecond.copy(layoutGroups = listOf(AodStateWireLayoutGroup(0, 9, "word", true, 0.5))),
            validSecond.copy(layoutGroups = listOf(AodStateWireLayoutGroup(0, 6, "word", true, Double.NaN)))
        )
        invalidSeconds.forEach { bad ->
            assertNull(AodStateWireCodec.encode(snapshotMessage(base.copy(secondLine = bad))))
        }

        // Combined primary + secondLine UTF-8 bytes exceeding the 48 KiB aggregate budget must be
        // rejected at encode time instead of producing a body that decode() rejects.
        val heavyPrimaryWords = List(50) {
            AodStateWireWord("p".repeat(500), "", 10L, 20L, false, -1, -1)
        }
        val heavySecondWords = List(50) {
            AodStateWireWord("s".repeat(500), "", 15L, 25L, false, -1, -1)
        }
        val budgetOverflow = base.copy(
            words = heavyPrimaryWords,
            secondLine = validSecond.copy(words = heavySecondWords)
        )
        assertNull(AodStateWireCodec.encode(snapshotMessage(budgetOverflow)))
    }

    @Test
    fun concurrentSecondLineRoundTrips() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(
                sourceRowOrdinal = 0,
                secondLine = AodStateWireSecondLine(
                    text = "second",
                    romanized = "second reading",
                    translated = "second translation",
                    alignedRight = true,
                    sourceRowOrdinal = 1,
                    lineStartMs = 15L,
                    lineEndMs = 25L,
                    words = listOf(
                        AodStateWireWord("sec", "seku", 15L, 25L, false, 0, 3)
                    ),
                    ruby = listOf(AodStateWireRuby(0, 3, "reading")),
                    layoutGroups = listOf(
                        AodStateWireLayoutGroup(0, 6, "word", true, 0.5)
                    )
                )
            )
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals("second", decoded.value.secondLine?.text)
        assertEquals(15L, decoded.value.secondLine?.lineStartMs)
        assertEquals("sec", decoded.value.secondLine?.words?.singleOrNull()?.text)
    }

    @Test
    fun songInfoLayoutRoundTrips() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(metadataLayout = "single")
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals("single", decoded.value.metadataLayout)
    }

    @Test
    fun bodyVersionNineDecodesStackedSongInfoLayout() {
        val layoutBytes = "single".toByteArray(Charsets.UTF_8)
        val envelope = requireNotNull(
            AodStateWireCodec.encode(
                snapshotMessage(
                    value = snapshotValue().copy(metadataLayout = "single")
                )
            )
        )
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV9 = ByteBuffer.allocate(bodyV10.size - 4 - layoutBytes.size).apply {
            put(bodyV10, 0, bodyV10.size - 4 - layoutBytes.size)
            putInt(4, 9)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV9))
            as AodStateWireMessage.Snapshot

        assertEquals("stacked", decoded.value.metadataLayout)
    }

    @Test
    fun bodyVersionEightDecodesWithoutConcurrentLine() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV8 = ByteBuffer.allocate(bodyV10.size - 12).apply {
            put(bodyV10, 0, bodyV10.size - 12)
            putInt(4, 8)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV8))
            as AodStateWireMessage.Snapshot

        assertNull(decoded.value.secondLine)
        assertEquals(2f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
    }

    @Test
    fun bodyVersionSevenUsesSharedPairForBothOrientations() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage(
            value = snapshotValue().copy(
                aodCanvasPaddingXPercent = 5f,
                aodCanvasPaddingYPercent = 10f
            )
        )))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV7 = ByteBuffer.allocate(bodyV10.size - 28).apply {
            put(bodyV10, 0, bodyV10.size - 28)
            putInt(4, 7)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV7))
            as AodStateWireMessage.Snapshot

        assertEquals(5f, decoded.value.aodCanvasPaddingPortraitXPercent, 0f)
        assertEquals(10f, decoded.value.aodCanvasPaddingPortraitYPercent, 0f)
        assertEquals(5f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
        assertEquals(10f, decoded.value.aodCanvasPaddingLandscapeYPercent, 0f)
    }

    @Test
    fun bodyVersionSixDerivesPercentPaddingFromLegacyDp() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage(
            value = snapshotValue().copy(aodCanvasPaddingDp = 16)
        )))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV6 = ByteBuffer.allocate(bodyV10.size - 36).apply {
            put(bodyV10, 0, bodyV10.size - 36)
            putInt(4, 6)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV6))
            as AodStateWireMessage.Snapshot

        assertEquals(16, decoded.value.aodCanvasPaddingDp)
        assertEquals(4f, decoded.value.aodCanvasPaddingXPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingYPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingPortraitXPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingPortraitYPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
        assertEquals(4f, decoded.value.aodCanvasPaddingLandscapeYPercent, 0f)
    }

    @Test
    fun rotationModeRoundTrip() {
        val snapshot = snapshotMessage(
            value = snapshotValue().copy(aodRotationMode = AOD_ROTATION_MODE_LANDSCAPE)
        )
        val decoded = requireNotNull(AodStateWireCodec.encode(snapshot))
            .let(AodStateWireCodec::decode) as AodStateWireMessage.Snapshot

        assertEquals(snapshot, decoded)
        assertEquals(AOD_ROTATION_MODE_LANDSCAPE, decoded.value.aodRotationMode)
    }

    @Test
    fun bodyVersionFiveDerivesRotationModeFromLegacyFlag() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage(
            value = snapshotValue().copy(aodRotateWithDevice = true)
        )))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV5 = ByteBuffer.allocate(bodyV10.size - 48).apply {
            put(bodyV10, 0, bodyV10.size - 48)
            putInt(4, 5)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV5))
            as AodStateWireMessage.Snapshot

        assertEquals(AOD_ROTATION_MODE_AUTO, decoded.value.aodRotationMode)
        assertEquals(2f, decoded.value.aodCanvasPaddingXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingYPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingPortraitXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
    }

    @Test
    fun bodyVersionFourDecodesWithoutLandscapeFields() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV4 = ByteBuffer.allocate(bodyV10.size - 60).apply {
            put(bodyV10, 0, bodyV10.size - 60)
            putInt(4, 4)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV4))
            as AodStateWireMessage.Snapshot

        assertEquals(0.5f, decoded.value.aodCanvasAnchorLandscape, 0f)
        assertEquals(1f, decoded.value.aodLandscapeTextScale, 0f)
        assertEquals(8, decoded.value.aodCanvasPaddingDp)
        assertEquals(2f, decoded.value.aodCanvasPaddingXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingYPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingPortraitXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
        assertEquals(AOD_ROTATION_MODE_PORTRAIT, decoded.value.aodRotationMode)
    }

    @Test
    fun bodyVersionThreeDecodesWithoutRotationSettle() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV3 = ByteBuffer.allocate(bodyV10.size - 68).apply {
            put(bodyV10, 0, bodyV10.size - 68)
            putInt(4, 3)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV3))
            as AodStateWireMessage.Snapshot

        assertEquals(1_000L, decoded.value.aodRotationSettleMs)
        assertEquals(0.5f, decoded.value.aodCanvasAnchor, 0f)
    }

    @Test
    fun bodyVersionTwoDecodesWithoutCanvasAnchorOrSettle() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val bodyV10 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        val bodyV2 = ByteBuffer.allocate(bodyV10.size - 72).apply {
            put(bodyV10, 0, bodyV10.size - 72)
            putInt(4, 2)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV2))
            as AodStateWireMessage.Snapshot

        assertEquals(0.5f, decoded.value.aodCanvasAnchor, 0f)
        assertEquals(1_000L, decoded.value.aodRotationSettleMs)
        assertEquals("line", decoded.value.original)
    }

    @Test
    fun bodyVersionOneDecodesWithoutSuppressOrRotateFlags() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val bodyV2 = requireNotNull(envelope.body).let { it.copyOf(it.size - 8) }
        // Fixed prefix with default snapshotValue(): magic(4) version(4) counts(12)
        // trackGeneration(8) booleans(4) burnInPattern(4 + 13) interval(8).
        // Trailing anchor, settle, landscape anchor/scale, padding, mode,
        // padding percent, oriented padding, and song-info layout are stripped.
        val flagsOffset = 4 + 4 + 12 + 8 + 4 + 4 + "static_bottom".length + 8
        val bodyV1 = ByteBuffer.allocate(bodyV2.size - 74).apply {
            put(bodyV2, 0, flagsOffset)
            putInt(4, 1)
            put(bodyV2, flagsOffset + 2, bodyV2.size - flagsOffset - 2 - 72)
        }.array()
        val decoded = AodStateWireCodec.decode(envelope.copy(body = bodyV1))
            as AodStateWireMessage.Snapshot

        assertFalse(decoded.value.suppressStockAodContent)
        assertFalse(decoded.value.aodRotateWithDevice)
        assertEquals(0.5f, decoded.value.aodCanvasAnchor, 0f)
        assertEquals(1_000L, decoded.value.aodRotationSettleMs)
        assertEquals(0.5f, decoded.value.aodCanvasAnchorLandscape, 0f)
        assertEquals(1f, decoded.value.aodLandscapeTextScale, 0f)
        assertEquals(8, decoded.value.aodCanvasPaddingDp)
        assertEquals(2f, decoded.value.aodCanvasPaddingXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingYPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingLandscapeXPercent, 0f)
        assertEquals(2f, decoded.value.aodCanvasPaddingLandscapeYPercent, 0f)
        assertEquals(AOD_ROTATION_MODE_PORTRAIT, decoded.value.aodRotationMode)
        assertEquals("static_bottom", decoded.value.burnInPattern)
    }

    @Test
    fun exactCollectionLimitsRoundTripAndOverLimitsFailClosedBeforeMapping() {
        val exact = snapshotMessage(
            value = snapshotValue(
                original = "x".repeat(500),
                words = List(AodStateWireLimits.MAX_WORDS) { index ->
                    AodStateWireWord("w", "r", index.toLong(), index + 1L, false, index, index + 1)
                },
                ruby = List(AodStateWireLimits.MAX_RUBY) { index ->
                    AodStateWireRuby(index, index + 1, "r")
                },
                layoutGroups = List(AodStateWireLimits.MAX_LAYOUT_GROUPS) { index ->
                    val start = index % 499
                    AodStateWireLayoutGroup(start, start + 1, "word", true, 0.5)
                }
            )
        )
        val exactEnvelope = AodStateWireCodec.encode(exact)

        assertEquals(exact, exactEnvelope?.let(AodStateWireCodec::decode))
        assertNull(
            AodStateWireCodec.encode(
                exact.copy(value = exact.value.copy(words = exact.value.words + exact.value.words.first()))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                exact.copy(value = exact.value.copy(ruby = exact.value.ruby + exact.value.ruby.first()))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                exact.copy(
                    value = exact.value.copy(
                        layoutGroups = exact.value.layoutGroups + exact.value.layoutGroups.first()
                    )
                )
            )
        )

        val body = requireNotNull(exactEnvelope?.body)
        for ((offset, limit) in listOf(
            8 to AodStateWireLimits.MAX_WORDS,
            12 to AodStateWireLimits.MAX_RUBY,
            16 to AodStateWireLimits.MAX_LAYOUT_GROUPS
        )) {
            val malformed = body.copyOf()
            ByteBuffer.wrap(malformed).putInt(offset, limit + 1)
            assertNull(AodStateWireCodec.decode(exactEnvelope.copy(body = malformed)))
        }
    }

    @Test
    fun aggregateAsciiAndMultibyteOverflowFailClosed() {
        val asciiOverflow = snapshotMessage(
            value = snapshotValue(
                words = List(100) {
                    AodStateWireWord("x".repeat(500), "", 0L, 1L, false, -1, -1)
                }
            )
        )
        val multibyteOverflow = snapshotMessage(
            value = snapshotValue(
                words = List(34) {
                    AodStateWireWord("界".repeat(500), "", 0L, 1L, false, -1, -1)
                }
            )
        )

        assertNull(AodStateWireCodec.encode(asciiOverflow))
        assertNull(AodStateWireCodec.encode(multibyteOverflow))
    }

    @Test
    fun bodyCeilingTruncationUnknownVersionAndUnknownKindFailClosed() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val body = requireNotNull(envelope.body)

        assertNull(
            AodStateWireCodec.decode(
                envelope.copy(body = ByteArray(AodStateWireLimits.MAX_ENCODED_BODY_BYTES + 1))
            )
        )
        assertNull(AodStateWireCodec.decode(envelope.copy(body = body.copyOf(body.size - 1))))
        val unknownBodyVersion = body.copyOf()
        ByteBuffer.wrap(unknownBodyVersion).putInt(4, 99)
        assertNull(AodStateWireCodec.decode(envelope.copy(body = unknownBodyVersion)))
        assertNull(
            AodStateWireCodec.decode(
                envelope.copy(protocol = AodStateWireContract.PROTOCOL_VERSION + 1)
            )
        )
        assertNull(AodStateWireCodec.decode(envelope.copy(kind = 99)))
    }

    @Test
    fun everyRejectionGateNamesItselfAndAValidEnvelopeNamesNone() {
        // Report `R1-5X8J5PQVR8TRWBN0MS06X59FDW` logged six identical "Rejected invalid state
        // payload" warnings. The cause was an app update reaching a hook process that had not
        // restarted, which is self-healing; the log could not distinguish it from corruption.
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val body = requireNotNull(envelope.body)
        val unknownBodyVersion = body.copyOf()
        ByteBuffer.wrap(unknownBodyVersion).putInt(4, 99)

        assertNull(AodStateWireCodec.decodeRejectReason(envelope))
        assertEquals(
            "protocol_mismatch",
            AodStateWireCodec.decodeRejectReason(
                envelope.copy(protocol = AodStateWireContract.PROTOCOL_VERSION + 1)
            )
        )
        assertEquals(
            "invalid_scalars",
            AodStateWireCodec.decodeRejectReason(envelope.copy(revision = -1L))
        )
        assertEquals(
            "unknown_kind",
            AodStateWireCodec.decodeRejectReason(envelope.copy(kind = 99))
        )
        assertEquals(
            "missing_body",
            AodStateWireCodec.decodeRejectReason(envelope.copy(body = null))
        )
        assertEquals(
            "undecodable_body",
            AodStateWireCodec.decodeRejectReason(envelope.copy(body = unknownBodyVersion))
        )
        assertEquals(
            "undecodable_body",
            AodStateWireCodec.decodeRejectReason(envelope.copy(body = body.copyOf(body.size - 1)))
        )
    }

    @Test
    fun aNonSnapshotKindRejectsOnlyOnItsOwnGate() {
        // The gates are ordered, so a keepalive with no body must not be reported as a missing body.
        val envelope = requireNotNull(
            AodStateWireCodec.encode(
                AodStateWireMessage.KeepAlive(
                    revision = 1L,
                    userId = 0,
                    updatedAtElapsedMs = 1L,
                    keepAlive = true,
                    wakeSignal = 0L
                )
            )
        )
        assertNull(AodStateWireCodec.decodeRejectReason(envelope))
    }

    @Test
    fun malformedStringsNonfiniteValuesAndInvalidRangesFailClosed() {
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(value = snapshotValue(speed = Float.NaN))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(
                    value = snapshotValue(
                        original = "line",
                        ruby = listOf(AodStateWireRuby(0, 9, "reading"))
                    )
                )
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(
                    value = snapshotValue(
                        weight = "x".repeat(AodStateWireLimits.MAX_STYLE_CHARS + 1)
                    )
                )
            )
        )

        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val body = requireNotNull(envelope.body).copyOf()
        body[28] = 2
        assertNull(AodStateWireCodec.decode(envelope.copy(body = body)))
    }

    @Test
    fun unsupportedStylesAndUnboundedPlaybackValuesFailClosed() {
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(value = snapshotValue().copy(lineSyncFillMode = "Diagonal"))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(value = snapshotValue().copy(transitionMode = "Slide"))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(value = snapshotValue().copy(durationMs = 0L))
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(
                    value = snapshotValue().copy(
                        durationMs = AodStateWireLimits.MAX_MEDIA_DURATION_MS + 1L
                    )
                )
            )
        )
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(
                    value = snapshotValue(speed = AodStateWireLimits.MAX_PLAYBACK_SPEED + 0.1f)
                )
            )
        )
    }

    @Test
    fun malformedUtf16FailsClosedInsteadOfReplacingCharacters() {
        assertNull(
            AodStateWireCodec.encode(
                snapshotMessage(value = snapshotValue(original = "line\uD83D"))
            )
        )
    }

    @Test
    fun senderAndReceiverUseSameLimitsContract() {
        val exactText = "x".repeat(AodStateWireLimits.MAX_LYRIC_CHARS)
        val exact = snapshotMessage(value = snapshotValue(original = exactText))
        val envelope = requireNotNull(AodStateWireCodec.encode(exact))

        assertEquals(exact, AodStateWireCodec.decode(envelope))
        assertTrue(requireNotNull(envelope.body).size <= AodStateWireLimits.MAX_ENCODED_BODY_BYTES)
        assertEquals(48 * 1024, AodStateWireLimits.MAX_AGGREGATE_TEXT_UTF8_BYTES)
        assertEquals(64 * 1024, AodStateWireLimits.MAX_ENCODED_BODY_BYTES)
    }

    @Test
    fun encodedEnvelopeOwnsBodyBytes() {
        val envelope = requireNotNull(AodStateWireCodec.encode(snapshotMessage()))
        val first = requireNotNull(envelope.body)
        val second = requireNotNull(requireNotNull(AodStateWireCodec.encode(snapshotMessage())).body)

        assertFalse(first === second)
        assertArrayEquals(first, second)
    }

    @Test
    fun aodRotationModeIsCountedInEncodeUtf8Budget() {
        val base = snapshotValue(
            original = "a".repeat(500),
            romanized = "b".repeat(500),
            translated = "c".repeat(500),
            metadata = "d".repeat(200)
        ).copy(aodRotationMode = AOD_ROTATION_MODE_LANDSCAPE)
        val styleBytes = listOf(
            base.burnInPattern,
            base.aodRotationMode,
            base.weight,
            base.textSizeMode,
            base.secondaryMode,
            base.animationMode,
            base.glowMode,
            base.motionMode,
            base.lineSyncFillMode,
            base.overflowMode,
            base.transitionMode,
            base.fontFamily,
            base.alignmentMode,
            base.metadataAnchor,
            base.metadataLayout
        ).sumOf { it.toByteArray(Charsets.UTF_8).size }
        val fixedBytes = 500 * 3 + 200 + styleBytes
        val remaining = AodStateWireLimits.MAX_AGGREGATE_TEXT_UTF8_BYTES - fixedBytes
        val words = ArrayList<AodStateWireWord>()
        var left = remaining
        while (left > 0) {
            val textChunk = minOf(left, AodStateWireLimits.MAX_LYRIC_CHARS)
            left -= textChunk
            val romChunk = minOf(left, AodStateWireLimits.MAX_LYRIC_CHARS)
            left -= romChunk
            words += AodStateWireWord(
                "w".repeat(textChunk),
                "r".repeat(romChunk),
                10L,
                20L,
                false,
                -1,
                -1
            )
        }
        val exact = snapshotMessage(value = base.copy(words = words))
        val encoded = requireNotNull(AodStateWireCodec.encode(exact))
        assertEquals(exact, AodStateWireCodec.decode(encoded))

        val oneOver = snapshotMessage(
            value = base.copy(
                words = words + AodStateWireWord("x", "", 10L, 20L, false, -1, -1)
            )
        )
        assertNull(AodStateWireCodec.encode(oneOver))
    }

    private fun snapshotMessage(
        value: AodStateWireSnapshot = snapshotValue()
    ) = AodStateWireMessage.Snapshot(
        revision = 7L,
        userId = 10,
        updatedAtElapsedMs = 800L,
        keepAlive = true,
        wakeSignal = 33L,
        playbackActive = true,
        value = value
    )

    private fun snapshotValue(
        original: String = "line",
        romanized: String = "",
        translated: String = "",
        metadata: String = "track",
        speed: Float = 1f,
        words: List<AodStateWireWord> = emptyList(),
        ruby: List<AodStateWireRuby> = emptyList(),
        layoutGroups: List<AodStateWireLayoutGroup> = emptyList(),
        weight: String = "Medium"
    ) = AodStateWireSnapshot(
        trackGeneration = 12L,
        aodEnabled = true,
        lockscreenEnabled = true,
        seamlessTransitionEnabled = true,
        positionFollowingEnabled = true,
        burnInPattern = "static_bottom",
        burnInIntervalMs = 60_000L,
        original = original,
        romanized = romanized,
        translated = translated,
        metadata = metadata,
        alignedRight = true,
        lineLevelSync = true,
        lineStartMs = 10L,
        lineEndMs = 20L,
        durationMs = 1_000L,
        positionMs = 100L,
        sampledAtElapsedMs = 700L,
        speed = speed,
        words = words,
        ruby = ruby,
        layoutGroups = layoutGroups,
        weight = weight,
        textSizeMode = "normal",
        textSizeCustom = 100,
        secondaryMode = "Main only",
        animationMode = "Gradient",
        glowMode = "Off",
        motionMode = "Fluid",
        lineSyncFillMode = "Top to bottom",
        overflowMode = "Wrap",
        transitionMode = "Fade up",
        fontFamily = "noto",
        alignmentMode = "auto",
        metadataVisible = true,
        metadataAnchor = "top",
        adaptiveSectioning = true
    )
}
