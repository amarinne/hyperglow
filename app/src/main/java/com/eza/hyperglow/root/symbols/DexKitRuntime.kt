package com.eza.hyperglow.root.symbols

import com.eza.hyperglow.root.platform.HookLogger
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindField
import org.luckypray.dexkit.query.FindMethod
import java.io.Closeable
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.zip.ZipFile

internal data class LoaderClasspath(
    val rawPaths: List<String>,
    val eligiblePaths: List<String>
) {
    /** True when the loader only carries excluded framework/apex dex archives. */
    val isFrameworkOnlyLoader: Boolean
        get() = rawPaths.isNotEmpty() && eligiblePaths.isEmpty()
}

internal data class AcquiredBridges(
    val bridges: List<DexBridgeHandle>,
    /** True only when every eligible APK on the loader opened cleanly during this scan. */
    val completeCoverage: Boolean,
    /** True when an empty [bridges] result should stop retrying in memory for this loader. */
    val permanentWhenEmpty: Boolean
)

/**
 * Thin seam over `DexKitBridge` so bridge lifecycle, batch reuse, and closure are testable on the
 * JVM without `libdexkit.so`.
 */
internal interface DexBridgeHandle : Closeable {
    val dexNum: Int
    fun findClasses(query: FindClass, loader: ClassLoader): List<() -> Class<*>>
    fun findClassNames(query: FindClass): List<String> = emptyList()
    fun findMethods(query: FindMethod, loader: ClassLoader): List<() -> Method>
    fun findFields(query: FindField, loader: ClassLoader): List<() -> Field>
    fun findInterfaceMethods(
        descriptor: InterfaceMethodDescriptor,
        loader: ClassLoader
    ): List<Pair<InterfaceMethodCandidate, () -> Method>>
}

private class RealDexBridgeHandle(
    private val bridge: DexKitBridge
) : DexBridgeHandle {
    override val dexNum: Int
        get() = bridge.getDexNum()

    override fun findClasses(query: FindClass, loader: ClassLoader): List<() -> Class<*>> =
        bridge.findClass(query).map { data -> { data.getInstance(loader) } }

    override fun findClassNames(query: FindClass): List<String> =
        bridge.findClass(query).map { it.name }

    override fun findMethods(query: FindMethod, loader: ClassLoader): List<() -> Method> =
        bridge.findMethod(query).map { data -> { data.getMethodInstance(loader) } }

    override fun findFields(query: FindField, loader: ClassLoader): List<() -> Field> =
        bridge.findField(query).map { data -> { data.getFieldInstance(loader) } }

    override fun findInterfaceMethods(
        descriptor: InterfaceMethodDescriptor,
        loader: ClassLoader
    ): List<Pair<InterfaceMethodCandidate, () -> Method>> =
        bridge.findMethod(descriptor.toDexKitQuery()).map { data ->
            val candidate = InterfaceMethodCandidate(
                ownerClassName = data.declaredClassName,
                methodName = data.methodName,
                interfaceNames = data.declaredClass?.interfaces?.map { it.name }?.toSet().orEmpty(),
                parameterTypeNames = data.paramTypeNames,
                returnTypeName = data.returnTypeName
            )
            candidate to { data.getMethodInstance(loader) }
        }

    override fun close() {
        bridge.close()
    }
}

/**
 * Excludes framework and APEX JARs that cannot host SystemUI or AOD plugins.
 */
internal fun isDexKitEligiblePath(path: String): Boolean {
    val lower = path.trim().lowercase()
    if (!lower.endsWith(".apk") && !lower.endsWith(".jar")) return false
    if (lower.startsWith("/apex/")) return false
    if (lower.contains("/framework/")) return false
    return true
}

/**
 * Loads `libdexkit.so` into the SystemUI process and scopes native `DexKitBridge` handles to
 * active scan batches.
 *
 * Bridges are deduplicated per APK path inside a batch (`withBridgeScope`) and closed as soon as
 * the outermost active scope exits, so SystemUI never retains native DEX index memory after
 * bootstrap or plugin arrival.
 */
object DexKitRuntime {
    private const val LIB_NAME = "dexkit"
    private const val TAG = "DexKitRuntime"
    private const val NATIVE_FAIL_LIMIT = 3

