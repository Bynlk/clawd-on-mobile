package dev.clawd.companion

import androidx.activity.viewModels
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.util.Locale

private val light = lightColorScheme(
    primary = Color(0xFF5147E7), onPrimary = Color.White,
    primaryContainer = Color(0xFFE6E6FF), onPrimaryContainer = Color(0xFF242052),
    secondaryContainer = Color(0xFFECEBFF), onSecondaryContainer = Color(0xFF38329B),
    background = Color(0xFFF7F8FC), surface = Color.White, surfaceContainer = Color.White,
    onBackground = Color(0xFF191A2E), onSurface = Color(0xFF191A2E),
    onSurfaceVariant = Color(0xFF53576E), outlineVariant = Color(0xFFE6E7F1)
)
private val dark = darkColorScheme(
    primary = Color(0xFFB6AFFF), onPrimary = Color(0xFF171338),
    primaryContainer = Color(0xFF2D2A5A), onPrimaryContainer = Color(0xFFF5F4FF),
    secondaryContainer = Color(0xFF33315C), onSecondaryContainer = Color(0xFFDAD8FF),
    background = Color(0xFF11111B), surface = Color(0xFF1C1D2B), surfaceContainer = Color(0xFF1C1D2B),
    onBackground = Color(0xFFF5F4FF), onSurface = Color(0xFFF5F4FF),
    onSurfaceVariant = Color(0xFFC6C7DA), outlineVariant = Color(0xFF36364A)
)

class MainActivity : ComponentActivity() {
    private val model by viewModels<BranchModel>()
    private val networkMonitor by lazy { LanNetworkMonitor(this) { model.lan.networkAvailable() } }
    private val visibilityToken = Any()
    private var decisionEntry by mutableStateOf<Any?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        decisionEntry = if (intent.action == OPEN_SHARED_REQUESTS && intent.data == null) Any() else null
    }

    override fun onStart() {
        super.onStart()
        BackgroundAlertsRuntime.visible(visibilityToken, true)
        NotificationManagerCompat.from(this).cancel(BACKGROUND_ALERT_ID)
        NotificationManagerCompat.from(this).cancel(BACKGROUND_DECISION_ID)
        networkMonitor.start()
        model.lan.start()
    }

    override fun onStop() {
        networkMonitor.stop()
        model.lan.stop()
        BackgroundAlertsRuntime.visible(visibilityToken, false)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.action == OPEN_SHARED_REQUESTS && intent.data == null) decisionEntry = Any()
        val prefs = model.preferences
        setContent {
            val theme = prefs.theme
            val language = prefs.language
            val night = if (theme == ThemeMode.System) isSystemInDarkTheme() else theme != ThemeMode.Light
            val colors = when {
                theme == ThemeMode.Oled -> dark.copy(background = Color.Black, surface = Color(0xFF12121A))
                night -> dark
                else -> light
            }
            LaunchedEffect(night) {
                val style = if (night) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0x66000000)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            val config = LocalConfiguration.current
            val localized = remember(config, language) {
                if (language == Language.System) this@MainActivity else createConfigurationContext(
                    Configuration(config).apply { setLocale(if (language == Language.Chinese) Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH) }
                )
            }
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides this@MainActivity,
                LocalOnBackPressedDispatcherOwner provides this@MainActivity,
                LocalContext provides localized,
                LocalPetLibrary provides model.pets,
                LocalConfiguration provides localized.resources.configuration,
                LocalTimestampLocale provides localized.resources.configuration.timestampLocale(),
            ) {
                MaterialTheme(colorScheme = colors) {
                    BranchApp(prefs, model.lan, decisionEntry) { handled ->
                        if (decisionEntry === handled) decisionEntry = null
                    }
                }
            }
        }
    }
}
