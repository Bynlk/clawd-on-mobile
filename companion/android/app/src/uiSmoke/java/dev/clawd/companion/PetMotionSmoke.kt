package dev.clawd.companion

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PetMotionSmoke {
    private fun pixel(frame: PetFrame, x: Int, y: Int): Int {
        val localX = x - frame.offsetX
        val localY = y - frame.offsetY
        return if (localX in 0 until frame.image.width && localY in 0 until frame.image.height)
            frame.image.getPixel(localX, localY) else Color.TRANSPARENT
    }

    @Test fun transparentMarginsStayClickableAndPropsDoNotMoveFeet() {
        for (size in listOf(192, 256)) {
            val t = PetTimeline("""{"size":$size,"columns":2,"canvasScale":2.0,"durations":[80,80]}""")
            val sheet = Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(sheet)
            val paint = android.graphics.Paint().apply { color = Color.RED }
            for (origin in listOf(0, size)) {
                canvas.drawRect(origin + size * .375f, size * .375f, origin + size * .625f, size * .75f, paint)
            }
            paint.color = Color.BLUE
            canvas.drawRect(size * 1.75f, size * .125f, size * 1.875f, size * .25f, paint)
            for (dp in listOf(32, 64, 96, 128)) for (legacy in listOf(false, true)) {
                val motion = PetMotion(sheet, t, dp, legacy)
                val idle = motion.frame(0)
                val work = motion.frame(1)
                val side = 2 * dp
                assertTrue(idle.image.width < side && idle.image.height < side)
                assertEquals(Color.BLUE, pixel(work, side * 13 / 16, side * 3 / 16))
                for (frame in listOf(idle, work)) {
                    assertEquals(side, frame.width)
                    assertEquals(side, frame.height)
                    assertEquals(Color.RED, pixel(frame, dp, side * 3 / 4 - 2))
                    assertEquals(Color.TRANSPARENT, pixel(frame, dp, side * 3 / 4 + 1))
                    for (y in 0 until side) for (x in 0 until side) {
                        val solid = pixel(frame, x, y) ushr 24 != 0
                        val hit = frame.region?.contains(x, y) ?: frame.tiles.any {
                            x in it.left until it.right && y in it.top until it.bottom
                        }
                        assertEquals(solid, hit)
                    }
                }
            }
        }
    }

    @Test fun frameCrossesRowsAndInputFollowsVisiblePixelsOnBothPaths() {
        val t = PetTimeline("""{"size":4,"columns":2,"durations":[83,84,83]}""")
        val sheet = Bitmap.createBitmap(t.width, t.height, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.TRANSPARENT)
        sheet.setPixel(0, 0, Color.RED)
        sheet.setPixel(7, 0, Color.GREEN)
        sheet.setPixel(3, 7, Color.BLUE)
        for (legacy in listOf(false, true)) {
            val motion = PetMotion(sheet, t, 4, legacy)
            val colors = listOf(Color.RED, Color.GREEN, Color.BLUE)
            for ((index, target) in listOf(0, 3, 15).withIndex()) {
                val frame = motion.frame(index)
                assertSame(frame, motion.frame(index))
                for (y in 0..3) for (x in 0..3) {
                    val solid = y * 4 + x == target
                    val hit = frame.region?.contains(x, y) ?: frame.tiles.any {
                        x in it.left until it.right && y in it.top until it.bottom
                    }
                    assertEquals(solid, hit)
                    assertEquals(if (solid) colors[index] else Color.TRANSPARENT, pixel(frame, x, y))
                }
            }
        }
    }
}
