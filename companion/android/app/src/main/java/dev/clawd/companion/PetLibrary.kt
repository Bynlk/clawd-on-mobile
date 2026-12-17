package dev.clawd.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_BYTES = 12 * 1024 * 1024
private const val MAX_CUSTOM = 8
private val builtins = listOf("Clawd", "Calico", "Cloudling")
private val imageName = Regex("[0-9a-f-]{36}\\.png")

internal class PetLibrary(
    private val context: Context,
    private val imports: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("pets", Context.MODE_PRIVATE)
    private val folder = File(context.noBackupFilesDir, "pets")
    var names by mutableStateOf(builtins + folder.listFiles().orEmpty()
        .filter { it.isFile && imageName.matches(it.name) }
        .sortedBy { it.lastModified() }.map { it.name })
        private set
    var selected by mutableStateOf(prefs.getString("selected", null)?.takeIf { it in names } ?: names.first())
        private set
    var size by mutableIntStateOf(prefs.getInt("size", 56).coerceIn(32, 128))
    var showSize by mutableStateOf(prefs.getBoolean("showSize", true))
        private set
    var busy by mutableStateOf(false)
        private set
    val full get() = names.size >= builtins.size + MAX_CUSTOM
    val custom get() = selected !in builtins

    fun saveSize() = prefs.edit().putInt("size", size).apply()

    fun toggleSize() {
        showSize = !showSize
        prefs.edit().putBoolean("showSize", showSize).apply()
    }

    private fun select(name: String) {
        selected = name
        prefs.edit().putString("selected", name).apply()
    }

    fun move(delta: Int) = select(names[(names.indexOf(selected) + delta + names.size) % names.size])

    fun remove(): Boolean {
        if (!custom || busy) return false
        val file = File(folder, selected)
        if (file.exists() && !file.delete()) return false
        names = names - selected
        select(names.first())
        return true
    }

    suspend fun read(name: String): Bitmap? = withContext(Dispatchers.IO) {
        if (imageName.matches(name)) BitmapFactory.decodeFile(File(folder, name).path) else null
    }

    fun importImage(uri: Uri, errorText: String) {
        imports.launch {
            if (!add(uri)) android.widget.Toast.makeText(context, errorText, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    internal suspend fun add(uri: Uri): Boolean {
        if (busy || full || uri.scheme != "content") return false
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
                        normalize(temp)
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

    private fun normalize(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outMimeType in listOf("image/jpeg", "image/png", "image/webp"))
        require(bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192)
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 768) inSampleSize *= 2
        }
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}

internal val LocalPetLibrary = staticCompositionLocalOf<PetLibrary> {
    error("Provide a PetLibrary at the application boundary")
}
