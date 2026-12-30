package com.eza.hyperglow.root.xiaomi.lockscreen

import com.eza.hyperglow.customization.SceneCompiler
import com.eza.hyperglow.customization.WidgetSpec
import com.eza.hyperglow.root.projection.LyricSnapshot
import com.eza.hyperglow.root.projection.nextLyricRetentionAnchor
import com.eza.hyperglow.root.projection.pauseLingerRemainingMs
import com.eza.hyperglow.root.surface.PlacementRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockscreenSurfaceControllerTest {
    @Test
    fun creditsUseTheWholeSafeRegionWithoutReservingHiddenMetadata() {
        val profile = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
            .copy(
                lyricLineLimit = 1,
                maxHeightFraction = 0.25f,
                metadataVisible = true,
                widgets = listOf(WidgetSpec("lyrics"), WidgetSpec("metadata", optional = true))
            )
        val credit = LyricSnapshot(
            original = "Written by: Writer One, Writer Two, Writer Three\nProvider\nUploader\nMaker",
            textSizeMode = "credit"
        )
        val safeRegion = PlacementRect(0f, 300f, 400f, 760f)
        val placement = resolveLockscreenScenePlacement(profile, safeRegion, 900, 1f, 1f, credit)
        val lyric = resolveLockscreenScenePlacement(
            profile, safeRegion, 900, 1f, 1f, LyricSnapshot(original = "A timed lyric", lineEndMs = 1000L)
        )

        assertEquals(safeRegion.top, placement.contentRect!!.top, 0f)
        assertEquals(safeRegion.bottom, placement.contentRect.bottom, 0f)
        assertEquals(listOf("lyrics"), placement.visibleWidgets.map { it.type })
        assertTrue(lyric.contentRect!!.height <= 225f)
    }

    @Test
    fun songInfoUsesAvailableHeightWhileTimedLyricsKeepTheirEstimate() {
        val profile = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
            .copy(lyricLineLimit = 1)
        val metadata = "A long song title that needs multiple lines\nArtist One, Artist Two, Artist Three"
        val intro = LyricSnapshot(original = metadata, metadata = metadata)

        assertTrue(estimatedLockscreenSceneHeight(profile, 1f, snapshot = intro).isInfinite())
        assertEquals(
            estimatedLockscreenSceneHeight(profile, 1f),
            estimatedLockscreenSceneHeight(profile, 1f, snapshot = intro.copy(lineEndMs = 1_000L)),
            0f
        )
    }

    @Test
    fun mediaCardMovesByTheLyricHeightEvenWhenAnIntroWouldAskForMore() {
        val base = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
        fun shift(anchor: String, mediaCardTop: Int) = lockscreenMediaCardShift(
            profile = base.copy(anchor = anchor),
            hostHeight = 2670,
            density = 3f,
            fontScale = 1f,
            mediaCardTop = mediaCardTop,
            lyricTop = 800,
            mediaCardGap = 36
        )
        val lyricHeight = estimatedLockscreenSceneHeight(base, 3f).toInt()

        // An intro asks for up to 46% of the screen: 1228 px, which left a card at 1700 px no shift.
        assertEquals(lyricHeight + 36, shift("above_media", mediaCardTop = 1700))
        assertEquals(lyricHeight + 36, shift("below_media", mediaCardTop = 1700))
        // Too little room is still respected.
        assertEquals(0, shift("above_media", mediaCardTop = 850))
        assertEquals(50, shift("below_media", mediaCardTop = 850))
        assertEquals(0, shift("below_media", mediaCardTop = 700))
    }

    @Test
    fun introBelowTheMediaCardKeepsTheLyricHeightSoNotificationsStayPut() {
        val profile = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
        val region = PlacementRect(0f, 1400f, 1200f, 2300f)
        fun height(snapshot: LyricSnapshot, keeps: Boolean) = resolveLockscreenScenePlacement(
            profile, region, 2670, 3f, 1f, snapshot, introKeepsLyricHeight = keeps
        ).contentRect!!.height
        val intro = LyricSnapshot(original = "Title\nArtist", metadata = "Title\nArtist")
        val lyric = LyricSnapshot(original = "A timed lyric", lineEndMs = 1_000L)

        assertTrue(height(intro, keeps = false) > height(lyric, keeps = false))
        assertEquals(height(lyric, keeps = true), height(intro, keeps = true), 0f)
    }

    @Test
    fun introBelowTheMediaCardKeepsReadableCanvasFloorAtOneOrTwoLinesWithCard() {
        val base = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
            .copy(backgroundStyle = "card", metadataVisible = false, secondaryMode = "None")
        val density = 3f
        val region = PlacementRect(0f, 1400f, 1200f, 2300f)
        val intro = LyricSnapshot(
            original = "A Very Long Song Title That Wraps Across Lines\nArtist One, Artist Two",
            metadata = "A Very Long Song Title That Wraps Across Lines\nArtist One, Artist Two"
        )
        val lyric = LyricSnapshot(original = "A timed lyric", lineEndMs = 1_000L)
        val cardInsetPx = CARD_VERTICAL_PADDING_DP * 2f * density

        for (limit in listOf(1, 2)) {
            val profile = base.copy(lyricLineLimit = limit)
            val introHeight = resolveLockscreenScenePlacement(
                profile, region, 2670, density, 1f, intro, introKeepsLyricHeight = true
            ).contentRect!!.height
            val lyricHeight = resolveLockscreenScenePlacement(
                profile, region, 2670, density, 1f, lyric, introKeepsLyricHeight = true
            ).contentRect!!.height

            // Inner lyric canvas keeps at least MIN_HEIGHT_DP (72 dp), preventing 5-8 sp shrink/clip.
            assertEquals(MIN_HEIGHT_DP * density, introHeight - cardInsetPx, 0.5f)
            assertTrue(introHeight > lyricHeight)
            // With media_progress enabled, the progress bar height is preserved on top of the floor.
            val withProgress = profile.copy(
                widgets = listOf(WidgetSpec("lyrics"), WidgetSpec("media_progress", optional = true))
            )
            val progressPx = (PROGRESS_HEIGHT_DP + PROGRESS_GAP_DP) * density
            val introWithProgress = resolveLockscreenScenePlacement(
                withProgress, region, 2670, density, 1f, intro, introKeepsLyricHeight = true
            ).contentRect!!.height
            assertEquals(MIN_HEIGHT_DP * density, introWithProgress - cardInsetPx - progressPx, 0.5f)
        }

        // Default 3-line card and non-card 1-line/2-line layouts already have 72 dp canvas: 0 shift.
        val threeLineIntro = resolveLockscreenScenePlacement(
            base.copy(lyricLineLimit = 3), region, 2670, density, 1f, intro, introKeepsLyricHeight = true
        ).contentRect!!.height
        val threeLineLyric = resolveLockscreenScenePlacement(
            base.copy(lyricLineLimit = 3), region, 2670, density, 1f, lyric, introKeepsLyricHeight = true
        ).contentRect!!.height
        assertEquals(threeLineLyric, threeLineIntro, 0f)

        val noCardOneLine = base.copy(backgroundStyle = "none", lyricLineLimit = 1)
        val noCardIntro = resolveLockscreenScenePlacement(
            noCardOneLine, region, 2670, density, 1f, intro, introKeepsLyricHeight = true
        ).contentRect!!.height
        val noCardLyric = resolveLockscreenScenePlacement(
            noCardOneLine, region, 2670, density, 1f, lyric, introKeepsLyricHeight = true
        ).contentRect!!.height
        assertEquals(noCardLyric, noCardIntro, 0f)

        // Tight free region clamps cleanly instead of dropping the intro.
        val tightRegion = PlacementRect(0f, 1400f, 1200f, 1400f + 90f * density)
        val tightIntro = resolveLockscreenScenePlacement(
            base.copy(lyricLineLimit = 1), tightRegion, 2670, density, 1f, intro, introKeepsLyricHeight = true
        ).contentRect
        assertEquals(90f * density, tightIntro!!.height, 0.5f)
    }

    @Test
    fun refreshIsSkippedOnlyWhenNothingIsShownOrPending() {
        fun needed(
            eligible: Boolean = false,
            hidden: Boolean = true,
            anchorPending: Boolean = false,
            trace: Boolean = false
        ) = needsLockscreenSceneRefresh(eligible, hidden, anchorPending, trace)

        assertFalse(needed())
        assertTrue(needed(eligible = true))
        // The pass that takes the card down and gives the reserved space back.
        assertTrue(needed(hidden = false))
        assertTrue(needed(anchorPending = true))
        assertTrue(needed(trace = true))
    }

    @Test
    fun selectedLineLimitExpandsEstimateAndNoLimitUsesSafeAreaCeiling() {
        val base = SceneCompiler.compile(SceneCompiler.safeDefaultDocument())
            .profiles.getValue(SceneCompiler.SURFACE_LOCKSCREEN)
        val threeLines = estimatedLockscreenSceneHeight(base.copy(lyricLineLimit = 3), 1f)
        val fiveLines = estimatedLockscreenSceneHeight(base.copy(lyricLineLimit = 5), 1f)

        assertTrue(fiveLines > threeLines)
        assertTrue(estimatedLockscreenSceneHeight(base.copy(lyricLineLimit = 0), 1f).isInfinite())
    }

    @Test
    fun lockscreenKeepAwakeRequiresActiveVisiblePlayback() {
        assertTrue(shouldKeepLockscreenAwake(true, true, false, true, 1f))
        assertFalse(shouldKeepLockscreenAwake(false, true, false, true, 1f))
        assertFalse(shouldKeepLockscreenAwake(true, false, false, true, 1f))
        assertFalse(shouldKeepLockscreenAwake(true, true, true, true, 1f))
        assertFalse(shouldKeepLockscreenAwake(true, true, false, false, 1f))
        assertFalse(shouldKeepLockscreenAwake(true, true, false, true, 0f))
    }

    @Test
    fun refreshGateCoalescesUntilFrameConsumesRequest() {
        val gate = LatestFrameRequestGate()

        assertTrue(gate.request())
        assertFalse(gate.request())
        assertTrue(gate.consume())
        assertFalse(gate.consume())
        assertTrue(gate.request())
        gate.cancel()
        assertFalse(gate.consume())
    }

    @Test
    fun notificationMotionTrackerSignalsOnlyChangedFingerprints() {
        val tracker = LockscreenMotionChangeTracker()

        assertFalse(tracker.update(10L))
        assertFalse(tracker.update(10L))
        assertTrue(tracker.update(11L))
        tracker.clear()
        assertFalse(tracker.update(11L))
    }

    @Test
    fun notificationGeometryDeadBandKeepsSmallAnimationJitter() {
        val last = LockscreenNotificationBounds(100, 400)
        val current = LockscreenNotificationBounds(105, 404)

        assertEquals(last, stabilizeNotificationBounds(current, last, deadBandPx = 8))
        assertEquals(
            LockscreenNotificationBounds(109, 404),
            stabilizeNotificationBounds(LockscreenNotificationBounds(109, 404), last, 8)
        )
        assertEquals(current, stabilizeNotificationBounds(current, null, 8))
        assertEquals(null, stabilizeNotificationBounds(null, last, 8))
    }

    @Test
    fun identicalFrameGeometryDoesNotRequestAnotherLayoutPass() {
        assertFalse(frameLayoutGeometryChanged(100, 80, 12, 20, 100, 80, 12, 20))
        assertTrue(frameLayoutGeometryChanged(100, 80, 12, 20, 100, 81, 12, 20))
    }

    @Test
    fun reverseAnchorWaitsForMinimumDelayAndQuietGeometry() {
        val gate = LockscreenAnchorStabilityGate(48L, 32L, 240L)
        val initial = LockscreenSceneRect(44, 1420, 1156, 1900)
        val settled = LockscreenSceneRect(44, 1204, 1156, 1684)

        gate.start(1_000L, expectedRect = null)
        assertFalse(gate.observe(initial, 1_000L))
        assertFalse(gate.observe(initial, 1_047L))
        assertFalse(gate.observe(settled, 1_048L))
        assertFalse(gate.observe(settled, 1_079L))
        assertTrue(gate.observe(settled, 1_080L))
    }

    @Test
    fun reverseAnchorRejectsTransientLowerRectUntilPreAodRectReturns() {
        val gate = LockscreenAnchorStabilityGate(48L, 32L, 240L)
        val expected = LockscreenSceneRect(44, 1204, 1156, 1684)
        val transient = LockscreenSceneRect(44, 1420, 1156, 1900)

        gate.start(1_000L, expected)
        assertFalse(gate.observe(transient, 1_048L))
        assertFalse(gate.observe(transient, 1_239L))
        assertTrue(gate.observe(expected, 1_240L))
    }

    @Test
    fun reverseAnchorWithoutHistoryUsesBoundedFallbackBeforeCoordinatorTimeout() {
        val gate = LockscreenAnchorStabilityGate(48L, 32L, 240L)
        val first = LockscreenSceneRect(44, 1420, 1156, 1900)
        val changing = LockscreenSceneRect(44, 1380, 1156, 1860)

        gate.start(1_000L, expectedRect = null)
        assertFalse(gate.observe(first, 1_048L))
        assertTrue(gate.observe(changing, 1_240L))
    }

    @Test
    fun settledRectTrackerPreservesLastQuietLockscreenGeometry() {
        val tracker = LockscreenSettledRectTracker(96L)
        val settled = LockscreenSceneRect(44, 1204, 1156, 1684)
        val transient = LockscreenSceneRect(44, 1420, 1156, 1900)

        tracker.observe(settled, 1_000L)
        assertEquals(settled, tracker.settledRect(1_096L))
        tracker.observe(transient, 1_100L)
        assertEquals(settled, tracker.settledRect(1_150L))
    }

    @Test
    fun sceneStartsBelowClockAndReservesBottomArea() {
        assertEquals(
            LockscreenSceneRect(60, 316, 940, 780),
            calculateLockscreenSceneRect(1000, 900, 300, 16, 120, 880)
        )
    }

    @Test
    fun notificationCollisionShrinksSceneBeforeOverlap() {
        assertEquals(
            LockscreenSceneRect(60, 316, 940, 484),
            calculateLockscreenSceneRect(1000, 900, 300, 16, 120, 880, 500)
        )
    }

    @Test
    fun notificationAboveLyricRegionFailsClosed() {
        assertEquals(
            LockscreenSceneRect(60, 316, 940, 316),
            calculateLockscreenSceneRect(1000, 900, 300, 16, 120, 880, 250)
        )
    }

    @Test
    fun notificationCollisionUsesVisibleContentInsteadOfFullscreenStackContainer() {
        val candidates = listOf(
            LockscreenNotificationCandidate(
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout",
                0
            ),
            LockscreenNotificationCandidate(
                "com.android.systemui.statusbar.notification.row.ExpandableNotificationRow",
                900,
                1200
            ),
            LockscreenNotificationCandidate(
                "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaHeaderView",
                720,
                860
            )
        )

        assertEquals(720, topmostLockscreenNotificationTop(candidates, 2670))
        assertEquals(
            LockscreenNotificationBounds(720, 1200),
            lockscreenNotificationBounds(candidates, 2670)
        )
    }

    @Test
    fun notificationLayoutChoosesLargerFreeRegionBelowMediaContent() {
        assertEquals(
            com.eza.hyperglow.root.surface.PlacementRect(0f, 1350f, 1200f, 2310f),
            largestLockscreenFreeRegion(
                rootWidth = 1200,
                rootHeight = 2670,
                clockBottom = 578,
                margin = 50,
                bottomReserve = 360,
                notificationBounds = LockscreenNotificationBounds(955, 1300)
            )
        )
    }

    @Test
    fun safeCardLayoutUsesRemainingRegionAfterNotifications() {
        assertEquals(
            com.eza.hyperglow.root.surface.PlacementRect(0f, 1325f, 1200f, 2310f),
            lockscreenCardRegionAfterNotifications(
                rootWidth = 1200,
                rootHeight = 2670,
                clockBottom = 578,
                topMargin = 50,
                notificationGap = 25,
                bottomReserve = 360,
                notificationBounds = LockscreenNotificationBounds(955, 1300)
            )
        )
    }

    @Test
    fun safeCardLayoutWithoutNotificationsStartsBelowClock() {
        assertEquals(
            com.eza.hyperglow.root.surface.PlacementRect(0f, 628f, 1200f, 2310f),
            lockscreenCardRegionAfterNotifications(
                rootWidth = 1200,
                rootHeight = 2670,
                clockBottom = 578,
                topMargin = 50,
                notificationGap = 25,
                bottomReserve = 360,
                notificationBounds = null
            )
        )
    }

    @Test
    fun notificationBoundsCarryNativeCardWidthForLyricOutline() {
        assertEquals(
            LockscreenNotificationBounds(900, 1300, 42, 1158),
            lockscreenNotificationBounds(
                listOf(
                    LockscreenNotificationCandidate(
                        "com.android.systemui.statusbar.notification.mediacontrol.MiuiMediaHeaderView",
                        top = 900,
                        bottom = 1300,
                        left = 42,
                        right = 1158
                    )
                ),
                hostHeight = 2670
            )
        )
    }

    @Test
    fun notificationLayoutUsesActualHeightInsteadOfExpandedLayoutHeight() {
        assertEquals(
            LockscreenNotificationCandidate(
                className = "ExpandableNotificationRow",
                top = 1213,
                bottom = 1389,
                left = 44,
                right = 1156
            ),
            lockscreenNotificationCandidateFromLayout(
                className = "ExpandableNotificationRow",
                stackLeft = 0,
                stackTop = 0,
                childX = 44f,
                childY = 1213f,
                layoutWidth = 1112,
                layoutHeight = 404,
                actualHeight = 176,
                clipTopAmount = 0,
                clipBottomAmount = 0,
                clipBounds = LockscreenNotificationClipBounds(0, 0, 1112, 176)
            )
        )
    }

    @Test
    fun mediaAndNotificationUnionEndsAtActualVisibleBottom() {
        val media = lockscreenNotificationCandidateFromLayout(
            "MiuiMediaHeaderView", 0, 0, 44f, 597f,
            1112, 582, 582, 0, 0,
            LockscreenNotificationClipBounds(0, 0, 1112, 582)
        )!!
        val notification = lockscreenNotificationCandidateFromLayout(
            "ExpandableNotificationRow", 0, 0, 44f, 1213f,
            1112, 404, 176, 0, 0,
            LockscreenNotificationClipBounds(0, 0, 1112, 176)
        )!!

        assertEquals(
            LockscreenNotificationBounds(597, 1389, 44, 1156),
            lockscreenNotificationBounds(listOf(media, notification), 2670)
        )
    }

    @Test
    fun notificationClipAmountsLimitVisibleLayoutState() {
        assertEquals(
            LockscreenNotificationCandidate("ExpandableNotificationRow", 1020, 1170, 60, 1140),
            lockscreenNotificationCandidateFromLayout(
                "ExpandableNotificationRow", 0, 0, 40f, 1000f,
                1120, 300, 200, 20, 30,
                LockscreenNotificationClipBounds(20, 10, 1100, 180)
            )
        )
    }

    @Test
    fun invisibleNotificationChildrenAreReservedOnlyDuringLinkage() {
        assertFalse(shouldIncludeLockscreenNotificationChild(4, 0f, linkageActive = false))
        assertTrue(shouldIncludeLockscreenNotificationChild(4, 0f, linkageActive = true))
        assertTrue(shouldIncludeLockscreenNotificationChild(0, 1f, linkageActive = false))
        assertFalse(shouldIncludeLockscreenNotificationChild(8, 1f, linkageActive = true))
    }

    @Test
    fun cachedNotificationBoundsPersistWhileNotificationStateRemainsActive() {
        val valid = LockscreenNotificationBounds(955, 1300)

        assertEquals(
            LockscreenNotificationGeometry(valid, valid),
            resolveLockscreenNotificationGeometry(true, null, valid, 2670)
        )
    }

    @Test
    fun inactiveNotificationStateClearsCachedBoundsImmediately() {
        val valid = LockscreenNotificationBounds(955, 1300)

        assertEquals(
            LockscreenNotificationGeometry(null, null),
            resolveLockscreenNotificationGeometry(false, null, valid, 2670)
        )
    }

    @Test
    fun activeNotificationStateWithoutCachedBoundsFailsClosed() {
        assertEquals(
            LockscreenNotificationGeometry(
                effectiveBounds = LockscreenNotificationBounds(0, 2670),
                cachedBounds = null
            ),
            resolveLockscreenNotificationGeometry(true, null, null, 2670)
        )
    }

    @Test
    fun changedValidNotificationBoundsReplaceCachedBounds() {
        val cached = LockscreenNotificationBounds(955, 1300)
        val current = LockscreenNotificationBounds(893, 1380, 127, 1073)

        assertEquals(
            LockscreenNotificationGeometry(current, current),
            resolveLockscreenNotificationGeometry(true, current, cached, 2670)
        )
    }

    @Test
    fun clockBottomPrefersXiaomiAnchorAndUsesDeepestFallbackOnlyWhenMissing() {
        assertEquals(
            578,
            preferredLockscreenClockBottom(2670, preferred = 578, fallbacks = listOf(837, 994))
        )
        assertEquals(
            837,
            preferredLockscreenClockBottom(2670, preferred = 0, fallbacks = listOf(720, 837))
        )
        assertEquals(837, maximumLockscreenClockBottom(2670, listOf(578, 837, 720)))
        assertEquals(2670, maximumLockscreenClockBottom(2670, listOf(578, 3000)))
        assertEquals(0, maximumLockscreenClockBottom(2670, emptyList()))
    }

    @Test
    fun fullScreenCustomClockCandidateIsRejectedBeforeBottomSelection() {
        assertEquals(0, validLockscreenClockBottomCandidate(0, 2670))
        assertEquals(0, validLockscreenClockBottomCandidate(-10, 2670))
        assertEquals(0, validLockscreenClockBottomCandidate(2670, 2670))
        assertEquals(0, validLockscreenClockBottomCandidate(2800, 2670))
        assertEquals(612, validLockscreenClockBottomCandidate(612, 2670))
        assertEquals(
            612,
            preferredLockscreenClockBottom(
                hostHeight = 2670,
                preferred = validLockscreenClockBottomCandidate(2670, 2670),
                fallbacks = listOf(
                    validLockscreenClockBottomCandidate(2670, 2670),
                    validLockscreenClockBottomCandidate(612, 2670)
                )
            )
        )
    }

    @Test
    fun hiddenNotificationStackDoesNotTriggerFailClosedOcclusion() {
        assertTrue(shouldUseLockscreenNotificationGeometry(hasNotification = true, stackShown = true))
        assertFalse(shouldUseLockscreenNotificationGeometry(hasNotification = true, stackShown = false))
        assertFalse(shouldUseLockscreenNotificationGeometry(hasNotification = false, stackShown = true))
        assertEquals(
            LockscreenNotificationGeometry(null, null),
            resolveLockscreenNotificationGeometry(
                hasNotification = shouldUseLockscreenNotificationGeometry(true, stackShown = false),
                current = null,
                lastValid = LockscreenNotificationBounds(955, 1300),
                hostHeight = 2670
            )
        )
    }

    @Test
    fun aboveMediaPlanCarvesAroundNotificationsAndFallsBackBelowWhenSqueezed() {
        val clean = planAboveMediaRegions(
            rootWidth = 1080,
            clockBottom = 500,
            topMargin = 32,
            mediaCardTop = 1200,
            mediaCardGap = 24,
            notificationGap = 16,
            notificationBounds = null
        )
        assertFalse(clean.notificationAdjusted)
        assertEquals(1, clean.regions.size)
        assertEquals(532f, clean.regions.single().top, 0.01f)
        assertEquals(1176f, clean.regions.single().bottom, 0.01f)

        val split = planAboveMediaRegions(
            rootWidth = 1080,
            clockBottom = 500,
            topMargin = 32,
            mediaCardTop = 1200,
            mediaCardGap = 24,
            notificationGap = 16,
            notificationBounds = LockscreenNotificationBounds(700, 900, left = 40, right = 1040)
        )
        assertTrue(split.notificationAdjusted)
        assertEquals(2, split.regions.size)

        val fallback = belowMediaFallbackRegion(
            rootWidth = 1080,
            rootHeight = 2400,
            mediaCardTop = 550,
            mediaCardBottom = 1000,
            notificationGap = 16,
            bottomReserve = 240,
            notificationBounds = LockscreenNotificationBounds(600, 1200, left = 40, right = 1040)
        )
        assertEquals(1216f, fallback?.top ?: -1f, 0.01f)
        assertEquals(2160f, fallback?.bottom ?: -1f, 0.01f)
    }

    @Test
    fun unknownNotificationContentDoesNotBypassFailClosedCaller() {
        val candidates = listOf(
            LockscreenNotificationCandidate("android.view.View", 500),
            LockscreenNotificationCandidate("unknown.CustomNotification", 600)
        )

        assertEquals(null, topmostLockscreenNotificationTop(candidates, 2670))
        assertTrue(
            isLockscreenNotificationContentClass(
                "com.android.systemui.statusbar.notification.zen.ZenModeView"
            )
        )
    }

    @Test
    fun impossibleGeometryFailsAsZeroHeight() {
        assertEquals(
            LockscreenSceneRect(60, 896, 940, 896),
            calculateLockscreenSceneRect(1000, 900, 880, 16, 20, 880)
        )
    }

    @Test
    fun visibilityRequiresEverySecurityAndCapabilityGate() {
        val allowed = LockscreenVisibilityInputs(
            featureEnabled = true,
            supported = true,
            defaultTheme = true,
            primaryDisplay = true,
            keyguardShowing = true,
            bouncerShowing = false,
            freshSnapshot = true,
            usableArea = true
        )

        assertTrue(shouldShowLockscreen(allowed))
        assertTrue(shouldShowLockscreen(allowed.copy(defaultTheme = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(featureEnabled = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(supported = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(primaryDisplay = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(keyguardShowing = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(bouncerShowing = true)))
        assertFalse(shouldShowLockscreen(allowed.copy(freshSnapshot = false)))
        assertFalse(shouldShowLockscreen(allowed.copy(usableArea = false)))
    }

    @Test
    fun snapshotEligibilityRejectsDisabledDemoFailedAndStaleStates() {
        val snapshot = com.eza.hyperglow.root.projection.LyricSnapshot(
            revision = 1,
            trackGeneration = 1,
            updatedAtElapsedMs = 1_000,
            visible = true,
            playbackActive = true,
            lockscreenEnabled = true,
            original = "line"
        )

        assertTrue(shouldRenderLockscreenSnapshot(snapshot, true, false, 2_000))
        assertFalse(shouldRenderLockscreenSnapshot(snapshot, false, false, 2_000))
        assertFalse(shouldRenderLockscreenSnapshot(snapshot, true, true, 2_000))
        assertFalse(
            shouldRenderLockscreenSnapshot(
                snapshot.copy(metadata = "AOD DEMO · layout"),
                true,
                false,
                2_000
            )
        )
        assertFalse(shouldRenderLockscreenSnapshot(snapshot, true, false, 6_001))
    }

    @Test
    fun pausedSnapshotFreezesAtProjectedPositionAndReleasesKeepAlive() {
        val snapshot = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            durationMs = 20_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1.25f,
            keepAlive = true,
            original = "line"
        )

        val frozen = freezeLockscreenSnapshot(snapshot, 3_000L)

        assertEquals(6_500L, frozen.positionMs)
        assertEquals(3_000L, frozen.sampledAtElapsedMs)
        assertEquals(0f, frozen.speed)
        assertFalse(frozen.keepAlive)
        assertTrue(frozen.visible)
    }

    @Test
    fun lockscreenSnapshotLifetimeFollowsStockMediaPlayerPresence() {
        val live = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            playbackActive = true,
            original = "live"
        )
        val hidden = live.copy(visible = false)
        val retained = live.copy(original = "paused", speed = 0f)

        assertEquals(live, resolveLockscreenMediaSnapshot(live, retained, true))
        assertEquals(retained, resolveLockscreenMediaSnapshot(hidden, retained, true))
        assertEquals(null, resolveLockscreenMediaSnapshot(live, retained, false))
        assertEquals(null, resolveLockscreenMediaSnapshot(hidden, retained, false))
        assertEquals(
            live,
            resolveLockscreenMediaSnapshot(
                live,
                retained,
                mediaPlayerPresent = false,
                transitionSourceActive = true
            )
        )
        assertEquals(
            retained,
            resolveLockscreenMediaSnapshot(
                hidden,
                retained,
                mediaPlayerPresent = false,
                transitionSourceActive = true
            )
        )
    }

    @Test
    fun repeatedHiddenReplayKeepsFrozenPausedSnapshot() {
        val live = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            durationMs = 20_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val hidden = live.copy(
            visible = false,
            playbackActive = false,
            pauseRetentionEligible = true,
            updatedAtElapsedMs = 3_000L
        )
        val first = retainedLockscreenSnapshotAfterUpdate(hidden, live, null, null, 3_000L, 10_000L)!!
        val replayed = retainedLockscreenSnapshotAfterUpdate(hidden, live, first, null, 8_000L, 10_000L)

        assertEquals(first, replayed)
        assertEquals(6_000L, replayed!!.positionMs)
        assertEquals(0f, replayed.speed)
        assertEquals(
            null,
            retainedLockscreenSnapshotAfterUpdate(hidden, live, null, null, 13_000L, 10_000L)
        )
    }

    @Test
    fun nonSpotifyAndExpiredPauseSnapshotsDoNotRender() {
        val live = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            lockscreenEnabled = true,
            updatedAtElapsedMs = 1_000L,
            original = "line"
        )
        val paused = live.copy(
            playbackActive = false,
            pauseRetentionEligible = true,
            speed = 0f
        )

        assertFalse(shouldRenderLockscreenSnapshot(live, true, false, 2_000L))
        assertTrue(shouldRenderLockscreenSnapshot(paused, true, false, 2_000L))
        assertEquals(
            null,
            retainedLockscreenSnapshotAfterUpdate(
                paused.copy(visible = false),
                live.copy(playbackActive = true),
                null,
                null,
                3_000L,
                0L
            )
        )
    }

    @Test
    fun confirmedPauseRetentionAnchorsToThePauseEdgeNotThePrecedingGap() {
        // An ordinary Spotify pause is published as a still-playing transport gap first, and only
        // becomes pause retention when the producer is still non-playing after the 5-second
        // confirmation window. The configured window is measured from that confirmation, so the
        // gap card must not be reused as the pause card.
        val live = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            playbackActive = true,
            durationMs = 300_000L,
            positionMs = 4_000L,
            sampledAtElapsedMs = 1_000L,
            speed = 1f,
            original = "line"
        )
        val gapAt = 2_000L
        val confirmAt = 7_000L
        val gap = live.copy(visible = false, playbackActive = true, updatedAtElapsedMs = gapAt)
        val gapAnchor = nextLyricRetentionAnchor(gap, null, gapAt)!!
        val gapCard = retainedLockscreenSnapshotAfterUpdate(
            gap,
            live,
            null,
            gapAnchor,
            gapAt,
            30_000L
        )!!

        assertEquals(gapAt, gapCard.sampledAtElapsedMs)
        assertFalse(gapCard.pauseRetentionEligible)

        val pause = gap.copy(
            playbackActive = false,
            pauseRetentionEligible = true,
            updatedAtElapsedMs = confirmAt
        )
        val pauseAnchor = nextLyricRetentionAnchor(pause, gapAnchor, confirmAt)!!
        val pauseCard = retainedLockscreenSnapshotAfterUpdate(
            pause,
            live,
            gapCard,
            pauseAnchor,
            confirmAt,
            30_000L
        )

        assertEquals(confirmAt, pauseCard?.sampledAtElapsedMs)
        assertTrue(pauseCard!!.pauseRetentionEligible)
        assertEquals(
            30_000L,
            pauseLingerRemainingMs(pauseCard.sampledAtElapsedMs, 30_000L, confirmAt)
        )
    }

    @Test
    fun pauseLingerClockOnlyGovernsThePauseRetentionEpisode() {
        val gapCard = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            playbackActive = true,
            pauseRetentionEligible = false,
            sampledAtElapsedMs = 2_000L,
            original = "line"
        )
        val pauseCard = gapCard.copy(
            playbackActive = false,
            pauseRetentionEligible = true,
            sampledAtElapsedMs = 7_000L
        )

        // A transport-gap card is bounded by the gap's own 30-second bound, never by this clock.
        assertEquals(null, lockscreenPauseLingerRemainingMs(gapCard, 5_000L, 12_000L))
        assertEquals(null, lockscreenPauseLingerRemainingMs(gapCard, -1L, 12_000L))
        // The pause episode runs the configured window from its own edge.
        assertEquals(5_000L, lockscreenPauseLingerRemainingMs(pauseCard, 10_000L, 12_000L))
        assertEquals(null, lockscreenPauseLingerRemainingMs(pauseCard, 5_000L, 12_000L))
        assertEquals(Long.MAX_VALUE, lockscreenPauseLingerRemainingMs(pauseCard, -1L, 12_000L))
        assertEquals(null, lockscreenPauseLingerRemainingMs(null, 5_000L, 12_000L))
    }

    @Test
    fun sameHostAttachIsIdempotentAndInsertionStaysBehindNativeChildren() {
        val host = Any()

        assertTrue(shouldReuseLockscreenHost(host, host, true))
        assertFalse(shouldReuseLockscreenHost(host, Any(), true))
        assertFalse(shouldReuseLockscreenHost(host, host, false))
        assertEquals(0, LOCKSCREEN_INSERTION_INDEX)
    }

    @Test
    fun fullScreenAodFollowsTheAodSwitchInsteadOfTheLockscreenSwitch() {
        val aodOnly = com.eza.hyperglow.root.projection.LyricSnapshot(
            visible = true,
            playbackActive = true,
            updatedAtElapsedMs = 1_000L,
            aodEnabled = true,
            lockscreenEnabled = false,
            original = "line"
        )
        val lockscreenOnly = aodOnly.copy(aodEnabled = false, lockscreenEnabled = true)

        assertFalse(shouldRenderLockscreenSnapshot(aodOnly, true, false, 2_000L))
        assertTrue(shouldRenderLockscreenSnapshot(aodOnly, true, false, 2_000L, dozeDelegated = true))
        assertTrue(shouldRenderLockscreenSnapshot(lockscreenOnly, true, false, 2_000L))
        assertFalse(
            shouldRenderLockscreenSnapshot(lockscreenOnly, true, false, 2_000L, dozeDelegated = true)
        )
    }

    @Test
    fun dozeDrawLeaseIsHeldOnlyForPlayingKeepaliveLyricsInFullScreenAod() {
        assertTrue(shouldHoldDozeDrawLease(true, true, true, true))
        assertFalse(shouldHoldDozeDrawLease(false, true, true, true))
        assertFalse(shouldHoldDozeDrawLease(true, false, true, true))
        assertFalse(shouldHoldDozeDrawLease(true, true, false, true))
        assertFalse(shouldHoldDozeDrawLease(true, true, true, false))
    }

    @Test
    fun dozingCardAppearsAtOnceInsteadOfFadingFromZero() {
        assertTrue(shouldAnimateLockscreenReveal(false, false, dozeDelegated = false))
        assertFalse(shouldAnimateLockscreenReveal(false, false, dozeDelegated = true))
        assertFalse(shouldAnimateLockscreenReveal(true, false, dozeDelegated = false))
        assertFalse(shouldAnimateLockscreenReveal(false, true, dozeDelegated = false))
    }

    @Test
    fun dozeEdgeWithdrawsAFrameTheThrottledChoreographerNeverRan() {
        val frames = mutableListOf<Runnable>()
        val handler = mutableListOf<Runnable>()
        var refreshes = 0
        val scheduler = LockscreenRefreshScheduler(
            postFrame = { frames.add(it) },
            postHandler = { handler.add(it) },
            cancelPosted = { frames.remove(it); handler.remove(it) },
            refresh = { refreshes++ }
        )

        scheduler.request(dozing = false)
        assertEquals(1, frames.size)
        scheduler.refreshNow()
        assertEquals(1, refreshes)
        assertTrue(frames.isEmpty())

        // With the frame still pending, this request was swallowed for the whole doze.
        scheduler.request(dozing = true)
        assertEquals(1, handler.size)
        handler.removeAt(0).run()
        assertEquals(2, refreshes)
    }

    @Test
    fun refreshFallsBackToTheHandlerWithoutAnAttachedView() {
        val handler = mutableListOf<Runnable>()
        val scheduler = LockscreenRefreshScheduler({ false }, { handler.add(it) }, {}, {})
        scheduler.request(dozing = false)
        scheduler.request(dozing = false)
        assertEquals(1, handler.size)
    }
}
