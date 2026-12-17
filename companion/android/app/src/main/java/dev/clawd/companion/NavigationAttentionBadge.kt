package dev.clawd.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

@Composable
internal fun NavigationAttentionBadge(count: Int, icon: @Composable () -> Unit) {
    if (count <= 0) {
        icon()
        return
    }
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val displayedCount = if (count > 99) stringResource(R.string.navigation_attention_overflow) else count.toString()
    Column(
        Modifier.testTag("navigation-attention-badge")
            .padding(horizontal = 3.dp)
            .heightIn(min = 23.dp)
            .background(colors.primary, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.3f))
        ) {
            BadgeLine(stringResource(R.string.navigation_attention_badge_label), "navigation-attention-badge-text")
            BadgeLine(displayedCount, "navigation-attention-badge-count")
        }
    }
}

@Composable
private fun BadgeLine(label: String, tag: String) {
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        label,
        modifier = Modifier.testTag(tag).clearAndSetSemantics {
            getTextLayoutResult { results ->
                layout.value?.let { results.add(it) } ?: false
            }
        },
        color = MaterialTheme.colorScheme.onPrimary,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        softWrap = false,
        maxLines = 1,
        onTextLayout = { layout.value = it },
    )
}
