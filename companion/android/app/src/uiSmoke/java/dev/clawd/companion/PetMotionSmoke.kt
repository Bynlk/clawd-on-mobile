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
                    assertEquals(if (solid) colors[index] else Color.TRANSPARENT, frame.image.getPixel(x, y))
                }
            }
        }
    }
}
