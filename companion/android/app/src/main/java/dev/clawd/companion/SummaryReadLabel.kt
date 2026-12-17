package dev.clawd.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak

@Composable
internal fun SummaryReadLabel(millis: Long?) {
    if (millis == null) return
    val timestamp = localTimestamp(millis)
    Text(
        stringResource(
            R.string.summary_read_time,
            timestamp.date,
            timestamp.time,
        ),
        modifier = Modifier.testTag("summary-read-time"),
        style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
