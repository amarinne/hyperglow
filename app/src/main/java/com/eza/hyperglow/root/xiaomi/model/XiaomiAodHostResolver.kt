package com.eza.hyperglow.root.xiaomi.model

import android.view.ViewGroup
import com.eza.hyperglow.root.platform.HookLogger
import com.eza.hyperglow.root.platform.PlatformVersion
import com.eza.hyperglow.root.symbols.DexKitRuntime
import com.eza.hyperglow.root.symbols.SymbolResolver
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.WeakHashMap

/**
 * Resolves the Xiaomi AOD root host class for a given class loader.
 *
 * HyperOS 3 and early HyperOS 4 declare `com.miui.aod.AODView`. Newer HyperOS 4 builds may
 * relocate or rename the host while keeping the AOD package loader and structure. Try the exact
 * name first and, on HyperOS 4+ loaders that expose `com.miui.aod.*` markers, fall back to a
 * structural match cached per loader so [com.eza.hyperglow.root.xiaomi.aod.AodSurfaceHook] and
 * [XiaomiCapabilityProbes] always agree on the host class.
 */
internal object XiaomiAodHostResolver {
    private const val TAG = "XiaomiAodHostResolver"
    private const val FEATURE_ID = "aod-host"
    internal const val EXACT_CLASS = "com.miui.aod.AODView"
    internal const val TABLE_MODE_CONTAINER_FIELD = "mTableModeContainer"
    private val HOST_LIFECYCLE_METHODS = listOf("onAttachedToWindow", "onDetachedFromWindow")

    private val AOD_LOADER_MARKERS = arrayOf(
        "com.miui.aod.AODApplication",
        "com.miui.aod.DozeHost",
        "com.miui.aod.AODUpdatePositionController",
        "com.miui.aod.doze.DozeMachine"
    )

    private val resolved = Collections.synchronizedMap(
        WeakHashMap<ClassLoader, WeakReference<Class<*>>>()
    )
    private val missing = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )

    // Loaders whose structural scan could not run yet, so their miss proves nothing.
    private val inconclusive = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<ClassLoader, Boolean>())
    )

    /** Whether [classLoader] holds the AOD package but was scanned before DexKit could load. */
    fun isInconclusive(classLoader: ClassLoader): Boolean = inconclusive.contains(classLoader)

    fun resolve(
        classLoader: ClassLoader,
        hyperOs4OrNewer: Boolean = PlatformVersion.isHyperOs4OrNewer
    ): Class<*>? {
        resolved[classLoader]?.get()?.let { return it }
        if (missing.contains(classLoader)) return null
        val exact = SymbolResolver.resolveClass(classLoader, FEATURE_ID, EXACT_CLASS)
        if (exact != null) {
            resolved[classLoader] = WeakReference(exact)
            return exact
        }
        if (!hyperOs4OrNewer) {
            missing.add(classLoader)
            return null
        }
        // SystemUI creates hundreds of dynamic loaders at startup; only scan loaders that expose
        // the AOD package so unrelated loaders never incur a DexKit census.
        if (!looksLikeAodLoader(classLoader)) {
            missing.add(classLoader)
            return null
        }
        val fallback = findByStructure(classLoader)
        if (fallback == null) {
            // DexKit needs the application context to load, and a loader can arrive before it.
            if (DexKitRuntime.hasPermanentResult(classLoader)) {
                inconclusive.remove(classLoader)
                missing.add(classLoader)
            } else {
                inconclusive.add(classLoader)
            }
            return null
        }
        inconclusive.remove(classLoader)
        resolved[classLoader] = WeakReference(fallback)
        HookLogger.i(
            TAG,
            "AOD host resolved structurally: ${fallback.name} " +
                "loader=${classLoader.javaClass.simpleName}"
        )
        return fallback
    }

    fun looksLikeAodLoader(classLoader: ClassLoader): Boolean =
        AOD_LOADER_MARKERS.any { marker ->
            runCatching { Class.forName(marker, false, classLoader) }.isSuccess
        }

    private fun findByStructure(classLoader: ClassLoader): Class<*>? {
        val names = runCatching {
            // Unbounded on purpose: a cap keeps the first names in dex order, not the likely ones.
            SymbolResolver.classNamesContaining(
                classLoader,
                "aod",
                limit = Int.MAX_VALUE,
                declaredMethods = HOST_LIFECYCLE_METHODS
            )
        }.getOrDefault(emptyList())
        val candidates = ArrayList<Class<*>>()
        for (name in names) {
            val cls = runCatching { Class.forName(name, false, classLoader) }.getOrNull() ?: continue
            if (isAodHostCandidate(cls)) candidates += cls
        }
        return selectAodHostCandidate(candidates)
    }

    internal fun selectAodHostCandidate(candidates: List<Class<*>>): Class<*>? {
        val valid = candidates.filter(::isAodHostCandidate)
        return valid.firstOrNull { hasFieldNamed(it, TABLE_MODE_CONTAINER_FIELD) }
            ?: valid.firstOrNull {
                it.simpleName.contains("AODView", ignoreCase = true) ||
                    it.simpleName.contains("AODRoot", ignoreCase = true)
            }
    }

    internal fun isAodHostCandidate(cls: Class<*>): Boolean {
        if (!ViewGroup::class.java.isAssignableFrom(cls)) return false
        if (cls.isInterface || Modifier.isAbstract(cls.modifiers)) return false
        val methods = cls.declaredMethods
        if (methods.none { it.name == "onAttachedToWindow" && it.parameterCount == 0 }) return false
        if (methods.none { it.name == "onDetachedFromWindow" && it.parameterCount == 0 }) return false
        if (hasFieldNamed(cls, TABLE_MODE_CONTAINER_FIELD)) return true
        val name = cls.simpleName
        return name.contains("AODView", ignoreCase = true) ||
            name.contains("AODRoot", ignoreCase = true)
    }

    private fun hasFieldNamed(cls: Class<*>, name: String): Boolean {
        var type: Class<*>? = cls
        while (type != null && type != Any::class.java) {
            if (type.declaredFields.any { it.name == name }) return true
            type = type.superclass
        }
        return false
    }
}
