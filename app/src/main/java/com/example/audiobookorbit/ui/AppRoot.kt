package com.example.audiobookorbit.ui

import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.audiobookorbit.ui.common.appContainer
import com.example.audiobookorbit.ui.main.MainScreen
import com.example.audiobookorbit.ui.setup.SetupFlow

@Composable
fun AppRoot(openPlayerRequest: Int) {
    val c = appContainer()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    // Setup stays on screen after sign-in until the user taps through the final step.
    var inSetup by rememberSaveable { mutableStateOf(session == null) }
    var reauthServer by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(session) { if (session == null) inSetup = true }

    Crossfade(inSetup, label = "root") { setup ->
        if (setup) {
            SetupFlow(resumeServer = reauthServer, onFinished = { reauthServer = null; inSetup = false })
        } else {
            MainScreen(
                openPlayerRequest = openPlayerRequest,
                onSignInAgain = { server -> reauthServer = server; inSetup = true },
            )
        }
    }
}
