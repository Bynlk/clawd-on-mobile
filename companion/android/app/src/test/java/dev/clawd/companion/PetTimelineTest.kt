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
