package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloodFillTest {
    @Test
    fun usesActualOutlineAndCannotCrossOutsideIt() {
        val outside = MappedPixel("A", "#222222")
        val inside = MappedPixel("B", "#EEEEEE")
        val scope = com.perlerbeads.generator.model.CircleGeometry(4.5f, 3.5f, 2f)
        val grid = Array(8) { r -> Array(10) { c -> if (scope.contains(r, c)) inside else outside } }
        grid[3][4] = outside
        val result = autoRemoveBackground(grid, scope::contains)
        assertEquals(12, result.removedCount)
        assertEquals(outside, result.grid[3][4])
        assertEquals(outside, result.grid[3][7])
        assertEquals(0, autoRemoveBackground(result.grid, scope::contains).removedCount)
        assertEquals(0, autoRemoveBackground(grid) { _, _ -> false }.removedCount)
    }

    @Test
    fun matchesFiftyCellCircleAndPreservesHiddenCorners() {
        val bg = MappedPixel("T01", "#FFFFFF")
        val grid = Array(50) { Array(50) { bg } }
        val frame = com.perlerbeads.generator.model.CircleGeometry(25f, 25f, 25f)
        val result = autoRemoveBackground(grid, frame::contains)
        assertEquals(1976, result.removedCount)
        assertEquals(524, result.grid.sumOf { row -> row.count { !it.isExternal } })
        assertTrue(grid.all { row -> row.all { it == bg } })
    }


    @Test
    fun removesConnectedBackgroundFromBorder() {
        val a = MappedPixel("A", "#FFFFFF", false)
        val b = MappedPixel("B", "#FF0000", false)
        val g = Array(6) { r -> Array(6) { c -> if (r in 1..2 && c in 1..2) b else a } }
        val res = autoRemoveBackground(g)
        assertEquals(36 - 4, res.removedCount)
        // 所有 A（连通到边界）被置为透明；内部 B 块保留
        assertEquals("ERASE", res.grid[0][0].key)
        assertEquals("B", res.grid[1][1].key)
        assertTrue(res.grid[1][1].isExternal.not())
    }

    @Test
    fun keepsIslandEnclosedByOtherColor() {
        // B 环包围内部 A 岛，岛不与边界连通
        val a = MappedPixel("A", "#FFFFFF", false)
        val b = MappedPixel("B", "#FF0000", false)
        val g = Array(8) { r -> Array(8) { c ->
            when {
                r in 2..4 && c in 2..4 && (r == 2 || r == 4 || c == 2 || c == 4) -> b
                r == 3 && c == 3 -> a
                else -> a
            }
        } }
        val res = autoRemoveBackground(g)
        // 岛保留
        assertEquals("A", res.grid[3][3].key)
        // 外围背景被移除
        assertEquals("ERASE", res.grid[0][0].key)
    }

    @Test
    fun noRemovalWhenEdgeIsSingleEnclosedColor() {
        val a = MappedPixel("A", "#FFFFFF", false)
        // 全部同色，无其他颜色构成“内容”，背景填充会把所有 A 移除
        val g = Array(3) { Array(3) { a } }
        val res = autoRemoveBackground(g)
        assertEquals(9, res.removedCount)
    }
}
