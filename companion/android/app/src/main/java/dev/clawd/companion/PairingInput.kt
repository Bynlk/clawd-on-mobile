@file:Suppress("DEPRECATION")

package dev.clawd.companion

import android.Manifest
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlinx.coroutines.*

internal fun readQr(source: LuminanceSource): String? {
    val image = BinaryBitmap(HybridBinarizer(source))
    // A clean exported QR can have false finder candidates. In that case use its quiet border.
    for (hint in listOf(DecodeHintType.TRY_HARDER, DecodeHintType.PURE_BARCODE)) {
        try {
            return QRCodeReader().decode(image, mapOf(hint to true, DecodeHintType.CHARACTER_SET to "UTF-8")).text
        } catch (_: ReaderException) {
            // Keep the normal perspective detector first for camera frames.
        } catch (_: IllegalArgumentException) {
            return null
        }
    }
    return null
}

private suspend fun readImage(resolver: ContentResolver, uri: Uri): String? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    // Inspect and decode the same bounded bytes, even if the provider changes the URI contents.
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val output = java.io.ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = stream.read(chunk)
            if (count <= 0) break
            if (output.size() + count > 8 * 1024 * 1024) return null
            output.write(chunk, 0, count)
        }
        output.toByteArray()
    } ?: return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val dimension = maxOf(options.outWidth, options.outHeight)
    if (dimension !in 1..32768) return null
    options.inSampleSize = 1
    while (dimension > 2048 * options.inSampleSize) options.inSampleSize *= 2
    options.inJustDecodeBounds = false
    currentCoroutineContext().ensureActive()
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    return try {
        val w = bitmap.width
        val h = bitmap.height
        if (maxOf(w, h) > 2048) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        readQr(RGBLuminanceSource(w, h, pixels))
    } finally {
        bitmap.recycle()
    }
}

private enum class ExternalRequest { Permission, Image }

