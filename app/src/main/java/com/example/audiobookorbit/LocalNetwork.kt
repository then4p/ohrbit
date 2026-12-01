package com.example.audiobookorbit

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 16+ blocks connections to the local network (192.168.x.x, *.local, …) unless the app
 * holds this runtime permission. Without it, a home server looks exactly like a server that's down.
 */
object LocalNetwork {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    val applies: Boolean get() = Build.VERSION.SDK_INT >= 36

    fun granted(context: Context): Boolean =
        !applies || ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED
}
