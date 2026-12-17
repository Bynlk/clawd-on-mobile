package dev.clawd.companion

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private val DetailShape = RoundedCornerShape(6.dp)

@Composable
internal fun DemoDetail(demo: DemoRun, state: DemoState, onStateChange: (DemoState) -> Unit, showBack: Boolean) {
    val session = state.selected ?: return
    val target = session.target
    val checked = state.checked(target)
    val scroll = remember(target) { ScrollState(0) }
    // A choice is never restored after rotation or carried over to another request.
    var choice by remember(target, session.status) { mutableStateOf<Boolean?>(null) }
    val message = when (session.status) {
        DemoStatus.Pending -> if (session.dangerous) R.string.detail_warning else R.string.detail_pending
        DemoStatus.Running -> R.string.detail_running
        DemoStatus.Queued -> R.string.detail_queued
        DemoStatus.Unknown -> if (checked) R.string.detail_unresolved else R.string.detail_unknown
        DemoStatus.Handled -> R.string.detail_handled
        DemoStatus.ReadOnly -> R.string.detail_readonly
        DemoStatus.Offline -> R.string.detail_offline
        DemoStatus.Approved -> R.string.detail_approved
        DemoStatus.Denied -> R.string.detail_denied
    }
    val pending = session.status == DemoStatus.Pending
    val colors = MaterialTheme.colorScheme
    val warning = pending && session.dangerous
    val accent = when {
        warning -> colors.error
        pending -> colors.primary
        else -> colors.outlineVariant
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showBack) {
            TextButton(
                onClick = { onStateChange(state.back()) },
                modifier = Modifier.align(Alignment.Start).padding(start = 8.dp).sizeIn(48.dp, 48.dp),
            ) { Text(stringResource(R.string.detail_back)) }
        }
        Column(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)
                .verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DemoStatusBadge(session.status)
            TargetSummary(session)
            Text(session.title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = DetailShape, border = BorderStroke(1.dp, accent),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(message),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (warning) colors.error else colors.onSurface,
                    )
                    session.command?.let { CommandPreview(it) }
                    Text(stringResource(R.string.detail_simulated),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (pending && session.command != null) {
                        if (session.chatCapable) {
                            Text(stringResource(R.string.chat_pending), color = colors.primary)
                        }
                        DecisionButtons(warning) { choice = it }
                    } else if (session.status == DemoStatus.Unknown && !checked) {
                        Button(
                            onClick = { onStateChange(state.check(target)) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = DetailShape,
                        ) { Text(stringResource(R.string.detail_check)) }
                    }
                }
            }
            demo.snapshot(target)?.let { ChatPanel(demo, session, it) }
        }
    }
    choice?.let { approve ->
        val action = when {
            !approve -> R.string.detail_confirm_deny
            warning -> R.string.detail_confirm_delete
            else -> R.string.detail_confirm_approve
        }
        AlertDialog(
            onDismissRequest = { choice = null },
            shape = DetailShape,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.detail_simulated), style = MaterialTheme.typography.labelMedium,
                        color = colors.primary)
                    Text(stringResource(action), style = MaterialTheme.typography.titleMedium)
                }
            },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TargetSummary(session)
                    if (warning) Text(stringResource(R.string.detail_warning), color = colors.error)
                    session.command?.let { CommandPreview(it) }
                }
            },
            dismissButton = {
                TextButton(onClick = { choice = null }, modifier = Modifier.sizeIn(48.dp, 48.dp)) {
                    Text(stringResource(R.string.detail_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (choice == approve) {
                            choice = null
                            onStateChange(state.decide(target, approve, confirmed = true))
                        }
                    },
                    shape = DetailShape,
                    modifier = Modifier.sizeIn(48.dp, 48.dp),
                    colors = decisionColors(warning && approve),
                ) { Text(stringResource(action)) }
            },
        )
    }
}

@Composable
private fun TargetSummary(session: DemoSession) {
    Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(session.computer + " · " + session.environment, style = MaterialTheme.typography.titleSmall)
        Text(session.path, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        Text(session.agent, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun CommandPreview(command: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.detail_command), style = MaterialTheme.typography.labelMedium)
        Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.background, shape = DetailShape) {
            Text(command, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace)
        }
    }
}

@Composable
private fun decisionColors(dangerous: Boolean) = if (dangerous) {
    ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
    )
} else ButtonDefaults.buttonColors()

@Composable
private fun DecisionButtons(dangerous: Boolean, choose: (Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stack = maxWidth < 244.dp * LocalDensity.current.fontScale
        val deny: @Composable (Modifier) -> Unit = { modifier ->
            OutlinedButton(onClick = { choose(false) }, modifier = modifier.heightIn(min = 48.dp),
                shape = DetailShape) { Text(stringResource(R.string.detail_deny)) }
        }
        val approve: @Composable (Modifier) -> Unit = { modifier ->
            Button(onClick = { choose(true) }, modifier = modifier.heightIn(min = 48.dp),
                colors = decisionColors(dangerous), shape = DetailShape) {
                Text(stringResource(R.string.detail_approve))
            }
        }
        if (stack) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                deny(Modifier.fillMaxWidth())
                approve(Modifier.fillMaxWidth())
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                deny(Modifier.weight(1f))
                approve(Modifier.weight(1f))
            }
        }
    }
}
