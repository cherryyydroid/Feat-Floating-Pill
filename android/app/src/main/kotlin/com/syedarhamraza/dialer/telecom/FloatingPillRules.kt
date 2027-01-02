package com.syedarhamraza.dialer.telecom

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure placement, fallback, effects, layout, and 120Hz spring rules for [FloatingCallPill],
 * kept Android-free so JVM tests verify them directly.
 */
object FloatingPillRules {
    enum class OverlayMode {
        NONE,
        ACCESSIBILITY_STATUS_BAR,
        APP_OVERLAY_BELOW_STATUS_BAR,
    }

    /** Exact left-to-right order of the 5 strictly separate floating expanded components. */
    val EXPANDED_COMPONENTS = listOf("photo", "info", "mute", "speaker", "end")

    /** Horizontal and vertical offset slider bounds (dp) for fine-tuning alignment beside the clock. */
    const val OFFSET_MIN_DP = -48
    const val OFFSET_MAX_DP = 120
    const val OFFSET_Y_MIN_DP = -12
    const val OFFSET_Y_MAX_DP = 12
    const val DEFAULT_CLOCK_CLEARANCE_DP = 64
    const val CLOCK_GAP_DP = 8
    /** Default horizontal start (~28.5% from left edge) matching OxygenOS recorder pill beside clock on CPH2381. */
    const val CLOCK_START_FRACTION = 0.285f

    /** Minimized status bar pill exact OxygenOS recorder-pill proportions (dp). */
    const val MIN_PILL_HEIGHT_DP = 24f
    const val MIN_PILL_BADGE_DP = 20f
    const val MIN_PILL_MIN_DP = 78f
    const val MIN_PILL_MAX_DP = 104f

    enum class ColorSource {
        WALLPAPER_THEME,
        LIVE_SCREEN,
    }

    data class ExpandedRowLayout(
        val marginDp: Float,
        val gapDp: Float,
        val buttonSizeDp: Float,
        val capsuleWidthDp: Float,
        val rowHeightDp: Float,
    ) {
        val totalWidthDp: Float
            get() = marginDp * 2f + buttonSizeDp * 4f + capsuleWidthDp + gapDp * 4f
    }

    /** Lightweight analytic spring state driven directly by `Choreographer` frame deltas (120Hz). */
    data class SpringState(
        var value: Float = 0f,
        var velocity: Float = 0f,
        var target: Float = 0f,
    ) {
        fun snapTo(v: Float) {
            value = v
            target = v
            velocity = 0f
        }

        /** Advances spring physics; returns true while still moving. */
        fun step(dtSeconds: Float, stiffness: Float = 520f, damping: Float = 36f): Boolean {
            val dt = dtSeconds.coerceIn(0.001f, 0.032f)
            val force = (target - value) * stiffness
            val damper = velocity * damping
            velocity += (force - damper) * dt
            value += velocity * dt
            if (abs(target - value) < 0.0015f && abs(velocity) < 0.01f) {
                value = target
                velocity = 0f
                return false
            }
            return true
        }
    }

    private val LEVEL_RANK = mapOf("off" to 0, "reduced" to 1, "full" to 2)

    /**
     * Picks the overlay's visual-effects level (`"full"`, `"reduced"`, or `"off"`). Any reduction
     * in either [callEffects] or [visualEffects] wins; when neither is set, falls back to [defaultTier].
     */
    fun resolveEffectsLevel(callEffects: String?, visualEffects: String?, defaultTier: String): String {
        val candidates = listOfNotNull(
            callEffects?.takeIf { it in LEVEL_RANK },
            visualEffects?.takeIf { it in LEVEL_RANK },
        )
        if (candidates.isEmpty()) return defaultTier.takeIf { it in LEVEL_RANK } ?: "full"
        return candidates.minBy { LEVEL_RANK.getValue(it) }
    }

    /** Maps effects level to the AGSL shader's fluid weight (never returns an opaque black fallback). */
    fun shaderEffectsWeight(level: String): Float = when (level) {
        "full" -> 1.0f
        "reduced" -> 0.35f
        else -> 0.0f
    }

