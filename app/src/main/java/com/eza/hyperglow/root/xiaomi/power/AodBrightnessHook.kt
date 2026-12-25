package com.eza.hyperglow.root.xiaomi.power

import android.os.Handler
import android.os.Looper
import com.eza.hyperglow.customization.AodBrightnessMode
import com.eza.hyperglow.root.capability.HookInstallOutcome
import com.eza.hyperglow.root.capability.HookInstallTarget
import com.eza.hyperglow.root.platform.HostCapabilityRegistry
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import com.eza.hyperglow.root.platform.loaderTag
import com.eza.hyperglow.root.symbols.SymbolRequest
import com.eza.hyperglow.root.symbols.SymbolResolver
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.locks.ReentrantLock

object AodBrightnessHook {
    private val hookedClassLoaders = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )
    private val loggedMissingSeams = Collections.synchronizedSet(mutableSetOf<String>())

    fun install(module: XposedModule, classLoader: ClassLoader) {
        // The AOD plugin dex is attached after the host process starts, so the first loaders a host
        // builds cannot see com.miui.aod at all. A missing class on such a loader is expected and
        // stays on the gated INFO channel; a missing member on a present class is the finding and
        // stays on WARN, which always reaches the log.
        if (SymbolResolver.resolveClass(classLoader, FEATURE_ID, ADAPTER_CLASS) == null) {
            HookLogger.i(TAG, "AOD brightness class absent loader=${loaderTag(classLoader)}")
            return
        }
        val adapterMethod = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(ADAPTER_CLASS, SET_BRIGHTNESS_METHOD, "int")
        ) ?: return missingSeam(classLoader, "$ADAPTER_CLASS#$SET_BRIGHTNESS_METHOD(int)")
        val adapterClass = SymbolResolver.resolveClass(
            classLoader, FEATURE_ID, ADAPTER_CLASS
        ) ?: return missingSeam(classLoader, ADAPTER_CLASS)
        val transitionMethod = SymbolResolver.resolveMethod(
            classLoader,
            FEATURE_ID,
            SymbolRequest.method(CONTROLLER_CLASS, TRANSITION_METHOD, STATE_CLASS, STATE_CLASS)
        ) ?: return missingSeam(
            classLoader,
            "$CONTROLLER_CLASS#$TRANSITION_METHOD($STATE_CLASS,$STATE_CLASS)"
        )
        val readableBrightness = resolveBrightnessOn(classLoader)
        if (!hookedClassLoaders.add(classLoader)) return

        AodBrightnessController.registerTarget(readableBrightness)
        HookRegistry.hook(module, FEATURE_ID, adapterMethod, BrightnessHooker(adapterMethod))
        HookRegistry.hook(module, FEATURE_ID, transitionMethod, TransitionHooker)
        val constructorHooker = AdapterConstructorHooker(adapterMethod)
        for (constructor in adapterClass.declaredConstructors) {
            constructor.isAccessible = true
            HookRegistry.hook(module, FEATURE_ID, constructor, constructorHooker)
        }
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_BRIGHTNESS,
            HookInstallOutcome.INSTALLED
        )
        HookLogger.i(
            TAG,
            "AOD brightness hooks installed constructors=${adapterClass.declaredConstructors.size} " +
                "methods=2 target=$readableBrightness loader=${loaderTag(classLoader)}"
        )
    }

    /**
     * A seam that does not resolve used to return without a trace, so a ROM where the member is
     * absent was indistinguishable from a working one and the manual brightness override was
     * silently inert. Name the seam, once per loader, so a field log says which member is missing.
     */
    private fun missingSeam(classLoader: ClassLoader, seam: String) {
        HostCapabilityRegistry.recordHookInstall(
            HookInstallTarget.AOD_BRIGHTNESS,
            HookInstallOutcome.FAILED
        )
        if (!loggedMissingSeams.add("$seam@${System.identityHashCode(classLoader)}")) return
        HookLogger.w(TAG, "AOD brightness hook seam unresolved $seam loader=${loaderTag(classLoader)}")
    }

    private fun resolveBrightnessOn(classLoader: ClassLoader): Int {
        val field = SymbolResolver.resolveField(
            classLoader,
            FEATURE_ID,
            SymbolRequest.field(COMMON_UTILS_CLASS, BRIGHTNESS_ON_FIELD, "int")
        )
        val value = runCatching { field?.get(null) }.getOrNull()
        if (value is Int && value > 0) return value
        HookLogger.w(
            TAG,
            "CommonUtils.$BRIGHTNESS_ON_FIELD unavailable or non-positive; " +
                "using fallback=$FALLBACK_BRIGHTNESS_ON"
        )
        return FALLBACK_BRIGHTNESS_ON
    }

    private class AdapterConstructorHooker(private val brightnessMethod: Method) : Hooker {
        override fun intercept(chain: Chain): Any? {
            val result = chain.proceed()
            chain.thisObject?.let { adapter ->
                AodBrightnessController.registerAdapter(adapter, brightnessMethod)
            }
            return result
        }
    }

    private object TransitionHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            AodBrightnessController.noteDozeState(chain.args.getOrNull(1)?.toString())
            return chain.proceed()
        }
    }

    private class BrightnessHooker(private val brightnessMethod: Method) : Hooker {
        override fun intercept(chain: Chain): Any? {
            if (chain.args.size != 1) return chain.proceed()
            val requested = chain.args.firstOrNull() as? Int ?: return chain.proceed()
            // Adopt a live adapter that pre-dated the constructor hook (e.g., hot reload)
            // without wiping dozeStateName, and serialize resolution through adapter execution
            // so a superseded replay cannot land after a newer stock request.
            return AodBrightnessController.interceptBrightness(
                adapter = chain.thisObject,
                brightnessMethod = brightnessMethod,
                requested = requested
            ) { resolved ->
                chain.proceed(arrayOf(resolved))
            }
        }
    }

    private const val ADAPTER_CLASS = "com.miui.aod.doze.MiuiDozeBrightnessTimeoutAdapter"
    private const val CONTROLLER_CLASS = "com.miui.aod.doze.MiuiDozeScreenBrightnessController"
    private const val STATE_CLASS = "com.miui.aod.doze.DozeMachine\$State"
    private const val COMMON_UTILS_CLASS = "com.miui.aod.utils.CommonUtils"
    private const val SET_BRIGHTNESS_METHOD = "setDozeScreenBrightness"
    private const val TRANSITION_METHOD = "transitionTo"
    private const val BRIGHTNESS_ON_FIELD = "BRIGHTNESS_ON"
    private const val FALLBACK_BRIGHTNESS_ON = 255
    private const val FEATURE_ID = "aod-brightness"
    private const val TAG = "AodBrightnessHook"
}

