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
import com.ohrbit.app.data.Provider
import com.ohrbit.app.ui.AppRoot
import com.ohrbit.app.ui.SignInRequest
import com.ohrbit.app.ui.theme.AppTheme

class MainActivity : ComponentActivity() {
    /** Bumped whenever something (the media notification) asks to show the full player. */
    private var openPlayerRequest by mutableStateOf(0)
    /** Set when the "sign in again" notification was tapped: which server to sign in to. */
    private var signInRequest by mutableStateOf<SignInRequest?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handle(intent)
        }
        setContent {
            AppTheme {
                AppRoot(openPlayerRequest = openPlayerRequest, signInRequest = signInRequest)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Every time the app comes to the front, not only when it's created: playback keeps the
        // app running for days, so a check at creation alone would rarely run.
        (application as OhrbitApp).container.updates.checkOnStart()
        // In the foreground the download service may be started: pick up downloads left unfinished.
        (application as OhrbitApp).container.resumePendingDownloads()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_OPEN_PLAYER, false)) openPlayerRequest++
        val provider = intent.getStringExtra(EXTRA_SIGN_IN)?.let { id -> Provider.entries.firstOrNull { it.id == id } }
        if (provider != null) signInRequest = SignInRequest(provider, (signInRequest?.serial ?: 0) + 1)
    }

    companion object {
        const val EXTRA_OPEN_PLAYER = "open_player"
        const val EXTRA_SIGN_IN = "sign_in_provider"
    }
}
