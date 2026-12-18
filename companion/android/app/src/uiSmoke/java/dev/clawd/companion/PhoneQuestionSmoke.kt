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
                var choice by remember { mutableStateOf<Int?>(null) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(question, choice?.let(::setOf).orEmpty(), onChoose = { choice = it },
                            onSubmit = { choice?.let(answers::add) })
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
                var choice by remember { mutableStateOf<Int?>(null) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(approval, choice?.let(::setOf).orEmpty(), onChoose = { choice = it },
                            onSubmit = { choice?.let(answers::add) })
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

    @Test fun twoChoicesStayOnUntilTheirSelectionIsExplicitlyConfirmed() {
        val question = PhoneQuestion("e".repeat(32), "ffffffff", "Synthetic multi-select",
            listOf(QuestionOption("A", null), QuestionOption("B", null), QuestionOption("C", null)), multiple = true)
        val answers = mutableListOf<Set<Int>>()
        compose.setContent {
            MaterialTheme {
                var chosen by remember { mutableStateOf(emptySet<Int>()) }
                SecurePhoneQuestions(onClose = {}) {
                    Column {
                        PhoneQuestionChoices(question, chosen, onChoose = {
                            chosen = if (it in chosen) chosen - it else chosen + it
                        }, onSubmit = { answers.add(chosen) })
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
}
