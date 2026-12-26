package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.model.RgbColor
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

class PatternQualityTest {
    private fun sample(
        width: Int, height: Int, cols: Int, rows: Int,
        mode: PixelationMode = PixelationMode.DOMINANT,
        pixel: (Int, Int) -> Int
    ) = sampleGrid(width, height, cols, rows, mode) { top, lines, buffer ->
        for (y in 0 until lines) for (x in 0 until width) {
            buffer[y * width + x] = pixel(x, top + y)
        }
    }

    @Test
    fun fractionalBoundariesAndAlphaWeightTheRgbAverage() {
        val grid = sample(3, 3, 2, 2, PixelationMode.DETAIL) { x, y ->
            if (x == 1 && y == 1) -1 else 0xff000000.toInt()
        }
        // 中心像素占各格面积的 1/9。
        grid.forEach { row -> row.forEach { assertEquals(RgbColor(28, 28, 28), it) } }
        val mix = sample(2, 1, 1, 1, PixelationMode.DETAIL) { x, _ ->
            if (x == 0) 0xffff0000.toInt() else 0x800000ff.toInt()
        }
        assertEquals(RgbColor(170, 0, 85), mix[0][0])
    }

    @Test
    fun photoAverageWeightsPerceptualColorsByAreaAndOpacity() {
        val grid = sample(3, 3, 2, 2, PixelationMode.AVERAGE) { x, y ->
            if (x == 1 && y == 1) -1 else 0xff000000.toInt()
        }
        val gray = ColorMath.oklabToRgb(Oklab(1.0 / 9, 0.0, 0.0))
        grid.forEach { row -> row.forEach { assertEquals(gray, it) } }
        val mix = sample(2, 1, 1, 1, PixelationMode.AVERAGE) { x, _ ->
            if (x == 0) 0xffff0000.toInt() else 0x800000ff.toInt()
        }
        val red = ColorMath.rgbToOklab(255, 0, 0)
        val blue = ColorMath.rgbToOklab(0, 0, 255)
        val expected = ColorMath.lerpOklab(red, blue, 128.0 / 383)
        assertEquals(ColorMath.oklabToRgb(expected), mix[0][0])
        assertTrue(expected.distance(ColorMath.rgbToOklab(mix[0][0]!!)) < 0.25)
    }

    @Test
    fun nearbyShadesOutvoteRepeatedOutliersAcrossBinBoundary() {
        val colors = intArrayOf(0xff0000, 0xff0000, 0x5e9090, 0x5f9090, 0x609090, 0x619090)
        val grid = sample(6, 1, 1, 1) { x, _ -> colors[x] or 0xff000000.toInt() }
        assertEquals(RgbColor(96, 144, 144), grid[0][0])
    }

    @Test
    fun thinLinesKeepBothEndsAndIsolatedTransparentFringesStayEmpty() {
        for (mode in PixelationMode.entries) {
            val grid = sample(20, 24, 5, 6, mode) { x, y ->
                when {
                    x == 9 || (x == 0 && y == 8) -> 0xff112233.toInt()
                    x >= 16 -> 0x60112233
                    else -> 0
                }
            }
            for (row in grid) for (x in row.indices) {
                if (x == 2) assertEquals(RgbColor(17, 34, 51), row[x]) else assertNull(row[x])
            }
        }
    }

    @Test
    fun onePixelStrokeSurvivesTwentyFoldReduction() {
        for (background in listOf(0, -1)) {
            val grid = sample(100, 120, 5, 6) { x, _ ->
                if (x == 43) 0xff101010.toInt() else background
            }
            for (row in grid) {
                assertEquals(RgbColor(16, 16, 16), row[2])
                assertEquals(1, row.count { it == RgbColor(16, 16, 16) })
            }
        }
    }

    @Test
    fun cartoonRetainsLightAndColoredLinesButNotAdjacentBackgroundOrDust() {
        val dark = 0xff101010.toInt()
        for (ink in listOf(-1, 0xff00bbff.toInt())) for (lineX in listOf(40, 43, 59)) {
            val grid = sample(100, 120, 5, 6) { x, y ->
                if (x == lineX || (x in 4..11 && y == 82) || x >= 76) ink else dark
            }
            for (row in grid) for (x in row.indices) {
                val expected = if (x == 2 || x == 4) ink else dark
                assertEquals(RgbColor(expected shr 16 and 255, expected shr 8 and 255, expected and 255), row[x])
            }
        }
    }

