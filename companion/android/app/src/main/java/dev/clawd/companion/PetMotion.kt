package dev.clawd.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val motionStates = setOf("idle", "thinking", "working", "juggling", "sweeping",
    "carrying", "notification", "error", "attention")

internal fun petState(value: String) = value.takeIf { it in motionStates } ?: "idle"

internal fun petTheme(name: String?) = when (name) {
    "Clawd" -> "clawd"
    "Calico" -> "calico"
    "Cloudling" -> "cloudling"
    else -> null
}

internal class PetTimeline(json: String) {
    val size: Int
    val columns: Int
    val durations: List<Int>
    init {
        val data = JsonParser.parseString(json).asJsonObject
        size = data["size"].asInt
        columns = data["columns"].asInt
        durations = data.getAsJsonArray("durations").map { it.asInt }
        require(size in 1..512 && columns in 1..64)
        require(durations.size in 1..1024 && durations.all { it in 1..120000 })
    }

    val rows = (durations.size + columns - 1) / columns
    val width = columns * size
    val height = rows * size
    val period = durations.sum()

    // Return the frame and the end of its slot relative to the beginning of this loop.
    fun slot(elapsed: Long): Pair<Int, Long> {
        val offset = elapsed % period
        var end = 0L
        durations.forEachIndexed { index, duration ->
            end += duration
            if (offset < end) return index to (elapsed - offset + end)
        }
        error("Empty animation")
    }

    fun sample(): Int {
        var factor = 1
        while (width.toLong() * height / factor / factor > 4L * 1024 * 1024) {
            factor *= 2
            require(size % factor == 0)
        }
        return factor
    }
}

internal class PetMotion(
    private val sheet: Bitmap,
    val timeline: PetTimeline,
    private val target: Int,
    private val legacy: Boolean,
) {
    private val side = sheet.width / timeline.columns
    // Cache complete short loops. For large loops retain only the current and upcoming frames.
    private val cache = if (target.toLong() * target * timeline.durations.size <= 1536L * 1024)
        arrayOfNulls<PetFrame>(timeline.durations.size) else null

    fun frame(index: Int): PetFrame {
        cache?.get(index)?.let { return it }
        val x = (index % timeline.columns) * side
        val y = (index / timeline.columns) * side
        val cell = Bitmap.createBitmap(sheet, x, y, side, side)
        // Crop before filtering to prevent sampling adjacent cells along a transparent edge.
        val frame = renderPetFrame(cell, target, legacy)
        cache?.set(index, frame)
        return frame
    }
}

private fun openMotion(context: Context, path: String, dp: Int, legacy: Boolean): PetMotion {
    val timeline = context.assets.open("$path.json").bufferedReader().use { PetTimeline(it.readText()) }
    val options = BitmapFactory.Options().apply {
        inScaled = false
        inSampleSize = timeline.sample()
    }
    val sheet = context.assets.open("$path.png").use {
        requireNotNull(BitmapFactory.decodeStream(it, null, options))
    }
    require(sheet.width == timeline.width / options.inSampleSize &&
        sheet.height == timeline.height / options.inSampleSize)
    return PetMotion(sheet, timeline, petPixels(context, dp), legacy)
}

// Called from the service main scope. Never detach the last presented frame while loading.
internal suspend fun playPet(
    context: Context, name: String?, state: String, dp: Int, legacy: Boolean,
    present: (PetFrame) -> Unit,
) {
    val theme = petTheme(name)
    val motion = if (theme == null) null else withContext(Dispatchers.Default) {
        val path = "pet-motion/$theme"
        try {
            openMotion(context, "$path/${petState(state)}", dp, legacy)
        } catch (_: Exception) {
            if (state == "idle") null else runCatching { openMotion(context, "$path/idle", dp, legacy) }.getOrNull()
        }
    }
    if (motion == null) {
        val frame = withContext(Dispatchers.Default) { loadPetFrame(context, name, dp, legacy) }
        present(frame)
        return
    }

    val timeline = motion.timeline
    var frame = withContext(Dispatchers.Default) { motion.frame(0) }
    val start = SystemClock.uptimeMillis()
    var deadline = timeline.durations.first().toLong()
    while (true) {
        currentCoroutineContext().ensureActive()
        present(frame)
        if (timeline.durations.size == 1) return
        val elapsed = SystemClock.uptimeMillis() - start
        val (index, end) = timeline.slot(maxOf(deadline, elapsed))
        // Decode one frame ahead. Slow devices skip missed slots instead of accumulating lag.
        frame = withContext(Dispatchers.Default) { motion.frame(index) }
        delay((start + deadline - SystemClock.uptimeMillis()).coerceAtLeast(1L))
        deadline = end
    }
}
