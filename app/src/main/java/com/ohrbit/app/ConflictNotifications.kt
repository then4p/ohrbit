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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.ohrbit.app.data.ProgressConflict
import com.ohrbit.app.data.Provider

/**
 * A progress conflict found while no screen of the app is open (playback resumed from the
 * notification, headphones or the system's resume button) has no dialog to show it. Until the
 * listener chooses, that book's progress isn't sent, so a notification asks them to choose.
 */
class ConflictNotifications(
    private val context: Context,
    /** Whether a screen of the app is showing, where the conflict dialog appears by itself. */
    private val appVisible: () -> Boolean = { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) },
) {
    private val manager = NotificationManagerCompat.from(context)

    /** Call on the main thread with a provider's pending conflicts whenever they change. */
    fun update(provider: Provider, conflicts: Map<Int, ProgressConflict>) {
        val conflict = conflicts.values.firstOrNull()
        if (conflict == null) {
            manager.cancel(id(provider))
            return
        }
        if (appVisible()) return
        ensureChannel()
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        DiagLog.i("Progress", "conflict notification book=${conflict.bookId} provider=${provider.id}")
        val open = PendingIntent.getActivity(
            context, id(provider),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "This device and ${provider.label} have different positions. Progress syncs once you choose."
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("Choose where to continue ${conflict.bookTitle}".trim())
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        manager.notify(id(provider), notification)
    }

    private fun id(provider: Provider) = NOTIFICATION_BASE + provider.ordinal

    private fun ensureChannel() {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Playback position", NotificationManager.IMPORTANCE_DEFAULT))
    }

    companion object {
        const val CHANNEL = "progress_conflict"
        private const val NOTIFICATION_BASE = 4200
    }
}
