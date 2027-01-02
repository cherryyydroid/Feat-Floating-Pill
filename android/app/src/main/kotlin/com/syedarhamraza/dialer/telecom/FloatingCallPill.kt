package com.syedarhamraza.dialer.telecom

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallAudioState
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.core.content.ContextCompat
import com.syedarhamraza.dialer.AppLanguage
import com.syedarhamraza.dialer.DeviceTier
import com.syedarhamraza.dialer.InCallActivity
import com.syedarhamraza.dialer.R
import com.syedarhamraza.dialer.telecom.CallGlyphView.Glyph
import com.syedarhamraza.dialer.telecom.FloatingPillRules.OverlayMode
import com.syedarhamraza.dialer.telecom.FloatingPillRules.SpringState
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Non-draggable Liquid Glass floating call pill with true 120Hz `Choreographer`-locked motion and
 * single-part rimless semi-mercury AGSL shaders (zero `FLAG_BLUR_BEHIND`, zero `MediaProjection`).
 *
 * - **Minimized:** hosted inside the status bar beside the clock via the privacy-locked
 *   [CallPillOverlayService] (`TYPE_ACCESSIBILITY_OVERLAY`), or cleanly falling back to
 *   `TYPE_APPLICATION_OVERLAY` flush right below the status bar when not enabled.
 *   Single tap reopens [InCallActivity] full screen; long press expands the 5-part row.
 * - **Expanded:** 100% transparent root container (`background = null`) hosting 5 strictly separate
 *   freestanding components in one horizontal 4×1 row with open gaps:
 *   `[Photo/Logo] [Info Capsule] [Mute] [Speaker] [Light-Red Mercury End]`.
 *   Tap outside or press Back to collapse back into the minimized pill.
 *
 * Main thread only (matching [CallManager]).
 */
object FloatingCallPill {
    private const val EDGE_MARGIN_DP = 6f
    private const val FALLBACK_TOP_GAP_DP = 4f
    private const val EXPANDED_TOP_GAP_DP = 8f
    private const val END_TINT_MIX = SemiMercuryGlassSurface.END_TINT_MIX
    private const val MIN_BADGE_GAP_DP = 6f
    private const val MIN_BADGE_INSET_DP = 2f
    private const val MIN_END_PADDING_DP = 10f

    private val main = Handler(Looper.getMainLooper())
    private val photoIo = Executors.newSingleThreadExecutor()

    private var appContext: Context? = null
    private var hostContext: Context? = null
    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var currentMode: OverlayMode = OverlayMode.NONE
    private var expanded = false
    private var activeCallId: String? = null
    private var activeNumber: String? = null
    private var peakRefreshRate = 60f

    // Pre-allocated semi-mercury surfaces (compiled once, reused with zero per-frame allocations).
    private val minPillGlass = SemiMercuryGlassSurface()
    private val photoRimGlass = SemiMercuryGlassSurface()
    private val infoGlass = SemiMercuryGlassSurface()
    private val muteGlass = SemiMercuryGlassSurface()
    private val speakerGlass = SemiMercuryGlassSurface()
    private val endGlass = SemiMercuryGlassSurface(
        tintColor = MercuryPalette.END_MERCURY_RED,
        baseTintMix = END_TINT_MIX,
    )

    // Minimized view refs
    private var minPillSurface: MercurySurfaceView? = null
    private var minBadgeView: CirclePhotoView? = null
    private var minTimerText: TextView? = null
    private var lastMinTextLen = -1

    // Expanded 5 standalone component refs
    private var expandedRow: LinearLayout? = null
    private var photoView: CirclePhotoView? = null
    private var infoView: MercurySurfaceView? = null
    private var infoNameText: TextView? = null
    private var infoStatusText: TextView? = null
    private var muteView: MercurySurfaceView? = null
    private var muteGlyph: CallGlyphView? = null
    private var speakerView: MercurySurfaceView? = null
    private var speakerGlyph: CallGlyphView? = null
    private var endView: MercurySurfaceView? = null
    private var endGlyph: CallGlyphView? = null

    // Cached caller photo + palette
    private val photoCache = HashMap<String, Bitmap?>()
    private val photoPaletteCache = HashMap<String, Pair<Int, Int>?>()
    private var currentPhotoPalette: Pair<Int, Int>? = null
    private var wallpaperColors: WallpaperColors? = null
    private var palette: MercuryPalette? = null

    // Opt-in RAM-only live screen regional color melt (null whenever session is off/stopped).
    @Volatile
    private var targetLiveColors: IntArray? = null
    private var currentLiveColors: IntArray? = null
    private var liveColorMelting = false

    // Style & settings
    private var effectsLevel = "full"
    private var animationsEnabled = true
    private var offsetDp = 0
    private var offsetYDp = 0
    private var powerSaveMode = false
    private var lastDisplayedSecond = -1L

    // 120Hz Choreographer-locked state & springs (strictly GPU properties, zero requestLayout per frame)
    private val choreographer by lazy(LazyThreadSafetyMode.NONE) { Choreographer.getInstance() }
    private var tickerRunning = false
    private var lastFrameNanos = 0L
    private var shaderTimeSec = 0f

    private val morphSpring = SpringState(0f, 0f, 0f)
    private val minPressSpring = SpringState(1f, 0f, 1f)
    private val photoPressSpring = SpringState(1f, 0f, 1f)
    private val infoPressSpring = SpringState(1f, 0f, 1f)
    private val mutePressSpring = SpringState(1f, 0f, 1f)
    private val speakerPressSpring = SpringState(1f, 0f, 1f)
    private val endPressSpring = SpringState(1f, 0f, 1f)
    private val muteActiveSpring = SpringState(0f, 0f, 0f)
    private val speakerActiveSpring = SpringState(0f, 0f, 0f)

    private var collapsingOut = false
    private var backCallback: Any? = null
    private var watchersRegistered = false
    private var wallpaperListenerRegistered = false
    private var configCallbacks: ComponentCallbacks? = null

    /** Receives 3 RAM-sampled regional ARGB swatches from the opt-in [LiveColorMeltService]. */
    fun onLiveScreenColors(colorA: Int, colorB: Int, colorC: Int) {
        val next = intArrayOf(colorA, colorB, colorC)
        main.post {
            targetLiveColors = next
            if (currentLiveColors == null) {
                currentLiveColors = next.copyOf()
                appContext?.let { rebuildPalette(it) }
            }
            liveColorMelting = true
            syncTickerState()
        }
    }