    // Open handles exist only while an active scan batch or single scoped query is running.
    private val apkBridges = HashMap<String, DexBridgeHandle>()
    private val activeLoaderBridges = WeakHashMap<ClassLoader, List<DexBridgeHandle>>()
    // Bridges retired by hot reload while an active scope still borrows them; closed when the last scope exits.
    private val retiredBridges = ArrayList<DexBridgeHandle>()
    // Tracks loaders that already completed a bridge attempt (including empty/excluded classpaths)
    // independently of open native handles, so releasing bridges never breaks permanent-miss state.
    private val completedLoaders = WeakHashMap<ClassLoader, Boolean>()
    // Tracks loaders where every eligible APK opened cleanly, so permanent negative misses are safe to cache.
    private val completeCoverageLoaders = WeakHashMap<ClassLoader, Boolean>()
    private var activeScopeCount = 0

    private var nativeLoaded = false
    private var libraryLoadAttempted = false
    private var extractionFailures = 0

    // Optional JVM unit-test overrides; null in production.
    @Volatile
    private var testClasspathEnumerator: ((ClassLoader) -> List<String>)? = null
    @Volatile
    private var testBridgeOpener: ((String) -> DexBridgeHandle?)? = null
    @Volatile
    private var testNativeReady: Boolean? = null
    @Volatile
    private var testStampProvider: ((String) -> ApkStamp)? = null

    /**
     * Scopes native bridge lifetime to [block]. Nested scopes reuse open bridges; all bridges are
     * closed once the outermost scope finishes.
     */
    fun <T> withBridgeScope(block: () -> T): T {
        beginBridgeScope()
        return try {
            block()
        } finally {
            endBridgeScope()
        }
    }

    @Synchronized
    internal fun beginBridgeScope() {
        activeScopeCount += 1
    }

    @Synchronized
    internal fun endBridgeScope() {
        if (activeScopeCount <= 0) return
        activeScopeCount -= 1
        if (activeScopeCount == 0) {
            closeOpenBridgesLocked()
        }
    }

    /**
     * Closes idle native bridges without discarding resolved symbol caches or permanent-result
     * loader markers. If another thread is inside an active scope, bridges close when it exits.
     */
    @Synchronized
    fun releaseBridges() {
        if (activeScopeCount == 0) {
            closeOpenBridgesLocked()
        }
    }

    /**
     * Hot-reload boundary: retires current bridges and forgets completed loader state.
     * Bridges borrowed by an in-flight scope stay open until that scope exits so concurrent
     * callbacks never observe a closed handle mid-query.
     */
    @Synchronized
    fun clearBridges() {
        retiredBridges.addAll(apkBridges.values)
        apkBridges.clear()
        activeLoaderBridges.clear()
        completedLoaders.clear()
        completeCoverageLoaders.clear()
        if (activeScopeCount == 0) {
            closeRetiredBridgesLocked()
        }
        // A loaded library remains mapped in this process; never truncate or reload its file.
    }

    @Synchronized
    internal fun openBridgeCount(): Int = apkBridges.size + retiredBridges.size

    @Synchronized
    fun hasPermanentResult(loader: ClassLoader): Boolean =
        completedLoaders.containsKey(loader) || extractionFailures >= NATIVE_FAIL_LIMIT

    @Synchronized
    fun hasCompleteCoverage(loader: ClassLoader): Boolean =
        completeCoverageLoaders.containsKey(loader)

    internal fun classpathInfo(hostClassLoader: ClassLoader): LoaderClasspath {
        val raw = (testClasspathEnumerator?.invoke(hostClassLoader) ?: enumerate(hostClassLoader))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val eligible = raw.filter(::isDexKitEligiblePath)
        return LoaderClasspath(rawPaths = raw, eligiblePaths = eligible)
    }

    fun isFrameworkOnlyLoader(hostClassLoader: ClassLoader): Boolean =
        classpathInfo(hostClassLoader).isFrameworkOnlyLoader

    internal fun apkStamps(eligiblePaths: List<String>): List<ApkStamp> =
        eligiblePaths.map { path ->
            testStampProvider?.invoke(path) ?: run {
                val file = File(path)
                if (file.isFile) {
                    ApkStamp(path, file.lastModified(), file.length())
                } else {
                    ApkStamp(path, 0L, 0L)
                }
            }
        }

    /**
     * Runs [block] with the active bridges and per-scan coverage for [hostClassLoader].
     * Automatically opens and closes a scope when called outside an outer [withBridgeScope],
     * so standalone lookups never leak.
     */
    internal fun <T> withBridges(
        moduleApkPathProvider: (() -> String?)?,
        hostClassLoader: ClassLoader,
        hostContext: android.content.Context? = null,
        block: (AcquiredBridges) -> T
    ): T = withBridgeScope {
        val acquired = acquireBridges(moduleApkPathProvider, hostClassLoader, hostContext)
        block(acquired)
    }

