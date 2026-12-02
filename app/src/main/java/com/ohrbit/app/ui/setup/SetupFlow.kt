package com.ohrbit.app.ui.setup

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.ohrbit.app.LocalNetwork
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material3.IconButton
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ohrbit.app.AppContainer
import com.ohrbit.app.data.ApiException
import com.ohrbit.app.data.BookQuery
import com.ohrbit.app.data.Pagination
import com.ohrbit.app.data.ProbeResult
import com.ohrbit.app.data.Provider
import com.ohrbit.app.ui.common.ProviderLogo
import com.ohrbit.app.ui.common.OhrbitLogo
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import com.ohrbit.app.data.Rule
import com.ohrbit.app.data.RuleGroup
import com.ohrbit.app.data.Session
import com.ohrbit.app.data.SortSpec
import com.ohrbit.app.data.AUDIO_FORMATS
import com.ohrbit.app.ui.common.appContainer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

enum class SetupStep { Welcome, Server, SignIn, Done }

data class SetupUiState(
    val step: SetupStep = SetupStep.Welcome,
    val provider: Provider = Provider.DEFAULT,
    /** Servers already signed in to, which the welcome step can go back to without setup. */
    val signedIn: Set<Provider> = emptySet(),
    val serverInput: String = "",
    val probing: Boolean = false,
    val problem: ProbeResult.Problem? = null,
    val server: ProbeResult.Found? = null,
    val signingIn: Boolean = false,
    val signInError: String? = null,
    val userName: String = "",
    val bookCount: Int? = null,
)

class SetupViewModel(private val c: AppContainer, resumeServer: String?) : ViewModel() {
    private val _state = MutableStateFlow(
        SetupUiState(
            provider = c.activeProvider.value,
            // Signing in again is for the shown server, so the others aren't offered.
            signedIn = if (resumeServer != null) emptySet() else Provider.entries.filter { c.sessionFor(it) != null }.toSet(),
            serverInput = resumeServer.orEmpty(),
        )
    )
    val state = _state.asStateFlow()

    init {
        // Signing in again to a known server: skip straight to the password.
        if (resumeServer != null) {
            _state.update { it.copy(step = SetupStep.Server) }
            connect()
        }
    }

    fun go(step: SetupStep) = _state.update { it.copy(step = step, problem = null, signInError = null) }
    fun setServerInput(v: String) = _state.update { it.copy(serverInput = v, problem = null) }

    fun pick(p: Provider) = _state.update { if (it.provider == p) it else it.copy(provider = p, problem = null, server = null) }

    /** Welcome step: set up the chosen server, or go straight back to one already signed in. */
    fun continueWelcome(onFinished: () -> Unit) {
        val p = _state.value.provider
        if (p in _state.value.signedIn) viewModelScope.launch { c.switchProvider(p); onFinished() }
        else go(SetupStep.Server)
    }

    /** The address turned out to be another kind of server: switch to it and try again. */
    fun switchTo(p: Provider, localNetworkAllowed: Boolean = true) {
        pick(p)
        connect(localNetworkAllowed)
    }

    fun connect(localNetworkAllowed: Boolean = true) {
        if (_state.value.probing) return
        _state.update { it.copy(probing = true, problem = null) }
        viewModelScope.launch {
            when (val r = c.probe.probe(_state.value.serverInput, _state.value.provider)) {
                is ProbeResult.Found -> _state.update { it.copy(probing = false, server = r, step = SetupStep.SignIn) }
                is ProbeResult.Problem -> {
                    val problem = if (!localNetworkAllowed) ProbeResult.Problem(
                        "Ohrbit needs local network access",
                        "Your server is probably on your home network, which Android blocks until you allow it. " +
                            "Tap Next and choose Allow, or turn on \u201CLocal network access\u201D for Ohrbit in Settings › Apps › Ohrbit › Permissions.",
                    ) else r
                    _state.update { it.copy(probing = false, problem = problem) }
                }
            }
        }
    }

