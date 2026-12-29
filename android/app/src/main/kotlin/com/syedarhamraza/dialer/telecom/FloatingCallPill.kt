package com.syedarhamraza.dialer.telecom

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallAudioState
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.syedarhamraza.dialer.AppLanguage
import com.syedarhamraza.dialer.DeviceTier
import com.syedarhamraza.dialer.InCallActivity
import com.syedarhamraza.dialer.MainActivity
import com.syedarhamraza.dialer.R
import com.syedarhamraza.dialer.telecom.CallGlyphView.Glyph
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native Kotlin `SYSTEM_ALERT_WINDOW` floating call pill shown when the active call screen is
 * minimized (Home, Recents, or another app) without booting a Flutter engine.
 *
 * - Collapsed: draggable edge-snapping Liquid Glass pill showing live status/timer. Single tap
 *   reopens [InCallActivity] full screen; long press expands into the 4×2 quick-control card.
 * - Expanded: 4×2 frosted glass card with Mute, Speaker, Keypad, Hold/Resume, Record (only when
 *   One Recorder is installed), Add call / Merge, Open, and End call.
 * - Visual effects follow `CallPrefs` (`callEffects`, `visualEffects`, `callGlass`, `callAnimations`)
 *   via [FloatingPillRules.resolveEffectsLevel] and [LiquidGlassDrawable].
 *
 * Main thread only (matching [CallManager]).
 */
object FloatingCallPill {
    private const val PREFS = "floating_pill"
    private const val KEY_SIDE = "side"
    private const val KEY_Y_RATIO = "y_ratio"

    private const val PILL_HEIGHT_DP = 44
    private const val PILL_MIN_WIDTH_DP = 108
    private const val PILL_MAX_WIDTH_DP = 188
    private const val EDGE_MARGIN_DP = 8
    private const val CARD_MAX_WIDTH_DP = 340
    private const val CARD_MARGIN_DP = 12
    private const val CARD_RADIUS_DP = 28f
    private const val SNAP_DURATION_MS = 260L
    private const val EXPAND_DURATION_MS = 220L
    private const val COLLAPSE_DURATION_MS = 160L
    private const val DEFAULT_Y_RATIO = 0.22f

    private val SPRING_EASE = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val main = Handler(Looper.getMainLooper())

    private var appContext: Context? = null
    private var windowManager: WindowManager? = null
    private var rootView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var expanded = false
    private var recordingBusy = false
    private var receiversRegistered = false
    private var configCallbacks: ComponentCallbacks? = null

    private var snapAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    // Collapsed view handles
    private var collapsedSurface: LinearLayout? = null
    private var collapsedGlass: LiquidGlassDrawable? = null
    private var collapsedBadge: FrameLayout? = null
    private var collapsedBadgeGlyph: CallGlyphView? = null
    private var collapsedStatus: TextView? = null
    private var collapsedMute: CallGlyphView? = null
    private var collapsedRecDot: View? = null

    // Expanded view handles
    private var expandedSurface: LinearLayout? = null
    private var expandedGlass: LiquidGlassDrawable? = null
    private var expandedDot: View? = null
    private var expandedRecDot: View? = null
    private var expandedTitle: TextView? = null
    private var expandedTimer: TextView? = null
    private var expandedCollapseBtn: FrameLayout? = null
    private var expandedDivider: View? = null
    private var expandedGridRow1: LinearLayout? = null
    private var expandedGridRow2: LinearLayout? = null
    private var activeCallId: String? = null
    private var pulseTarget: View? = null

    // Current style
    private var effectsLevel = "full"
    private var glassStyle = "soft"
    private var animationsEnabled = true

    private val timerTick = object : Runnable {
        override fun run() {
            val ctx = appContext ?: return
            val root = rootView ?: return
            if (!root.isAttachedToWindow) return
            val ongoing = CallNotifications.shownOngoing(CallManager.all()) ?: return hide()
            val call = ongoing.second
            val state = CallManager.stateOf(call)
            val connectTime = call.details.connectTimeMillis
            if (state == Call.STATE_ACTIVE && connectTime > 0L) {
                val elapsed = (System.currentTimeMillis() - connectTime).coerceAtLeast(0L)
                updateTimerText(ctx, elapsed, state)
                main.postDelayed(this, FloatingPillRules.nextTickDelayMs(elapsed))
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> hide()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> update(context)
            }
        }
    }

    /** Re-evaluates whether the pill should be shown, refreshed, or dismissed. */
    fun update(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { update(app) }
            return
        }

        val prefs = CallPrefs.read(app)
        val enabled = prefs["floatingCallPill"] == true
        val overlayAllowed = Settings.canDrawOverlays(app)
        val calls = CallManager.all()
        val ongoing = CallNotifications.shownOngoing(calls)
        val hasRinging = calls.any { CallManager.stateOf(it.second) == Call.STATE_RINGING }
        val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val keyguardLocked = app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked ?: false

