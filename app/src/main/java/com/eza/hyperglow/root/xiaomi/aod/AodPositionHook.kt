package com.eza.hyperglow.root.xiaomi.aod

import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.aod.AodRenderedClockBounds
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.hierarchyField
import com.eza.hyperglow.root.platform.loaderTag
import com.eza.hyperglow.root.platform.readHierarchyField
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import com.eza.hyperglow.root.xiaomi.model.AodClockGeometry
import com.eza.hyperglow.root.xiaomi.model.AodClockPlacementDecision
import com.eza.hyperglow.root.xiaomi.model.AodSceneZone
import com.eza.hyperglow.root.xiaomi.model.managedAodClockDecision
import com.eza.hyperglow.root.xiaomi.model.managedAodPlacementChanged
import com.eza.hyperglow.root.xiaomi.model.naturalAodTranslation
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

internal object AodPositionHook {
    private data class ControllerState(
        var lastStockTranslationX: Int? = null,
        var lastStockTranslationY: Float? = null,
        var heldTranslationX: Int? = null,
        var heldTranslationY: Float? = null,
        var managedStep: Int = -1,
        var currentManagedDecision: AodClockPlacementDecision? = null,
        var pendingManagedDecision: AodClockPlacementDecision? = null
    )

    private data class PositionResolution(val decision: AodClockPlacementDecision)

    private data class ManagedAdvance(
        val controller: Any,
        val previousStep: Int,
        val previousDecision: AodClockPlacementDecision?,
        val attemptedStep: Int,
        val attemptedDecision: AodClockPlacementDecision
    )

