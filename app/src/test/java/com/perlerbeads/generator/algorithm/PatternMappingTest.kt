package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.RgbColor
import com.perlerbeads.generator.model.transparentColorData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PatternMappingTest {
    private fun gray(v: Int) = RgbColor(v, v, v)
    private val dark = PaletteColor("A", "#646464", gray(100))
    private val light = PaletteColor("B", "#6E6E6E", gray(110))
    private val palette = listOf(dark, light)
    private val a = MappedPixel(dark.key, dark.hex)
    private val b = MappedPixel(light.key, light.hex)

    @Test
    fun edgeDiffusionDoesNotRecolorTheOtherSideOfAnEdge() {
        val colors = palette + PaletteColor("C", "#787878", gray(120))
        val reps = arrayOf(arrayOf<RgbColor?>(gray(255), gray(110), null, gray(100)))
        val row = quantizeEdgeAware(reps, colors).single()
        assertEquals(listOf("C", "B", transparentColorData.key, "A"), row.map { it.key })
    }

    @Test
    fun smoothHalftoneAlternatesScanDirectionAndIsRepeatable() {
        val reps = Array(4) { Array<RgbColor?>(6) { gray(105) } }
        val result = quantizeEdgeAware(reps, palette)
        for (y in result.indices) for (x in result[y].indices) {
            assertEquals(if ((x + y) % 2 == 0) b else a, result[y][x])
        }
        assertTrue(result.contentDeepEquals(quantizeEdgeAware(reps, palette)))
    }

    @Test
    fun transparentCellsDoNotCarryErrorAcrossGaps() {
        val reps = arrayOf(arrayOf<RgbColor?>(gray(105), null, gray(105)))
        val row = quantizeEdgeAware(reps, palette).single()
        assertEquals(listOf(b, transparentColorData, b), row.toList())
    }

    @Test
    fun cartoonSolidFillStaysSolidEvenWhenPhotographicDiffusionWouldAlternate() {
        val reps = Array(6) { Array<RgbColor?>(10) { gray(105) } }
        val art = quantizeEdgeAware(reps, palette, strength = 1.0, preserveSolidFills = true)
        assertTrue(art.all { row -> row.all { it == b } })
        assertTrue(quantizeEdgeAware(reps, palette).any { row -> row.any { it == a } })
    }

    @Test
    fun difficultyCountsDiagonalsAndIgnoresTransparentAndOutsideCells() {
        val cells = arrayOf(arrayOf(a, b, b), arrayOf(transparentColorData, a, b))
        val scope = { _: Int, col: Int -> col < 2 }
        val estimate = estimateAssembly(cells, recalculateColorStats(cells, scope), scope)
        assertEquals(1, estimate.isolated)
        assertEquals(2, estimate.boundaries)
        assertEquals("轻松", estimate.label)
        val empty = { _: Int, _: Int -> false }
        assertEquals("空图", estimateAssembly(cells, recalculateColorStats(cells, empty), empty).label)
        val full = Array(50) { Array(50) { a } }
        val checker = Array(50) { y -> Array(50) { x -> if ((x + y) % 2 == 0) a else b } }
        assertEquals("适中", estimateAssembly(full, recalculateColorStats(full)).label)
        assertEquals("较难", estimateAssembly(checker, recalculateColorStats(checker)).label)
    }

    @Test
    fun ambiguousCenterJoinsItsNeighborsWithoutChangingTheInput() {
        val reps = Array(3) { Array<RgbColor?>(3) { gray(104) } }
        val grid = Array(3) { Array(3) { a } }
        reps[1][1] = gray(105)
        grid[1][1] = b
        reps[0][0] = null
        grid[0][0] = transparentColorData
        val output = refineNeighborhood(reps, grid, palette)
        assertEquals(a, output[1][1])
        assertEquals(transparentColorData, output[0][0])
        assertEquals(b, grid[1][1])
        assertTrue(output.contentDeepEquals(refineNeighborhood(reps, grid, palette)))
    }

    @Test
    fun distantErrorsCannotForceAnExactDetailPastTheColorLimit() {
        // 第一行超出色板范围，放大整图的邻域权重。中心 A 仍不能换成色差超过 3 的 B。
        val reps = Array(4) { y -> Array<RgbColor?>(3) { gray(if (y == 0) 255 else 110) } }
        val grid = Array(4) { Array(3) { b } }
        reps[2][1] = dark.rgb
        grid[2][1] = a
        assertTrue(grid.contentDeepEquals(refineNeighborhood(reps, grid, palette)))
    }

    @Test
    fun emptyAndTransparentInputsRemainEmpty() {
        assertTrue(quantizeEdgeAware(emptyArray(), palette).isEmpty())
        assertTrue(refineNeighborhood(emptyArray(), emptyArray(), palette).isEmpty())
        val reps = Array(3) { arrayOfNulls<RgbColor>(2) }
        val grid = Array(3) { Array(2) { transparentColorData } }
        assertTrue(grid.contentDeepEquals(quantizeEdgeAware(reps, palette)))
        assertTrue(grid.contentDeepEquals(refineNeighborhood(reps, grid, palette)))
    }
}
