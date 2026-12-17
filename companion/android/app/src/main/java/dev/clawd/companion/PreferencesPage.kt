package dev.clawd.companion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun PreferencesPage(prefs: Preferences) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        PetStudio()
        Text(stringResource(R.string.branch_appearance), style = MaterialTheme.typography.titleMedium)
        Surface(shape = RoundedCornerShape(22.dp)) {
            Column {
                Choice("theme", R.string.branch_theme, R.array.branch_modes, prefs.theme.ordinal) { prefs.chooseTheme(ThemeMode.entries[it]) }
                HorizontalDivider(Modifier.padding(horizontal = 18.dp))
                Choice("language", R.string.branch_lang, R.array.branch_languages, prefs.language.ordinal) { prefs.chooseLanguage(Language.entries[it]) }
            }
        }
        GroupOrderPicker(prefs)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Choice(key: String, label: Int, choices: Int, value: Int, change: (Int) -> Unit) {
    val options = androidx.compose.ui.res.stringArrayResource(choices)
    var expanded by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.testTag("choice-$key").clickable(role = Role.Button) { expanded = true },
        headlineContent = { Text(stringResource(label)) },
        trailingContent = { Text(options[value], color = MaterialTheme.colorScheme.primary) }
    )
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(stringResource(label)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                options.forEachIndexed { index, option ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(value == index, role = Role.RadioButton) {
                            expanded = false
                            change(index)
                        }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(value == index, onClick = null)
                        Text(option, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { expanded = false }) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
