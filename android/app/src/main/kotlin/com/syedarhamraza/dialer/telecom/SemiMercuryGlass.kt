package com.syedarhamraza.dialer.telecom

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.min

/**
 * Single-part, seamless, rimless **pelli-transparent** molten Liquid Glass renderer using a lean,
 * branch-free AGSL [RuntimeShader] on Android 13+ (API 33+, targeting smooth 120fps / <8.33ms on
 * Adreno 619 / Snapdragon 695).
 *
 * Keeps interior base opacity low so live apps, video, and wallpapers clearly show through,
 * combined with crisp rimless edge refraction, subtle specular highlights, and viscous
 * acrylic-in-mercury color flow. Zero `FLAG_BLUR_BEHIND`, zero double borders, and zero opaque
 * dark fallback cards.
 */
class SemiMercuryGlassSurface(
    private val tintColor: Int = Color.WHITE,
    private val baseTintMix: Float = 0f,
) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val drawRect = RectF()
    private val clipPath = Path()
    private val colorBuf = FloatArray(4)

    @Suppress("NewApi")
    private val runtimeShader: Any? =
        if (MercuryPalette.supportsRuntimeShader) {
            runCatching { RuntimeShader(AGSL_SOURCE) }.getOrNull()
        } else {
            null
        }

    // Fallback paints for API 29-32 (allocated once).
    private var lastFallbackW = -1f
    private var lastFallbackH = -1f
    private var lastFallbackA = 0
    private var lastFallbackB = 0
    private var lastFallbackActive = -1f
    private var fallbackLinear: LinearGradient? = null
    private var fallbackSheen: RadialGradient? = null
    private val fallbackSheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /**
     * Draws the rimless pelli-transparent molten glass directly into [canvas] with zero per-frame
     * allocations.
     *
     * @param radiusPx capsule/circle corner radius (`Float.POSITIVE_INFINITY` for full stadium/circle)
     * @param timeSec viscous shader flow clock driven by `Choreographer`
     * @param palette live regional screen colors (when opted in) or wallpaper + photo + theme palette
     * @param effectsWeight `1f` for Full fluid mercury, `0.35f` for Reduced, `0f` for Off
     * @param activeMix `1f` when toggle (Mute/Speaker) is active, else `0f`
     * @param tintMixOverride optional override for translucent light-red mercury End button
     */
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        radiusPx: Float,
        timeSec: Float,
        palette: MercuryPalette,
        effectsWeight: Float,
        activeMix: Float = 0f,
        tintMixOverride: Float = baseTintMix,
    ) {
        if (width <= 0f || height <= 0f) return
        val r = if (radiusPx.isInfinite()) min(width, height) * 0.5f else min(radiusPx, min(width, height) * 0.5f)
        drawRect.set(0f, 0f, width, height)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader is RuntimeShader) {
            drawAgsl(canvas, runtimeShader, width, height, r, timeSec, palette, effectsWeight, activeMix, tintMixOverride)
        } else {
            drawLegacyFallback(canvas, width, height, r, palette, effectsWeight, activeMix, tintMixOverride)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawAgsl(
        canvas: Canvas,
        shader: RuntimeShader,
        width: Float,
        height: Float,
        r: Float,
        timeSec: Float,
        palette: MercuryPalette,
        effectsWeight: Float,
        activeMix: Float,
        tintMix: Float,
    ) {
        shader.setFloatUniform("uSize", width, height)
        shader.setFloatUniform("uRadius", r)
        shader.setFloatUniform("uTime", timeSec)
        shader.setFloatUniform("uIsLight", if (palette.isLight) 1f else 0f)
        shader.setFloatUniform("uEffects", effectsWeight.coerceIn(0f, 1f))
        shader.setFloatUniform("uActiveMix", activeMix.coerceIn(0f, 1f))
        shader.setFloatUniform("uTintMix", tintMix.coerceIn(0f, 1f))
        shader.setFloatUniform("uBaseAlphaDark", BASE_ALPHA_DARK)
        shader.setFloatUniform("uBaseAlphaLight", BASE_ALPHA_LIGHT)
        shader.setFloatUniform("uEndTintAlpha", END_TINT_ALPHA)
        shader.setFloatUniform("uMinAlpha", MIN_ALPHA)
        shader.setFloatUniform("uMaxAlpha", MAX_ALPHA)

        setColorUniform(shader, "uColorA", palette.colorA)
        setColorUniform(shader, "uColorB", palette.colorB)
        setColorUniform(shader, "uColorC", palette.colorC)
        setColorUniform(shader, "uTintColor", tintColor)

        paint.shader = shader
        canvas.drawRoundRect(drawRect, r, r, paint)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun setColorUniform(shader: RuntimeShader, name: String, argb: Int) {
        MercuryPalette.toArgbFloats(argb, colorBuf)
        shader.setFloatUniform(name, colorBuf[0], colorBuf[1], colorBuf[2], colorBuf[3])
    }

    private fun drawLegacyFallback(
        canvas: Canvas,
        width: Float,
        height: Float,
        r: Float,
        palette: MercuryPalette,
        effectsWeight: Float,
        activeMix: Float,
        tintMix: Float,
    ) {
        val base = if (palette.isLight) BASE_ALPHA_LIGHT else BASE_ALPHA_DARK
        val alphaBase = (base + tintMix * (END_TINT_ALPHA - base) + activeMix * ACTIVE_ALPHA_BOOST)
            .coerceIn(MIN_ALPHA, MAX_ALPHA)
        val aInt = (alphaBase * 255f).toInt()
        val c1 = mixRgb(palette.colorA, tintColor, tintMix * 0.65f)
        val c2 = mixRgb(palette.colorB, tintColor, tintMix * 0.48f)
        val top = Color.argb(aInt, Color.red(c1), Color.green(c1), Color.blue(c1))
        val bot = Color.argb(aInt, Color.red(c2), Color.green(c2), Color.blue(c2))
        val activeCol = if (activeMix > 0.5f) Color.argb(122, 246, 249, 255) else top

        if (width != lastFallbackW || height != lastFallbackH || activeCol != lastFallbackA || bot != lastFallbackB || activeMix != lastFallbackActive) {
            lastFallbackW = width
            lastFallbackH = height
            lastFallbackA = activeCol
            lastFallbackB = bot
            lastFallbackActive = activeMix
            fallbackLinear = LinearGradient(0f, 0f, width, height, activeCol, bot, Shader.TileMode.CLAMP)
            fallbackSheen = RadialGradient(
                width * 0.25f, height * 0.16f, maxOf(width, height) * 0.72f,
                Color.argb((68f * (0.4f + 0.6f * effectsWeight)).toInt(), 255, 255, 255),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }
        paint.shader = fallbackLinear
        canvas.drawRoundRect(drawRect, r, r, paint)
        fallbackSheenPaint.shader = fallbackSheen
        clipPath.reset()
        clipPath.addRoundRect(drawRect, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        canvas.drawRect(drawRect, fallbackSheenPaint)
        canvas.restore()
    }

    private fun mixRgb(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }

    companion object {
        /** Pelli-transparent low base opacity defaults so live apps and wallpapers clearly show through. */
        const val BASE_ALPHA_DARK = 0.20f
        const val BASE_ALPHA_LIGHT = 0.14f
        const val END_TINT_ALPHA = 0.28f
        const val MIN_ALPHA = 0.10f
        const val MAX_ALPHA = 0.52f
        const val ACTIVE_ALPHA_BOOST = 0.22f
        const val RIM_ALPHA_BOOST = 0.18f
        const val END_TINT_MIX = 0.54f

        /**
         * Lean, branch-free AGSL fragment shader for single-part rimless pelli-transparent molten
         * Liquid Glass. Blends live regional screen colors (when opted in) or wallpaper + caller
         * photo hues + subtle viscous flow + crisp optical edge refraction + specular highlights.
         */
        const val AGSL_SOURCE = """
            uniform float2 uSize;
            uniform float  uRadius;
            uniform float  uTime;
            uniform float  uIsLight;
            uniform float  uEffects;
            uniform float  uActiveMix;
            uniform float  uTintMix;
            uniform float  uBaseAlphaDark;
            uniform float  uBaseAlphaLight;
            uniform float  uEndTintAlpha;
            uniform float  uMinAlpha;
            uniform float  uMaxAlpha;
            uniform half4  uColorA;
            uniform half4  uColorB;
            uniform half4  uColorC;
            uniform half4  uTintColor;

            half4 main(float2 fragCoord) {
                float2 halfSize = uSize * 0.5;
                float2 p = fragCoord - halfSize;
                float2 q = abs(p) - (halfSize - uRadius);
                float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;

                float alphaMask = 1.0 - smoothstep(-1.0, 0.75, d);
                float2 uv = fragCoord / max(uSize, float2(1.0));

                float t = uTime * 0.68;
                float w1 = sin(uv.x * 3.2 + t + cos(uv.y * 2.8 - t * 0.82) * 1.18);
                float w2 = cos(uv.y * 3.6 - t * 0.74 + sin(uv.x * 2.5 + t * 0.90) * 1.12);
                float swirl = 0.5 + 0.5 * sin((uv.x + uv.y) * 2.4 + w1 * 1.35 + w2 * 0.92);
                float swirl2 = 0.5 + 0.5 * cos((uv.x - uv.y) * 2.8 - w2 * 1.18 + t * 0.46);

                half3 fluid = mix(uColorA.rgb, uColorB.rgb, half(swirl));
                fluid = mix(fluid, uColorC.rgb, half(swirl2 * 0.56));

                // Rimless optical refraction band concentrated sharply at the curved liquid boundary.
                float bandWidth = max(min(uRadius * 0.52, 14.0), 3.0);
                float rimBand = smoothstep(-bandWidth, 0.0, d);
                float crispEdge = smoothstep(-3.0, -0.35, d) * (0.48 + 0.52 * (1.0 - uv.y));
                float bottomBounce = smoothstep(-4.5, -0.4, d) * uv.y * 0.42;

                half3 silver = mix(half3(0.84, 0.88, 0.94), half3(0.96, 0.98, 1.0), half(uIsLight));
                half3 glass = mix(silver * half(mix(0.62, 0.92, uIsLight)), fluid * half(1.08), half(0.48 + 0.36 * uEffects));

                // Subtle viscous diagonal specular highlight + top rim glint.
                float sheenAxis = (uv.x * 0.58 + uv.y * 0.82) - 0.18 - 0.08 * w1;
                float sheen = exp(-sheenAxis * sheenAxis * 12.0) * (0.28 + 0.22 * uEffects);
                glass += half3(half(sheen));

                half3 refractCol = mix(fluid * half(1.24), half3(0.98, 0.99, 1.0), half(0.52));
                glass = mix(glass, refractCol, half(rimBand * 0.58 * uEffects));
                glass += half3(half((crispEdge * 0.36 + bottomBounce * 0.22) * uEffects));

                // Smoothly melt live screen/wallpaper/photo swirls into the translucent light-red End button.
                half3 melt = mix(uTintColor.rgb, fluid * half(1.18), half(0.32 + 0.26 * swirl));
                glass = mix(glass, melt, half(uTintMix));

                // Active Mute/Speaker lift remains translucent liquid silver rather than flat opaque white.
                half3 activeTone = mix(half3(0.96, 0.98, 1.0), fluid * half(0.95) + half3(0.28), half(0.20));
                glass = mix(glass, activeTone, half(uActiveMix * 0.78));

                // Pelli-transparent low base fill alpha; slightly denser along the refracted rim for legibility.
                float baseAlpha = mix(uBaseAlphaDark, uBaseAlphaLight, uIsLight);
                float alpha = mix(baseAlpha, uEndTintAlpha, uTintMix)
                    + uActiveMix * 0.22
                    + (rimBand * 0.18 + crispEdge * 0.16) * uEffects;
                alpha = clamp(alpha, uMinAlpha, uMaxAlpha) * alphaMask;

                return half4(glass * half(alpha), half(alpha));
            }
        """
    }
}
