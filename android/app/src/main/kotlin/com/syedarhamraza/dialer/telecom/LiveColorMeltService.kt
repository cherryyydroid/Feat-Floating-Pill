package com.syedarhamraza.dialer.telecom

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import com.syedarhamraza.dialer.AppLanguage
import com.syedarhamraza.dialer.R

/**
 * Opt-in, session-scoped foreground service for "Live screen/video color melt".
 *
 * - Strictly OFF by default: normal calls never touch `MediaProjection` or show consent popups.
 * - Captures only a tiny `16×32` downsampled frame buffer strictly in RAM (zero disk writes, zero
 *   recording, zero encoding, zero network transmission) and immediately closes every image frame.
 * - Tears down immediately on `onStop()`, revocation, toggle-off, or call completion, falling
 *   back silently to the wallpaper / contact-photo / theme palette shader.
 */
class LiveColorMeltService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var pixelBuf = IntArray(SAMPLE_W * SAMPLE_H)
    private val regionBuf = IntArray(3)
    private var lastSampleMs = 0L
    private var stopped = false

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            teardownAndStopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            teardownAndStopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode == 0 || data == null) {
            teardownAndStopSelf()
            return START_NOT_STICKY
        }

        stopped = false
        ensureChannel(this)
        val notification = buildNotification(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            }.onFailure {
                teardownAndStopSelf()
                return START_NOT_STICKY
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val mp = runCatching {
            val mgr = getSystemService(MediaProjectionManager::class.java)
            mgr?.getMediaProjection(resultCode, data)
        }.getOrNull()
        if (mp == null) {
            teardownAndStopSelf()
            return START_NOT_STICKY
        }

        releaseMediaObjects()
        projection = mp
        val thread = HandlerThread("pill-color-melt").also { it.start() }
        workerThread = thread
        val handler = Handler(thread.looper)
        workerHandler = handler

        mp.registerCallback(projectionCallback, handler)
        val reader = ImageReader.newInstance(SAMPLE_W, SAMPLE_H, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> handleFrame(r) }, handler)

        val display = runCatching {
            mp.createVirtualDisplay(
                "pill_color_melt",
                SAMPLE_W,
                SAMPLE_H,
                1,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                handler,
            )
        }.getOrNull()
        if (display == null) {
            teardownAndStopSelf()
            return START_NOT_STICKY
        }
        virtualDisplay = display
        isRunning = true
        sawCallInSession = CallManager.all().isNotEmpty()
        CallPrefs.write(this, "floatingPillLiveColorMelt", true)
        return START_NOT_STICKY
    }

    private fun handleFrame(reader: ImageReader) {
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (stopped) return
            val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
            if (!interactive) return
            val now = SystemClock.uptimeMillis()
            if (now - lastSampleMs < SAMPLE_INTERVAL_MS) return
            lastSampleMs = now

            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val w = minOf(image.width, SAMPLE_W)
            val h = minOf(image.height, SAMPLE_H)
            if (pixelBuf.size < w * h) pixelBuf = IntArray(w * h)

            var outIdx = 0
            for (y in 0 until h) {
                val rowBase = y * rowStride
                for (x in 0 until w) {
                    val idx = rowBase + x * pixelStride
                    if (idx + 2 >= buffer.limit()) break
                    val r = buffer.get(idx).toInt() and 0xFF
                    val g = buffer.get(idx + 1).toInt() and 0xFF
                    val b = buffer.get(idx + 2).toInt() and 0xFF
                    pixelBuf[outIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            if (outIdx == w * h && FloatingPillRules.sampleRegionalColors(pixelBuf, w, h, regionBuf)) {
                FloatingCallPill.onLiveScreenColors(regionBuf[0], regionBuf[1], regionBuf[2])
            }
        } finally {
            image.close()
        }
    }

    private fun releaseMediaObjects() {
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching {
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        }
        imageReader = null
        val mp = projection
        projection = null
        if (mp != null) {
            runCatching { mp.unregisterCallback(projectionCallback) }
            runCatching { mp.stop() }
        }
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
    }

    private fun teardownAndStopSelf() {
        if (stopped) return
        stopped = true
        isRunning = false
        sawCallInSession = false
        releaseMediaObjects()
        CallPrefs.write(this, "floatingPillLiveColorMelt", false)
        FloatingCallPill.onLiveScreenColorsStopped()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        } else {
            @Suppress("DEPRECATION")
            runCatching { stopForeground(true) }
        }
        stopSelf()
    }

    override fun onDestroy() {
        teardownAndStopSelf()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "live_color_melt"
        private const val NOTIFICATION_ID = 4107
        private const val SAMPLE_W = 16
        private const val SAMPLE_H = 32
        private const val SAMPLE_INTERVAL_MS = 100L // ~10Hz sampling; 120Hz Choreographer lerps smoothly
        private const val ACTION_START = "com.syedarhamraza.dialer.LIVE_COLOR_MELT_START"
        private const val ACTION_STOP = "com.syedarhamraza.dialer.LIVE_COLOR_MELT_STOP"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var sawCallInSession: Boolean = false

        fun start(context: Context, resultCode: Int, data: Intent): Boolean {
            val intent = Intent(context, LiveColorMeltService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            return runCatching {
                context.startForegroundService(intent)
                true
            }.getOrElse {
                CallPrefs.write(context, "floatingPillLiveColorMelt", false)
                FloatingCallPill.onLiveScreenColorsStopped()
                false
            }
        }

        fun stop(context: Context) {
            if (!isRunning) {
                CallPrefs.write(context, "floatingPillLiveColorMelt", false)
                FloatingCallPill.onLiveScreenColorsStopped()
                return
            }
            runCatching {
                context.startService(
                    Intent(context, LiveColorMeltService::class.java).setAction(ACTION_STOP),
                )
            }.onFailure {
                isRunning = false
                sawCallInSession = false
                CallPrefs.write(context, "floatingPillLiveColorMelt", false)
                FloatingCallPill.onLiveScreenColorsStopped()
            }
        }

        /** Ends the session-scoped projection automatically once the call finishes. */
        fun onCallsChanged(context: Context, hasCalls: Boolean) {
            if (!isRunning) return
            if (hasCalls) {
                sawCallInSession = true
            } else if (sawCallInSession) {
                stop(context)
            }
        }

        private fun ensureChannel(context: Context) {
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            val localized = AppLanguage.localized(context)
            val channel = NotificationChannel(
                CHANNEL_ID,
                localized.getString(R.string.pill_live_melt_channel),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            mgr.createNotificationChannel(channel)
        }

        private fun buildNotification(context: Context): Notification {
            val localized = AppLanguage.localized(context)
            return Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_call)
                .setContentTitle(localized.getString(R.string.pill_live_melt_notification_title))
                .setContentText(localized.getString(R.string.pill_live_melt_notification_text))
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build()
        }
    }
}
