package com.eza.hyperglow.root.xiaomi.power

import android.content.Context
import com.eza.hyperglow.aod.AodRenderPreferences
import com.eza.hyperglow.aod.AodStateWireMessage
import com.eza.hyperglow.aod.AodStateWireSnapshot
import com.eza.hyperglow.aod.RuntimeCustomization
import com.eza.hyperglow.customization.AodBrightnessMode
import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.root.customization.CompiledCustomizationBundleCodec
import com.eza.hyperglow.root.projection.LYRIC_SNAPSHOT_FRESH_MS
import com.eza.hyperglow.root.projection.LyricExpiryScheduler
import com.eza.hyperglow.root.projection.LyricProjectionClient
import com.eza.hyperglow.root.projection.SystemUiLyricProjection
import com.eza.hyperglow.root.xiaomi.registerAodBrightnessObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AodBrightnessPolicyTest {
    @Test
    fun activeLyricGuardClampsOnlyLowNonzeroBrightnessInExactAodState() {
        assertEquals(
            255,
            resolveAodBrightnessRequest(
                requestedBrightness = 1,
                readableBrightness = 255,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD"
            )
        )
        assertEquals(
            255,
            resolveAodBrightnessRequest(
                requestedBrightness = 128,
                readableBrightness = 255,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD"
            )
        )
    }

    @Test
    fun inactiveGuardAndNonAodStatesKeepXiaomiBrightnessAuthority() {
        val states = listOf(
            null,
            "DOZE",
            "DOZE_AOD_PAUSING",
            "DOZE_AOD_PAUSED",
            "DOZE_REQUEST_PULSE",
            "FINISH"
        )

        assertEquals(1, resolveAodBrightnessRequest(1, 255, false, "DOZE_AOD"))
        states.forEach { state ->
            assertEquals(1, resolveAodBrightnessRequest(1, 255, true, state))
        }
    }

    @Test
    fun offInvalidAndAlreadyReadableRequestsPassThrough() {
        listOf(-1, 0, 255, 300).forEach { requested ->
            assertEquals(
                requested,
                resolveAodBrightnessRequest(requested, 255, true, "DOZE_AOD")
            )
        }
        assertEquals(1, resolveAodBrightnessRequest(1, 0, true, "DOZE_AOD"))
        assertEquals(1, resolveAodBrightnessRequest(1, -1, true, "DOZE_AOD"))
    }

    @Test
    fun stateGateRequiresExactAodStateBeforeClamping() {
        assertEquals(1, resolveAodBrightnessRequest(1, 255, true, null))
        assertEquals(255, resolveAodBrightnessRequest(1, 255, true, "DOZE_AOD"))
    }

    @Test
    fun brightnessModesResolveToStockAutoLowOneAndHighBrightnessOn() {
        // AUTO passes stock requests through unchanged in DOZE_AOD.
        assertEquals(
            1,
            resolveAodBrightnessRequest(
                requestedBrightness = 1,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD",
                brightnessMode = AodBrightnessMode.AUTO
            )
        )
        assertEquals(
            16383,
            resolveAodBrightnessRequest(
                requestedBrightness = 16383,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD",
                brightnessMode = AodBrightnessMode.AUTO
            )
        )

        // LOW sends stock dark request 1 (5 nits on houji) even when stock requests 16383.
        assertEquals(
            1,
            resolveAodBrightnessRequest(
                requestedBrightness = 16383,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD",
                brightnessMode = AodBrightnessMode.LOW
            )
        )
        assertEquals(
            16383,
            resolveAodBrightnessRequest(
                requestedBrightness = 16383,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD_PAUSED",
                brightnessMode = AodBrightnessMode.LOW
            )
        )

        // HIGH sends CommonUtils.BRIGHTNESS_ON (16383 on houji) so adapter keeps its 10 s hold.
        assertEquals(
            16383,
            resolveAodBrightnessRequest(
                requestedBrightness = 1,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD",
                brightnessMode = AodBrightnessMode.HIGH
            )
        )
        assertEquals(
            16383,
            resolveAodBrightnessRequest(
                requestedBrightness = 255,
                readableBrightness = 16383,
                lyricGuardActive = true,
                dozeStateName = "DOZE_AOD",
                brightnessMode = AodBrightnessMode.HIGH
            )
        )
    }

    @Test
    fun legacyMigrationMapsHardwareTierBoundaryAtFifteenAndDeletesRetiredPrefKeys() {
        assertEquals(AodBrightnessMode.HIGH, AodBrightnessMode.migrateLegacy(false, 1))
        assertEquals(AodBrightnessMode.LOW, AodBrightnessMode.migrateLegacy(true, 1))
        assertEquals(AodBrightnessMode.LOW, AodBrightnessMode.migrateLegacy(true, 15))
        assertEquals(AodBrightnessMode.HIGH, AodBrightnessMode.migrateLegacy(true, 16))
        assertEquals(AodBrightnessMode.HIGH, AodBrightnessMode.migrateLegacy(true, 255))
        assertEquals(AodBrightnessMode.HIGH, AodBrightnessMode.migrateLegacy(true, null))
        assertEquals(AodBrightnessMode.HIGH, AodBrightnessMode.migrateLegacy(null, 10))

        val prefs = InMemorySharedPreferences(
            mutableMapOf(
                AodRenderPreferences.OVERRIDE_BRIGHTNESS to true,
                AodRenderPreferences.AOD_BRIGHTNESS to 12
            )
        )
        assertEquals(AodBrightnessMode.LOW, AodRenderPreferences.migratedAodBrightnessMode(prefs))
        assertEquals(
            AodBrightnessMode.LOW.prefValue,
            prefs.getString(AodRenderPreferences.AOD_BRIGHTNESS_MODE, null)
        )
        assertFalse(prefs.contains(AodRenderPreferences.OVERRIDE_BRIGHTNESS))
        assertFalse(prefs.contains(AodRenderPreferences.AOD_BRIGHTNESS))
    }

    @Test
    fun adoptedAdapterPreservesDozeStateAndSupportsModeResubmission() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val adapter = FakeBrightnessAdapter(state)
        val method = adapter.brightnessMethod

        // Transition happens before a live call on a pre-existing adapter (constructor hook missed).
        state.noteDozeState("DOZE_AOD")
        assertTrue(state.adoptAdapter(adapter, method))
        assertFalse(state.adoptAdapter(adapter, method))
        assertEquals(17, state.resolveBrightnessRequest(17))

        // Guard activates -> resubmit runs through the adopted adapter with default HIGH mode.
        state.setLyricGuardActive(true)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(255), adapter.appliedBrightnesses)

        // Switching to LOW while active in DOZE_AOD -> resubmits and applies 1.
        state.setBrightnessMode(AodBrightnessMode.LOW)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(255, 1), adapter.appliedBrightnesses)

        // Switching to AUTO while active in DOZE_AOD -> resubmits stock raw request unchanged.
        state.setBrightnessMode(AodBrightnessMode.AUTO)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(255, 1, 17), adapter.appliedBrightnesses)

        // Switching back to LOW, then releasing guard -> restores raw 17.
        state.setBrightnessMode(AodBrightnessMode.LOW)
        posted.removeFirst().run()
        state.setLyricGuardActive(false)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(255, 1, 17, 1, 17), adapter.appliedBrightnesses)
    }

    @Test
    fun modeChangeSkipsResubmitOutsideEligibleDozeAodAndAppliesOnReentry() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val adapter = FakeBrightnessAdapter(state)
        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.noteDozeState("DOZE_AOD_PAUSED")
        assertEquals(17, state.resolveBrightnessRequest(17))

        // Screen on / guard inactive: mode updates state without poking the adapter.
        state.setBrightnessMode(AodBrightnessMode.AUTO)
        assertTrue(posted.isEmpty())

        // Guard active during pocket pause: mode change still does not poke adapter.
        state.setLyricGuardActive(true)
        posted.clear()
        state.setBrightnessMode(AodBrightnessMode.LOW)
        assertTrue(posted.isEmpty())

        // Uncovering returns to DOZE_AOD: noteDozeState resubmits with the updated mode.
        state.noteDozeState("DOZE_AOD")
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(1), adapter.appliedBrightnesses)
    }

    @Test
    fun adoptingReplacementAdapterCancelsPendingResubmitForPreviousAdapter() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val first = FakeBrightnessAdapter(state)
        val second = FakeBrightnessAdapter(state)

        state.registerAdapter(first, first.brightnessMethod)
        state.noteDozeState("DOZE_AOD")
        state.resolveBrightnessRequest(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        assertEquals(1, posted.size)

        // Before the queued resubmit runs, a replacement adapter arrives.
        assertTrue(state.adoptAdapter(second, second.brightnessMethod))
        assertTrue(posted.isEmpty())
        assertTrue(first.appliedBrightnesses.isEmpty())
    }

    @Test
    fun zeroRawBrightnessIsNeverQueuedAndNewerStockRequestSupersedesQueuedResubmit() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val adapter = FakeBrightnessAdapter(state)
        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)

        // Sequence 1a: last raw brightness is 0 -> entering DOZE_AOD must not queue 0.
        assertEquals(0, state.resolveBrightnessRequest(0))
        state.noteDozeState("DOZE_AOD")
        assertTrue(posted.isEmpty())

        // Stock request 17 resolves to LOW (1); switching to HIGH queues replay of 17 -> 255.
        assertEquals(1, state.resolveBrightnessRequest(17))
        state.setBrightnessMode(AodBrightnessMode.HIGH)
        assertEquals(1, posted.size)
        val staleResubmit = posted.first()

        // Sequence 1b: before the queued resubmit executes, a newer stock request 25 arrives.
        assertEquals(255, state.resolveBrightnessRequest(25))
        assertTrue(posted.isEmpty())

        // Even if the older runnable was already dequeued, it must not replay 17 or overwrite 25.
        staleResubmit.run()
        assertTrue(adapter.appliedBrightnesses.isEmpty())

        // Switching to AUTO now resubmits the newer raw request 25 -> 25.
        state.setBrightnessMode(AodBrightnessMode.AUTO)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(25), adapter.appliedBrightnesses)
        assertEquals(listOf(25), adapter.rawRequests)
    }

    @Test
    fun pauseTransitionAndOffRequestInvalidateQueuedPositiveResubmit() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val adapter = FakeBrightnessAdapter(state)
        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.setLyricGuardActive(true)
        state.noteDozeState("DOZE_AOD")
        assertEquals(255, state.resolveBrightnessRequest(17))

        // Queues a resubmit for raw=17 in DOZE_AOD.
        state.setBrightnessMode(AodBrightnessMode.LOW)
        assertEquals(1, posted.size)
        val queuedPositive = posted.first()

        // Pocket pause transitions out of DOZE_AOD and sends an off request (0).
        state.noteDozeState("DOZE_AOD_PAUSED")
        assertTrue(posted.isEmpty())
        assertEquals(0, state.resolveBrightnessRequest(0))

        // Even if the previously queued runnable executes late, it must not replay positive 17.
        queuedPositive.run()
        assertTrue(adapter.appliedBrightnesses.isEmpty())
        assertTrue(adapter.rawRequests.isEmpty())
    }

    @Test
    fun concurrentOffRequestBeforeReplayInvokeDropsStaleReplay() {
        val posted = ArrayList<Runnable>()
        lateinit var adapter: FakeBrightnessAdapter
        var injectConcurrentOff = false
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) },
            beforeReplayInvoke = {
                if (injectConcurrentOff) {
                    injectConcurrentOff = false
                    val worker = Thread { adapter.setDozeScreenBrightness(0) }
                    worker.start()
                    worker.join()
                }
            }
        )
        adapter = FakeBrightnessAdapter(state)
        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.noteDozeState("DOZE_AOD")

        // Stock 17 -> guard activates with LOW (1) -> mode switches to HIGH (queues replay).
        adapter.setDozeScreenBrightness(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(17, 1), adapter.appliedBrightnesses)

        state.setBrightnessMode(AodBrightnessMode.HIGH)
        assertEquals(1, posted.size)
        injectConcurrentOff = true
        posted.removeFirst().run()

        // Concurrent stock 0 won; stale replay of 17 -> 255 was dropped and lastRawBrightness is 0.
        assertEquals(listOf(17, 1, 0), adapter.appliedBrightnesses)
        state.setBrightnessMode(AodBrightnessMode.AUTO)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun concurrentAdapterReplacementBeforeReplayInvokeDropsStaleReplay() {
        val posted = ArrayList<Runnable>()
        lateinit var second: FakeBrightnessAdapter
        var replaceAdapter = false
        lateinit var state: AodBrightnessState
        state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) },
            beforeReplayInvoke = {
                if (replaceAdapter) {
                    replaceAdapter = false
                    val worker = Thread { state.registerAdapter(second, second.brightnessMethod) }
                    worker.start()
                    worker.join()
                }
            }
        )
        val first = FakeBrightnessAdapter(state)
        second = FakeBrightnessAdapter(state)

        state.registerAdapter(first, first.brightnessMethod)
        state.noteDozeState("DOZE_AOD")
        first.setDozeScreenBrightness(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        assertEquals(1, posted.size)

        replaceAdapter = true
        posted.removeFirst().run()

        assertEquals(listOf(17), first.appliedBrightnesses)
        assertTrue(second.appliedBrightnesses.isEmpty())
    }

    @Test
    fun modeChangeAfterGuardReleasePreservesPendingRestore() {
        val posted = ArrayList<Runnable>()
        val state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        val adapter = FakeBrightnessAdapter(state)
        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.noteDozeState("DOZE_AOD")
        adapter.setDozeScreenBrightness(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(17, 1), adapter.appliedBrightnesses)

        // Release guard in DOZE_AOD -> queues restore to raw 17.
        state.setLyricGuardActive(false)
        assertEquals(1, posted.size)

        // Editing the mode while inactive must not cancel the queued restore.
        state.setBrightnessMode(AodBrightnessMode.HIGH)
        assertEquals(1, posted.size)
        posted.removeFirst().run()
        assertEquals(listOf(17, 1, 17), adapter.appliedBrightnesses)
    }

    @Test
    fun postResolutionConcurrentOffRequestAppliesAfterReplayWithoutHoldingStateLock() {
        val posted = Collections.synchronizedList(ArrayList<Runnable>())
        lateinit var state: AodBrightnessState
        lateinit var adapter: FakeBrightnessAdapter
        val offThreadStarted = CountDownLatch(1)
        var offThread: Thread? = null
        var interceptPostResolution = false

        state = AodBrightnessState(
            post = { posted.add(it) },
            cancel = { posted.remove(it) }
        )
        adapter = FakeBrightnessAdapter(state) { resolved ->
            if (interceptPostResolution && resolved == 255) {
                interceptPostResolution = false
                // 1. State monitor must NOT be held across host adapter application.
                val stateUpdateThread = Thread {
                    state.setBrightnessMode(AodBrightnessMode.AUTO)
                }
                stateUpdateThread.start()
                stateUpdateThread.join(2_000L)
                assertFalse("stateLock must not block state updates during proceed", stateUpdateThread.isAlive)
                assertEquals(1, posted.size)

                // 2. A concurrent stock 0 must serialize behind proceed(255) rather than
                //    finishing before 255 applies (which would produce [17, 1, 0, 255]).
                val stockOff = Thread {
                    offThreadStarted.countDown()
                    adapter.setDozeScreenBrightness(0)
                }
                offThread = stockOff
                stockOff.start()
                assertTrue(offThreadStarted.await(2, TimeUnit.SECONDS))
                // Give stockOff a brief moment to reach adapterApplyLock; it must stay blocked
                // until this proceed(255) completes.
                stockOff.join(50L)
                assertTrue("stock 0 must wait for in-flight proceed(255)", stockOff.isAlive)
            }
        }

        state.registerAdapter(adapter, adapter.brightnessMethod)
        state.noteDozeState("DOZE_AOD")
        adapter.setDozeScreenBrightness(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        posted.removeAt(0).run()
        assertEquals(listOf(17, 1), adapter.appliedBrightnesses)

        state.setBrightnessMode(AodBrightnessMode.HIGH)
        assertEquals(1, posted.size)
        interceptPostResolution = true
        posted.removeAt(0).run()

        val joinedOff = requireNotNull(offThread)
        joinedOff.join(2_000L)
        assertFalse(joinedOff.isAlive)

        // Stock 0 finished LAST, matching lastRawBrightness=0, and cancelled the AUTO replay.
        assertEquals(listOf(17, 1, 255, 0), adapter.appliedBrightnesses)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun replaysUseCapturedAdapterDispatcherAndCancelOnOriginalDispatcher() {
        val firstPosted = ArrayList<Runnable>()
        val secondPosted = ArrayList<Runnable>()
        var nextDispatcherIndex = 0
        val dispatchers = listOf(
            object : ReplayDispatcher {
                override fun post(runnable: Runnable) { firstPosted.add(runnable) }
                override fun cancel(runnable: Runnable) { firstPosted.remove(runnable) }
            },
            object : ReplayDispatcher {
                override fun post(runnable: Runnable) { secondPosted.add(runnable) }
                override fun cancel(runnable: Runnable) { secondPosted.remove(runnable) }
            }
        )
        val state = AodBrightnessState(
            dispatcherFactory = { dispatchers[nextDispatcherIndex++] }
        )
        val first = FakeBrightnessAdapter(state)
        val second = FakeBrightnessAdapter(state)

        state.registerAdapter(first, first.brightnessMethod)
        state.noteDozeState("DOZE_AOD")
        first.setDozeScreenBrightness(17)
        state.setBrightnessMode(AodBrightnessMode.LOW)
        state.setLyricGuardActive(true)
        assertEquals(1, firstPosted.size)
        assertTrue(secondPosted.isEmpty())

        // Adopting a replacement adapter cancels pending work on the first dispatcher
        // and schedules subsequent replays on the second dispatcher.
        second.setDozeScreenBrightness(17)
        assertTrue(firstPosted.isEmpty())
        state.setBrightnessMode(AodBrightnessMode.HIGH)
        assertTrue(firstPosted.isEmpty())
        assertEquals(1, secondPosted.size)
        secondPosted.removeFirst().run()
        assertEquals(listOf(1, 255), second.appliedBrightnesses)
    }

    @Test
    fun projectionStaleDoesNotWipeBrightnessModeWhileDisconnectResetsAndReconnectRestores() {
        var nowMs = 1_000L
        lateinit var deliverConfig: (CompiledCustomizationBundleCodec.WirePayload) -> Unit
        lateinit var deliverState: (AodStateWireMessage) -> Unit
        lateinit var deliverDisconnect: () -> Unit
        val projection = SystemUiLyricProjection(
            expiryScheduler = object : LyricExpiryScheduler {
                override fun schedule(delayMs: Long, action: () -> Unit) = Unit
                override fun cancel() = Unit
            },
            elapsedRealtime = { nowMs },
            processUserId = { 0 },
            clientFactory = { onConfig, onState, onDisconnect ->
                deliverConfig = onConfig
                deliverState = onState
                deliverDisconnect = onDisconnect
                object : LyricProjectionClient {
                    override fun bind(hostContext: Context?, userId: Int) = Unit
                    override fun unbind() = Unit
                }
            }
        )
        val state = AodBrightnessState(post = {}, cancel = {})
        state.registerTarget(16383)
        registerAodBrightnessObserver(projection, state::setBrightnessMode)

        val config = RuntimeCustomization.compile(
            document = SceneCompiler.safeDefaultDocument(),
            diagnosticLogging = false,
            aodBrightnessMode = AodBrightnessMode.LOW
        )
        val payload = CompiledCustomizationBundleCodec.toWirePayload(config, userId = 0)
        deliverConfig(payload)

        state.noteDozeState("DOZE_AOD")
        state.setLyricGuardActive(true)
        assertEquals(1, state.resolveBrightnessRequest(16383))

        // Snapshot expires stale -> LOW mode must remain active for subsequent sessions.
        deliverState(
            AodStateWireMessage.Snapshot(
                revision = 1L,
                userId = 0,
                updatedAtElapsedMs = nowMs,
                keepAlive = false,
                wakeSignal = 1L,
                playbackActive = true,
                value = AodStateWireSnapshot(
                    trackGeneration = 1L,
                    aodEnabled = true,
                    lockscreenEnabled = false,
                    seamlessTransitionEnabled = true,
                    positionFollowingEnabled = false,
                    burnInPattern = "static_bottom",
                    burnInIntervalMs = 60_000L,
                    original = "line",
                    romanized = "",
                    translated = "",
                    metadata = "",
                    alignedRight = false,
                    lineLevelSync = false,
                    lineStartMs = 0L,
                    lineEndMs = 1_000L,
                    durationMs = 10_000L,
                    positionMs = 100L,
                    sampledAtElapsedMs = nowMs,
                    speed = 1f,
                    words = emptyList(),
                    ruby = emptyList(),
                    layoutGroups = emptyList(),
                    weight = "Medium",
                    textSizeMode = "normal",
                    textSizeCustom = 100,
                    secondaryMode = "Main only",
                    animationMode = "Gradient",
                    glowMode = "Off",
                    motionMode = "Fluid",
                    lineSyncFillMode = "Top to bottom",
                    overflowMode = "Wrap",
                    transitionMode = "Fade up",
                    fontFamily = "spotify",
                    alignmentMode = "auto",
                    metadataVisible = false,
                    metadataAnchor = "top",
                    adaptiveSectioning = true
                )
            )
        )
        nowMs += LYRIC_SNAPSHOT_FRESH_MS + 10L
        assertTrue(projection.expireIfStale(nowMs))
        assertEquals(1, state.resolveBrightnessRequest(16383))

        // Real disconnect resets mode to default HIGH (CommonUtils.BRIGHTNESS_ON = 16383).
        deliverDisconnect()
        assertEquals(16383, state.resolveBrightnessRequest(1))

        // Reconnect replays the same configuration -> mode returns to LOW (1).
        deliverConfig(payload)
        assertEquals(1, state.resolveBrightnessRequest(16383))
    }

    private class InMemorySharedPreferences(
        private val data: MutableMap<String, Any?> = linkedMapOf()
    ) : android.content.SharedPreferences {
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            defValues
        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit
        override fun edit(): android.content.SharedPreferences.Editor =
            object : android.content.SharedPreferences.Editor {
                private val pending = LinkedHashMap<String, Any?>()
                private val removed = linkedSetOf<String>()
                override fun putString(key: String?, value: String?) = apply {
                    if (key != null) pending[key] = value
                }
                override fun putStringSet(key: String?, values: MutableSet<String>?) = this
                override fun putInt(key: String?, value: Int) = apply {
                    if (key != null) pending[key] = value
                }
                override fun putLong(key: String?, value: Long) = apply {
                    if (key != null) pending[key] = value
                }
                override fun putFloat(key: String?, value: Float) = apply {
                    if (key != null) pending[key] = value
                }
                override fun putBoolean(key: String?, value: Boolean) = apply {
                    if (key != null) pending[key] = value
                }
                override fun remove(key: String?) = apply {
                    if (key != null) removed.add(key)
                }
                override fun clear() = apply { removed.addAll(data.keys) }
                override fun commit(): Boolean {
                    removed.forEach { data.remove(it) }
                    pending.forEach { (k, v) -> data[k] = v }
                    return true
                }
                override fun apply() {
                    commit()
                }
            }
    }

    private class FakeBrightnessAdapter(
        private val state: AodBrightnessState,
        private val onBeforeApply: (Int) -> Unit = {}
    ) {
        val rawRequests = Collections.synchronizedList(ArrayList<Int>())
        val appliedBrightnesses = Collections.synchronizedList(ArrayList<Int>())
        val brightnessMethod: Method =
            FakeBrightnessAdapter::class.java.getDeclaredMethod(
                "setDozeScreenBrightness",
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }

        @Suppress("unused")
        fun setDozeScreenBrightness(raw: Int) {
            rawRequests += raw
            state.interceptBrightness(this, brightnessMethod, raw) { resolved ->
                onBeforeApply(resolved)
                appliedBrightnesses += resolved
            }
        }
    }
}