    /** Whether continuous 120Hz `Choreographer` fluid flow should run right now. */
    fun shouldRunFluidTicker(
        attached: Boolean,
        interactive: Boolean,
        powerSaveMode: Boolean,
        effectsLevel: String,
        animationsEnabled: Boolean,
        morphing: Boolean,
    ): Boolean {
        if (!attached || !interactive) return false
        if (morphing) return true
        return animationsEnabled && !powerSaveMode && effectsLevel == "full"
    }

    /** Picks live screen regional color melt only when opt-in session is active and valid samples exist. */
    fun resolveColorSource(projectionActive: Boolean, hasLiveSample: Boolean): ColorSource =
        if (projectionActive && hasLiveSample) ColorSource.LIVE_SCREEN else ColorSource.WALLPAPER_THEME

    /** Selects the overlay window host: privacy-locked AccessibilityService first, then fallback. */
    fun selectOverlayMode(
        enabled: Boolean,
        accessibilityServiceActive: Boolean,
        canDrawOverlays: Boolean,
        hasOngoingCall: Boolean,
        hasRingingCall: Boolean,
        callScreenFullScreen: Boolean,
        interactive: Boolean,
        keyguardLocked: Boolean,
    ): OverlayMode {
        if (!enabled || !hasOngoingCall || hasRingingCall || callScreenFullScreen || !interactive || keyguardLocked) {
            return OverlayMode.NONE
        }
        return when {
            accessibilityServiceActive -> OverlayMode.ACCESSIBILITY_STATUS_BAR
            canDrawOverlays -> OverlayMode.APP_OVERLAY_BELOW_STATUS_BAR
            else -> OverlayMode.NONE
        }
    }

    /** Clamps the user's horizontal status bar alignment slider offset. */
    fun clampOffsetDp(offsetDp: Int): Int = offsetDp.coerceIn(OFFSET_MIN_DP, OFFSET_MAX_DP)

    /** Clamps the user's vertical fine-tuning slider offset (`-12 dp` to `+12 dp`). */
    fun clampOffsetYDp(offsetYDp: Int): Int = offsetYDp.coerceIn(OFFSET_Y_MIN_DP, OFFSET_Y_MAX_DP)

