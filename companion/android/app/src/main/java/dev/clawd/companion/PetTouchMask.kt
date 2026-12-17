package dev.clawd.companion

internal data class PetBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

internal const val MAX_PET_TILES = 16
internal data class PetTiles(val pixels: IntArray, val boxes: List<PetBox>)

// Exact half-open scan runs. A transparent pixel never belongs to the next run.
internal inline fun petRuns(pixels: IntArray, width: Int, height: Int, emit: (Int, Int, Int) -> Unit) {
    require(width > 0 && height > 0 && pixels.size.toLong() == width.toLong() * height)
    var offset = 0
    for (y in 0 until height) {
        var x = 0
        while (x < width) {
            while (x < width && pixels[offset + x] ushr 24 == 0) x++
            val left = x
            while (x < width && pixels[offset + x] ushr 24 != 0) x++
            if (x > left) emit(left, y, x)
        }
        offset += width
    }
}

// Extend only identical runs in adjacent rows. Stop immediately once the
// window budget is exhausted, even for a million-pixel checkerboard.
private fun partition(pixels: IntArray, width: Int, height: Int): List<PetBox>? {
    val boxes = mutableListOf<PetBox>()
    petRuns(pixels, width, height) { left, y, right ->
        val index = boxes.indexOfLast { it.left == left && it.right == right && it.bottom == y }
        if (index >= 0) boxes[index] = boxes[index].copy(bottom = y + 1)
        else {
            if (boxes.size == MAX_PET_TILES) return null
            boxes.add(PetBox(left, y, right, y + 1))
        }
    }
    return boxes
}

// If bilinear scaling sampled only transparent margins, project actual source
// colors to the target instead of leaving the previous character on screen.
internal fun projectPetPixels(
    source: IntArray, sourceWidth: Int, sourceHeight: Int, width: Int, height: Int,
): IntArray {
    require(sourceWidth > 0 && sourceHeight > 0 && sourceWidth.toLong() * sourceHeight == source.size.toLong())
    require(width > 0 && height > 0)
    val out = IntArray(width * height)
    source.forEachIndexed { index, pixel ->
        if (pixel ushr 24 != 0) {
            val x = (index % sourceWidth) * width / sourceWidth
            val y = (index / sourceWidth) * height / sourceHeight
            val dest = y * width + x
            if ((pixel ushr 24) > (out[dest] ushr 24)) out[dest] = pixel
        }
    }
    return out
}

// Legacy rendering and input must use the same raster. Quantize only the
// silhouette of complex sprites, retaining full-resolution interior colors.
internal fun petTiles(pixels: IntArray, width: Int, height: Int): PetTiles {
    partition(pixels, width, height)?.let { return PetTiles(pixels, it) }
    val longest = maxOf(width, height)
    for (resolution in intArrayOf(48, 32, 24, 16, 12, 8, 5)) {
        val step = (longest + resolution - 1) / resolution
        if (step <= 1) continue
        val w = (width + step - 1) / step
        val h = (height + step - 1) / step
        val grid = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = minOf(x * step + step / 2, width - 1)
            val sy = minOf(y * step + step / 2, height - 1)
            grid[y * w + x] = pixels[sy * width + sx]
        }
        if (grid.none { it ushr 24 != 0 }) continue
        val tiles = partition(grid, w, h) ?: continue
        val boxes = tiles.map {
            PetBox(it.left * step, it.top * step, minOf(it.right * step, width), minOf(it.bottom * step, height))
        }
        val out = IntArray(pixels.size)
        for (box in boxes) for (y in box.top until box.bottom) for (x in box.left until box.right) {
            val i = y * width + x
            out[i] = if (pixels[i] ushr 24 != 0) pixels[i] else grid[y / step * w + x / step]
        }
        return PetTiles(out, boxes)
    }
    // Very thin strokes can miss every grid center. Preserve them on a 5x5
    // coverage grid (at most three runs per row).
    val w = minOf(5, width)
    val h = minOf(5, height)
    val grid = projectPetPixels(pixels, width, height, w, h)
    val out = IntArray(pixels.size) { i -> grid[(i / width * h / height) * w + (i % width * w / width)] }
    return PetTiles(out, requireNotNull(partition(out, width, height)))
}

