package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.RgbColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class PixelSnapperTest {
    private fun image(width: Int, height: Int, pixel: (Int, Int) -> Int): (Int, Int, IntArray) -> Unit =
        { top, lines, buffer ->
            require(top >= 0 && lines in 1..32 && top + lines <= height)
            for (y in 0 until lines) for (x in 0 until width) {
                buffer[y * width + x] = pixel(x, top + y)
            }
        }

    @Test
    fun detectsFundamentalRatherThanHarmonicsWithinUiRange() {
        for (cols in listOf(12, 20, 29, 64, 200, 210)) {
            val src = image(cols * 6, 18 * 6) { x, y ->
                if ((x / 6 + y / 6) % 2 == 0) -1 else 0xff112233.toInt()
            }
            assertEquals(cols.takeIf { it in 20..200 }, detectPixelWidth(cols * 6, 108, src))
        }
    }

    @Test
    fun detectsFractionalScaleAndIgnoresTransparentRgb() {
        val src = image(126, 90) { x, y ->
            if ((x * 28 / 126 + y * 20 / 90) % 2 == 0) 0xff111111.toInt() else x * 32983 + y
        }
        assertEquals(28, detectPixelWidth(126, 90, src))
    }

    @Test
    fun correctedCentersAvoidBlendedEdgesInBothAxes() {
        // 8 倍放大后向右移 3、向上移 3 像素，两边各有 1 像素插值带。
        val src = image(224, 136) { x, y ->
            val u = x - 3 + 16
            val v = y + 3
            when {
                u % 8 in listOf(0, 7) || v % 8 in listOf(0, 7) -> 0xff808080.toInt()
                (u / 8 + v / 8) % 2 == 0 -> -1
                else -> 0xff000000.toInt()
            }
        }
        assertEquals(28, detectPixelWidth(224, 136, src))
        val grid = samplePixelArt(224, 136, 28, 17, src)
        for (y in grid.indices) for (x in grid[y].indices) {
            val c = if ((x + y) % 2 == 0) 255 else 0
            assertEquals(RgbColor(c, c, c), grid[y][x])
        }
    }

    @Test
    fun smallMotifWithTransparentMarginsStillFindsFullCanvasWidth() {
        val src = image(112, 112) { x, y ->
            if (x !in 44..67 || y !in 44..67) 0
            else if ((x / 4 + y / 4) % 2 == 0) -1 else 0xff000000.toInt()
        }
        assertEquals(28, detectPixelWidth(112, 112, src))
    }

    @Test
    fun declinesFlatPicturesNoiseAndOneWayStripes() {
        val random = Random(7)
        assertNull(detectPixelWidth(224, 160, image(224, 160) { _, _ -> -1 }))
        assertNull(detectPixelWidth(224, 160, image(224, 160) { _, _ -> random.nextInt() or 0xff000000.toInt() }))
        assertNull(detectPixelWidth(224, 160, image(224, 160) { x, _ -> if (x % 8 < 4) -1 else 0 }))
    }

    @Test
    fun respectsManualSizeAndTransparencyOnTinyImages() {
        val src = image(2, 1) { x, _ -> if (x == 0) 0x7fffffff else 0x80102030.toInt() }
        assertNull(detectPixelWidth(2, 1, src))
        val grid = samplePixelArt(2, 1, 4, 3, src)
        assertEquals(3, grid.size)
        for (row in grid) assertEquals(listOf(null, null, RgbColor(16, 32, 48), RgbColor(16, 32, 48)), row.toList())
    }
}
