package dev.clawd.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.roundToInt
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
    val canvasScale: Double
    init {
        val data = JsonParser.parseString(json).asJsonObject
        canvasScale = data.get("canvasScale")?.let {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isNumber)
            it.asDouble.also { scale -> require(scale in 1.0..4.0) }
        } ?: 1.0
        size = data["size"].asInt
        columns = data["columns"].asInt
        durations = data.getAsJsonArray("durations").map { it.asInt }
        require(size in 1..512 && columns in 1..64)
        require(durations.size in 1..1024 && durations.all { it in 1..120000 })
    }

    fun canvasPixels(basePixels: Int, available: Int): Int =
        (basePixels * canvasScale).roundToInt().coerceIn(1, available.coerceIn(1, 1024))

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
    basePixels: Int,
    private val legacy: Boolean,
    available: Int = 1024,
) {
    private val side = sheet.width / timeline.columns
    private val target = timeline.canvasPixels(basePixels, available)
    private val scratch = IntArray(side * side)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val src = Rect()
    private val dst = Rect()
    // Charge only retained raster bytes, never the unallocated transparent canvas.
    private var remaining = 6 * 1024 * 1024
    private val cache = arrayOfNulls<PetFrame>(timeline.durations.size)

    fun frame(index: Int): PetFrame {
        cache[index]?.let { return it }
        val x = (index % timeline.columns) * side
        val y = (index / timeline.columns) * side
        sheet.getPixels(scratch, 0, side, x, y, side, side)
        var left = side
        var top = side
        var right = 0
        var bottom = 0
        petRuns(scratch, side, side) { start, row, end ->
            left = minOf(left, start)
            top = minOf(top, row)
            right = maxOf(right, end)
            bottom = row + 1
        }
        require(right > left && bottom > top)
        // Keep a source pixel around the silhouette for bilinear filtering. The transform
        // always maps the full cell to the same canvas, never the changing content bounds.
        fun start(v: Int) = ((v - 1).coerceAtLeast(0) * target) / side
        fun end(v: Int) = ((v + 1).coerceAtMost(side) * target + side - 1) / side
        val ox = start(left)
        val oy = start(top)
        val bitmap = Bitmap.createBitmap(end(right) - ox, end(bottom) - oy, Bitmap.Config.ARGB_8888)
        src.set(x, y, x + side, y + side)
        dst.set(-ox, -oy, target - ox, target - oy)
        Canvas(bitmap).drawBitmap(sheet, src, dst, paint)
        val frame = motionFrame(bitmap, legacy, target, ox, oy, scratch, side)
        val bytes = frame.image.allocationByteCount
        if (bytes <= remaining) {
            cache[index] = frame
            remaining -= bytes
        }
        return frame
    }
}

private fun openMotion(context: Context, path: String, dp: Int, legacy: Boolean, available: Int): PetMotion {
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
    return PetMotion(sheet, timeline, petPixels(context, dp), legacy, available)
}

// Called from the service main scope. Never detach the last presented frame while loading.
internal suspend fun playPet(
    context: Context, name: String?, state: String, dp: Int, legacy: Boolean, available: Int,
    present: (PetFrame) -> Unit,
) {
    val theme = petTheme(name)
    val motion = if (theme == null) null else withContext(Dispatchers.Default) {
        val path = "pet-motion/$theme"
        try {
            openMotion(context, "$path/${petState(state)}", dp, legacy, available)
        } catch (_: Exception) {
            if (state == "idle") null else runCatching { openMotion(context, "$path/idle", dp, legacy, available) }.getOrNull()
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
