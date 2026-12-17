package dev.clawd.companion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.hardware.input.InputManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Gravity
import android.view.Display
import android.view.WindowInsets
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import java.io.File
import kotlin.math.roundToInt

internal data class PetFrame(val image: Bitmap, val region: Region?, val tiles: List<PetBox>)

private fun Bitmap.argb(): IntArray = IntArray(width * height).also {
    getPixels(it, 0, width, 0, 0, width, height)
}

internal fun loadPetFrame(context: Context, name: String?, sizeDp: Int, legacy: Boolean): PetFrame {
    val source = requireNotNull(when (name) {
        "Calico" -> BitmapFactory.decodeResource(context.resources, R.drawable.pet_calico)
        "Cloudling" -> BitmapFactory.decodeResource(context.resources, R.drawable.pet_cloudling)
        "Clawd" -> BitmapFactory.decodeResource(context.resources, R.drawable.pet_clawd)
        else -> if (name != null && Regex("[0-9a-f-]{36}\\.png").matches(name)) {
            BitmapFactory.decodeFile(File(context.noBackupFilesDir, "pets/$name").path)
        } else null
    })
    return renderPetFrame(source, petPixels(context, sizeDp), legacy)
}

internal fun petPixels(context: Context, dp: Int) =
    (dp * context.resources.displayMetrics.density).roundToInt().coerceIn(1, 1024)

