package com.eza.hyperglow.root.xiaomi.lockscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private open class BaseStackStub {
    protected open fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) = Unit
}

private open class ParentStackStub : BaseStackStub() {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
    }
}

private class ChildStackStub : ParentStackStub() {
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
    }
}

private class InheritingChildStackStub : ParentStackStub()

private class WrongSignatureStackStub : BaseStackStub() {
    @Suppress("UNUSED_PARAMETER")
    fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, tag: String) = Unit
}

class LyricReserveStateTest {

    @Test
    fun resolvesOnlyMostDerivedOnLayoutInClassHierarchy() {
        val method = resolveMostDerivedOnLayout(
            ChildStackStub::class.java,
            stopBefore = BaseStackStub::class.java
        )

        assertEquals(ChildStackStub::class.java, method?.declaringClass)
        assertEquals("onLayout", method?.name)
    }

    @Test
    fun walksUpToParentWhenSubclassDoesNotOverrideOnLayout() {
        val method = resolveMostDerivedOnLayout(
            InheritingChildStackStub::class.java,
            stopBefore = BaseStackStub::class.java
        )

        assertEquals(ParentStackStub::class.java, method?.declaringClass)
    }

    @Test
    fun ignoresFiveArgOverloadWithNonLayoutParameterTypesAndStopsBeforeBase() {
        val method = resolveMostDerivedOnLayout(
            WrongSignatureStackStub::class.java,
            stopBefore = BaseStackStub::class.java
        )

        assertNull(method)
    }
}
