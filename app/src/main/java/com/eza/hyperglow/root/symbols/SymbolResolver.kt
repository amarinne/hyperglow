package com.eza.hyperglow.root.symbols

import android.content.Context
import android.content.pm.ApplicationInfo
import com.eza.hyperglow.BuildConfig
import com.eza.hyperglow.root.platform.HookLogger
import io.github.libxposed.api.XposedModule
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindField
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.FieldMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

/**
 * Where a resolved symbol came from.
 */
enum class SymbolSource { BUNDLED, DEXKIT }

/**
 * Sourcing strategy per hook install:
 * - [SymbolPolicy.BUNDLED]: reflection with the baked Xiaomi/Keyguard names.
 * - [SymbolPolicy.DEXKIT_ONLY]: answer every request through DexKit (experiment arm).
 * - [SymbolPolicy.DEXKIT_FALLBACK]: reflection first, DexKit only on a miss — the production
 *   default. A bridge-unavailable DexKit lookup stays retryable, so the AOD loader's arrival can
 *   still satisfy earlier misses.
 */
enum class SymbolPolicy { BUNDLED, DEXKIT_ONLY, DEXKIT_FALLBACK }

/**
 * An exact owner/member contract shared by reflection and DexKit. Renamed symbols require
 * separately verified fingerprints; this resolver does not guess neighboring hook targets.
 */
data class SymbolRequest(
    val ownerClassName: String?,
    val memberName: String,
    val parameterTypeNames: List<String> = emptyList(),
    val expectedFieldType: String? = null,
    val dexKitSearchPackages: List<String> = emptyList()
) {
    companion object {
        fun method(owner: String, name: String, vararg parameterTypes: String) =
            SymbolRequest(owner, name, parameterTypes.toList())

        fun field(owner: String, name: String, expectedType: String? = null) =
            SymbolRequest(owner, name, expectedFieldType = expectedType)
    }
}

data class ResolvedSymbol(
    val source: SymbolSource,
    val method: Method? = null,
    val field: Field? = null,
    val resolveNanos: Long = 0
)

/**
 * Hooking a private member does not require accessibility on the module side, but invoking the
 * captured invoker does; every resolved member is marked accessible once, here.
 */
private fun Method.accessible(): Method = apply { isAccessible = true }

private fun Field.accessible() = apply { isAccessible = true }

data class SymbolStats(
    val policy: SymbolPolicy,
    val dexKitBridgeMillis: Long,
    val dexKitQueries: Long,
    val dexKitMillis: Long,
    val bundledHits: Long,
    val bundledMisses: Long,
    val bundledMillis: Long
)

/**
 * Per-feature provenance ledger: which feature asked, what it needed, and which arm resolved it.
 * Resolution counts are *successful* resolutions; attempts are tracked separately by the
 * resolver, so a failed try cannot inflate the arm's effectiveness.
 */
object SymbolSourceLog {
    private data class Entry(
        val featureId: String,
        val descriptor: String,
        val hit: Boolean,
        val source: SymbolSource?
    )

    private val entries = ArrayList<Entry>()
    private var bridgeNanosTotal = 0L

    fun record(featureId: String, descriptor: String, hit: Boolean, source: SymbolSource?) {
        synchronized(this) { entries.add(Entry(featureId, descriptor, hit, source)) }
    }

    /** Accrues bridge-open time; individual creates are summed, never overwritten. */
    fun bridgeNanos(value: Long) {
        synchronized(this) { bridgeNanosTotal += value }
    }

    fun bridgeTotal(): Long = synchronized(this) { bridgeNanosTotal / 1_000_000L }

    fun reset() {
        synchronized(this) { entries.clear(); bridgeNanosTotal = 0 }
    }

    fun summary(): String = synchronized(this) {
        val dex = entries.count { it.hit && it.source == SymbolSource.DEXKIT }
        val bundled = entries.count { it.hit && it.source == SymbolSource.BUNDLED }
        val misses = entries.count { !it.hit }
        buildString {
            append("bundled=").append(bundled)
            append(" dexkit=").append(dex)
            append(" miss=").append(misses)
            append(" bridgeMs=").append(bridgeNanosTotal / 1_000_000L)
            misses.takeIf { it > 0 }?.let {
                append(" misses=")
                append(
                    entries.filter { !it.hit }.joinToString(",") {
                        "${it.featureId}:${it.descriptor}"
                    }
                )
            }
        }
    }
}

/**
 * Central symbol gate every hook install and capability probe routes through. Sourcing policy is
 * read once per application so the owner can compare arms on the live device without rebuilding:
 *
 *   su -c setprop debug.hyperglow.symbols dexkit-only
 */
object SymbolResolver {
    private const val TAG = "SymbolResolver"
    private const val POLICY_PROPERTY = "debug.hyperglow.symbols"
    private const val DEXKIT_ONLY_VALUE = "dexkit-only"
    private const val DEXKIT_FALLBACK_VALUE = "dexkit-fallback"
    private const val BUNDLED_VALUE = "bundled"
    private const val NANOS_PER_MS = 1_000_000L

    @Volatile
    private var module: XposedModule? = null
    @Volatile
    private var hostContext: Context? = null
    @Volatile
    private var policy: SymbolPolicy = SymbolPolicy.DEXKIT_FALLBACK
    @Volatile
    private var diskCache: SymbolDiskCache = SymbolDiskCache()

    private val dexKitQueries = AtomicCounter()
    private val dexKitNanos = AtomicCounter()
    private val bundledHits = AtomicCounter()
    private val bundledMisses = AtomicCounter()
    private val bundledNanos = AtomicCounter()

    private val methodCache = SymbolCache<Method>()
    private val fieldCache = SymbolCache<Field>()
    private val classCache = SymbolCache<Class<*>>()
    private val interfaceMethodCache = SymbolCache<Method>()
    private val fallbackFiltersLock = Any()
    private val fallbackFilters = LinkedHashMap<String, SymbolFallbackFilter>()
    // Serializes generation retirement with memory/disk cache mutations so a paused pre-reload
    // callback can never publish stale state after clearCaches().
    private val cacheMutationLock = Any()
    private val generation = AtomicInteger(0)

