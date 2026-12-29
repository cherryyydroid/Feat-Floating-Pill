package com.syedarhamraza.dialer.telecom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.View
import kotlin.math.min

/**
 * Draws One Dialer's frosted Liquid Glass surface (`TintedCallBody` + `CallBodyArtwork` in
 * `lib/features/in_call/call_controls.dart`) in native Canvas for the `SYSTEM_ALERT_WINDOW`
 * overlay, without booting a Flutter engine.
 *
 * Full effects render a dark translucent smoked backing, milky sheen, specular highlight, inner
 * edge glow scaled by [FloatingPillRules.GlassLook], and 3D top/bottom glass lips into a cached
 * bitmap so drags and timer updates incur no per-frame blur cost. Reduced uses a flat translucent
 * One UI fill with a hairline border; Off uses an opaque solid fill.
 *
 * Note: `WindowManager.LayoutParams.FLAG_BLUR_BEHIND` is deliberately avoided on the overlay window
 * because Android applies it to the full display behind the window rather than clipping it to the
 * pill's rounded shape.
 */
class LiquidGlassDrawable(
    private val density: Float,
    private val radiusDp: Float, // Float.POSITIVE_INFINITY for stadium pill or circle
    private var effectsLevel: String,
    private var glassStyle: String,
    private val tintColor: Int? = null,
) : Drawable() {

    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    fun updateStyle(effects: String, style: String) {
        if (effectsLevel == effects && glassStyle == style) return
        effectsLevel = effects
        glassStyle = style
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) return
        val key = CacheKey(w, h, radiusDp, density, effectsLevel, glassStyle, tintColor)
        val bitmap = cache.get(key) ?: renderBitmap(w, h).also { cache.put(key, it) }
        canvas.drawBitmap(bitmap, b.left.toFloat(), b.top.toFloat(), drawPaint)
    }

    private fun renderBitmap(width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val radiusPx = if (radiusDp.isInfinite()) min(width, height) / 2f else min(radiusDp * density, min(width, height) / 2f)
        val shape = Path().apply { addRoundRect(rect, radiusPx, radiusPx, Path.Direction.CW) }
        val tint = tintColor

        when (effectsLevel) {
            "off" -> {
                val fill = tint ?: SOLID_FILL_OFF
                canvas.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
                val stroke = 1f * density
                val inset = RectF(rect).apply { inset(stroke / 2f, stroke / 2f) }
                val insetR = (radiusPx - stroke / 2f).coerceAtLeast(0f)
                canvas.drawRoundRect(
                    inset, insetR, insetR,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = stroke
                        color = if (tint != null) 0x33FFFFFF else 0x2EFFFFFF
                    },
                )
            }
            "reduced" -> {
                val fill = tint ?: FLAT_FILL_REDUCED
                canvas.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill })
                val stroke = 0.75f * density
                val inset = RectF(rect).apply { inset(stroke / 2f, stroke / 2f) }
                val insetR = (radiusPx - stroke / 2f).coerceAtLeast(0f)
                canvas.drawRoundRect(
                    inset, insetR, insetR,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeWidth = stroke
                        color = if (tint != null) 0x38FFFFFF else 0x26FFFFFF
                    },
                )
            }
            else -> drawFullGlass(canvas, rect, shape, radiusPx, tint)
        }
        return bmp
    }

    private fun drawFullGlass(canvas: Canvas, rect: RectF, shape: Path, radiusPx: Float, tint: Int?) {
        val look = FloatingPillRules.resolveGlassLook(glassStyle)
        val aa = Paint.ANTI_ALIAS_FLAG

        if (tint != null) {
            // Solid/lit button finish matching `solidBody` / `glassBody` in call_controls.dart.
            canvas.drawPath(
                shape,
                Paint(aa).apply {
                    shader = LinearGradient(
                        0f, rect.top, 0f, rect.bottom,
                        intArrayOf(lerpColor(tint, Color.BLACK, 0.1f), tint, lerpColor(tint, Color.WHITE, 0.14f)),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            // Soft bottom sheen rising from the lower edge.
            canvas.drawPath(
                shape,
                Paint(aa).apply {
                    shader = LinearGradient(
                        0f, rect.top, 0f, rect.bottom,
                        intArrayOf(0x00FFFFFF, 0x00FFFFFF, scaleAlpha(0x3DFFFFFF, look.strength * look.opacity * 0.8f)),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            val rim = 0.85f * density
            val inset = RectF(rect).apply { inset(rim / 2f, rim / 2f) }
            val insetR = (radiusPx - rim / 2f).coerceAtLeast(0f)
            canvas.drawRoundRect(
                inset, insetR, insetR,
                Paint(aa).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = rim
                    shader = LinearGradient(
                        0f, rect.top, 0f, rect.bottom,
                        intArrayOf(0x66FFFFFF, 0x1AFFFFFF, 0x33FFFFFF),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                },
            )
            return
        }

        // Smoked translucent dark base so white timer/icons stay legible over bright apps.
        canvas.drawPath(
            shape,
            Paint(aa).apply {
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(0xBA14171D.toInt(), 0xAA181C23.toInt(), 0xC4101318.toInt()),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )

        // Milky glass wash echoing TintedCallBody's translucent vertical sheen.
        val washAlpha = (0.55f + 0.45f * look.opacity).coerceIn(0.55f, 1f)
        canvas.drawPath(
            shape,
            Paint(aa).apply {
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(
                        scaleAlpha(0x28FFFFFF, washAlpha),
                        scaleAlpha(0x18FFFFFF, washAlpha),
                        scaleAlpha(0x30FFFFFF, washAlpha),
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )

        // Top-left specular catch light.
        val glowRadius = rect.width().coerceAtLeast(rect.height()) * 0.72f
        canvas.drawPath(
            shape,
            Paint(aa).apply {
                shader = RadialGradient(
                    rect.width() * 0.24f, rect.height() * 0.14f, glowRadius.coerceAtLeast(1f),
                    intArrayOf(scaleAlpha(0x2EFFFFFF, look.opacity), 0x00FFFFFF),
                    null,
                    Shader.TileMode.CLAMP,
                )
            },
        )

        // Clipped soft inner edge glow matching TintedCallBody (rendered once into bitmap).
        canvas.save()
        canvas.clipPath(shape)
        val innerGlow = 8.5f * density
        canvas.drawPath(
            shape,
            Paint(aa).apply {
                style = Paint.Style.STROKE
                strokeWidth = innerGlow
                maskFilter = BlurMaskFilter(5.5f * density, BlurMaskFilter.Blur.NORMAL)
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(
                        scaleAlpha(0x18FFFFFF, look.opacity),
                        scaleAlpha(0x26FFFFFF, look.opacity),
                        scaleAlpha(0x3DFFFFFF, look.opacity * look.strength),
                    ),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
        // Brighter rim glow just inside the border.
        canvas.drawPath(
            shape,
            Paint(aa).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.4f * density
                maskFilter = BlurMaskFilter(1.4f * density, BlurMaskFilter.Blur.NORMAL)
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(
                        scaleAlpha(0x45FFFFFF, look.opacity),
                        scaleAlpha(0x28FFFFFF, look.opacity),
                        scaleAlpha(0x28FFFFFF, look.opacity),
                        scaleAlpha(0x6EFFFFFF, look.opacity * look.strength),
                    ),
                    floatArrayOf(0f, 0.25f, 0.75f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
        canvas.restore()

        // 3D top and bottom glass lips faded out toward the sides (matching `paintGlassLips`).
        val lipPx = look.lipDp * density
        val lipRect = RectF(rect).apply { inset(lipPx / 2f, lipPx / 2f) }
        val lipR = (radiusPx - lipPx / 2f).coerceAtLeast(0f)
        val lipPath = Path().apply { addRoundRect(lipRect, lipR, lipR, Path.Direction.CW) }
        val layerId = canvas.saveLayer(rect, null)
        canvas.drawPath(
            lipPath,
            Paint(aa).apply {
                style = Paint.Style.STROKE
                strokeWidth = lipPx
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(
                        scaleAlpha(0x42FFFFFF, look.strength * look.opacity),
                        0x00FFFFFF,
                        0x00FFFFFF,
                        scaleAlpha(0x24FFFFFF, look.bottomLip * look.opacity),
                    ),
                    floatArrayOf(0f, 0.3f, 0.7f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
        canvas.drawRect(
            rect,
            Paint(aa).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                shader = LinearGradient(
                    rect.left, 0f, rect.right, 0f,
                    intArrayOf(0x00000000, Color.BLACK, Color.BLACK, 0x00000000),
                    floatArrayOf(0.08f, 0.28f, 0.72f, 0.92f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
        canvas.restoreToCount(layerId)

        // Fine outer edge rim for crisp separation against any wallpaper/app.
        val rimStroke = 0.75f * density
        val rimRect = RectF(rect).apply { inset(rimStroke / 2f, rimStroke / 2f) }
        val rimR = (radiusPx - rimStroke / 2f).coerceAtLeast(0f)
        canvas.drawRoundRect(
            rimRect, rimR, rimR,
            Paint(aa).apply {
                style = Paint.Style.STROKE
                strokeWidth = rimStroke
                shader = LinearGradient(
                    0f, rect.top, 0f, rect.bottom,
                    intArrayOf(0x52FFFFFF, 0x1EFFFFFF, 0x38FFFFFF),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP,
                )
            },
        )
    }

    override fun setAlpha(alpha: Int) {
        drawPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private data class CacheKey(
        val width: Int,
        val height: Int,
        val radiusDp: Float,
        val density: Float,
        val effectsLevel: String,
        val glassStyle: String,
        val tintColor: Int?,
    )

    companion object {
        const val ANSWER_GREEN = 0xFF00BD13.toInt() // answerGreen in lib/features/in_call/call_controls.dart
        const val END_RED = 0xFFDB382C.toInt() // endRed in lib/features/in_call/call_controls.dart
        const val HOLD_AMBER = 0xFFF08222.toInt() // accentOrange in lib/theme/one_ui_theme.dart
        const val LIT_WHITE = 0xFFF2F2F4.toInt() // _lit in lib/features/in_call/call_controls.dart
        const val LIT_GLYPH = 0xE6000000.toInt()
        const val RECORD_RED = 0xFFFF453A.toInt()
        private const val FLAT_FILL_REDUCED = 0xD11E1E1E.toInt() // One UI floating fill, readable over bright apps
        private const val SOLID_FILL_OFF = 0xFF1E1E1E.toInt()

        private val cache = LruCache<CacheKey, Bitmap>(24)

        fun clearCache() {
            cache.evictAll()
        }

        private fun scaleAlpha(argb: Int, factor: Float): Int {
            val a = ((Color.alpha(argb) * factor).toInt()).coerceIn(0, 255)
            return (a shl 24) or (argb and 0x00FFFFFF)
        }

        private fun lerpColor(a: Int, b: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val ca = (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * f).toInt()
            val cr = (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt()
            val cg = (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt()
            val cb = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt()
            return Color.argb(ca, cr, cg, cb)
        }
    }
}

/**
 * Geometric 24×24 glyphs matching `lib/widgets/call_icons.dart` (plus keypad, phone, hang up,
 * open, and collapse) so the native overlay needs zero extra PNG resources or stable-id entries.
 */
class CallGlyphView(context: Context, var glyph: Glyph, var glyphColor: Int = Color.WHITE) : View(context) {
    enum class Glyph {
        PHONE, END_CALL, MUTE, SPEAKER, BLUETOOTH, HEADSET, KEYPAD, HOLD, RECORD, ADD_CALL, MERGE, OPEN, COLLAPSE
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        strokeWidth = 3.4f
        strokeCap = Paint.Cap.ROUND
    }

    fun update(glyph: Glyph, color: Int) {
        if (this.glyph == glyph && this.glyphColor == color) return
        this.glyph = glyph
        this.glyphColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        if (side <= 0f) return
        val scale = side / 24f
        val ox = (width - side) / 2f
        val oy = (height - side) / 2f
        strokePaint.color = glyphColor
        fillPaint.color = glyphColor

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        when (glyph) {
            Glyph.PHONE -> drawHandset(canvas, rotated = false)
            Glyph.END_CALL -> drawHandset(canvas, rotated = true)
            Glyph.MUTE -> {
                val layer = canvas.saveLayer(0f, 0f, 24f, 24f, null)
                canvas.drawRoundRect(9.25f, 3f, 14.75f, 13.5f, 2.75f, 2.75f, fillPaint)
                canvas.drawArc(6.75f, 7.5f, 17.25f, 15.5f, 0f, 180f, false, strokePaint)
                canvas.drawLine(12f, 15.5f, 12f, 18.75f, strokePaint)
                canvas.drawLine(9.5f, 19.25f, 14.5f, 19.25f, strokePaint)
                canvas.drawLine(4.75f, 4.75f, 19.25f, 19.25f, clearPaint)
                canvas.drawLine(4.75f, 4.75f, 19.25f, 19.25f, strokePaint)
                canvas.restoreToCount(layer)
            }
            Glyph.SPEAKER -> {
                val cone = Path().apply {
                    moveTo(3.8f, 9.5f)
                    lineTo(7.6f, 9.5f)
                    lineTo(12f, 5.2f)
                    lineTo(12f, 18.8f)
                    lineTo(7.6f, 14.5f)
                    lineTo(3.8f, 14.5f)
                    close()
                }
                canvas.drawPath(cone, fillPaint)
                strokePaint.strokeWidth = 1.25f
                canvas.drawPath(cone, strokePaint)
                strokePaint.strokeWidth = 1.6f
                for (r in floatArrayOf(3.5f, 6.9f)) {
                    canvas.drawArc(13f - r, 12f - r, 13f + r, 12f + r, -45f, 90f, false, strokePaint)
                }
            }
            Glyph.BLUETOOTH -> {
                val rune = Path().apply {
                    moveTo(6.5f, 7.5f)
                    lineTo(17f, 16.5f)
                    lineTo(11.5f, 21f)
                    lineTo(11.5f, 3f)
                    lineTo(17f, 7.5f)
                    lineTo(6.5f, 16.5f)
                }
                canvas.drawPath(rune, strokePaint)
            }
            Glyph.HEADSET -> {
                canvas.drawArc(4f, 5f, 20f, 21f, 180f, 180f, false, strokePaint)
                canvas.drawRoundRect(3f, 12.5f, 8.5f, 20.5f, 2f, 2f, fillPaint)
                canvas.drawRoundRect(15.5f, 12.5f, 21f, 20.5f, 2f, 2f, fillPaint)
            }
            Glyph.KEYPAD -> {
                // 10-dot dial pad echoing One Dialer's keypad glyph.
                for (row in 0..2) {
                    for (col in 0..2) {
                        canvas.drawCircle(7f + col * 5f, 5.2f + row * 4.8f, 1.65f, fillPaint)
                    }
                }
                canvas.drawCircle(12f, 19.6f, 1.65f, fillPaint)
            }
            Glyph.HOLD -> {
                canvas.drawRoundRect(7.2f, 4.5f, 10f, 19.5f, 1.4f, 1.4f, fillPaint)
                canvas.drawRoundRect(14f, 4.5f, 16.8f, 19.5f, 1.4f, 1.4f, fillPaint)
            }
            Glyph.RECORD -> {
                val heights = floatArrayOf(3f, 8f, 12f, 17f, 11f, 7f, 3f)
                for (i in heights.indices) {
                    val x = 3f + i * 3f
                    canvas.drawLine(x, 12f - heights[i] / 2f, x, 12f + heights[i] / 2f, strokePaint)
                }
            }
            Glyph.ADD_CALL -> {
                canvas.drawLine(12f, 5f, 12f, 19f, strokePaint)
                canvas.drawLine(5f, 12f, 19f, 12f, strokePaint)
            }
            Glyph.MERGE -> {
                val left = Path().apply {
                    moveTo(7f, 19f)
                    quadTo(7f, 13f, 12f, 11f)
                    lineTo(12f, 5f)
                }
                val right = Path().apply {
                    moveTo(17f, 19f)
                    quadTo(17f, 13f, 12f, 11f)
                }
                val arrow = Path().apply {
                    moveTo(8.5f, 8.5f)
                    lineTo(12f, 4.8f)
                    lineTo(15.5f, 8.5f)
                }
                canvas.drawPath(left, strokePaint)
                canvas.drawPath(right, strokePaint)
                canvas.drawPath(arrow, strokePaint)
            }
            Glyph.OPEN -> {
                val p = Path().apply {
                    moveTo(14f, 5f)
                    lineTo(19f, 5f)
                    lineTo(19f, 10f)
                    moveTo(19f, 5f)
                    lineTo(11f, 13f)
                    moveTo(10f, 7f)
                    lineTo(6.5f, 7f)
                    quadTo(5f, 7f, 5f, 8.5f)
                    lineTo(5f, 17.5f)
                    quadTo(5f, 19f, 6.5f, 19f)
                    lineTo(15.5f, 19f)
                    quadTo(17f, 19f, 17f, 17.5f)
                    lineTo(17f, 14f)
                }
                canvas.drawPath(p, strokePaint)
            }
            Glyph.COLLAPSE -> {
                val chevron = Path().apply {
                    moveTo(7f, 9.5f)
                    lineTo(12f, 14.5f)
                    lineTo(17f, 9.5f)
                }
                canvas.drawPath(chevron, strokePaint)
            }
        }
        canvas.restore()
    }

    /**
     * Handset path from AOSP Dialer (`quantum_ic_call_vd_theme_24.xml`, Apache License 2.0,
     * matching `res/drawable/ic_stat_call.xml`); rotated 135° for Hang up (`CallGlyph`).
     */
    private fun drawHandset(canvas: Canvas, rotated: Boolean) {
        canvas.save()
        if (rotated) canvas.rotate(135f, 12f, 12f)
        val phone = Path().apply {
            moveTo(6.62f, 10.79f)
            cubicTo(8.06f, 13.62f, 10.38f, 15.93f, 13.21f, 17.38f)
            lineTo(15.41f, 15.18f)
            cubicTo(15.68f, 14.91f, 16.08f, 14.82f, 16.43f, 14.94f)
            cubicTo(17.55f, 15.31f, 18.76f, 15.51f, 20f, 15.51f)
            cubicTo(20.55f, 15.51f, 21f, 15.96f, 21f, 16.51f)
            lineTo(21f, 20f)
            cubicTo(21f, 20.55f, 20.55f, 21f, 20f, 21f)
            cubicTo(10.61f, 21f, 3f, 13.39f, 3f, 4f)
            cubicTo(3f, 3.45f, 3.45f, 3f, 4f, 3f)
            lineTo(7.5f, 3f)
            cubicTo(8.05f, 3f, 8.5f, 3.45f, 8.5f, 4f)
            cubicTo(8.5f, 5.25f, 8.7f, 6.45f, 9.07f, 7.57f)
            cubicTo(9.18f, 7.92f, 9.1f, 8.31f, 8.82f, 8.59f)
            close()
        }
        canvas.drawPath(phone, fillPaint)
        canvas.restore()
    }
}
