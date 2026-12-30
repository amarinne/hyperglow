package com.eza.hyperglow.root.xiaomi.power

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

/** Two unrelated classes stand in for `DozeHost` loaded by the old and the reloaded AOD plugin. */
class AodWakeTargetTest {
    class OldHost { fun fireAodState(show: Boolean, reason: String) = "old:$show:$reason" }
    class NewHost { fun fireAodState(show: Boolean, reason: String) = "new:$show:$reason" }

    private fun wakeMethod(type: Class<*>): Method =
        type.getDeclaredMethod("fireAodState", Boolean::class.javaPrimitiveType, String::class.java)

    private fun AodWakeTarget.fire(): Any? = method!!.invoke(host, true, "r")

    @Test
    fun adoptingAReloadedHostSwitchesToItsOwnMethod() {
        val target = AodWakeTarget { wakeMethod(it.javaClass) }
        target.offerMethod(wakeMethod(OldHost::class.java))
        assertTrue(target.adoptHost(OldHost()))
        assertEquals("old:true:r", target.fire())

        assertTrue(target.adoptHost(NewHost()))
        assertEquals("new:true:r", target.fire())
    }

    @Test
    fun anUnresolvableReloadedHostHoldsNoMethodUntilItsInstallOffersOne() {
        val target = AodWakeTarget { null }
        target.offerMethod(wakeMethod(OldHost::class.java))
        target.adoptHost(NewHost())
        assertNull(target.method)

        target.offerMethod(wakeMethod(OldHost::class.java))
        assertNull(target.method)
        target.offerMethod(wakeMethod(NewHost::class.java))
        assertEquals("new:true:r", target.fire())
    }

    @Test
    fun anotherLoaderInstallingDoesNotDisturbAWorkingPair() {
        val target = AodWakeTarget { error("held method already fits") }
        target.offerMethod(wakeMethod(OldHost::class.java))
        target.adoptHost(OldHost())
        target.offerMethod(wakeMethod(NewHost::class.java))
        assertEquals("old:true:r", target.fire())
    }
}