    fun signIn(username: String, password: String) {
        val server = _state.value.server ?: return
        if (username.isBlank() || password.isEmpty()) {
            _state.update { it.copy(signInError = "Enter your username and password.") }
            return
        }
        _state.update { it.copy(signingIn = true, signInError = null) }
        viewModelScope.launch {
            try {
                val result = c.signIn(server.provider, server.baseUrl, username, password)
                if (result.isDefaultPassword) {
                    _state.update {
                        it.copy(signingIn = false, signInError = "This account still uses its temporary password. Sign in to ${server.provider.label} in a browser to choose a new one, then try again.")
                    }
                    return@launch
                }
                val count = runCatching {
                    c.api.queryBooks(
                        BookQuery(
                            filter = RuleGroup(rules = listOf(Rule(field = "format", operator = "includesAny", value = AUDIO_FORMATS))),
                            sort = listOf(SortSpec("title", "asc")), pagination = Pagination(0, 1),
                        )
                    ).total
                }.getOrNull()
                _state.update {
                    it.copy(signingIn = false, step = SetupStep.Done, userName = result.session.displayName, bookCount = count)
                }
            } catch (e: ApiException) {
                val msg = when {
                    e.code == 401 -> "That username and password didn't work. Check them and try again."
                    e.code == 429 -> "Too many attempts. Wait a minute, then try again."
                    e.errorCode == "account_locked" -> "This account is locked. Ask your ${server.provider.label} admin to unlock it."
                    e.errorCode == "password_auth_disabled" -> "Password sign-in is turned off on this server."
                    else -> e.message ?: "Sign-in failed (HTTP ${e.code})."
                }
                _state.update { it.copy(signingIn = false, signInError = msg) }
            } catch (e: IOException) {
                _state.update { it.copy(signingIn = false, signInError = "Lost connection to the server. Check your network and try again.") }
            }
        }
    }
}

@Composable
fun SetupFlow(resumeServer: String? = null, onFinished: () -> Unit) {
    val c = appContainer()
    val vm: SetupViewModel = viewModel { SetupViewModel(c, resumeServer) }
    val state by vm.state.collectAsStateWithLifecycle()

    BackHandler(enabled = state.step != SetupStep.Welcome && state.step != SetupStep.Done) {
        vm.go(if (state.step == SetupStep.SignIn) SetupStep.Server else SetupStep.Welcome)
    }

    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            val progress by animateFloatAsState((state.step.ordinal + 1) / SetupStep.entries.size.toFloat(), label = "setup-progress")
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                drawStopIndicator = {},
            )
            AnimatedContent(
                targetState = state.step,
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith
                        (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
                },
                modifier = Modifier.weight(1f),
                label = "setup-step",
            ) { step ->
                when (step) {
                    SetupStep.Welcome -> WelcomeStep(state, onPick = vm::pick, onNext = { vm.continueWelcome(onFinished) })
                    SetupStep.Server -> {
                        val context = LocalContext.current
                        // Ask for local network access right before the first connection attempt,
                        // when it's obvious why the app wants it.
                        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                            vm.connect(localNetworkAllowed = granted)
                        }
                        ServerStep(state, vm::setServerInput, onConnect = {
                            if (LocalNetwork.granted(context)) vm.connect() else launcher.launch(LocalNetwork.PERMISSION)
                        }, onSwitch = vm::switchTo, onBack = { vm.go(SetupStep.Welcome) })
                    }
                    SetupStep.SignIn -> SignInStep(state, vm::signIn, onBack = { vm.go(SetupStep.Server) })
                    SetupStep.Done -> DoneStep(state, onFinished)
                }
            }
        }
    }
}