    private inline fun commitForGeneration(gen: Int, block: () -> Unit) {
        synchronized(cacheMutationLock) {
            if (generation.get() == gen) {
                block()
            }
        }
    }

    /** Registers an OEM fallback filter; idempotent by [SymbolFallbackFilter.filterId]. */
    internal fun registerFallbackFilter(filter: SymbolFallbackFilter) {
        val contextSnapshot = synchronized(fallbackFiltersLock) {
            fallbackFilters[filter.filterId] = filter
            hostContext
        }
        if (contextSnapshot != null) {
            filter.observeContext(contextSnapshot)
        }
    }

    private fun registeredFilters(): List<SymbolFallbackFilter> = synchronized(fallbackFiltersLock) {
        fallbackFilters.values.toList()
    }

    fun install(module: XposedModule): SymbolPolicy {
        this.module = module
        this.policy = readPolicy()
        dexKitQueries.reset()
        dexKitNanos.reset()
        bundledHits.reset()
        bundledMisses.reset()
        bundledNanos.reset()
        SymbolSourceLog.reset()
        HookLogger.i(TAG, "policy=${policy.name}")
        return policy
    }

    internal fun currentPolicy(): SymbolPolicy = policy

    /**
     * Scopes native DexKit bridge reuse and disk-cache batching to one install/probe pass.
     * All bridges opened inside [block] close before this call returns.
     */
    fun <T> withBridgeScope(block: () -> T): T {
        diskCache.beginBatch()
        return try {
            DexKitRuntime.withBridgeScope(block)
        } finally {
            diskCache.endBatch()
        }
    }

    /** Explicitly closes idle native DexKit bridges without clearing resolved symbol caches. */
    fun releaseBridges() {
        DexKitRuntime.releaseBridges()
    }

    /**
     * Attaches the persistent symbol disk cache before `Application.onCreate()` using the host's
     * device-protected (or credential-protected) data directory from `PackageLoadedParam`, so warm
     * restarts serve the initial `onPackageLoaded()` pass straight from disk.
     */
    fun observeApplicationInfo(appInfo: ApplicationInfo?) {
        if (appInfo == null) return
        val dataRoot = listOfNotNull(
            appInfo.deviceProtectedDataDir?.takeIf { it.isNotEmpty() },
            appInfo.dataDir?.takeIf { it.isNotEmpty() }
        ).firstOrNull { File(it).isDirectory } ?: return
        diskCache.attachDirectory(File(dataRoot, "code_cache"))
    }

    /**
     * Arrives once the host application actually exists. Supplies a writable directory for
     * `libdexkit.so` extraction and the persistent symbol disk cache, and records known AOD APK
     * paths from PackageManager.
     */
    fun observeContext(context: Context) {
        hostContext = context
        registeredFilters().forEach { it.observeContext(context) }
        val cacheDir = runCatching { context.codeCacheDir ?: context.cacheDir }.getOrNull()
        if (cacheDir != null) {
            diskCache.attachDirectory(cacheDir)
        }
    }

    /** Hot-reload boundary: retirement re-derives every loader's entries and retires bridges. */
    fun clearCaches() {
        synchronized(cacheMutationLock) {
            generation.incrementAndGet()
            methodCache.clear()
            fieldCache.clear()
            classCache.clear()
            interfaceMethodCache.clear()
            diskCache.clearMemory()
        }
        DexKitRuntime.clearBridges()
    }

