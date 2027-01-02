package com.syedarhamraza.dialer.telecom

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Minimal, privacy-locked [AccessibilityService] used solely to host the minimized floating call
 * pill in a `TYPE_ACCESSIBILITY_OVERLAY` window above the status bar beside the clock.
 *
 * It subscribes to zero accessibility events (`accessibilityEventTypes=""`), disables window
 * content inspection (`canRetrieveWindowContent="false"`), never logs anything, and forwards no
 * screen state anywhere.
 */
class CallPillOverlayService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        FloatingCallPill.onOverlayHostChanged(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
            FloatingCallPill.onOverlayHostChanged(applicationContext)
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            FloatingCallPill.onOverlayHostChanged(applicationContext)
        }
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: CallPillOverlayService? = null
            private set

        /** Whether this service is currently enabled in Android's Accessibility settings. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ) ?: return false
            val target = ComponentName(context, CallPillOverlayService::class.java).flattenToString()
            val shortTarget = ComponentName(context, CallPillOverlayService::class.java).flattenToShortString()
            return enabled.split(':').any { it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true) }
        }
    }
}
