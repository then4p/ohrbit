package com.ohrbit.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.ohrbit.app.ui.AppRoot
import com.ohrbit.app.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    /** Bumped whenever something (the media notification) asks to show the full player. */
    private var openPlayerRequest by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) openPlayerRequest++
        setContent {
            AppTheme {
                AppRoot(openPlayerRequest = openPlayerRequest)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // In the foreground the download service may be started: pick up downloads left unfinished.
        (application as OhrbitApp).container.resumePendingDownloads()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) openPlayerRequest++
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
    }
}