    private data class StockRestore(
        val controller: Any,
        val stockX: Int,
        val stockY: Float,
        val managedStep: Int,
        val managedDecision: AodClockPlacementDecision
    )

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val hookedClassLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )
    private val loggedMissingSeams = Collections.synchronizedSet(mutableSetOf<String>())
    private val controllerStates = WeakHashMap<Any, ControllerState>()
    private var lastControllerRef = WeakReference<Any>(null)
    private var targetViewRef = WeakReference<View>(null)
    private val targetViewScratch = Rect()
    private val targetRootLocation = IntArray(2)

    /**
     * Full-screen canvas mode owns no clock geometry: translation callbacks pass
     * through to Xiaomi untouched and produce no module geometry work.
     */
    @Volatile
    private var suppressActive = false

    /** Lyrics are rendering with stock visible: hold the widget bundle still. */
    @Volatile
    private var holdStockPosition = false

    fun setSuppressActive(active: Boolean) {
        suppressActive = active
    }

    fun setHoldStockPosition(active: Boolean) {
        holdStockPosition = active
        if (!active) synchronized(controllerStates) {
            controllerStates.values.forEach { state ->
                state.heldTranslationX = null
                state.heldTranslationY = null
            }
        }
    }

    fun install(module: XposedModule, classLoader: ClassLoader) {
        // A loader that cannot see the AOD plugin dex is expected early in a host process; only a
        // present class with a missing member is a finding. See AodBrightnessHook for the rule.
        if (SymbolResolver.resolveClass(classLoader, FEATURE_ID, CONTROLLER_CLASS) == null) {
            HookLogger.i(TAG, "AOD position class absent loader=${loaderTag(classLoader)}")
            return
        }
        val update = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(CONTROLLER_CLASS, "updateTranslation", "boolean", "int", "float")
        ) ?: return missingSeam(classLoader, "$CONTROLLER_CLASS#updateTranslation(boolean,int,float)")
        val updatePosition = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(DOZE_HOST_CLASS, "updatePosition")
        ) ?: return missingSeam(classLoader, "$DOZE_HOST_CLASS#updatePosition()")
        if (!hookedClassLoaders.add(classLoader)) return
        HookRegistry.hook(module, FEATURE_ID, update, PositionHooker)
        HookRegistry.hook(module, FEATURE_ID, updatePosition, PositionCompletionHooker)
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_POSITION,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.i(TAG, "AOD position hook installed loader=${loaderTag(classLoader)}")
    }

    /**
     * A seam that does not resolve used to return without a trace, so a ROM where the member is
     * absent was indistinguishable from a working one: the hook never installed, and the capability
     * report still listed the family because its probe asks the same question against the AOD loader
     * and can resolve there. Name the seam, once per loader, so a field log says which member is
     * missing instead of leaving a silently inert position path.
     */
    private fun missingSeam(classLoader: ClassLoader, seam: String) {
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_POSITION,
            HookInstallOutcome.FAILED
        )
        if (!loggedMissingSeams.add("$seam@${System.identityHashCode(classLoader)}")) return
        HookLogger.w(TAG, "AOD position hook seam unresolved $seam loader=${loaderTag(classLoader)}")
    }

    fun observeAodRoot(root: Any) {
        val controller = readHierarchyField(root, "mPositionController") ?: return
        synchronized(controllerStates) {
            controllerStates.getOrPut(controller) { ControllerState() }
            lastControllerRef = WeakReference(controller)
        }
        captureTargetView(controller)
    }

    fun renderedTargetBoundsInRoot(root: ViewGroup): AodRenderedClockBounds? {
        val target = targetViewRef.get() ?: return null
        if (!root.isAttachedToWindow || !target.isAttachedToWindow ||
            target.windowToken != root.windowToken ||
            target.visibility != View.VISIBLE || target.width <= 0 || target.height <= 0 ||
            root.width <= 0 || root.height <= 0 || effectiveAlpha(target) <= MIN_VISIBLE_ALPHA
        ) return null
        if (!target.getGlobalVisibleRect(targetViewScratch) || targetViewScratch.height() <= 0) {
            return null
        }
        root.getLocationInWindow(targetRootLocation)
        val top = (targetViewScratch.top - targetRootLocation[1]).coerceIn(0, root.height)
        val bottom = (targetViewScratch.bottom - targetRootLocation[1]).coerceIn(top, root.height)
        return AodRenderedClockBounds(top, bottom).takeIf { it.height > 0 }
    }

    fun isLinkageMode(): Boolean = synchronized(controllerStates) {
        val controller = lastControllerRef.get() ?: return@synchronized false
        runCatching { readIntField(controller, "mMode") == LINKAGE_MODE }.getOrDefault(false)
    }

    private object PositionHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            if (suppressActive) return chain.proceed()
            val controller = chain.thisObject
            if (controller != null) captureTargetView(controller)
            val requestedX = (chain.args.getOrNull(1) as? Number)?.toInt()
            val requestedY = (chain.args.getOrNull(2) as? Number)?.toFloat()
            val animated = chain.args.firstOrNull() as? Boolean ?: false
            val resolution = if (controller != null && requestedX != null && requestedY != null) {
                resolveDecision(controller, requestedX, requestedY)
            } else {
                null
            }
            val decision = resolution?.decision
            val appliedAnimated = shouldAnimateAodPosition(
                requested = animated,
                overridden = decision?.overridden == true,
                placementChanged = decision?.zoneChanged == true
            )
            val result = if (decision != null) {
                chain.proceed(
                    arrayOf<Any>(
                        appliedAnimated,
                        decision.appliedTranslationX,
                        decision.appliedTranslationY
                    )
                )
            } else {
                chain.proceed()
            }
            val translationX = decision?.appliedTranslationX?.toFloat()
                ?: requestedX?.toFloat()
                ?: return result
            val translationY = decision?.appliedTranslationY ?: requestedY ?: return result
            XiaomiAodHostAdapter.onStockPositionUpdated(
                translationX,
                translationY,
                readFodSafeBottom(controller),
                decision?.clockTop,
                decision?.clockBottom,
                decision?.lyricTopSafe,
                decision?.zone ?: AodSceneZone.STOCK,
                decision?.zoneChanged == true,
                appliedAnimated &&
                    (decision?.overridden == true || decision?.zoneChanged == true)
            )
            return result
        }
    }

    private object PositionCompletionHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            XiaomiAodHostAdapter.onStockPositionSettled()
            return result
        }
    }

    fun restoreStockTranslation() {
        val restore = synchronized(controllerStates) {
            val controller = lastControllerRef.get() ?: return@synchronized null
            val state = controllerStates[controller] ?: return@synchronized null
            val decision = state.currentManagedDecision ?: return@synchronized null
            val x = state.lastStockTranslationX ?: return@synchronized null
            val y = state.lastStockTranslationY ?: return@synchronized null
            StockRestore(controller, x, y, state.managedStep, decision)
        } ?: return
        mainHandler.post {
            runCatching {
                restore.controller.javaClass.getDeclaredMethod(
                    "updateTranslation",
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType
                ).apply { isAccessible = true }.invoke(
                    restore.controller,
                    true,
                    restore.stockX,
                    restore.stockY
                )
            }.onFailure {
                synchronized(controllerStates) {
                    controllerStates[restore.controller]?.let { state ->
                        if (shouldClearFailedManagedRestore(
                                state.managedStep,
                                state.currentManagedDecision,
                                restore.managedStep,
                                restore.managedDecision
                            )
                        ) {
                            state.managedStep = -1
                            state.currentManagedDecision = null
                            state.pendingManagedDecision = null
                        }
                    }
                }
                HookLogger.w(TAG, "Stock clock restoration failed", it)
            }
        }
    }

    fun advanceManagedPosition(pattern: String, animated: Boolean = true): Boolean {
        val advance = synchronized(controllerStates) {
            val controller = lastControllerRef.get() ?: return@synchronized null
            val state = controllerStates[controller] ?: return@synchronized null
            val geometry = readClockGeometry(controller) ?: return@synchronized null
            val natural = naturalAodTranslation(
                geometry,
                readIntField(controller, "mAodMoveCurrent")
            )
            val stockX = state.lastStockTranslationX ?: natural?.x ?: return@synchronized null
            val stockY = state.lastStockTranslationY ?: natural?.y ?: return@synchronized null
            state.lastStockTranslationX = stockX
            state.lastStockTranslationY = stockY
            val previousStep = state.managedStep
            val previousDecision = state.currentManagedDecision
            val nextStep = previousStep + 1
            val decision = managedAodClockDecision(pattern, nextStep, stockX, stockY, geometry)
                ?: return@synchronized null
            state.managedStep = nextStep
            state.currentManagedDecision = decision
            state.pendingManagedDecision = decision
            ManagedAdvance(
                controller,
                previousStep,
                previousDecision,
                nextStep,
                decision
            )
        } ?: return false
        return runCatching {
            advance.controller.javaClass.getDeclaredMethod(
                "updateTranslation",
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Float::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(
                advance.controller,
                animated,
                advance.attemptedDecision.appliedTranslationX,
                advance.attemptedDecision.appliedTranslationY
            )
            true
        }.getOrElse {
            synchronized(controllerStates) {
                controllerStates[advance.controller]?.let { state ->
                    if (shouldRollbackFailedManagedAdvance(
                            state.managedStep,
                            state.currentManagedDecision,
                            advance.attemptedStep,
                            advance.attemptedDecision
                        )
                    ) {
                        state.managedStep = advance.previousStep
                        state.currentManagedDecision = advance.previousDecision
                    }
                    if (state.pendingManagedDecision == advance.attemptedDecision) {
                        state.pendingManagedDecision = null
                    }
                }
            }
            HookLogger.w(TAG, "Managed clock movement failed", it)
            false
        }
    }

    fun restartManagedPattern() {
        synchronized(controllerStates) {
            val controller = lastControllerRef.get() ?: return
            controllerStates[controller]?.apply {
                managedStep = -1
                currentManagedDecision = null
                pendingManagedDecision = null
            }
        }
    }

    fun hasManagedPosition(): Boolean = synchronized(controllerStates) {
        val controller = lastControllerRef.get() ?: return@synchronized false
        controllerStates[controller]?.currentManagedDecision != null
    }

    fun abandonManagedSession() {
        synchronized(controllerStates) {
            val controller = lastControllerRef.get() ?: return
            controllerStates[controller]?.apply {
                managedStep = -1
                currentManagedDecision = null
                pendingManagedDecision = null
            }
        }
    }

    private fun resolveDecision(
        controller: Any,
        requestedX: Int,
        requestedY: Float
    ): PositionResolution? {
        val geometry = readClockGeometry(controller) ?: return null
        return synchronized(controllerStates) {
            val state = controllerStates.getOrPut(controller) { ControllerState() }
            state.pendingManagedDecision?.let { pending ->
                state.pendingManagedDecision = null
                return@synchronized PositionResolution(pending)
            }
            state.lastStockTranslationX = requestedX
            state.lastStockTranslationY = requestedY
            lastControllerRef = WeakReference(controller)
            // Hold mode: the module manages the stock widget bundle while
            // lyrics render. Xiaomi's burn-in steps request new positions;
            // the hold freezes the bundle at the position captured when the
            // hold activated, so the reserved stock band and the lyric band
            // above it stay put for the whole episode.
            if (holdStockPosition) {
                val heldX = state.heldTranslationX ?: requestedX.also {
                    state.heldTranslationX = it
                }
                val heldY = state.heldTranslationY ?: requestedY.also {
                    state.heldTranslationY = it
                }
                val top = (heldY + geometry.viewTop).toInt()
                return@synchronized PositionResolution(
                    AodClockPlacementDecision(
                        requestedTranslationX = requestedX,
                        requestedTranslationY = requestedY,
                        appliedTranslationX = heldX,
                        appliedTranslationY = heldY,
                        clockTop = top,
                        clockBottom = top + geometry.viewHeight,
                        lyricTopSafe = top.coerceAtLeast(0),
                        zone = AodSceneZone.STOCK,
                        zoneChanged = false,
                        overridden = true
                    )
                )
            }
            if (XiaomiAodHostAdapter.isStockWidgetControlActive()) {
                val current = state.currentManagedDecision
                if (current != null) {
                    val refreshed = managedAodClockDecision(
                        XiaomiAodHostAdapter.managedBurnInPattern(),
                        state.managedStep.coerceAtLeast(0),
                        requestedX,
                        requestedY,
                        geometry
                    )
                    if (refreshed == null) {
                        state.managedStep = -1
                        state.currentManagedDecision = null
                        PositionResolution(
                            stockDecision(requestedX, requestedY, geometry, zoneChanged = true)
                        )
                    } else {
                        val placementChanged = managedAodPlacementChanged(current, refreshed)
                        val resolved = refreshed.copy(zoneChanged = placementChanged)
                        state.currentManagedDecision = resolved
                        PositionResolution(resolved)
                    }
                } else {
                    managedAodClockDecision(
                        XiaomiAodHostAdapter.managedBurnInPattern(),
                        0,
                        requestedX,
                        requestedY,
                        geometry
                    )?.also {
                        state.managedStep = 0
                        state.currentManagedDecision = it
                    }?.let(::PositionResolution)
                }
            } else {
                val zoneChanged = state.currentManagedDecision != null
                state.managedStep = -1
                state.currentManagedDecision = null
                state.pendingManagedDecision = null
                PositionResolution(stockDecision(requestedX, requestedY, geometry, zoneChanged))
            }
        }
    }

    private fun stockDecision(
        requestedX: Int,
        requestedY: Float,
        geometry: AodClockGeometry,
        zoneChanged: Boolean
    ): AodClockPlacementDecision {
        val top = (requestedY + geometry.viewTop).toInt()
        return AodClockPlacementDecision(
            requestedTranslationX = requestedX,
            requestedTranslationY = requestedY,
            appliedTranslationX = requestedX,
            appliedTranslationY = requestedY,
            clockTop = top,
            clockBottom = top + geometry.viewHeight,
            lyricTopSafe = top.coerceAtLeast(0),
            zone = AodSceneZone.STOCK,
            zoneChanged = zoneChanged,
            overridden = false
        )
    }

    private fun readClockGeometry(controller: Any): AodClockGeometry? = runCatching {
        AodClockGeometry(
            mode = readIntField(controller, "mMode"),
            baseTranslationY = readFloatField(controller, "mTranslationY"),
            translationYStep = readFloatField(controller, "mTranslationYStep"),
            viewTop = readIntField(controller, "mViewTop"),
            viewHeight = readIntField(controller, "mViewHeight"),
            translationXStep = readIntField(controller, "mTranslationX")
        )
    }.getOrNull()

    /** Throws when the field is absent anywhere in the hierarchy; every caller reads under a guard. */
    private fun requireField(owner: Any, name: String) =
        hierarchyField(owner.javaClass, name) ?: throw NoSuchFieldException(name)

    private fun readIntField(controller: Any, name: String): Int =
        readNumericField(controller, requireField(controller, name)).toInt()

    private fun readFloatField(controller: Any, name: String): Float =
        readNumericField(controller, requireField(controller, name)).toFloat()

    private fun readFodSafeBottom(controller: Any?): Int? = runCatching {
        controller ?: return null
        val shown = requireField(controller, "mIsGxzwIconShow").getBoolean(controller)
        val y = requireField(controller, "mGxzwIconY").getInt(controller)
        y.takeIf { shown && it > 0 }
    }.getOrNull()

    private fun captureTargetView(controller: Any) {
        val target = readHierarchyField(controller, "mTargetView") as? View
        val previous = targetViewRef.get()
        if (previous === target) return
        targetViewRef = WeakReference(target)
        HookLogger.i(TAG, "AOD position target captured=${target?.javaClass?.name}")
    }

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

    private const val CONTROLLER_CLASS = "com.miui.aod.AODUpdatePositionController"
    private const val DOZE_HOST_CLASS = "com.miui.aod.DozeHost"
    private const val LINKAGE_MODE = 3
    private const val MIN_VISIBLE_ALPHA = 0.02f
    private const val TAG = "AodPositionHook"
    private const val FEATURE_ID = "aod-position"
}

