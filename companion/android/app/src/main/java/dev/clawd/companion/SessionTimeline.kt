package dev.clawd.companion

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource

internal data class ObservedActivity(val label: Int, val atMillis: Long)

internal data class SessionObservations(
    val current: Int? = null,
    val events: List<ObservedActivity> = emptyList(),
) {
    fun observe(activity: String?, now: Long): SessionObservations {
        val label = activityLabelId(activity)
        if (label == current) return this
        if (label == null) return copy(current = null)
        return SessionObservations(label, (listOf(ObservedActivity(label, now)) + events).take(10))
    }
}

@Composable
internal fun SessionTimeline(row: SessionRow) {
    var observations by remember(row.deviceId, row.id) { mutableStateOf(SessionObservations()) }
    LaunchedEffect(row.deviceId, row.id, row.activity) {
        observations = observations.observe(row.activity, System.currentTimeMillis())
    }
    if (observations.events.isEmpty()) return
    Text(stringResource(R.string.session_timeline_title), style = MaterialTheme.typography.titleSmall)
    for (event in observations.events) {
        Text(stringResource(R.string.session_timeline_entry, localTimestamp(event.atMillis, seconds = true).text,
            stringResource(event.label)), style = MaterialTheme.typography.bodySmall)
    }
}