    /**
     * Resolves a unique structural interface-method implementation via DexKit, with per-loader
     * memory caching and version/APK-stamp disk caching so warm restarts require zero DexKit scans.
     */
    internal fun resolveInterfaceMethod(
        loader: ClassLoader,
        featureId: String,
        descriptor: InterfaceMethodDescriptor,
        loaderGate: (ClassLoader, LoaderClasspath) -> Boolean,
        rehydrator: (ClassLoader, String, String) -> Method?,
        cacheMemberKey: String = "<interface:${descriptor.interfaceName}>"
    ): Method? {
        val gen = generation.get()
        val cacheRequest = descriptor.toCacheRequest(cacheMemberKey)
        val wireDescriptor = descriptor.wireDescriptor
        interfaceMethodCache.read(loader, cacheRequest)?.let { return it.value }
        if (policy == SymbolPolicy.BUNDLED) {
            SymbolSourceLog.record(
                featureId,
                "method:$wireDescriptor",
                hit = false,
                source = null
            )
            commitForGeneration(gen) {
                interfaceMethodCache.write(loader, cacheRequest, null)
            }
            return null
        }

        val classpath = DexKitRuntime.classpathInfo(loader)
        if (!loaderGate(loader, classpath)) {
            commitForGeneration(gen) {
                interfaceMethodCache.write(loader, cacheRequest, null)
            }
            return null
        }

        val classpathStamp = if (policy == SymbolPolicy.DEXKIT_FALLBACK) {
            classpathStampOf(DexKitRuntime.apkStamps(classpath.eligiblePaths))
        } else {
            ""
        }
        if (classpathStamp.isNotEmpty()) {
            when (val cached = diskCache.read(classpathStamp, DiskSymbolKind.INTERFACE_METHOD, wireDescriptor)) {
                is DiskCacheEntry.Hit -> {
                    val split = cached.payload.indexOf('#')
                    val rehydrated = if (split > 0 && split < cached.payload.lastIndex) {
                        rehydrator(
                            loader,
                            cached.payload.substring(0, split),
                            cached.payload.substring(split + 1)
                        )
                    } else {
                        null
                    }
                    if (rehydrated != null) {
                        commitForGeneration(gen) {
                            interfaceMethodCache.write(loader, cacheRequest, rehydrated)
                        }
                        SymbolSourceLog.record(
                            featureId,
                            "method:$wireDescriptor",
                            hit = true,
                            source = SymbolSource.DEXKIT
                        )
                        return rehydrated
                    }
                    commitForGeneration(gen) {
                        diskCache.remove(classpathStamp, DiskSymbolKind.INTERFACE_METHOD, wireDescriptor)
                    }
                }
                DiskCacheEntry.Miss -> {
                    commitForGeneration(gen) {
                        interfaceMethodCache.write(loader, cacheRequest, null)
                    }
                    SymbolSourceLog.record(
                        featureId,
                        "method:$wireDescriptor",
                        hit = false,
                        source = SymbolSource.DEXKIT
                    )
                    return null
                }
                null -> Unit
            }
        }

        val started = System.nanoTime()
        dexKitQueries.increment()
        var scanCompleteCoverage = false
        var scanPermanentWhenEmpty = false
        val resolution = DexKitRuntime.withBridges(moduleApkPathProvider(), loader, hostContext) { acquired ->
            scanCompleteCoverage = acquired.completeCoverage
            scanPermanentWhenEmpty = acquired.permanentWhenEmpty
            if (acquired.bridges.isEmpty()) {
                null
            } else {
                InterfaceMethodDexKit.resolve(acquired.bridges, loader, descriptor)
            }
        }
        dexKitNanos.add(System.nanoTime() - started)

        if (resolution == null) {
            SymbolSourceLog.record(
                featureId,
                "method:$wireDescriptor",
                hit = false,
                source = SymbolSource.DEXKIT
            )
            if (scanPermanentWhenEmpty) {
                commitForGeneration(gen) {
                    interfaceMethodCache.write(loader, cacheRequest, null)
                    if (scanCompleteCoverage && classpathStamp.isNotEmpty()) {
                        diskCache.write(
                            classpathStamp,
                            DiskSymbolKind.INTERFACE_METHOD,
                            wireDescriptor,
                            DiskCacheEntry.Miss
                        )
                    }
                }
            }
            return null
        }

        val method = resolution.method?.apply { isAccessible = true }
        val canPersist = method != null ||
            (resolution.status != InterfaceMethodResolutionStatus.QUERY_ERROR && scanCompleteCoverage)
        if (canPersist) {
            commitForGeneration(gen) {
                interfaceMethodCache.write(loader, cacheRequest, method)
                if (classpathStamp.isNotEmpty()) {
                    val diskEntry = if (method != null) {
                        DiskCacheEntry.Hit("${method.declaringClass.name}#${method.name}")
                    } else {
                        DiskCacheEntry.Miss
                    }
                    diskCache.write(
                        classpathStamp,
                        DiskSymbolKind.INTERFACE_METHOD,
                        wireDescriptor,
                        diskEntry
                    )
                }
            }
        }
        if (resolution.status == InterfaceMethodResolutionStatus.AMBIGUOUS) {
            logWarn("Interface method ambiguous feature=$featureId candidates=${resolution.candidates.size}")
        } else if (resolution.status == InterfaceMethodResolutionStatus.QUERY_ERROR) {
            logWarn("Interface method query failed feature=$featureId", resolution.error)
        }
        SymbolSourceLog.record(
            featureId,
            "method:$wireDescriptor",
            hit = method != null,
            source = SymbolSource.DEXKIT
        )
        return method
    }

    fun resolveClass(loader: ClassLoader, featureId: String, owner: String): Class<*>? {
        val gen = generation.get()
        val request = SymbolRequest(owner, "<class>")
        classCache.read(loader, request)?.let { return it.value }
        val resolution: ClassOutcome = when {
            frameworkOwned(owner) || policy == SymbolPolicy.BUNDLED ->
                ClassOutcome(bundledClass(loader, request), SymbolSource.BUNDLED, cacheable = true)
            policy == SymbolPolicy.DEXKIT_ONLY -> dexKitClass(loader, request, useDiskCache = false, gen = gen)
            else -> {
                val bundled = bundledClass(loader, request)
                if (bundled != null) {
                    ClassOutcome(bundled, SymbolSource.BUNDLED, cacheable = true)
                } else if (!allowDexKitFallback(loader, request, memberAbsentOnLoadedOwner = false)) {
                    ClassOutcome(null, SymbolSource.BUNDLED, cacheable = true)
                } else {
                    dexKitClass(loader, request, useDiskCache = true, gen = gen)
                }
            }
        }
        if (resolution.cacheable) {
            commitForGeneration(gen) {
                classCache.write(loader, request, resolution.clazz)
            }
        }
        SymbolSourceLog.record(featureId, "class:$owner", resolution.clazz != null, resolution.source)
        return resolution.clazz
    }

    /**
     * Ordered candidates for a seam whose shape moved between ROM generations.
     *
     * Under [SymbolPolicy.DEXKIT_FALLBACK], bundled reflection runs across every ordered candidate
     * before any candidate falls back to DexKit, so a later ROM shape resolving via reflection
     * triggers zero DexKit queries.
     */
    fun resolveMethodInOrder(
        loader: ClassLoader,
        featureId: String,
        requests: List<SymbolRequest>
    ): Method? {
        if (requests.isEmpty()) return null
        if (policy != SymbolPolicy.DEXKIT_FALLBACK) {
            for (request in requests) {
                resolveMethod(loader, featureId, request)?.let { return it }
            }
            return null
        }

        val gen = generation.get()
        val fallbackCandidates = ArrayList<Pair<SymbolRequest, Boolean>>()
        for (request in requests) {
            val cached = methodCache.read(loader, request)
            if (cached != null) {
                if (cached.value != null) return cached.value
                continue
            }
            val bundled = bundledMethod(loader, request)
            if (bundled.symbol != null) {
                commitForGeneration(gen) {
                    methodCache.write(loader, request, bundled.symbol.method)
                }
                recordMethodLog(featureId, request, bundled.symbol)
                return bundled.symbol.method
            }
            if (frameworkOwned(request.ownerClassName)) {
                commitForGeneration(gen) {
                    methodCache.write(loader, request, null)
                }
                recordMethodLog(featureId, request, null)
            } else {
                fallbackCandidates.add(request to bundled.memberAbsentOnLoadedOwner)
            }
        }

        for ((request, memberAbsentOnLoadedOwner) in fallbackCandidates) {
            val outcome = if (!allowDexKitFallback(loader, request, memberAbsentOnLoadedOwner)) {
                LookupOutcome.MissPermanent
            } else {
                dexKitMethod(loader, request, useDiskCache = true, gen = gen)
            }
            if (outcome.cacheable) {
                commitForGeneration(gen) {
                    methodCache.write(loader, request, outcome.symbol?.method)
                }
            }
            recordMethodLog(featureId, request, outcome.symbol)
            outcome.symbol?.method?.let { return it }
        }
        return null
    }

