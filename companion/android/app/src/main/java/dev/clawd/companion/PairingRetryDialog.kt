package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun PairingRetryDialog(
    error: String,
    onDismiss: () -> Unit,
    onScan: () -> Unit,
    onImage: () -> Unit,
) {
    val title = when (error) {
        "expired" -> R.string.pairing_retry_expired
        "invalid" -> R.string.pairing_retry_invalid
        else -> return
    }
    SuppressForegroundNotices()
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("pairing-retry-dialog"),
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.pairing_retry_hint))
                FilledTonalButton(onClick = onScan,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pairing-retry-scan")) {
                    Text(stringResource(R.string.link_scan))
                }
                OutlinedButton(onClick = onImage,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pairing-retry-image")) {
                    Text(stringResource(R.string.link_image))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("pairing-retry-close")) {
                Text(stringResource(R.string.pairing_retry_close))
            }
        },
    )
}
