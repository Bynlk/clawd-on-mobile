package dev.clawd.companion

import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w320dp-h680dp-port-mdpi")
class PhoneQuestionSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    @Test fun choosingDoesNotSendAndConfirmIsOnlyInTheSecureWindow() {
        val question = PhoneQuestion("a".repeat(32), "bbbbbbbb", "Synthetic question",
            listOf(QuestionOption("A", null), QuestionOption("B", null)))
        val answers = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                var draft by remember { mutableStateOf(QuestionDraft()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(question, draft, onChange = { draft = it(draft) },
                            onSubmit = { answers.add(draft.selected.single()) })
                    }
                }
            }
        }
        compose.onNodeWithTag("question-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("question-choice-1").performClick()
        compose.runOnIdle {
            assertTrue(answers.isEmpty())
            assertTrue(WindowInspector.getGlobalWindowViews().any { root ->
                val layout = root.layoutParams as? WindowManager.LayoutParams
                layout != null && layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            })
        }
        compose.onNodeWithTag("question-confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(1), answers) }
    }

    @Test fun approvalDisplaysFileAndRequiresExplicitConfirmAfterDenyIsSelected() {
        val approval = PhoneQuestion("a".repeat(32), "bbbbbbbb", "src/example.txt", emptyList(), DecisionKind.ReadApproval)
        val answers = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                var draft by remember { mutableStateOf(QuestionDraft()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(approval, draft, onChange = { draft = it(draft) },
                            onSubmit = { answers.add(draft.selected.single()) })
                    }
                }
            }
        }
        compose.onNodeWithText("src/example.txt").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.mobile_approvals_allow)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.mobile_approvals_deny)).assertIsDisplayed()
        compose.onNodeWithTag("question-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("question-choice-1").performClick()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("question-confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(1), answers) }
    }

    @Test fun codexCommandShowsTheExactCommandAndOnlyConfirmsInSecureWindow() {
        val command = "Write-Output 'exact command; literal punctuation'"
        val approval = PhoneQuestion("a".repeat(32), "bbbbbbbb", command, emptyList(),
            DecisionKind.CommandApproval, agent = "Codex")
        val answers = mutableListOf<Int>()
        compose.setContent {
            MaterialTheme {
                var draft by remember { mutableStateOf(QuestionDraft()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(approval, draft, onChange = { draft = it(draft) },
                            onSubmit = { answers.add(draft.selected.single()) })
                    }
                }
            }
        }
        compose.onNodeWithText("Codex · bbbbbbbb").assertIsDisplayed()
        compose.onNodeWithText(command).assertIsDisplayed()
        compose.onNodeWithTag("question-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("question-choice-0").performClick()
        compose.runOnIdle {
            assertTrue(answers.isEmpty())
            assertTrue(WindowInspector.getGlobalWindowViews().any {
                val layout = it.layoutParams as? WindowManager.LayoutParams
                layout != null && layout.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
            })
        }
        compose.onNodeWithTag("question-confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(0), answers) }
    }

    @Test fun twoChoicesStayOnUntilTheirSelectionIsExplicitlyConfirmed() {
        val question = PhoneQuestion("e".repeat(32), "ffffffff", "Synthetic multi-select",
            listOf(QuestionOption("A", null), QuestionOption("B", null), QuestionOption("C", null)), multiple = true)
        val answers = mutableListOf<Set<Int>>()
        compose.setContent {
            MaterialTheme {
                var draft by remember { mutableStateOf(QuestionDraft()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(question, draft, onChange = { draft = it(draft) },
                            onSubmit = { answers.add(draft.selected) })
                    }
                }
            }
        }
        compose.onNodeWithTag("question-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("question-choice-0").performClick().assertIsOn()
        compose.onNodeWithTag("question-choice-2").performClick().assertIsOn()
        compose.onNodeWithTag("question-choice-0").assertIsOn()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("question-confirm").performClick()
        compose.runOnIdle { assertEquals(listOf(setOf(0, 2)), answers) }
    }

    @Test fun customAnswerReplacesASingleChoiceAndOnlySendsOnConfirm() {
        val question = PhoneQuestion("a".repeat(32), "ffffffff", "Synthetic text",
            listOf(QuestionOption("A", null), QuestionOption("B", null)), freeText = true)
        val answers = mutableListOf<String?>()
        compose.setContent {
            MaterialTheme {
                var draft by remember { mutableStateOf(QuestionDraft()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(question, draft, onChange = { draft = it(draft) },
                            onSubmit = { answers.add(draft.custom) })
                    }
                }
            }
        }
        val confirm = compose.onNodeWithTag("question-confirm")
        compose.onNodeWithTag("question-choice-0").performClick()
        confirm.assertIsEnabled()
        compose.onNodeWithTag("question-custom").performClick()
        confirm.assertIsNotEnabled()
        compose.onNodeWithTag("question-custom-text").performTextInput("另一种方案")
        confirm.assertIsEnabled()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("question-choice-1").performClick()
        compose.onNodeWithTag("question-custom-text").assertDoesNotExist()
        compose.onNodeWithTag("question-custom").performClick()
        confirm.assertIsNotEnabled()
        compose.onNodeWithTag("question-custom-text").performTextInput("最后的答案")
        confirm.performClick()
        compose.runOnIdle { assertEquals(listOf("最后的答案"), answers) }
    }

    @Test fun formLetsTheUserReturnAndChangeAnAnswerBeforeOneFinalSubmission() {
        val options = listOf(QuestionOption("A", null), QuestionOption("B", null))
        val second = PhoneQuestion("a".repeat(32), "bbbbbbbb", "Second step", options, multiple = true)
        val form = PhoneQuestion(second.id, second.sessionCode, "First step", options, followUps = listOf(second))
        val answers = mutableListOf<List<Set<Int>>>()
        compose.setContent {
            MaterialTheme {
                SecurePhoneQuestions(onClose = {}) {
                    Column { QuestionnaireSteps(form, onNavigate = {}, onSubmit = { responses ->
                        answers.add(responses.map { it.selected })
                    }) }
                }
            }
        }
        val next = compose.onNodeWithTag("question-next")
        val confirm = compose.onNodeWithTag("question-confirm")
        next.assertIsNotEnabled()
        confirm.assertDoesNotExist()
        compose.onNodeWithTag("question-choice-0").performClick()
        next.performClick()
        confirm.assertIsNotEnabled()
        compose.onNodeWithTag("question-choice-0").performClick()
        compose.onNodeWithTag("question-choice-1").performClick()
        compose.runOnIdle { assertTrue(answers.isEmpty()) }
        compose.onNodeWithTag("question-previous").performClick()
        compose.onNodeWithTag("question-choice-1").performClick()
        next.performClick()
        confirm.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf(listOf(setOf(1), setOf(0, 1))), answers) }
    }
}
