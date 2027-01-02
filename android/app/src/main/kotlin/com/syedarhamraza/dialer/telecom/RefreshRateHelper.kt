package com.syedarhamraza.dialer.telecom

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.WindowManager

/**
 * Pure and Android helpers to request the display's peak supported refresh rate (e.g., 120 Hz on
 * OnePlus Nord CE 2 Lite 5G / OxygenOS 14) on overlay windows so SurfaceFlinger does not clamp them
 * to 60 Hz.
 */
object RefreshRateHelper {
    data class ModeSpec(
        val modeId: Int,
        val width: Int,
        val height: Int,
        val refreshRate: Float,
    )

    data class Choice(
        val modeId: Int?,
        val refreshRate: Float,
    )

    /**
     * Picks the highest refresh rate matching [current]'s resolution that does not exceed
     * [userPeakHz] (Android's `peak_refresh_rate` setting). Pure so JVM tests cover it directly.
     */
    fun pickPeak(current: ModeSpec, modes: List<ModeSpec>, userPeakHz: Float): Choice {
        val cap = if (userPeakHz > 0f) userPeakHz else Float.MAX_VALUE
        val best = modes
            .filter { it.width == current.width && it.height == current.height && it.refreshRate <= cap + 0.5f }
            .maxByOrNull { it.refreshRate }
        return if (best != null) {
            Choice(modeId = best.modeId, refreshRate = best.refreshRate)
        } else {
            Choice(modeId = null, refreshRate = current.refreshRate.coerceAtLeast(60f))
        }
    }

    /** Applies peak display refresh rate hints onto [params] for an overlay window. */
    fun applyToWindow(context: Context, windowManager: WindowManager, params: WindowManager.LayoutParams): Float {
        val display = currentDisplay(context, windowManager) ?: return 60f
        val cur = display.mode
        val specs = display.supportedModes.map {
            ModeSpec(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate)
        }
        val peak = userPeak(context)
        val choice = pickPeak(
            ModeSpec(cur.modeId, cur.physicalWidth, cur.physicalHeight, cur.refreshRate),
            specs,
            peak,
        )
        params.preferredRefreshRate = choice.refreshRate
        choice.modeId?.let { params.preferredDisplayModeId = it }
        return choice.refreshRate
    }

    /**
     * Requests [rateHz] on the view's compositor layer on API 35+ (Android 14 / API 34 uses
     * `WindowManager.LayoutParams.preferredRefreshRate` + `preferredDisplayModeId` above).
     * Pass `0f` when idling so the display can step down cleanly.
     */
    fun applyToView(view: View, rateHz: Float) {
        if (Build.VERSION.SDK_INT >= 35) {
            runCatching { view.setRequestedFrameRate(rateHz) }
        }
    }

    private fun userPeak(context: Context): Float =
        runCatching { Settings.System.getFloat(context.contentResolver, "peak_refresh_rate") }
            .getOrNull()?.takeIf { it > 0f } ?: Float.MAX_VALUE

    @Suppress("DEPRECATION")
    private fun currentDisplay(context: Context, wm: WindowManager): Display? =
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { context.display }.getOrNull() else null)
            ?: wm.defaultDisplay
}