    fun resolveMethod(
        loader: ClassLoader,
        featureId: String,
        request: SymbolRequest
    ): Method? {
        val gen = generation.get()
        methodCache.read(loader, request)?.let { return it.value }
        val outcome: LookupOutcome = when {
            frameworkOwned(request.ownerClassName) || policy == SymbolPolicy.BUNDLED ->
                bundledMethod(loader, request).toLookupOutcome()
            policy == SymbolPolicy.DEXKIT_ONLY -> dexKitMethod(loader, request, useDiskCache = false, gen = gen)
            else -> {
                val bundled = bundledMethod(loader, request)
                if (bundled.symbol != null) {
                    LookupOutcome.Resolved(bundled.symbol)
                } else if (!allowDexKitFallback(loader, request, bundled.memberAbsentOnLoadedOwner)) {
                    LookupOutcome.MissPermanent
                } else {
                    dexKitMethod(loader, request, useDiskCache = true, gen = gen)
                }
            }
        }
        if (outcome.cacheable) {
            commitForGeneration(gen) {
                methodCache.write(loader, request, outcome.symbol?.method)
            }
        }
        recordMethodLog(featureId, request, outcome.symbol)
        return outcome.symbol?.method
    }

    fun resolveField(
        loader: ClassLoader,
        featureId: String,
        request: SymbolRequest
    ): Field? {
        val gen = generation.get()
        fieldCache.read(loader, request)?.let { return it.value }
        val outcome: LookupOutcome = when {
            frameworkOwned(request.ownerClassName) || policy == SymbolPolicy.BUNDLED ->
                bundledField(loader, request).toLookupOutcome()
            policy == SymbolPolicy.DEXKIT_ONLY -> dexKitField(loader, request, useDiskCache = false, gen = gen)
            else -> {
                val bundled = bundledField(loader, request)
                if (bundled.symbol != null) {
                    LookupOutcome.Resolved(bundled.symbol)
                } else if (!allowDexKitFallback(loader, request, bundled.memberAbsentOnLoadedOwner)) {
                    LookupOutcome.MissPermanent
                } else {
                    dexKitField(loader, request, useDiskCache = true, gen = gen)
                }
            }
        }
        if (outcome.cacheable) {
            commitForGeneration(gen) {
                fieldCache.write(loader, request, outcome.symbol?.field)
            }
        }
        SymbolSourceLog.record(
            featureId,
            "field:${request.ownerClassName ?: "*"}#${request.memberName}",
            outcome.symbol != null,
            outcome.symbol?.source
        )
        return outcome.symbol?.field
    }

    private data class BundledResult(
        val symbol: ResolvedSymbol?,
        /**
         * True when the declaring class and all requested parameter/field types loaded cleanly via
         * reflection and the exact member was absent from that class.
         */
        val memberAbsentOnLoadedOwner: Boolean = false
    ) {
        fun toLookupOutcome(): LookupOutcome =
            if (symbol != null) LookupOutcome.Resolved(symbol) else LookupOutcome.MissPermanent
    }

    private data class ClassOutcome(
        val clazz: Class<*>?,
        val source: SymbolSource?,
        val cacheable: Boolean
    )

    /**
     * Bundled lookups are permanent for the exact name/type pair. DexKit misses split: a miss
     * with a live bridge is permanent; a miss while native loading waits for context retries on
     * the next observation. Recoverable query failures disable only the requested symbol.
     */
    private sealed class LookupOutcome(val symbol: ResolvedSymbol?, val cacheable: Boolean) {
        class Resolved(value: ResolvedSymbol) : LookupOutcome(value, true)
        object MissPermanent : LookupOutcome(null, true)
        object MissRetryable : LookupOutcome(null, false)
    }

    fun stats(): SymbolStats = SymbolStats(
        policy = policy,
        dexKitBridgeMillis = SymbolSourceLog.bridgeTotal(),
        dexKitQueries = dexKitQueries.value,
        dexKitMillis = dexKitNanos.value / NANOS_PER_MS,
        bundledHits = bundledHits.value,
        bundledMisses = bundledMisses.value,
        bundledMillis = bundledNanos.value / NANOS_PER_MS
    )

    fun statsLine(): String = stats().let {
        "policy=${it.policy.name} dexQ=${it.dexKitQueries} dexMs=${it.dexKitMillis} " +
            "bHit=${it.bundledHits} bMiss=${it.bundledMisses} bMs=${it.bundledMillis} " +
            "bridgeMs=${it.dexKitBridgeMillis}"
    }

    private fun recordMethodLog(featureId: String, request: SymbolRequest, symbol: ResolvedSymbol?) {
        SymbolSourceLog.record(
            featureId,
            "method:${methodKey(request)}",
            symbol != null,
            symbol?.source
        )
    }

    private fun methodKey(request: SymbolRequest): String =
        "${request.ownerClassName ?: "*"}#${request.memberName}" +
            "(${request.parameterTypeNames.joinToString(",")})"

    private fun fieldKey(request: SymbolRequest): String =
        "${request.ownerClassName ?: "*"}#${request.memberName}:${request.expectedFieldType.orEmpty()}"

    /**
     * Decides whether a missed bundled reflection lookup should open DexKit under
     * [SymbolPolicy.DEXKIT_FALLBACK].
     */
    private fun allowDexKitFallback(
        loader: ClassLoader,
        request: SymbolRequest,
        memberAbsentOnLoadedOwner: Boolean
    ): Boolean {
        val classpath = DexKitRuntime.classpathInfo(loader)
        if (classpath.isFrameworkOnlyLoader) return false
        if (classpath.eligiblePaths.isEmpty()) {
            // Non-BaseDexClassLoader (e.g. JVM unit tests): preserve existing fallback semantics.
            return true
        }
        // When the owner class and all parameter/field types already loaded from a real APK
        // loader, an exact-name reflection miss cannot be recovered by exact-name DexKit.
        if (memberAbsentOnLoadedOwner) return false

        if (request.ownerClassName == null) return true
        val filters = registeredFilters()
        val ownerFilter = filters.firstOrNull { it.ownsSymbol(request) } ?: return true
        if (filters.any { other -> other !== ownerFilter && other.matchesSystemUiHost(loader) }) {
            return false
        }
        return ownerFilter.allowDexKitFallback(loader, classpath, request)
    }

