package dev.clawd.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun PhoneQuestionDialog(lan: LanController, id: String, kind: DecisionKind,
    active: () -> Boolean, onClose: () -> Unit) {
    val approval = kind == DecisionKind.ReadApproval
    val currentActive by rememberUpdatedState(active)
    var cards by remember(lan, id, kind) { mutableStateOf<List<PhoneQuestion>?>(null) }
    var loaded by remember(lan, id, kind) { mutableStateOf(false) }
    var selected by remember(lan, id, kind) { mutableStateOf<Pair<PhoneQuestion, QuestionDraft>?>(null) }
    var answering by remember(lan, id, kind) { mutableStateOf(false) }
    var result by remember(lan, id, kind) { mutableStateOf<QuestionAnswer?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(lan, id, kind) {
        while (currentActive()) {
            if (!answering) {
                val next = lan.questions(id, kind)
                if (!currentActive()) break
                if (!answering) {
                    cards = next
                    loaded = true
                    val choice = selected
                    if (choice != null && next?.any { it.matches(choice.first) } != true) selected = null
                }
            }
            delay(2_000)
        }
    }

    SecurePhoneQuestions(onClose) {
        Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.testTag("phone-questions")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (approval) R.string.mobile_approvals_open else R.string.mobile_questions_open),
                    style = MaterialTheme.typography.titleLarge)
                Text(stringResource(when {
                    answering -> if (approval) R.string.mobile_approvals_sending else R.string.mobile_questions_sending
                    result == QuestionAnswer.Accepted -> if (approval) R.string.mobile_approvals_accepted else R.string.mobile_questions_accepted
                    result == QuestionAnswer.Unknown -> if (approval) R.string.mobile_approvals_unknown else R.string.mobile_questions_unknown
                    result == QuestionAnswer.Unavailable || (loaded && cards == null) ->
                        if (approval) R.string.mobile_approvals_unavailable else R.string.mobile_questions_unavailable
                    !loaded -> if (approval) R.string.mobile_approvals_loading else R.string.mobile_questions_loading
                    cards?.isEmpty() == true -> if (approval) R.string.mobile_approvals_empty else R.string.mobile_questions_empty
                    else -> if (approval) R.string.mobile_approvals_explanation else R.string.mobile_questions_explanation
                }))
                if (!answering) cards.orEmpty().forEach { card ->
                    val initial = selected?.takeIf { it.first.matches(card) }?.second ?: QuestionDraft()
                    PhoneQuestionChoices(card, initial, onChange = { change ->
                        if (currentActive() && !answering && cards?.any { it.matches(card) } == true) {
                            val current = selected?.takeIf { it.first.matches(card) }?.second ?: QuestionDraft()
                            selected = card to change(current)
                            result = null
                        }
                    }, onSubmit = submit@{
                        val confirmed = selected ?: return@submit
                        if (!currentActive() || answering || !confirmed.first.matches(card) || !confirmed.second.canSubmit(card) ||
                            cards?.any { it.matches(card) } != true
                        ) return@submit
                        answering = true
                        selected = null
                        cards = cards.orEmpty().filter { it.id != card.id }
                        scope.launch {
                            val outcome = lan.answerQuestion(id, card, confirmed.second)
                            if (currentActive()) {
                                result = outcome
                                answering = false
                            }
                        }
                    })
                }
                TextButton(onClick = onClose) { Text(stringResource(R.string.mobile_questions_close)) }
            }
        }
    }
}

@Composable
internal fun SecurePhoneQuestions(onClose: () -> Unit, content: @Composable () -> Unit) {
    SuppressForegroundNotices()
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        content = content,
    )
}

@Composable
internal fun PhoneQuestionChoices(
    card: PhoneQuestion,
    draft: QuestionDraft,
    onChange: ((QuestionDraft) -> QuestionDraft) -> Unit,
    onSubmit: () -> Unit,
) {
    val approval = card.kind == DecisionKind.ReadApproval
    Text("Claude Code · ${card.sessionCode}", style = MaterialTheme.typography.labelMedium)
    Text(card.question, style = MaterialTheme.typography.titleMedium)
    if (card.multiple) Text(stringResource(R.string.mobile_questions_multiple))
    val options = if (approval) listOf(
        QuestionOption(stringResource(R.string.mobile_approvals_allow), null),
        QuestionOption(stringResource(R.string.mobile_approvals_deny), null),
    ) else card.options
    Column(if (card.multiple) Modifier else Modifier.selectableGroup()) {
        options.forEachIndexed { index, option ->
            val checked = index in draft.selected
            val choose = { onChange { it.select(index, card.multiple) } }
            val selection = if (card.multiple) Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { choose() })
                else Modifier.selectable(checked, role = Role.RadioButton, onClick = choose)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("question-choice-$index")
                .then(selection),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (card.multiple) Checkbox(checked = checked, onCheckedChange = null)
                else RadioButton(selected = checked, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(option.label)
                    option.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        if (card.freeText) {
            val checked = draft.custom != null
            val choose = { onChange { it.selectCustom(card.multiple) } }
            val selection = if (card.multiple) Modifier.toggleable(checked, role = Role.Checkbox, onValueChange = { choose() })
                else Modifier.selectable(checked, role = Role.RadioButton, onClick = choose)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("question-custom").then(selection),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (card.multiple) Checkbox(checked = checked, onCheckedChange = null)
                else RadioButton(selected = checked, onClick = null)
                Text(stringResource(R.string.mobile_questions_custom))
            }
        }
    }
    draft.custom?.takeIf { card.freeText }?.let { text ->
        val invalid = text.isNotEmpty() && !card.validCustomAnswer(text)
        OutlinedTextField(value = text, onValueChange = { value -> onChange { it.edit(value) } },
            modifier = Modifier.fillMaxWidth().testTag("question-custom-text"), singleLine = true, isError = invalid,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            label = { Text(stringResource(R.string.mobile_questions_custom_text)) })
        if (invalid) Text(stringResource(if (card.multiple) R.string.mobile_questions_custom_multi_invalid
            else R.string.mobile_questions_custom_invalid), color = MaterialTheme.colorScheme.error)
    }
    Button(onSubmit, enabled = draft.canSubmit(card), modifier = Modifier.testTag("question-confirm")) {
        Text(stringResource(if (approval) R.string.mobile_approvals_confirm else R.string.mobile_questions_confirm))
    }
}
