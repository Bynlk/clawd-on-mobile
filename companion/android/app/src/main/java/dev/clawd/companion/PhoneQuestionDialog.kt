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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
    val approval = kind != DecisionKind.Question
    val command = kind == DecisionKind.CommandApproval
    val currentActive by rememberUpdatedState(active)
    var cards by remember(lan, id, kind) { mutableStateOf<List<PhoneQuestion>?>(null) }
    var loaded by remember(lan, id, kind) { mutableStateOf(false) }
    var selected by remember(lan, id, kind) { mutableStateOf<Pair<PhoneQuestion, QuestionDraft>?>(null) }
    var answering by remember(lan, id, kind) { mutableStateOf(false) }
    var result by remember(lan, id, kind) { mutableStateOf<QuestionAnswer?>(null) }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()

    fun submit(card: PhoneQuestion, send: suspend () -> QuestionAnswer) {
        if (!currentActive() || answering || cards?.any { it.matches(card) } != true) return
        answering = true
        selected = null
        cards = cards.orEmpty().filter { it.id != card.id }
        scope.launch {
            val outcome = send()
            if (currentActive()) {
                result = outcome
                answering = false
            }
        }
    }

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
            Column(Modifier.verticalScroll(scroll).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(when (kind) {
                    DecisionKind.Question -> R.string.mobile_questions_open
                    DecisionKind.ReadApproval -> R.string.mobile_approvals_open
                    DecisionKind.CommandApproval -> R.string.mobile_command_approval_open
                }),
                    style = MaterialTheme.typography.titleLarge)
                Text(stringResource(when {
                    answering -> if (approval) R.string.mobile_approvals_sending else R.string.mobile_questions_sending
                    result == QuestionAnswer.Accepted -> if (approval) R.string.mobile_approvals_accepted else R.string.mobile_questions_accepted
                    result == QuestionAnswer.Unknown -> if (approval) R.string.mobile_approvals_unknown else R.string.mobile_questions_unknown
                    result == QuestionAnswer.Unavailable || (loaded && cards == null) ->
                        if (approval) R.string.mobile_approvals_unavailable else R.string.mobile_questions_unavailable
                    !loaded -> if (approval) R.string.mobile_approvals_loading else R.string.mobile_questions_loading
                    cards?.isEmpty() == true -> when (kind) {
                        DecisionKind.Question -> R.string.mobile_questions_empty
                        DecisionKind.ReadApproval -> R.string.mobile_approvals_empty
                        DecisionKind.CommandApproval -> R.string.mobile_command_approval_empty
                    }
                    command -> R.string.mobile_command_approval_explanation
                    else -> if (approval) R.string.mobile_approvals_explanation else R.string.mobile_questions_explanation
                }))
                if (!answering) cards.orEmpty().forEach { card ->
                    key(card.id) {
                        if (card.followUps.isNotEmpty()) {
                            QuestionnaireSteps(card,
                                onNavigate = { scope.launch { scroll.scrollTo(0) } },
                                onSubmit = { drafts ->
                                    submit(card) { lan.answerQuestionForm(id, card, drafts) }
                                })
                        } else {
                            val initial = selected?.takeIf { it.first.matches(card) }?.second ?: QuestionDraft()
                            PhoneQuestionChoices(card, initial, onChange = { change ->
                                if (currentActive() && !answering && cards?.any { it.matches(card) } == true) {
                                    val current = selected?.takeIf { it.first.matches(card) }?.second ?: QuestionDraft()
                                    selected = card to change(current)
                                    result = null
                                }
                            }, onSubmit = {
                                val confirmed = selected?.takeIf { it.first.matches(card) }?.second
                                if (confirmed?.canSubmit(card) == true) {
                                    submit(card) { lan.answerQuestion(id, card, confirmed) }
                                }
                            })
                        }
                    }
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
    onSubmit: (() -> Unit)? = null,
) {
    val approval = card.kind != DecisionKind.Question
    val command = card.kind == DecisionKind.CommandApproval
    Text("${card.agent} · ${card.sessionCode}", style = MaterialTheme.typography.labelMedium)
    Text(card.question, style = MaterialTheme.typography.titleMedium,
        fontFamily = if (command) androidx.compose.ui.text.font.FontFamily.Monospace else null)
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
    if (onSubmit != null) {
        Button(onSubmit, enabled = draft.canSubmit(card), modifier = Modifier.testTag("question-confirm")) {
            Text(stringResource(if (approval) R.string.mobile_approvals_confirm else R.string.mobile_questions_confirm))
        }
    }
}

private class QuestionnaireDraft(val owner: PhoneQuestion, val step: Int, val answers: List<QuestionDraft>)

@Composable
internal fun QuestionnaireSteps(card: PhoneQuestion, onNavigate: () -> Unit, onSubmit: (List<QuestionDraft>) -> Unit) {
    val prompts = card.prompts
    val initial = { QuestionnaireDraft(card, 0, List(prompts.size) { QuestionDraft() }) }
    var stored by remember(card.id) { mutableStateOf(initial()) }
    val current = if (stored.owner.matches(card)) stored else initial()
    if (current !== stored) SideEffect { stored = current }
    val step = current.step
    val prompt = prompts[step]
    val draft = current.answers[step]
    Text(stringResource(R.string.mobile_questions_step, step + 1, prompts.size))
    key(step) {
        PhoneQuestionChoices(prompt, draft, onChange = { change ->
            val latest = stored
            if (latest.owner.matches(card) && latest.step == step) {
                val edited = latest.answers.toMutableList()
                edited[step] = change(edited[step])
                stored = QuestionnaireDraft(card, step, edited)
            }
        })
    }
    if (step > 0) {
        TextButton(onClick = {
            val latest = stored
            if (latest.owner.matches(card) && latest.step == step) {
                stored = QuestionnaireDraft(card, step - 1, latest.answers)
                onNavigate()
            }
        }, modifier = Modifier.testTag("question-previous")) { Text(stringResource(R.string.mobile_questions_previous)) }
    }
    if (step < prompts.lastIndex) {
        Button(onClick = {
            val latest = stored
            if (latest.owner.matches(card) && latest.step == step && latest.answers[step].canSubmit(prompt)) {
                stored = QuestionnaireDraft(card, step + 1, latest.answers)
                onNavigate()
            }
        }, enabled = draft.canSubmit(prompt), modifier = Modifier.testTag("question-next")) {
            Text(stringResource(R.string.mobile_questions_next))
        }
    } else {
        Button(onClick = {
            val latest = stored
            if (latest.owner.matches(card) && latest.step == step &&
                prompts.zip(latest.answers).all { (question, response) -> response.canSubmit(question) }) {
                onSubmit(latest.answers.toList())
            }
        }, enabled = prompts.zip(current.answers).all { (question, response) -> response.canSubmit(question) },
            modifier = Modifier.testTag("question-confirm")) {
            Text(stringResource(R.string.mobile_questions_confirm_all))
        }
    }
}
