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

    @Test fun changingPropBoundsKeepOverBudgetBodyAtTheSameCanvasPixels() {
        val side = 192
        fun render(crop: PetBox, prop: PetBox): IntArray {
            val input = IntArray(crop.width * crop.height)
            for (y in crop.top until crop.bottom) for (x in crop.left until crop.right) {
                // Sixty-four alternating rows force the legacy approximation on every frame.
                if ((y in 72 until 136 && x in (65 + y % 2) until 123) ||
                    (x in prop.left until prop.right && y in prop.top until prop.bottom)) {
                    input[(y - crop.top) * crop.width + x - crop.left] = -1
                }
            }
            val layout = petCanvasTiles(input, crop, side)
            val b = layout.bounds
            val local = layout.boxes.map {
                PetBox(it.left - b.left, it.top - b.top, it.right - b.left, it.bottom - b.top)
            }
            verify(PetTiles(layout.pixels, local), b.width, b.height)
            val full = IntArray(side * side)
            for (y in b.top until b.bottom) layout.pixels.copyInto(full, y * side + b.left,
                (y - b.top) * b.width, (y + 1 - b.top) * b.width)
            assertTrue(full[(prop.top + 5) * side + prop.left + 5] != 0)
            return full.copyOfRange(60 * side, 150 * side)
        }
        val first = render(PetBox(8, 10, 126, 139), PetBox(10, 12, 40, 48))
        val second = render(PetBox(63, 19, 178, 139), PetBox(148, 21, 176, 45))
        assertTrue(first.any { it != 0 })
        assertArrayEquals(first, second)
    }

    @Test fun forcedGridDowngradeCannotShiftTheBodyOrInventTouchPixels() {
        val side = 192
        val body = 0xffcc7755.toInt()
        val prop = 0xff2288aa.toInt()
        fun source(complex: Boolean): IntArray = IntArray(side * side) { index ->
            val x = index % side
            val y = index / side
            when {
                y in 72 until 133 && x in (66 + y % 2) until 124 -> body
                y in 8 until 56 && x in 8 until 184 &&
                    (if (complex) x % 8 in 2..5 && y % 16 < 8 else x < 32) -> prop
                else -> 0
            }
        }
        // Reproduce the former selector on the same input: count runs that cannot
        // be extended from the previous row, then measure the sampled bottom edge.
        fun previousGrid(input: IntArray): Pair<Int, Int> {
            for (step in listOf(4, 6, 8)) {
                val n = side / step
                val grid = IntArray(n * n) { i ->
                    input[(i / n * step + step / 2) * side + i % n * step + step / 2]
                }
                val runs = mutableSetOf<Triple<Int, Int, Int>>()
                var boxes = 0
                var bottom = 0
                petRuns(grid, n, n) { l, y, r ->
                    if (Triple(l, y - 1, r) !in runs) boxes++
                    runs.add(Triple(l, y, r))
                    bottom = (y + 1) * step
                }
                if (boxes <= MAX_PET_TILES) return step to bottom
            }
            error("Fixture no longer forces the intended downgrade")
        }
        val simple = source(false)
        val busy = source(true)
        assertEquals(4 to 132, previousGrid(simple))
        assertEquals(8 to 136, previousGrid(busy))
        fun render(input: IntArray): IntArray {
            val result = petCanvasTiles(input, PetBox(0, 0, side, side), side)
            verify(PetTiles(result.pixels, result.boxes), side, side)
            assertEquals(133, result.boxes.maxOf { it.bottom })
            assertTrue(result.pixels.any { it == prop })
            assertTrue(result.pixels.count { it == body } * 100 >= input.count { it == body } * 98)
            assertTrue(result.pixels.indices.all { result.pixels[it] == 0 || result.pixels[it] == input[it] })
            return result.pixels.copyOfRange(68 * side, side * side)
        }
        assertArrayEquals(render(simple), render(busy))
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