    private fun moduleApkPathProvider(): (() -> String?)? {
        val activeModule = module ?: return null
        return { activeModule.getModuleApplicationInfo().sourceDir }
    }

    private fun readPolicy(): SymbolPolicy {
        val value = try {
            (Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("get", String::class.java)
                .invoke(null, POLICY_PROPERTY) as? String).orEmpty().trim()
        } catch (_: ReflectiveOperationException) {
            ""
        }
        return when (value) {
            DEXKIT_ONLY_VALUE -> SymbolPolicy.DEXKIT_ONLY
            DEXKIT_FALLBACK_VALUE -> SymbolPolicy.DEXKIT_FALLBACK
            BUNDLED_VALUE -> SymbolPolicy.BUNDLED
            "" -> SymbolPolicy.DEXKIT_FALLBACK
            else -> SymbolPolicy.BUNDLED.also {
                HookLogger.w(TAG, "unrecognized policy '$value'; bundled")
            }
        }
    }

    private fun bundledClass(loader: ClassLoader, request: SymbolRequest): Class<*>? {
        val name = request.ownerClassName ?: return null
        val started = System.nanoTime()
        try {
            val result = loader.loadClass(name)
            if (result == null) bundledMisses.increment() else bundledHits.increment()
            return result
        } catch (_: ClassNotFoundException) {
            bundledMisses.increment()
            return null
        } catch (error: LinkageError) {
            logWarn("bundled class linkage failed name=$name", error)
            bundledMisses.increment()
            return null
        } catch (error: Exception) {
            logWarn("bundled class lookup failed name=$name", error)
            bundledMisses.increment()
            return null
        } finally {
            bundledNanos.add(System.nanoTime() - started)
        }
    }

    private fun bundledMethod(loader: ClassLoader, request: SymbolRequest): BundledResult {
        val owner = request.ownerClassName ?: return BundledResult(null)
        val started = System.nanoTime()
        var ownerAndParamsLoaded = false
        try {
            val ownerType = loader.loadClass(owner)
            // One wrong ROM type must cost one capability, not the whole bootstrap: a parameter
            // class that fails to load marks the exact request failed rather than throwing.
            val parameterTypes = request.parameterTypeNames.map { typeName ->
                primitiveClass(typeName) ?: loader.loadClass(typeName)
            }.toTypedArray()
            ownerAndParamsLoaded = true
            val method = ownerType.getDeclaredMethod(request.memberName, *parameterTypes)
            bundledHits.increment()
            return BundledResult(
                ResolvedSymbol(
                    source = SymbolSource.BUNDLED,
                    method = method.accessible(),
                    resolveNanos = System.nanoTime() - started
                )
            )
        } catch (_: NoSuchMethodException) {
            bundledMisses.increment()
            return BundledResult(null, memberAbsentOnLoadedOwner = ownerAndParamsLoaded)
        } catch (_: ReflectiveOperationException) {
            bundledMisses.increment()
            return BundledResult(null)
        } catch (error: LinkageError) {
            bundledMisses.increment()
            logWarn("bundled method linkage failed member=${request.memberName}", error)
            return BundledResult(null)
        } catch (error: Exception) {
            bundledMisses.increment()
            logWarn("bundled method lookup failed member=${request.memberName}", error)
            return BundledResult(null)
        } finally {
            bundledNanos.add(System.nanoTime() - started)
        }
    }

    private fun bundledField(loader: ClassLoader, request: SymbolRequest): BundledResult {
        val started = System.nanoTime()
        try {
            var cursor: Class<*>? = loader.loadClass(request.ownerClassName.orEmpty())
            val expected = request.expectedFieldType?.let {
                primitiveClass(it) ?: loader.loadClass(it)
            }
            while (cursor != null) {
                val field = try {
                    cursor.getDeclaredField(request.memberName)
                } catch (_: NoSuchFieldException) {
                    null
                }
                if (field != null) {
                    // A declared expected type that cannot load rejects the probe rather than
                    // relaxing the contract: the hook contract needs the type known.
                    val typeMatches = when {
                        expected == null && request.expectedFieldType != null -> false
                        expected == null -> true
                        else -> expected.isAssignableFrom(field.type)
                    }
                    if (typeMatches) {
                        bundledHits.increment()
                        return BundledResult(
                            ResolvedSymbol(
                                source = SymbolSource.BUNDLED,
                                field = field.accessible(),
                                resolveNanos = System.nanoTime() - started
                            )
                        )
                    }
                }
                cursor = cursor.superclass
            }
            bundledMisses.increment()
            return BundledResult(null, memberAbsentOnLoadedOwner = true)
        } catch (_: ReflectiveOperationException) {
            bundledMisses.increment()
            return BundledResult(null)
        } catch (error: LinkageError) {
            bundledMisses.increment()
            logWarn("bundled field linkage failed member=${request.memberName}", error)
            return BundledResult(null)
        } catch (error: Exception) {
            bundledMisses.increment()
            logWarn("bundled field lookup failed member=${request.memberName}", error)
            return BundledResult(null)
        } finally {
            bundledNanos.add(System.nanoTime() - started)
        }
    }

