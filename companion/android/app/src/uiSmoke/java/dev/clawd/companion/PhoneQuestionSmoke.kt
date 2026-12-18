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
                        PhoneQuestionChoices(question, choice, onChoose = { choice = it },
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
}