internal fun shouldRollbackFailedManagedAdvance(
    currentStep: Int,
    currentDecision: AodClockPlacementDecision?,
    attemptedStep: Int,
    attemptedDecision: AodClockPlacementDecision
): Boolean = currentStep == attemptedStep && currentDecision == attemptedDecision

internal fun shouldClearFailedManagedRestore(
    currentStep: Int,
    currentDecision: AodClockPlacementDecision?,
    restoreStep: Int,
    restoreDecision: AodClockPlacementDecision
): Boolean = currentStep == restoreStep && currentDecision == restoreDecision

internal fun shouldAnimateAodPosition(
    requested: Boolean,
    overridden: Boolean,
    placementChanged: Boolean
): Boolean = requested && (!overridden || placementChanged)

/**
 * Reads a numeric ROM field through its boxed value so the caller can narrow it.
 *
 * The ROM does not agree with itself about these widths: on every surveyed AOD build
 * (`DEV-2344.0.0.1-07031920`, `DEV-2446.3.0.1-09042206`) `AODUpdatePositionController.mTranslationY`
 * is an `int` while `mTranslationYStep` is a `float`. `Field.getFloat` on an int field throws, and
 * because `readClockGeometry` wraps its whole body in `runCatching`, the throw read as "no clock
 * geometry" rather than as a failure. That silently disabled managed position and the stock-widget
 * hold on every build, including the owner's, with nothing surfacing it.
 *
 * Presence is not width: a width change must stay a non-event here and stay visible in
 * `scripts/rom-symbol-check.py`, which reports the observed width of every field it maps.
 */
internal fun readNumericField(owner: Any, field: java.lang.reflect.Field): Number =
    field.get(owner) as Number
