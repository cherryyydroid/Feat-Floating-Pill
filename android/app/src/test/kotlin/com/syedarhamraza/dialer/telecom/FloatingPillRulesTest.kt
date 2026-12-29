package com.syedarhamraza.dialer.telecom

import com.syedarhamraza.dialer.telecom.FloatingPillRules.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingPillRulesTest {
    @Test
    fun effectsLevelHonorsAnyReductionAndFallsBackToDeviceTier() {
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("", "", "full"))
        assertEquals("reduced", FloatingPillRules.resolveEffectsLevel(null, null, "reduced"))
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("", "", "unknown"))
        assertEquals("reduced", FloatingPillRules.resolveEffectsLevel("full", "reduced", "full"))
        assertEquals("off", FloatingPillRules.resolveEffectsLevel("off", "full", "full"))
        assertEquals("off", FloatingPillRules.resolveEffectsLevel("reduced", "off", "full"))
        assertEquals("full", FloatingPillRules.resolveEffectsLevel("full", "full", "reduced"))
    }

    @Test
    fun glassLooksMatchDialerPresets() {
        val classic = FloatingPillRules.resolveGlassLook("classic")
        val soft = FloatingPillRules.resolveGlassLook("soft")
        val bold = FloatingPillRules.resolveGlassLook("bold")
        assertEquals(1.0f, classic.opacity, 0f)
        assertEquals(2.0f, soft.strength, 0f)
        assertEquals(3.0f, bold.strength, 0f)
        assertEquals(2.0f, bold.lipDp, 0f)
        assertEquals(soft, FloatingPillRules.resolveGlassLook("other"))
    }

    @Test
    fun visibilityRequiresEnabledPermissionOngoingAndMinimizedScreen() {
        assertTrue(
            FloatingPillRules.shouldShowPill(
                enabled = true,
                overlayAllowed = true,
                hasOngoingCall = true,
                hasRingingCall = false,
                callScreenFullScreen = false,
                interactive = true,
                keyguardLocked = false,
            ),
        )
        assertFalse(FloatingPillRules.shouldShowPill(false, true, true, false, false, true, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, false, true, false, false, true, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, true, false, false, false, true, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, true, true, true, false, true, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, true, true, false, true, true, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, true, true, false, false, false, false))
        assertFalse(FloatingPillRules.shouldShowPill(true, true, true, false, false, true, true))
    }

    @Test
    fun formatsTimersAndAlignsNextTick() {
        assertEquals("0:00", FloatingPillRules.formatCallTimer(-500L))
        assertEquals("0:05", FloatingPillRules.formatCallTimer(5_200L))
        assertEquals("12:34", FloatingPillRules.formatCallTimer((12 * 60 + 34) * 1000L))
        assertEquals("1:02:03", FloatingPillRules.formatCallTimer((3600 + 2 * 60 + 3) * 1000L))
        assertEquals(750L, FloatingPillRules.nextTickDelayMs(250L))
        assertEquals(100L, FloatingPillRules.nextTickDelayMs(980L))
    }

    @Test
    fun snapsToNearestEdgeOrRespectsFlingVelocity() {
        assertEquals(Side.LEFT, FloatingPillRules.snapSide(centerX = 200f, screenWidth = 1080, velocityX = 0f, flingThresholdPx = 500f))
        assertEquals(Side.RIGHT, FloatingPillRules.snapSide(centerX = 800f, screenWidth = 1080, velocityX = 0f, flingThresholdPx = 500f))
        assertEquals(Side.RIGHT, FloatingPillRules.snapSide(centerX = 200f, screenWidth = 1080, velocityX = 900f, flingThresholdPx = 500f))
        assertEquals(Side.LEFT, FloatingPillRules.snapSide(centerX = 900f, screenWidth = 1080, velocityX = -900f, flingThresholdPx = 500f))

        assertEquals(24, FloatingPillRules.snappedX(Side.LEFT, screenWidth = 1080, viewWidth = 300, marginPx = 24))
        assertEquals(756, FloatingPillRules.snappedX(Side.RIGHT, screenWidth = 1080, viewWidth = 300, marginPx = 24))
    }

    @Test
    fun clampsPositionAndCentersExpandedCardWithinSafeBounds() {
        val minY = 100
        val maxY = 1900
        val ratio = FloatingPillRules.ratioFromY(1000, minY, maxY)
        assertEquals(1000, FloatingPillRules.yFromRatio(ratio, minY, maxY))
        assertEquals(minY, FloatingPillRules.clampY(-50, minY, maxY))
        assertEquals(maxY, FloatingPillRules.clampY(2400, minY, maxY))

        assertEquals(90, FloatingPillRules.expandedCardX(screenWidth = 1080, cardWidth = 900))
        assertEquals(minY, FloatingPillRules.expandedCardY(pillY = 50, pillHeight = 120, cardHeight = 600, minY = minY, maxY = maxY))
        assertEquals(1300, FloatingPillRules.expandedCardY(pillY = 1850, pillHeight = 120, cardHeight = 600, minY = minY, maxY = maxY))
    }
}
