package com.eza.hyperglow.root.xiaomi.model

import android.view.View
import android.view.ViewGroup
import com.eza.hyperglow.root.symbols.ApkStamp
import com.eza.hyperglow.root.symbols.DexBridgeHandle
import com.eza.hyperglow.root.symbols.DexKitRuntime
import com.eza.hyperglow.root.symbols.InterfaceMethodCandidate
import com.eza.hyperglow.root.symbols.InterfaceMethodDescriptor
import com.eza.hyperglow.root.symbols.SymbolResolver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindField
import org.luckypray.dexkit.query.FindMethod
import java.lang.reflect.Field
import java.lang.reflect.Method

class XiaomiAodHostResolverTest {

    private open class BaseContainerHost : ViewGroup(null) {
        @JvmField
        val mTableModeContainer: View? = null

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    private class RelocatedHostWithContainer : BaseContainerHost() {
        override fun onAttachedToWindow() = super.onAttachedToWindow()
        override fun onDetachedFromWindow() = super.onDetachedFromWindow()
    }

    private class RenamedAODRoot : ViewGroup(null) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun onAttachedToWindow() = super.onAttachedToWindow()
        override fun onDetachedFromWindow() = super.onDetachedFromWindow()
    }

    private class UnrelatedAttachedGroup : ViewGroup(null) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
        override fun onAttachedToWindow() = super.onAttachedToWindow()
        override fun onDetachedFromWindow() = super.onDetachedFromWindow()
    }

    private class PlainViewGroup : ViewGroup(null) {
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = Unit
    }

    private abstract class AbstractAODView : ViewGroup(null) {
        @JvmField
        val mTableModeContainer: View? = null

        override fun onAttachedToWindow() = super.onAttachedToWindow()
        override fun onDetachedFromWindow() = super.onDetachedFromWindow()
    }

    private class NonViewHost {
        @JvmField
        val mTableModeContainer: Any? = null

        fun onAttachedToWindow() = Unit
        fun onDetachedFromWindow() = Unit
    }

    @Test
    fun acceptsConcreteViewGroupWithInheritedTableModeContainerAndLifecycleHooks() {
        assertTrue(XiaomiAodHostResolver.isAodHostCandidate(RelocatedHostWithContainer::class.java))
    }

    @Test
    fun acceptsConcreteViewGroupWithAodRootNameAndLifecycleHooks() {
        assertTrue(XiaomiAodHostResolver.isAodHostCandidate(RenamedAODRoot::class.java))
    }

    @Test
    fun rejectsAbstractPlainUnrelatedAndNonViewClasses() {
        assertFalse(XiaomiAodHostResolver.isAodHostCandidate(AbstractAODView::class.java))
        assertFalse(XiaomiAodHostResolver.isAodHostCandidate(PlainViewGroup::class.java))
        assertFalse(XiaomiAodHostResolver.isAodHostCandidate(UnrelatedAttachedGroup::class.java))
        assertFalse(XiaomiAodHostResolver.isAodHostCandidate(NonViewHost::class.java))
    }

    @Test
    fun prefersTableModeContainerCandidateOverNameOnlyFallback() {
        val selected = XiaomiAodHostResolver.selectAodHostCandidate(
            listOf(
                PlainViewGroup::class.java,
                RenamedAODRoot::class.java,
                RelocatedHostWithContainer::class.java
            )
        )
        assertEquals(RelocatedHostWithContainer::class.java, selected)
    }

    @Test
    fun fallsBackToNameOnlyCandidateWhenNoContainerFieldMatches() {
        val selected = XiaomiAodHostResolver.selectAodHostCandidate(
            listOf(UnrelatedAttachedGroup::class.java, RenamedAODRoot::class.java)
        )
        assertEquals(RenamedAODRoot::class.java, selected)
    }

    @Test
    fun returnsNullWhenNoCandidateMatches() {
        assertNull(
            XiaomiAodHostResolver.selectAodHostCandidate(
                listOf(PlainViewGroup::class.java, UnrelatedAttachedGroup::class.java, NonViewHost::class.java)
            )
        )
    }

    /** A fresh loader per test, because the resolver caches its answer per loader. */
    private class AodLoader(parent: ClassLoader) : ClassLoader(parent)

    private class NamesBridge(private val names: List<String>) : DexBridgeHandle {
        override val dexNum = 1
        override fun findClassNames(query: FindClass) = names
        override fun findClasses(query: FindClass, loader: ClassLoader) =
            emptyList<() -> Class<*>>()
        override fun findMethods(query: FindMethod, loader: ClassLoader) =
            emptyList<() -> Method>()
        override fun findFields(query: FindField, loader: ClassLoader) = emptyList<() -> Field>()
        override fun findInterfaceMethods(
            descriptor: InterfaceMethodDescriptor,
            loader: ClassLoader
        ) = emptyList<Pair<InterfaceMethodCandidate, () -> Method>>()
        override fun close() = Unit
    }

    private fun dexKit(nativeReady: Boolean, names: List<String>) =
        DexKitRuntime.setTestOverridesForUnitTest(
            classpathEnumerator = { listOf("/system/app/MiuiAod/MiuiAod.apk") },
            bridgeOpener = { NamesBridge(names) },
            nativeReady = nativeReady,
            stampProvider = { ApkStamp(it, 1L, 1L) }
        )

    @After
    fun resetDexKit() {
        DexKitRuntime.resetTestOverridesForUnitTest()
        SymbolResolver.resetForUnitTest()
    }

    @Test
    fun hostBeyondTheOldEightyNameCapIsFound() {
        dexKit(
            nativeReady = true,
            names = List(200) { "com.miui.aod.Filler$it" } + RenamedAODRoot::class.java.name
        )
        val loader = AodLoader(javaClass.classLoader!!)
        assertEquals(
            RenamedAODRoot::class.java,
            XiaomiAodHostResolver.resolve(loader, hyperOs4OrNewer = true)
        )
    }

    @Test
    fun missBeforeDexKitLoadsIsRetriedAndFoundAfterwards() {
        val names = listOf(RenamedAODRoot::class.java.name)
        val loader = AodLoader(javaClass.classLoader!!)
        dexKit(nativeReady = false, names = names)
        assertNull(XiaomiAodHostResolver.resolve(loader, hyperOs4OrNewer = true))
        assertTrue(XiaomiAodHostResolver.isInconclusive(loader))

        dexKit(nativeReady = true, names = names)
        assertEquals(
            RenamedAODRoot::class.java,
            XiaomiAodHostResolver.resolve(loader, hyperOs4OrNewer = true)
        )
        assertFalse(XiaomiAodHostResolver.isInconclusive(loader))
    }

    @Test
    fun missFromACompleteScanStaysCached() {
        val loader = AodLoader(javaClass.classLoader!!)
        dexKit(nativeReady = true, names = emptyList())
        assertNull(XiaomiAodHostResolver.resolve(loader, hyperOs4OrNewer = true))
        assertFalse(XiaomiAodHostResolver.isInconclusive(loader))
        dexKit(nativeReady = true, names = listOf(RenamedAODRoot::class.java.name))
        assertNull(XiaomiAodHostResolver.resolve(loader, hyperOs4OrNewer = true))
    }
}
