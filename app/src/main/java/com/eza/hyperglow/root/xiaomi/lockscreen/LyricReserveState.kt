package com.eza.hyperglow.root.xiaomi.lockscreen

import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.HookRegistry
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.Hooker
import io.github.libxposed.api.XposedModule
import java.lang.ref.WeakReference
import java.util.Collections

/**
 * Reserves vertical space above or below the lockscreen media card inside MIUI's
 * `NotificationStackScrollLayout` by shifting the media header and subsequent visible children
 * via `offsetTopAndBottom` inside `onLayout`, avoiding `translationY` resets on MIUI frames.
 */
internal object LyricReserveState {
    private const val TAG = "LyricReserve"
    private const val FEATURE_ID = "lockscreen-lyric-reserve"

    @Volatile
    private var module: XposedModule? = null

    @Volatile
    private var headerOffsetPx = 0

    @Volatile
    private var childOffsetPx = 0

    @Volatile
    private var appliedHeaderOffsetPx = 0

    private var stackRef: WeakReference<ViewGroup>? = null
    private var headerRef: WeakReference<View>? = null
    private val hookedMethods = Collections.synchronizedSet(mutableSetOf<String>())
    private val layoutDepth = ThreadLocal.withInitial { 0 }

    fun bindModule(module: XposedModule) {
        this.module = module
    }

    fun update(
        stack: ViewGroup?,
        header: View?,
        headerOffsetPx: Int,
        childOffsetPx: Int
    ) {
        if (stack == null || header == null || (headerOffsetPx == 0 && childOffsetPx == 0)) {
            clear()
            return
        }
        val changed = this.headerOffsetPx != headerOffsetPx ||
            this.childOffsetPx != childOffsetPx ||
            this.stackRef?.get() !== stack ||
            this.headerRef?.get() !== header
        this.headerOffsetPx = headerOffsetPx
        this.childOffsetPx = childOffsetPx
        this.stackRef = WeakReference(stack)
        this.headerRef = WeakReference(header)
        install(stack.javaClass)
        if (changed) stack.requestLayout()
    }

    fun clear() {
        val stack = stackRef?.get()
        val changed = headerOffsetPx != 0 || childOffsetPx != 0
        headerOffsetPx = 0
        childOffsetPx = 0
        appliedHeaderOffsetPx = 0
        stackRef = null
        headerRef = null
        if (changed && stack != null) stack.requestLayout()
    }

    fun currentHeaderOffsetPx(): Int = appliedHeaderOffsetPx

    private fun install(stackClass: Class<*>) {
        val activeModule = module ?: return
        val method = resolveMostDerivedOnLayout(stackClass) ?: return
        val key = "${method.declaringClass.name}#onLayout"
        if (!hookedMethods.add(key)) return
        runCatching {
            HookRegistry.hook(activeModule, FEATURE_ID, method, LayoutHooker)
            HookLogger.i(TAG, "onLayout hook installed ${method.declaringClass.name}")
        }.onFailure { error ->
            hookedMethods.remove(key)
            HookLogger.w(TAG, "onLayout hook failed ${method.declaringClass.name}", error)
        }
    }

    private fun apply(stack: ViewGroup): Boolean {
        val headerShift = headerOffsetPx
        val childShift = childOffsetPx
        if (headerShift == 0 && childShift == 0) return true
        val header = headerRef?.get() ?: return false
        if (header.parent !== stack) return false
        val headerIndex = stack.indexOfChild(header)
        if (headerIndex < 0) return false
        if (headerShift != 0) header.offsetTopAndBottom(headerShift)
        for (index in headerIndex + 1 until stack.childCount) {
            val child = stack.getChildAt(index)
            if (child.visibility == View.GONE) continue
            if (childShift != 0) child.offsetTopAndBottom(childShift)
        }
        return true
    }

    private object LayoutHooker : Hooker {
        override fun intercept(chain: Chain): Any? {
            val stack = chain.thisObject as? ViewGroup
            val isTrackedStack = stack != null && stack === stackRef?.get()
            if (!isTrackedStack) return chain.proceed()
            val depth = layoutDepth.get() ?: 0
            layoutDepth.set(depth + 1)
            if (depth == 0) appliedHeaderOffsetPx = 0
            return try {
                val result = chain.proceed()
                if (depth == 0) {
                    val applied = apply(stack)
                    appliedHeaderOffsetPx = if (applied) headerOffsetPx else 0
                }
                result
            } finally {
                if (depth == 0) layoutDepth.remove() else layoutDepth.set(depth)
            }
        }
    }
}

internal fun resolveMostDerivedOnLayout(
    stackClass: Class<*>,
    stopBefore: Class<*> = ViewGroup::class.java
): java.lang.reflect.Method? {
    var type: Class<*>? = stackClass
    while (type != null && type != stopBefore && type != Any::class.java) {
        val match = type.declaredMethods.firstOrNull { method ->
            method.name == "onLayout" &&
                method.parameterTypes.contentEquals(ON_LAYOUT_PARAM_TYPES)
        }
        if (match != null) return match
        type = type.superclass
    }
    return null
}

private val ON_LAYOUT_PARAM_TYPES: Array<Class<*>> = arrayOf(
    java.lang.Boolean.TYPE,
    java.lang.Integer.TYPE,
    java.lang.Integer.TYPE,
    java.lang.Integer.TYPE,
    java.lang.Integer.TYPE
)
