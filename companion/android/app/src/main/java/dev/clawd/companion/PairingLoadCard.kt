package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun PairingLoadCard(state: PairingLoad, onRetry: () -> Unit) {
    if (state == PairingLoad.Ready) return
    val failed = state == PairingLoad.Failed
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("pairing-load-card"),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(if (failed) R.string.pairing_load_failed else R.string.pairing_load_loading),
                modifier = Modifier.testTag("pairing-load-status")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.titleMedium,
            )
            if (failed) {
                FilledTonalButton(onClick = onRetry,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("pairing-load-retry")) {
                    Text(stringResource(R.string.pairing_load_retry))
                }
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}
