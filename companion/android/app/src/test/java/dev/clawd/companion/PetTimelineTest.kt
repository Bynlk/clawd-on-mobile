package dev.clawd.companion

import org.junit.Assert.*
import org.junit.Test

class PetTimelineTest {
    @Test fun honorsEveryDurationAndWrapsWithoutAccumulatingDrift() {
        val t = PetTimeline("""{"size":192,"columns":2,"durations":[83,84,120]}""")
        assertEquals(384, t.width)
        assertEquals(384, t.height)
        assertEquals(1, t.sample())
        assertEquals(0 to 83L, t.slot(0))
        assertEquals(0 to 83L, t.slot(82))
        assertEquals(1 to 167L, t.slot(83))
        assertEquals(2 to 287L, t.slot(167))
        assertEquals(0 to 370L, t.slot(287))
        assertEquals(1 to 287000167L, t.slot(287000100L))
    }

    @Test fun scaledCanvasFitsAvailableAxesAndSurvivesRotation() {
        val old = PetTimeline("""{"size":192,"columns":1,"durations":[80]}""")
        for (dp in listOf(32, 64, 96, 128)) {
            assertEquals(dp, old.canvasPixels(dp, 1920))
            for (scale in listOf(1.0, 1.625, 2.77, 4.0)) {
                val t = PetTimeline("""{"size":256,"columns":1,"canvasScale":$scale,"durations":[80]}""")
                val side = t.canvasPixels(dp, 1080)
                assertTrue(kotlin.math.abs(side / scale - dp) <= 0.5)
                assertEquals(minOf(side, 85), t.canvasPixels(dp, 85))
                assertEquals(side, t.canvasPixels(dp, 1080))
            }
        }
        val large = PetTimeline("""{"size":256,"columns":1,"canvasScale":4,"durations":[80]}""")
        assertEquals(1024, large.canvasPixels(512, 3000))
        assertEquals(320, large.canvasPixels(512, 320))
        assertEquals(1, large.canvasPixels(512, 0))
    }

    @Test fun malformedCanvasScaleCannotEnlargeAWindow() {
        for (value in listOf("0.99", "4.1", "null", "true", "1e999", "\"2\"")) {
            assertThrows(IllegalArgumentException::class.java) {
                PetTimeline("""{"size":192,"columns":1,"canvasScale":$value,"durations":[80]}""")
            }
        }
    }

    @Test fun boundsDecodeAndRejectsBrokenMetadata() {
        val frames = List(256) { 80 }.joinToString(",")
        val t = PetTimeline("""{"size":192,"columns":16,"durations":[$frames]}""")
        assertEquals(2, t.sample())
        for (durations in listOf("", "0", "45,-1")) {
            assertThrows(IllegalArgumentException::class.java) {
                PetTimeline("""{"size":192,"columns":6,"durations":[$durations]}""")
            }
        }
    }

    @Test fun cancelledDragAndRotationPreserveTheLastCommittedAnchor() {
        val axis = PetDragAxis(.75f)
        axis.layout(400)
        axis.begin(315f, axis.pixel)
        axis.move(45f)
        assertEquals(30, axis.pixel)
        axis.cancel()
        axis.layout(0)
        assertEquals(0, axis.pixel)
        // Stale MOVE and UP from the previous orientation cannot commit.
        axis.move(13f)
        axis.commit()
        axis.layout(200)
        assertEquals(150, axis.pixel)
        axis.begin(158f, axis.pixel)
        axis.move(58f)
        axis.cancel()
        assertEquals(150, axis.pixel)
        axis.layout(0)
        axis.begin(4f, 0)
        axis.move(28f)
        axis.commit()
        axis.layout(400)
        assertEquals(300, axis.pixel)
        axis.begin(310f, axis.pixel)
        axis.move(110f)
        axis.commit()
        axis.layout(200)
        assertEquals(50, axis.pixel)
        axis.layout(400)
        assertEquals(100, axis.pixel)
    }

    @Test fun heldWindowStaysActiveWhenTheNewFrameHasFewerTiles() {
        for (count in 1..MAX_PET_TILES) for (held in -1 until MAX_PET_TILES) {
            val slots = (0 until MAX_PET_TILES).map { petTileSlot(it, held, count) }
            // The active windows still draw each solid rectangle exactly once, without filling holes.
            assertEquals((0 until count).toList(), slots.filter { it < count }.sorted())
            if (held >= 0) assertTrue(slots[held] < count)
        }
    }

    @Test fun onlyBundledNamesCanSelectAnAnimation() {
        assertEquals("clawd", petTheme("Clawd"))
        assertEquals("calico", petTheme("Calico"))
        assertEquals("cloudling", petTheme("Cloudling"))
        assertNull(petTheme("custom.png"))
        assertNull(petTheme(null))
        for (name in listOf("idle", "thinking", "working", "juggling", "sweeping", "carrying",
            "notification", "error", "attention")) assertEquals(name, petState(name))
        assertEquals("idle", petState("../error"))
        assertEquals("idle", petState(""))
    }
}
