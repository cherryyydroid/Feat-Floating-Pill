package com.syedarhamraza.dialer.telecom

import com.syedarhamraza.dialer.telecom.FloatingPillRules.OverlayMode
import com.syedarhamraza.dialer.telecom.FloatingPillRules.SpringState
import com.syedarhamraza.dialer.telecom.RefreshRateHelper.ModeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingPillRulesTest {
    @Test
    fun selectsAccessibilityOverlayFirstThenFallsBackToAppOverlay() {
        assertEquals(
            OverlayMode.ACCESSIBILITY_STATUS_BAR,
            FloatingPillRules.selectOverlayMode(
                enabled = true,
                accessibilityServiceActive = true,
                canDrawOverlays = false,
                hasOngoingCall = true,
                hasRingingCall = false,
                callScreenFullScreen = false,
                interactive = true,
                keyguardLocked = false,
            ),
        )
        assertEquals(
            OverlayMode.APP_OVERLAY_BELOW_STATUS_BAR,
            FloatingPillRules.selectOverlayMode(
                enabled = true,
                accessibilityServiceActive = false,
                canDrawOverlays = true,
                hasOngoingCall = true,
                hasRingingCall = false,
                callScreenFullScreen = false,
                interactive = true,
                keyguardLocked = false,
            ),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, false, false, true, false, false, true, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(false, true, true, true, false, false, true, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, true, true, false, false, false, true, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, true, true, true, true, false, true, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, true, true, true, false, true, true, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, true, true, true, false, false, false, false),
        )
        assertEquals(
            OverlayMode.NONE,
            FloatingPillRules.selectOverlayMode(true, true, true, true, false, false, true, true),
        )
    }

    @Test
    fun expandedComponentsAreFiveSeparatePiecesInExactOrder() {
        assertEquals(
            listOf("photo", "info", "mute", "speaker", "end"),
            FloatingPillRules.EXPANDED_COMPONENTS,
        )
        for (widthDp in listOf(360f, 393f, 411f)) {
            val layout = FloatingPillRules.expandedRowLayout(widthDp)
            assertTrue("Expected open gaps > 0 at ${widthDp}dp", layout.gapDp > 0f)
            assertTrue(
                "Expected total width ${layout.totalWidthDp}dp <= ${widthDp}dp",
                layout.totalWidthDp <= widthDp + 0.01f,
            )
            assertTrue("Expected readable info capsule >= 120dp", layout.capsuleWidthDp >= 120f)
        }
    }

    @Test
    fun minimizedPillMatchesRecorderProportionsAndStatusBarAlignment() {
        assertEquals(24f, FloatingPillRules.MIN_PILL_HEIGHT_DP, 0f)
        assertEquals(20f, FloatingPillRules.MIN_PILL_BADGE_DP, 0f)
        assertEquals(78f, FloatingPillRules.MIN_PILL_MIN_DP, 0f)
        assertEquals(104f, FloatingPillRules.MIN_PILL_MAX_DP, 0f)
        assertEquals(0.285f, FloatingPillRules.CLOCK_START_FRACTION, 0f)

        // Vertical centering inside 36dp (108px) status bar for 24dp (72px) pill.
        assertEquals(18, FloatingPillRules.statusBarPillY(statusBarHeightPx = 108, pillHeightPx = 72))
        assertEquals(120, FloatingPillRules.fallbackPillY(statusBarHeightPx = 108, topGapPx = 12))

        // Top-left punch-hole on 1080px screen (ignores bottom/right cutouts).
        val cutouts = listOf(
            intArrayOf(42, 16, 108, 88),
            intArrayOf(900, 16, 980, 88),
            intArrayOf(42, 200, 120, 260),
        )
        assertEquals(108, FloatingPillRules.leftCutoutRightPx(cutouts, statusBarHeightPx = 108, screenWidthPx = 1080))

        // Default X sits at ~28.5% (308px on 1080px) beside the clock and punch-hole.
        val defaultX = FloatingPillRules.statusBarPillX(
            cutoutRightPx = 108,
            clockClearancePx = 192,
            offsetPx = 0,
            screenWidthPx = 1080,
            pillWidthPx = 234,
            edgeMarginPx = 18,
        )
        assertEquals(308, defaultX)

        // Large negative offset never overlaps punch-hole cutout + edge margin.
        val clampedLeft = FloatingPillRules.statusBarPillX(
            cutoutRightPx = 108,
            clockClearancePx = 192,
            offsetPx = -400,
            screenWidthPx = 1080,
            pillWidthPx = 234,
            edgeMarginPx = 18,
        )
        assertEquals(126, clampedLeft)

        // Large positive offset clamps cleanly inside the right edge margin.
        val clampedRight = FloatingPillRules.statusBarPillX(
            cutoutRightPx = 108,
            clockClearancePx = 192,
            offsetPx = 1200,
            screenWidthPx = 1080,
            pillWidthPx = 234,
            edgeMarginPx = 18,
        )
        assertEquals(828, clampedRight)

        assertEquals(-48, FloatingPillRules.clampOffsetDp(-90))
        assertEquals(120, FloatingPillRules.clampOffsetDp(240))
        assertEquals(14, FloatingPillRules.clampOffsetDp(14))
    }

    @Test
    fun formatsTimersAsMmSsAndHms() {
        assertEquals("00:00", FloatingPillRules.formatCallTimer(-500L))
        assertEquals("00:05", FloatingPillRules.formatCallTimer(5_200L))
        assertEquals("01:24", FloatingPillRules.formatCallTimer((60 + 24) * 1000L))
        assertEquals("12:34", FloatingPillRules.formatCallTimer((12 * 60 + 34) * 1000L))
        assertEquals("1:02:03", FloatingPillRules.formatCallTimer((3600 + 2 * 60 + 3) * 1000L))
    }

    @Test
    fun effectsLevelShaderWeightAndTickerPauseRules() {
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("", "", "full"))
        assertEquals("reduced", FloatingPillRules.resolveEffectsLevel(null, null, "reduced"))
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("", "", "unknown"))
        assertEquals("reduced", FloatingPillRules.resolveEffectsLevel("full", "reduced", "full"))
        assertEquals("off", FloatingPillRules.resolveEffectsLevel("off", "full", "full"))
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("full", "full", "reduced"))

        assertEquals(1.0f, FloatingPillRules.shaderEffectsWeight("full"), 0f)
        assertEquals(0.35f, FloatingPillRules.shaderEffectsWeight("reduced"), 0f)
        assertEquals(0.0f, FloatingPillRules.shaderEffectsWeight("off"), 0f)

        assertTrue(FloatingPillRules.shouldRunFluidTicker(true, true, false, "full", true, false))
        assertFalse(FloatingPillRules.shouldRunFluidTicker(false, true, false, "full", true, true))
        assertFalse(FloatingPillRules.shouldRunFluidTicker(true, false, false, "full", true, true))
        assertFalse(FloatingPillRules.shouldRunFluidTicker(true, true, true, "full", true, false))
        assertTrue(FloatingPillRules.shouldRunFluidTicker(true, true, true, "off", false, true))
        assertFalse(FloatingPillRules.shouldRunFluidTicker(true, true, false, "reduced", true, false))
    }

    @Test
    fun springPhysicsConvergesCleanlyAt120HzDelta() {
        val spring = SpringState(0f, 0f, 1f)
        var stillMoving = true
        var frames = 0
        while (stillMoving && frames < 180) {
            stillMoving = spring.step(1f / 120f, stiffness = 480f, damping = 34f)
            frames++
        }
        assertFalse(stillMoving)
        assertEquals(1f, spring.value, 0.002f)
        spring.snapTo(0.25f)
        assertEquals(0.25f, spring.value, 0f)
        assertEquals(0.25f, spring.target, 0f)
        assertEquals(0f, spring.velocity, 0f)
    }

    @Test
    fun refreshRateHelperPicksPeak120HzAndHonorsUserCap() {
        val m60 = ModeSpec(1, 1080, 2412, 60f)
        val m90 = ModeSpec(2, 1080, 2412, 90f)
        val m120 = ModeSpec(3, 1080, 2412, 120f)
        val otherRes144 = ModeSpec(4, 720, 1600, 144f)
        val modes = listOf(m60, m90, m120, otherRes144)

        val peak = RefreshRateHelper.pickPeak(m60, modes, userPeakHz = 0f)
        assertEquals(3, peak.modeId)
        assertEquals(120f, peak.refreshRate, 0.01f)

        val capped = RefreshRateHelper.pickPeak(m120, modes, userPeakHz = 90f)
        assertEquals(2, capped.modeId)
        assertEquals(90f, capped.refreshRate, 0.01f)

        val fallback = RefreshRateHelper.pickPeak(m60, emptyList(), userPeakHz = 0f)
        assertNull(fallback.modeId)
        assertEquals(60f, fallback.refreshRate, 0.01f)
    }
}