    @Synchronized
    private fun acquireBridges(
        moduleApkPathProvider: (() -> String?)?,
        hostClassLoader: ClassLoader,
        hostContext: android.content.Context?
    ): AcquiredBridges {
        activeLoaderBridges[hostClassLoader]?.let { cached ->
            val complete = completeCoverageLoaders.containsKey(hostClassLoader)
            return AcquiredBridges(
                bridges = cached,
                completeCoverage = complete,
                permanentWhenEmpty = completedLoaders.containsKey(hostClassLoader) ||
                    extractionFailures >= NATIVE_FAIL_LIMIT
            )
        }
        val info = classpathInfo(hostClassLoader)
        if (info.eligiblePaths.isEmpty()) {
            // Only mark permanent when the classpath is real (e.g. framework-only JARs) or a module
            // was actually installed; unit tests with null module and no pathList stay retryable.
            val permanent = info.isFrameworkOnlyLoader || moduleApkPathProvider != null
            if (permanent) {
                completedLoaders[hostClassLoader] = true
                completeCoverageLoaders[hostClassLoader] = true
                activeLoaderBridges[hostClassLoader] = emptyList()
            }
            return AcquiredBridges(
                bridges = emptyList(),
                completeCoverage = permanent,
                permanentWhenEmpty = permanent || extractionFailures >= NATIVE_FAIL_LIMIT
            )
        }
        val nativeReady = testNativeReady ?: run {
            val apkProvider = moduleApkPathProvider ?: return AcquiredBridges(
                bridges = emptyList(),
                completeCoverage = false,
                permanentWhenEmpty = extractionFailures >= NATIVE_FAIL_LIMIT
            )
            loadNative(apkProvider, hostContext)
        }
        // Do not cache an empty result while native loading is waiting for application context.
        if (!nativeReady) {
            return AcquiredBridges(
                bridges = emptyList(),
                completeCoverage = false,
                permanentWhenEmpty = extractionFailures >= NATIVE_FAIL_LIMIT
            )
        }
        val created = ArrayList<DexBridgeHandle>()
        var complete = true
        for (path in info.eligiblePaths) {
            val existing = apkBridges[path]
            if (existing != null) {
                created.add(existing)
                continue
            }
            val started = System.nanoTime()
            try {
                val bridge = openBridge(path)
                if (bridge == null) {
                    complete = false
                    continue
                }
                if (bridge.dexNum == 0) {
                    bridge.close()
                    continue
                }
                apkBridges[path] = bridge
                created.add(bridge)
                runCatching {
                    HookLogger.i(TAG, "bridge created path=$path dexNum=${bridge.dexNum}")
                }
            } catch (error: Exception) {
                complete = false
                runCatching { HookLogger.w(TAG, "bridge failed path=$path", error) }
            } finally {
                SymbolSourceLog.bridgeNanos(System.nanoTime() - started)
            }
        }
        if (complete) {
            completedLoaders[hostClassLoader] = true
            completeCoverageLoaders[hostClassLoader] = true
            activeLoaderBridges[hostClassLoader] = created
        }
        return AcquiredBridges(
            bridges = created,
            completeCoverage = complete,
            permanentWhenEmpty = complete || extractionFailures >= NATIVE_FAIL_LIMIT
        )
    }

    private fun openBridge(path: String): DexBridgeHandle? {
        testBridgeOpener?.let { return it(path) }
        return RealDexBridgeHandle(DexKitBridge.create(path))
    }

    private fun closeOpenBridgesLocked() {
        apkBridges.values.forEach { bridge ->
            runCatching { bridge.close() }
                .onFailure { runCatching { HookLogger.w(TAG, "bridge close failed", it) } }
        }
        apkBridges.clear()
        activeLoaderBridges.clear()
        closeRetiredBridgesLocked()
    }

    private fun closeRetiredBridgesLocked() {
        retiredBridges.forEach { bridge ->
            runCatching { bridge.close() }
                .onFailure { runCatching { HookLogger.w(TAG, "retired bridge close failed", it) } }
        }
        retiredBridges.clear()
    }

    @Synchronized
    internal fun setTestOverridesForUnitTest(
        classpathEnumerator: ((ClassLoader) -> List<String>)? = null,
        bridgeOpener: ((String) -> DexBridgeHandle?)? = null,
        nativeReady: Boolean? = null,
        stampProvider: ((String) -> ApkStamp)? = null
    ) {
        testClasspathEnumerator = classpathEnumerator
        testBridgeOpener = bridgeOpener
        testNativeReady = nativeReady
        testStampProvider = stampProvider
    }

