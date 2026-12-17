package dev.clawd.companion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetTouchMaskTest {
    private fun verify(layout: PetTiles, width: Int, height: Int) {
        assertTrue(layout.boxes.size <= MAX_PET_TILES)
        val hits = IntArray(width * height)
        for (box in layout.boxes) {
            assertTrue(box.left >= 0 && box.right <= width && box.width > 0)
            assertTrue(box.top >= 0 && box.bottom <= height && box.height > 0)
            for (y in box.top until box.bottom) for (x in box.left until box.right) hits[y * width + x]++
        }
        assertArrayEquals(IntArray(hits.size) { if (layout.pixels[it] ushr 24 == 0) 0 else 1 }, hits)
    }

    @Test fun transparentRgbNeverCapturesButOneAlphaDoes() {
        val pixels = intArrayOf(0xffffff, 0x01000000, -1, 0, -1)
        val runs = mutableListOf<Triple<Int, Int, Int>>()
        petRuns(pixels, 5, 1) { l, y, r -> runs += Triple(l, y, r) }
        assertEquals(listOf(Triple(1, 0, 3), Triple(4, 0, 5)), runs)
        verify(petTiles(pixels, 5, 1), 5, 1)
    }

    @Test fun exactCoverageForEveryThreeByThreeShape() {
        for (shape in 0 until 512) {
            val pixels = IntArray(9) { if ((shape and (1 shl it)) != 0) -1 else 0 }
            var covered = 0
            petRuns(pixels, 3, 3) { left, y, right ->
                for (x in left until right) covered = covered or (1 shl (3 * y + x))
            }
            assertEquals(shape, covered)
            val layout = petTiles(pixels, 3, 3)
            assertArrayEquals(pixels, layout.pixels)
            verify(layout, 3, 3)
        }
    }

    @Test fun earsBodyFeetTailHoleAndDetachedIslandStayExact() {
        val rows = listOf(
            ".#...#....",
            ".#####....",
            ".#...#..##",
            ".#...#..##",
            ".######...",
            "..#.#..#..",
        )
        val pixels = rows.joinToString("").map { if (it == '#') -1 else 0 }.toIntArray()
        val layout = petTiles(pixels, 10, 6)
        assertArrayEquals(pixels, layout.pixels)
        verify(layout, 10, 6)
        assertTrue(PetBox(8, 2, 10, 4) in layout.boxes)
    }

    @Test fun noisyAndThinMasksStayBoundedWithExactlyTheRenderedHitShape() {
        for (w in listOf(1, 35, 211, 512)) {
            val h = 239
            for (pixels in listOf(
                IntArray(w * h) { if ((it / w + it % w) % 2 == 0) -1 else 0 },
                IntArray(w * h) { if (it % w == 0 && it / w % 3 == 0) -1 else 0 },
            )) {
                val layout = petTiles(pixels, w, h)
                assertTrue(layout.boxes.isNotEmpty())
                verify(layout, w, h)
                var originals = 0
                petRuns(pixels, w, h) { l, _, r -> originals += r - l }
                assertEquals(pixels.count { it != 0 }, originals)
            }
        }
    }

    @Test fun shrinkRecoveryKeepsVisibleSourceColorsAndLocations() {
        val source = IntArray(101 * 81)
        source[0] = 0xff010203.toInt()
        source[1] = 0x01000000
        source[source.lastIndex] = 0xff778899.toInt()
        val recovered = projectPetPixels(source, 101, 81, 12, 7)
        assertEquals(source[0], recovered[0])
        assertEquals(source.last(), recovered.last())
        assertEquals(2, recovered.count { it != 0 })
        verify(petTiles(recovered, 12, 7), 12, 7)
    }

    @Test(expected = IllegalArgumentException::class)
    fun mismatchedFrameDimensionsAreRejected() {
        petTiles(IntArray(5), 3, 2)
    }
}