/** Android setup-wizard layout: icon, headline and body top-left; actions pinned to the bottom. */
@Composable
private fun StepScaffold(
    icon: ImageVector?,
    title: String,
    body: String,
    primary: String,
    onPrimary: () -> Unit,
    primaryBusy: Boolean = false,
    primaryEnabled: Boolean = true,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    content: @Composable () -> Unit = {},
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        ) {
            Spacer(Modifier.height(24.dp))
            if (icon != null) Box(
                Modifier.size(56.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp)) }
            else OhrbitLogo(56.dp)
            Spacer(Modifier.height(24.dp))
            Text(title, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(28.dp))
            content()
            Spacer(Modifier.height(24.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (secondary != null) TextButton(onClick = onSecondary) { Text(secondary) }
            Spacer(Modifier.weight(1f))
            Button(onClick = onPrimary, enabled = primaryEnabled && !primaryBusy) {
                if (primaryBusy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    Spacer(Modifier.width(10.dp))
                }
                Text(primary)
            }
        }
    }
}

@Composable
private fun WelcomeStep(state: SetupUiState, onPick: (Provider) -> Unit, onNext: () -> Unit) {
    StepScaffold(
        icon = null,
        title = "Welcome to Ohrbit",
        body = "Where are your audiobooks? You can add another server later in Settings.",
        primary = "Continue with ${state.provider.label}",
        onPrimary = onNext,
    ) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Provider.entries.forEach { p -> ProviderRow(p, selected = p == state.provider) { onPick(p) } }
        }
    }
}

/** One server choice: its logo and name only. People know what their own server is. */
@Composable
private fun ProviderRow(provider: Provider, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val border by animateColorAsState(if (selected) colors.primary else colors.outlineVariant, label = "provider-border")
    val fill by animateColorAsState(if (selected) colors.secondaryContainer else Color.Transparent, label = "provider-fill")
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .border(2.dp, border, MaterialTheme.shapes.large)
            .background(fill)
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderLogo(provider, 40.dp)
        Spacer(Modifier.width(16.dp))
        Text(provider.label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        RadioButton(selected = selected, onClick = null)
    }
}

