package com.example.realmebuds.bluetooth

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.realmebuds.R

/**
 * Local "low battery" notification for the connected earbuds.
 *
 * Foreground-only by design (no background service): it is posted from the
 * battery updates the controller receives while the app is running.
 */
class NotificationHelper(context: Context) {

    private val appContext = context.applicationContext
    private val manager = NotificationManagerCompat.from(appContext)

    init {
        // Idempotent: creating an existing channel keeps the user's settings.
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName("Battery")
                .setDescription("Low battery alerts for the earbuds")
                .build()
        )
    }

    /**
     * Posts (or replaces) the low-battery notification for [device], keyed by
     * its name so each device keeps one notification.
     */
    fun showLowBattery(device: String, pct: Int) {
        // Android 13+ needs POST_NOTIFICATIONS at runtime; without it the
        // notification is simply skipped, exactly like the system would.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("realme buds")
            .setContentText("$device at $pct%")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        try {
            manager.notify(device.hashCode(), notification)
        } catch (ignored: SecurityException) {
            // Permission revoked between the check and the post: drop it.
        }
    }

    private companion object {
        const val CHANNEL_ID = "battery"
    }
}
