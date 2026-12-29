package com.syedarhamraza.dialer.telecom

import kotlin.math.roundToInt

/**
 * Pure layout, gesture, and styling rules for [FloatingCallPill], kept Android-free so JVM tests
 * cover them directly.
 */
object FloatingPillRules {
    enum class Side { LEFT, RIGHT }

    /** Edge glow and lip parameters matching `glassLook` in `lib/features/in_call/call_controls.dart`. */
    data class GlassLook(
        val opacity: Float,
        val strength: Float,
        val bottomLip: Float,
        val lipDp: Float,
    )

    private val LEVEL_RANK = mapOf("off" to 0, "reduced" to 1, "full" to 2)

    /**
     * Picks the overlay's visual-effects level (`"full"`, `"reduced"`, or `"off"`). Any reduction
     * in either [callEffects] or [visualEffects] wins so the pill never ignores a user's setting.
     * When neither has been synced yet, falls back to [defaultTier].
     */
    fun resolveEffectsLevel(callEffects: String?, visualEffects: String?, defaultTier: String): String {
        val candidates = listOfNotNull(
            callEffects?.takeIf { it in LEVEL_RANK },
            visualEffects?.takeIf { it in LEVEL_RANK },
        )
        if (candidates.isEmpty()) return defaultTier.takeIf { it in LEVEL_RANK } ?: "full"
        return candidates.minBy { LEVEL_RANK.getValue(it) }
    }

    /** Matches One Dialer's `glassLook` styles: `classic`, `soft` (default), or `bold`. */
    fun resolveGlassLook(style: String?): GlassLook = when (style) {
        "classic" -> GlassLook(opacity = 1.0f, strength = 1.0f, bottomLip = 1.0f, lipDp = 1.0f)
        "bold" -> GlassLook(opacity = 0.5f, strength = 3.0f, bottomLip = 3.0f, lipDp = 2.0f)
        else -> GlassLook(opacity = 0.5f, strength = 2.0f, bottomLip = 1.0f, lipDp = 1.0f)
    }

    /** Whether the floating pill should currently be on screen. */
    fun shouldShowPill(
        enabled: Boolean,
        overlayAllowed: Boolean,
        hasOngoingCall: Boolean,
        hasRingingCall: Boolean,
        callScreenFullScreen: Boolean,
        interactive: Boolean,
        keyguardLocked: Boolean,
    ): Boolean = enabled &&
        overlayAllowed &&
        hasOngoingCall &&
        !hasRingingCall &&
        !callScreenFullScreen &&
        interactive &&
        !keyguardLocked

    /** Formats call duration as `M:SS`, switching to `H:MM:SS` at one hour. */
    fun formatCallTimer(elapsedMillis: Long): String {
        val totalSeconds = (elapsedMillis / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }

    /** Milliseconds until the next whole-second tick so the displayed timer stays aligned. */
    fun nextTickDelayMs(elapsedMillis: Long): Long {
        val mod = (elapsedMillis.coerceAtLeast(0L)) % 1000L
        return (1000L - mod).coerceAtLeast(100L)
    }

    /**
     * Picks the edge the collapsed pill snaps to: a deliberate horizontal fling overrides the
     * screen midpoint, otherwise the closer edge wins.
     */
    fun snapSide(centerX: Float, screenWidth: Int, velocityX: Float, flingThresholdPx: Float): Side = when {
        velocityX > flingThresholdPx -> Side.RIGHT
        velocityX < -flingThresholdPx -> Side.LEFT
        centerX >= screenWidth / 2f -> Side.RIGHT
        else -> Side.LEFT
    }

    fun snappedX(side: Side, screenWidth: Int, viewWidth: Int, marginPx: Int): Int {
        val maxX = (screenWidth - viewWidth - marginPx).coerceAtLeast(marginPx)
        return if (side == Side.LEFT) marginPx else maxX
    }

    fun clampY(y: Int, minY: Int, maxY: Int): Int {
        if (maxY <= minY) return minY
        return y.coerceIn(minY, maxY)
    }

    fun yFromRatio(ratio: Float, minY: Int, maxY: Int): Int {
        if (maxY <= minY) return minY
        val clamped = ratio.coerceIn(0f, 1f)
        return (minY + (maxY - minY) * clamped).roundToInt()
    }

    fun ratioFromY(y: Int, minY: Int, maxY: Int): Float {
        if (maxY <= minY) return 0f
        return ((y - minY).toFloat() / (maxY - minY).toFloat()).coerceIn(0f, 1f)
    }

    fun expandedCardX(screenWidth: Int, cardWidth: Int): Int =
        ((screenWidth - cardWidth) / 2).coerceAtLeast(0)

    fun expandedCardY(pillY: Int, pillHeight: Int, cardHeight: Int, minY: Int, maxY: Int): Int {
        val pillCenterY = pillY + pillHeight / 2
        val desiredTop = pillCenterY - cardHeight / 2
        val safeMax = (maxY - cardHeight).coerceAtLeast(minY)
        return desiredTop.coerceIn(minY, safeMax)
    }
}
