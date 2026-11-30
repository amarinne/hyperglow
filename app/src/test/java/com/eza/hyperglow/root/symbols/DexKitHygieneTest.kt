package com.eza.hyperglow.root.symbols

import com.eza.hyperglow.root.samsung.SamsungAodPluginCandidate
import com.eza.hyperglow.root.samsung.SamsungAodPluginFingerprint
import com.eza.hyperglow.root.samsung.SamsungAodPluginResolver
import com.eza.hyperglow.root.samsung.SamsungSymbolFilter
import com.eza.hyperglow.root.samsung.isSamsungAodPluginApkPath
import com.eza.hyperglow.root.samsung.isSamsungAodPluginLoader
import com.eza.hyperglow.root.samsung.isSamsungSystemUiHost
import com.eza.hyperglow.root.samsung.rehydrateSamsungAodPluginMethod
import com.eza.hyperglow.root.xiaomi.model.XiaomiSymbolFilter
import com.eza.hyperglow.root.xiaomi.model.isXiaomiAodApkPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindField
import org.luckypray.dexkit.query.FindMethod
import java.io.File
import java.lang.reflect.Field
import java.lang.reflect.Method

private interface FakePluginAodInterface
private class FakeViewGroup
private class FakeSysUiConfig

private class FakeSamsungPluginImpl : FakePluginAodInterface {
    fun w(root: FakeViewGroup, cfg: FakeSysUiConfig): Boolean = true
}

private class FakeMiuiDozeService {
    fun onCreate() = Unit
}

private class FakeSamsungDozeService {
    fun startAlwaysOnDisplay(): Boolean = true
    fun stopAlwaysOnDisplay() = Unit
}

private class FakeClockMorphHelper {
    fun doAnimationToAod(toAod: Boolean, flag1: Boolean, flag2: Boolean) = Unit
}

private class FakeDexTarget {
    @JvmField var flag: Int = 7
    fun trigger(): Boolean = true
}

private class FakeSamsungPluginLoader(parent: ClassLoader) : ClassLoader(parent) {
    override fun loadClass(name: String): Class<*> = when (name) {
        SamsungAodPluginFingerprint.PLUGIN_INTERFACE -> FakePluginAodInterface::class.java
        SamsungAodPluginFingerprint.VIEW_GROUP -> FakeViewGroup::class.java
        SamsungAodPluginFingerprint.SYSTEM_UI_CONFIGURATION -> FakeSysUiConfig::class.java
        else -> super.loadClass(name)
    }
}

private class FakeXiaomiSystemUiLoader(parent: ClassLoader) : ClassLoader(parent) {
    override fun loadClass(name: String): Class<*> = when (name) {
        SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE -> FakeMiuiDozeService::class.java
        SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER,
        SamsungAodPluginFingerprint.PLUGIN_INTERFACE -> throw ClassNotFoundException(name)
        else -> super.loadClass(name)
    }
}

private class FakeSamsungSystemUiLoader(
    parent: ClassLoader,
    private val includeOverlayContainer: Boolean = true,
    private val includeStartMethod: Boolean = true
) : ClassLoader(parent) {
    override fun loadClass(name: String): Class<*> = when (name) {
        SamsungAodPluginFingerprint.SAMSUNG_DOZE_SERVICE ->
            if (includeStartMethod) FakeSamsungDozeService::class.java else FakeMiuiDozeService::class.java
        SamsungAodPluginFingerprint.SAMSUNG_AOD_OVERLAY_CONTAINER ->
            if (includeOverlayContainer) FakeViewGroup::class.java else throw ClassNotFoundException(name)
        SamsungAodPluginFingerprint.PLUGIN_INTERFACE -> FakePluginAodInterface::class.java
        else -> super.loadClass(name)
    }
}

private class IsolatedMissingClassLoader(parent: ClassLoader) : ClassLoader(parent) {
    override fun loadClass(name: String): Class<*> {
        if (name.startsWith("com.example.missing.")) throw ClassNotFoundException(name)
        return super.loadClass(name)
    }
}

