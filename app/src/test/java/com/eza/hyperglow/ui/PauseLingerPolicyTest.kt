package com.eza.hyperglow.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PauseLingerPolicyTest {
    @Test
    fun labelsCountTheTimeSpentTellingAPauseFromASongChange() {
        assertEquals(
            listOf(5, 10, 15, 35),
            listOf(0L, 5_000L, 10_000L, 30_000L).map(::pauseLingerVisibleSeconds)
        )
        assertNull(pauseLingerVisibleSeconds(-1L))
    }
}
