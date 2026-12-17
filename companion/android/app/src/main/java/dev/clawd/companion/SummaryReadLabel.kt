package dev.clawd.companion

import android.text.format.DateFormat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import java.util.Date

@Composable
internal fun SummaryReadLabel(millis: Long?) {
    if (millis == null) return
    val context = LocalContext.current
    val date = Date(millis)
    Text(
        stringResource(
            R.string.summary_read_time,
            DateFormat.getDateFormat(context).format(date),
            DateFormat.getTimeFormat(context).format(date),
        ),
        modifier = Modifier.testTag("summary-read-time"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
