package com.syedarhamraza.dialer.telecom

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.view.View
import kotlin.math.min

/**
 * Geometric 24×24 glyphs matching One Dialer's full-screen in-call buttons (`lib/widgets/call_icons.dart`).
 * Drawn on Canvas with zero extra PNG resources or `launcher-icon-ids.txt` changes.
 */
class CallGlyphView(context: Context, var glyph: Glyph, var glyphColor: Int = Color.WHITE) : View(context) {
    enum class Glyph { CALL, MUTE, SPEAKER, BLUETOOTH, HEADSET, END_CALL }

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
    private val speakerCone = Path().apply {
        moveTo(3.8f, 9.5f)
        lineTo(7.6f, 9.5f)
        lineTo(12f, 5.2f)
        lineTo(12f, 18.8f)
        lineTo(7.6f, 14.5f)
        lineTo(3.8f, 14.5f)
        close()
    }
    private val bluetoothRune = Path().apply {
        moveTo(6.5f, 7.5f)
        lineTo(17f, 16.5f)
        lineTo(11.5f, 21f)
        lineTo(11.5f, 3f)
        lineTo(17f, 7.5f)
        lineTo(6.5f, 16.5f)
    }
    // Handset path from AOSP Dialer (`quantum_ic_call_vd_theme_24.xml`, Apache License 2.0,
    // matching `res/drawable/ic_stat_call.xml`); rotated 135° for End Call (`CallGlyph`).
    private val handsetPath = Path().apply {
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
        val ox = (width - side) * 0.5f
        val oy = (height - side) * 0.5f
        strokePaint.color = glyphColor
        fillPaint.color = glyphColor

        canvas.save()
        canvas.translate(ox, oy)
        canvas.scale(scale, scale)
        when (glyph) {
            Glyph.CALL -> canvas.drawPath(handsetPath, fillPaint)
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
                canvas.drawPath(speakerCone, fillPaint)
                strokePaint.strokeWidth = 1.25f
                canvas.drawPath(speakerCone, strokePaint)
                strokePaint.strokeWidth = 1.6f
                canvas.drawArc(9.5f, 8.5f, 16.5f, 15.5f, -45f, 90f, false, strokePaint)
                canvas.drawArc(6.1f, 5.1f, 19.9f, 18.9f, -45f, 90f, false, strokePaint)
            }
            Glyph.BLUETOOTH -> canvas.drawPath(bluetoothRune, strokePaint)
            Glyph.HEADSET -> {
                canvas.drawArc(4f, 5f, 20f, 21f, 180f, 180f, false, strokePaint)
                canvas.drawRoundRect(3f, 12.5f, 8.5f, 20.5f, 2f, 2f, fillPaint)
                canvas.drawRoundRect(15.5f, 12.5f, 21f, 20.5f, 2f, 2f, fillPaint)
            }
            Glyph.END_CALL -> {
                canvas.rotate(135f, 12f, 12f)
                canvas.drawPath(handsetPath, fillPaint)
            }
        }
        canvas.restore()
    }
}