@Composable
private fun Feature(icon: ImageVector, title: String, body: String) {
    Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp).size(24.dp))
        Spacer(Modifier.width(20.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ServerStep(state: SetupUiState, onInput: (String) -> Unit, onConnect: () -> Unit, onSwitch: (Provider) -> Unit, onBack: () -> Unit) {
    val label = state.provider.label
    var showHelp by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    StepScaffold(
        icon = Icons.Rounded.Dns,
        title = "Connect to your server",
        body = "Enter the address you use to open $label in a browser.",
        primary = if (state.probing) "Connecting" else "Next",
        onPrimary = { keyboard?.hide(); onConnect() },
        primaryBusy = state.probing,
        primaryEnabled = state.serverInput.isNotBlank(),
        secondary = "Back",
        onSecondary = onBack,
    ) {
        OutlinedTextField(
            value = state.serverInput,
            onValueChange = onInput,
            label = { Text("Server address") },
            placeholder = { Text("books.example.com") },
            leadingIcon = { Icon(Icons.Rounded.Link, null) },
            singleLine = true,
            isError = state.problem != null,
            supportingText = { Text("For example https://books.example.com or 192.168.1.20:${state.provider.defaultPort}") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onGo = { if (state.serverInput.isNotBlank()) { keyboard?.hide(); onConnect() } }),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentType = ContentType("url") },
        )
        AnimatedVisibility(state.problem != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            state.problem?.let { problem ->
                val other = problem.otherProvider
                Notice(
                    Icons.Rounded.ErrorOutline, problem.title, problem.detail, error = true,
                    action = other?.let { "Use ${it.label}" to { onSwitch(it) } },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth().clickable { showHelp = !showHelp }.padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Where do I find this?", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
            Icon(if (showHelp) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.primary)
        }
        AnimatedVisibility(showHelp) {
            Text(
                "It's what appears in your browser's address bar when you use $label. You can paste a whole link — " +
                    "Ohrbit works out the server from it.\n\nIf your server is only reachable at home, connect this phone to your home " +
                    "Wi-Fi or VPN (for example Tailscale or WireGuard) first.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SignInStep(state: SetupUiState, onSignIn: (String, String) -> Unit, onBack: () -> Unit) {
    val server = state.server ?: return
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val host = server.baseUrl.toHttpUrlOrNull()?.let { u -> u.host + (if (u.port != 80 && u.port != 443) ":${u.port}" else "") + u.encodedPath.trimEnd('/') } ?: server.baseUrl
    val passwordAllowed = server.options.passwordLoginEnabled
    LaunchedEffect(Unit) { if (passwordAllowed) focus.requestFocus() }
    val submit = { keyboard?.hide(); onSignIn(username, password) }

    StepScaffold(
        icon = Icons.Rounded.AccountCircle,
        title = "Sign in",
        body = "Use your ${server.provider.label} account.",
        primary = if (state.signingIn) "Signing in" else "Sign in",
        onPrimary = submit,
        primaryBusy = state.signingIn,
        primaryEnabled = passwordAllowed,
        secondary = "Back",
        onSecondary = onBack,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(host, style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.height(20.dp))
        if (!passwordAllowed) {
            val sso = server.options.oidcProviders.joinToString { it.displayName }
            Notice(
                Icons.Rounded.ErrorOutline,
                "Password sign-in is turned off",
                "This server only allows single sign-on${if (sso.isNotBlank()) " ($sso)" else ""}, which Ohrbit doesn't support yet. " +
                    "Ask your ${server.provider.label} admin to allow password sign-in.",
                error = true,
            )
            return@StepScaffold
        }
        if (server.insecure) {
            Notice(
                Icons.Rounded.LockOpen,
                "This connection isn't encrypted",
                "Your password and listening activity are sent in plain text. Use an https address if your server has one.",
                error = false,
            )
            Spacer(Modifier.height(16.dp))
        }
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text("Username") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentType = ContentType.Username },
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            singleLine = true,
            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, if (showPassword) "Hide password" else "Show password")
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth().semantics { contentType = ContentType.Password },
        )
        AnimatedVisibility(state.signInError != null, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            state.signInError?.let { Notice(Icons.Rounded.ErrorOutline, "Couldn't sign in", it, error = true) }
        }
    }
}

@Composable
private fun DoneStep(state: SetupUiState, onFinished: () -> Unit) {
    val count = state.bookCount
    StepScaffold(
        icon = Icons.Rounded.CheckCircle,
        title = "You're all set",
        body = when {
            count == null -> "You're signed in as ${state.userName}."
            count == 0 -> "You're signed in as ${state.userName}, but there are no audiobooks in your libraries yet. Add some in ${state.provider.label} and they'll show up here."
            count == 1 -> "You're signed in as ${state.userName}, and there's 1 audiobook waiting for you."
            else -> "You're signed in as ${state.userName}, and there are $count audiobooks waiting for you."
        },
        primary = "Start listening",
        onPrimary = onFinished,
    ) {
        Feature(Icons.Rounded.Sync, "Progress syncs automatically", "Even when you listen offline — it catches up when you're back online.")
        Feature(Icons.Rounded.CloudDone, "Smart caching is on", "The next 2 hours are saved as you listen on Wi-Fi, the next 30 minutes on mobile data. Change this in Settings.")
    }
}

@Composable
private fun Notice(icon: ImageVector, title: String, body: String, error: Boolean, action: Pair<String, () -> Unit>? = null) {
    val bg = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer
    val fg = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer
    Surface(color = bg, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, null, tint = fg)
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall, color = fg)
                Spacer(Modifier.height(2.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = fg)
                action?.let { (label, onClick) ->
                    TextButton(onClick = onClick, modifier = Modifier.padding(top = 4.dp).offset(x = (-12).dp)) { Text(label, color = fg) }
                }
            }
        }
    }
}
