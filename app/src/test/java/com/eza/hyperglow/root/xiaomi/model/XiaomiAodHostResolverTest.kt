package com.eza.hyperglow.root.xiaomi.model

import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
