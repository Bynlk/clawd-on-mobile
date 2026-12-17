package dev.clawd.companion

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlin.math.roundToInt

@Composable
private fun PetLibrary.title() = if (custom) stringResource(R.string.pet_custom, names.indexOf(selected) - 2) else selected

@Composable
internal fun PetPortrait(modifier: Modifier = Modifier) {
    val pets = LocalPetLibrary.current
    val name = pets.selected
    val asset = when (name) {
        "Clawd" -> R.drawable.pet_clawd
        "Calico" -> R.drawable.pet_calico
        "Cloudling" -> R.drawable.pet_cloudling
        else -> null
    }
    if (asset != null) {
        Image(painterResource(asset), pets.title(), modifier)
    } else key(name) {
        val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
            value = pets.read(name)?.asImageBitmap()
        }
        bitmap?.let { Image(it, pets.title(), modifier) } ?: Spacer(modifier)
    }
}

@Composable
private fun PetButton(icon: ImageVector, label: Int, enabled: Boolean = true, action: () -> Unit) {
    IconButton(action, enabled = enabled, modifier = Modifier.background(Color.White.copy(alpha = .22f), CircleShape)) {
        Icon(icon, stringResource(label), Modifier.size(22.dp))
    }
}

@Composable
internal fun PetStudio() {
    val pets = LocalPetLibrary.current
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    val dark = MaterialTheme.colorScheme.surface.luminance() < .45f
    val panel = when (pets.selected) {
        "Calico" -> if (dark) Color(0xFF392A25) else Color(0xFFFFE6C9)
        "Cloudling" -> if (dark) Color(0xFF192F46) else Color(0xFFCDF1FF)
        else -> if (dark) Color(0xFF292949) else Color(0xFFE6E6FF)
    }
    val accent = if (dark) Color(0xFFB7B2FF) else Color(0xFF5145ED)
    fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_LONG).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pets.importImage(uri, context.getString(R.string.pet_error))
    }
    Surface(shape = RoundedCornerShape(28.dp), color = panel, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Box(Modifier.fillMaxWidth().height(192.dp).pointerInput(pets) {
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = { if (kotlin.math.abs(distance) >= 36.dp.toPx()) pets.move(if (distance < 0) 1 else -1) },
                    onHorizontalDrag = { change, dx -> change.consume(); distance += dx }
                )
            }) {
                Box(Modifier.align(Alignment.Center).size(174.dp).background(accent.copy(alpha = .11f), CircleShape)) {
                    Text("✦", Modifier.align(Alignment.CenterStart).padding(start = 10.dp), color = accent)
                    Text("✦", Modifier.align(Alignment.CenterEnd).offset((-18).dp, 40.dp), color = Color.White)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(pets.title(), Modifier.weight(1f).padding(start = 4.dp), fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 2)
                    PetButton(Icons.Default.Add, R.string.pet_add, !pets.busy) {
                        if (pets.full) message(R.string.pet_limit)
                        else runCatching { picker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) }
                            .onFailure { message(R.string.pet_error) }
                    }
                    Spacer(Modifier.width(4.dp))
                    Box {
                        PetButton(Icons.Default.Settings, R.string.pet_settings) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.pet_show)) },
                                trailingIcon = { Switch(pets.showSize, null) },
                                onClick = { pets.toggleSize(); menu = false })
                            if (pets.custom) DropdownMenuItem(text = { Text(stringResource(R.string.pet_remove)) },
                                enabled = !pets.busy, onClick = { menu = false; confirm = true })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 48.dp).height(140.dp), verticalAlignment = Alignment.CenterVertically) {
                    PetButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, R.string.pet_prev) { pets.move(-1) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        PetPortrait(Modifier.size(pets.size.dp))
                    }
                    PetButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, R.string.pet_next) { pets.move(1) }
                }
            }
            if (pets.showSize) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text(stringResource(R.string.pet_size), Modifier.weight(1f), fontSize = 13.sp)
                    Text("${pets.size} dp", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Slider(pets.size.toFloat(), { pets.size = it.roundToInt(); pets.saveSize() },
                    valueRange = 32f..128f, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
            }
            Button(onClick = { preview = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text(stringResource(R.string.pet_preview), fontWeight = FontWeight.Bold)
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        text = { Text(stringResource(R.string.pet_confirm)) },
        confirmButton = { TextButton({ confirm = false; if (!pets.remove()) message(R.string.pet_failed) }) {
            Text(stringResource(R.string.pet_remove))
        } },
        dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.pet_cancel)) } })
    if (preview) Dialog({ preview = false }) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.pet_drag), color = Color.White)
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                var offset by remember { mutableStateOf(Offset.Zero) }
                val side = pets.size.dp
                PetPortrait(Modifier.offset {
                    val x = ((constraints.maxWidth - side.roundToPx()) / 2).coerceAtLeast(0)
                    val y = ((constraints.maxHeight - side.roundToPx()) / 2).coerceAtLeast(0)
                    IntOffset(offset.x.roundToInt().coerceIn(-x, x), offset.y.roundToInt().coerceIn(-y, y))
                }.size(side).pointerInput(constraints, side) {
                    val x = ((constraints.maxWidth - side.toPx()) / 2).coerceAtLeast(0f)
                    val y = ((constraints.maxHeight - side.toPx()) / 2).coerceAtLeast(0f)
                    detectDragGestures { change, delta ->
                        change.consume()
                        offset = Offset((offset.x + delta.x).coerceIn(-x, x), (offset.y + delta.y).coerceIn(-y, y))
                    }
                })
            }
            Button({ preview = false }) { Text(stringResource(R.string.pet_close)) }
        }
    }
}