internal interface ReplayDispatcher {
    fun post(runnable: Runnable)
    fun cancel(runnable: Runnable)
}

private class HandlerReplayDispatcher(private val handler: Handler) : ReplayDispatcher {
    override fun post(runnable: Runnable) {
        handler.post(runnable)
    }

    override fun cancel(runnable: Runnable) {
        handler.removeCallbacks(runnable)
    }
}

object AodBrightnessController {
    private val mainDispatcher: ReplayDispatcher by lazy {
        HandlerReplayDispatcher(Handler(Looper.getMainLooper()))
    }
    private val state = AodBrightnessState(
        dispatcherFactory = ::currentThreadDispatcher,
        logInfo = { HookLogger.i(TAG, it) },
        logWarn = { message, error -> HookLogger.w(TAG, message, error) }
    )

    private fun currentThreadDispatcher(): ReplayDispatcher {
        val looper = Looper.myLooper()
        return if (looper != null && looper != Looper.getMainLooper()) {
            HandlerReplayDispatcher(Handler(looper))
        } else {
            mainDispatcher
        }
    }

    fun registerAdapter(adapter: Any, brightnessMethod: Method) =
        state.registerAdapter(adapter, brightnessMethod)

    fun adoptAdapter(adapter: Any, brightnessMethod: Method) =
        state.adoptAdapter(adapter, brightnessMethod)