internal fun renderPetFrame(source: Bitmap, size: Int, legacy: Boolean): PetFrame {
    val scale = size.toFloat() / maxOf(source.width, source.height)
    val w = (source.width * scale).roundToInt().coerceAtLeast(1)
    val h = (source.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = Bitmap.createScaledBitmap(source, w, h, true)
    val sampled = scaled.argb()
    val pixels = if (sampled.any { it ushr 24 != 0 }) sampled
        else projectPetPixels(source.argb(), source.width, source.height, w, h)
    require(pixels.any { it ushr 24 != 0 }) { "Empty pet" }
    fun raster(argb: IntArray) = if (argb === sampled) scaled
        else Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
    if (legacy) {
        val layout = petTiles(pixels, w, h)
        return PetFrame(raster(layout.pixels), null, layout.boxes)
    }
    // One native rasterization avoids repeatedly copying an increasingly
    // fragmented Region for imported images with a lot of fine detail.
    val path = Path()
    petRuns(pixels, w, h) { left, y, right ->
        path.addRect(left.toFloat(), y.toFloat(), right.toFloat(), y + 1f, Path.Direction.CW)
    }
    val mask = Region()
    check(mask.setPath(path, Region(0, 0, w, h)))
    return PetFrame(raster(pixels), mask, listOf(PetBox(0, 0, w, h)))
}

internal class PetOverlayWindow(
    private val service: PetOverlayService,
    private val useTiles: () -> Unit,
    private val failure: () -> Unit,
) {
    @Suppress("DEPRECATION")
    private val type = if (Build.VERSION.SDK_INT >= 26) LayoutParams.TYPE_APPLICATION_OVERLAY else LayoutParams.TYPE_PHONE
    private val context = if (Build.VERSION.SDK_INT >= 30) {
        val display = requireNotNull((service.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager)
            .getDisplay(Display.DEFAULT_DISPLAY))
        service.createDisplayContext(display).createWindowContext(type, null)
    } else service
    private val manager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val position = service.getSharedPreferences("pet_position", Context.MODE_PRIVATE)
    private var fx = position.getFloat("x", .82f)
    private var fy = position.getFloat("y", .54f)
    private var maxX = 0
    private var maxY = 0
    private var x = 0
    private var y = 0
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private val windows = mutableListOf<Tile>()
    private var pressed: Tile? = null
    private var left = 0
    private var top = 0
    private var native = false
    private var switching = false
    private var frameWidth = 0
    private var frameHeight = 0

    private inner class Tile : View(this@PetOverlayWindow.context) {
        private val paint = Paint()
        private val src = Rect()
        private val dst = Rect()
        private var image: Bitmap? = null
        val params = WindowManager.LayoutParams(
            1, 1, this@PetOverlayWindow.type, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or
                LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            alpha = 0f
        }

        init {
            setOnTouchListener { _, event -> touch(this, event) }
        }

        override fun onDraw(canvas: Canvas) {
            image?.let { canvas.drawBitmap(it, src, dst, paint) }
        }

        fun bind(bitmap: Bitmap, box: PetBox?, opacity: Float) {
            val wasActive = image != null
            if (!wasActive && box == null) return
            image = if (box == null) null else bitmap
            val changed = if (box == null) {
                params.flags = params.flags or LayoutParams.FLAG_NOT_TOUCHABLE
                params.alpha = 0f
                params.width = 1
                params.height = 1
                true
            } else {
                src.set(box.left, box.top, box.right, box.bottom)
                dst.set(0, 0, box.width, box.height)
                val changed = !wasActive || params.width != box.width || params.height != box.height ||
                    params.x != this@PetOverlayWindow.left + box.left || params.y != this@PetOverlayWindow.top + box.top
                params.width = box.width
                params.height = box.height
                params.x = this@PetOverlayWindow.left + box.left
                params.y = this@PetOverlayWindow.top + box.top
                params.alpha = opacity
                if (!native) params.flags = params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                changed
            }
            if (changed) manager.updateViewLayout(this, params)
            invalidate()
        }

        fun place() {
            if (image == null) return
            params.x = this@PetOverlayWindow.left + src.left
            params.y = this@PetOverlayWindow.top + src.top
            manager.updateViewLayout(this, params)
        }
    }

    private fun positionFor(image: Bitmap) {
        frameWidth = image.width
        frameHeight = image.height
        val bounds = if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            Rect(metrics.bounds).apply { inset(bars.left, bars.top, bars.right, bars.bottom) }
        } else {
            val metrics = context.resources.displayMetrics
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        maxX = (bounds.width() - image.width).coerceAtLeast(0)
        maxY = (bounds.height() - image.height).coerceAtLeast(0)
        x = (if (dragging) x else (fx * maxX).roundToInt()).coerceIn(0, maxX)
        y = (if (dragging) y else (fy * maxY).roundToInt()).coerceIn(0, maxY)
        left = x
        top = y
    }

    fun configurationChanged() {
        frameWidth = 0
    }

    private var currentMask: Region? = null
    private val opacity by lazy {
        if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.INPUT_SERVICE) as InputManager).maximumObscuringOpacityForTouch
        } else 1f
    }

    fun show(next: PetFrame) {
        if (switching && next.region != null) return
        if (windows.isNotEmpty() && native != (next.region != null)) close()
        native = next.region != null
        if (frameWidth != next.image.width || frameHeight != next.image.height) positionFor(next.image)
        val initial = windows.isEmpty()
        // Keep a bounded pool for pre-33 Android. Unused slots are invisible and non-touchable.
        if (initial) repeat(if (native) 1 else MAX_PET_TILES) {
            val tile = Tile()
            manager.addView(tile, tile.params)
            windows.add(tile)
        }
        currentMask = next.region
        val first = windows.first()
        if (!initial && native && first.isAttachedToWindow && !installMask(first)) return
        // A live gesture belongs to its original View. Keep that window active even if
        // a new silhouette has fewer runs. Swapping slots preserves the exact pixel union.
        val held = pressed?.let { windows.indexOf(it) } ?: -1
        for ((index, tile) in windows.withIndex()) {
            val slot = petTileSlot(index, held, next.tiles.size)
            tile.bind(next.image, next.tiles.getOrNull(slot), if (native) opacity else 1f)
        }
        if (initial) first.post {
            if (windows.firstOrNull() !== first) return@post
            if (native) {
                if (!installMask(first)) return@post
                first.params.flags = first.params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                try {
                    manager.updateViewLayout(first, first.params)
                } catch (_: RuntimeException) {
                    failure()
                    return@post
                }
            }
            service.onPetVisible()
        }
    }

    private fun installMask(first: Tile): Boolean {
        val installed = Build.VERSION.SDK_INT >= 33 && runCatching {
            requireNotNull(first.rootSurfaceControl).setTouchableRegion(requireNotNull(currentMask))
        }.isSuccess
        if (!installed && !switching) {
            switching = true
            useTiles()
        }
        return installed
    }

    private fun move(newLeft: Int, newTop: Int) {
        if (newLeft == left && newTop == top) return
        left = newLeft
        top = newTop
        try {
            for (tile in windows) tile.place()
        } catch (_: RuntimeException) {
            failure()
        }
    }

    private val dragFrame = Runnable { move(x, y) }

    private fun touch(tile: Tile, event: MotionEvent): Boolean {
        if (pressed != null && pressed !== tile) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = tile
                dragging = true
                downX = event.rawX - left
                downY = event.rawY - top
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                x = (event.rawX - downX).roundToInt().coerceIn(0, maxX)
                y = (event.rawY - downY).roundToInt().coerceIn(0, maxY)
                windows.firstOrNull()?.let { root ->
                    root.removeCallbacks(dragFrame)
                    root.postOnAnimation(dragFrame)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> if (dragging) {
                pressed = null
                dragging = false
                fx = x.toFloat() / maxX.coerceAtLeast(1)
                fy = y.toFloat() / maxY.coerceAtLeast(1)
                position.edit().putFloat("x", fx).putFloat("y", fy).apply()
                windows.firstOrNull()?.removeCallbacks(dragFrame)
                move(x, y)
            }
        }
        return true
    }

    fun close() {
        dragging = false
        pressed = null
        currentMask = null
        switching = false
        windows.firstOrNull()?.removeCallbacks(dragFrame)
        for (tile in windows.asReversed()) runCatching { manager.removeViewImmediate(tile) }
        windows.clear()
    }
}
