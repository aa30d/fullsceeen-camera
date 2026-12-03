package com.aa30d.fullscreencamera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Display
import com.aa30d.fullscreencamera.camera.CameraEngine
import com.aa30d.fullscreencamera.util.Lock

/**
 * Keeps the camera running while the screen is off, the app is in the background or the
 * preview is shown as a pop-up window, and mirrors the preview to a connected display.
 */
class CameraService : Service() {
    companion object {
        private const val TAG = "CameraService"
        private const val CHANNEL_ID = "camera"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.aa30d.fullscreencamera.STOP"
    }

    private lateinit var displayManager: DisplayManager
    private var presentation: ExternalDisplayPresentation? = null
    private var hadExternalDisplay = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = updatePresentation()
        override fun onDisplayRemoved(displayId: Int) = updatePresentation()
        override fun onDisplayChanged(displayId: Int) = updatePresentation()
    }

    override fun onCreate() {
        super.onCreate()
        displayManager = getSystemService(DisplayManager::class.java)
        displayManager.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForegroundCompat()
        } catch (e: Exception) {
            // For example the camera permission was revoked while the service was running.
            Log.e(TAG, "Unable to run in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        CameraEngine.start(applicationContext)
        updatePresentation()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        displayManager.unregisterDisplayListener(displayListener)
        presentation?.dismiss()
        presentation = null
        CameraEngine.stop()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The app was swiped away from the recent apps: stop the camera as well.
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_title),
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CameraService::class.java).setAction(ACTION_STOP),
            flags,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_notification),
                    getString(R.string.stop),
                    stopIntent,
                ).build(),
            )
            .build()
    }

    /** Shows the preview on a connected display that is meant for presentations. */
    private fun updatePresentation() {
        val display = displayManager
            .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
        val current = presentation
        if (current != null && (display == null || current.display?.displayId != display.displayId)) {
            current.dismiss()
            presentation = null
        }
        if (display != null && presentation == null) {
            presentation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                ExternalDisplayPresentation(this, display, R.style.AppTheme)
            } else {
                ExternalDisplayPresentation(this, display)
            }
            presentation?.show()
        }
        // The picture on the display follows the rotation of the phone.
        presentation?.updateOutput()

        val external = displayManager.displays.any { it.displayId != Display.DEFAULT_DISPLAY }
        // The lock mode ends as soon as the last connected display is unplugged. The screen
        // itself leaves the pinned state when it is running; without it there is nothing
        // pinned. A lock that was turned on without any display stays until the device
        // confirms the unlock.
        if (!external && hadExternalDisplay && Lock.isOn(this)) Lock.setOn(this, false)
        hadExternalDisplay = external
    }
}