private open class TrackingDexBridge(
    val path: String,
    override val dexNum: Int = 1,
    private val classLookup: (ClassLoader) -> List<() -> Class<*>> = { emptyList() },
    private val methodLookup: (ClassLoader) -> List<() -> Method> = { emptyList() },
    private val fieldLookup: (ClassLoader) -> List<() -> Field> = { emptyList() },
    private val samsungEntries: (ClassLoader) -> List<Pair<SamsungAodPluginCandidate, () -> Method>> =
        { emptyList() }
) : DexBridgeHandle {
    var closed = false
        private set
    var closeCount = 0
        private set

    override fun findClasses(query: FindClass, loader: ClassLoader): List<() -> Class<*>> {
        check(!closed) { "Bridge already closed for $path" }
        return classLookup(loader)
    }

    override fun findMethods(query: FindMethod, loader: ClassLoader): List<() -> Method> {
        check(!closed) { "Bridge already closed for $path" }
        return methodLookup(loader)
    }

    override fun findFields(query: FindField, loader: ClassLoader): List<() -> Field> {
        check(!closed) { "Bridge already closed for $path" }
        return fieldLookup(loader)
    }

    override fun findInterfaceMethods(
        descriptor: InterfaceMethodDescriptor,
        loader: ClassLoader
    ): List<Pair<InterfaceMethodCandidate, () -> Method>> {
        check(!closed) { "Bridge already closed for $path" }
        return samsungEntries(loader)
    }

    override fun close() {
        closed = true
        closeCount += 1
    }
}

class DexKitHygieneTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val baseLoader = javaClass.classLoader!!

    @Before
    fun setUp() {
        SymbolResolver.resetForUnitTest()
        SymbolResolver.clearFallbackFiltersForUnitTest()
        SymbolResolver.registerFallbackFilter(XiaomiSymbolFilter)
        SymbolResolver.registerFallbackFilter(SamsungSymbolFilter)
    }

    @After
    fun tearDown() {
        SymbolResolver.resetForUnitTest()
        SymbolResolver.clearFallbackFiltersForUnitTest()
    }

    @Test
    fun bridgeScopeReusesOneBridgePerApkAndClosesOnExit() {
        val opened = mutableListOf<TrackingDexBridge>()
        val loader = IsolatedMissingClassLoader(baseLoader)
        val apkPath = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkPath) },
            bridgeOpener = { path -> TrackingDexBridge(path).also(opened::add) },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 1000L, 4096L) }
        )

        SymbolResolver.withBridgeScope {
            assertNull(SymbolResolver.resolveClass(loader, "test", "com.miui.aod.MissingOne"))
            assertNull(SymbolResolver.resolveClass(loader, "test", "com.miui.aod.MissingTwo"))
            assertEquals(1, opened.size)
            assertEquals(1, DexKitRuntime.openBridgeCount())
            assertFalse(opened.single().closed)
        }

        assertEquals(0, DexKitRuntime.openBridgeCount())
        assertTrue(opened.single().closed)
        assertEquals(1, opened.single().closeCount)
    }

    @Test
    fun bridgeScopeClosesOnExceptionAndUnscopedQueryClosesImmediately() {
        val opened = mutableListOf<TrackingDexBridge>()
        val loader = IsolatedMissingClassLoader(baseLoader)
        val apkPath = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkPath) },
            bridgeOpener = { path -> TrackingDexBridge(path).also(opened::add) },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 1000L, 4096L) }
        )

        var threw = false
        try {
            SymbolResolver.withBridgeScope {
                SymbolResolver.resolveClass(loader, "test", "com.miui.aod.BeforeError")
                assertEquals(1, DexKitRuntime.openBridgeCount())
                throw IllegalStateException("simulated hook failure")
            }
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
        assertEquals(0, DexKitRuntime.openBridgeCount())
        assertTrue(opened.single().closed)

        // Standalone unscoped lookup must not retain its bridge either.
        SymbolResolver.resolveClass(loader, "test", "com.miui.aod.Standalone")
        assertEquals(2, opened.size)
        assertEquals(0, DexKitRuntime.openBridgeCount())
        assertTrue(opened[1].closed)
    }

    @Test
    fun frameworkJarsNeverOpenDexKitBridges() {
        val openedPaths = mutableListOf<String>()
        val frameworkPaths = listOf(
            "/system_ext/framework/miuix.jar",
            "/system/framework/MiuiBooster.jar",
            "/system/framework/QXPerformance.jar",
            "/apex/com.android.art/javalib/core-oj.jar"
        )
        for (jarPath in frameworkPaths) {
            assertFalse("Expected $jarPath to be excluded", isDexKitEligiblePath(jarPath))
            val loader = IsolatedMissingClassLoader(baseLoader)
            DexKitRuntime.setTestOverridesForUnitTest(
                classpathEnumerator = { listOf(jarPath) },
                bridgeOpener = { path ->
                    openedPaths.add(path)
                    TrackingDexBridge(path)
                },
                nativeReady = true
            )
            assertTrue(DexKitRuntime.isFrameworkOnlyLoader(loader))
            assertNull(SymbolResolver.resolveClass(loader, "aod", "com.miui.aod.AODView"))
            assertNull(
                SymbolResolver.resolveMethod(
                    loader,
                    "aod",
                    SymbolRequest.method("com.miui.aod.doze.DozeService", "setDozeScreenState", "int")
                )
            )
            assertNull(SamsungAodPluginResolver.resolveEntry(loader, "samsung"))
        }

        assertTrue("No framework JAR may open a bridge: $openedPaths", openedPaths.isEmpty())
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun xiaomiDefaultLoaderNeverOpensDexKitForAodOrSamsungProbes() {
        val openedPaths = mutableListOf<String>()
        val xiaomiLoader = FakeXiaomiSystemUiLoader(baseLoader)
        val miuiSystemUiApk = "/system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk"
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(miuiSystemUiApk) },
            bridgeOpener = { path ->
                openedPaths.add(path)
                TrackingDexBridge(path)
            },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 2000L, 9000L) }
        )

        assertFalse(isSamsungSystemUiHost(xiaomiLoader))
        assertNull(SymbolResolver.resolveClass(xiaomiLoader, "aod-surface", "com.miui.aod.AODView"))
        assertNull(
            SymbolResolver.resolveClass(
                xiaomiLoader,
                "aod-lifetime",
                "com.miui.aod.doze.MiuiShowStyleController"
            )
        )
        assertNull(
            SymbolResolver.resolveMethod(
                xiaomiLoader,
                "aod-display",
                SymbolRequest.method("com.miui.aod.doze.DozeService", "setDozeScreenState", "int")
            )
        )
        assertNull(
            SymbolResolver.resolveMethod(
                xiaomiLoader,
                "aod-surface-samsung",
                SymbolRequest.method("com.android.systemui.doze.DozeService", "startAlwaysOnDisplay")
            )
        )
        assertNull(
            SymbolResolver.resolveClass(
                xiaomiLoader,
                "capability-probe",
                "com.android.systemui.doze.AODOverlayContainer"
            )
        )
        assertNull(SamsungAodPluginResolver.resolveEntry(xiaomiLoader, "aod-plugin-entry-samsung"))
        // Optional missing method on an already-loaded SystemUI class also skips DexKit.
        assertNull(
            SymbolResolver.resolveMethod(
                xiaomiLoader,
                "lockscreen",
                SymbolRequest.method(FakeClockMorphHelper::class.java.name, "nonExistentOptional")
            )
        )

        assertTrue("Expected zero bridge opens on MiuiSystemUI.apk: $openedPaths", openedPaths.isEmpty())
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun samsungDefaultLoaderNeverOpensDexKitForXiaomiKeyguardProbes() {
        val openedPaths = mutableListOf<String>()
        val samsungLoader = FakeSamsungSystemUiLoader(baseLoader)
        val samsungSystemUiApk = "/system/system_ext/priv-app/SystemUI/SystemUI.apk"
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(samsungSystemUiApk) },
            bridgeOpener = { path ->
                openedPaths.add(path)
                TrackingDexBridge(path)
            },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 2000L, 9000L) }
        )

        assertTrue(isSamsungSystemUiHost(samsungLoader))
        assertNull(
            SymbolResolver.resolveMethod(
                samsungLoader,
                "capability-probe",
                SymbolRequest.method(
                    "com.android.keyguard.blueprint.KeyguardPanelViewSection",
                    "bindData",
                    "androidx.constraintlayout.widget.ConstraintLayout"
                )
            )
        )
        assertNull(
            SymbolResolver.resolveField(
                samsungLoader,
                "capability-probe",
                SymbolRequest.field(
                    "com.android.keyguard.panel.KeyguardPanelViewController",
                    "keyguardClockInjector"
                )
            )
        )
        assertNull(
            SymbolResolver.resolveMethod(
                samsungLoader,
                "capability-probe",
                SymbolRequest.method(
                    "com.android.keyguard.clock.animation.AnimationHelper",
                    "doAnimationToAod",
                    "boolean", "boolean", "boolean"
                )
            )
        )
        assertNull(
            SymbolResolver.resolveClass(
                samsungLoader,
                "capability-probe",
                "com.android.keyguard.injector.KeyguardSensorInjector"
            )
        )
        assertNull(
            SymbolResolver.resolveMethod(
                samsungLoader,
                "capability-probe",
                SymbolRequest.method(
                    "com.android.keyguard.editor.KeyguardEditorHelper",
                    "onTouchEvent",
                    "android.view.MotionEvent"
                )
            )
        )

        assertTrue("Expected zero bridge opens on Samsung SystemUI.apk: $openedPaths", openedPaths.isEmpty())
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun samsungHostDetectionDistinguishesSamsungFromXiaomiAndGatesNonAodPlugins() {
        val xiaomiLoader = FakeXiaomiSystemUiLoader(baseLoader)
        val samsungLoader = FakeSamsungSystemUiLoader(baseLoader)
        val samsungWithoutStartMethod = FakeSamsungSystemUiLoader(
            baseLoader,
            includeOverlayContainer = true,
            includeStartMethod = false
        )

        assertFalse(isSamsungSystemUiHost(xiaomiLoader))
        assertTrue(isSamsungSystemUiHost(samsungLoader))
        assertTrue(isSamsungSystemUiHost(samsungWithoutStartMethod))

        // Samsung SystemUI.apk and unrelated Samsung plugins must not scan for PluginAOD impl.
        val openedPaths = mutableListOf<String>()
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf("/system/priv-app/SystemUI/SystemUI.apk") },
            bridgeOpener = { path ->
                openedPaths.add(path)
                TrackingDexBridge(path)
            },
            nativeReady = true
        )
        assertNull(SamsungAodPluginResolver.resolveEntry(samsungLoader, "samsung"))
        assertTrue(openedPaths.isEmpty())
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)

        val dynamicLockLoader = FakeSamsungPluginLoader(baseLoader)
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf("/system/priv-app/DynamicLock/DynamicLock.apk") },
            bridgeOpener = { path ->
                openedPaths.add(path)
                TrackingDexBridge(path)
            },
            nativeReady = true
        )
        assertNull(SamsungAodPluginResolver.resolveEntry(dynamicLockLoader, "samsung"))
        assertTrue(openedPaths.isEmpty())
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun resolveMethodInOrderChecksBundledAcrossAllCandidatesBeforeDexKit() {
        val openedPaths = mutableListOf<String>()
        val apkPath = "/system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk"
        val owner = FakeClockMorphHelper::class.java.name
        val hyperOs4Candidate = SymbolRequest.method(
            owner,
            "doAnimationToAod",
            "boolean",
            "boolean",
            "boolean",
            "boolean",
            "com.android.keyguard.clock.animation.AnimationTracker"
        )
        val hyperOs3Candidate = SymbolRequest.method(
            owner,
            "doAnimationToAod",
            "boolean",
            "boolean",
            "boolean"
        )

        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkPath) },
            bridgeOpener = { path ->
                openedPaths.add(path)
                TrackingDexBridge(path)
            },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 3000L, 8192L) }
        )

        val method = SymbolResolver.resolveMethodInOrder(
            baseLoader,
            "clock-morph",
            listOf(hyperOs4Candidate, hyperOs3Candidate)
        )

        assertNotNull(method)
        assertEquals(3, method!!.parameterCount)
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
        assertTrue(openedPaths.isEmpty())
    }

    @Test
    fun resolveMethodInOrderRespectsDexKitOnlyPolicy() {
        val opened = mutableListOf<TrackingDexBridge>()
        val targetMethod = FakeClockMorphHelper::class.java.getDeclaredMethod(
            "doAnimationToAod",
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        )
        val owner = FakeClockMorphHelper::class.java.name
        val hyperOs4Candidate = SymbolRequest.method(
            owner,
            "doAnimationToAod",
            "boolean",
            "boolean",
            "boolean",
            "boolean",
            "com.android.keyguard.clock.animation.AnimationTracker"
        )
        val hyperOs3Candidate = SymbolRequest.method(
            owner,
            "doAnimationToAod",
            "boolean",
            "boolean",
            "boolean"
        )
        var methodCallCount = 0
        SymbolResolver.setPolicyForUnitTest(SymbolPolicy.DEXKIT_ONLY)
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf("/system_ext/priv-app/MiuiSystemUI/MiuiSystemUI.apk") },
            bridgeOpener = { path ->
                TrackingDexBridge(
                    path = path,
                    methodLookup = {
                        methodCallCount += 1
                        if (methodCallCount == 2) listOf { targetMethod } else emptyList()
                    }
                ).also(opened::add)
            },
            nativeReady = true
        )

        val method = SymbolResolver.withBridgeScope {
            SymbolResolver.resolveMethodInOrder(
                baseLoader,
                "clock-morph",
                listOf(hyperOs4Candidate, hyperOs3Candidate)
            )
        }

        assertEquals(targetMethod, method)
        assertEquals(2L, SymbolResolver.stats().dexKitQueries)
        assertEquals(1, opened.size)
        assertTrue(opened.single().closed)
        assertEquals(0, DexKitRuntime.openBridgeCount())
    }

    @Test
    fun samsungPluginDiskCacheEliminatesWarmRestartDexKitScanAndInvalidatesOnVersionOrStampChange() {
        val cacheDir = tempFolder.newFolder("code_cache")
        val pluginApk = "/system/priv-app/AODService_v80/AODService_v80.apk"
        val implMethod = FakeSamsungPluginImpl::class.java.getDeclaredMethod(
            "w",
            FakeViewGroup::class.java,
            FakeSysUiConfig::class.java
        )
        val candidate = SamsungAodPluginCandidate(
            ownerClassName = FakeSamsungPluginImpl::class.java.name,
            methodName = "w",
            interfaceNames = setOf(SamsungAodPluginFingerprint.PLUGIN_INTERFACE),
            parameterTypeNames = listOf(
                SamsungAodPluginFingerprint.VIEW_GROUP,
                SamsungAodPluginFingerprint.SYSTEM_UI_CONFIGURATION
            ),
            returnTypeName = SamsungAodPluginFingerprint.BOOLEAN
        )

        var currentStamp = ApkStamp(pluginApk, lastModified = 10_000L, length = 500_000L)
        var bridgeOpens = 0
        fun installMocks() {
            DexKitRuntime.setTestOverridesForUnitTest(
                classpathEnumerator = { listOf(pluginApk) },
                bridgeOpener = { path ->
                    bridgeOpens += 1
                    TrackingDexBridge(
                        path = path,
                        samsungEntries = { listOf(candidate to { implMethod }) }
                    )
                },
                nativeReady = true,
                stampProvider = { currentStamp }
            )
        }

        // Cold boot: opens DexKit once, persists hit, closes bridge.
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        installMocks()
        val coldLoader = FakeSamsungPluginLoader(baseLoader)
        val coldResult = SymbolResolver.withBridgeScope {
            SamsungAodPluginResolver.resolveEntry(coldLoader, "aod-plugin-entry-samsung")
        }
        assertEquals(implMethod, coldResult)
        assertEquals(1, bridgeOpens)
        assertEquals(0, DexKitRuntime.openBridgeCount())

        // Warm restart (same module version + same APK stamp): zero DexKit bridge opens.
        SymbolResolver.resetForUnitTest()
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        installMocks()
        val warmLoader = FakeSamsungPluginLoader(baseLoader)
        val warmResult = SymbolResolver.withBridgeScope {
            SamsungAodPluginResolver.resolveEntry(warmLoader, "aod-plugin-entry-samsung")
        }
        assertEquals(implMethod, warmResult)
        assertEquals(1, bridgeOpens)
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)

        // Module version upgrade invalidates cache and triggers a fresh DexKit scan.
        SymbolResolver.resetForUnitTest()
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 272)
        installMocks()
        val upgradedLoader = FakeSamsungPluginLoader(baseLoader)
        val upgradedResult = SymbolResolver.withBridgeScope {
            SamsungAodPluginResolver.resolveEntry(upgradedLoader, "aod-plugin-entry-samsung")
        }
        assertEquals(implMethod, upgradedResult)
        assertEquals(2, bridgeOpens)

        // APK update (changed lastModified/length) invalidates cache and triggers a fresh scan.
        currentStamp = ApkStamp(pluginApk, lastModified = 20_000L, length = 505_000L)
        SymbolResolver.resetForUnitTest()
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 272)
        installMocks()
        val updatedApkLoader = FakeSamsungPluginLoader(baseLoader)
        val updatedApkResult = SymbolResolver.withBridgeScope {
            SamsungAodPluginResolver.resolveEntry(updatedApkLoader, "aod-plugin-entry-samsung")
        }
        assertEquals(implMethod, updatedApkResult)
        assertEquals(3, bridgeOpens)
    }

    @Test
    fun preContextBufferFlushesWhenDirectoryArrivesAndCachesPermanentMisses() {
        val cacheDir = tempFolder.newFolder("pre_context_cache")
        val apkPath = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        val stamp = ApkStamp(apkPath, 5555L, 9999L)
        var bridgeOpens = 0

        fun installMocks() {
            DexKitRuntime.setTestOverridesForUnitTest(
                classpathEnumerator = { listOf(apkPath) },
                bridgeOpener = { path ->
                    bridgeOpens += 1
                    TrackingDexBridge(path)
                },
                nativeReady = true,
                stampProvider = { stamp }
            )
        }

        // Pre-context lookup: directory not attached yet.
        SymbolResolver.configureDiskCacheForUnitTest(directory = null, moduleVersionCode = 271)
        installMocks()
        val coldLoader = IsolatedMissingClassLoader(baseLoader)
        assertNull(SymbolResolver.resolveClass(coldLoader, "aod", "com.miui.aod.PermanentMiss"))
        assertEquals(1, bridgeOpens)

        // Context arrives later: buffered permanent miss flushes to disk.
        SymbolResolver.attachDiskCacheDirectoryForUnitTest(cacheDir)
        val cacheFile = File(cacheDir, SymbolDiskCache.DEFAULT_FILE_NAME)
        assertTrue("Expected cache file to flush after context arrival", cacheFile.isFile)

        // Warm restart reads permanent miss from disk with zero bridge opens.
        SymbolResolver.resetForUnitTest()
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        installMocks()
        val warmLoader = IsolatedMissingClassLoader(baseLoader)
        assertNull(SymbolResolver.resolveClass(warmLoader, "aod", "com.miui.aod.PermanentMiss"))
        assertEquals(1, bridgeOpens)
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun corruptDiskCacheFileIsDiscardedSafelyWithoutThrowing() {
        val cacheDir = tempFolder.newFolder("corrupt_cache")
        val cacheFile = File(cacheDir, SymbolDiskCache.DEFAULT_FILE_NAME)
        val stamp = classpathStampOf(listOf(ApkStamp("/system/priv-app/App/App.apk", 1L, 100L)))

        val corruptPayloads = listOf(
            "",
            "GARBAGE_HEADER\tv1\t271\n",
            "HYPERGLOW_SYM_CACHE\tv99\t271\n",
            "HYPERGLOW_SYM_CACHE\tv1\t271\nbad_line_without_tabs\n",
            "HYPERGLOW_SYM_CACHE\tv1\t271\n$stamp\tM\treq\tH\t\n",
            "HYPERGLOW_SYM_CACHE\tv1\t271\n$stamp\tZ\treq\tM\t\n",
            "HYPERGLOW_SYM_CACHE\tv1\t271\n$stamp\tC\tbad\\xescape\tM\t\n"
        )

        for (payload in corruptPayloads) {
            cacheFile.writeText(payload, Charsets.UTF_8)
            val cache = SymbolDiskCache(moduleVersionCode = 271)
            cache.attachDirectory(cacheDir)
            assertEquals(0, cache.entryCount())
            assertNull(cache.read(stamp, DiskSymbolKind.CLASS, "any"))
            // Recovery: subsequent write succeeds and reloads cleanly.
            cache.write(stamp, DiskSymbolKind.CLASS, "com.example.Ok", DiskCacheEntry.Hit("com.example.Ok"))
            val reloaded = SymbolDiskCache(moduleVersionCode = 271)
            reloaded.attachDirectory(cacheDir)
            assertEquals(
                DiskCacheEntry.Hit("com.example.Ok"),
                reloaded.read(stamp, DiskSymbolKind.CLASS, "com.example.Ok")
            )
        }
    }

    @Test
    fun unrehydratableDiskCacheHitFallsBackToLiveDexKit() {
        val cacheDir = tempFolder.newFolder("stale_hit_cache")
        val apkPath = "/system/priv-app/AODService_v80/AODService_v80.apk"
        val stamp = ApkStamp(apkPath, 1000L, 4096L)
        val stampKey = classpathStampOf(listOf(stamp))

        // Seed disk cache with a bogus class/method name that cannot rehydrate.
        val seed = SymbolDiskCache(moduleVersionCode = 271)
        seed.attachDirectory(cacheDir)
        seed.write(
            stampKey,
            DiskSymbolKind.INTERFACE_METHOD,
            SamsungAodPluginFingerprint.descriptor(),
            DiskCacheEntry.Hit("com.samsung.aod.NonExistentClass#gone")
        )

        val realMethod = FakeSamsungPluginImpl::class.java.getDeclaredMethod(
            "w",
            FakeViewGroup::class.java,
            FakeSysUiConfig::class.java
        )
        val candidate = SamsungAodPluginCandidate(
            ownerClassName = FakeSamsungPluginImpl::class.java.name,
            methodName = "w",
            interfaceNames = setOf(SamsungAodPluginFingerprint.PLUGIN_INTERFACE),
            parameterTypeNames = listOf(
                SamsungAodPluginFingerprint.VIEW_GROUP,
                SamsungAodPluginFingerprint.SYSTEM_UI_CONFIGURATION
            ),
            returnTypeName = SamsungAodPluginFingerprint.BOOLEAN
        )
        var bridgeOpens = 0
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkPath) },
            bridgeOpener = { path ->
                bridgeOpens += 1
                TrackingDexBridge(
                    path = path,
                    samsungEntries = { listOf(candidate to { realMethod }) }
                )
            },
            nativeReady = true,
            stampProvider = { stamp }
        )

        val resolved = SamsungAodPluginResolver.resolveEntry(
            FakeSamsungPluginLoader(baseLoader),
            "aod-plugin-entry-samsung"
        )
        assertEquals(realMethod, resolved)
        assertEquals(1, bridgeOpens)
        assertEquals(0, DexKitRuntime.openBridgeCount())
    }

    @Test
    fun methodFieldAndClassDiskCacheHitsRehydrateWithoutOpeningDexKit() {
        val cacheDir = tempFolder.newFolder("member_disk_cache")
        val apkPath = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        val stamp = ApkStamp(apkPath, 7777L, 12345L)
        val targetClass = FakeDexTarget::class.java
        val targetMethod = targetClass.getDeclaredMethod("trigger")
        val targetField = targetClass.getDeclaredField("flag")

        // Loader that misses bundled reflection for synthetic alias names on cold pass,
        // while allowing real rehydration of FakeDexTarget by class name.
        val coldLoader = object : ClassLoader(baseLoader) {
            override fun loadClass(name: String): Class<*> = when (name) {
                "com.miui.aod.AliasTarget" -> throw ClassNotFoundException(name)
                else -> super.loadClass(name)
            }
        }
        val warmLoader = object : ClassLoader(baseLoader) {
            override fun loadClass(name: String): Class<*> = when (name) {
                "com.miui.aod.AliasTarget" -> throw ClassNotFoundException(name)
                else -> super.loadClass(name)
            }
        }

        var bridgeOpens = 0
        fun installMocks() {
            DexKitRuntime.setTestOverridesForUnitTest(
                classpathEnumerator = { listOf(apkPath) },
                bridgeOpener = { path ->
                    bridgeOpens += 1
                    TrackingDexBridge(
                        path = path,
                        classLookup = { listOf { targetClass } },
                        methodLookup = { listOf { targetMethod } },
                        fieldLookup = { listOf { targetField } }
                    )
                },
                nativeReady = true,
                stampProvider = { stamp }
            )
        }

        val methodReq = SymbolRequest.method("com.miui.aod.AliasTarget", "trigger")
        val fieldReq = SymbolRequest.field("com.miui.aod.AliasTarget", "flag", "int")

        // Cold boot resolves via one batched DexKit bridge and persists all three hits.
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        installMocks()
        SymbolResolver.withBridgeScope {
            assertEquals(targetClass, SymbolResolver.resolveClass(coldLoader, "aod", "com.miui.aod.AliasTarget"))
            assertEquals(targetMethod, SymbolResolver.resolveMethod(coldLoader, "aod", methodReq))
            assertEquals(targetField, SymbolResolver.resolveField(coldLoader, "aod", fieldReq))
        }
        assertEquals(1, bridgeOpens)
        assertEquals(0, DexKitRuntime.openBridgeCount())

        // Warm restart hits disk cache for all three with zero DexKit bridge opens.
        SymbolResolver.resetForUnitTest()
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 271)
        installMocks()
        SymbolResolver.withBridgeScope {
            assertEquals(targetClass, SymbolResolver.resolveClass(warmLoader, "aod", "com.miui.aod.AliasTarget"))
            assertEquals(targetMethod, SymbolResolver.resolveMethod(warmLoader, "aod", methodReq))
            assertEquals(targetField, SymbolResolver.resolveField(warmLoader, "aod", fieldReq))
        }
        assertEquals(1, bridgeOpens)
        assertEquals(0L, SymbolResolver.stats().dexKitQueries)
    }

    @Test
    fun hotReloadDefersBridgeCloseUntilActiveScopeExits() {
        val apkPath = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        var closeCount = 0
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkPath) },
            bridgeOpener = { path ->
                object : TrackingDexBridge(path) {
                    override fun close() {
                        closeCount += 1
                        super.close()
                    }
                }
            },
            nativeReady = true,
            stampProvider = { path -> ApkStamp(path, 1000L, 4096L) }
        )

        val missingLoader = object : ClassLoader(baseLoader) {
            override fun loadClass(name: String): Class<*> = when (name) {
                "com.miui.aod.TransientHotReload" -> throw ClassNotFoundException(name)
                else -> super.loadClass(name)
            }
        }

        SymbolResolver.withBridgeScope {
            SymbolResolver.resolveClass(missingLoader, "aod", "com.miui.aod.TransientHotReload")
            assertEquals(1, DexKitRuntime.openBridgeCount())
            // Simulate hot reload firing while another thread holds an active bridge scope.
            SymbolResolver.clearCaches()
            assertEquals("Active scope bridge must not close prematurely", 0, closeCount)
            assertEquals(1, DexKitRuntime.openBridgeCount())
        }

        assertEquals("Retired bridge must close as soon as active scope exits", 1, closeCount)
        assertEquals(0, DexKitRuntime.openBridgeCount())
    }

    @Test
    fun partialApkBridgeFailureNeverPersistsFalseMissAndPreContextMissNeverClobbersDiskHit() {
        val cacheDir = tempFolder.newFolder("partial_scan_cache")
        val apkA = "/system_ext/priv-app/MIUIAod/MIUIAod.apk"
        val apkB = "/system_ext/priv-app/MIUIAod/MIUIAodSplit.apk"
        val stampA = ApkStamp(apkA, 1111L, 5000L)
        val stampB = ApkStamp(apkB, 2222L, 6000L)
        val targetMethod = FakeDexTarget::class.java.getDeclaredMethod("trigger")
        val req = SymbolRequest.method("com.miui.aod.PartialAlias", "trigger")

        val aliasLoader = object : ClassLoader(baseLoader) {
            override fun loadClass(name: String): Class<*> = when (name) {
                "com.miui.aod.PartialAlias" -> throw ClassNotFoundException(name)
                else -> super.loadClass(name)
            }
        }

        // First pass: apkB fails to open -> incomplete coverage -> miss must NOT persist to disk.
        SymbolResolver.configureDiskCacheForUnitTest(cacheDir, moduleVersionCode = 273)
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkA, apkB) },
            bridgeOpener = { path ->
                if (path == apkB) throw IllegalStateException("transient IO error")
                TrackingDexBridge(path)
            },
            nativeReady = true,
            stampProvider = { path -> if (path == apkA) stampA else stampB }
        )
        assertNull(SymbolResolver.resolveMethod(aliasLoader, "aod", req))
        assertFalse(DexKitRuntime.hasCompleteCoverage(aliasLoader))

        // Second pass: both APKs open cleanly -> resolves method and persists Hit to disk.
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf(apkA, apkB) },
            bridgeOpener = { path ->
                TrackingDexBridge(
                    path = path,
                    methodLookup = { if (path == apkB) listOf { targetMethod } else emptyList() }
                )
            },
            nativeReady = true,
            stampProvider = { path -> if (path == apkA) stampA else stampB }
        )
        assertEquals(targetMethod, SymbolResolver.resolveMethod(aliasLoader, "aod", req))

        // Third pass: buffered pre-context Miss must NOT clobber persisted disk Hit on attachDirectory.
        val disk = SymbolDiskCache(moduleVersionCode = 273)
        val stamp = classpathStampOf(listOf(stampA, stampB))
        val key = "com.miui.aod.PartialAlias#trigger()"
        disk.write(stamp, DiskSymbolKind.METHOD, key, DiskCacheEntry.Miss)
        disk.attachDirectory(cacheDir)
        assertTrue(
            "Disk Hit must survive pre-context buffered Miss merge",
            disk.read(stamp, DiskSymbolKind.METHOD, key) is DiskCacheEntry.Hit
        )
    }
}
