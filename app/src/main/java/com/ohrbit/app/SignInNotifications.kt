package com.ohrbit.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ohrbit.app.data.Provider

/**
 * Tells the user when a server stops accepting this device's sign-in. Progress and listening
 * time wait on the phone meanwhile, so the notification is about getting them synced again;
 * tapping it opens sign-in for that server.
 */
class SignInNotifications(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    fun show(provider: Provider) {
        ensureChannel()
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(
            context, provider.ordinal,
            Intent(context, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SIGN_IN, provider.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_account)
            .setContentTitle("Sign in to ${provider.label} again")
            .setContentText("Your progress and listening time sync once you do.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .build()
        manager.notify(id(provider), notification)
    }

    fun dismiss(provider: Provider) = manager.cancel(id(provider))

    private fun id(provider: Provider) = NOTIFICATION_BASE + provider.ordinal

    private fun ensureChannel() {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Sign-in", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CHANNEL = "sign_in"
        private const val NOTIFICATION_BASE = 4100
    }
}
