package com.eza.hyperglow.bridge

import android.content.Intent
import androidx.core.content.ContextCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyBridgeAccessTest {
    @Test
    fun spotifyAddedOrReplacedRestoresAccess() {
        assertTrue(SpotifyBridgeAccess.isSpotifyPackageChange(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music"))
        assertTrue(SpotifyBridgeAccess.isSpotifyPackageChange(Intent.ACTION_PACKAGE_REPLACED, "com.spotify.music"))
        assertEquals(
            "package_added",
            SpotifyBridgeAccess.packageChangeReason(Intent.ACTION_PACKAGE_ADDED, "com.spotify.music")
        )
        assertEquals(
            "package_replaced",
            SpotifyBridgeAccess.packageChangeReason(Intent.ACTION_PACKAGE_REPLACED, "com.spotify.music")
        )
    }

    @Test
    fun otherPackagesAndActionsAreIgnored() {
        assertFalse(SpotifyBridgeAccess.isSpotifyPackageChange(Intent.ACTION_PACKAGE_ADDED, "com.spotify.lite"))
        assertFalse(SpotifyBridgeAccess.isSpotifyPackageChange(Intent.ACTION_PACKAGE_REMOVED, "com.spotify.music"))
        assertFalse(SpotifyBridgeAccess.isSpotifyPackageChange(null, "com.spotify.music"))
        assertFalse(SpotifyBridgeAccess.isSpotifyPackageChange(Intent.ACTION_PACKAGE_ADDED, null))
        assertNull(SpotifyBridgeAccess.packageChangeReason(Intent.ACTION_PACKAGE_REMOVED, "com.spotify.music"))
    }

    @Test
    fun packageReceiverFilterSpecTargetsSpotifySystemBroadcastsNotExported() {
        val spec = SpotifyBridgeAccess.PACKAGE_RECEIVER_FILTER_SPEC

        assertEquals(
            listOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED),
            spec.actions
        )
        assertEquals("package", spec.dataScheme)
        assertEquals(SpotifyBridgeAccess.SPOTIFY_PACKAGE, spec.schemeSpecificPart)
        assertEquals(ContextCompat.RECEIVER_NOT_EXPORTED, spec.receiverFlags)
    }

    @Test
    fun dispatchPackageChangeInvokesGrantOnlyForSpotifyAddOrReplace() {
        val reasons = mutableListOf<String>()

        assertTrue(
            SpotifyBridgeAccess.dispatchPackageChange(
                action = Intent.ACTION_PACKAGE_REPLACED,
                packageName = "com.spotify.music",
                onSpotifyChanged = reasons::add
            )
        )
        assertTrue(
            SpotifyBridgeAccess.dispatchPackageChange(
                action = Intent.ACTION_PACKAGE_ADDED,
                packageName = "com.spotify.music",
                onSpotifyChanged = reasons::add
            )
        )
        assertFalse(
            SpotifyBridgeAccess.dispatchPackageChange(
                action = Intent.ACTION_PACKAGE_REPLACED,
                packageName = "com.example.other",
                onSpotifyChanged = reasons::add
            )
        )
        assertFalse(
            SpotifyBridgeAccess.dispatchPackageChange(
                action = Intent.ACTION_PACKAGE_REMOVED,
                packageName = "com.spotify.music",
                onSpotifyChanged = reasons::add
            )
        )

        assertEquals(listOf("package_replaced", "package_added"), reasons)
    }

    @Test
    fun receiverRegistrarRegistersOnceAndRetriesAfterFailure() {
        val registrar = SpotifyPackageReceiverRegistrar()
        var attempts = 0

        val firstAttempt = registrar.registerIfNeeded {
            attempts++
            false
        }
        val secondAttempt = registrar.registerIfNeeded {
            attempts++
            true
        }
        val thirdAttempt = registrar.registerIfNeeded {
            attempts++
            true
        }

        assertFalse(firstAttempt)
        assertTrue(secondAttempt)
        assertFalse(thirdAttempt)
        assertTrue(registrar.isRegistered())
        assertEquals(2, attempts)
    }
}
