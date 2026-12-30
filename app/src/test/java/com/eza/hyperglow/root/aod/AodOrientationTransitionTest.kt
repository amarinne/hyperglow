package com.eza.hyperglow.root.aod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AodOrientationTransitionTest {

    @Test
    fun hidingDuringFadeOutCommitsTargetStepInsteadOfLeavingCanvasSideways() {
        val transition = AodOrientationTransition()
        // Settled in landscape.
        assertEquals(
            AodOrientationAction.ApplyImmediately(90),
            transition.request(90, allowFade = false)
        )
        assertEquals(90, transition.appliedStep)

        // Start a rotation fade back to portrait, then hide lyrics before fade-out finishes.
        val fade = transition.request(0, allowFade = true) as AodOrientationAction.Fade
        assertEquals(0, fade.step)
        assertEquals(90, transition.appliedStep)
        assertTrue(transition.fadeActive)

        // Cancelling the fade commits 0 synchronously so the canvas is never stuck at 90.
        assertEquals(0, transition.cancelAndCommitPending())
        assertEquals(0, transition.targetStep)
        assertEquals(0, transition.appliedStep)
        assertFalse(transition.fadeActive)

        // Stale fade-out/fade-in callbacks from the cancelled animator are ignored.
        assertFalse(transition.commitFadeOut(fade.token))
        assertFalse(transition.finishFadeIn(fade.token))
        assertEquals(AodOrientationAction.None, transition.request(0, allowFade = true))
    }

    @Test
    fun hidingWhileSettledInLandscapeAppliesPortraitImmediatelyWithoutFade() {
        val transition = AodOrientationTransition()
        assertEquals(
            AodOrientationAction.ApplyImmediately(90),
            transition.request(90, allowFade = false)
        )

        // When the surface is already GONE during hideSurfaceOnly(), portrait commits immediately.
        assertEquals(
            AodOrientationAction.ApplyImmediately(0),
            transition.request(0, allowFade = false)
        )
        assertEquals(0, transition.targetStep)
        assertEquals(0, transition.appliedStep)
        assertFalse(transition.fadeActive)
        assertNull(transition.cancelAndCommitPending())
    }

    @Test
    fun fadeStartedTowardLandscapeInterruptedByHideRevertsCleanlyToPortrait() {
        val transition = AodOrientationTransition()
        val fade = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        assertEquals(0, transition.appliedStep)
        assertTrue(transition.fadeActive)

        // Hide asks for portrait with allowFade=false: supersedes the 90 fade immediately.
        assertEquals(
            AodOrientationAction.ApplyImmediately(0),
            transition.request(0, allowFade = false)
        )
        assertFalse(transition.commitFadeOut(fade.token))
        assertEquals(0, transition.targetStep)
        assertEquals(0, transition.appliedStep)
        assertFalse(transition.fadeActive)
    }

    @Test
    fun initialRevealInterruptingFadeCommitsRequestedLandscapeStep() {
        val transition = AodOrientationTransition()
        val fade = transition.request(270, allowFade = true) as AodOrientationAction.Fade
        assertEquals(0, transition.appliedStep)

        assertEquals(270, transition.cancelAndCommitPending())
        assertEquals(270, transition.appliedStep)
        assertFalse(transition.fadeActive)
        assertFalse(transition.commitFadeOut(fade.token))
    }

    @Test
    fun fadeRemainsActiveThroughBothFadeOutAndFadeInPhases() {
        val transition = AodOrientationTransition()
        val fade = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(transition.fadeActive)
        assertEquals(0, transition.appliedStep)

        assertTrue(transition.commitFadeOut(fade.token))
        assertEquals(90, transition.appliedStep)
        assertTrue("fadeActive stays true during fade-in so layout does not snap alpha", transition.fadeActive)

        assertTrue(transition.finishFadeIn(fade.token))
        assertFalse(transition.fadeActive)
        assertEquals(AodOrientationAction.None, transition.request(90, allowFade = true))
    }

    @Test
    fun rapidOrientationChangeSupersedesOlderFadeToken() {
        val transition = AodOrientationTransition()
        val first = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        val second = transition.request(270, allowFade = true) as AodOrientationAction.Fade

        assertFalse(transition.commitFadeOut(first.token))
        assertEquals(0, transition.appliedStep)

        assertTrue(transition.commitFadeOut(second.token))
        assertEquals(270, transition.appliedStep)
        assertFalse(transition.finishFadeIn(first.token))
        assertTrue(transition.fadeActive)
        assertTrue(transition.finishFadeIn(second.token))
        assertFalse(transition.fadeActive)
    }

    @Test
    fun repeatedRequestForSameStepDoesNotRestartActiveFade() {
        val transition = AodOrientationTransition()
        val fade = transition.request(90, allowFade = true) as AodOrientationAction.Fade

        // Lyric snapshots re-request the fixed step during fade-out and fade-in.
        assertEquals(AodOrientationAction.None, transition.request(90, allowFade = true))
        assertTrue(transition.commitFadeOut(fade.token))
        assertEquals(AodOrientationAction.None, transition.request(90, allowFade = true))
        assertTrue(transition.finishFadeIn(fade.token))

        // Losing permission to fade still commits the same target immediately.
        val next = transition.request(0, allowFade = true) as AodOrientationAction.Fade
        assertEquals(
            AodOrientationAction.ApplyImmediately(0),
            transition.request(0, allowFade = false)
        )
        assertFalse(transition.commitFadeOut(next.token))
        assertFalse(transition.fadeActive)
    }

    @Test
    fun externalCancelDuringFadeOutCommitsStepAndClearsFadeActive() {
        val transition = AodOrientationTransition()
        assertEquals(
            AodOrientationAction.ApplyImmediately(90),
            transition.request(90, allowFade = false)
        )
        val fade = transition.request(0, allowFade = true) as AodOrientationAction.Fade
        assertTrue(transition.fadeActive)
        assertEquals(90, transition.appliedStep)

        // External directSurface.animate().cancel() (e.g. LinkageTransitionCoordinator or detach)
        assertEquals(0, transition.cancelIfToken(fade.token))
        assertEquals(0, transition.appliedStep)
        assertFalse(transition.fadeActive)
        assertFalse(transition.isActiveToken(fade.token))
        assertFalse(transition.commitFadeOut(fade.token))
        assertFalse(transition.finishFadeIn(fade.token))
    }

    @Test
    fun externalCancelDuringFadeInClearsFadeActiveWithoutReapplyingStep() {
        val transition = AodOrientationTransition()
        val fade = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(transition.commitFadeOut(fade.token))
        assertEquals(90, transition.appliedStep)
        assertTrue(transition.fadeActive)

        // External cancel during fade-in must clear fadeActive so layoutSurface can restore alpha.
        assertNull(transition.cancelIfToken(fade.token))
        assertEquals(90, transition.appliedStep)
        assertFalse(transition.fadeActive)
        assertFalse(transition.finishFadeIn(fade.token))
    }

    @Test
    fun staleExternalCancelDoesNotAbortNewerFade() {
        val transition = AodOrientationTransition()
        val first = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        val second = transition.request(270, allowFade = true) as AodOrientationAction.Fade

        assertNull(transition.cancelIfToken(first.token))
        assertTrue(transition.isActiveToken(second.token))
        assertTrue(transition.fadeActive)
        assertEquals(0, transition.appliedStep)
    }

    @Test
    fun layoutAbortAfterFadeOutBlocksFadeInAndClearsFadeActive() {
        // Hidden surface after layoutSurface()
        val hidden = AodOrientationTransition()
        val hiddenFade = hidden.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(hidden.commitFadeOut(hiddenFade.token))
        assertFalse(
            hidden.canStartFadeIn(
                expectedToken = hiddenFade.token,
                surfaceVisible = false,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertTrue(hidden.abortFadeIn(hiddenFade.token))
        assertFalse(hidden.fadeActive)
        assertEquals(90, hidden.appliedStep)

        // Handoff, initial reveal, or host alpha hold started during layoutSurface()
        val handoff = AodOrientationTransition()
        val handoffFade = handoff.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(handoff.commitFadeOut(handoffFade.token))
        assertFalse(
            handoff.canStartFadeIn(
                expectedToken = handoffFade.token,
                surfaceVisible = true,
                handoffActive = true,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertFalse(
            handoff.canStartFadeIn(
                expectedToken = handoffFade.token,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = true,
                hostHoldsAlpha = false
            )
        )
        assertFalse(
            handoff.canStartFadeIn(
                expectedToken = handoffFade.token,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = true
            )
        )
        assertTrue(handoff.abortFadeIn(handoffFade.token))
        assertFalse(handoff.fadeActive)

        // failClosedLayout() cancelled token during layoutSurface()
        val failedClosed = AodOrientationTransition()
        val failedFade = failedClosed.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(failedClosed.commitFadeOut(failedFade.token))
        assertNull(failedClosed.cancelAndCommitPending())
        assertFalse(
            failedClosed.canStartFadeIn(
                expectedToken = failedFade.token,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertFalse(failedClosed.abortFadeIn(failedFade.token))
        assertFalse(failedClosed.fadeActive)
    }

    @Test
    fun normalVisibleLayoutAllowsFadeInToChainAndFinish() {
        val transition = AodOrientationTransition()
        val fade = transition.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(transition.commitFadeOut(fade.token))
        assertEquals(
            AodFadeOutEndOutcome.START_FADE_IN,
            transition.resolvePostFadeOut(
                expectedToken = fade.token,
                surfaceAttached = true,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertTrue(transition.finishFadeIn(fade.token))
        assertFalse(transition.fadeActive)
    }

    @Test
    fun resolvePostFadeOutDistinguishesAlphaRestoreFromAlphaOwnerAndSupersede() {
        // Surface hidden during layoutSurface() with no other alpha owner -> abort and restore 1f.
        val hidden = AodOrientationTransition()
        val hiddenFade = hidden.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(hidden.commitFadeOut(hiddenFade.token))
        assertEquals(
            AodFadeOutEndOutcome.ABORT_RESTORE_ALPHA,
            hidden.resolvePostFadeOut(
                expectedToken = hiddenFade.token,
                surfaceAttached = true,
                surfaceVisible = false,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertFalse(hidden.fadeActive)

        // Initial reveal or handoff took over alpha during layoutSurface() -> keep owner alpha.
        val reveal = AodOrientationTransition()
        val revealFade = reveal.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(reveal.commitFadeOut(revealFade.token))
        assertEquals(
            AodFadeOutEndOutcome.ABORT_KEEP_ALPHA,
            reveal.resolvePostFadeOut(
                expectedToken = revealFade.token,
                surfaceAttached = true,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = true,
                hostHoldsAlpha = false
            )
        )
        assertFalse(reveal.fadeActive)

        // Newer fade superseded during layoutSurface() -> must not restore alpha or clear newer fade.
        val superseded = AodOrientationTransition()
        val oldFade = superseded.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(superseded.commitFadeOut(oldFade.token))
        val newerFade = superseded.request(270, allowFade = true) as AodOrientationAction.Fade
        assertEquals(
            AodFadeOutEndOutcome.ABORT_KEEP_ALPHA,
            superseded.resolvePostFadeOut(
                expectedToken = oldFade.token,
                surfaceAttached = true,
                surfaceVisible = false,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertTrue(superseded.isActiveToken(newerFade.token))
        assertTrue(superseded.fadeActive)

        // Surface detached during layoutSurface() -> clear fadeActive without touching detached alpha.
        val detached = AodOrientationTransition()
        val detachedFade = detached.request(90, allowFade = true) as AodOrientationAction.Fade
        assertTrue(detached.commitFadeOut(detachedFade.token))
        assertEquals(
            AodFadeOutEndOutcome.ABORT_KEEP_ALPHA,
            detached.resolvePostFadeOut(
                expectedToken = detachedFade.token,
                surfaceAttached = false,
                surfaceVisible = true,
                handoffActive = false,
                initialRevealActive = false,
                hostHoldsAlpha = false
            )
        )
        assertFalse(detached.fadeActive)
    }
}
