package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun SessionPanes(
    browser: @Composable () -> Unit,
    detail: (@Composable () -> Unit)?,
) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("session-panes")) {
        val browserWidth = (maxWidth * 0.44f).coerceAtMost(480.dp)
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(browserWidth).fillMaxHeight().testTag("session-pane-browser")) {
                browser()
            }
            Surface(
                modifier = Modifier.weight(1f).fillMaxHeight().padding(end = 12.dp)
                    .testTag("session-pane-detail"),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface,
            ) {
                if (detail == null) {
                    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.session_pane_empty),
                            modifier = Modifier.testTag("session-pane-empty"),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    detail()
                }
            }
        }
    }
}
