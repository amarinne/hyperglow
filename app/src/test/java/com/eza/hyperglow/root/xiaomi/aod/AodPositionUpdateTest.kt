package com.eza.hyperglow.root.xiaomi.aod

import com.eza.hyperglow.root.aod.*
import com.eza.hyperglow.root.samsung.*
import com.eza.hyperglow.root.xiaomi.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AodPositionUpdateTest {
    @Test
    fun brightLinkageReservesTopClockMorphRegion() {
        assertEquals(AodRenderedClockBounds(0, 935), brightLinkageClockBounds(2670))
    }

    @Test
    fun physicalBrightClockMorphDoesNotDependOnLyricLinkageAcceptance() {
        assertTrue(shouldUseBrightClockMorphGeometry(true, true, false, 2))
        assertTrue(shouldUseBrightClockMorphGeometry(true, false, true, 2))
        assertFalse(shouldUseBrightClockMorphGeometry(true, true, false, 3))
        assertFalse(shouldUseBrightClockMorphGeometry(false, true, true, 2))
    }

    @Test
    fun managedClockBoundsRemainSingleStableGeometryAuthority() {
        assertEquals(
            AodRenderedClockBounds(1463, 2037),
            resolvedAodClockBounds(
                renderedBounds = AodRenderedClockBounds(1851, 2425),
                controlledTop = 1463,
                controlledBottom = 2037,
                measuredTop = 1907,
                measuredBottom = 2350
            )
        )
    }

    @Test
    fun exactPhysicalClockBoundsOverrideDivergedManagedTarget() {
        assertEquals(
            AodRenderedClockBounds(263, 837),
            resolvedAodClockBounds(
                renderedBounds = null,
                controlledTop = 1851,
                controlledBottom = 2425,
                measuredTop = 1851,
                measuredBottom = 2425,
                exactPhysicalBounds = AodRenderedClockBounds(263, 837)
            )
        )
    }

    @Test
    fun exactClockCollisionAuthorityPrefersVisibleSystemUiThenAodTarget() {
        val systemUi = AodRenderedClockBounds(263, 837)
        val aodTarget = AodRenderedClockBounds(1851, 2425)

        assertEquals(systemUi, selectPhysicalAodClockBounds(systemUi, aodTarget))
        assertEquals(aodTarget, selectPhysicalAodClockBounds(null, aodTarget))
        assertEquals(
            aodTarget,
            resolvedAodClockBounds(
                renderedBounds = AodRenderedClockBounds(426, 837),
                controlledTop = aodTarget.top,
                controlledBottom = aodTarget.bottom,
                measuredTop = 426,
                measuredBottom = 837,
                exactPhysicalBounds = selectPhysicalAodClockBounds(null, null)
            )
        )
    }

    @Test
    fun opposingClockCrossfadeUsesManagedTargetBounds() {
        assertEquals(
            AodRenderedClockBounds(1851, 2425),
            resolvedAodClockBounds(
                renderedBounds = AodRenderedClockBounds(426, 837),
                controlledTop = 1851,
                controlledBottom = 2425,
                measuredTop = 426,
                measuredBottom = 2425
            )
        )
    }

    @Test
    fun aodRevealProgressUsesSmoothElapsedTimeCurve() {
        assertEquals(0f, smoothAodRevealProgress(0f), 0.0001f)
        assertEquals(0.5f, smoothAodRevealProgress(0.5f), 0.0001f)
        assertEquals(1f, smoothAodRevealProgress(1f), 0.0001f)
    }

    @Test
    fun settledSnapshotAndLayoutRefreshCannotBypassAodAuthorityOrEligibility() {
        assertTrue(shouldRenderAodSnapshot(true, true, true, true, false))
        assertFalse(shouldRenderAodSnapshot(false, true, true, true, false))
        assertFalse(shouldRenderAodSnapshot(true, true, false, true, false))
        assertFalse(shouldRenderAodSnapshot(true, true, true, false, false))
        assertFalse(shouldRenderAodSnapshot(true, true, true, true, true))
        assertFalse(
            shouldRenderAodSnapshot(
                true,
                true,
                true,
                true,
                false,
                spotifyAuthorized = false
            )
        )
    }

    @Test
    fun positionUpdatesCoalesceToLatestValue() {
        val coalescer = AodPositionUpdateCoalescer()

        assertTrue(coalescer.offer(AodPositionUpdate(3, 2f, 4f, 600)))
        assertFalse(coalescer.offer(AodPositionUpdate(3, 8f, 12f, 580)))
        assertEquals(AodPositionUpdate(3, 8f, 12f, 580), coalescer.drain(3))
        assertNull(coalescer.drain(3))
    }

    @Test
    fun detachedGenerationCancelsPendingUpdate() {
        val coalescer = AodPositionUpdateCoalescer()
        coalescer.offer(AodPositionUpdate(3, 8f, 12f))

        assertNull(coalescer.drain(4))
    }

    @Test
    fun coalescerPreservesPendingStockMotionRevealUntilDrainedOrCancelled() {
        val coalescer = AodPositionUpdateCoalescer()

        assertTrue(
            coalescer.offer(
                AodPositionUpdate(
                    generation = 7,
                    translationX = 0f,
                    translationY = 900f,
                    zone = AodSceneZone.CLOCK_BOTTOM,
                    startStockMotionReveal = true
                )
            )
        )
        assertFalse(
            coalescer.offer(
                AodPositionUpdate(
                    generation = 7,
                    translationX = 4f,
                    translationY = 904f,
                    zone = AodSceneZone.CLOCK_BOTTOM,
                    startStockMotionReveal = false
                )
            )
        )
        val drained = coalescer.drain(7)
        assertTrue(drained?.startStockMotionReveal == true)
        assertEquals(4f, drained?.translationX ?: 0f, 0.0001f)

        coalescer.offer(
            AodPositionUpdate(
                generation = 7,
                translationX = 0f,
                translationY = 100f,
                zone = AodSceneZone.CLOCK_TOP,
                startStockMotionReveal = true
            )
        )
        coalescer.clearPendingReveal()
        assertFalse(coalescer.drain(7)?.startStockMotionReveal == true)
    }

    @Test
    fun horizontalBurnInTranslationMovesAndClampsOverlaySlot() {
        assertEquals(
            AodSurfaceRect(80, 224, 960, 676),
            calculateAodSurfaceRect(1000, 700, 200, 24, 880, 700, 20)
        )
        assertEquals(
            AodSurfaceRect(120, 224, 1000, 676),
            calculateAodSurfaceRect(1000, 700, 200, 24, 880, 700, 500)
        )
    }

    @Test
    fun translatedStockBottomUsesWindowCoordinates() {
        assertEquals(240, stockBottomInRoot(100, 260, 80))
    }

    @Test
    fun laterStockBottomRecomputesVerticalSlot() {
        val before = calculateAodSurfaceRect(1000, 700, 200, 24, 880, 700)
        val after = calculateAodSurfaceRect(1000, 700, 260, 24, 880, 700)

        assertEquals(224, before.top)
        assertEquals(284, after.top)
    }

    @Test
    fun fingerprintBoundaryReservesBottomSafeRegion() {
        assertEquals(
            AodSurfaceRect(60, 224, 940, 526),
            calculateAodSurfaceRect(1000, 700, 200, 24, 880, 700, safeBottom = 550)
        )
    }

    @Test
    fun liveLinkageGeometryExposesFullTopAndBottomClockZones() {
        assertEquals(
            AodClockZoneBounds(100f, 900f, 120, 420, 920, 1220),
            resolveAodClockZoneBounds(
                AodClockGeometry(
                    mode = 3,
                    baseTranslationY = 120f,
                    translationYStep = 100f,
                    viewTop = 20,
                    viewHeight = 300
                )
            )
        )
    }

    @Test
    fun moduleManagedSixZonePatternMovesClockAndLyricsAcrossFullCanvas() {
        val geometry = AodClockGeometry(3, 120f, 100f, 20, 300, 18)
        val first = managedAodClockDecision("six_zone", 0, 0, 200f, geometry)!!
        val second = managedAodClockDecision("six_zone", 1, 0, 200f, geometry)!!

        assertEquals(AodSceneZone.CLOCK_BOTTOM, first.zone)
        assertEquals(18, first.appliedTranslationX)
        assertEquals(900f, first.appliedTranslationY, 0.0001f)
        assertEquals(AodSceneZone.CLOCK_TOP, second.zone)
        assertEquals(-18, second.appliedTranslationX)
        assertEquals(100f, second.appliedTranslationY, 0.0001f)
        assertEquals(
            com.eza.hyperglow.root.surface.PlacementRect(0f, 120f, 1080f, 896f),
            aodSceneSafeCanvas(1080, 2400, first.clockTop, first.lyricTopSafe, 24, first.zone)
        )
    }

    @Test
    fun configuredPatternsHaveBoundedDeterministicCycles() {
        assertEquals(1, aodBurnInPatternSlots("static_top").size)
        assertEquals(1, aodBurnInPatternSlots("static_bottom").size)
        assertEquals(6, aodBurnInPatternSlots("six_zone").size)
        assertEquals(4, aodBurnInPatternSlots("four_corner").size)
        assertEquals(2, aodBurnInPatternSlots("vertical_swap").size)
        val geometry = AodClockGeometry(3, 120f, 100f, 20, 300, 18)
        assertEquals(
            managedAodClockDecision("vertical_swap", 0, 0, 200f, geometry),
            managedAodClockDecision("vertical_swap", 2, 0, 200f, geometry)
        )
        val static = managedAodClockDecision("static_bottom", 0, 0, 200f, geometry)
        val staticTop = managedAodClockDecision("static_top", 0, 0, 200f, geometry)
        assertEquals(static, managedAodClockDecision("static_bottom", 100, 0, 200f, geometry))
        assertEquals(staticTop, managedAodClockDecision("static_top", 100, 0, 200f, geometry))
        assertEquals(AodSceneZone.CLOCK_BOTTOM, static?.zone)
        assertEquals(AodSceneZone.CLOCK_TOP, staticTop?.zone)
        assertEquals(0, static?.appliedTranslationX)
        assertFalse(managedAodPatternRepeats("static_top"))
        assertFalse(managedAodPatternRepeats("static_bottom"))
        assertTrue(managedAodPatternRepeats("six_zone"))
    }

    @Test
    fun stockLinkageInitialPositionIsDeterministicBeforeFirstTranslationCallback() {
        assertEquals(
            AodNaturalTranslation(0, 500f),
            naturalAodTranslation(
                AodClockGeometry(
                    mode = 3,
                    baseTranslationY = 120f,
                    translationYStep = 100f,
                    viewTop = 20,
                    viewHeight = 300,
                    translationXStep = 18
                ),
                moveCurrent = 8
            )
        )
    }

    @Test
    fun standardAodInitialPositionUsesXiaomiGridIndex() {
        assertEquals(
            AodNaturalTranslation(18, 300f),
            naturalAodTranslation(
                AodClockGeometry(
                    mode = 0,
                    baseTranslationY = 120f,
                    translationYStep = 100f,
                    viewTop = 20,
                    viewHeight = 300,
                    translationXStep = 18
                ),
                moveCurrent = 16
            )
        )
    }

    @Test
    fun managedAnchorReappliesWhenXiaomiGeometryChangesAcrossScreenState() {
        val before = managedAodClockDecision(
            "static_bottom",
            0,
            0,
            200f,
            AodClockGeometry(3, 120f, 100f, 20, 300)
        )!!
        val after = managedAodClockDecision(
            "static_bottom",
            0,
            0,
            200f,
            AodClockGeometry(3, 160f, 90f, 40, 360)
        )!!

        assertTrue(managedAodPlacementChanged(before, after))
        assertFalse(managedAodPlacementChanged(after, after.copy(requestedTranslationY = 999f)))
    }

    @Test
    fun xiaomiBurnInMovesTheClockWhileItOwnsThePlacement() {
        val controller = RomController()
        for ((x, y) in listOf(0 to 24f, 6 to 60f, -6 to 90f)) {
            val decision = requireNotNull(AodPositionHook.resolveDecision(controller, x, y)).decision
            assertEquals(x, decision.appliedTranslationX)
            assertEquals(y, decision.appliedTranslationY, 0f)
            assertEquals(310 + y.toInt(), decision.clockTop)
            assertFalse(decision.overridden)
        }
    }

    @Test
    fun failedManagedAdvanceRollsBackOnlyUnchangedAttempt() {
        val attempted = managedAodClockDecision(
            "six_zone",
            2,
            0,
            200f,
            AodClockGeometry(3, 120f, 100f, 20, 300)
        )!!

        assertTrue(shouldRollbackFailedManagedAdvance(2, attempted, 2, attempted))
        assertFalse(shouldRollbackFailedManagedAdvance(3, attempted, 2, attempted))
        assertFalse(
            shouldRollbackFailedManagedAdvance(
                2,
                attempted.copy(appliedTranslationX = attempted.appliedTranslationX + 1),
                2,
                attempted
            )
        )
    }

    @Test
    fun failedStockRestoreClearsOnlyCapturedManagedPlacement() {
        val captured = managedAodClockDecision(
            "static_bottom",
            0,
            0,
            200f,
            AodClockGeometry(3, 120f, 100f, 20, 300)
        )!!

        assertTrue(shouldClearFailedManagedRestore(0, captured, 0, captured))
        assertFalse(
            shouldClearFailedManagedRestore(
                0,
                captured.copy(appliedTranslationY = captured.appliedTranslationY + 1f),
                0,
                captured
            )
        )
        assertFalse(shouldClearFailedManagedRestore(1, captured, 0, captured))
        assertFalse(shouldClearFailedManagedRestore(0, null, 0, captured))
    }

    @Test
    fun clockBottomZoneUsesEntireAlreadyBoundedLyricRegion() {
        assertEquals(1f, aodPlacementMaxHeightFraction(0.42f, AodSceneZone.CLOCK_BOTTOM))
        assertEquals(0.42f, aodPlacementMaxHeightFraction(0.42f, AodSceneZone.CLOCK_TOP))
    }

    @Test
    fun renderedClockPositionOwnsTheFreeSideDuringManagedMotion() {
        assertEquals(
            AodSceneZone.CLOCK_TOP,
            resolveRenderedAodSceneZone(
                AodSceneZone.CLOCK_BOTTOM,
                AodRenderedClockBounds(120, 420),
                rootHeight = 2400,
                margin = 24
            )
        )
        assertEquals(
            AodSceneZone.CLOCK_BOTTOM,
            resolveRenderedAodSceneZone(
                AodSceneZone.CLOCK_TOP,
                AodRenderedClockBounds(1740, 2040),
                rootHeight = 2400,
                margin = 24
            )
        )
        assertEquals(
            AodSceneZone.STOCK,
            resolveRenderedAodSceneZone(
                AodSceneZone.STOCK,
                AodRenderedClockBounds(1740, 2040),
                rootHeight = 2400,
                margin = 24
            )
        )
    }

    @Test
    fun renderedClockNeverOverridesManagedTarget() {
        assertEquals(
            AodRenderedClockBounds(120, 420),
            resolvedAodClockBounds(
                renderedBounds = AodRenderedClockBounds(700, 1100),
                controlledTop = 120,
                controlledBottom = 420,
                measuredTop = 80,
                measuredBottom = 380
            )
        )
        assertEquals(
            AodRenderedClockBounds(120, 420),
            resolvedAodClockBounds(
                renderedBounds = null,
                controlledTop = 120,
                controlledBottom = 420,
                measuredTop = 80,
                measuredBottom = 380
            )
        )
        assertEquals(
            AodRenderedClockBounds(80, 380),
            resolvedAodClockBounds(
                renderedBounds = null,
                controlledTop = 420,
                controlledBottom = 120,
                measuredTop = 80,
                measuredBottom = 380
            )
        )
    }

    @Test
    fun unsupportedWallpaperModePassesThroughWithoutClockMutation() {
        val decision = managedAodClockDecision(
            "six_zone",
            0,
            10,
            50f,
            AodClockGeometry(2, 120f, 100f, 20, 300)
        )

        assertNull(decision)
    }
    @Test
    fun rememberedPhysicalBoundsOutrankTheManagedRequestWhenTheClockCannotBeMeasured() {
        // The physical clock cannot be measured while the panel is dark, and the managed value is
        // where the clock was asked to go rather than where it is. On this device those differ by
        // hundreds of pixels, which put the lyrics at the top of the screen after every re-attach.
        val resolved = resolvedAodClockBounds(
            renderedBounds = null,
            controlledTop = 263,
            controlledBottom = 1266,
            measuredTop = 0,
            measuredBottom = 0,
            exactPhysicalBounds = null,
            rememberedPhysicalBounds = AodRenderedClockBounds(1015, 2019)
        )

        assertEquals(1015, resolved.top)
        assertEquals(2019, resolved.bottom)
    }

    @Test
    fun aLivePhysicalMeasurementStillOutranksTheRememberedOne() {
        val resolved = resolvedAodClockBounds(
            renderedBounds = null,
            controlledTop = 263,
            controlledBottom = 1266,
            measuredTop = 0,
            measuredBottom = 0,
            exactPhysicalBounds = AodRenderedClockBounds(300, 1300),
            rememberedPhysicalBounds = AodRenderedClockBounds(1015, 2019)
        )

        assertEquals(300, resolved.top)
        assertEquals(1300, resolved.bottom)
    }

    @Test
    fun exhaustedManagedRetriesFallBackToStockGeometry() {
        assertTrue(shouldRetryManagedAodPosition(0, 5))
        assertTrue(shouldRetryManagedAodPosition(4, 5))
        assertFalse(shouldRetryManagedAodPosition(5, 5))
        assertFalse(shouldRetryManagedAodPosition(6, 5))
    }

    @Test
    fun latchedManagedFailureStaysOnStockUntilScheduleChanges() {
        assertTrue(shouldAttemptManagedPosition(false, false))
        assertTrue(shouldAttemptManagedPosition(false, true))
        assertFalse(shouldAttemptManagedPosition(true, false))
        assertTrue(shouldAttemptManagedPosition(true, true))
    }

    @Test
    fun topBandClockReservesTheTopSoLyricsUseTheRegionBelow() {
        // A clock measured in the top band resolves as CLOCK_TOP because the free space is below
        // it. Reserving the bottom band instead collapsed the drawable frame to the strip above
        // the clock, which pinned the lyrics under the camera cutout on a device whose stock
        // AOD clock is not at the bottom.
        val reserve = aodStockClockReserve(
            zone = AodSceneZone.CLOCK_TOP,
            rootHeight = 2670,
            clockTop = 562,
            clockBottom = 1372,
            stockContentHidden = false
        )

        assertEquals(AodStockReserve(topPx = 1372, bottomPx = 0), reserve)
    }

    @Test
    fun bottomBandClockKeepsReservingTheBottomBand() {
        assertEquals(
            AodStockReserve(topPx = 0, bottomPx = 1210),
            aodStockClockReserve(
                zone = AodSceneZone.CLOCK_BOTTOM,
                rootHeight = 2670,
                clockTop = 1460,
                clockBottom = 2270,
                stockContentHidden = false
            )
        )
    }

    @Test
    fun unknownZoneKeepsTheHistoricalBottomReservation() {
        assertEquals(
            AodStockReserve(topPx = 0, bottomPx = 2108),
            aodStockClockReserve(
                zone = AodSceneZone.STOCK,
                rootHeight = 2670,
                clockTop = 562,
                clockBottom = 1372,
                stockContentHidden = false
            )
        )
    }

    @Test
    fun measuredClockBandSurvivesReserveResolution() {
        val measured = AodRenderedClockBounds(562, 1372)

        assertEquals(measured, usableAodClockBounds(measured, 2670))
    }

    @Test
    fun aodPluginLoaderIsMatchedByItsApkPathOnly() {
        assertTrue(
            isAodPluginLoader(
                "dalvik.system.PathClassLoader[DexPathList[[zip file " +
                    "\"/data/app/~~abc==/com.samsung.android.app.aodservice-Xy==/base.apk\"],"
            )
        )
        // SystemUI's own views and other SystemUI plugins must not be treated as AOD content.
        assertFalse(isAodPluginLoader("dalvik.system.PathClassLoader[DexPathList[[zip file \"/system/priv-app/SystemUI/SystemUI.apk\"]]]"))
        assertFalse(isAodPluginLoader("java.lang.BootClassLoader@1234"))
        assertFalse(isAodPluginLoader(null))
        assertFalse(isAodPluginLoader(""))
    }

    @Test
    fun pluginOwnedContainerIncludesFrameworkLeafViews() {
        assertTrue(isAodPluginContentView(pluginOwnedAncestor = true, pluginLoaderMatch = false))
        assertTrue(isAodPluginContentView(pluginOwnedAncestor = false, pluginLoaderMatch = true))
        assertFalse(isAodPluginContentView(pluginOwnedAncestor = false, pluginLoaderMatch = false))
    }

    @Test
    fun stockRowsMergeIntoBandsAndTheWidestGapWins() {
        // Cover-display measurements: clock/date, notification icons, battery. Merging joins the
        // clock leaves (a gap smaller than the tolerance) and leaves the rows apart.
        val bands = aodStockContentBands(
            listOf(
                AodRenderedClockBounds(421, 540),
                AodRenderedClockBounds(560, 600),
                AodRenderedClockBounds(600, 700),
                AodRenderedClockBounds(1790, 1830)
            ),
            aodStockBandMergeGapPx(2616)
        )

        assertEquals(
            listOf(
                AodRenderedClockBounds(421, 700),
                AodRenderedClockBounds(1790, 1830)
            ),
            bands
        )
        val gap = aodStockLyricGap(bands, 2616, minHeightPx = 200)
        assertEquals(AodRenderedClockBounds(700, 1790), gap)
        assertEquals(AodStockReserve(topPx = 700, bottomPx = 826), aodStockGapReserve(gap!!, 2616))
    }

    @Test
    fun equalFreeRunsPreferTheRunNearestThePanelCenter() {
        val bands = listOf(
            AodRenderedClockBounds(300, 700),
            AodRenderedClockBounds(1100, 1300),
            AodRenderedClockBounds(1700, 1900)
        )

        assertEquals(
            AodRenderedClockBounds(1300, 1700),
            aodStockLyricGap(bands, 2600, minHeightPx = 300)
        )
    }

    @Test
    fun shortGapStillPlacesLyricsRatherThanNothing() {
        val bands = listOf(
            AodRenderedClockBounds(400, 1200),
            AodRenderedClockBounds(1260, 1400),
            AodRenderedClockBounds(1480, 2500)
        )

        // No interior gap fits a lyric line, so the tallest interior gap is used instead of
        // falling back to a region overlapping stock content.
        assertEquals(
            AodRenderedClockBounds(1400, 1480),
            aodStockLyricGap(bands, 2616, minHeightPx = 400)
        )
    }

    @Test
    fun aSingleStockRowUsesTheTallerEdge() {
        val bands = listOf(AodRenderedClockBounds(1200, 1400))

        // 1400..2616 is taller than 0..1200, so the lower edge is the usable run.
        assertEquals(AodRenderedClockBounds(1400, 2616), aodStockLyricGap(bands, 2616, 0))
        assertEquals(AodRenderedClockBounds(0, 1200), aodStockLyricGap(bands, 2000, 0))
        assertNull(aodStockLyricGap(emptyList(), 2616, 0))
    }

    @Test
    fun compactGapKeepsItsOwnReadabilityFloor() {
        // 96dp at the Fold's density is 288 px, taller than a compact panel's whole free run.
        // The gap's own height bounds the floor so a small cover screen still draws one line.
        assertEquals(288f, aodGapMinimumLyricHeight(288f, 1295f))
        assertEquals(40f, aodGapMinimumLyricHeight(288f, 100f))
        assertEquals(288f, aodGapMinimumLyricHeight(288f, 0f))
    }

    @Test
    fun smallPanelMeasuresItsOwnRowsRatherThanReusingLargeScreenGeometry() {
        // A compact cover panel (the kind a Flip-class device brings) has rows close together:
        // tolerance scales with the panel, so the clock and date merge but the battery stays apart.
        val mergeGap = aodStockBandMergeGapPx(1200)
        val bands = aodStockContentBands(
            listOf(
                AodRenderedClockBounds(200, 300),
                AodRenderedClockBounds(310, 380),
                AodRenderedClockBounds(1050, 1100)
            ),
            mergeGap
        )

        assertEquals(
            listOf(AodRenderedClockBounds(200, 380), AodRenderedClockBounds(1050, 1100)),
            bands
        )
        assertEquals(AodRenderedClockBounds(380, 1050), aodStockLyricGap(bands, 1200, 300))
        // No line fits: the gap is still the free run, never the stock rows.
        assertEquals(AodRenderedClockBounds(380, 1050), aodStockLyricGap(bands, 1200, 900))
    }

    @Test
    fun panelCoveringStockLeafIsABackgroundNotClockContent() {
        assertTrue(isStockAodBackgroundLeaf(1768, 2208, 1768, 2208))
        assertTrue(isStockAodBackgroundLeaf(1700, 2100, 1768, 2208))
        assertTrue(isStockAodBackgroundLeaf(1768, 1868, 1768, 2208))
        assertTrue(isStockAodBackgroundLeaf(1000, 1868, 1768, 2208))
        // The clock row, the date line and the notification strip are not backgrounds.
        assertFalse(isStockAodBackgroundLeaf(700, 200, 1768, 2208))
        assertFalse(isStockAodBackgroundLeaf(1768, 260, 1768, 2208))
        assertFalse(isStockAodBackgroundLeaf(40, 2208, 1768, 2208))
    }

    @Test
    fun samsungExpandedMediaHostIsNotMeasuredAsAStockRowWhenChildless() {
        assertTrue(
            isSamsungAodNonContentResource(
                "com.samsung.android.app.aodservice:id/expand_content_rootview"
            )
        )
        assertFalse(
            isSamsungAodNonContentResource(
                "com.samsung.android.app.aodservice:id/nowbar_card_container"
            )
        )
        assertFalse(isSamsungAodNonContentResource(""))
    }

    @Test
    fun stockBoundsSpanningThePanelFallBackToTheLowerBand() {
        // Samsung's AOD plugin draws through a container whose children cover the panel, so the
        // measured band is the panel: reserving below a clock top of 0 used to collapse the lyric
        // frame to nothing and the AOD lyrics painted no pixels at all.
        val panelWide = usableAodClockBounds(AodRenderedClockBounds(0, 2208), 2208)
        assertEquals(AodRenderedClockBounds(994, 2208), panelWide)
        assertEquals(
            AodStockReserve(topPx = 0, bottomPx = 1214),
            aodStockClockReserve(
                zone = AodSceneZone.CLOCK_BOTTOM,
                rootHeight = 2208,
                clockTop = panelWide.top,
                clockBottom = panelWide.bottom,
                stockContentHidden = false
            )
        )
        // A host that cannot measure its stock content at all reports an empty band.
        assertEquals(
            AodRenderedClockBounds(994, 2208),
            usableAodClockBounds(AodRenderedClockBounds(0, 0), 2208)
        )
    }

    @Test
    fun hiddenStockContentReservesNothingAndDegenerateGeometryStaysInBounds() {
        assertEquals(
            AodStockReserve(topPx = 0, bottomPx = 0),
            aodStockClockReserve(
                zone = AodSceneZone.CLOCK_TOP,
                rootHeight = 2670,
                clockTop = 562,
                clockBottom = 1372,
                stockContentHidden = true
            )
        )
        assertEquals(
            AodStockReserve(topPx = 0, bottomPx = 0),
            aodStockClockReserve(
                zone = AodSceneZone.CLOCK_TOP,
                rootHeight = 0,
                clockTop = 0,
                clockBottom = 0,
                stockContentHidden = false
            )
        )
        // A clock band that covers the panel clamps the reservation to the panel itself, which
        // leaves no drawable frame. Painting nothing beats painting lyrics over the stock clock.
        assertEquals(
            AodStockReserve(topPx = 2670, bottomPx = 0),
            aodStockClockReserve(
                zone = AodSceneZone.CLOCK_TOP,
                rootHeight = 2670,
                clockTop = 4000,
                clockBottom = 9000,
                stockContentHidden = false
            )
        )
    }

    /**
     * Stands in for `AODUpdatePositionController`, whose declared widths are mixed on every
     * surveyed AOD build: `mTranslationY` is an `int`, `mTranslationYStep` a `float`.
     */
    private class RomController {
        @Suppress("unused")
        var mTranslationY: Int = 24

        @Suppress("unused")
        var mTranslationYStep: Float = 1.5f

        @Suppress("unused")
        var mViewTop: Int = 310

        @Suppress("unused")
        var mViewHeight: Int = 400

        @Suppress("unused")
        var mMode: Int = 0

        @Suppress("unused")
        var mTranslationX: Int = 6
    }

    @Test
    fun numericRomFieldReadsDoNotDependOnTheDeclaredWidth() {
        val controller = RomController()
        // SymbolResolver marks every resolved member accessible before handing it over, so the
        // read helper can rely on that rather than doing it per call site.
        fun read(name: String) = readNumericField(
            controller,
            RomController::class.java.getDeclaredField(name).apply { isAccessible = true }
        )

        // The bug this covers: getFloat on this field threw, and the surrounding runCatching turned
        // that into "no clock geometry", so managed position never engaged on any build.
        assertEquals(24f, read("mTranslationY").toFloat(), 0f)
        assertEquals(1.5f, read("mTranslationYStep").toFloat(), 0f)
        assertEquals(310, read("mViewTop").toInt())
    }
}