    @Synchronized
    internal fun resetTestOverridesForUnitTest() {
        testClasspathEnumerator = null
        testBridgeOpener = null
        testNativeReady = null
        testStampProvider = null
        activeScopeCount = 0
        closeOpenBridgesLocked()
        completedLoaders.clear()
        completeCoverageLoaders.clear()
    }

    /** Walks the loader's dex path list; the field is declared on BaseDexClassLoader. */
    private fun enumerate(hostClassLoader: ClassLoader): List<String> {
        return try {
            var scope: Class<*>? = hostClassLoader.javaClass
            var pathList: Any? = null
            while (scope != null && pathList == null) {
                pathList = try {
                    scope.getDeclaredField("pathList").apply { isAccessible = true }.get(hostClassLoader)
                } catch (_: NoSuchFieldException) {
                    null
                }
                scope = scope.superclass
            }
            pathList ?: return emptyList()
            val dexElements = pathList.javaClass.getDeclaredField("dexElements").apply {
                isAccessible = true
            }.get(pathList) as? Array<*> ?: return emptyList()
            val paths = ArrayList<String>()
            for (element in dexElements) {
                element?.let { paths.add(elementFieldToString(it)) }
            }
            paths
        } catch (error: Exception) {
            HookLogger.w(TAG, "classpath unavailable loader=${hostClassLoader.javaClass.simpleName}", error)
            emptyList()
        }
    }

    private fun elementFieldToString(element: Any): String {
        for (name in arrayOf("path", "file", "zipFile")) {
            val value = try {
                element.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(element)
            } catch (_: NoSuchFieldException) {
                continue
            }
            when (value) {
                is File -> return value.absolutePath
                is String -> return value
                is java.util.zip.ZipFile -> return value.name
                is java.nio.file.Path -> return value.toString()
                else -> continue
            }
        }
        // No named field surfaced a path; the element still tells its owner.
        return element.javaClass.simpleName
    }

    private fun loadNative(
        moduleApkPathProvider: () -> String?,
        hostContext: android.content.Context?
    ): Boolean {
        if (nativeLoaded) return true
        if (!libraryLoadAttempted) {
            libraryLoadAttempted = true
            try {
                System.loadLibrary(LIB_NAME)
                nativeLoaded = true
                return true
            } catch (_: UnsatisfiedLinkError) {
                // Expected when LSPosed does not expose the module's APK native search path.
            } catch (error: SecurityException) {
                runCatching { HookLogger.w(TAG, "native search path unavailable", error) }
            }
        }
        // Pre-application misses do not consume the bounded extraction attempts.
        if (hostContext == null || extractionFailures >= NATIVE_FAIL_LIMIT) return false
        try {
            val moduleApk = moduleApkPathProvider()
                ?: throw IllegalStateException("module APK path unavailable")
            val path = resolveExtractDir(hostContext)
            extractLib(moduleApk, path)
            System.load(path.absolutePath)
            nativeLoaded = true
            return true
        } catch (error: UnsatisfiedLinkError) {
            runCatching { HookLogger.w(TAG, "native extraction could not load", error) }
        } catch (error: Exception) {
            runCatching { HookLogger.w(TAG, "native extraction unavailable", error) }
        }
        extractionFailures += 1
        return false
    }

    private fun extractLib(moduleApk: String, target: File) {
        val abi = BuildAbi.current
        ZipFile(File(moduleApk)).use { zip ->
            // The dependency packages the library under its full name: lib/<abi>/libdexkit.so.
            val entry = zip.getEntry("lib/$abi/lib$LIB_NAME.so")
                ?: throw IllegalStateException("libdexkit.so missing for abi=$abi")
            zip.getInputStream(entry).use { input ->
                target.outputStream().use { output ->
                    check(input.copyTo(output) > 0) { "empty native library" }
                }
            }
        }
    }

    /** A private, writable location is required; /data/local/tmp is not writable by SystemUI. */
    private fun resolveExtractDir(hostContext: android.content.Context?): File {
        val base = hostContext?.codeCacheDir
            ?: throw IllegalStateException("no host context for extraction dir")
        return File(base, "libdexkit.so")
    }

    private object BuildAbi {
        val current: String
            get() = android.os.Build.SUPPORTED_ABIS.firstOrNull {
                if (android.os.Process.is64Bit()) it == "arm64-v8a" || it == "x86_64"
                else it == "armeabi-v7a" || it == "x86"
            } ?: throw IllegalStateException("no supported process ABI")
    }
}