    /** Clears live screen colors and falls back silently to wallpaper/photo/theme palette. */
    fun onLiveScreenColorsStopped() {
        main.post {
            targetLiveColors = null
            currentLiveColors = null
            liveColorMelting = false
            appContext?.let { rebuildPalette(it) }
            syncTickerState()
        }
    }

    private val wallpaperListener = WallpaperManager.OnColorsChangedListener { colors, which ->
        if ((which and WallpaperManager.FLAG_SYSTEM) != 0) {
            main.post {
                wallpaperColors = colors
                appContext?.let { rebuildPalette(it) }
            }
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    stopTicker()
                    hide()
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    powerSaveMode = context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
                    syncTickerState()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> update(context)
            }
        }
    }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!tickerRunning) return
            val ctx = appContext ?: return stopTicker()
            if (rootView == null) return stopTicker()

            val dt = if (lastFrameNanos == 0L) 0.00833f else ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            lastFrameNanos = frameTimeNanos

            val interactive = ctx.getSystemService(PowerManager::class.java)?.isInteractive ?: true
            if (!interactive) {
                stopTicker()
                return
            }

            if (animationsEnabled && !powerSaveMode && effectsLevel == "full") {
                shaderTimeSec += dt
            }

            var moving = false
            moving = morphSpring.step(dt, stiffness = 480f, damping = 34f) || moving
            moving = minPressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = photoPressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = infoPressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = mutePressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = speakerPressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = endPressSpring.step(dt, stiffness = 620f, damping = 36f) || moving
            moving = muteActiveSpring.step(dt, stiffness = 540f, damping = 34f) || moving
            moving = speakerActiveSpring.step(dt, stiffness = 540f, damping = 34f) || moving

            val target = targetLiveColors
            val cur = currentLiveColors
            var colorsMoving = false
            if (target != null && cur != null && target.size >= 3 && cur.size >= 3) {
                val blend = (dt * 6.5f).coerceIn(0f, 1f)
                for (i in 0..2) {
                    val nextCol = FloatingPillRules.lerpArgb(cur[i], target[i], blend)
                    if (nextCol != cur[i]) {
                        cur[i] = nextCol
                        colorsMoving = true
                    }
                }
                if (colorsMoving) {
                    palette = MercuryPalette.fromEnvironment(ctx, wallpaperColors, currentPhotoPalette, cur)
                    applyAdaptiveColors()
                }
                liveColorMelting = colorsMoving
            } else {
                liveColorMelting = false
            }

            applyGpuFrame(ctx)

            if (collapsingOut && !moving && morphSpring.value <= 0.01f) {
                collapsingOut = false
                finishCollapseToMinimized(ctx)
                return
            }

            if (FloatingPillRules.shouldRunFluidTicker(
                    attached = rootView != null,
                    interactive = interactive,
                    powerSaveMode = powerSaveMode,
                    effectsLevel = effectsLevel,
                    animationsEnabled = animationsEnabled,
                    morphing = moving || collapsingOut || liveColorMelting,
                )
            ) {
                choreographer.postFrameCallback(this)
            } else {
                tickerRunning = false
                lastFrameNanos = 0L
                rootView?.let { RefreshRateHelper.applyToView(it, 0f) }
            }
        }
    }

    /** Called by [CallPillOverlayService] when bound/unbound so the host upgrades or falls back live. */
    fun onOverlayHostChanged(context: Context) {
        val app = context.applicationContext
        main.post {
            val hadView = rootView != null
            val wasExpanded = expanded
            hide()
            update(app)
            if (hadView && wasExpanded && rootView != null) {
                expandToFivePartRow(app, animate = false)
            }
        }
    }

    /** Re-evaluates overlay host, visibility, and active call state. */
    fun update(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { update(app) }
            return
        }

        val prefs = CallPrefs.read(app)
        val enabled = prefs["floatingCallPill"] == true
        val calls = CallManager.all()
        val ongoing = CallNotifications.shownOngoing(calls)
        val hasRinging = calls.any { CallManager.stateOf(it.second) == Call.STATE_RINGING }
        val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val keyguardLocked = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false
        val a11yService = CallPillOverlayService.instance
        val canDrawOverlays = Settings.canDrawOverlays(app)

        val desiredMode = FloatingPillRules.selectOverlayMode(
            enabled = enabled,
            accessibilityServiceActive = a11yService != null,
            canDrawOverlays = canDrawOverlays,
            hasOngoingCall = ongoing != null,
            hasRingingCall = hasRinging,
            callScreenFullScreen = InCallActivity.isFullScreen,
            interactive = interactive,
            keyguardLocked = keyguardLocked,
        )

        if (desiredMode == OverlayMode.NONE || ongoing == null) {
            hide()
            return
        }

        readStyle(app, prefs)
        powerSaveMode = app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
        if (wallpaperColors == null) wallpaperColors = MercuryPalette.readWallpaperColors(app)
        rebuildPalette(app, notify = false)

        val hostChanged = desiredMode != currentMode ||
            (desiredMode == OverlayMode.ACCESSIBILITY_STATUS_BAR && hostContext !== a11yService)
        val (callId, call) = ongoing
        val callChanged = activeCallId != callId
        activeCallId = callId

        val number = call.details.handle?.schemeSpecificPart
        if (number != activeNumber || callChanged) {
            activeNumber = number
            loadCallerPhotoAsync(app, number)
        }

        if (rootView == null || hostChanged) {
            val keepExpanded = expanded && hostChanged
            detachOnly()
            currentMode = desiredMode
            hostContext = if (desiredMode == OverlayMode.ACCESSIBILITY_STATUS_BAR) a11yService else app
            if (keepExpanded) {
                expandToFivePartRow(app, animate = false)
            } else {
                expanded = false
                collapsingOut = false
                attachMinimized(app, call)
            }
        } else {
            bindCallState(app, call)
            repositionCurrent(app)
        }

        syncTickerState()
    }

    /** Refreshes shader level, offset slider, and visibility immediately after Settings changes. */
    fun onSettingsChanged(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { onSettingsChanged(app) }
            return
        }
        val prefs = CallPrefs.read(app)
        readStyle(app, prefs)
        update(app)
    }

    /** Immediately removes the overlay window, unregisters watchers, and stops the 120Hz ticker. */
    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { hide() }
            return
        }
        stopTicker()
        detachOnly()
        unregisterWatchers()
        currentMode = OverlayMode.NONE
        hostContext = null
        expanded = false
        collapsingOut = false
        activeCallId = null
        activeNumber = null
        currentPhotoPalette = null
        lastDisplayedSecond = -1L
        lastMinTextLen = -1
        morphSpring.snapTo(0f)
    }

    private fun detachOnly() {
        unregisterBackCallback(rootView)
        val wm = windowManager
        val view = rootView
        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
        }
        rootView = null
        layoutParams = null
        minPillSurface = null
        minBadgeView = null
        minTimerText = null
        expandedRow = null
        photoView = null
        infoView = null
        infoNameText = null
        infoStatusText = null
        muteView = null
        muteGlyph = null
        speakerView = null
        speakerGlyph = null
        endView = null
        endGlyph = null
    }

    private fun readStyle(context: Context, prefs: Map<String, Any>) {
        val defaultTier = fastDeviceTier(context)
        effectsLevel = FloatingPillRules.resolveEffectsLevel(
            callEffects = prefs["callEffects"] as? String,
            visualEffects = prefs["visualEffects"] as? String,
            defaultTier = defaultTier,
        )
        val userAnim = prefs["callAnimations"] != false
        val systemScale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        animationsEnabled = userAnim && systemScale > 0f && effectsLevel != "off"
        offsetDp = FloatingPillRules.clampOffsetDp((prefs["floatingPillOffsetDp"] as? Number)?.toInt() ?: 0)
        offsetYDp = FloatingPillRules.clampOffsetYDp((prefs["floatingPillOffsetYDp"] as? Number)?.toInt() ?: 0)
    }

    private fun fastDeviceTier(context: Context): String {
        val activities = context.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { activities?.getMemoryInfo(it) }
        val soc = if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else null
        val platform = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                .invoke(null, "ro.board.platform") as? String
        }.getOrNull()
        val pick = DeviceTier.ram(mem.totalMem, activities?.isLowRamDevice == true)
            ?: DeviceTier.chip(soc, platform, Build.HARDWARE)
            ?: DeviceTier.ramFallback(mem.totalMem)
        return pick.tier
    }

    private fun rebuildPalette(app: Context, notify: Boolean = true) {
        palette = MercuryPalette.fromEnvironment(app, wallpaperColors, currentPhotoPalette, currentLiveColors)
        if (notify) {
            applyAdaptiveColors()
            invalidateGlassViews()
        }
    }

    private fun attachMinimized(app: Context, call: Call) {
        val host = hostContext ?: app
        val wm = host.getSystemService(WindowManager::class.java) ?: return
        windowManager = wm

        val view = buildMinimizedView(app)
        val metrics = displayMetricsInfo(wm, host)
        val density = app.resources.displayMetrics.density
        val pillH = dp(density, FloatingPillRules.MIN_PILL_HEIGHT_DP)

        minPillSurface?.minimumHeight = pillH
        lastMinTextLen = -1
        bindCallState(app, call)

        view.measure(
            View.MeasureSpec.makeMeasureSpec(dp(density, FloatingPillRules.MIN_PILL_MAX_DP), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(pillH, View.MeasureSpec.EXACTLY),
        )
        val pillW = view.measuredWidth.coerceIn(
            dp(density, FloatingPillRules.MIN_PILL_MIN_DP),
            dp(density, FloatingPillRules.MIN_PILL_MAX_DP),
        )
        val pos = computeMinimizedPosition(metrics, density, pillW, pillH)

        val windowType = if (currentMode == OverlayMode.ACCESSIBILITY_STATUS_BAR) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

        val params = WindowManager.LayoutParams(
            pillW,
            pillH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = pos.first
            y = pos.second
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            windowAnimations = 0
        }
        peakRefreshRate = RefreshRateHelper.applyToWindow(host, wm, params)

        val added = runCatching { wm.addView(view, params) }.isSuccess
        if (!added) {
            hide()
            return
        }

        rootView = view
        layoutParams = params
        expanded = false
        collapsingOut = false
        morphSpring.snapTo(0f)
        registerWatchers(app)
        RefreshRateHelper.applyToView(view, peakRefreshRate)
        applyAdaptiveColors()
        applyGpuFrame(app)
        syncTickerState()
    }

    private fun expandToFivePartRow(app: Context, animate: Boolean = true) {
        val host = hostContext ?: app
        val wm = host.getSystemService(WindowManager::class.java) ?: return
        windowManager = wm
        val ongoing = CallNotifications.shownOngoing(CallManager.all()) ?: return hide()
        val call = ongoing.second

        detachOnly()

        val density = app.resources.displayMetrics.density
        val metrics = displayMetricsInfo(wm, host)
        val screenWidthDp = metrics.width / density
        val rowSpec = FloatingPillRules.expandedRowLayout(screenWidthDp)
        val root = buildExpandedRowView(app, rowSpec)
        val windowType = if (currentMode == OverlayMode.ACCESSIBILITY_STATUS_BAR) {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        }

        val yTop = FloatingPillRules.fallbackPillY(
            metrics.statusBarHeight,
            dp(density, EXPANDED_TOP_GAP_DP),
            dp(density, offsetYDp.toFloat()),
        )
        val params = WindowManager.LayoutParams(
            metrics.width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            // Omitting FLAG_NOT_FOCUSABLE lets Back key / OnBackInvokedCallback collapse cleanly.
            // Zero FLAG_BLUR_BEHIND to avoid full-screen blur bugs on OxygenOS 14.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = yTop
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            } else {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            windowAnimations = 0
        }
        peakRefreshRate = RefreshRateHelper.applyToWindow(host, wm, params)

        val added = runCatching { wm.addView(root, params) }.isSuccess
        if (!added) {
            hide()
            return
        }

        rootView = root
        layoutParams = params
        expanded = true
        collapsingOut = false
        registerWatchers(app)
        registerBackCallback(root, app)
        root.post { root.requestFocus() }

        bindCallState(app, call)
        applyAdaptiveColors()
        RefreshRateHelper.applyToView(root, peakRefreshRate)

        if (animate && animationsEnabled) {
            morphSpring.value = 0f
            morphSpring.velocity = 0f
            morphSpring.target = 1f
        } else {
            morphSpring.snapTo(1f)
        }
        applyGpuFrame(app)
        syncTickerState()
    }

    private fun collapseToMinimized(app: Context) {
        if (!expanded || collapsingOut) return
        if (animationsEnabled) {
            collapsingOut = true
            morphSpring.target = 0f
            syncTickerState()
        } else {
            finishCollapseToMinimized(app)
        }
    }

    private fun finishCollapseToMinimized(app: Context) {
        val ongoing = CallNotifications.shownOngoing(CallManager.all()) ?: return hide()
        detachOnly()
        expanded = false
        collapsingOut = false
        attachMinimized(app, ongoing.second)
    }

    /**
     * Non-draggable minimized status bar pill: single-tap opens full call screen, long-press
     * expands into the 5 separate floating components. Zero drag / reposition / edge-snap logic.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildMinimizedView(app: Context): View {
        val density = app.resources.displayMetrics.density
        val surface = MercurySurfaceView(app, minPillGlass, radiusPx = Float.POSITIVE_INFINITY).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            setPaddingRelative(dp(density, MIN_BADGE_INSET_DP), 0, dp(density, MIN_END_PADDING_DP), 0)
            isClickable = true
            isFocusable = true
        }

        val inner = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }

        // Left: 20dp circular badge (contact photo if available, or themed circular One Dialer call icon).
        val badgeSize = dp(density, FloatingPillRules.MIN_PILL_BADGE_DP)
        val badge = CirclePhotoView(app, rimSurface = null, miniCallBadge = true).apply {
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(density, MIN_BADGE_GAP_DP)
            }
        }
        inner.addView(badge)

        // Right: live call timer (MM:SS, 12.5sp medium-bold, tabular numerals so digits never jitter).
        val timer = TextView(app).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        inner.addView(timer)
        surface.addView(inner)

        surface.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean = when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    openFullCallScreen(app)
                    true
                }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                    expandToFivePartRow(app)
                    true
                }
                else -> super.performAccessibilityAction(host, action, args)
            }
        }

        // Fixed tap / long-press handler only — NO drag, NO ACTION_MOVE repositioning, NO snap.
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var longPressed = false
        val longPressTask = Runnable {
            if (rootView === surface && !expanded) {
                longPressed = true
                surface.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                expandToFivePartRow(app)
            }
        }
        surface.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    longPressed = false
                    minPressSpring.target = 0.93f
                    main.removeCallbacks(longPressTask)
                    main.postDelayed(longPressTask, longPressTimeout)
                    syncTickerState()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPressTask)
                    minPressSpring.target = 1f
                    syncTickerState()
                    if (!longPressed) {
                        surface.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        openFullCallScreen(app)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPressTask)
                    minPressSpring.target = 1f
                    syncTickerState()
                    true
                }
                else -> false
            }
        }

        minPillSurface = surface
        minBadgeView = badge
        minTimerText = timer
        return surface
    }

    /**
     * Expanded 5 strictly separate floating components in one horizontal 4×1 row with open gaps
     * and ZERO shared outer pill, tray, card, blur container, or background housing.
     *
     * Exact left-to-right order:
     * 1. Circular Contact Photo (or One Dialer logo)
     * 2. Smooth rimless Info Capsule (caller name + live timer/status)
     * 3. Circular Mute button
     * 4. Circular Speaker button
     5. Circular semi-transparent light-red mercury End Call button
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun buildExpandedRowView(app: Context, spec: FloatingPillRules.ExpandedRowLayout): View {
        val density = app.resources.displayMetrics.density
        val marginPx = dp(density, spec.marginDp)
        val gapPx = dp(density, spec.gapDp)
        val buttonPx = dp(density, spec.buttonSizeDp)
        val capsuleWidthPx = dp(density, spec.capsuleWidthDp)
        val glyphPx = (buttonPx * 0.50f).roundToInt()

        // 100% transparent root container — ZERO fill, ZERO border, ZERO elevation, ZERO housing.
        val root = object : FrameLayout(app) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
                    collapseToMinimized(app)
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            background = null
            elevation = 0f
            outlineProvider = null
            clipChildren = false
            clipToPadding = false
            isFocusableInTouchMode = true
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    collapseToMinimized(app)
                    true
                } else {
                    false
                }
            }
            setOnClickListener { collapseToMinimized(app) }
        }

        // Transparent horizontal row with explicit open gaps separating the 5 independent components.
        val row = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            elevation = 0f
            outlineProvider = null
            clipChildren = false
            clipToPadding = false
            setPadding(marginPx, dp(density, 2f), marginPx, dp(density, 4f))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_HORIZONTAL or Gravity.TOP,
            )
        }

        // 1. Standalone circular Contact Photo (or One Dialer app logo).
        val photo = CirclePhotoView(app, photoRimGlass).apply {
            layoutParams = LinearLayout.LayoutParams(buttonPx, buttonPx).apply {
                marginEnd = gapPx
            }
            elevation = 0f
            isClickable = true
            isFocusable = true
            contentDescription = AppLanguage.localized(app).getString(R.string.pill_a11y_open)
            bindPressSpring(this, photoPressSpring) { openFullCallScreen(app) }
        }
        row.addView(photo)

        // 2. Standalone smooth rimless Info Capsule (caller name + live call timer/status).
        val info = MercurySurfaceView(app, infoGlass, radiusPx = Float.POSITIVE_INFINITY).apply {
            layoutParams = LinearLayout.LayoutParams(capsuleWidthPx, buttonPx).apply {
                marginEnd = gapPx
            }
            elevation = 0f
            setPadding(dp(density, 14f), dp(density, 4f), dp(density, 14f), dp(density, 4f))
            isClickable = true
            isFocusable = true
            bindPressSpring(this, infoPressSpring) { openFullCallScreen(app) }
        }
        val infoCol = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = null
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val nameText = TextView(app).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
        }
        val statusText = TextView(app).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            fontFeatureSettings = "tnum"
            maxLines = 1
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
        }
        infoCol.addView(nameText)
        infoCol.addView(statusText)
        info.addView(infoCol)
        row.addView(info)

        // 3. Standalone circular Mute button.
        val mute = MercurySurfaceView(app, muteGlass, radiusPx = Float.POSITIVE_INFINITY).apply {
            layoutParams = LinearLayout.LayoutParams(buttonPx, buttonPx).apply {
                marginEnd = gapPx
            }
            elevation = 0f
            isClickable = true
            isFocusable = true
        }
        val muteIcon = CallGlyphView(app, Glyph.MUTE, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER)
        }
        mute.addView(muteIcon)
        bindPressSpring(mute, mutePressSpring) {
            CallManager.service?.let { svc ->
                @Suppress("DEPRECATION")
                val currentlyMuted = svc.callAudioState?.isMuted == true
                svc.setMuted(!currentlyMuted)
            }
        }
        row.addView(mute)

        // 4. Standalone circular Speaker button.
        val speaker = MercurySurfaceView(app, speakerGlass, radiusPx = Float.POSITIVE_INFINITY).apply {
            layoutParams = LinearLayout.LayoutParams(buttonPx, buttonPx).apply {
                marginEnd = gapPx
            }
            elevation = 0f
            isClickable = true
            isFocusable = true
        }
        val speakerIcon = CallGlyphView(app, Glyph.SPEAKER, Color.WHITE).apply {
            layoutParams = FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER)
        }
        speaker.addView(speakerIcon)
        bindPressSpring(speaker, speakerPressSpring) {
            CallManager.service?.let { svc ->
                @Suppress("DEPRECATION")
                val currentlySpeaker = svc.callAudioState?.route == CallAudioState.ROUTE_SPEAKER
                svc.setAudioRoute(
                    if (currentlySpeaker) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER,
                )
            }
        }
        row.addView(speaker)

        // 5. Standalone circular End Call button in semi-transparent light-red mercury liquid glass.
        val end = MercurySurfaceView(app, endGlass, radiusPx = Float.POSITIVE_INFINITY).apply {
            layoutParams = LinearLayout.LayoutParams(buttonPx, buttonPx)
            elevation = 0f
            isClickable = true
            isFocusable = true
            contentDescription = AppLanguage.localized(app).getString(R.string.hang_up)
        }
        val endIcon = CallGlyphView(app, Glyph.END_CALL, 0xF8FFFFFF.toInt()).apply {
            layoutParams = FrameLayout.LayoutParams(glyphPx, glyphPx, Gravity.CENTER)
        }
        end.addView(endIcon)
        bindPressSpring(end, endPressSpring) {
            val target = activeCallId?.let(CallManager::get)
                ?: CallNotifications.shownOngoing(CallManager.all())?.second
            target?.disconnect()
            hide()
        }
        row.addView(end)

        root.addView(row)

        expandedRow = row
        photoView = photo
        infoView = info
        infoNameText = nameText
        infoStatusText = statusText
        muteView = mute
        muteGlyph = muteIcon
        speakerView = speaker
        speakerGlyph = speakerIcon
        endView = end
        endGlyph = endIcon
        return root
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun bindPressSpring(view: View, spring: SpringState, onTap: () -> Unit) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    spring.target = 0.89f
                    syncTickerState()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    spring.target = 1f
                    syncTickerState()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    onTap()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    spring.target = 1f
                    syncTickerState()
                    true
                }
                else -> false
            }
        }
    }

    private fun bindCallState(app: Context, call: Call) {
        val localized = AppLanguage.localized(app)
        val res = localized.resources
        val state = CallManager.stateOf(call)
        val details = call.details
        val audio = CallManager.service?.let {
            @Suppress("DEPRECATION")
            it.callAudioState
        }
        val muted = audio?.isMuted == true
        val route = audio?.route ?: CallAudioState.ROUTE_EARPIECE
        val onSpeaker = route == CallAudioState.ROUTE_SPEAKER
        val holding = state == Call.STATE_HOLDING
        val recording = RecorderCompanion.snapshot()?.get("recording") == true

        val caller = (if (details.hasProperty(Call.Details.PROPERTY_CONFERENCE)) res.getString(R.string.conference_call) else null)
            ?: NetworkNames.caller(app, details)
            ?: res.getString(R.string.unknown)

        val badgeColor = when {
            recording -> 0xFFFF4D45.toInt()
            holding -> 0xFFF08222.toInt()
            else -> 0xFF00BD13.toInt()
        }
        val cachedPhoto = activeNumber?.let { photoCache[it] }
        minBadgeView?.setBadgeColor(badgeColor)
        minBadgeView?.setPhoto(cachedPhoto)

        infoNameText?.text = caller
        updateTimerText(app, call, force = true)

        muteActiveSpring.target = if (muted) 1f else 0f
        speakerActiveSpring.target = if (route != CallAudioState.ROUTE_EARPIECE) 1f else 0f
        if (!animationsEnabled) {
            muteActiveSpring.snapTo(muteActiveSpring.target)
            speakerActiveSpring.snapTo(speakerActiveSpring.target)
        }

        val p = palette ?: MercuryPalette.fromEnvironment(app, wallpaperColors, currentPhotoPalette, currentLiveColors)
        muteGlyph?.update(Glyph.MUTE, if (muted) 0xEB10141A.toInt() else p.iconColor)
        muteView?.contentDescription = res.getString(if (muted) R.string.pill_unmute else R.string.pill_mute)

        val routeGlyph = when (route) {
            CallAudioState.ROUTE_BLUETOOTH -> Glyph.BLUETOOTH
            CallAudioState.ROUTE_WIRED_HEADSET -> Glyph.HEADSET
            else -> Glyph.SPEAKER
        }
        speakerGlyph?.update(routeGlyph, if (route != CallAudioState.ROUTE_EARPIECE) 0xEB10141A.toInt() else p.iconColor)
        speakerView?.contentDescription = res.getString(if (onSpeaker) R.string.speaker_off else R.string.speaker)

        // Photo fallback uses One Dialer logo when no contact photo exists.
        photoView?.setPhoto(cachedPhoto)
        infoView?.contentDescription = "$caller, ${infoStatusText?.text ?: ""}"
    }

    private fun updateTimerText(app: Context, call: Call, force: Boolean = false) {
        val state = CallManager.stateOf(call)
        val connectTime = call.details.connectTimeMillis
        val elapsedMs = if (state == Call.STATE_ACTIVE && connectTime > 0L) {
            (System.currentTimeMillis() - connectTime).coerceAtLeast(0L)
        } else {
            0L
        }
        val second = elapsedMs / 1000L
        if (!force && state == Call.STATE_ACTIVE && second == lastDisplayedSecond) return
        lastDisplayedSecond = second

        val res = AppLanguage.localized(app).resources
        val formatted = FloatingPillRules.formatCallTimer(elapsedMs)
        val minText = when (state) {
            Call.STATE_ACTIVE -> formatted
            Call.STATE_HOLDING -> res.getString(R.string.on_hold)
            else -> res.getString(R.string.island_calling)
        }
        if (minTimerText?.text?.toString() != minText) {
            minTimerText?.text = minText
            if (!expanded && minText.length != lastMinTextLen && lastMinTextLen >= 0) {
                resizeMinimizedPill(app)
            }
            lastMinTextLen = minText.length
        }
        minPillSurface?.contentDescription = if (state == Call.STATE_ACTIVE) {
            res.getString(R.string.pill_a11y_open_timed, formatted)
        } else {
            res.getString(R.string.pill_a11y_open)
        }

        val expandedLine = when (state) {
            Call.STATE_ACTIVE -> "$formatted • ${res.getString(R.string.pill_active)}"
            Call.STATE_HOLDING -> res.getString(R.string.on_hold)
            else -> res.getString(R.string.island_calling)
        }
        if (infoStatusText?.text?.toString() != expandedLine) {
            infoStatusText?.text = expandedLine
        }
    }

    private fun applyAdaptiveColors() {
        val app = appContext ?: return
        val p = palette ?: MercuryPalette.fromEnvironment(app, wallpaperColors, currentPhotoPalette, currentLiveColors)
        val shadowColor = if (p.isLight) 0x55FFFFFF.toInt() else 0x80000000.toInt()
        val shadowRadius = 2.5f * app.resources.displayMetrics.density
        minTimerText?.setTextColor(p.textPrimary)
        minTimerText?.setShadowLayer(shadowRadius, 0f, 0.5f, shadowColor)
        infoNameText?.setTextColor(p.textPrimary)
        infoNameText?.setShadowLayer(shadowRadius, 0f, 0.5f, shadowColor)
        infoStatusText?.setTextColor(p.textSecondary)
        infoStatusText?.setShadowLayer(shadowRadius, 0f, 0.5f, shadowColor)
        val muted = muteActiveSpring.target > 0.5f
        val routeActive = speakerActiveSpring.target > 0.5f
        muteGlyph?.update(Glyph.MUTE, if (muted) 0xEB10141A.toInt() else p.iconColor)
        speakerGlyph?.update(speakerGlyph?.glyph ?: Glyph.SPEAKER, if (routeActive) 0xEB10141A.toInt() else p.iconColor)
        endGlyph?.update(Glyph.END_CALL, 0xFAFFFFFF.toInt())
    }

    private fun applyGpuFrame(app: Context) {
        val p = palette ?: MercuryPalette.fromEnvironment(app, wallpaperColors, currentPhotoPalette, currentLiveColors)
        val weight = FloatingPillRules.shaderEffectsWeight(effectsLevel)

        // Check timer update once per second without per-frame layout churn.
        CallNotifications.shownOngoing(CallManager.all())?.second?.let { updateTimerText(app, it) }

        if (!expanded) {
            val s = minPressSpring.value
            minPillSurface?.let {
                it.scaleX = s
                it.scaleY = s
                it.updateShaderState(shaderTimeSec, p, weight, activeMix = 0f)
            }
        } else {
            val m = morphSpring.value.coerceIn(0f, 1.15f)
            val mClamped = m.coerceIn(0f, 1f)
            val baseScale = 0.86f + 0.14f * m
            val slideY = (1f - m) * -14f * app.resources.displayMetrics.density

            // Strictly GPU-composited transforms (translationY, scaleX, scaleY, alpha) on each of the 5 pieces.
            applyComponentTransform(photoView, baseScale * photoPressSpring.value, slideY, mClamped)
            applyComponentTransform(infoView, baseScale * infoPressSpring.value, slideY, mClamped)
            applyComponentTransform(muteView, baseScale * mutePressSpring.value, slideY, mClamped)
            applyComponentTransform(speakerView, baseScale * speakerPressSpring.value, slideY, mClamped)
            applyComponentTransform(endView, baseScale * endPressSpring.value, slideY, mClamped)

            photoView?.updateShaderState(shaderTimeSec, p, weight)
            infoView?.updateShaderState(shaderTimeSec, p, weight, activeMix = 0f)
            muteView?.updateShaderState(shaderTimeSec, p, weight, activeMix = muteActiveSpring.value)
            speakerView?.updateShaderState(shaderTimeSec, p, weight, activeMix = speakerActiveSpring.value)
            endView?.updateShaderState(shaderTimeSec, p, weight, activeMix = 0f)
        }
    }

    private fun applyComponentTransform(view: View?, scale: Float, translationY: Float, alpha: Float) {
        view ?: return
        view.scaleX = scale
        view.scaleY = scale
        view.translationY = translationY
        view.alpha = alpha
    }

    private fun invalidateGlassViews() {
        minPillSurface?.invalidate()
        photoView?.invalidate()
        infoView?.invalidate()
        muteView?.invalidate()
        speakerView?.invalidate()
        endView?.invalidate()
    }

    private fun syncTickerState() {
        val app = appContext ?: return stopTicker()
        val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val morphing = collapsingOut || liveColorMelting ||
            morphSpring.velocity != 0f || morphSpring.value != morphSpring.target ||
            minPressSpring.value != minPressSpring.target ||
            photoPressSpring.value != photoPressSpring.target ||
            infoPressSpring.value != infoPressSpring.target ||
            mutePressSpring.value != mutePressSpring.target ||
            speakerPressSpring.value != speakerPressSpring.target ||
            endPressSpring.value != endPressSpring.target ||
            muteActiveSpring.value != muteActiveSpring.target ||
            speakerActiveSpring.value != speakerActiveSpring.target

        val shouldRun = FloatingPillRules.shouldRunFluidTicker(
            attached = rootView != null,
            interactive = interactive,
            powerSaveMode = powerSaveMode,
            effectsLevel = effectsLevel,
            animationsEnabled = animationsEnabled,
            morphing = morphing,
        )
        if (shouldRun && !tickerRunning) {
            tickerRunning = true
            lastFrameNanos = 0L
            rootView?.let { RefreshRateHelper.applyToView(it, peakRefreshRate) }
            choreographer.postFrameCallback(frameCallback)
        } else if (!shouldRun && tickerRunning) {
            stopTicker()
            rootView?.let { RefreshRateHelper.applyToView(it, 0f) }
        }
    }

    private fun stopTicker() {
        if (tickerRunning) {
            choreographer.removeFrameCallback(frameCallback)
            tickerRunning = false
        }
        lastFrameNanos = 0L
    }

    private fun resizeMinimizedPill(app: Context) {
        val wm = windowManager ?: return
        val view = minPillSurface ?: return
        val params = layoutParams ?: return
        if (expanded) return
        val host = hostContext ?: app
        val density = app.resources.displayMetrics.density
        val metrics = displayMetricsInfo(wm, host)
        val pillH = dp(density, FloatingPillRules.MIN_PILL_HEIGHT_DP)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(dp(density, FloatingPillRules.MIN_PILL_MAX_DP), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(pillH, View.MeasureSpec.EXACTLY),
        )
        val pillW = view.measuredWidth.coerceIn(
            dp(density, FloatingPillRules.MIN_PILL_MIN_DP),
            dp(density, FloatingPillRules.MIN_PILL_MAX_DP),
        )
        val pos = computeMinimizedPosition(metrics, density, pillW, pillH)
        if (params.width != pillW || params.height != pillH || params.x != pos.first || params.y != pos.second) {
            params.width = pillW
            params.height = pillH
            params.x = pos.first
            params.y = pos.second
            runCatching { wm.updateViewLayout(view, params) }
        }
    }

    private fun repositionCurrent(app: Context) {
        val wm = windowManager ?: return
        val view = rootView ?: return
        val params = layoutParams ?: return
        val host = hostContext ?: app
        val density = app.resources.displayMetrics.density
        val metrics = displayMetricsInfo(wm, host)
        if (!expanded) {
            val pillW = params.width.coerceAtLeast(dp(density, FloatingPillRules.MIN_PILL_MIN_DP))
            val pillH = dp(density, FloatingPillRules.MIN_PILL_HEIGHT_DP)
            val pos = computeMinimizedPosition(metrics, density, pillW, pillH)
            if (params.x != pos.first || params.y != pos.second || params.height != pillH) {
                params.x = pos.first
                params.y = pos.second
                params.height = pillH
                runCatching { wm.updateViewLayout(view, params) }
            }
        } else {
            val yTop = FloatingPillRules.fallbackPillY(
                metrics.statusBarHeight,
                dp(density, EXPANDED_TOP_GAP_DP),
                dp(density, offsetYDp.toFloat()),
            )
            if (params.width != metrics.width || params.y != yTop) {
                params.width = metrics.width
                params.y = yTop
                runCatching { wm.updateViewLayout(view, params) }
            }
        }
    }

    private fun computeMinimizedPosition(
        metrics: DisplayMetricsInfo,
        density: Float,
        pillW: Int,
        pillH: Int,
    ): Pair<Int, Int> {
        val edgeMargin = dp(density, EDGE_MARGIN_DP)
        val clockClearance = dp(density, FloatingPillRules.DEFAULT_CLOCK_CLEARANCE_DP.toFloat())
        val offsetPx = dp(density, offsetDp.toFloat())
        val offsetYPx = dp(density, offsetYDp.toFloat())
        val x = FloatingPillRules.statusBarPillX(
            cutoutRightPx = metrics.cutoutLeftRightPx,
            clockClearancePx = clockClearance,
            offsetPx = offsetPx,
            screenWidthPx = metrics.width,
            pillWidthPx = pillW,
            edgeMarginPx = edgeMargin,
        )
        val y = if (currentMode == OverlayMode.ACCESSIBILITY_STATUS_BAR) {
            FloatingPillRules.statusBarPillY(metrics.statusBarHeight, pillH, offsetYPx)
        } else {
            FloatingPillRules.fallbackPillY(metrics.statusBarHeight, dp(density, FALLBACK_TOP_GAP_DP), offsetYPx)
        }
        return x to y
    }

    private fun openFullCallScreen(app: Context) {
        runCatching { InCallActivity.start(app) }
        hide()
    }

    private fun loadCallerPhotoAsync(app: Context, number: String?) {
        if (number.isNullOrBlank()) {
            currentPhotoPalette = null
            rebuildPalette(app)
            minBadgeView?.setPhoto(null)
            photoView?.setPhoto(null)
            return
        }
        if (photoCache.containsKey(number)) {
            currentPhotoPalette = photoPaletteCache[number]
            rebuildPalette(app)
            val cached = photoCache[number]
            minBadgeView?.setPhoto(cached)
            photoView?.setPhoto(cached)
            return
        }
        photoIo.execute {
            val bitmap = queryContactPhoto(app, number)
            val extracted = MercuryPalette.extractPhotoPalette(bitmap)
            main.post {
                photoCache[number] = bitmap
                photoPaletteCache[number] = extracted
                if (activeNumber == number) {
                    currentPhotoPalette = extracted
                    rebuildPalette(app)
                    minBadgeView?.setPhoto(bitmap)
                    photoView?.setPhoto(bitmap)
                }
            }
        }
    }

    private fun queryContactPhoto(context: Context, number: String): Bitmap? = runCatching {
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val resolver = context.contentResolver
        val photoUri = resolver.query(uri, arrayOf(ContactsContract.PhoneLookup.PHOTO_THUMBNAIL_URI), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?: return null
        resolver.openInputStream(Uri.parse(photoUri))?.use(BitmapFactory::decodeStream)
    }.getOrNull()

    private fun registerBackCallback(view: View, app: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val dispatcher = view.findOnBackInvokedDispatcher() ?: return
            val callback = OnBackInvokedCallback { collapseToMinimized(app) }
            runCatching {
                dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
                backCallback = callback
            }
        }
    }

    private fun unregisterBackCallback(view: View?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && view != null) {
            val cb = backCallback as? OnBackInvokedCallback
            if (cb != null) {
                runCatching { view.findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(cb) }
            }
        }
        backCallback = null
    }

    private fun registerWatchers(app: Context) {
        if (!watchersRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            ContextCompat.registerReceiver(app, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            watchersRegistered = true
        }
        if (!wallpaperListenerRegistered) {
            runCatching {
                WallpaperManager.getInstance(app).addOnColorsChangedListener(wallpaperListener, main)
                wallpaperListenerRegistered = true
            }
        }
        if (configCallbacks == null) {
            configCallbacks = object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    rebuildPalette(app)
                    repositionCurrent(app)
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = Unit
            }.also { app.registerComponentCallbacks(it) }
        }
    }

    private fun unregisterWatchers() {
        val app = appContext ?: return
        if (watchersRegistered) {
            runCatching { app.unregisterReceiver(systemReceiver) }
            watchersRegistered = false
        }
        if (wallpaperListenerRegistered) {
            runCatching { WallpaperManager.getInstance(app).removeOnColorsChangedListener(wallpaperListener) }
            wallpaperListenerRegistered = false
        }
        configCallbacks?.let {
            runCatching { app.unregisterComponentCallbacks(it) }
            configCallbacks = null
        }
    }

    private data class DisplayMetricsInfo(
        val width: Int,
        val statusBarHeight: Int,
        val cutoutLeftRightPx: Int,
    )

    private fun displayMetricsInfo(wm: WindowManager, context: Context): DisplayMetricsInfo {
        val statusRes = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallbackStatusH = if (statusRes > 0) context.resources.getDimensionPixelSize(statusRes) else 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars())
            val statusH = insets.top.takeIf { it > 0 } ?: fallbackStatusH
            val cutoutRects = metrics.windowInsets.displayCutout?.boundingRects.orEmpty().map {
                intArrayOf(it.left, it.top, it.right, it.bottom)
            }
            val leftCutout = FloatingPillRules.leftCutoutRightPx(cutoutRects, statusH, metrics.bounds.width())
            return DisplayMetricsInfo(metrics.bounds.width(), statusH, leftCutout)
        }
        val dm = context.resources.displayMetrics
        return DisplayMetricsInfo(dm.widthPixels, fallbackStatusH, 0)
    }

    private fun dp(density: Float, value: Float): Int = FloatingPillRules.dpToPx(density, value)

    /** Hardware-accelerated FrameLayout drawing a single pre-allocated semi-mercury AGSL shader. */
    private class MercurySurfaceView(
        context: Context,
        private val surface: SemiMercuryGlassSurface,
        private val radiusPx: Float,
    ) : FrameLayout(context) {
        private var timeSec = 0f
        private var pal = MercuryPalette.fromEnvironment(context)
        private var weight = 1f
        private var activeMix = 0f

        init {
            setWillNotDraw(false)
            background = null
        }

        fun updateShaderState(time: Float, palette: MercuryPalette, effectsWeight: Float, activeMix: Float = 0f) {
            timeSec = time
            pal = palette
            weight = effectsWeight
            this.activeMix = activeMix
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            surface.draw(
                canvas = canvas,
                width = width.toFloat(),
                height = height.toFloat(),
                radiusPx = radiusPx,
                timeSec = timeSec,
                palette = pal,
                effectsWeight = weight,
                activeMix = activeMix,
            )
            super.onDraw(canvas)
        }
    }

    /**
     * Circular caller photo view:
     * - When [miniCallBadge] is true (minimized 24dp status bar pill), draws a 20dp contact photo
     *   or a themed circular One Dialer call icon badge (green/amber/red status tint + white handset).
     * - Otherwise (expanded 5-part row), frames the contact photo or One Dialer app logo with the
     *   semi-mercury rim shader.
     */
    private class CirclePhotoView(
        context: Context,
        private val rimSurface: SemiMercuryGlassSurface?,
        private val miniCallBadge: Boolean = false,
    ) : FrameLayout(context) {
        private val photoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF00BD13.toInt()
        }
        private val shaderMatrix = Matrix()
        private var photoBitmap: Bitmap? = null
        private var bitmapShader: BitmapShader? = null
        private val fallbackView: View

        private var timeSec = 0f
        private var pal = MercuryPalette.fromEnvironment(context)
        private var weight = 1f

        init {
            setWillNotDraw(false)
            background = null
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
            fallbackView = if (miniCallBadge) {
                val iconPx = FloatingPillRules.dpToPx(resources.displayMetrics.density, 12f)
                CallGlyphView(context, Glyph.CALL, Color.WHITE).apply {
                    layoutParams = LayoutParams(iconPx, iconPx, Gravity.CENTER)
                }
            } else {
                ImageView(context).apply {
                    setImageResource(R.drawable.ic_launcher_foreground)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                }
            }
            addView(fallbackView)
        }

        fun setBadgeColor(color: Int) {
            if (badgePaint.color == color) return
            badgePaint.color = color
            invalidate()
        }

        fun setPhoto(bitmap: Bitmap?) {
            if (photoBitmap === bitmap) return
            photoBitmap = bitmap
            bitmapShader = bitmap?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            fallbackView.visibility = if (bitmap == null) View.VISIBLE else View.GONE
            invalidate()
        }

        fun updateShaderState(time: Float, palette: MercuryPalette, effectsWeight: Float) {
            timeSec = time
            pal = palette
            weight = effectsWeight
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = min(w, h) * 0.5f
            if (r <= 0f) return

            val bmp = photoBitmap
            val sh = bitmapShader
            if (miniCallBadge) {
                if (bmp == null || sh == null) {
                    canvas.drawCircle(w * 0.5f, h * 0.5f, r, badgePaint)
                    return
                }
            } else {
                // Subtle semi-mercury backdrop behind the One Dialer logo or photo edges.
                rimSurface?.draw(canvas, w, h, Float.POSITIVE_INFINITY, timeSec, pal, weight)
            }

            if (bmp != null && sh != null && bmp.width > 0 && bmp.height > 0) {
                val inset = if (miniCallBadge) 0f else 1.5f * resources.displayMetrics.density
                val innerR = (r - inset).coerceAtLeast(1f)
                val diameter = innerR * 2f
                val scale = maxOf(diameter / bmp.width, diameter / bmp.height)
                shaderMatrix.reset()
                shaderMatrix.setScale(scale, scale)
                shaderMatrix.postTranslate(
                    (w - bmp.width * scale) * 0.5f,
                    (h - bmp.height * scale) * 0.5f,
                )
                sh.setLocalMatrix(shaderMatrix)
                photoPaint.shader = sh
                canvas.drawCircle(w * 0.5f, h * 0.5f, innerR, photoPaint)
            }
        }
    }
}
