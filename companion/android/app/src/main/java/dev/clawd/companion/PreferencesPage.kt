package dev.clawd.companion

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
internal fun PreferencesPage(
    prefs: Preferences,
    diagnosticsSnapshot: (() -> Pair<PairingLoad, List<LanDevice>>)? = null,
    onDevices: () -> Unit = {},
    petSources: (() -> PetSources)? = null,
    choosePetSource: (String?) -> Unit = {},
    onForegroundNoticeChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val version = remember(context) { installedVersion(context) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        PetStudio {
            if (petSources != null) PetSourcePreferences(petSources, choosePetSource)
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var active by remember(lifecycle) { mutableStateOf<Any?>(null) }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) active = Any()
                if (event == Lifecycle.Event.ON_PAUSE) active = null
            }
            lifecycle.addObserver(observer)
            onDispose {
                active = null
                lifecycle.removeObserver(observer)
            }
        }
        val current = active
        ForegroundNoticePreference(prefs.foregroundNotices) { enabled ->
            if (current != null && active === current) onForegroundNoticeChange(enabled)
        }
        NotificationPreferences()
        val connected = diagnosticsSnapshot?.invoke()
        BackgroundAlertPreference(prefs, connected?.let { it.first == PairingLoad.Ready && it.second.isNotEmpty() } == true)
        Text(stringResource(R.string.branch_appearance), style = MaterialTheme.typography.titleMedium)
        Surface(shape = RoundedCornerShape(22.dp)) {
            Column {
                Choice("theme", R.string.branch_theme, R.array.branch_modes, prefs.theme.ordinal) { prefs.chooseTheme(ThemeMode.entries[it]) }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp))
                Choice("language", R.string.branch_lang, R.array.branch_languages, prefs.language.ordinal) { prefs.chooseLanguage(Language.entries[it]) }
                TextButton(
                    onClick = prefs::resetAppearance,
                    enabled = prefs.theme != ThemeMode.System || prefs.language != Language.System,
                    modifier = Modifier.padding(horizontal = 12.dp).testTag("reset-appearance"),
                ) { Text(stringResource(R.string.reset_appearance)) }
            }
        }
        Text(stringResource(R.string.browse_preferences), style = MaterialTheme.typography.titleMedium)
        Surface(shape = RoundedCornerShape(22.dp)) {
            Column {
                Choice("browse-mode", R.string.browse_view, R.array.browse_views, prefs.mode.ordinal) {
                    prefs.chooseMode(BrowseMode.entries[it])
                }
                Choice("browse-tree", R.string.browse_navigation, R.array.browse_navigation_modes, if (prefs.steps) 1 else 0) {
                    prefs.chooseSteps(it == 1)
                }
                GroupOrderPicker(prefs)
                Choice("session-density", R.string.session_density, R.array.session_densities, prefs.sessionDensity.ordinal) {
                    prefs.chooseSessionDensity(SessionDensity.entries[it])
                }
                TextButton(onClick = prefs::resetBrowsing, enabled = prefs.hasCustomBrowsing,
                    modifier = Modifier.padding(horizontal = 12.dp).testTag("reset-browsing")) {
                    Text(stringResource(R.string.reset_browsing))
                }
            }
        }
        if (diagnosticsSnapshot != null) ConnectionDiagnosticsPreferences(diagnosticsSnapshot, onDevices)
        InstalledVersionCard(version)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PetSourcePreferences(
    readSources: () -> PetSources,
    chooseSource: (String?) -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var mounted by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        mounted = true
        onDispose { mounted = false }
    }
    PetSourcePicker(sources = readSources()) { token ->
        if (mounted && lifecycle.currentState == Lifecycle.State.RESUMED) {
            val latest = readSources()
            if (!latest.busy && (token == null || latest.options.count { it.token == token } == 1)) {
                chooseSource(token)
            }
        }
    }
}

@Composable
private fun ConnectionDiagnosticsPreferences(
    snapshot: () -> Pair<PairingLoad, List<LanDevice>>,
    onDevices: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val openDevices by rememberUpdatedState(onDevices)
    var request by remember { mutableStateOf<Any?>(null) }
    var mounted by remember { mutableStateOf(false) }
    DisposableEffect(lifecycle) {
        mounted = true
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) request = null
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mounted = false
            request = null
        }
    }
    fun interactive() = mounted && lifecycle.currentState == Lifecycle.State.RESUMED
    ConnectionDiagnosticsEntry {
        if (interactive() && request == null) request = Any()
    }
    request?.let { opened ->
        val (load, devices) = snapshot()
        val report = remember(load, devices) { connectionDiagnostics(load, devices) }
        ConnectionDiagnosticsDialog(
            report,
            onDismiss = { if (request === opened) request = null },
            onDevices = {
                if (interactive() && request === opened) {
                    request = null
                    openDevices()
                }
            },
        )
    }
}

@Composable
internal fun NotificationPreferences(
    readAccess: (Context) -> NotificationAccess = ::notificationAccess,
    openSettings: (Context, Boolean) -> Boolean = ::openNotificationSettings,
    readChannel: (Context) -> NotificationAccess? = ::petChannelAccess,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val readCurrentAccess by rememberUpdatedState(readAccess)
    val readCurrentChannel by rememberUpdatedState(readChannel)
    fun readStates() = readCurrentAccess(context) to readCurrentChannel(context)
    var states by remember(context) { mutableStateOf(readStates()) }
    var actionFailed by rememberSaveable { mutableStateOf(false) }
    var requesting by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        requesting = false
        states = readStates()
    }

    DisposableEffect(lifecycle, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) states = readStates()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun requestPermission() {
        if (Build.VERSION.SDK_INT < 33 || requesting) return
        states = readStates()
        if (states.first != NotificationAccess.PermissionNeeded) return
        requesting = true
        actionFailed = false
        try {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: RuntimeException) {
            requesting = false
            actionFailed = true
            states = readStates()
        }
    }

    NotificationAccessCard(
        access = states.first,
        onRequest = ::requestPermission,
        onSettings = {
            states = readStates()
            actionFailed = !openSettings(context, states.first == NotificationAccess.ChannelBlocked)
        },
        channel = states.second,
    )
    if (actionFailed) {
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = { actionFailed = false },
            modifier = Modifier.testTag("notification-access-action-failed"),
            title = { Text(stringResource(R.string.notification_access_title)) },
            text = { Text(stringResource(R.string.notification_access_manual)) },
            confirmButton = {
                TextButton(onClick = { actionFailed = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

@Composable
private fun Choice(key: String, label: Int, choices: Int, value: Int, change: (Int) -> Unit) {
    val options = androidx.compose.ui.res.stringArrayResource(choices)
    var expanded by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.testTag("choice-$key").clickable(role = Role.Button) { expanded = true },
        headlineContent = { Text(stringResource(label)) },
        trailingContent = { Text(options[value], color = MaterialTheme.colorScheme.primary) }
    )
    if (expanded) {
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(stringResource(label)) },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                    options.forEachIndexed { index, option ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(value == index, role = Role.RadioButton) {
                                expanded = false
                                change(index)
                            }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(value == index, onClick = null)
                            Text(option, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { expanded = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        )
    }
}
