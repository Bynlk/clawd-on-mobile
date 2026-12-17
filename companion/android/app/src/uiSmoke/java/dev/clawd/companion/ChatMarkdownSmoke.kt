package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Uses production message rendering with generated text in a test-only host. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h844dp-port-mdpi")
class ChatMarkdownSmoke {
    @get:Rule val compose = createAndroidComposeRule<BrowserFixtureActivity>()

    private val title = "部署检查"
    private val code = "    val names = listOf(" +
        (1..16).joinToString(", ") { "\"checkpoint-$it\"" } + ")  // END"
    private val link = "[报告](https://example.invalid/report)"
    private val image = "![预览](https://example.invalid/preview.png)"
    private val user = "**按原文显示** $link"
    private val assistant = listOf("# $title", "",
        "- **状态正常**，运行 `verify`。", "",
        "> 这是供阅读测试的合成回复。", "",
        "```kotlin", code, "", "    println(names.size)", "```",
        "", "$link $image").joinToString("\n")

    private fun show(wide: Boolean) {
        val row = SessionRow("synthetic", "test-desk", "Studio", "Codex", "Atlas", "阅读示例", 1, chat = "read")
        val peer = LanCredentials("localhost", 1234, row.deviceId, "Studio", "unused")
        val wire = object : ChatTransport {
            override fun history(peer: LanCredentials, sessionId: String, chatEpoch: String?, before: String?) =
                LanHistory(listOf(
                    LanMessage("1", "user", user, 1, false),
                    LanMessage("2", "assistant", assistant, 2, false)
                ), null)
            override fun send(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String, text: String): String =
                error("read-only fixture")
            override fun result(peer: LanCredentials, sessionId: String, chatEpoch: String?, operationId: String): String =
                error("read-only fixture")
        }
        val chat = LanChat(wire, ReceiptLedger(TestReceipts())) { _, _ -> peer }
        compose.setContent {
            MaterialTheme {
                if (wide) SessionPanes(browser = { Text("合成会话列表") }, detail = {
                    ChatDialog(row, chat, embedded = true) {}
                })
                else ChatDialog(row, chat, embedded = true) {}
            }
        }
        compose.waitUntil(6000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun capture(name: String) {
        if (System.getenv("CLAWD_CHAT_MARKDOWN_CAPTURE") != "1") return
        val companion = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { it.name == "companion" && File(it, "android/app/build.gradle").isFile }
        val directory = File(companion, ".work/mumu-31/r2")
        check(directory.mkdirs() || directory.isDirectory)
        compose.waitForIdle()
        val bitmap = compose.runOnIdle {
            val view = compose.activity.window.decorView
            check(view.width > 0 && view.height > 0)
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            val colors = mutableSetOf<Int>()
            for (y in 0 until bitmap.height step 4) for (x in 0 until bitmap.width step 4) {
                colors += bitmap.getPixel(x, y)
            }
            check(colors.size > 32) { "Refusing blank or incomplete Android frame" }
            File(directory, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun assertReading(name: String) {
        val viewport = compose.onNodeWithTag("chat-message-list")
        viewport.performScrollToNode(hasText(user))
        compose.onNodeWithText(user).assertIsDisplayed()
        viewport.performScrollToNode(hasText(title))
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText("# $title", substring = true).assertDoesNotExist()
        compose.onNodeWithText("状态正常", substring = true).assertExists()
        capture("$name-01")

        val literalLinks = hasText(link, substring = true) and hasText(image, substring = true)
        viewport.performScrollToNode(literalLinks)
        compose.onNode(literalLinks).assertIsDisplayed().assert(hasClickAction().not())
        capture("$name-02")

        val horizontalRange = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        viewport.performScrollToNode(horizontalRange)
        val block = compose.onNode(horizontalRange).assertIsDisplayed()
        val codeAnchor = compose.onNodeWithTag("chat-markdown-code").assertIsDisplayed()
        val verticalBefore = codeAnchor.getUnclippedBoundsInRoot().top
        val before = block.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        block.performTouchInput { swipeLeft() }
        val after = block.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value()
        assertTrue("A long code line must scroll horizontally within its own block", after > before)
        assertEquals("A code swipe must not move the code block vertically",
            verticalBefore, codeAnchor.assertIsDisplayed().getUnclippedBoundsInRoot().top)
        val hint = hasTestTag("chat-code-horizontal-hint")
        viewport.performScrollToNode(hint)
        compose.onNode(hint).assertIsDisplayed()
        capture("$name-03")

        val rangeKey = SemanticsProperties.HorizontalScrollAxisRange
        val start = block.fetchSemanticsNode().config[rangeKey]
        block.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
            scroll(start.maxValue() - start.value(), 0f)
        }
        compose.waitUntil(6000) {
            val range = block.fetchSemanticsNode().config[rangeKey]
            range.value() == range.maxValue()
        }
        val endRange = block.fetchSemanticsNode().config[rangeKey]
        assertEquals(endRange.maxValue(), endRange.value(), 0f)
        val layout = codeAnchor.textLayout()
        val marker = layout.layoutInput.text.text.indexOf("END")
        assertTrue("The rendered code must contain the END marker", marker >= 0)
        val first = layout.getBoundingBox(marker)
        val last = layout.getBoundingBox(marker + 2)
        val codeBounds = codeAnchor.getUnclippedBoundsInRoot()
        val width = (codeBounds.right - codeBounds.left).value *
            compose.activity.resources.displayMetrics.density
        val left = first.left - endRange.value()
        val right = last.right - endRange.value()
        assertTrue("END must fit inside the code viewport. left=$left right=$right width=$width",
            left >= -1f && right > left && right <= width + 1f)
        capture("$name-04")
    }

    @Test fun phoneRendersMarkdownAndKeepsUserAndLinksLiteral() {
        show(wide = false)
        assertReading("01")
    }

    @Test @Config(qualifiers = "zh-rCN-w960dp-h740dp-land-mdpi")
    fun tabletRendersTheSameContentAndScrollsCodeLocally() {
        show(wide = true)
        compose.onNodeWithText("合成会话列表").assertIsDisplayed()
        assertReading("02")
        compose.onNodeWithText("合成会话列表").assertIsDisplayed()
    }

    @Test fun onlyOverflowingCodeShowsTheHorizontalScrollHint() {
        val short = "x = 1"
        val fence = "\u0060\u0060\u0060"
        val blocks = parseChatMarkdown("$fence\n$short\n$fence\n\n$fence\n$code\n$fence")
        compose.setContent { MaterialTheme { ChatMarkdownBody(blocks) } }
        val codeTag = hasTestTag("chat-markdown-code")
        val shortNode = compose.onNode(codeTag and hasText(short)).assertIsDisplayed()
        val longNode = compose.onNode(codeTag and hasText(code)).assertIsDisplayed()
        val range = SemanticsProperties.HorizontalScrollAxisRange
        assertEquals(0f, shortNode.fetchSemanticsNode().config[range].maxValue(), 0f)
        assertTrue(longNode.fetchSemanticsNode().config[range].maxValue() > 0f)
        val hint = compose.onNodeWithTag("chat-code-horizontal-hint").assertIsDisplayed()
        val hintBounds = hint.getUnclippedBoundsInRoot()
        assertTrue("The single hint must be placed under the overflowing code block",
            hintBounds.top >= longNode.getUnclippedBoundsInRoot().bottom)
        compose.onAllNodesWithTag("chat-code-horizontal-hint").assertCountEquals(1)
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-xxhdpi")
    fun highDensityLargeTextPreserves4092CharactersFromOneSourceLine() {
        val line = "长".repeat(4091) + "尾"
        // The unclosed fence and newline leave 4092 characters inside the 4096 limit.
        val blocks = parseChatMarkdown("\u0060\u0060\u0060\n$line")
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                MaterialTheme {
                    // As in the chat list, the viewport is bounded, while the item
                    // can measure its complete wrapped height in the scroll direction.
                    LazyColumn(Modifier.fillMaxSize()) {
                        item { ChatMarkdownBody(blocks) }
                    }
                }
            }
        }
        val code = compose.onNodeWithTag("chat-markdown-code").assertIsDisplayed().assertTextContains(line)
        val range = code.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
        assertTrue("The capped code layout still supports horizontal scrolling", range.maxValue() > 0f)
        val layout = code.textLayout()
        assertEquals(line, layout.layoutInput.text.text)
        val lastLine = layout.getLineForOffset(line.lastIndex)
        val visibleEnd = layout.getLineEnd(lastLine, visibleEnd = true)
        val tail = layout.getBoundingBox(line.lastIndex)
        val measured = "size=${layout.size}, lineCount=${layout.lineCount}, lastLine=$lastLine, " +
            "visibleEnd=$visibleEnd, ellipsized=${layout.isLineEllipsized(lastLine)}, tail=$tail"
        assertTrue("The measured code must be at most 8190 physical pixels wide. $measured",
            layout.size.width in 1..8190)
        assertEquals("The final line must contain the full text. $measured", line.length, visibleEnd)
        assertTrue("The final character must have a measured glyph on a wrapped line. $measured",
            lastLine > 0 && !layout.isLineEllipsized(lastLine) && tail.width > 0f &&
                tail.height > 0f && tail.top >= 0f && tail.bottom <= layout.size.height + 1f)
    }

    @Test @Config(qualifiers = "zh-rCN-w390dp-h844dp-port-xxhdpi")
    fun highDensityLargeTextCanReachEndAfterFourThousandCodeLineBreaks() {
        val first = "代码首行"
        val last = "代码末行"
        val body = first + "\n".repeat(4000) + last
        val blocks = parseChatMarkdown("\u0060\u0060\u0060\n$body")
        lateinit var scrollToEnd: () -> Unit
        var density = 0f
        compose.setContent {
            density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale = 2f)) {
                MaterialTheme {
                    val scroll = rememberScrollState()
                    val scope = rememberCoroutineScope()
                    scrollToEnd = { scope.launch { scroll.scrollTo(scroll.maxValue) } }
                    Box(Modifier.fillMaxSize().testTag("long-code-viewport").verticalScroll(scroll)) {
                        ChatMarkdownBody(blocks)
                    }
                }
            }
        }
        val textLayout = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)
        compose.onNode(hasText(first, substring = true) and textLayout, useUnmergedTree = true)
            .assertIsDisplayed()
        val viewport = compose.onNodeWithTag("long-code-viewport").getUnclippedBoundsInRoot()
        compose.runOnIdle { scrollToEnd() }
        val tail = compose.onNode(hasText(last, substring = true) and textLayout, useUnmergedTree = true)
            .assertIsDisplayed()
        val layout = tail.textLayout()
        val lineEnd = layout.layoutInput.text.text.lastIndexOf(last) + last.lastIndex
        assertTrue("The rendered tail must contain the final characters", lineEnd >= last.lastIndex)
        val bottom = tail.getUnclippedBoundsInRoot().top.value + layout.getBoundingBox(lineEnd).bottom / density
        assertTrue("The final glyph must be visible inside the scrolled viewport",
            bottom > viewport.top.value && bottom <= viewport.bottom.value + 1f)
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }
}
