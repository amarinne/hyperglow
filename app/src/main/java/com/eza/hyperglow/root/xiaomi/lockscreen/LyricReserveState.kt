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
        var type: Class<*>? = stackClass
        while (type != null && type != ViewGroup::class.java) {
            for (method in type.declaredMethods) {
                if (method.name != "onLayout" || method.parameterTypes.size != 5) continue
                val key = "${type.name}#onLayout"
                if (!hookedMethods.add(key)) continue
                runCatching {
                    HookRegistry.hook(activeModule, FEATURE_ID, method, LayoutHooker)
                    HookLogger.i(TAG, "onLayout hook installed ${type.name}")
                }.onFailure { error ->
                    HookLogger.w(TAG, "onLayout hook failed ${type.name}", error)
                }.getOrNull()
            }
            type = type.superclass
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
            appliedHeaderOffsetPx = 0
            val result = chain.proceed()
            val stack = chain.thisObject as? ViewGroup
            if (stack != null) {
                val applied = apply(stack)
                appliedHeaderOffsetPx = if (applied) headerOffsetPx else 0
            }
            return result
        }
    }
}