    fun registerTarget(target: Int) = state.registerTarget(target)

    fun setBrightnessMode(mode: AodBrightnessMode) = state.setBrightnessMode(mode)

    /**
     * Drops the pending re-submit owned by this generation so it cannot fire after
     * the old module class loader is retired by hot reload.
     */
    fun cancelPendingForReload() = state.cancelPendingForReload()

    fun noteDozeState(stateName: String?) = state.noteDozeState(stateName)

    fun resolveBrightnessRequest(requested: Int): Int = state.resolveBrightnessRequest(requested)

    fun <T> interceptBrightness(
        adapter: Any?,
        brightnessMethod: Method,
        requested: Int,
        proceed: (Int) -> T
    ): T? = state.interceptBrightness(adapter, brightnessMethod, requested, proceed)

    fun setLyricGuardActive(active: Boolean) = state.setLyricGuardActive(active)

    private const val TAG = "AodBrightnessController"
}

internal class AodBrightnessState(
    private val dispatcherFactory: () -> ReplayDispatcher,
    private val logInfo: (String) -> Unit = {},
    private val logWarn: (String, Throwable) -> Unit = { _, _ -> },
    private val beforeReplayInvoke: () -> Unit = {}
) {
    constructor(
        post: (Runnable) -> Unit,
        cancel: (Runnable) -> Unit,
        logInfo: (String) -> Unit = {},
        logWarn: (String, Throwable) -> Unit = { _, _ -> },
        beforeReplayInvoke: () -> Unit = {}
    ) : this(
        dispatcherFactory = {
            object : ReplayDispatcher {
                override fun post(runnable: Runnable) = post(runnable)
                override fun cancel(runnable: Runnable) = cancel(runnable)
            }
        },
        logInfo = logInfo,
        logWarn = logWarn,
        beforeReplayInvoke = beforeReplayInvoke
    )

    private class PendingReplay(
        val runnable: Runnable,
        val adapter: Any,
        val method: Method,
        val expectedGeneration: Long,
        val requestedGuardState: Boolean,
        val expectedDozeState: String?,
        var applied: Boolean = false
    )

    // Strict lock ordering: adapterApplyLock -> stateLock (never the reverse).
    // stateLock is never held across host adapter invocation so state updates do not block.
    private val stateLock = Any()
    private val adapterApplyLock = ReentrantLock()
    private val activeReplay = ThreadLocal<PendingReplay?>()
    private var guardActive = false
    private var dozeStateName: String? = null
    private var activeAdapter = WeakReference<Any>(null)
    private var adapterSetBrightness = WeakReference<Method>(null)
    private var adapterDispatcher: ReplayDispatcher? = null
    private var lastRawBrightness: Int? = null
    private var readableBrightness = DEFAULT_READABLE_BRIGHTNESS
    private var brightnessMode = AodBrightnessMode.DEFAULT
    private var pendingResubmit: Runnable? = null
    private var pendingDispatcher: ReplayDispatcher? = null
    private var requestGeneration = 0L

    fun registerAdapter(adapter: Any, brightnessMethod: Method) {
        val dispatcher = dispatcherFactory()
        synchronized(stateLock) {
            cancelPendingLocked()
            requestGeneration++
            activeAdapter = WeakReference(adapter)
            adapterSetBrightness = WeakReference(brightnessMethod)
            adapterDispatcher = dispatcher
            lastRawBrightness = null
            dozeStateName = null
            logInfo("AOD brightness adapter captured")
        }
    }

    fun adoptAdapter(adapter: Any, brightnessMethod: Method): Boolean = synchronized(stateLock) {
        adoptAdapterLocked(adapter, brightnessMethod)
    }

    private fun adoptAdapterLocked(adapter: Any, brightnessMethod: Method): Boolean {
        if (activeAdapter.get() === adapter && adapterSetBrightness.get() === brightnessMethod) {
            return false
        }
        cancelPendingLocked()
        requestGeneration++
        activeAdapter = WeakReference(adapter)
        adapterSetBrightness = WeakReference(brightnessMethod)
        adapterDispatcher = dispatcherFactory()
        logInfo("AOD brightness adapter adopted")
        return true
    }

    fun registerTarget(target: Int) {
        synchronized(stateLock) {
            if (target <= 0) return
            readableBrightness = target
        }
    }

    fun setBrightnessMode(mode: AodBrightnessMode) {
        synchronized(stateLock) {
            if (brightnessMode == mode) return
            brightnessMode = mode
            // Only cancel/replace queued work when actively overriding in DOZE_AOD; otherwise a
            // queued guard-release restoration must remain intact.
            if (guardActive && dozeStateName == DOZE_AOD_STATE) {
                scheduleResubmitLocked(requestedGuardState = true)
            }
        }
    }

    fun cancelPendingForReload() {
        synchronized(stateLock) {
            cancelPendingLocked()
            requestGeneration++
        }
    }

    fun noteDozeState(stateName: String?) {
        synchronized(stateLock) {
            if (dozeStateName == stateName) return
            dozeStateName = stateName
            cancelPendingLocked()
            requestGeneration++
            if (stateName == DOZE_AOD_STATE && guardActive) {
                // Xiaomi can send the first low request before the state transition finishes. Re-run
                // that raw request after the exact state is known so the initial AOD frame is readable.
                scheduleResubmitLocked(requestedGuardState = true)
            }
        }
    }

    fun resolveBrightnessRequest(requested: Int): Int = synchronized(stateLock) {
        resolveStockBrightnessLocked(requested)
    }

    /**
     * Serializes brightness resolution and host adapter application on [adapterApplyLock] while
     * releasing [stateLock] before invoking [proceed].
     *
     * On Xiaomi's owning Looper thread, stock calls and queued replays already share one FIFO
     * queue; [adapterApplyLock] also enforces a single execution order across threads so a
     * validated replay can never apply stale brightness after a concurrent stock request.
     *
     * Returns `null` when a queued self-replay was superseded before entering [proceed].
     */
    fun <T> interceptBrightness(
        adapter: Any?,
        brightnessMethod: Method,
        requested: Int,
        proceed: (Int) -> T
    ): T? {
        adapterApplyLock.lock()
        try {
            val resolved = synchronized(stateLock) {
                val replay = activeReplay.get()
                if (replay != null) {
                    activeReplay.remove()
                    val valid = pendingResubmit === replay.runnable &&
                        requestGeneration == replay.expectedGeneration &&
                        guardActive == replay.requestedGuardState &&
                        dozeStateName == replay.expectedDozeState &&
                        dozeStateName == DOZE_AOD_STATE &&
                        adapter != null &&
                        adapter === replay.adapter &&
                        activeAdapter.get() === adapter &&
                        adapterSetBrightness.get() === brightnessMethod &&
                        brightnessMethod === replay.method
                    if (!valid) return null
                    pendingResubmit = null
                    pendingDispatcher = null
                    replay.applied = true
                    computeResolvedLocked(requested)
                } else {
                    if (adapter != null) {
                        adoptAdapterLocked(adapter, brightnessMethod)
                    }
                    resolveStockBrightnessLocked(requested)
                }
            }
            return proceed(resolved)
        } finally {
            adapterApplyLock.unlock()
        }
    }

    private fun resolveStockBrightnessLocked(requested: Int): Int {
        // A newer stock request supersedes any queued replay so an older raw value cannot
        // overwrite lastRawBrightness or replay stale brightness into the adapter.
        cancelPendingLocked()
        requestGeneration++
        lastRawBrightness = requested
        return computeResolvedLocked(requested)
    }

    private fun computeResolvedLocked(requested: Int): Int {
        val resolved = resolveAodBrightnessRequest(
            requestedBrightness = requested,
            readableBrightness = readableBrightness,
            lyricGuardActive = guardActive,
            dozeStateName = dozeStateName,
            brightnessMode = brightnessMode
        )
        if (resolved != requested) {
            logInfo(
                "AOD brightness clamped raw=$requested resolved=$resolved " +
                    "mode=${brightnessMode.prefValue} state=$dozeStateName"
            )
        }
        return resolved
    }

    fun setLyricGuardActive(active: Boolean) {
        synchronized(stateLock) {
            if (guardActive == active) return
            guardActive = active
            cancelPendingLocked()
            if (dozeStateName == DOZE_AOD_STATE) {
                scheduleResubmitLocked(active)
            }
        }
    }

    private fun cancelPendingLocked() {
        val pending = pendingResubmit
        if (pending != null) {
            pendingDispatcher?.cancel(pending)
        }
        pendingResubmit = null
        pendingDispatcher = null
    }

    private fun scheduleResubmitLocked(requestedGuardState: Boolean) {
        cancelPendingLocked()
        val raw = lastRawBrightness
        val adapter = activeAdapter.get()
        val method = adapterSetBrightness.get()
        val dispatcher = adapterDispatcher
        // Zero/non-positive raw requests are never overridden, so replaying them cannot change
        // the resolved level and would only risk re-sending an off request out of order.
        if (raw == null || raw <= 0 || adapter == null || method == null || dispatcher == null) {
            return
        }
        val expectedGeneration = requestGeneration
        val expectedDozeState = dozeStateName
        val adapterRef = WeakReference(adapter)
        val resubmit = object : Runnable {
            override fun run() {
                try {
                    val currentAdapter = adapterRef.get()
                    val replay = synchronized(stateLock) {
                        if (currentAdapter != null &&
                            pendingResubmit === this &&
                            requestGeneration == expectedGeneration &&
                            guardActive == requestedGuardState &&
                            dozeStateName == expectedDozeState &&
                            dozeStateName == DOZE_AOD_STATE &&
                            activeAdapter.get() === currentAdapter &&
                            adapterSetBrightness.get() === method
                        ) {
                            PendingReplay(
                                runnable = this,
                                adapter = currentAdapter,
                                method = method,
                                expectedGeneration = expectedGeneration,
                                requestedGuardState = requestedGuardState,
                                expectedDozeState = expectedDozeState
                            )
                        } else {
                            null
                        }
                    }
                    if (replay == null) return
                    activeReplay.set(replay)
                    try {
                        beforeReplayInvoke()
                        method.invoke(replay.adapter, raw)
                        if (replay.applied) {
                            logInfo(
                                "AOD brightness raw request re-submitted raw=$raw " +
                                    "guard=$requestedGuardState"
                            )
                        }
                    } catch (error: Exception) {
                        (error as? InvocationTargetException)?.cause
                            ?.let { if (it is Error) throw it }
                        logWarn("AOD brightness re-submit failed", error)
                    } finally {
                        activeReplay.remove()
                    }
                } finally {
                    synchronized(stateLock) {
                        if (pendingResubmit === this) {
                            pendingResubmit = null
                            pendingDispatcher = null
                        }
                    }
                }
            }
        }
        pendingResubmit = resubmit
        pendingDispatcher = dispatcher
        dispatcher.post(resubmit)
    }
}

internal fun resolveAodBrightnessRequest(
    requestedBrightness: Int,
    readableBrightness: Int,
    lyricGuardActive: Boolean,
    dozeStateName: String?,
    brightnessMode: AodBrightnessMode = AodBrightnessMode.DEFAULT
): Int {
    val eligible = lyricGuardActive &&
        dozeStateName == DOZE_AOD_STATE &&
        requestedBrightness > 0 &&
        readableBrightness > 0
    if (!eligible) return requestedBrightness
    return when (brightnessMode) {
        AodBrightnessMode.AUTO -> requestedBrightness
        AodBrightnessMode.LOW -> LOW_AOD_BRIGHTNESS
        // Send CommonUtils.BRIGHTNESS_ON (readableBrightness) rather than 255 so
        // MiuiDozeBrightnessTimeoutAdapter keeps its stock 10 s hold delay.
        AodBrightnessMode.HIGH -> requestedBrightness.coerceAtLeast(readableBrightness)
    }
}

private const val DOZE_AOD_STATE = "DOZE_AOD"
private const val LOW_AOD_BRIGHTNESS = 1
private const val DEFAULT_READABLE_BRIGHTNESS = 255
