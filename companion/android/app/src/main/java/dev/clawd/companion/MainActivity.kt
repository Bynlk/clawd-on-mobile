package dev.clawd.companion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val preview by viewModels<DemoViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light) {
                CompanionApp(preview)
            }
        }
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF983F24),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFFFFDBCE),
    onSecondaryContainer = Color(0xFF60230F),
    background = Color(0xFFF5F5F7),
    surface = Color.White,
    surfaceContainer = Color.White,
    onSurfaceVariant = Color(0xFF575861),
    outlineVariant = Color(0xFFE2E5EC),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFFB49B),
    onPrimary = Color(0xFF451A0B),
    secondaryContainer = Color(0xFF622A1A),
    onSecondaryContainer = Color(0xFFFFDBCE),
    background = Color(0xFF111318),
    surface = Color(0xFF1A1D26),
    surfaceContainer = Color(0xFF1A1D26),
    onSurfaceVariant = Color(0xFFC6C7D3),
    outlineVariant = Color(0xFF272C3A),
)

private val NavigationSaver = listSaver<Navigation, String>(
    save = { listOf(it.page.name, it.returnTo.name) },
    restore = { Navigation.restore(it.getOrNull(0), it.getOrNull(1)) },
)

private data class PageContent(val label: Int, val icon: ImageVector, val title: Int, val body: Int)

private val Page.content: PageContent
    get() = when (this) {
        Page.Workspace -> PageContent(R.string.workspace, Icons.Default.Home,
            R.string.workspace_title, R.string.workspace_body)
        Page.Browse -> PageContent(R.string.browse, Icons.Default.Search,
            R.string.browse_title, R.string.browse_body)
        Page.Devices -> PageContent(R.string.devices, Icons.Default.Settings,
            R.string.devices_title, R.string.devices_body)
    }

@Composable
private fun CompanionApp(preview: DemoViewModel) {
    var route by rememberSaveable(stateSaver = NavigationSaver) { mutableStateOf(Navigation()) }
    val demo = preview.current
    if (demo != null) {
        // Demo inputs survive rotation in the ViewModel only, never in a saved instance bundle.
        CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
            DemoScreen(demo, onExit = { preview.exit(demo) })
        }
        return
    }
    BackHandler(enabled = route.page != Page.Workspace) {
        route.back()?.let { route = it }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val insets = WindowInsets.safeDrawing.asPaddingValues()
        val availableHeight = maxHeight - insets.calculateTopPadding() - insets.calculateBottomPadding()
        val minRailHeight = 360.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= 600.dp && availableHeight >= minRailHeight
        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!wide) NavigationBar {
                    Page.entries.forEach { page ->
                        NavigationBarItem(
                            selected = route.page == page,
                            onClick = { route = route.select(page) },
                            icon = { Icon(page.content.icon, contentDescription = null) },
                            label = { Text(stringResource(page.content.label)) },
                        )
                    }
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (wide) NavigationRail {
                    Page.entries.forEach { page ->
                        NavigationRailItem(
                            selected = route.page == page,
                            onClick = { route = route.select(page) },
                            icon = { Icon(page.content.icon, contentDescription = null) },
                            label = { Text(stringResource(page.content.label)) },
                        )
                    }
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
                    key(route.page) {
                        EmptyPage(
                            page = route.page,
                            viewDevices = { route = route.openDevices() },
                            startDemo = preview::enter,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyPage(page: Page, viewDevices: () -> Unit, startDemo: () -> Unit) {
    val content = page.content
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 32.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PixelMark()
            Text(stringResource(R.string.offline), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(content.label), Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(24.dp))
        Surface(
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(24.dp)) {
                Icon(content.icon, contentDescription = null, Modifier.size(32.dp),
                    tint = Color(0xFFD97757))
                Spacer(Modifier.height(20.dp))
                Text(stringResource(content.title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(content.body), color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (page != Page.Devices) {
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = viewDevices, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.view_devices))
                    }
                }
                if (page == Page.Workspace) {
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = startDemo, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.demo_enter))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.demo_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
