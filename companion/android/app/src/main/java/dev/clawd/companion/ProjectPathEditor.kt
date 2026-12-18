package dev.clawd.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun ProjectPathEditor(onCancel: () -> Unit, onInsert: (String) -> DraftInsertResult) {
    var path by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    Text(stringResource(R.string.chat_path_explanation), style = MaterialTheme.typography.bodySmall)
    OutlinedTextField(
        value = path,
        onValueChange = { path = it; error = null },
        modifier = Modifier.fillMaxWidth().testTag("chat-path-input"),
        singleLine = true,
        label = { Text(stringResource(R.string.chat_path_label)) },
        isError = error != null,
    )
    error?.let { id ->
        Text(
            stringResource(id),
            Modifier.testTag("chat-path-error").semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onCancel, modifier = Modifier.testTag("chat-path-cancel")) {
            Text(stringResource(R.string.chat_path_cancel))
        }
        Button(onClick = {
            error = if (projectRelativePath(path) == null) R.string.chat_path_invalid else when (onInsert(path)) {
                DraftInsertResult.Inserted -> null
                DraftInsertResult.TooLong -> R.string.chat_path_too_long
                DraftInsertResult.Unavailable -> R.string.chat_path_unavailable
            }
        }, modifier = Modifier.testTag("chat-path-insert")) { Text(stringResource(R.string.chat_path_add)) }
    }
}
