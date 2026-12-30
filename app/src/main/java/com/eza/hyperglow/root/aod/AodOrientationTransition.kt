package com.eza.hyperglow.root.aod

internal sealed interface AodOrientationAction {
    object None : AodOrientationAction
    data class ApplyImmediately(val step: Int) : AodOrientationAction
    data class Fade(val step: Int, val token: Long) : AodOrientationAction
}

internal enum class AodFadeOutEndOutcome {
    START_FADE_IN,
    ABORT_RESTORE_ALPHA,
    ABORT_KEEP_ALPHA
}

/**
 * Tracks the AOD canvas orientation transition separately from `ViewPropertyAnimator` callbacks.
 *
 * A fade-out or fade-in animation can be cancelled before its end callback runs (for example when
 * lyrics hide mid-rotation, when `hideSurfaceOnly()` resets orientation to portrait and cancels
 * surface animations, when an initial reveal or linkage handoff cancels `directSurface.animate()`,
 * or on framework view detach). Tracking [appliedStep], [fadeActive], and a monotonic [token]
 * ensures every cancellation or layout abort clears [fadeActive] and commits any pending step
 * synchronously instead of leaving the canvas stuck sideways or stuck unable to restore alpha.
 */
internal class AodOrientationTransition {
    var targetStep: Int = 0
        private set
    var appliedStep: Int = 0
        private set
    var fadeActive: Boolean = false
        private set
    private var token: Long = 0L

    fun isActiveToken(expectedToken: Long): Boolean = fadeActive && expectedToken == token

    fun needsUpdate(step: Int): Boolean =
        targetStep != step || appliedStep != step || fadeActive

    fun request(step: Int, allowFade: Boolean): AodOrientationAction {
        if (!needsUpdate(step)) return AodOrientationAction.None
        // Every snapshot re-requests the fixed step; restarting would blink or never finish the fade.
        if (allowFade && fadeActive && targetStep == step) return AodOrientationAction.None
        token++
        targetStep = step
        if (!allowFade) {
            appliedStep = step
            fadeActive = false
            return AodOrientationAction.ApplyImmediately(step)
        }
        fadeActive = true
        return AodOrientationAction.Fade(step, token)
    }

    fun commitFadeOut(expectedToken: Long): Boolean {
        if (!isActiveToken(expectedToken)) return false
        appliedStep = targetStep
        return true
    }

    /**
     * Whether the fade-out completion may proceed to zero alpha and start fade-in after
     * `layoutSurface()` ran. Any layout abort (hidden/failed-closed surface, initial reveal,
     * linkage handoff, host alpha hold, or superseded token) must skip fade-in.
     */
    fun canStartFadeIn(
        expectedToken: Long,
        surfaceVisible: Boolean,
        handoffActive: Boolean,
        initialRevealActive: Boolean,
        hostHoldsAlpha: Boolean
    ): Boolean = isActiveToken(expectedToken) &&
        surfaceVisible &&
        !handoffActive &&
        !initialRevealActive &&
        !hostHoldsAlpha

    /** Clears [fadeActive] when [canStartFadeIn] declines to chain fade-in for [expectedToken]. */
    fun abortFadeIn(expectedToken: Long): Boolean {
        if (!isActiveToken(expectedToken)) return false
        token++
        fadeActive = false
        return true
    }

    /**
     * Resolves what `AodSurfaceController` should do after `commitCanvasOrientation(..., relayout = true)`
     * finishes at the end of fade-out. Only restores alpha to `1f` when this token was still active
     * and aborted because the surface became non-visible without another alpha owner taking over.
     */
    fun resolvePostFadeOut(
        expectedToken: Long,
        surfaceAttached: Boolean,
        surfaceVisible: Boolean,
        handoffActive: Boolean,
        initialRevealActive: Boolean,
        hostHoldsAlpha: Boolean
    ): AodFadeOutEndOutcome {
        if (surfaceAttached && canStartFadeIn(
                expectedToken = expectedToken,
                surfaceVisible = surfaceVisible,
                handoffActive = handoffActive,
                initialRevealActive = initialRevealActive,
                hostHoldsAlpha = hostHoldsAlpha
            )
        ) {
            return AodFadeOutEndOutcome.START_FADE_IN
        }
        val abortedThisToken = abortFadeIn(expectedToken)
        return if (abortedThisToken &&
            surfaceAttached &&
            !handoffActive &&
            !initialRevealActive &&
            !hostHoldsAlpha
        ) {
            AodFadeOutEndOutcome.ABORT_RESTORE_ALPHA
        } else {
            AodFadeOutEndOutcome.ABORT_KEEP_ALPHA
        }
    }

    fun finishFadeIn(expectedToken: Long): Boolean {
        if (!isActiveToken(expectedToken)) return false
        fadeActive = false
        return true
    }

    /**
     * Handles an external/framework `onAnimationCancel` for [expectedToken]: clears [fadeActive]
     * and returns the uncommitted [targetStep] if the canvas still holds an older step.
     */
    fun cancelIfToken(expectedToken: Long): Int? {
        if (!isActiveToken(expectedToken)) return null
        return cancelAndCommitPending()
    }

    /**
     * Cancels any in-flight fade and returns the uncommitted [targetStep] if the canvas still
     * holds a different orientation, or null when the canvas is already synchronized.
     */
    fun cancelAndCommitPending(): Int? {
        if (fadeActive) {
            token++
            fadeActive = false
        }
        if (appliedStep == targetStep) return null
        appliedStep = targetStep
        return targetStep
    }

    fun reset() {
        token++
        targetStep = 0
        appliedStep = 0
        fadeActive = false
    }
}
