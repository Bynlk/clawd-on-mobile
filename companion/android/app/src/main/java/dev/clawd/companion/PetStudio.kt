package dev.clawd.companion

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
private fun PetLibrary.title() = if (custom) stringResource(R.string.pet_custom, names.indexOf(selected) - 2) else selected

@Composable
private fun PetThumbnail(modifier: Modifier, unavailable: () -> Unit) {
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
            if (value == null) unavailable()
        }
        val preview = bitmap
        if (preview == null) Image(painterResource(R.drawable.pet_clawd), stringResource(R.string.pet_fallback_preview), modifier)
        else Image(preview, pets.title(), modifier)
    }
}

@Composable
private fun PetButton(icon: ImageVector, label: Int, enabled: Boolean = true, action: () -> Unit) {
    IconButton(action, enabled = enabled, modifier = Modifier.background(Color.White.copy(alpha = .22f), CircleShape)) {
        Icon(icon, stringResource(label), Modifier.size(22.dp))
    }
}

@Composable
internal fun PetStudio(sourcePicker: @Composable () -> Unit = {}) {
    val pets = LocalPetLibrary.current
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    val selection = pets.selected
    var confirm by remember(selection) { mutableStateOf(false) }
    var unavailable by remember(selection) { mutableStateOf(false) }
    val running by SystemPet.running.collectAsState()
    val dark = MaterialTheme.colorScheme.surface.luminance() < .45f
    val panel = when (pets.selected) {
        "Calico" -> if (dark) Color(0xFF392A25) else Color(0xFFFFE6C9)
        "Cloudling" -> if (dark) Color(0xFF192F46) else Color(0xFFCDF1FF)
        else -> if (dark) Color(0xFF292949) else Color(0xFFE6E6FF)
    }
    val accent = if (dark) Color(0xFFB7B2FF) else Color(0xFF5145ED)
    fun message(id: Int) = Toast.makeText(context, id, Toast.LENGTH_LONG).show()
    fun allowed() = runCatching { AndroidSettings.canDrawOverlays(context) }.getOrDefault(false)
    var granted by remember(context, running) { mutableStateOf(allowed()) }
    fun startPet() {
        granted = allowed()
        if (!granted) {
            message(R.string.pet_permission_denied)
            return
        }
        runCatching { SystemPet.start(context) }.onFailure { message(R.string.pet_start_failed) }
    }
    // Only this user-initiated settings trip may start a pet on return. Android's result
    // code does not indicate the actual permission, so always read the grant again.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (!SystemPet.running.value) startPet()
    }
    fun toggle() {
        when {
            SystemPet.running.value -> runCatching { SystemPet.stop(context) }
                .onFailure { message(R.string.pet_stop_failed) }
            allowed() -> startPet()
            else -> {
                granted = false
                val settings = Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.fromParts("package", context.packageName, null))
                runCatching { permission.launch(settings) }
                    .recoverCatching { permission.launch(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    .onFailure { message(R.string.pet_permission_failed) }
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pets.importImage(uri, context.getString(R.string.pet_error))
    }
    Surface(shape = RoundedCornerShape(28.dp), color = panel, contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Column(Modifier.fillMaxWidth().pointerInput(pets) {
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = { if (kotlin.math.abs(distance) >= 36.dp.toPx()) pets.move(if (distance < 0) 1 else -1) },
                    onHorizontalDrag = { change, dx -> change.consume(); distance += dx }
                )
            }) {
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
                        if (menu) SuppressForegroundNotices()
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.pet_show)) },
                                trailingIcon = { Switch(pets.showSize, null) },
                                onClick = { pets.toggleSize(); menu = false })
                            if (pets.custom) DropdownMenuItem(text = { Text(stringResource(R.string.pet_remove)) },
                                enabled = !pets.busy, onClick = { menu = false; confirm = true })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(80.dp), verticalAlignment = Alignment.CenterVertically) {
                    PetButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, R.string.pet_prev) { pets.move(-1) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        PetThumbnail(Modifier.size(60.dp)) { unavailable = true }
                    }
                    PetButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, R.string.pet_next) { pets.move(1) }
                }
            }
            if (unavailable && pets.custom) {
                Text(stringResource(R.string.pet_image_unavailable), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { pets.restoreClawd(selection) }, enabled = !pets.busy) {
                    Text(stringResource(R.string.pet_restore_clawd))
                }
            }
            if (pets.showSize) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                    Text(stringResource(R.string.pet_size), Modifier.weight(1f), fontSize = 13.sp)
                    Text("${pets.size} dp", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
                Slider(pets.size.toFloat(), { pets.resize(it.roundToInt()) },
                    valueRange = 32f..128f, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
            }
            sourcePicker()
            if (!running && !granted) Text(stringResource(R.string.pet_permission_hint),
                Modifier.padding(horizontal = 4.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            Button(onClick = { toggle() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text(stringResource(if (running) R.string.pet_stop else R.string.pet_start), fontWeight = FontWeight.Bold)
            }
        }
    }
    if (confirm) {
        SuppressForegroundNotices()
        AlertDialog(onDismissRequest = { confirm = false },
            text = { Text(stringResource(R.string.pet_confirm)) },
            confirmButton = { TextButton({ confirm = false; if (!pets.remove(selection)) message(R.string.pet_failed) }) {
                Text(stringResource(R.string.pet_remove))
            } },
            dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.pet_cancel)) } })
    }
}
