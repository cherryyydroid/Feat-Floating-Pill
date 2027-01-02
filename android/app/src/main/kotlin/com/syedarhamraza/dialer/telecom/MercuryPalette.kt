package com.syedarhamraza.dialer.telecom

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build

/**
 * Color palette driving the semi-mercury Liquid Glass AGSL shader from:
 * 1. Live `WallpaperManager.getWallpaperColors(FLAG_SYSTEM)` (never MediaProjection).
 * 2. Caller contact photo dominant hues (when available).
 * 3. System light/dark theme luminance.
 */
data class MercuryPalette(
    val colorA: Int,
    val colorB: Int,
    val colorC: Int,
    val isLight: Boolean,
    val textPrimary: Int,
    val textSecondary: Int,
    val iconColor: Int,
) {
    companion object {
        const val END_MERCURY_RED = 0xFFFF6B63.toInt() // Semi-transparent light-red mercury base
        private const val DEFAULT_A = 0xFF7FA9C9.toInt()
        private const val DEFAULT_B = 0xFFB8C6DB.toInt()
        private const val DEFAULT_C = 0xFF8FD3B6.toInt()

        fun fromEnvironment(
            context: Context,
            wallpaperColors: WallpaperColors? = readWallpaperColors(context),
            photoPalette: Pair<Int, Int>? = null,
            liveColors: IntArray? = null,
        ): MercuryPalette {
            val nightMode = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val hints = wallpaperColors?.colorHints ?: 0
            val wallpaperLight = (hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0

            val useLive = FloatingPillRules.resolveColorSource(
                projectionActive = liveColors != null,
                hasLiveSample = liveColors != null && liveColors.size >= 3,
            ) == FloatingPillRules.ColorSource.LIVE_SCREEN

            val rawA: Int
            val rawB: Int
            val rawC: Int
            val isLight: Boolean
            if (useLive && liveColors != null) {
                rawA = liveColors[0]
                rawB = liveColors[1]
                rawC = liveColors[2]
                val avgLum = (luminance(rawA) + luminance(rawB) + luminance(rawC)) / 3f
                isLight = avgLum > 158f
            } else {
                val wpA = wallpaperColors?.primaryColor?.toArgb() ?: DEFAULT_A
                val wpB = wallpaperColors?.secondaryColor?.toArgb() ?: blend(wpA, DEFAULT_B, 0.45f)
                val wpC = wallpaperColors?.tertiaryColor?.toArgb() ?: blend(wpB, DEFAULT_C, 0.4f)
                rawA = if (photoPalette != null) blend(wpA, photoPalette.first, 0.55f) else wpA
                rawB = wpB
                rawC = if (photoPalette != null) blend(wpC, photoPalette.second, 0.58f) else wpC
                isLight = !nightMode || wallpaperLight
            }

            // Adaptive high-contrast typography and icons for pelli-transparent glass over live content.
            val textPrimary = if (isLight) 0xF010141A.toInt() else 0xFAFFFFFF.toInt()
            val textSecondary = if (isLight) 0xCC1E242E.toInt() else 0xD6FFFFFF.toInt()
            val iconColor = if (isLight) 0xF012161E.toInt() else 0xFAFFFFFF.toInt()

            return MercuryPalette(
                colorA = soften(rawA, isLight),
                colorB = soften(rawB, isLight),
                colorC = soften(rawC, isLight),
                isLight = isLight,
                textPrimary = textPrimary,
                textSecondary = textSecondary,
                iconColor = iconColor,
            )
        }

        private fun luminance(argb: Int): Float =
            0.299f * Color.red(argb) + 0.587f * Color.green(argb) + 0.114f * Color.blue(argb)

        fun readWallpaperColors(context: Context): WallpaperColors? = runCatching {
            val wm = WallpaperManager.getInstance(context)
            wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
        }.getOrNull()

        /** Extracts two dominant hues from a caller thumbnail off the main thread. */
        fun extractPhotoPalette(bitmap: Bitmap?): Pair<Int, Int>? {
            if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return null
            return runCatching {
                val sample = Bitmap.createScaledBitmap(bitmap, 12, 12, true)
                var r1 = 0L; var g1 = 0L; var b1 = 0L; var c1 = 0L
                var r2 = 0L; var g2 = 0L; var b2 = 0L; var c2 = 0L
                val hsv = FloatArray(3)
                for (y in 0 until sample.height) {
                    for (x in 0 until sample.width) {
                        val px = sample.getPixel(x, y)
                        if (Color.alpha(px) < 128) continue
                        Color.colorToHSV(px, hsv)
                        if (hsv[1] > 0.25f) {
                            r1 += Color.red(px); g1 += Color.green(px); b1 += Color.blue(px); c1++
                        } else {
                            r2 += Color.red(px); g2 += Color.green(px); b2 += Color.blue(px); c2++
                        }
                    }
                }
                if (sample !== bitmap) sample.recycle()
                val primary = if (c1 > 0) Color.rgb((r1 / c1).toInt(), (g1 / c1).toInt(), (b1 / c1).toInt())
                else if (c2 > 0) Color.rgb((r2 / c2).toInt(), (g2 / c2).toInt(), (b2 / c2).toInt())
                else return null
                val secondary = if (c2 > 0 && c1 > 0) Color.rgb((r2 / c2).toInt(), (g2 / c2).toInt(), (b2 / c2).toInt())
                else shiftHue(primary, 38f)
                primary to secondary
            }.getOrNull()
        }

        private fun soften(color: Int, isLight: Boolean): Int {
            val target = if (isLight) 0xFFFFFFFF.toInt() else 0xFFD2DCE8.toInt()
            return blend(color, target, if (isLight) 0.25f else 0.14f)
        }

        private fun shiftHue(color: Int, degrees: Float): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(color, hsv)
            hsv[0] = (hsv[0] + degrees) % 360f
            hsv[1] = (hsv[1] * 0.9f).coerceIn(0.18f, 0.78f)
            return Color.HSVToColor(hsv)
        }

        private fun blend(a: Int, b: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt()
            val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt()
            val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt()
            return Color.rgb(r, g, bl)
        }

        fun toArgbFloats(color: Int, out: FloatArray) {
            out[0] = Color.red(color) / 255f
            out[1] = Color.green(color) / 255f
            out[2] = Color.blue(color) / 255f
            out[3] = Color.alpha(color) / 255f
        }

        val supportsRuntimeShader: Boolean
            get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}