@Composable
internal fun PairingInput(
    enabled: Boolean,
    accept: (String) -> Unit,
    active: () -> Boolean = { true },
    retry: @Composable (ready: Boolean, scan: () -> Boolean, pickImage: () -> Boolean) -> Unit = { _, _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canAccept by rememberUpdatedState(enabled)
    val deliver by rememberUpdatedState(accept)
    val pageActive by rememberUpdatedState(active)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var mounted by remember { mutableStateOf(false) }
    var request by rememberSaveable { mutableStateOf<ExternalRequest?>(null) }
    DisposableEffect(lifecycle) {
        mounted = true
        onDispose { mounted = false }
    }
    var scanning by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf<Any?>(null) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) manual = null
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var issue by remember { mutableIntStateOf(0) }
    fun ready() = mounted && pageActive() && canAccept && request == null && !reading && !scanning && manual == null
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (request == ExternalRequest.Permission) {
            request = null
            if (ready()) {
                if (it) scanning = true else issue = R.string.link_camera
            }
        }
    }
    val image = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (request == ExternalRequest.Image) {
            request = null
            if (uri != null && ready()) {
                reading = true
                scope.launch {
                    try {
                        val raw = withContext(Dispatchers.IO) {
                            runCatching { readImage(context.contentResolver, uri) }.getOrNull()
                        }
                        if (mounted && pageActive() && canAccept) {
                            if (raw != null) deliver(raw) else issue = R.string.link_invalid
                        }
                    } finally {
                        reading = false
                    }
                }
            }
        }
    }
    fun scan(): Boolean {
        if (!ready() || lifecycle.currentState != Lifecycle.State.RESUMED) return false
        issue = 0
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            scanning = true
        } else {
            request = ExternalRequest.Permission
            runCatching { permission.launch(Manifest.permission.CAMERA) }.onFailure {
                request = null
                issue = R.string.link_camera
            }
        }
        return true
    }

    fun pickImage(): Boolean {
        if (!ready() || lifecycle.currentState != Lifecycle.State.RESUMED) return false
        issue = 0
        request = ExternalRequest.Image
        runCatching { image.launch("image/*") }.onFailure {
            request = null
            issue = R.string.link_invalid
        }
        return true
    }

    Button(enabled = ready(), modifier = Modifier.fillMaxWidth().testTag("pairing-input-scan"),
        onClick = { scan() }) { Text(stringResource(R.string.link_scan)) }
    OutlinedButton(enabled = ready(), modifier = Modifier.fillMaxWidth().testTag("pairing-input-image"),
        onClick = { pickImage() }) { Text(stringResource(R.string.link_image)) }
    OutlinedButton(enabled = ready(), modifier = Modifier.fillMaxWidth().testTag("pairing-input-manual"),
        onClick = { if (ready() && lifecycle.currentState == Lifecycle.State.RESUMED) manual = Any() }) {
        Text(stringResource(R.string.manual_invitation))
    }
    val manualRequest = manual
    if (manualRequest != null) {
        var inviteText by remember(manualRequest) { mutableStateOf("") }
        fun closeManual() {
            inviteText = ""
            if (manual === manualRequest) manual = null
        }
        SuppressForegroundNotices()
        AlertDialog(
            onDismissRequest = ::closeManual,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.manual_invitation)) },
            text = {
                OutlinedTextField(inviteText, { if (it.length <= 2048) inviteText = it },
                    label = { Text(stringResource(R.string.manual_invitation_text)) },
                    modifier = Modifier.fillMaxWidth().testTag("pairing-manual-text"),
                    maxLines = 4, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            },
            confirmButton = {
                TextButton(enabled = inviteText.isNotBlank(), onClick = {
                    if (manual === manualRequest && mounted && pageActive() && canAccept &&
                        lifecycle.currentState == Lifecycle.State.RESUMED && inviteText.isNotBlank()) {
                        val value = inviteText.trim()
                        closeManual()
                        deliver(value)
                    }
                }) { Text(stringResource(R.string.manual_invitation_continue)) }
            },
            dismissButton = { TextButton(onClick = ::closeManual) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
    retry(ready(), ::scan, ::pickImage)
    if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (issue != 0) Text(stringResource(issue), color = MaterialTheme.colorScheme.error)
    if (scanning) {
        SuppressForegroundNotices()
        val lifecycle = (LocalActivityResultRegistryOwner.current as LifecycleOwner).lifecycle
        AlertDialog(onDismissRequest = { scanning = false },
            modifier = Modifier.testTag("pairing-input-camera"),
            title = { Text(stringResource(R.string.link_aim)) },
            text = {
                val preview = remember(lifecycle) {
                    CameraReader { result ->
                        if (scanning && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            scanning = false
                            if (mounted && pageActive() && canAccept) {
                                if (result == null) issue = R.string.link_camera else deliver(result)
                            }
                        }
                    }
                }
                DisposableEffect(preview) {
                    lifecycle.addObserver(preview)
                    onDispose {
                        lifecycle.removeObserver(preview)
                        preview.close()
                    }
                }
                AndroidView(factory = { TextureView(it).apply { surfaceTextureListener = preview } },
                    modifier = Modifier.fillMaxWidth().aspectRatio(0.75f))
            }, confirmButton = {
                TextButton(onClick = { scanning = false }) { Text(stringResource(android.R.string.cancel)) }
            })
    }
}

/** One frame at a time. No image is persisted or sent to the desktop. */
private class CameraReader(val finish: (String?) -> Unit) : TextureView.SurfaceTextureListener, LifecycleEventObserver {
    private var camera: Camera? = null
    private var texture: SurfaceTexture? = null
    private var resumed = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        resumed = source.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (resumed) openIfReady() else releaseCamera()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        texture = surface
        openIfReady()
    }

    private fun openIfReady() {
        val surface = texture ?: return
        if (!resumed || camera != null || !scope.isActive) return
        try {
            val id = (0 until Camera.getNumberOfCameras()).first {
                Camera.CameraInfo().apply { Camera.getCameraInfo(it, this) }.facing == Camera.CameraInfo.CAMERA_FACING_BACK
            }
            val current = Camera.open(id)
            camera = current
            current.parameters = current.parameters.apply {
                previewFormat = ImageFormat.NV21
                val size = supportedPreviewSizes.minBy { kotlin.math.abs(it.width * it.height - 1280 * 720) }
                setPreviewSize(size.width, size.height)
                if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in supportedFocusModes.orEmpty()) {
                    focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                }
            }
            val info = Camera.CameraInfo().apply { Camera.getCameraInfo(id, this) }
            current.setDisplayOrientation(info.orientation)
            current.setPreviewTexture(surface)
            current.setErrorCallback { _, owner -> if (owner === camera) finish(null) }
            current.startPreview()
            nextFrame(current)
        } catch (_: Exception) {
            close()
            finish(null)
        }
    }

    private fun nextFrame(current: Camera) {
        try {
            val size = current.parameters.previewSize
            current.setOneShotPreviewCallback { data, owner ->
                if (current === camera && owner === current) scope.launch {
                    val raw = withContext(Dispatchers.Default) {
                        if (data == null || data.size < size.width * size.height) null else readQr(PlanarYUVLuminanceSource(
                            data, size.width, size.height, 0, 0, size.width, size.height, false))
                    }
                    if (current !== camera) return@launch
                    if (raw != null) finish(raw) else {
                        delay(100)
                        if (camera === owner) nextFrame(current)
                    }
                }
            }
        } catch (_: Exception) {
            finish(null)
        }
    }

    fun close() {
        scope.cancel()
        texture = null
        releaseCamera()
    }

    private fun releaseCamera() {
        scope.coroutineContext.cancelChildren()
        val previous = camera
        camera = null
        runCatching { previous?.release() }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (surface === texture) {
            texture = null
            releaseCamera()
        }
        return true
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
}
