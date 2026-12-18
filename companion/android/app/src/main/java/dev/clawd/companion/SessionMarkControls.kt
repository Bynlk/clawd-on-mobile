package dev.clawd.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
private fun sortLabel(sort: SessionSort): String = stringResource(when (sort) {
    SessionSort.Activity -> R.string.session_marks_activity
    SessionSort.Status -> R.string.session_marks_status
})

@Composable
internal fun SessionMarkControls(
    marks: SessionMarks,
    favoritesOnly: Boolean,
    onFavoritesOnly: (Boolean) -> Unit,
) {
    var selectingSort by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        TextButton(onClick = { selectingSort = true }, modifier = Modifier.testTag("session-mark-sort")
            .heightIn(min = 48.dp)) {
            Text(stringResource(R.string.session_marks_sort_value, sortLabel(marks.sort)))
        }
        FilterChip(selected = favoritesOnly, onClick = { onFavoritesOnly(!favoritesOnly) },
            label = { Text(stringResource(R.string.session_marks_favorites_only)) },
            modifier = Modifier.testTag("session-mark-favorites-only").heightIn(min = 48.dp))
    }
    if (selectingSort) {
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = { selectingSort = false },
            title = { Text(stringResource(R.string.session_marks_sort)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.session_marks_sort_hint),
                        modifier = Modifier.padding(bottom = 8.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.selectableGroup()) {
                        SessionSort.entries.forEach { sort ->
                            val selected = marks.sort == sort
                            Row(Modifier.fillMaxWidth().testTag("session-mark-sort-${sort.name}")
                                .selectable(selected = selected, role = Role.RadioButton) {
                                    selectingSort = false
                                    if (!selected) marks.chooseSort(sort)
                                }.heightIn(min = 48.dp).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                RadioButton(selected = selected, onClick = null)
                                Text(sortLabel(sort), modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectingSort = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}

@Composable
internal fun SessionMarkActions(
    favorite: Boolean,
    pinned: Boolean,
    onFavorite: () -> Unit,
    onPin: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().testTag("session-mark-actions"),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        SessionMarkButton(
            stringResource(if (favorite) R.string.session_marks_unfavorite else R.string.session_marks_favorite),
            favorite, onFavorite, Modifier.weight(1f, fill = false).testTag("session-mark-favorite"),
        )
        SessionMarkButton(
            stringResource(if (pinned) R.string.session_marks_unpin else R.string.session_marks_pin),
            pinned, onPin, Modifier.weight(1f, fill = false).testTag("session-mark-pin"),
        )
    }
}

@Composable
private fun SessionMarkButton(label: String, marked: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    TextButton(
        onClick = onClick,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        colors = ButtonDefaults.textButtonColors(
            containerColor = if (marked) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent,
            contentColor = if (marked) colors.onSecondaryContainer else colors.primary,
        ),
    ) {
        Text(label, textAlign = TextAlign.Center)
    }
}
