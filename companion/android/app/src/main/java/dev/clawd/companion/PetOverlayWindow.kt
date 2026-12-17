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
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.Display
import android.view.WindowInsets
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sin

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
    val size = (sizeDp * context.resources.displayMetrics.density).roundToInt().coerceIn(1, 1024)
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
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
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
    private data class Tile(val view: View, val box: PetBox, val params: LayoutParams)
    private val windows = mutableListOf<Tile>()
    private lateinit var frame: PetFrame
    private var left = 0
    private var top = 0

    private fun attach(image: Bitmap, box: PetBox, nativeMask: Boolean) {
        val src = Rect(box.left, box.top, box.right, box.bottom)
        val dst = Rect(0, 0, box.width, box.height)
        val view = object : View(context) {
            private val paint = Paint()
            override fun onDraw(canvas: Canvas) {
                canvas.drawBitmap(image, src, dst, paint)
            }
        }
        val params = LayoutParams(
            box.width, box.height, type, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = this@PetOverlayWindow.left + box.left
            y = this@PetOverlayWindow.top + box.top
            if (nativeMask) {
                flags = flags or LayoutParams.FLAG_NOT_TOUCHABLE
                if (Build.VERSION.SDK_INT >= 31) {
                    val input = context.getSystemService(Context.INPUT_SERVICE) as InputManager
                    alpha = input.maximumObscuringOpacityForTouch
                }
            }
        }
        view.setOnTouchListener { _, event -> touch(event) }
        manager.addView(view, params)
        windows.add(Tile(view, box, params))
    }

    fun show(next: PetFrame) {
        close()
        frame = next
        val image = frame.image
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
        x = (fx * maxX).roundToInt().coerceIn(0, maxX)
        y = (fy * maxY).roundToInt().coerceIn(0, maxY)
        left = x
        top = y
        // Each legacy window draws exactly its own solid pixels. There is no
        // input layer to lag behind it, and no window at all over a hole.
        for (box in frame.tiles) attach(image, box, next.region != null)
        val first = windows.first()
        first.view.post {
            if (windows.firstOrNull() !== first) return@post
            val mask = next.region
            if (mask != null) {
                val installed = Build.VERSION.SDK_INT >= 33 && runCatching {
                    requireNotNull(first.view.rootSurfaceControl).setTouchableRegion(mask)
                }.isSuccess
                if (!installed) {
                    useTiles()
                    return@post
                }
                first.params.flags = first.params.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                try {
                    manager.updateViewLayout(first.view, first.params)
                } catch (_: RuntimeException) {
                    failure()
                    return@post
                }
            }
            service.onPetVisible()
            first.view.post(animation)
        }
    }

    private val animation = object : Runnable {
        override fun run() {
            val view = windows.firstOrNull()?.view ?: return
            val awake = power.isInteractive
            if (awake && !dragging) {
                val amplitude = minOf(frame.image.height * .04f, context.resources.displayMetrics.density * 4)
                val lift = (sin(SystemClock.uptimeMillis() * Math.PI / 1250) * amplitude).roundToInt()
                move(x, (y + lift).coerceIn(0, maxY))
            }
            val interval = if (!awake) 1000L else if (windows.size > 1) 125L else 66L
            if (windows.firstOrNull()?.view === view) view.postDelayed(this, interval)
        }
    }

    private fun move(newLeft: Int, newTop: Int) {
        if (newLeft == left && newTop == top) return
        left = newLeft
        top = newTop
        try {
            for (tile in windows) {
                tile.params.x = left + tile.box.left
                tile.params.y = top + tile.box.top
                manager.updateViewLayout(tile.view, tile.params)
            }
        } catch (_: RuntimeException) {
            failure()
        }
    }

    private val dragFrame = Runnable { move(x, y) }

    private fun touch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                downX = event.rawX - left
                downY = event.rawY - top
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                x = (event.rawX - downX).roundToInt().coerceIn(0, maxX)
                y = (event.rawY - downY).roundToInt().coerceIn(0, maxY)
                windows.firstOrNull()?.view?.let { root ->
                    root.removeCallbacks(dragFrame)
                    root.postOnAnimation(dragFrame)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> if (dragging) {
                dragging = false
                fx = x.toFloat() / maxX.coerceAtLeast(1)
                fy = y.toFloat() / maxY.coerceAtLeast(1)
                position.edit().putFloat("x", fx).putFloat("y", fy).apply()
            }
        }
        return true
    }

    fun close() {
        dragging = false
        windows.firstOrNull()?.view?.let {
            it.removeCallbacks(animation)
            it.removeCallbacks(dragFrame)
        }
        for (tile in windows.asReversed()) runCatching { manager.removeViewImmediate(tile.view) }
        windows.clear()
    }
}
