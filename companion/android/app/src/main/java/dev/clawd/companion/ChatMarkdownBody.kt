package dev.clawd.companion

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

// Leave room for height in Compose's packed constraints, even with dense, large text.
private const val MaxCodeLineWidthPx = 8190

private class QuoteBlockPlacement {
    var coordinates: LayoutCoordinates? = null

    fun isVisible(): Boolean {
        val placed = coordinates?.takeIf { it.isAttached } ?: return false
        // Window bounds are clipped by the ancestor scroll container.
        val bounds = placed.boundsInWindow()
        return bounds.width > 0f && bounds.height > 0f
    }
}

@Composable
internal fun ChatMarkdownBody(
    blocks: List<ChatBlock>,
    modifier: Modifier = Modifier,
    onQuote: ((Int) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((index, block) in blocks.withIndex()) {
            if (block.kind == ChatBlockKind.Code) {
                key(index, block) {
                    val placement = remember { QuoteBlockPlacement() }
                    DisposableEffect(placement) {
                        onDispose { placement.coordinates = null }
                    }
                    Surface(
                        modifier = if (block.quotable && onQuote != null) {
                            Modifier.onGloballyPositioned { placement.coordinates = it }
                        } else Modifier,
                        shape = RoundedCornerShape(10.dp),
                        color = colors.surfaceVariant,
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            block.language.takeIf { it.isNotBlank() }?.let { language ->
                                Text(language, style = type.labelMedium, color = colors.onSurfaceVariant)
                            }
                            val code = block.spans.single().text
                            val maxLineWidth = with(LocalDensity.current) { MaxCodeLineWidthPx.toDp() }
                            key(code) {
                                val scroll = rememberScrollState()
                                Text(
                                    code,
                                    // Cap the scroll content, so lines wrap only at the pixel limit.
                                    modifier = Modifier.testTag("chat-markdown-code")
                                        .horizontalScroll(scroll)
                                        .widthIn(max = maxLineWidth),
                                    softWrap = true,
                                    style = type.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.onSurfaceVariant,
                                )
                                // maxValue is unknown until the scroll viewport is measured.
                                if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                                    Text(
                                        stringResource(R.string.chat_code_horizontal_hint),
                                        modifier = Modifier.testTag("chat-code-horizontal-hint"),
                                        style = type.labelSmall,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                            if (block.quotable && onQuote != null) {
                                TextButton(
                                    onClick = {
                                        if (placement.isVisible()) onQuote(index)
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("chat-code-quote"),
                                ) {
                                    Text(stringResource(R.string.chat_quote_label))
                                }
                            }
                        }
                    }
                }
                continue
            }
            val text = buildAnnotatedString {
                for (span in block.spans) {
                    when (span.kind) {
                        ChatSpanKind.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(span.text) }
                        ChatSpanKind.InlineCode -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace,
                            background = colors.surfaceVariant, color = colors.onSurfaceVariant)) {
                            append(span.text)
                        }
                        ChatSpanKind.Plain -> append(span.text)
                    }
                }
            }
            when (block.kind) {
                ChatBlockKind.Heading -> Text(
                    text,
                    modifier = Modifier.semantics { heading() },
                    style = when (block.level) {
                        1 -> type.headlineSmall
                        2 -> type.titleLarge
                        3 -> type.titleMedium
                        4 -> type.titleSmall
                        5 -> type.bodyLarge
                        else -> type.bodyMedium
                    },
                    fontWeight = FontWeight.SemiBold,
                )
                ChatBlockKind.Quote -> Surface(shape = RoundedCornerShape(8.dp), color = colors.surfaceVariant) {
                    Text(text, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = type.bodyMedium, color = colors.onSurfaceVariant)
                }
                ChatBlockKind.ListItem -> Text(text, modifier = Modifier.padding(start = 8.dp), style = type.bodyMedium)
                ChatBlockKind.Paragraph -> Text(text, style = type.bodyMedium)
                ChatBlockKind.Code -> Unit // Rendered above.
            }
        }
    }
}
