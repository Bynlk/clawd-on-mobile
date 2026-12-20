package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun SessionCoverageHint(coverage: SessionCoverage, onDevices: () -> Unit) {
    if (coverage.connecting == 0 && coverage.offline == 0 && coverage.delayed == 0) return
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("session-coverage"),
        shape = RoundedCornerShape(16.dp),
        color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val title = if (coverage.connecting + coverage.offline == 0) R.string.session_coverage_delayed_title
                else R.string.session_coverage_title
            Text(stringResource(title), style = type.titleSmall)
            val connecting = coverage.connecting
            if (connecting > 0) {
                Text(pluralStringResource(R.plurals.session_coverage_connecting, connecting, connecting),
                    style = type.bodySmall)
            }
            val offline = coverage.offline
            if (offline > 0) {
                Text(pluralStringResource(R.plurals.session_coverage_offline, offline, offline),
                    style = type.bodySmall)
            }
            if (coverage.delayed > 0) {
                Text(pluralStringResource(R.plurals.session_coverage_delayed, coverage.delayed, coverage.delayed),
                    style = type.bodySmall)
            }
            TextButton(onClick = onDevices,
                modifier = Modifier.heightIn(min = 48.dp).testTag("session-coverage-devices"),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSecondaryContainer)) {
                Text(stringResource(R.string.session_coverage_devices))
            }
        }
    }
}
