package com.eza.hyperglow.aod

import com.eza.hyperglow.bridge.SpicyBridgeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoLyricsAndKeepAwakePolicyTest {
    @Test
    fun normalizeKeepAwakeDurationAllowsCustomWholeMinutesWithinDayRange() {
        assertEquals(-1L, normalizeKeepAwakeDurationMs(-1L))
        assertEquals(-1L, normalizeKeepAwakeDurationMs(0L))
        assertEquals(-1L, normalizeKeepAwakeDurationMs(59_999L))
        assertEquals(60_000L, normalizeKeepAwakeDurationMs(60_000L))
        assertEquals(900_000L, normalizeKeepAwakeDurationMs(900_000L))
        assertEquals(120_000L, normalizeKeepAwakeDurationMs(150_000L))
        assertEquals(MAX_CUSTOM_KEEP_AWAKE_MS, normalizeKeepAwakeDurationMs(MAX_CUSTOM_KEEP_AWAKE_MS))
        assertEquals(-1L, normalizeKeepAwakeDurationMs(MAX_CUSTOM_KEEP_AWAKE_MS + 60_000L))
    }

    @Test
    fun projectorAppliesThreeStateNoLyricsPolicy() {
        val state = SpicyBridgeState(
            producerId = "spicy_ex",
            generation = 1,
            sequence = 1L,
            trackUri = "spotify:track:instrumental",
            title = "Clair de Lune",
            artist = "Debussy",
            album = "Suite bergamasque",
            imageId = "",
            line = "",
            romanizedLine = "",
            translatedLine = "",
            lineIndex = -1,
            playing = true,
            positionMs = 15_000L,
            durationMs = 240_000L,
            speed = 1f,
            status = "no_lyrics",
            sampledAtElapsedMs = 10_000L,
            receivedAtElapsedMs = 10_000L
        )
        fun projectWith(behavior: String): AodDisplayState = projectToDisplay(
            state = state,
            document = null,
            context = AodProjectionContext(
                userId = 0,
                nowElapsedMs = 10_000L,
                positionMs = 15_000L,
                prefs = AodRenderConfig(
                    songChangeInfoEnabled = false,
                    noLyricsBehavior = behavior
                ),
                aodEnabled = true,
                lockscreenEnabled = true,
                metadataVisible = false,
                duetEnabled = true
            ),
            metadataIntroPolicy = SongMetadataIntroPolicy(),
            powerSessionPolicy = AodPowerSessionPolicy()
        )

        val keep = projectWith(NO_LYRICS_BEHAVIOR_KEEP)
        assertTrue(keep.visible)
        assertEquals("♪", keep.original)

        val musicInfo = projectWith(NO_LYRICS_BEHAVIOR_MUSIC_INFO)
        assertTrue(musicInfo.visible)
        assertEquals("Clair de Lune\nDebussy", musicInfo.original)

        val restoreDefault = projectWith(NO_LYRICS_BEHAVIOR_RESTORE_DEFAULT)
        assertFalse(restoreDefault.visible)
        assertEquals("", restoreDefault.original)
    }
}
