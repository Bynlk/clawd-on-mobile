package dev.clawd.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.*
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_BYTES = 12 * 1024 * 1024
private const val MAX_CUSTOM = 8
private val builtins = listOf("Clawd", "Calico", "Cloudling")
private val imageName = Regex("[0-9a-f-]{36}\\.png")

internal fun readCachedPet(context: Context, name: String?): Bitmap? {
    if (name == null || !imageName.matches(name)) return null
    val directory = File(context.noBackupFilesDir, "pets")
    val file = File(directory, name)
    if (!file.isFile || file.length() !in 1L..MAX_BYTES.toLong()) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outMimeType != "image/png" || bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024) return null
    val bitmap = BitmapFactory.decodeFile(file.path) ?: return null
    if (!bitmap.hasAlpha()) return bitmap
    val row = IntArray(bitmap.width)
    for (y in 0 until bitmap.height) {
        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        if (row.any { it ushr 24 != 0 }) return bitmap
    }
    bitmap.recycle()
    return null
}

internal class PetLibrary(
    private val context: Context,
    private val imports: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("pets", Context.MODE_PRIVATE)
    private val folder = File(context.noBackupFilesDir, "pets")
    private val saved = prefs.getString("selected", null)
    // Keep a missing selection visible until the user switches. The service still
    // treats this preference as a static image, not a live built-in character.
    private val missing = saved?.takeIf { imageName.matches(it) && !File(folder, it).isFile }
    var names by mutableStateOf(builtins + folder.listFiles().orEmpty()
        .filter { it.isFile && imageName.matches(it.name) }
        .sortedBy { it.lastModified() }.map { it.name } + listOfNotNull(missing))
        private set
    var selected by mutableStateOf(saved?.takeIf { it in names } ?: names.first())
        private set
    var size by mutableIntStateOf(prefs.getInt("size", 56).coerceIn(32, 128))
        private set
    var showSize by mutableStateOf(prefs.getBoolean("showSize", true))
        private set
    var busy by mutableStateOf(false)
        private set
    val full get() = names.count { it !in builtins && it != missing } >= MAX_CUSTOM
    val custom get() = selected !in builtins

    fun resize(dp: Int) {
        val next = dp.coerceIn(32, 128)
        if (next == size) return
        size = next
        prefs.edit().putInt("size", next).apply()
    }

    fun toggleSize() {
        showSize = !showSize
        prefs.edit().putBoolean("showSize", showSize).apply()
    }

    private fun select(name: String) {
        if (missing != null && selected == missing && name != missing) names = names - missing
        selected = name
        prefs.edit().putString("selected", name).apply()
    }

    fun move(delta: Int) = select(names[(names.indexOf(selected) + delta + names.size) % names.size])

    fun restoreClawd(expected: String) {
        if (selected == expected && custom && !busy) select(builtins.first())
    }

    fun remove(expected: String = selected): Boolean {
        if (selected != expected || !custom || busy) return false
        val file = File(folder, selected)
        if (file.exists() && (!file.isFile || !file.delete())) return false
        names = names - selected
        select(names.first())
        return true
    }

    suspend fun read(name: String): Bitmap? = withContext(Dispatchers.IO) {
        readCachedPet(context, name)
    }

    fun importImage(uri: Uri, errorText: String) {
        imports.launch {
            if (!add(uri)) android.widget.Toast.makeText(context, errorText, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    internal suspend fun add(uri: Uri): Boolean {
        if (busy || full || uri.scheme != "content") return false
        val targetSize = (size * context.resources.displayMetrics.density).roundToInt().coerceIn(1, 1024)
        busy = true
        try {
            val name = withContext(Dispatchers.IO) {
                try {
                    folder.mkdirs()
                    val temp = File.createTempFile("pet", ".tmp", folder)
                    try {
                        context.contentResolver.openInputStream(uri)!!.use { input ->
                            temp.outputStream().use { output ->
                                val buffer = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(count > 0 && total <= MAX_BYTES)
                                    output.write(buffer, 0, count)
                                }
                            }
                        }
                        normalize(temp, targetSize)
                        val dest = File(folder, "${UUID.randomUUID()}.png")
                        check(temp.renameTo(dest))
                        dest.name
                    } finally {
                        temp.delete()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            } ?: return false
            names = names + name
            select(name)
            return true
        } finally {
            busy = false
        }
    }

    private fun normalize(file: File, targetSize: Int) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outMimeType in listOf("image/jpeg", "image/png", "image/webp"))
        require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 768) inSampleSize *= 2
        }
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
        // Match the overlay raster. Even a nonempty source can lose every pixel when scaled.
        if (bitmap.hasAlpha()) {
            val scale = targetSize.toFloat() / maxOf(bitmap.width, bitmap.height)
            val frame = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt().coerceAtLeast(1),
                (bitmap.height * scale).roundToInt().coerceAtLeast(1), true)
            val row = IntArray(frame.width)
            require((0 until frame.height).any { y ->
                frame.getPixels(row, 0, frame.width, 0, y, frame.width, 1)
                row.any { pixel -> (pixel ushr 24) != 0 }
            })
        }
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}

internal val LocalPetLibrary = staticCompositionLocalOf<PetLibrary> {
    error("Provide a PetLibrary at the application boundary")
}