// Swap the held window with slot zero only when it would otherwise be disabled.
internal fun petTileSlot(index: Int, held: Int, count: Int): Int = when {
    held < count -> index
    index == held -> 0
    index == 0 -> held
    else -> index
}

internal class PetTileRaster(val bounds: PetBox, val pixels: IntArray, val boxes: List<PetBox>)

// A coarser per-frame grid moves the feet when a prop pushes the frame over budget.
// Pack rectangles directly on the source pixels instead. Every retained pixel keeps
// its exact canvas coordinate and color. No rectangle bridges a transparent hole.
internal fun petCanvasTiles(pixels: IntArray, crop: PetBox, side: Int): PetTileRaster {
    val w = crop.width
    val h = crop.height
    require(crop.left >= 0 && crop.top >= 0 && crop.right <= side && crop.bottom <= side)
    fun PetBox.onCanvas() = PetBox(left + crop.left, top + crop.top, right + crop.left, bottom + crop.top)
    partition(pixels, w, h)?.let { exact ->
        return PetTileRaster(crop, pixels, exact.map { it.onCanvas() })
    }

    // Find the main uninterrupted horizontal band by ink area. Detached effects
    // above/below it get their own budget, so their complexity cannot displace a foot.
    val ink = IntArray(h)
    petRuns(pixels, w, h) { l, y, r -> ink[y] += r - l }
    var first = 0
    var last = 0
    var largest = 0
    var start = 0
    var area = 0
    for (y in 0 until h) {
        if (ink[y] == 0) {
            start = y + 1
            area = 0
        } else {
            area += ink[y]
            if (area > largest) {
                first = start
                last = y
                largest = area
            }
        }
    }

    val output = IntArray(pixels.size)
    val boxes = mutableListOf<PetBox>()
    val heights = IntArray(w + 1)
    val stack = IntArray(w + 1)
    // Largest remaining all-solid rectangle via row histograms. Scratch space is
    // reused across the bounded passes. An anchored pass must include the baseline.
    fun take(body: Boolean, anchored: Boolean = false): Boolean {
        heights.fill(0)
        var best = 0
        var l = 0
        var t = 0
        var r = 0
        var b = 0
        for (y in (if (body) first..last else 0 until h)) {
            if (!body && y in first..last) {
                if (y == first) heights.fill(0)
                continue
            }
            val row = y * w
            var count = 0
            for (x in 0..w) {
                if (x < w) {
                    val i = row + x
                    heights[x] = if (pixels[i] ushr 24 != 0 && output[i] == 0) heights[x] + 1 else 0
                }
                while (count > 0 && heights[stack[count - 1]] > heights[x]) {
                    val height = heights[stack[--count]]
                    val left = if (count == 0) 0 else stack[count - 1] + 1
                    val score = (x - left) * height
                    if (score > best && (!anchored || y == last)) {
                        best = score
                        l = left
                        t = y + 1 - height
                        r = x
                        b = y + 1
                    }
                }
                stack[count++] = x
            }
        }
        if (best == 0) return false
        for (y in t until b) pixels.copyInto(output, y * w + l, y * w + l, y * w + r)
        boxes.add(PetBox(l, t, r, b).onCanvas())
        return true
    }

    val detached = ink.sum() > largest
    val bodyLimit = if (detached) MAX_PET_TILES - 4 else MAX_PET_TILES
    check(take(true))
    if (boxes.first().bottom != crop.top + last + 1) check(take(true, anchored = true))
    while (boxes.size < bodyLimit && take(true)) { /* bounded by the window pool */ }
    if (detached) while (boxes.size < MAX_PET_TILES && take(false)) { /* detached effects */ }
    return PetTileRaster(crop, output, boxes)
}
