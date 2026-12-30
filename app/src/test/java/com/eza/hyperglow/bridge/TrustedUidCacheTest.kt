package com.eza.hyperglow.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrustedUidCacheTest {
    private val cache = TrustedUidCache(ttlMs = 5_000L)
    private var lookups = 0

    private fun trusted(uid: Int, now: Long, owner: Boolean): Boolean =
        cache.isTrusted(uid, now) {
            lookups++
            owner
        }

    @Test
    fun acceptedUidIsLookedUpOncePerWindow() {
        assertTrue(trusted(10_200, 1_000L, owner = true))
        assertTrue(trusted(10_200, 5_999L, owner = true))
        assertEquals(1, lookups)
    }

    @Test
    fun uidRecycledToAnotherPackageLosesTrustAfterTheWindow() {
        assertTrue(trusted(10_200, 1_000L, owner = true))
        assertFalse(trusted(10_200, 6_000L, owner = false))
    }

    @Test
    fun steadyTrafficCannotExtendTheWindow() {
        assertTrue(trusted(10_200, 0L, owner = true))
        for (now in 1_000L..4_000L step 1_000L) assertTrue(trusted(10_200, now, owner = false))
        assertFalse(trusted(10_200, 5_000L, owner = false))
    }

    @Test
    fun refusalDuringPackageReplacementIsNotRemembered() {
        assertFalse(trusted(10_200, 1_000L, owner = false))
        assertTrue(trusted(10_200, 1_001L, owner = true))
    }
}