    @Test
    fun brightBranchesMeetWithoutHolesAtTheJunction() {
        val grid = sample(70, 50, 7, 5) { x, y ->
            if (y == 34 || x == 45 || (x == 25 && y < 30)) -1 else 0xff101010.toInt()
        }
        for (y in grid.indices) for (x in grid[y].indices) {
            assertEquals(if (y == 3 || x == 4 || (x == 2 && y < 3)) 255 else 16, grid[y][x]?.r)
        }
    }

    @Test
    fun smallEnclosedHighlightStaysVisibleAgainstDarkFill() {
        val row = sample(30, 10, 3, 1) { x, y ->
            if (x in 13..16 && y in 3..6) -1 else 0xff101010.toInt()
        }.single()
        assertEquals(listOf(16, 255, 16), row.map { it?.r })
    }

    @Test
    fun offCenterOutlineSurvivesWithoutCreatingParallelLines() {
        val grid = sample(40, 40, 5, 5) { x, _ ->
            if (x == 8) 0xff101010.toInt() else -1
        }
        for (row in grid) {
            assertEquals(RgbColor(16, 16, 16), row[1])
            assertEquals(4, row.count { it == RgbColor(255, 255, 255) })
        }
    }

    @Test
    fun lowContrastPairsDisappearButEyesAndStairStepsRemain() {
        val base = MappedPixel("base", "#FFE0B0")
        val noise = MappedPixel("near", "#F6CF9A")
        val eye = MappedPixel("eye", "#171821")
        val grid = Array(10) { Array(10) { base } }
        for (x in 1..6) grid[1 + (x - 1) / 2][x] = noise
        grid[6][2] = eye
        grid[6][6] = eye
        grid[8][3] = noise
        grid[8][4] = noise
        val cleaned = IslandCleanup.cleanupSpeckles(grid, maxColorDistance = 15.0)
        for (y in grid.indices) for (x in grid[y].indices) {
            assertEquals(if (y == 8) base else grid[y][x], cleaned[y][x])
        }
        assertEquals(noise, grid[8][3])
        val adjacent = Array(2) { arrayOf(base, noise) }
        assertTrue(adjacent.contentDeepEquals(IslandCleanup.cleanupSpeckles(adjacent, maxColorDistance = 15.0)))
    }

    @Test
    fun limitedMardGradientUsesAllUsefulSlotsAndReducesError() {
        val json = JSONObject(File("src/main/assets/color_system_mapping.json").readText())
        val palette = json.keys().asSequence().map { hex ->
            PaletteColor(json.getJSONObject(hex).getString("MARD"), hex, hexToRgb(hex)!!)
        }.toList()
        val gradient = Array(48) { y ->
            Array(64) { x -> RgbColor(255 * y / 48, 128 * (48 - y) / 48, 255 * x / 64) }
        }
        val chosen = ColorQuantizer.computeControlledPalette(gradient, palette, 16)
        assertEquals(16, chosen.size)
        assertTrue(palette.containsAll(chosen))
        val error = gradient.sumOf { row ->
            row.sumOf { rgb ->
                val src = ColorMath.rgbToOklab(rgb)
                chosen.minOf { src.distanceSquared(ColorMath.rgbToOklab(it.rgb)) }
            }
        }
        val rms = 100 * sqrt(error / (64 * 48))
        assertTrue("Oklab RMS = $rms", rms < 5.7)
        val optimized = ColorQuantizer.computeControlledPalette(gradient, palette, 16, optimizePhoto = true)
        assertEquals(16, optimized.distinct().size)
        assertTrue(palette.containsAll(optimized))
        val optimizedError = gradient.sumOf { row ->
            row.sumOf { rgb ->
                val src = ColorMath.rgbToOklab(rgb)
                optimized.minOf { src.distanceSquared(ColorMath.rgbToOklab(it.rgb)) }
            }
        }
        assertTrue("换色前 $error，换色后 $optimizedError", optimizedError < error)
    }

    @Test
    fun mergeChoosesClosestEligibleAnchorEvenIfAnotherIsMoreFrequent() {
        val dark = MappedPixel("dark", "#606060")
        val light = MappedPixel("light", "#909090")
        val mid = MappedPixel("mid", "#818181")
        val grid = arrayOf(arrayOf(dark, dark, dark, light, light, mid))
        val merged = ColorQuantizer.mergeSimilarColors(grid, emptyList(), 13)
        assertEquals(light, merged[0].last())
    }
}
