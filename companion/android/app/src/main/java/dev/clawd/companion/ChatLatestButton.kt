package dev.clawd.companion

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun ChatLatestButton(
    hasUpdates: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).testTag("chat-latest-button")
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            stringResource(if (hasUpdates) R.string.chat_latest_updates else R.string.chat_latest_return),
            textAlign = TextAlign.Center,
        )
    }
}