    /**
     * Computes non-draggable horizontal X for the minimized pill inside the status bar beside
     * the left-aligned clock (~28.5% from the left edge when a left punch-hole cutout is present,
     * keeping ~8dp past the clock) while staying strictly clear of [cutoutRightPx] and edges.
     */
    fun statusBarPillX(
        cutoutRightPx: Int,
        clockClearancePx: Int,
        offsetPx: Int,
        screenWidthPx: Int,
        pillWidthPx: Int,
        edgeMarginPx: Int,
    ): Int {
        val minSafeX = (cutoutRightPx + edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val fractionX = (screenWidthPx * CLOCK_START_FRACTION).roundToInt()
        val defaultBase = if (cutoutRightPx > 0) {
            maxOf(fractionX, cutoutRightPx + clockClearancePx)
        } else {
            maxOf(fractionX, clockClearancePx)
        }
        val desired = defaultBase + offsetPx
        val maxSafeX = (screenWidthPx - pillWidthPx - edgeMarginPx).coerceAtLeast(minSafeX)
        return desired.coerceIn(minSafeX, maxSafeX)
    }

    /** Centers the minimized pill vertically inside [statusBarHeightPx], shifted by [offsetYPx]. */
    fun statusBarPillY(statusBarHeightPx: Int, pillHeightPx: Int, offsetYPx: Int = 0): Int =
        (((statusBarHeightPx - pillHeightPx) / 2) + offsetYPx).coerceAtLeast(0)

    /** Anchors the fallback `TYPE_APPLICATION_OVERLAY` pill flush below the status bar, shifted by [offsetYPx]. */
    fun fallbackPillY(statusBarHeightPx: Int, topGapPx: Int, offsetYPx: Int = 0): Int =
        (statusBarHeightPx + topGapPx + offsetYPx).coerceAtLeast(0)

    /**
     * Averages 3 regional swatches (top-left, upper-center, right/lower) from a tiny downsampled
     * RAM-only ARGB frame buffer. Zero disk writes and reusable [out] buffer for zero GC churn.
     */
    fun sampleRegionalColors(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        out: IntArray = IntArray(3),
    ): Boolean {
        if (width <= 0 || height <= 0 || argbPixels.size < width * height || out.size < 3) return false
        var rA = 0L; var gA = 0L; var bA = 0L; var cA = 0L
        var rB = 0L; var gB = 0L; var bB = 0L; var cB = 0L
        var rC = 0L; var gC = 0L; var bC = 0L; var cC = 0L
        val bandH = (height / 2).coerceAtLeast(1)
        val thirdW = (width / 3).coerceAtLeast(1)
        for (y in 0 until height) {
            val rowOff = y * width
            for (x in 0 until width) {
                val px = argbPixels[rowOff + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                when {
                    y < bandH && x < thirdW -> {
                        rA += r; gA += g; bA += b; cA++
                    }
                    y < bandH && x < thirdW * 2 -> {
                        rB += r; gB += g; bB += b; cB++
                    }
                    else -> {
                        rC += r; gC += g; bC += b; cC++
                    }
                }
            }
        }
        if (cA == 0L && cB == 0L && cC == 0L) return false
        fun pack(r: Long, g: Long, b: Long, c: Long): Int =
            if (c > 0L) (0xFF shl 24) or (((r / c).toInt()) shl 16) or (((g / c).toInt()) shl 8) or (b / c).toInt()
            else 0xFF8FA8C8.toInt()
        out[0] = pack(rA, gA, bA, cA)
        out[1] = if (cB > 0L) pack(rB, gB, bB, cB) else out[0]
        out[2] = if (cC > 0L) pack(rC, gC, bC, cC) else out[1]
        return true
    }

    /** Linearly interpolates two packed ARGB colors for smooth 120Hz molten color blending. */
    fun lerpArgb(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (((from ushr 24) and 0xFF) + (((to ushr 24) and 0xFF) - ((from ushr 24) and 0xFF)) * f).roundToInt()
        val r = (((from ushr 16) and 0xFF) + (((to ushr 16) and 0xFF) - ((from ushr 16) and 0xFF)) * f).roundToInt()
        val g = (((from ushr 8) and 0xFF) + (((to ushr 8) and 0xFF) - ((from ushr 8) and 0xFF)) * f).roundToInt()
        val b = ((from and 0xFF) + ((to and 0xFF) - (from and 0xFF)) * f).roundToInt()
        return (a.coerceIn(0, 255) shl 24) or
            (r.coerceIn(0, 255) shl 16) or
            (g.coerceIn(0, 255) shl 8) or
            b.coerceIn(0, 255)
    }

    /**
     * Proportional sizing for the 5 strictly separate freestanding expanded components in one
     * horizontal 4×1 row with open gaps: [Photo] [Info Capsule] [Mute] [Speaker] [End].
     * Guaranteed to fit within [screenWidthDp] with zero horizontal overflow at 360dp–411dp+.
     */
    fun expandedRowLayout(screenWidthDp: Float): ExpandedRowLayout {
        val width = screenWidthDp.coerceAtLeast(320f)
        val marginDp = 10f
        val usable = width - marginDp * 2f
        val gapDp = ((width - 360f) / 51f * 2f + 6f).coerceIn(6f, 9f)
        val buttonSizeDp = (usable * 0.125f).coerceIn(40f, 48f)
        val capsuleWidthDp = (usable - buttonSizeDp * 4f - gapDp * 4f).coerceAtLeast(120f)
        return ExpandedRowLayout(
            marginDp = marginDp,
            gapDp = gapDp,
            buttonSizeDp = buttonSizeDp,
            capsuleWidthDp = capsuleWidthDp,
            rowHeightDp = buttonSizeDp,
        )
    }

    /** Formats call duration as `MM:SS`, switching to `H:MM:SS` at one hour. */
    fun formatCallTimer(elapsedMillis: Long): String {
        val totalSeconds = (elapsedMillis / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%02d:%02d".format(minutes, seconds)
        }
    }

    /** Computes the top-left punch-hole / cutout rightmost clearance inside the status bar band. */
    fun leftCutoutRightPx(
        rects: List<IntArray>, // each [left, top, right, bottom]
        statusBarHeightPx: Int,
        screenWidthPx: Int,
    ): Int {
        val leftHalf = screenWidthPx / 2
        return rects
            .filter { it.size == 4 && it[1] < statusBarHeightPx && it[0] < leftHalf }
            .maxOfOrNull { it[2] }
            ?: 0
    }

    fun dpToPx(density: Float, dp: Float): Int = (dp * density).roundToInt()
}
