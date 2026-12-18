package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class ChatCodeQuoteSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val a = row("fixture-a")
    private val b = row("fixture-b")
    private val first = "    alpha()  \n\n    keep()"
    private val second = "    beta()  \n" + "\u0060\u0060\u0060" + "\n    end()"
    private val other = "    fromOtherComputer()"
    private val tall = (1..48).joinToString("\n") { "    tallFixtureLine$it()" }
    private val quote = hasTestTag("chat-code-quote")

    private fun row(device: String) = SessionRow("same", device, "Studio", "Codex", "Atlas",
        "Review", 1L, chat = "write", chatEpoch = "a".repeat(32))

    private fun fence(content: String, length: Int = 3): String {
        val ticks = "\u0060".repeat(length)
        return "$ticks\n$content\n$ticks"
    }

    private fun message(id: String, role: String, content: String, cut: Boolean = false) =
        LanMessage(id, role, content, 10L, cut)

    private data class Staged(val revision: Int, val messages: List<LanMessage>)

    private inner class Fixture(
        initialEmbedded: Boolean,
        private val longHistory: Boolean = false,
        private val secondCode: String = second,
    ) {
        val selected = mutableStateOf<SessionRow?>(a)
        val embedded = mutableStateOf(initialEmbedded)
        val sends = AtomicInteger()
        @Volatile var writeA = true
        @Volatile var firstCode = first
        @Volatile private var staged: Staged? = null
        private val returned = AtomicInteger()
        val accepted = AtomicInteger()
        private val sourceA = LanCredentials("192.168.1.2", 3333, a.deviceId, "Studio", "test")
        private val sourceB = LanCredentials("192.168.1.2", 3334, b.deviceId, "Studio", "test")
        private val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?): LanHistory {
                if (peer.pin != a.deviceId) return LanHistory(listOf(message("ref", "assistant", fence(other))), null)
                val page = staged
                if (page != null) {
                    returned.set(page.revision)
                    return LanHistory(page.messages, null)
                }
                return LanHistory(listOf(
                    message("ref", "assistant", "Sample\n\n" + fence(firstCode) + "\n\n" + fence(secondCode, 4)),
                    message("user", "user", fence("userSnippet()")),
                    message("cut", "assistant", fence("truncatedSnippet()"), cut = true),
                    message("open", "assistant", "\u0060\u0060\u0060\nunfinishedSnippet()"),
                ) + if (longHistory) (1..18).map {
                    message("extra-$it", "user", "Distant fixture message $it")
                } else emptyList(), null)
            }

            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String {
                sends.incrementAndGet()
                error("A quote must not send")
            }

            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
                error("A quote must not check a receipt")
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { row, write ->
            when (row.deviceId) {
                a.deviceId -> sourceA.takeUnless { write && !writeA }
                b.deviceId -> sourceB
                else -> null
            }
        }

        init {
            runBlocking { chat.restore(setOf(a.deviceId, b.deviceId)) }
            compose.setContent {
                MaterialTheme {
                    selected.value?.let { row -> key(row.deviceId, embedded.value) {
                        ChatDialog(row, chat, embedded = embedded.value, nowMillis = {
                            val revision = returned.get()
                            accepted.set(revision)
                            60_000L * (revision + 1)
                        }) { selected.value = null }
                    } }
                }
            }
        }

        fun stage(revision: Int, messages: List<LanMessage>) {
            staged = Staged(revision, messages)
            compose.waitUntil(6000) { accepted.get() == revision }
            compose.onNodeWithText(compose.activity.getString(R.string.chat_latest_updates)).assertIsDisplayed()
        }
    }

    @Test fun projectPathEditorCancelsAndRejectsStaleApplyWithoutSending() {
        val f = Fixture(initialEmbedded = false)
        val open = compose.onNodeWithTag("chat-path-open")
        compose.waitUntil(6000) { open.isDisplayed() }
        focusSecureDialog()
        compose.runOnIdle { f.chat.drafts[a] = "Draft A" }
        open.performClick()
        val input = compose.onNodeWithTag("chat-path-input").assertIsDisplayed()
        val insert = compose.onNodeWithTag("chat-path-insert")
        input.performTextInput("../private")
        input.assertTextContains("../private")
        insert.performClick()
        compose.onNodeWithTag("chat-path-error").assertIsDisplayed()
        compose.onNodeWithTag("chat-path-cancel").performClick()
        compose.runOnIdle { assertEquals("Draft A", f.chat.drafts[a]) }
        open.performClick()
        input.performTextInput("docs/notes.md")
        val stale = insert.fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        insert.performClick()
        compose.runOnIdle {
            val label = compose.activity.getString(R.string.chat_path_marker)
            assertEquals("Draft A\n\n$label docs/notes.md", f.chat.drafts[a])
            f.selected.value = b
        }
        compose.waitUntil(6000) { open.isDisplayed() }
        focusSecureDialog()
        open.performClick()
        input.performTextInput("docs/for-b.md")
        compose.runOnIdle {
            stale()
            assertEquals("", f.chat.drafts[b])
            assertEquals(0, f.sends.get())
        }
    }

    @Test fun completeAssistantBlocksAppendExactTextAndRejectOverflowWithNoSend() {
        val f = Fixture(initialEmbedded = true)
        codeButton(first, second).assertIsDisplayed()
        capture("01")
        codeButton(first, second).performClick()
        compose.runOnIdle { assertTrue(f.chat.drafts[a].endsWith(fence(first))) }
        compose.runOnIdle { f.chat.drafts[a] = "Existing draft " }
        val secondButton = codeButton(second, first)
        compose.onNode(hasSetTextAction()).assertTextContains("Existing draft ")
        capture("01a")
        secondButton.performClick()
        val label = compose.activity.getString(R.string.chat_quote_marker)
        val appended = label + "\n" + fence(second, 4)
        compose.runOnIdle { assertEquals("Existing draft \n\n$appended", f.chat.drafts[a]) }
        compose.onNodeWithText(compose.activity.getString(R.string.chat_quote_inserted)).assertIsDisplayed()
        capture("02")
        val draft = compose.onNode(hasSetTextAction()).assertIsDisplayed()
        draft.performTouchInput { swipeUp(startY = bottom - 4f, endY = top + 4f, durationMillis = 430) }
        draft.assertTextContains("Existing draft \n\n$appended")
        capture("03")

        val original = "x".repeat(4000 - appended.length - 2)
        compose.runOnIdle { f.chat.drafts[a] = original }
        codeButton(second, first).performClick()
        compose.runOnIdle { assertEquals("$original\n\n$appended", f.chat.drafts[a]) }
        val overLimit = original + "x"
        compose.runOnIdle { f.chat.drafts[a] = overLimit }
        codeButton(second, first).performClick()
        compose.runOnIdle { assertEquals(overLimit, f.chat.drafts[a]) }
        compose.onNodeWithText(compose.activity.getString(R.string.chat_quote_too_long)).assertIsDisplayed()
        assertNoQuoteOn("truncatedSnippet()")
        assertNoQuoteOn("unfinishedSnippet()")
        assertNoQuoteOn("userSnippet()")
        assertEquals(0, f.sends.get())
    }

    @Test fun protectedWindowRejectsClosedCrossDeviceAndRevokedActions() {
        val f = Fixture(initialEmbedded = false)
        val old = onClick(codeButton(first, second))
        compose.runOnIdle {
            assertTrue(checkNotNull(ShadowDialog.getLatestDialog()?.window).attributes.flags and FLAG_SECURE != 0)
            f.selected.value = null
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.runOnIdle { old(); assertEquals("", f.chat.drafts[a]); f.selected.value = a }
        val reopened = onClick(codeButton(first, second))
        compose.runOnIdle { old(); assertEquals("", f.chat.drafts[a]); f.selected.value = b }
        val bButton = codeButton(other)
        compose.runOnIdle { reopened(); assertEquals("", f.chat.drafts[a]); assertEquals("", f.chat.drafts[b]) }
        focusSecureDialog()
        bButton.performClick()
        val savedB = compose.runOnIdle { f.chat.drafts[b] }
        assertTrue(savedB.endsWith(fence(other)))
        compose.runOnIdle { f.selected.value = a }
        val revokedClick = onClick(codeButton(first, second))
        compose.runOnIdle {
            f.writeA = false
            f.chat.drafts.retain(listOf(a.copy(chat = "read"), b))
            revokedClick()
            assertEquals("", f.chat.drafts[a])
            assertEquals(savedB, f.chat.drafts[b])
            f.writeA = true
            f.selected.value = a.copy(chatEpoch = null)
        }
        scrollMessage(hasText(first))
        compose.onAllNodes(quote).assertCountEquals(0)
        assertEquals(0, f.sends.get())
    }

    @Test fun scrolledOutEditedAndReplacedPresentationButtonsAreStale() {
        val f = Fixture(initialEmbedded = true, longHistory = true)
        val old = onClick(codeButton(first, second))
        compose.onNodeWithTag("chat-message-list").performScrollToNode(hasText("Distant fixture message 18"))
        compose.onNodeWithText("Distant fixture message 18").assertIsDisplayed()
        compose.runOnIdle { old(); assertEquals("", f.chat.drafts[a]) }

        val staleEdit = onClick(codeButton(first, second))
        val replacement = "    replacementText()"
        f.firstCode = replacement
        compose.waitUntil(6000) {
            compose.onAllNodesWithText(compose.activity.getString(R.string.chat_latest_updates))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.runOnIdle { staleEdit(); assertEquals("", f.chat.drafts[a]) }
        compose.onNodeWithTag("chat-latest-button").performClick()

        val oldEmbedded = onClick(codeButton(replacement, second))
        compose.runOnIdle { f.embedded.value = false }
        compose.onNode(isDialog()).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(checkNotNull(ShadowDialog.getLatestDialog()?.window).attributes.flags and FLAG_SECURE != 0)
            oldEmbedded()
            assertEquals("", f.chat.drafts[a])
        }
        focusSecureDialog()
        codeButton(replacement, second).performClick()
        compose.runOnIdle { assertTrue(f.chat.drafts[a].endsWith(fence(replacement))) }
        assertEquals(0, f.sends.get())
    }

    @Test fun twoDeferredPagesCannotMakeSupersededCodeQuotableAgain() {
        val f = Fixture(initialEmbedded = true, longHistory = true)
        val originalDraft = "Existing draft stays"
        compose.runOnIdle { f.chat.drafts[a] = originalDraft }
        val old = onClick(codeButton(first, second))

        f.stage(1, listOf(message("ref", "assistant", fence("replacement pending")),
            message("latest-1", "user", "First staged page")))
        assertOldCodeStaysUnquotable(f, originalDraft, old)
        f.stage(2, listOf(message("latest-2", "user", "Second staged page")))
        assertOldCodeStaysUnquotable(f, originalDraft, old)

        compose.onNodeWithTag("chat-latest-button").performClick()
        compose.onNodeWithText("Second staged page").assertIsDisplayed()
        compose.onNodeWithText(first).assertDoesNotExist()
        assertEquals(0, f.sends.get())
    }

    private fun assertOldCodeStaysUnquotable(f: Fixture, original: String, old: () -> Boolean) {
        compose.onNodeWithText(first).assertIsDisplayed()
        compose.onNode(quote and hasAnyAncestor(hasAnyDescendant(hasText(first)))).assertDoesNotExist()
        compose.runOnIdle { old(); assertEquals(original, f.chat.drafts[a]) }
        assertEquals(0, f.sends.get())
    }

    @Test fun aVisibleMessageDoesNotAuthorizeItsOffscreenBlock() {
        val f = Fixture(initialEmbedded = true, longHistory = true, secondCode = tall)
        val firstQuote = quote and hasAnyAncestor(hasAnyDescendant(hasText(first)) and
            hasAnyDescendant(hasText("tallFixtureLine48()", substring = true)).not())
        scrollMessage(firstQuote)
        val firstButton = compose.onNode(firstQuote).performScrollTo().assertIsDisplayed()
        val firstPosition = firstButton.getUnclippedBoundsInRoot()
        val old = onClick(firstButton)
        val secondQuote = quote and hasAnyAncestor(
            hasAnyDescendant(hasText("tallFixtureLine48()", substring = true)) and
                hasAnyDescendant(hasText(first)).not())
        val lastButton = compose.onNode(secondQuote).performScrollTo().assertIsDisplayed()
        val viewport = compose.onNodeWithTag("chat-message-list").getUnclippedBoundsInRoot()
        val lastPosition = lastButton.getUnclippedBoundsInRoot()
        assertTrue("The last quote button must end inside the chat viewport: $lastPosition in $viewport",
            lastPosition.top >= viewport.top && lastPosition.bottom <= viewport.bottom)
        val movedFirst = firstButton.getUnclippedBoundsInRoot()
        assertTrue("Scrolling within the same message must move the first button above the viewport: $firstPosition → $movedFirst",
            movedFirst.top < firstPosition.top && movedFirst.bottom <= viewport.top)
        compose.onNodeWithText(first).assertIsNotDisplayed()
        firstButton.assertIsNotDisplayed()
        compose.runOnIdle { old(); assertEquals("", f.chat.drafts[a]) }
        assertEquals(0, f.sends.get())
    }

    private fun focusSecureDialog() {
        compose.runOnIdle {
            val window = checkNotNull(ShadowDialog.getLatestDialog()?.window)
            assertTrue(window.attributes.flags and FLAG_SECURE != 0)
            val root = ReflectionHelpers.callInstanceMethod<Any>(window.decorView, "getViewRootImpl")
            Shadow.extract<ShadowViewRootImpl>(root).callWindowFocusChanged(true)
        }
        compose.waitForIdle()
        assertTrue(checkNotNull(ShadowDialog.getLatestDialog()?.window).decorView.hasWindowFocus())
    }

    private fun codeButton(code: String, other: String? = null): SemanticsNodeInteraction {
        val seen = hasText(code)
        val family = hasAnyDescendant(seen)
        val block = if (other == null) family else family and hasAnyDescendant(hasText(other)).not()
        val target = quote and hasAnyAncestor(block)
        scrollMessage(target)
        return compose.onNode(target).assertIsDisplayed()
    }

    private fun assertNoQuoteOn(code: String) {
        scrollMessage(hasText(code, substring = true))
        compose.onNode(quote and hasAnyAncestor(hasAnyDescendant(hasText(code, substring = true)) and
            hasAnyDescendant(hasText(first)).not())).assertDoesNotExist()
    }

    private fun scrollMessage(test: SemanticsMatcher) {
        compose.waitUntil(6000) {
            compose.onAllNodes(hasTestTag("chat-markdown-code") or
                hasText("Distant fixture message ", substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("chat-message-list").performScrollToNode(test)
    }

    private fun onClick(node: SemanticsNodeInteraction) =
        checkNotNull(node.fetchSemanticsNode().config[SemanticsActions.OnClick].action)

    private fun capture(name: String) {
        if (System.getenv("CLAWD_CHAT_CODE_QUOTE_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-58/r2")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            check(compose.activity.window.attributes.flags and FLAG_SECURE == 0)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            File(directory, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