    private fun dexKitMethod(
        loader: ClassLoader,
        request: SymbolRequest,
        useDiskCache: Boolean,
        gen: Int
    ): LookupOutcome {
        val requestKey = methodKey(request)
        val classpathStamp = if (useDiskCache) {
            val classpath = DexKitRuntime.classpathInfo(loader)
            classpathStampOf(DexKitRuntime.apkStamps(classpath.eligiblePaths))
        } else {
            ""
        }
        if (classpathStamp.isNotEmpty()) {
            when (val cached = diskCache.read(classpathStamp, DiskSymbolKind.METHOD, requestKey)) {
                is DiskCacheEntry.Hit -> {
                    val rehydrated = rehydrateMethod(loader, cached.payload)
                    if (rehydrated != null) {
                        return LookupOutcome.Resolved(
                            ResolvedSymbol(source = SymbolSource.DEXKIT, method = rehydrated)
                        )
                    }
                    commitForGeneration(gen) {
                        diskCache.remove(classpathStamp, DiskSymbolKind.METHOD, requestKey)
                    }
                }
                DiskCacheEntry.Miss -> return LookupOutcome.MissPermanent
                null -> Unit
            }
        }

        val started = System.nanoTime()
        dexKitQueries.increment()
        try {
            var scanCompleteCoverage = false
            val outcome = DexKitRuntime.withBridges(moduleApkPathProvider(), loader, hostContext) { acquired ->
                scanCompleteCoverage = acquired.completeCoverage
                val bridgeList = acquired.bridges
                if (bridgeList.isEmpty()) {
                    return@withBridges if (acquired.permanentWhenEmpty) {
                        LookupOutcome.MissPermanent
                    } else {
                        LookupOutcome.MissRetryable
                    }
                }
                val matcher = MethodMatcher.create().apply {
                    name(request.memberName)
                    request.ownerClassName?.let { declaredClass(it) }
                    if (request.parameterTypeNames.isEmpty()) {
                        // Zero-argument requests must pin zero parameters explicitly; a name-only
                        // match would hook whichever overload DexKit happens to find first.
                        paramTypes()
                    } else {
                        paramTypes(request.parameterTypeNames)
                    }
                }
                val query = FindMethod.create().matcher(matcher).apply {
                    if (request.dexKitSearchPackages.isNotEmpty()) {
                        searchPackages(*request.dexKitSearchPackages.toTypedArray())
                    }
                }
                var resolved: Method? = null
                for (bridge in bridgeList) {
                    val results = bridge.findMethods(query, loader)
                    if (results.isEmpty()) continue
                    if (results.size != 1) {
                        logWarn(
                            "dexkit method ambiguity member=${request.memberName} " +
                                "owner=${request.ownerClassName} matches=${results.size} in one bridge"
                        )
                        return@withBridges if (acquired.completeCoverage) {
                            LookupOutcome.MissPermanent
                        } else {
                            LookupOutcome.MissRetryable
                        }
                    }
                    val candidate = results.first().invoke()
                    if (resolved != null && resolved != candidate) {
                        logWarn(
                            "dexkit method ambiguity member=${request.memberName} " +
                                "owner=${request.ownerClassName} across bridges"
                        )
                        return@withBridges if (acquired.completeCoverage) {
                            LookupOutcome.MissPermanent
                        } else {
                            LookupOutcome.MissRetryable
                        }
                    }
                    resolved = candidate
                }
                if (resolved == null) {
                    logWarn(
                        "dexkit method miss member=${request.memberName} " +
                            "owner=${request.ownerClassName}"
                    )
                    return@withBridges if (acquired.completeCoverage) {
                        LookupOutcome.MissPermanent
                    } else {
                        LookupOutcome.MissRetryable
                    }
                }
                LookupOutcome.Resolved(
                    ResolvedSymbol(
                        source = SymbolSource.DEXKIT,
                        method = resolved.accessible(),
                        resolveNanos = System.nanoTime() - started
                    )
                )
            }
            if (classpathStamp.isNotEmpty() && outcome.cacheable) {
                val hitMethod = outcome.symbol?.method
                if (hitMethod != null) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.METHOD, requestKey, DiskCacheEntry.Hit(encodeMethod(hitMethod)))
                    }
                } else if (scanCompleteCoverage) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.METHOD, requestKey, DiskCacheEntry.Miss)
                    }
                }
            }
            return outcome
        } catch (error: LinkageError) {
            logWarn("dexkit method linkage failed member=${request.memberName}", error)
            return LookupOutcome.MissRetryable
        } catch (error: Exception) {
            logWarn("dexkit method lookup failed member=${request.memberName}", error)
            return LookupOutcome.MissRetryable
        } finally {
            dexKitNanos.add(System.nanoTime() - started)
        }
    }

    private fun dexKitField(
        loader: ClassLoader,
        request: SymbolRequest,
        useDiskCache: Boolean,
        gen: Int
    ): LookupOutcome {
        val requestKey = fieldKey(request)
        val classpathStamp = if (useDiskCache) {
            val classpath = DexKitRuntime.classpathInfo(loader)
            classpathStampOf(DexKitRuntime.apkStamps(classpath.eligiblePaths))
        } else {
            ""
        }
        if (classpathStamp.isNotEmpty()) {
            when (val cached = diskCache.read(classpathStamp, DiskSymbolKind.FIELD, requestKey)) {
                is DiskCacheEntry.Hit -> {
                    val rehydrated = rehydrateField(loader, cached.payload, request.expectedFieldType)
                    if (rehydrated != null) {
                        return LookupOutcome.Resolved(
                            ResolvedSymbol(source = SymbolSource.DEXKIT, field = rehydrated)
                        )
                    }
                    commitForGeneration(gen) {
                        diskCache.remove(classpathStamp, DiskSymbolKind.FIELD, requestKey)
                    }
                }
                DiskCacheEntry.Miss -> return LookupOutcome.MissPermanent
                null -> Unit
            }
        }

        val started = System.nanoTime()
        dexKitQueries.increment()
        try {
            var scanCompleteCoverage = false
            val outcome = DexKitRuntime.withBridges(moduleApkPathProvider(), loader, hostContext) { acquired ->
                scanCompleteCoverage = acquired.completeCoverage
                val bridgeList = acquired.bridges
                if (bridgeList.isEmpty()) {
                    return@withBridges if (acquired.permanentWhenEmpty) {
                        LookupOutcome.MissPermanent
                    } else {
                        LookupOutcome.MissRetryable
                    }
                }
                val matcher = FieldMatcher.create().apply {
                    name(request.memberName)
                    request.ownerClassName?.let { declaredClass(it) }
                    request.expectedFieldType?.let { type(it) }
                }
                val query = FindField.create().matcher(matcher).apply {
                    if (request.dexKitSearchPackages.isNotEmpty()) {
                        searchPackages(*request.dexKitSearchPackages.toTypedArray())
                    }
                }
                var resolved: Field? = null
                for (bridge in bridgeList) {
                    val results = bridge.findFields(query, loader)
                    if (results.isEmpty()) continue
                    if (results.size != 1) {
                        logWarn(
                            "dexkit field ambiguity member=${request.memberName} " +
                                "owner=${request.ownerClassName} matches=${results.size} in one bridge"
                        )
                        return@withBridges if (acquired.completeCoverage) {
                            LookupOutcome.MissPermanent
                        } else {
                            LookupOutcome.MissRetryable
                        }
                    }
                    val candidate = results.first().invoke()
                    if (resolved != null && resolved != candidate) {
                        logWarn(
                            "dexkit field ambiguity member=${request.memberName} " +
                                "owner=${request.ownerClassName} across bridges"
                        )
                        return@withBridges if (acquired.completeCoverage) {
                            LookupOutcome.MissPermanent
                        } else {
                            LookupOutcome.MissRetryable
                        }
                    }
                    resolved = candidate
                }
                if (resolved == null) {
                    logWarn(
                        "dexkit field miss member=${request.memberName} " +
                            "owner=${request.ownerClassName}"
                    )
                    return@withBridges if (acquired.completeCoverage) {
                        LookupOutcome.MissPermanent
                    } else {
                        LookupOutcome.MissRetryable
                    }
                }
                LookupOutcome.Resolved(
                    ResolvedSymbol(
                        source = SymbolSource.DEXKIT,
                        field = resolved.accessible(),
                        resolveNanos = System.nanoTime() - started
                    )
                )
            }
            if (classpathStamp.isNotEmpty() && outcome.cacheable) {
                val hitField = outcome.symbol?.field
                if (hitField != null) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.FIELD, requestKey, DiskCacheEntry.Hit("${hitField.declaringClass.name}#${hitField.name}"))
                    }
                } else if (scanCompleteCoverage) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.FIELD, requestKey, DiskCacheEntry.Miss)
                    }
                }
            }
            return outcome
        } catch (error: LinkageError) {
            logWarn("dexkit field linkage failed member=${request.memberName}", error)
            return LookupOutcome.MissRetryable
        } catch (error: Exception) {
            logWarn("dexkit field lookup failed member=${request.memberName}", error)
            return LookupOutcome.MissRetryable
        } finally {
            dexKitNanos.add(System.nanoTime() - started)
        }
    }

    private fun dexKitClass(
        loader: ClassLoader,
        request: SymbolRequest,
        useDiskCache: Boolean,
        gen: Int
    ): ClassOutcome {
        val className = request.ownerClassName ?: return ClassOutcome(null, SymbolSource.DEXKIT, true)
        val classpathStamp = if (useDiskCache) {
            val classpath = DexKitRuntime.classpathInfo(loader)
            classpathStampOf(DexKitRuntime.apkStamps(classpath.eligiblePaths))
        } else {
            ""
        }
        if (classpathStamp.isNotEmpty()) {
            when (val cached = diskCache.read(classpathStamp, DiskSymbolKind.CLASS, className)) {
                is DiskCacheEntry.Hit -> {
                    val rehydrated = runCatching { loader.loadClass(cached.payload) }.getOrNull()
                    if (rehydrated != null) {
                        return ClassOutcome(rehydrated, SymbolSource.DEXKIT, cacheable = true)
                    }
                    commitForGeneration(gen) {
                        diskCache.remove(classpathStamp, DiskSymbolKind.CLASS, className)
                    }
                }
                DiskCacheEntry.Miss -> return ClassOutcome(null, SymbolSource.DEXKIT, cacheable = true)
                null -> Unit
            }
        }

        val started = System.nanoTime()
        dexKitQueries.increment()
        try {
            var scanCompleteCoverage = false
            val outcome = DexKitRuntime.withBridges(moduleApkPathProvider(), loader, hostContext) { acquired ->
                scanCompleteCoverage = acquired.completeCoverage
                val bridgeList = acquired.bridges
                if (bridgeList.isEmpty()) {
                    return@withBridges ClassOutcome(
                        clazz = null,
                        source = SymbolSource.DEXKIT,
                        cacheable = acquired.permanentWhenEmpty
                    )
                }
                for (bridge in bridgeList) {
                    val found = bridge.findClasses(
                        FindClass.create().matcher(ClassMatcher.create().className(className)),
                        loader
                    )
                    if (found.isEmpty()) continue
                    if (found.size != 1) {
                        logWarn("dexkit class ambiguity owner=$className matches=${found.size}")
                        return@withBridges ClassOutcome(
                            null,
                            SymbolSource.DEXKIT,
                            cacheable = acquired.completeCoverage
                        )
                    }
                    return@withBridges ClassOutcome(
                        clazz = found.first().invoke(),
                        source = SymbolSource.DEXKIT,
                        cacheable = true
                    )
                }
                ClassOutcome(null, SymbolSource.DEXKIT, cacheable = acquired.completeCoverage)
            }
            if (classpathStamp.isNotEmpty() && outcome.cacheable) {
                val hitClass = outcome.clazz
                if (hitClass != null) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.CLASS, className, DiskCacheEntry.Hit(hitClass.name))
                    }
                } else if (scanCompleteCoverage) {
                    commitForGeneration(gen) {
                        diskCache.write(classpathStamp, DiskSymbolKind.CLASS, className, DiskCacheEntry.Miss)
                    }
                }
            }
            return outcome
        } catch (error: LinkageError) {
            logWarn("dexkit class linkage failed owner=$className", error)
            return ClassOutcome(null, SymbolSource.DEXKIT, cacheable = false)
        } catch (error: Exception) {
            logWarn("dexkit class lookup failed owner=$className", error)
            return ClassOutcome(null, SymbolSource.DEXKIT, cacheable = false)
        } finally {
            dexKitNanos.add(System.nanoTime() - started)
        }
    }

    /**
     * Read-only bounded class name scan for diagnostics (for example HyperOS 4 AOD host discovery
     * when `com.miui.aod.AODView` is absent). Never loads matched classes. [declaredMethods]
     * narrows the scan to classes declaring every named method, so [limit] cannot cut off the class
     * a caller is looking for behind unrelated names.
     */
    fun classNamesContaining(
        loader: ClassLoader,
        needle: String,
        limit: Int = 40,
        declaredMethods: List<String> = emptyList()
    ): List<String> {
        if (needle.isBlank() || limit <= 0) return emptyList()
        val matcher = ClassMatcher.create().className(needle, StringMatchType.Contains, true)
        declaredMethods.forEach { matcher.addMethod(MethodMatcher.create().name(it)) }
        val query = FindClass.create().matcher(matcher)
        return runCatching {
            DexKitRuntime.withBridges(moduleApkPathProvider(), loader, hostContext) { acquired ->
                val names = LinkedHashSet<String>()
                for (bridge in acquired.bridges) {
                    val found = runCatching { bridge.findClassNames(query) }.getOrDefault(emptyList())
                    for (name in found) {
                        names.add(name)
                        if (names.size >= limit) return@withBridges names.toList()
                    }
                }
                names.toList()
            }
        }.getOrDefault(emptyList())
    }

    private fun logWarn(message: String, error: Throwable? = null) {
        runCatching { HookLogger.w(TAG, message, error) }
    }

    private fun encodeMethod(method: Method): String {
        val params = method.parameterTypes.joinToString(",") { it.name }
        return "${method.declaringClass.name}#${method.name}($params)"
    }

    private fun rehydrateMethod(loader: ClassLoader, payload: String): Method? {
        val hash = payload.indexOf('#')
        val open = payload.indexOf('(', startIndex = (hash + 1).coerceAtLeast(0))
        if (hash <= 0 || open <= hash + 1 || !payload.endsWith(")")) return null
        val owner = payload.substring(0, hash)
        val name = payload.substring(hash + 1, open)
        val paramsRaw = payload.substring(open + 1, payload.length - 1)
        val paramNames = if (paramsRaw.isEmpty()) emptyList() else paramsRaw.split(',')
        return try {
            val ownerClass = Class.forName(owner, false, loader)
            val paramClasses = paramNames.map { typeName ->
                primitiveClass(typeName) ?: Class.forName(typeName, false, loader)
            }.toTypedArray()
            ownerClass.getDeclaredMethod(name, *paramClasses).accessible()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private fun rehydrateField(
        loader: ClassLoader,
        payload: String,
        expectedFieldType: String?
    ): Field? {
        val hash = payload.indexOf('#')
        if (hash <= 0 || hash >= payload.lastIndex) return null
        val owner = payload.substring(0, hash)
        val name = payload.substring(hash + 1)
        return try {
            val ownerClass = Class.forName(owner, false, loader)
            val field = ownerClass.getDeclaredField(name)
            if (expectedFieldType != null) {
                val expected = primitiveClass(expectedFieldType) ?: Class.forName(expectedFieldType, false, loader)
                if (!expected.isAssignableFrom(field.type)) return null
            }
            field.accessible()
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private fun primitiveClass(name: String): Class<*>? = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType
        "int" -> Int::class.javaPrimitiveType
        "float" -> Float::class.javaPrimitiveType
        "long" -> Long::class.javaPrimitiveType
        "double" -> Double::class.javaPrimitiveType
        "short" -> Short::class.javaPrimitiveType
        "byte" -> Byte::class.javaPrimitiveType
        "char" -> Char::class.javaPrimitiveType
        else -> null
    }

    /**
     * Framework dexes never participate in a host apk bridge, so boot-classpath owners stay
     * reflection-only under every policy; they are stable across ROM updates, so DexKit adds
     * nothing there and probing them through a host-apk bridge would only produce misses.
     */
    private fun frameworkOwned(ownerClassName: String?): Boolean {
        val owner = ownerClassName ?: return false
        return owner.startsWith("android.") ||
            owner.startsWith("java.") ||
            owner.startsWith("javax.") ||
            owner.startsWith("dalvik.")
    }

    internal fun setPolicyForUnitTest(value: SymbolPolicy) {
        policy = value
    }

    internal fun configureDiskCacheForUnitTest(
        directory: File?,
        moduleVersionCode: Int = BuildConfig.VERSION_CODE
    ) {
        val cache = SymbolDiskCache(moduleVersionCode = moduleVersionCode)
        if (directory != null) {
            cache.attachDirectory(directory)
        }
        diskCache = cache
    }

    internal fun attachDiskCacheDirectoryForUnitTest(directory: File) {
        diskCache.attachDirectory(directory)
    }

    internal fun clearFallbackFiltersForUnitTest() {
        synchronized(fallbackFiltersLock) {
            fallbackFilters.clear()
        }
    }

    internal fun resetForUnitTest() {
        synchronized(cacheMutationLock) {
            generation.incrementAndGet()
            policy = SymbolPolicy.DEXKIT_FALLBACK
            module = null
            hostContext = null
            dexKitQueries.reset()
            dexKitNanos.reset()
            bundledHits.reset()
            bundledMisses.reset()
            bundledNanos.reset()
            SymbolSourceLog.reset()
            methodCache.clear()
            fieldCache.clear()
            classCache.clear()
            interfaceMethodCache.clear()
            diskCache = SymbolDiskCache()
        }
        registeredFilters().forEach { it.reset() }
        DexKitRuntime.resetTestOverridesForUnitTest()
    }

    /** Epoch-agnostic long accumulator; reads in whatever scale the caller stored. */
    private class AtomicCounter {
        private val cell = java.util.concurrent.atomic.AtomicLong(0)
        val value: Long
            get() = cell.get()
        fun reset() = cell.set(0)
        fun increment() = cell.incrementAndGet()
        fun add(delta: Long) = cell.addAndGet(delta)
    }
}