        val show = FloatingPillRules.shouldShowPill(
            enabled = enabled,
            overlayAllowed = overlayAllowed,
            hasOngoingCall = ongoing != null,
            hasRingingCall = hasRinging,
            callScreenFullScreen = InCallActivity.isFullScreen,
            interactive = interactive,
            keyguardLocked = keyguardLocked,
        )
        if (!show || ongoing == null) {
            hide()
            return
        }

        readStyle(app, prefs)
        val (callId, call) = ongoing
        val callChanged = activeCallId != callId
        activeCallId = callId

        if (rootView == null) {
            expanded = false
            attach(app, callId, call)
        } else {
            if (callChanged) recordingBusy = false
            bind(app, callId, call)
        }
    }

    /** Refreshes visual-effects style and visibility after any relevant setting changes. */
    fun onSettingsChanged(context: Context) {
        val app = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { onSettingsChanged(app) }
            return
        }
        LiquidGlassDrawable.clearCache()
        val prefs = CallPrefs.read(app)
        readStyle(app, prefs)
        collapsedGlass?.updateStyle(effectsLevel, glassStyle)
        expandedGlass?.updateStyle(effectsLevel, glassStyle)
        applyElevation()
        update(app)
    }

    /** Removes the overlay immediately and stops all pending timer callbacks and animations. */
    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { hide() }
            return
        }
        main.removeCallbacks(timerTick)
        snapAnimator?.cancel()
        snapAnimator = null
        pulseAnimator?.cancel()
        pulseAnimator = null
        val wm = windowManager
        val view = rootView
        if (wm != null && view != null) {
            runCatching { wm.removeViewImmediate(view) }
                .onFailure { runCatching { wm.removeView(view) } }
        }
        unregisterWatchers()
        rootView = null
        layoutParams = null
        collapsedSurface = null
        collapsedGlass = null
        collapsedBadge = null
        collapsedBadgeGlyph = null
        collapsedStatus = null
        collapsedMute = null
        collapsedRecDot = null
        expandedSurface = null
        expandedGlass = null
        expandedDot = null
        expandedRecDot = null
        expandedTitle = null
        expandedTimer = null
        expandedCollapseBtn = null
        expandedDivider = null
        expandedGridRow1 = null
        expandedGridRow2 = null
        expanded = false
        activeCallId = null
        pulseTarget = null
        recordingBusy = false
    }

    private fun readStyle(context: Context, prefs: Map<String, Any>) {
        val defaultTier = fastDeviceTier(context)
        effectsLevel = FloatingPillRules.resolveEffectsLevel(
            callEffects = prefs["callEffects"] as? String,
            visualEffects = prefs["visualEffects"] as? String,
            defaultTier = defaultTier,
        )
        glassStyle = (prefs["callGlass"] as? String)?.takeIf { it in setOf("classic", "soft", "bold") } ?: "soft"
        val userAnim = prefs["callAnimations"] != false
        val systemScale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        animationsEnabled = userAnim && systemScale > 0f && effectsLevel != "off"
    }

    /** Fast non-EGL fallback tier until Flutter syncs the saved visual-effects settings. */
    private fun fastDeviceTier(context: Context): String {
        val activities = context.getSystemService(android.app.ActivityManager::class.java)
        val mem = android.app.ActivityManager.MemoryInfo().also { activities?.getMemoryInfo(it) }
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

    private fun attach(app: Context, callId: String, call: Call) {
        val wm = app.getSystemService(WindowManager::class.java) ?: return
        windowManager = wm
        val view = buildCollapsedView(app)
        bind(app, callId, call)
        val bounds = screenBounds(wm, app)
        val density = app.resources.displayMetrics.density
        val marginPx = dp(density, EDGE_MARGIN_DP)

        view.measure(
            View.MeasureSpec.makeMeasureSpec(bounds.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(dp(density, PILL_HEIGHT_DP), View.MeasureSpec.EXACTLY),
        )
        val pillW = view.measuredWidth.coerceAtLeast(dp(density, PILL_MIN_WIDTH_DP))
        val pillH = dp(density, PILL_HEIGHT_DP)
        val side = loadSide(app)
        val minY = bounds.safeTop + marginPx
        val maxY = (bounds.safeBottom - pillH - marginPx).coerceAtLeast(minY)
        val y = FloatingPillRules.yFromRatio(loadYRatio(app), minY, maxY)
        val x = FloatingPillRules.snappedX(side, bounds.width, pillW, marginPx)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            pillH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            windowAnimations = 0
        }

        val added = runCatching { wm.addView(view, params) }.isSuccess
        if (!added) {
            hide()
            return
        }

        rootView = view
        layoutParams = params
        applyElevation()
        registerWatchers(app)
        if (animationsEnabled) {
            view.alpha = 0f
            view.scaleX = 0.88f
            view.scaleY = 0.88f
            view.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(EXPAND_DURATION_MS)
                .setInterpolator(SPRING_EASE)
                .start()
        }
    }

    private fun swapToExpanded(app: Context) {
        val wm = windowManager ?: return
        val oldView = rootView ?: return
        val oldParams = layoutParams ?: return
        val ongoing = CallNotifications.shownOngoing(CallManager.all()) ?: return hide()
        val (callId, call) = ongoing

        snapAnimator?.cancel()
        val density = app.resources.displayMetrics.density
        val bounds = screenBounds(wm, app)
        val marginPx = dp(density, CARD_MARGIN_DP)
        val cardWidth = min(bounds.width - marginPx * 2, dp(density, CARD_MAX_WIDTH_DP))
        val pillY = oldParams.y
        val pillH = oldView.height.takeIf { it > 0 } ?: dp(density, PILL_HEIGHT_DP)

        val newView = buildExpandedView(app, cardWidth)
        newView.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bounds.height, View.MeasureSpec.AT_MOST),
        )
        val cardHeight = newView.measuredHeight
        val minY = bounds.safeTop + dp(density, EDGE_MARGIN_DP)
        val maxY = bounds.safeBottom - dp(density, EDGE_MARGIN_DP)
        val cardX = FloatingPillRules.expandedCardX(bounds.width, cardWidth)
        val cardY = FloatingPillRules.expandedCardY(pillY, pillH, cardHeight, minY, maxY)

        val newParams = WindowManager.LayoutParams(
            cardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = cardX
            y = cardY
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            windowAnimations = 0
        }

        val added = runCatching { wm.addView(newView, newParams) }.isSuccess
        if (!added) return
        runCatching { wm.removeViewImmediate(oldView) }.onFailure { runCatching { wm.removeView(oldView) } }

        // Clear collapsed references so bind only updates the expanded card.
        collapsedSurface = null
        collapsedGlass = null
        collapsedBadge = null
        collapsedBadgeGlyph = null
        collapsedStatus = null
        collapsedMute = null
        collapsedRecDot = null

        rootView = newView
        layoutParams = newParams
        expanded = true
        applyElevation()
        bind(app, callId, call)

        if (animationsEnabled) {
            newView.alpha = 0f
            newView.scaleX = 0.86f
            newView.scaleY = 0.86f
            newView.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(EXPAND_DURATION_MS)
                .setInterpolator(SPRING_EASE)
                .start()
        }
    }

    private fun swapToCollapsed(app: Context) {
        if (!expanded) return
        val wm = windowManager ?: return
        val oldView = rootView ?: return
        val ongoing = CallNotifications.shownOngoing(CallManager.all()) ?: return hide()
        val (callId, call) = ongoing

        val finishSwap = {
            if (rootView === oldView) {
                val density = app.resources.displayMetrics.density
                val bounds = screenBounds(wm, app)
                val marginPx = dp(density, EDGE_MARGIN_DP)
                val newView = buildCollapsedView(app)
                newView.measure(
                    View.MeasureSpec.makeMeasureSpec(bounds.width, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(dp(density, PILL_HEIGHT_DP), View.MeasureSpec.EXACTLY),
                )
                val pillW = newView.measuredWidth.coerceAtLeast(dp(density, PILL_MIN_WIDTH_DP))
                val pillH = dp(density, PILL_HEIGHT_DP)
                val minY = bounds.safeTop + marginPx
                val maxY = (bounds.safeBottom - pillH - marginPx).coerceAtLeast(minY)
                val newParams = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    pillH,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = FloatingPillRules.snappedX(loadSide(app), bounds.width, pillW, marginPx)
                    y = FloatingPillRules.yFromRatio(loadYRatio(app), minY, maxY)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                    windowAnimations = 0
                }
                val added = runCatching { wm.addView(newView, newParams) }.isSuccess
                if (added) {
                    runCatching { wm.removeViewImmediate(oldView) }.onFailure { runCatching { wm.removeView(oldView) } }
                    expandedSurface = null
                    expandedGlass = null
                    expandedDot = null
                    expandedRecDot = null
                    expandedTitle = null
                    expandedTimer = null
                    expandedCollapseBtn = null
                    expandedDivider = null
                    expandedGridRow1 = null
                    expandedGridRow2 = null
                    rootView = newView
                    layoutParams = newParams
                    expanded = false
                    applyElevation()
                    bind(app, callId, call)
                    if (animationsEnabled) {
                        newView.alpha = 0f
                        newView.scaleX = 0.88f
                        newView.scaleY = 0.88f
                        newView.animate().alpha(1f).scaleX(1f).scaleY(1f)
                            .setDuration(COLLAPSE_DURATION_MS)
                            .setInterpolator(SPRING_EASE)
                            .start()
                    }
                }
            }
        }

        if (animationsEnabled) {
            oldView.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f)
                .setDuration(COLLAPSE_DURATION_MS)
                .setInterpolator(SPRING_EASE)
                .withEndAction { finishSwap() }
                .start()
        } else {
            finishSwap()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCollapsedView(app: Context): View {
        val density = app.resources.displayMetrics.density
        val padStart = dp(density, 9)
        val padEnd = dp(density, 14)

        val surface = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumWidth = dp(density, PILL_MIN_WIDTH_DP)
            setPadding(padStart, 0, padEnd, 0)
            outlineProvider = pillOutlineProvider()
            clipToOutline = true
        }
        val glass = LiquidGlassDrawable(density, Float.POSITIVE_INFINITY, effectsLevel, glassStyle)
        surface.background = glass

        val badgeSize = dp(density, 26)
        val badge = FrameLayout(app).apply {
            layoutParams = LinearLayout.LayoutParams(badgeSize, badgeSize).apply {
                marginEnd = dp(density, 8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(LiquidGlassDrawable.ANSWER_GREEN)
            }
        }
        val badgeGlyph = CallGlyphView(app, Glyph.PHONE, Color.WHITE).apply {
            val iconPx = dp(density, 14)
            layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
        }
        badge.addView(badgeGlyph)
        surface.addView(badge)

        val status = TextView(app).apply {
            setTextColor(0xF2FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(density, PILL_MAX_WIDTH_DP - 60)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        surface.addView(status)

        val muteGlyph = CallGlyphView(app, Glyph.MUTE, 0xFFFF8A80.toInt()).apply {
            val size = dp(density, 14)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(density, 6)
            }
            visibility = View.GONE
        }
        surface.addView(muteGlyph)

        val recDot = View(app).apply {
            val size = dp(density, 7)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = dp(density, 6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(LiquidGlassDrawable.RECORD_RED)
            }
            visibility = View.GONE
        }
        surface.addView(recDot)

        surface.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                when (action) {
                    AccessibilityNodeInfo.ACTION_CLICK -> {
                        openFullCallScreen(app)
                        return true
                    }
                    AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                        swapToExpanded(app)
                        return true
                    }
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }

        attachPillTouchListener(app, surface)

        collapsedSurface = surface
        collapsedGlass = glass
        collapsedBadge = badge
        collapsedBadgeGlyph = badgeGlyph
        collapsedStatus = status
        collapsedMute = muteGlyph
        collapsedRecDot = recDot
        return surface
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachPillTouchListener(app: Context, view: View) {
        val touchSlop = ViewConfiguration.get(app).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        val flingThreshold = dp(app.resources.displayMetrics.density, 520).toFloat()

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        var velocityTracker: VelocityTracker? = null

        val longPressRunnable = Runnable {
            if (!dragging && rootView === view && !expanded) {
                longPressed = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                swapToExpanded(app)
            }
        }

        view.setOnTouchListener { v, event ->
            val wm = windowManager ?: return@setOnTouchListener false
            val params = layoutParams ?: return@setOnTouchListener false
            val density = app.resources.displayMetrics.density
            val marginPx = dp(density, EDGE_MARGIN_DP)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragging = false
                    longPressed = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }
                    main.removeCallbacks(longPressRunnable)
                    main.postDelayed(longPressRunnable, longPressTimeout)
                    if (animationsEnabled) {
                        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(100L).start()
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                        main.removeCallbacks(longPressRunnable)
                        if (animationsEnabled) {
                            v.animate().scaleX(1.02f).scaleY(1.02f).setDuration(100L).start()
                        }
                    }
                    if (dragging && !longPressed) {
                        val bounds = screenBounds(wm, app)
                        val minY = bounds.safeTop + marginPx
                        val maxY = (bounds.safeBottom - v.height - marginPx).coerceAtLeast(minY)
                        val minX = -dp(density, 12)
                        val maxX = (bounds.width - v.width + dp(density, 12)).coerceAtLeast(minX)
                        params.x = (startX + dx.roundToInt()).coerceIn(minX, maxX)
                        params.y = FloatingPillRules.clampY(startY + dy.roundToInt(), minY, maxY)
                        runCatching { wm.updateViewLayout(v, params) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPressRunnable)
                    if (animationsEnabled) {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(SPRING_EASE).start()
                    }
                    val vx = velocityTracker?.let {
                        it.addMovement(event)
                        it.computeCurrentVelocity(1000)
                        it.xVelocity
                    } ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null

                    if (longPressed) {
                        true
                    } else if (dragging) {
                        snapPillToEdge(app, v, params, vx, flingThreshold)
                        true
                    } else {
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        openFullCallScreen(app)
                        true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPressRunnable)
                    if (animationsEnabled) {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(SPRING_EASE).start()
                    }
                    velocityTracker?.recycle()
                    velocityTracker = null
                    if (dragging && !longPressed) {
                        snapPillToEdge(app, v, params, 0f, flingThreshold)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun snapPillToEdge(
        app: Context,
        view: View,
        params: WindowManager.LayoutParams,
        velocityX: Float,
        flingThreshold: Float,
    ) {
        val wm = windowManager ?: return
        val density = app.resources.displayMetrics.density
        val marginPx = dp(density, EDGE_MARGIN_DP)
        val bounds = screenBounds(wm, app)
        val viewW = view.width.takeIf { it > 0 } ?: dp(density, PILL_MIN_WIDTH_DP)
        val viewH = view.height.takeIf { it > 0 } ?: dp(density, PILL_HEIGHT_DP)
        val minY = bounds.safeTop + marginPx
        val maxY = (bounds.safeBottom - viewH - marginPx).coerceAtLeast(minY)
        val centerX = params.x + viewW / 2f
        val targetSide = FloatingPillRules.snapSide(centerX, bounds.width, velocityX, flingThreshold)
        val targetX = FloatingPillRules.snappedX(targetSide, bounds.width, viewW, marginPx)
        val targetY = FloatingPillRules.clampY(params.y, minY, maxY)
        savePosition(app, targetSide, FloatingPillRules.ratioFromY(targetY, minY, maxY))

        params.y = targetY
        if (!animationsEnabled || params.x == targetX) {
            params.x = targetX
            runCatching { wm.updateViewLayout(view, params) }
            return
        }
        snapAnimator?.cancel()
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = SNAP_DURATION_MS
            interpolator = SPRING_EASE
            addUpdateListener { anim ->
                if (rootView !== view) {
                    cancel()
                    return@addUpdateListener
                }
                params.x = anim.animatedValue as Int
                runCatching { wm.updateViewLayout(view, params) }
            }
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildExpandedView(app: Context, cardWidth: Int): View {
        val density = app.resources.displayMetrics.density
        val padH = dp(density, 14)
        val padV = dp(density, 12)

        val surface = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            outlineProvider = cardOutlineProvider(CARD_RADIUS_DP * density)
            clipToOutline = true
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    swapToCollapsed(app)
                    true
                } else {
                    false
                }
            }
        }
        val glass = LiquidGlassDrawable(density, CARD_RADIUS_DP, effectsLevel, glassStyle)
        surface.background = glass

        // Header row: status dot, caller name, live timer, collapse chevron.
        val header = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(density, 36)
            setPadding(dp(density, 2), 0, 0, dp(density, 10))
            setOnClickListener { openFullCallScreen(app) }
        }
        val dotSize = dp(density, 8)
        val dot = View(app).apply {
            layoutParams = LinearLayout.LayoutParams(dotSize, dotSize).apply {
                marginEnd = dp(density, 8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(LiquidGlassDrawable.ANSWER_GREEN)
            }
        }
        header.addView(dot)

        val title = TextView(app).apply {
            setTextColor(0xF2FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(density, 8)
            }
        }
        header.addView(title)

        val recDot = View(app).apply {
            val size = dp(density, 7)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(density, 6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(LiquidGlassDrawable.RECORD_RED)
            }
            visibility = View.GONE
        }
        header.addView(recDot)

        val timer = TextView(app).apply {
            setTextColor(0xB8FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(density, 6) }
        }
        header.addView(timer)

        val collapseSize = dp(density, 30)
        val collapseBtn = FrameLayout(app).apply {
            layoutParams = LinearLayout.LayoutParams(collapseSize, collapseSize)
            background = LiquidGlassDrawable(density, Float.POSITIVE_INFINITY, effectsLevel, glassStyle)
            isClickable = true
            isFocusable = true
            setOnClickListener { swapToCollapsed(app) }
            addView(
                CallGlyphView(app, Glyph.COLLAPSE, 0xE6FFFFFF.toInt()).apply {
                    val iconPx = dp(density, 16)
                    layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
                },
            )
        }
        header.addView(collapseBtn)
        surface.addView(header)

        val divider = View(app).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1.coerceAtLeast(dp(density, 1) / 2))
            setBackgroundColor(0x22FFFFFF)
        }
        surface.addView(divider)

        val row1 = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(cardWidth - padH * 2, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(density, 12)
            }
        }
        val row2 = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(cardWidth - padH * 2, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(density, 10)
            }
        }
        surface.addView(row1)
        surface.addView(row2)

        expandedSurface = surface
        expandedGlass = glass
        expandedDot = dot
        expandedRecDot = recDot
        expandedTitle = title
        expandedTimer = timer
        expandedCollapseBtn = collapseBtn
        expandedDivider = divider
        expandedGridRow1 = row1
        expandedGridRow2 = row2
        return surface
    }

    private fun bind(app: Context, callId: String, call: Call) {
        val localized = AppLanguage.localized(app)
        val res = localized.resources
        val state = CallManager.stateOf(call)
        val details = call.details
        val audio = CallManager.service?.let {
            @Suppress("DEPRECATION") // CallAudioState still reports the route on API 34+
            it.callAudioState
        }
        val muted = audio?.isMuted == true
        val route = audio?.route ?: CallAudioState.ROUTE_EARPIECE
        val onSpeaker = route == CallAudioState.ROUTE_SPEAKER
        val holding = state == Call.STATE_HOLDING
        val canHold = details.can(Call.Details.CAPABILITY_HOLD)
        val canMerge = CallManager.all().size > 1 &&
            (call.conferenceableCalls.isNotEmpty() || details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE))
        val recorder = RecorderCompanion.snapshot()
        val recorderInstalled = recorder != null
        val recording = recorder?.get("recording") == true
        val recorderReady = recorder?.get("ready") == true

        val caller = (if (details.hasProperty(Call.Details.PROPERTY_CONFERENCE)) res.getString(R.string.conference_call) else null)
            ?: NetworkNames.caller(app, details)
            ?: res.getString(R.string.unknown)

        val statusColor = if (holding) LiquidGlassDrawable.HOLD_AMBER else LiquidGlassDrawable.ANSWER_GREEN
        val connectTime = details.connectTimeMillis
        val elapsed = if (state == Call.STATE_ACTIVE && connectTime > 0L) {
            (System.currentTimeMillis() - connectTime).coerceAtLeast(0L)
        } else {
            0L
        }

        if (!expanded) {
            collapsedGlass?.updateStyle(effectsLevel, glassStyle)
            (collapsedBadge?.background as? GradientDrawable)?.setColor(statusColor)
            collapsedBadgeGlyph?.update(if (holding) Glyph.HOLD else Glyph.PHONE, Color.WHITE)
            collapsedMute?.visibility = if (muted) View.VISIBLE else View.GONE
            collapsedRecDot?.visibility = if (recording) View.VISIBLE else View.GONE
            updateTimerText(app, elapsed, state)
            updatePulse(recording)
        } else {
            expandedGlass?.updateStyle(effectsLevel, glassStyle)
            (expandedDot?.background as? GradientDrawable)?.setColor(statusColor)
            expandedTitle?.text = caller
            expandedRecDot?.visibility = if (recording) View.VISIBLE else View.GONE
            expandedCollapseBtn?.contentDescription = res.getString(R.string.pill_collapse)
            updateTimerText(app, elapsed, state)
            updatePulse(recording)

            val row1 = expandedGridRow1
            val row2 = expandedGridRow2
            if (row1 != null && row2 != null) {
                populateGrid(
                    app = app,
                    res = res,
                    row1 = row1,
                    row2 = row2,
                    callId = callId,
                    call = call,
                    state = state,
                    muted = muted,
                    route = route,
                    onSpeaker = onSpeaker,
                    holding = holding,
                    canHold = canHold,
                    canMerge = canMerge,
                    recorderInstalled = recorderInstalled,
                    recording = recording,
                    recorderReady = recorderReady,
                )
            }
        }

        main.removeCallbacks(timerTick)
        if (state == Call.STATE_ACTIVE && connectTime > 0L) {
            main.postDelayed(timerTick, FloatingPillRules.nextTickDelayMs(elapsed))
        }
    }

    private fun populateGrid(
        app: Context,
        res: android.content.res.Resources,
        row1: LinearLayout,
        row2: LinearLayout,
        callId: String,
        call: Call,
        state: Int,
        muted: Boolean,
        route: Int,
        onSpeaker: Boolean,
        holding: Boolean,
        canHold: Boolean,
        canMerge: Boolean,
        recorderInstalled: Boolean,
        recording: Boolean,
        recorderReady: Boolean,
    ) {
        row1.removeAllViews()
        row2.removeAllViews()

        val routeGlyph = when (route) {
            CallAudioState.ROUTE_BLUETOOTH -> Glyph.BLUETOOTH
            CallAudioState.ROUTE_WIRED_HEADSET -> Glyph.HEADSET
            else -> Glyph.SPEAKER
        }
        val canRecord = recording || (recorderReady && state == Call.STATE_ACTIVE && !recordingBusy)

        // Row 1: Mute, Speaker, Keypad, Hold/Resume
        row1.addView(
            actionCell(
                app = app,
                glyph = Glyph.MUTE,
                label = res.getString(R.string.pill_mute),
                contentDescription = res.getString(if (muted) R.string.pill_unmute else R.string.pill_mute),
                active = muted,
                enabled = true,
                onClick = { CallManager.service?.setMuted(!muted) },
            ),
        )
        row1.addView(
            actionCell(
                app = app,
                glyph = routeGlyph,
                label = res.getString(R.string.speaker),
                contentDescription = res.getString(if (onSpeaker) R.string.speaker_off else R.string.speaker),
                active = route != CallAudioState.ROUTE_EARPIECE,
                enabled = true,
                onClick = {
                    CallManager.service?.let { svc ->
                        @Suppress("DEPRECATION")
                        val currentlySpeaker = svc.callAudioState?.route == CallAudioState.ROUTE_SPEAKER
                        svc.setAudioRoute(
                            if (currentlySpeaker) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER,
                        )
                    }
                },
            ),
        )
        row1.addView(
            actionCell(
                app = app,
                glyph = Glyph.KEYPAD,
                label = res.getString(R.string.pill_keypad),
                contentDescription = res.getString(R.string.pill_keypad),
                active = false,
                enabled = true,
                onClick = { openFullCallScreen(app, showDialpad = true) },
            ),
        )
        row1.addView(
            actionCell(
                app = app,
                glyph = Glyph.HOLD,
                label = res.getString(if (holding) R.string.pill_resume else R.string.pill_hold),
                contentDescription = res.getString(if (holding) R.string.pill_resume else R.string.pill_hold),
                active = holding,
                enabled = canHold || holding,
                onClick = {
                    val target = CallManager.get(callId) ?: call
                    if (holding) target.unhold() else target.hold()
                },
            ),
        )

        // Row 2: [Record if One Recorder installed], Add call/Merge, Open, [Minimize if no recorder], End
        if (recorderInstalled) {
            row2.addView(
                actionCell(
                    app = app,
                    glyph = Glyph.RECORD,
                    label = res.getString(if (recording) R.string.pill_stop_recording else R.string.pill_record),
                    contentDescription = res.getString(if (recording) R.string.pill_stop_recording else R.string.pill_record),
                    active = recording,
                    activeTint = LiquidGlassDrawable.RECORD_RED,
                    enabled = canRecord,
                    onClick = {
                        if (recordingBusy) return@actionCell
                        recordingBusy = true
                        update(app)
                        RecorderCompanion.toggleAsync(app) {
                            recordingBusy = false
                            update(app)
                        }
                    },
                ),
            )
        }
        row2.addView(
            if (canMerge) {
                actionCell(
                    app = app,
                    glyph = Glyph.MERGE,
                    label = res.getString(R.string.pill_merge),
                    contentDescription = res.getString(R.string.pill_merge),
                    active = false,
                    enabled = true,
                    onClick = {
                        val target = CallManager.get(callId) ?: call
                        target.conferenceableCalls.firstOrNull()?.let(target::conference)
                            ?: target.mergeConference()
                    },
                )
            } else {
                actionCell(
                    app = app,
                    glyph = Glyph.ADD_CALL,
                    label = res.getString(R.string.pill_add_call),
                    contentDescription = res.getString(R.string.pill_add_call),
                    active = false,
                    enabled = true,
                    onClick = {
                        openDialer(app)
                        swapToCollapsed(app)
                    },
                )
            },
        )
        row2.addView(
            actionCell(
                app = app,
                glyph = Glyph.OPEN,
                label = res.getString(R.string.pill_open),
                contentDescription = res.getString(R.string.pill_open),
                active = false,
                enabled = true,
                onClick = { openFullCallScreen(app) },
            ),
        )
        if (!recorderInstalled) {
            row2.addView(
                actionCell(
                    app = app,
                    glyph = Glyph.COLLAPSE,
                    label = res.getString(R.string.pill_collapse),
                    contentDescription = res.getString(R.string.pill_collapse),
                    active = false,
                    enabled = true,
                    onClick = { swapToCollapsed(app) },
                ),
            )
        }
        row2.addView(
            actionCell(
                app = app,
                glyph = Glyph.END_CALL,
                label = res.getString(R.string.pill_end),
                contentDescription = res.getString(R.string.hang_up),
                active = true,
                activeTint = LiquidGlassDrawable.END_RED,
                enabled = true,
                onClick = {
                    val target = CallManager.get(callId) ?: call
                    target.disconnect()
                    hide()
                },
            ),
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun actionCell(
        app: Context,
        glyph: Glyph,
        label: String,
        contentDescription: String,
        active: Boolean,
        enabled: Boolean,
        activeTint: Int? = null,
        onClick: () -> Unit,
    ): View {
        val density = app.resources.displayMetrics.density
        val cell = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isEnabled = enabled
            isClickable = enabled
            isFocusable = enabled
            this.contentDescription = contentDescription
            alpha = if (enabled) 1f else 0.42f
        }
        val circleSize = dp(density, 46)
        val tint = when {
            activeTint != null && active -> activeTint
            active -> LiquidGlassDrawable.LIT_WHITE
            else -> null
        }
        val iconColor = when {
            activeTint != null && active -> Color.WHITE
            active -> LiquidGlassDrawable.LIT_GLYPH
            else -> Color.WHITE
        }
        val circle = FrameLayout(app).apply {
            layoutParams = LinearLayout.LayoutParams(circleSize, circleSize)
            background = LiquidGlassDrawable(density, Float.POSITIVE_INFINITY, effectsLevel, glassStyle, tintColor = tint)
            if (effectsLevel == "full" && active && activeTint != null) {
                elevation = 4f * density
            }
            addView(
                CallGlyphView(app, glyph, iconColor).apply {
                    val iconPx = dp(density, 22)
                    layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
                },
            )
        }
        cell.addView(circle)

        val text = TextView(app).apply {
            text = label
            setTextColor(if (enabled) 0xCCFFFFFF.toInt() else 0x80FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(density, 5)
                marginStart = dp(density, 2)
                marginEnd = dp(density, 2)
            }
        }
        cell.addView(text)

        if (enabled) {
            cell.setOnTouchListener { _, event ->
                if (animationsEnabled) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> circle.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90L).start()
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            circle.animate().scaleX(1f).scaleY(1f).setDuration(150L).setInterpolator(SPRING_EASE).start()
                    }
                }
                false
            }
            cell.setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }
        return cell
    }

    private fun updateTimerText(app: Context, elapsedMillis: Long, state: Int) {
        val res = AppLanguage.localized(app).resources
        val text = when (state) {
            Call.STATE_HOLDING -> res.getString(R.string.on_hold)
            Call.STATE_ACTIVE -> FloatingPillRules.formatCallTimer(elapsedMillis)
            else -> res.getString(R.string.island_calling)
        }
        collapsedStatus?.text = text
        expandedTimer?.text = text
        collapsedSurface?.contentDescription = if (state == Call.STATE_ACTIVE) {
            res.getString(R.string.pill_a11y_open_timed, text)
        } else {
            res.getString(R.string.pill_a11y_open)
        }
    }

    private fun updatePulse(recording: Boolean) {
        val target = if (expanded) expandedRecDot else collapsedRecDot
        if (!recording || !animationsEnabled || target == null) {
            pulseAnimator?.cancel()
            pulseAnimator = null
            pulseTarget?.alpha = 1f
            pulseTarget = null
            target?.alpha = 1f
            return
        }
        if (pulseTarget === target && pulseAnimator?.isRunning == true) return
        pulseAnimator?.cancel()
        pulseTarget?.alpha = 1f
        pulseTarget = target
        pulseAnimator = ValueAnimator.ofFloat(1f, 0.35f).apply {
            duration = 750L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim -> target.alpha = anim.animatedValue as Float }
            start()
        }
    }

    private fun applyElevation() {
        val view = rootView ?: return
        val density = view.resources.displayMetrics.density
        view.elevation = when (effectsLevel) {
            "full" -> dp(density, if (expanded) 14 else 8).toFloat()
            "reduced" -> dp(density, if (expanded) 6 else 3).toFloat()
            else -> 0f
        }
    }

    private fun openFullCallScreen(app: Context, showDialpad: Boolean = false) {
        runCatching { InCallActivity.start(app, showDialpad = showDialpad) }
        hide()
    }

    private fun openDialer(app: Context) {
        runCatching {
            app.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.parse("tel:"), app, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun registerWatchers(app: Context) {
        if (!receiversRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(app, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiversRegistered = true
        }
        if (configCallbacks == null) {
            configCallbacks = object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    repositionForBounds(app)
                }

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = Unit
            }.also { app.registerComponentCallbacks(it) }
        }
    }

    private fun unregisterWatchers() {
        val app = appContext ?: return
        if (receiversRegistered) {
            runCatching { app.unregisterReceiver(screenReceiver) }
            receiversRegistered = false
        }
        configCallbacks?.let {
            runCatching { app.unregisterComponentCallbacks(it) }
            configCallbacks = null
        }
    }

    private fun repositionForBounds(app: Context) {
        val wm = windowManager ?: return
        val view = rootView ?: return
        val params = layoutParams ?: return
        val density = app.resources.displayMetrics.density
        val bounds = screenBounds(wm, app)
        if (expanded) {
            val marginPx = dp(density, CARD_MARGIN_DP)
            val cardW = min(bounds.width - marginPx * 2, dp(density, CARD_MAX_WIDTH_DP))
            params.width = cardW
            params.x = FloatingPillRules.expandedCardX(bounds.width, cardW)
            val minY = bounds.safeTop + dp(density, EDGE_MARGIN_DP)
            val maxY = bounds.safeBottom - dp(density, EDGE_MARGIN_DP)
            params.y = FloatingPillRules.expandedCardY(params.y, view.height, view.height, minY, maxY)
        } else {
            val marginPx = dp(density, EDGE_MARGIN_DP)
            val viewW = view.width.takeIf { it > 0 } ?: dp(density, PILL_MIN_WIDTH_DP)
            val viewH = view.height.takeIf { it > 0 } ?: dp(density, PILL_HEIGHT_DP)
            val minY = bounds.safeTop + marginPx
            val maxY = (bounds.safeBottom - viewH - marginPx).coerceAtLeast(minY)
            params.x = FloatingPillRules.snappedX(loadSide(app), bounds.width, viewW, marginPx)
            params.y = FloatingPillRules.yFromRatio(loadYRatio(app), minY, maxY)
        }
        runCatching { wm.updateViewLayout(view, params) }
    }

    private data class Bounds(val width: Int, val height: Int, val safeTop: Int, val safeBottom: Int)

    private fun screenBounds(wm: WindowManager, context: Context): Bounds {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = wm.currentWindowMetrics
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val rect = metrics.bounds
            return Bounds(
                width = rect.width(),
                height = rect.height(),
                safeTop = insets.top,
                safeBottom = rect.height() - insets.bottom,
            )
        }
        val dm = context.resources.displayMetrics
        val statusRes = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val navRes = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        val top = if (statusRes > 0) context.resources.getDimensionPixelSize(statusRes) else 0
        val bottom = if (navRes > 0) context.resources.getDimensionPixelSize(navRes) else 0
        return Bounds(dm.widthPixels, dm.heightPixels, top, dm.heightPixels - bottom)
    }

    private fun pillOutlineProvider() = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val r = min(view.width, view.height) / 2f
            outline.setRoundRect(0, 0, view.width, view.height, r)
        }
    }

    private fun cardOutlineProvider(radiusPx: Float) = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun loadSide(context: Context): FloatingPillRules.Side {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SIDE, "RIGHT")
        return if (raw == "LEFT") FloatingPillRules.Side.LEFT else FloatingPillRules.Side.RIGHT
    }

    private fun loadYRatio(context: Context): Float =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(KEY_Y_RATIO, DEFAULT_Y_RATIO)

    private fun savePosition(context: Context, side: FloatingPillRules.Side, yRatio: Float) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SIDE, side.name)
            .putFloat(KEY_Y_RATIO, yRatio)
            .apply()
    }

    private fun dp(density: Float, value: Int): Int = (value * density).roundToInt()
}
