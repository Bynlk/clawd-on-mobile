package dev.clawd.companion

import com.google.gson.JsonParser
import android.graphics.BitmapFactory
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PetAtlasTest {
    @Test fun allBundledStatesShareOneCanvasAndKeepClearEdges() {
        val assets = RuntimeEnvironment.getApplication().assets
        for (theme in listOf("clawd", "calico", "cloudling")) {
            val scales = mutableSetOf<Double>()
            for (state in listOf("idle", "thinking", "working", "juggling", "sweeping",
                "carrying", "notification", "error", "attention")) {
                val path = "pet-motion/$theme/$state"
                val json = assets.open("$path.json").bufferedReader().use { it.readText() }
                val scale = JsonParser.parseString(json).asJsonObject["canvasScale"].asDouble
                assertTrue(path, scale in 1.0..4.0)
                scales.add(scale)
                val t = PetTimeline(json)
                val sheet = assets.open("$path.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
                assertEquals(path, t.width, sheet.width)
                assertEquals(path, t.height, sheet.height)
                val pixels = IntArray(t.size * t.size)
                val hashes = mutableSetOf<Int>()
                for (slot in t.durations.indices) {
                    sheet.getPixels(pixels, 0, t.size, slot % t.columns * t.size,
                        slot / t.columns * t.size, t.size, t.size)
                    hashes.add(pixels.contentHashCode())
                    var visible = false
                    for (i in pixels.indices) {
                        if (pixels[i] ushr 24 == 0) continue
                        visible = true
                        if (i % t.size !in 4 until t.size - 4 || i / t.size !in 4 until t.size - 4)
                            fail("$path frame $slot touches the safety margin")
                    }
                    assertTrue("$path frame $slot", visible)
                }
                sheet.recycle()
                assertTrue(path, hashes.size > 1)
            }
            assertEquals(theme, 1, scales.size)
        }
    }
}
