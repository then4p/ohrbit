package com.ohrbit.app.ui

import androidx.compose.animation.Crossfade
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ohrbit.app.data.Provider
import com.ohrbit.app.ui.common.appContainer
import com.ohrbit.app.ui.main.MainScreen
import com.ohrbit.app.ui.setup.SetupFlow

/** A request to sign in to [provider] again (from the notification); [serial] makes each tap count. */
data class SignInRequest(val provider: Provider, val serial: Int)

@Composable
fun AppRoot(openPlayerRequest: Int, signInRequest: SignInRequest? = null) {
    val c = appContainer()
    val session by c.sessions.session.collectAsStateWithLifecycle()
    val provider by c.activeProvider.collectAsStateWithLifecycle()
    // Setup stays on screen after sign-in until the user taps through the final step.
    var inSetup by rememberSaveable { mutableStateOf(session == null) }
    var reauthServer by rememberSaveable { mutableStateOf<String?>(null) }
    // Each run of setup starts fresh, not where the last one (perhaps for another server) ended.
    var setupRun by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(session) { if (session == null && !inSetup) { setupRun++; inSetup = true } }
    val stores: ScreenStores = viewModel()
    // The "sign in again" notification: show that server, then its sign-in with the address filled in.
    LaunchedEffect(signInRequest) {
        val req = signInRequest ?: return@LaunchedEffect
        val server = c.sessions.sessionFor(req.provider)?.baseUrl ?: return@LaunchedEffect
        c.switchProvider(req.provider)
        reauthServer = server; setupRun++; inSetup = true
    }

    Crossfade(inSetup, label = "root") { setup ->
        if (setup) {
            ScopedTo(stores, "setup-$setupRun") {
                SetupFlow(resumeServer = reauthServer, onFinished = { reauthServer = null; inSetup = false })
            }
        } else {
            // Screens hold the provider's library and progress, so each provider gets its own.
            ScopedTo(stores, "main-${provider.id}") {
                MainScreen(
                    openPlayerRequest = openPlayerRequest,
                    onSignInAgain = { server -> reauthServer = server; setupRun++; inSetup = true },
                )
            }
        }
    }
    com.ohrbit.app.ui.common.UpdateDialog()
}

/**
 * Screen view models, grouped so a group can be dropped as a whole: the current provider's
 * screens and the current run of setup. Survives configuration changes like the activity's own.
 */
class ScreenStores : ViewModel() {
    private val stores = LinkedHashMap<String, ViewModelStore>()

    /** The store for [key]. Asking for a new key drops every other group. */
    fun storeFor(key: String): ViewModelStore = stores[key] ?: ViewModelStore().also { fresh ->
        stores.values.forEach { it.clear() }
        stores.clear()
        stores[key] = fresh
    }

    override fun onCleared() = stores.values.forEach { it.clear() }
}

@Composable
private fun ScopedTo(stores: ScreenStores, scope: String, content: @Composable () -> Unit) {
    key(scope) {
        val owner = remember { object : ViewModelStoreOwner { override val viewModelStore = stores.storeFor(scope) } }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
    }
}
