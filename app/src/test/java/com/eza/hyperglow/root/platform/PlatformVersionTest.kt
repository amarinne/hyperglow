package com.eza.hyperglow.root.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformVersionTest {
    @Test
    fun parsesMajorVersionFromXiaomiVersionStrings() {
        assertEquals(4, parseHyperOsMajorVersion("OS4.0.2.0.VNBCNXM"))
        assertEquals(3, parseHyperOsMajorVersion("OS3.0.12.0.WNCMIXM"))
        assertEquals(4, parseHyperOsMajorVersion("HyperOS 4.1.0"))
        assertEquals(4, parseHyperOsMajorVersion("4.0.2.0"))
        assertNull(parseHyperOsMajorVersion(""))
        assertNull(parseHyperOsMajorVersion("unknown"))
    }

    @Test
    fun versionNameTakesPrecedenceOverSdkIntFallback() {
        assertTrue(detectHyperOs4OrNewer("OS4.0.2.0.VNBCNXM", sdkInt = 36))
        assertFalse(detectHyperOs4OrNewer("OS3.0.12.0.WNCMIXM", sdkInt = 37))
        assertTrue(detectHyperOs4OrNewer(null, sdkInt = 37))
        assertFalse(detectHyperOs4OrNewer(null, sdkInt = 36))
    }
}
