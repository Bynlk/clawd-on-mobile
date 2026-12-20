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
import kotlin.math.roundToInt

internal data class PetFrame(
    val image: Bitmap, val region: Region?, val tiles: List<PetBox>,
    val width: Int = image.width, val height: Int = image.height,
    val offsetX: Int = 0, val offsetY: Int = 0,
)

// Raster and mask are local to the small bitmap. Translate both exactly once into
// the fixed canvas. Legacy tile windows also use canvas coordinates for placement.
internal fun motionFrame(
    bitmap: Bitmap, legacy: Boolean, side: Int, ox: Int, oy: Int, source: IntArray, cellSize: Int,
): PetFrame {
    val sampled = bitmap.argb()
    if (sampled.none { it ushr 24 != 0 }) {
        // Extremely small windows may miss thin strokes. Project from the original cell
        // in canvas coordinates, never from a cropped or already empty bitmap.
        val projected = projectPetPixels(source, cellSize, cellSize, side, side)
        val full = Bitmap.createBitmap(projected, side, side, Bitmap.Config.ARGB_8888)
        return maskedFrame(full, projected, projected, legacy)
    }
    if (legacy) {
        val layout = petCanvasTiles(sampled, PetBox(ox, oy, ox + bitmap.width, oy + bitmap.height), side)
        val bounds = layout.bounds
        val raster = if (layout.pixels === sampled) bitmap else Bitmap.createBitmap(
            layout.pixels, bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
        return PetFrame(raster, null, layout.boxes, side, side, bounds.left, bounds.top)
    }
    val local = maskedFrame(bitmap, sampled, sampled, false)
    local.region?.translate(ox, oy)
    return PetFrame(local.image, local.region, listOf(PetBox(0, 0, side, side)), side, side, ox, oy)
}

private fun Bitmap.argb(): IntArray = IntArray(width * height).also {
    getPixels(it, 0, width, 0, 0, width, height)
}

internal fun loadPetFrame(context: Context, name: String?, sizeDp: Int, legacy: Boolean): PetFrame {
    val size = petPixels(context, sizeDp)
    val resource = when (name) {
        "Calico" -> R.drawable.pet_calico
        "Cloudling" -> R.drawable.pet_cloudling
        else -> R.drawable.pet_clawd
    }
    val cached = readCachedPet(context, name)
    if (cached != null) {
        try {
            return renderPetFrame(cached, size, legacy)
        } catch (_: IllegalArgumentException) {
            // A damaged or transparent cache cannot supply a touch mask.
        }
    }
    val fallback = requireNotNull(BitmapFactory.decodeResource(context.resources, resource))
    return renderPetFrame(fallback, size, legacy)
}

internal fun petPixels(context: Context, dp: Int) =
    (dp * context.resources.displayMetrics.density).roundToInt().coerceIn(1, 1024)

internal fun renderPetFrame(source: Bitmap, size: Int, legacy: Boolean): PetFrame {
    val scale = size.toFloat() / maxOf(source.width, source.height)
    val w = (source.width * scale).roundToInt().coerceAtLeast(1)
    val h = (source.height * scale).roundToInt().coerceAtLeast(1)
    val scaled = if (w == source.width && h == source.height) source else Bitmap.createScaledBitmap(source, w, h, true)
    val sampled = scaled.argb()
    val pixels = if (sampled.any { it ushr 24 != 0 }) sampled
        else projectPetPixels(source.argb(), source.width, source.height, w, h)
    require(pixels.any { it ushr 24 != 0 }) { "Empty pet" }
    return maskedFrame(scaled, sampled, pixels, legacy)
}

private fun maskedFrame(scaled: Bitmap, sampled: IntArray, pixels: IntArray, legacy: Boolean): PetFrame {
    val w = scaled.width
    val h = scaled.height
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
    private val horizontal = PetDragAxis(position.getFloat("x", .82f))
    private val vertical = PetDragAxis(position.getFloat("y", .54f))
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
        private var boxLeft = 0
        private var boxTop = 0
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

        fun bind(frame: PetFrame, box: PetBox?, opacity: Float) {
            val bitmap = frame.image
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
                boxLeft = box.left
                boxTop = box.top
                if (native) {
                    src.set(0, 0, bitmap.width, bitmap.height)
                    dst.set(src)
                    dst.offset(frame.offsetX, frame.offsetY)
                } else {
                    src.set(box.left, box.top, box.right, box.bottom)
                    src.offset(-frame.offsetX, -frame.offsetY)
                    dst.set(0, 0, box.width, box.height)
                }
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
            params.x = this@PetOverlayWindow.left + boxLeft
            params.y = this@PetOverlayWindow.top + boxTop
            manager.updateViewLayout(this, params)
        }
    }

    private fun availableBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= 30) {
            val metrics = manager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            Rect(metrics.bounds).apply { inset(bars.left, bars.top, bars.right, bars.bottom) }
        } else {
            val metrics = context.resources.displayMetrics
            Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
    }

    fun canvasLimit(): Int = availableBounds().let { minOf(it.width(), it.height()).coerceAtLeast(1) }

    private fun positionFor(frame: PetFrame) {
        frameWidth = frame.width
        frameHeight = frame.height
        val bounds = availableBounds()
        horizontal.layout(bounds.width() - frame.width)
        vertical.layout(bounds.height() - frame.height)
        left = horizontal.pixel
        top = vertical.pixel
    }

    fun configurationChanged() {
        // Pointer coordinates from the old display must never become a new saved anchor.
        cancelDrag()
        frameWidth = 0
    }

    private fun cancelDrag() {
        pressed = null
        windows.firstOrNull()?.removeCallbacks(dragFrame)
        horizontal.cancel()
        vertical.cancel()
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
        if (frameWidth != next.width || frameHeight != next.height) positionFor(next)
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
            tile.bind(next, next.tiles.getOrNull(slot), if (native) opacity else 1f)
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

    private val dragFrame = Runnable { move(horizontal.pixel, vertical.pixel) }

    private fun touch(tile: Tile, event: MotionEvent): Boolean {
        if (frameWidth == 0) return true
        if (pressed != null && pressed !== tile) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = tile
                horizontal.begin(event.rawX, left)
                vertical.begin(event.rawY, top)
            }
            MotionEvent.ACTION_MOVE -> if (pressed === tile) {
                horizontal.move(event.rawX)
                vertical.move(event.rawY)
                windows.firstOrNull()?.let { root ->
                    root.removeCallbacks(dragFrame)
                    root.postOnAnimation(dragFrame)
                }
            }
            MotionEvent.ACTION_UP -> if (pressed === tile) {
                horizontal.commit()
                vertical.commit()
                position.edit().putFloat("x", horizontal.anchor).putFloat("y", vertical.anchor).apply()
                cancelDrag()
                move(horizontal.pixel, vertical.pixel)
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> if (pressed === tile) {
                cancelDrag()
                move(horizontal.pixel, vertical.pixel)
            }
        }
        return true
    }

    fun close() {
        cancelDrag()
        currentMask = null
        switching = false
        frameWidth = 0
        for (tile in windows.asReversed()) runCatching { manager.removeViewImmediate(tile) }
        windows.clear()
    }
}

// One coordinate of a gesture. Only a completed drag with available travel changes the anchor.
internal class PetDragAxis(initial: Float) {
    var anchor = initial.coerceIn(0f, 1f)
        private set
    var pixel = 0
        private set
    private var limit = 0
    private var offset: Float? = null

    fun layout(travel: Int) {
        limit = travel.coerceAtLeast(0)
        pixel = if (offset == null) (anchor * limit).roundToInt() else pixel.coerceIn(0, limit)
    }

    fun begin(raw: Float, origin: Int) {
        offset = raw - origin
    }

    fun move(raw: Float) {
        val start = offset ?: return
        pixel = (raw - start).roundToInt().coerceIn(0, limit)
    }

    fun commit() {
        if (offset != null && limit > 0) anchor = pixel.toFloat() / limit
        offset = null
    }

    fun cancel() {
        offset = null
        pixel = (anchor * limit).roundToInt()
    }
}
