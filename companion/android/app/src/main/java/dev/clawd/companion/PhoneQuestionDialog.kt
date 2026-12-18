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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun PhoneQuestionDialog(lan: LanController, id: String, active: () -> Boolean, onClose: () -> Unit) {
    val currentActive by rememberUpdatedState(active)
    var cards by remember(lan, id) { mutableStateOf<List<PhoneQuestion>?>(null) }
    var loaded by remember(lan, id) { mutableStateOf(false) }
    var selected by remember(lan, id) { mutableStateOf<Pair<PhoneQuestion, Int>?>(null) }
    var answering by remember(lan, id) { mutableStateOf(false) }
    var result by remember(lan, id) { mutableStateOf<QuestionAnswer?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(lan, id) {
        while (currentActive()) {
            if (!answering) {
                val next = lan.questions(id)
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
                Text(stringResource(R.string.mobile_questions_open), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(when {
                    answering -> R.string.mobile_questions_sending
                    result == QuestionAnswer.Accepted -> R.string.mobile_questions_accepted
                    result == QuestionAnswer.Unknown -> R.string.mobile_questions_unknown
                    result == QuestionAnswer.Unavailable -> R.string.mobile_questions_unavailable
                    !loaded -> R.string.mobile_questions_loading
                    cards == null -> R.string.mobile_questions_unavailable
                    cards?.isEmpty() == true -> R.string.mobile_questions_empty
                    else -> R.string.mobile_questions_explanation
                }))
                if (!answering) cards.orEmpty().forEach { card ->
                    val choice = selected?.takeIf { it.first.matches(card) }?.second
                    PhoneQuestionChoices(card, choice, onChoose = { index ->
                        if (currentActive() && !answering && cards?.any { it.matches(card) } == true) {
                            selected = card to index
                            result = null
                        }
                    }, onSubmit = submit@{
                        val confirmed = selected ?: return@submit
                        if (!currentActive() || answering || !confirmed.first.matches(card) ||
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
    selected: Int?,
    onChoose: (Int) -> Unit,
    onSubmit: () -> Unit,
) {
    Text("Claude Code · ${card.sessionCode}", style = MaterialTheme.typography.labelMedium)
    Text(card.question, style = MaterialTheme.typography.titleMedium)
    Column(Modifier.selectableGroup()) {
        card.options.forEachIndexed { index, option ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("question-choice-$index")
                .selectable(selected == index, role = Role.RadioButton, onClick = { onChoose(index) }),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RadioButton(selected = selected == index, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(option.label)
                    option.description?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
    Button(onSubmit, enabled = selected != null, modifier = Modifier.testTag("question-confirm")) {
        Text(stringResource(R.string.mobile_questions_confirm))
    }
}
