package com.eza.hyperglow.root.samsung

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SamsungAodPluginResolverTest {
    @Test
    fun zeroCandidatesAreRejected() {
        val result = selectSamsungAodPluginCandidate(emptyList())

        assertEquals(SamsungAodPluginCandidateStatus.NO_MATCH, result.status)
        assertNull(result.candidate)
    }

    @Test
    fun wrongShapeDoesNotBecomeAPluginTarget() {
        val result = selectSamsungAodPluginCandidate(
            listOf(
                candidate(parameters = listOf(SamsungAodPluginFingerprint.VIEW_GROUP))
            )
        )

        assertEquals(SamsungAodPluginCandidateStatus.NO_MATCH, result.status)
    }

    @Test
    fun oneExactShapeResolves() {
        val result = selectSamsungAodPluginCandidate(listOf(candidate()))

        assertEquals(SamsungAodPluginCandidateStatus.RESOLVED, result.status)
        assertNotNull(result.candidate)
        assertEquals("com.samsung.aod.AlwaysOnDisplayEx#w", result.candidate!!.descriptor.substringBefore("("))
    }

    @Test
    fun distinctExactShapesAreAmbiguous() {
        val result = selectSamsungAodPluginCandidate(
            listOf(
                candidate(owner = "com.samsung.aod.First", method = "a"),
                candidate(owner = "com.samsung.aod.Second", method = "b")
            )
        )

        assertEquals(SamsungAodPluginCandidateStatus.AMBIGUOUS, result.status)
        assertEquals(2, result.matches.size)
        assertNull(result.candidate)
    }

    @Test
    fun duplicateBridgeResultsRemainOneTarget() {
        val duplicate = candidate()
        val result = selectSamsungAodPluginCandidate(listOf(duplicate, duplicate.copy()))

        assertEquals(SamsungAodPluginCandidateStatus.RESOLVED, result.status)
        assertEquals(1, result.matches.size)
    }

    private fun candidate(
        owner: String = "com.samsung.aod.AlwaysOnDisplayEx",
        method: String = "w",
        parameters: List<String> = listOf(
            SamsungAodPluginFingerprint.VIEW_GROUP,
            SamsungAodPluginFingerprint.SYSTEM_UI_CONFIGURATION
        ),
        returnType: String = SamsungAodPluginFingerprint.BOOLEAN,
        interfaces: Set<String> = setOf(SamsungAodPluginFingerprint.PLUGIN_INTERFACE)
    ) = SamsungAodPluginCandidate(owner, method, interfaces, parameters, returnType)
}
