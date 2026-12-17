package dev.clawd.companion

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.res.stringResource

/** Only Robolectric can launch this test fixture. */
class DemoActivity : ComponentActivity() {
    private val preview by viewModels<DemoViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                val run = preview.current
                if (run == null) {
                    Button(onClick = preview::enter) { Text(stringResource(R.string.demo_enter)) }
                } else {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                        DemoScreen(run, onExit = { preview.exit(run) })
                    }
                }
            }
        }
    }
}
