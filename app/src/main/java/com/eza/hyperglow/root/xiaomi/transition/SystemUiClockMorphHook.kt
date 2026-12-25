package com.eza.hyperglow.root.xiaomi.transition

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.hierarchyField
import com.eza.hyperglow.root.platform.loaderTag
import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.util.Collections

internal object SystemUiClockMorphHook {
    private var clockViewRef = WeakReference<View>(null)
    private var morphingToAod = false
    private val clockScratch = Rect()
    private val rootLocation = IntArray(2)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        val helperClass = SymbolResolver.resolveClass(
            classLoader, FEATURE_ID, ANIMATION_HELPER_CLASS
        ) ?: return
        val method = SymbolResolver.resolveMethodInOrder(
            classLoader,
            FEATURE_ID,
            DO_ANIMATION_TO_AOD_CANDIDATES
        ) ?: return missingSeam(classLoader, "$ANIMATION_HELPER_CLASS#doAnimationToAod")
        val clockAnimationField = hierarchyField(helperClass, "mClockAnima")
            ?: return missingSeam(classLoader, "$ANIMATION_HELPER_CLASS#mClockAnima")
        val clockViewField = hierarchyField(helperClass, "mClockView")
            ?: return missingSeam(classLoader, "$ANIMATION_HELPER_CLASS#mClockView")
        val baseAnimationClass = SymbolResolver.resolveClass(
            classLoader, FEATURE_ID, CLOCK_BASE_ANIMATION_CLASS
        ) ?: return missingSeam(classLoader, CLOCK_BASE_ANIMATION_CLASS)
        val allContainerField = hierarchyField(baseAnimationClass, "mAllContainer")
            ?: return missingSeam(classLoader, "$CLOCK_BASE_ANIMATION_CLASS#mAllContainer")
        HookRegistry.hook(
            module,
            FEATURE_ID,
            method,
            AnimationHooker(clockAnimationField, clockViewField, allContainerField)
        )
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.CLOCK_MORPH,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.i(
            TAG,
            "SystemUI clock morph geometry hook installed shape=${method.parameterCount}args " +
                "loader=${loaderTag(classLoader)}"
        )
    }

    /**
     * A seam that does not resolve used to return without a trace, so a build whose clock-morph
     * signature moved was indistinguishable from one where the capture worked. Name the member,
     * once per process, so a field log says which shape changed.
     */
    private fun missingSeam(classLoader: ClassLoader, seam: String) {
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.CLOCK_MORPH,
            HookInstallOutcome.FAILED
        )
        val tag = loaderTag(classLoader)
        if (!loggedMissingSeams.add("$seam@$tag")) return
        HookLogger.w(TAG, "SystemUI clock morph seam unresolved $seam loader=$tag")
    }

    /**
     * Ordered exact candidates, each verified on a known build: HyperOS 4 / Android 17 declares
     * `doAnimationToAod(boolean, boolean, boolean, boolean, AnimationTracker)`; earlier builds
     * declare `doAnimationToAod(boolean, boolean, boolean)`. Argument 0 is `toAod` in both, which is
     * what [AnimationHooker] reads, and the tracker argument is passed through untouched.
     */
    private val DO_ANIMATION_TO_AOD_CANDIDATES = listOf(
        SymbolRequest.method(
            ANIMATION_HELPER_CLASS, "doAnimationToAod",
            "boolean", "boolean", "boolean", "boolean", ANIMATION_TRACKER_CLASS
        ),
        SymbolRequest.method(
            ANIMATION_HELPER_CLASS, "doAnimationToAod",
            "boolean", "boolean", "boolean"
        )
    )
    private val loggedMissingSeams = Collections.synchronizedSet(mutableSetOf<String>())

    fun renderedBoundsInRoot(root: ViewGroup): AodRenderedClockBounds? {
        if (!morphingToAod) return null
        val clock = clockViewRef.get() ?: return null
        if (!clock.isAttachedToWindow || clock.visibility != View.VISIBLE ||
            clock.width <= 0 || clock.height <= 0 ||
            effectiveAlpha(clock) <= MIN_VISIBLE_ALPHA
        ) return null
        if (!clock.getGlobalVisibleRect(clockScratch) || clockScratch.height() <= 0) return null
        root.getLocationInWindow(rootLocation)
        val top = (clockScratch.top - rootLocation[1]).coerceIn(0, root.height)
        val bottom = (clockScratch.bottom - rootLocation[1]).coerceIn(top, root.height)
        return AodRenderedClockBounds(top, bottom).takeIf { it.height > 0 }
    }

    fun isMorphingToAod(): Boolean = morphingToAod

    private fun effectiveAlpha(view: View): Float {
        var alpha = view.alpha
        var parent = view.parent
        while (parent is View) {
            if (parent.visibility != View.VISIBLE) return 0f
            alpha *= parent.alpha
            if (alpha <= MIN_VISIBLE_ALPHA) return alpha
            parent = parent.parent
        }
        return alpha
    }

    private class AnimationHooker(
        private val clockAnimationField: Field,
        private val clockViewField: Field,
        private val allContainerField: Field
    ) : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            val helper = chain.thisObject ?: return result
            val toAod = chain.args.firstOrNull() as? Boolean ?: return result
            morphingToAod = toAod
            if (!toAod) {
                clockViewRef.clear()
                return result
            }
            try {
                val clockAnimation = clockAnimationField.get(helper)
                val clockView = clockAnimation?.let {
                    allContainerField.get(it) as? View
                } ?: clockViewField.get(helper) as? View
                clockViewRef = WeakReference(clockView)
                HookLogger.i(
                    TAG,
                    "SystemUI clock morph view captured=${clockView?.javaClass?.name}"
                )
            } catch (error: Exception) {
                clockViewRef.clear()
                HookLogger.w(TAG, "SystemUI clock morph view capture failed", error)
            }
            return result
        }
    }

    private const val ANIMATION_HELPER_CLASS =
        "com.android.keyguard.clock.animation.AnimationHelper"
    private const val ANIMATION_TRACKER_CLASS =
        "com.android.keyguard.clock.animation.AnimationTracker"
    private const val CLOCK_BASE_ANIMATION_CLASS =
        "com.android.keyguard.clock.animation.ClockBaseAnimation"
    private const val MIN_VISIBLE_ALPHA = 0.02f
    private const val FEATURE_ID = "clock-morph"
    private const val TAG = "SystemUiClockMorph"
}
