package com.ohrbit.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.ohrbit.app.OhrbitApp

/** Hears back from Android's installer about an update the app started. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as OhrbitApp).container.updates.onInstallStatus(context, intent)
    }
}
