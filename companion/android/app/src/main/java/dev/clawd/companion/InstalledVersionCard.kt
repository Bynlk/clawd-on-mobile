package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun InstalledVersionCard(version: InstalledVersion?) {
    val type = MaterialTheme.typography
    Surface(Modifier.fillMaxWidth().testTag("installed-version"), shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.installed_version_title), style = type.titleMedium)
            if (version == null) {
                Text(stringResource(R.string.installed_version_unavailable),
                    modifier = Modifier.testTag("installed-version-unavailable"), style = type.bodyMedium)
            } else {
                VersionField(stringResource(R.string.installed_version_name), version.name, "installed-version-name")
                VersionField(stringResource(R.string.installed_version_code), version.code.toString(), "installed-version-code")
                VersionField(
                    stringResource(R.string.installed_version_debug),
                    stringResource(if (version.debuggable) R.string.installed_version_debug_on
                        else R.string.installed_version_debug_off),
                    "installed-version-debug",
                )
            }
        }
    }
}

@Composable
private fun VersionField(label: String, value: String, tag: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium)
    }
}
