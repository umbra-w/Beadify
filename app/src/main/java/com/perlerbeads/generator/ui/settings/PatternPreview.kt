package com.perlerbeads.generator.ui.settings

import android.graphics.Bitmap
import com.perlerbeads.generator.algorithm.ColorStats
import com.perlerbeads.generator.algorithm.estimateAssembly
import com.perlerbeads.generator.algorithm.calculatePixelGrid
import com.perlerbeads.generator.algorithm.recalculateColorStats
import com.perlerbeads.generator.data.SettingsStore
import com.perlerbeads.generator.model.CircleGeometry
import com.perlerbeads.generator.model.GridData
import com.perlerbeads.generator.model.GridShape
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.model.PatternEffect
import com.perlerbeads.generator.model.TRANSPARENT_KEY
import com.perlerbeads.generator.model.circleGeometry
import com.perlerbeads.generator.ui.components.GridRenderer
import kotlin.math.roundToInt

/** 参数只在确认生成后落盘。进入豆仓或旋转屏幕时沿用当前图片的草稿。 */
data class PixelationDraft(
    val granularity: Int,
    val mode: PixelationMode,
    val gridShape: GridShape,
    val dithering: Boolean,
    val maxColors: Int,
    val similarityThreshold: Int,
    val cleanupIslands: Boolean,
    val circleOffsetX: Float,
    val circleOffsetY: Float,
    val effect: PatternEffect = if (dithering) PatternEffect.DETAIL else PatternEffect.BALANCED,
    val diffusionStrength: Int = if (dithering) 100 else 40,
    val protectOutlines: Boolean = true,
    val pixelMaxColors: Int = 0
) {
    val colorLimit get() = if (mode == PixelationMode.PIXEL_ART) pixelMaxColors else maxColors

    fun withLimit(limit: Int) = if (mode == PixelationMode.PIXEL_ART) copy(pixelMaxColors = limit)
        else copy(maxColors = limit)

    companion object {
        fun from(settings: SettingsStore) = with(settings) {
            PixelationDraft(
                granularity.coerceIn(20, 200), mode, gridShape, dithering, maxColors,
                similarityThreshold, cleanupIslands, circleOffsetX, circleOffsetY,
                effect, diffusionStrength, protectOutlines, pixelMaxColors
            )
        }
    }

    fun save(settings: SettingsStore) {
        settings.granularity = granularity
        settings.mode = mode
        settings.gridShape = gridShape
        settings.effect = effect
        settings.dithering = dithering
        settings.diffusionStrength = diffusionStrength
        settings.protectOutlines = protectOutlines
        settings.pixelMaxColors = pixelMaxColors
        settings.maxColors = maxColors
        settings.similarityThreshold = similarityThreshold
        settings.cleanupIslands = cleanupIslands
        settings.circleOffsetX = circleOffsetX
        settings.circleOffsetY = circleOffsetY
    }
}

/** 预览与直接生成（例如 AI 优化后）共用同一个入口。 */
internal data class PatternRequest(
    val source: Bitmap,
    val palette: List<PaletteColor>,
    val draft: PixelationDraft
) {
    val rows = (draft.granularity.toDouble() * source.height / source.width).roundToInt().coerceAtLeast(1)

    // 自动档按图纸格数分配色数，手选上限和像素画的不限色保持原意。
    val limit: Int get() = if (draft.colorLimit >= 0) draft.colorLimit else when {
        draft.granularity.toLong() * rows <= 900 -> 16
        draft.granularity.toLong() * rows <= 2500 -> 24
        draft.granularity.toLong() * rows <= 6400 -> 32
        else -> 48
    }

    fun render(previous: PatternResult? = null): PatternResult {
        require(palette.isNotEmpty()) { "请先启用可用豆色" }
        val n = draft.granularity
        val m = rows
        // 极窄的竖图可能自动展开到数千万格。为采样、量化和连通块保留每格的峰值空间。
        require(n.toLong() * m <= Runtime.getRuntime().maxMemory() / 384) {
            "图纸过长，请减少横向格数或重新裁剪"
        }
        val circle = if (draft.gridShape == GridShape.CIRCLE) {
            circleGeometry(n, m, draft.circleOffsetX, draft.circleOffsetY)
        } else null

        // 只改变圆板位置或形状时，沿用完整方格，保留编辑页可移动的框外内容。
        val existing = previous?.takeIf {
            it.request.source === source && it.request.palette == palette &&
                it.request.draft.copy(
                    gridShape = draft.gridShape,
                    circleOffsetX = draft.circleOffsetX,
                    circleOffsetY = draft.circleOffsetY
                ) == draft
        }?.grid
        val cells = existing?.cells ?: calculatePixelGrid(
            source, n, m, palette, draft.mode, palette.first(), draft.dithering,
            limit, draft.cleanupIslands, draft.similarityThreshold,
            draft.effect, draft.diffusionStrength, draft.protectOutlines
        )
        val keys = existing?.initialColorKeys ?: buildSet {
            for (row in cells) for (cell in row) {
                if (!cell.isExternal && cell.key != TRANSPARENT_KEY) add(cell.colorHex.uppercase())
            }
        }
        val grid = GridData(n, m, cells, keys, draft.gridShape)
        val stats = recalculateColorStats(cells, circle?.let { it::contains })
        return PatternResult(this, grid, circle, stats)
    }
}

internal class PatternResult(
    val request: PatternRequest,
    val grid: GridData,
    val circle: CircleGeometry?,
    val stats: ColorStats
) {
    val estimate = estimateAssembly(grid.cells, stats, circle?.let { it::contains })

    /** 一格一像素，显示时用最近邻放大。与用量统计使用完全相同的格心判定。 */
    fun thumbnail(): Bitmap {
        val colors = stats.counts.keys.associateWith { GridRenderer.parseHex(it) }
        val pixels = IntArray(grid.n * grid.m)
        for (y in 0 until grid.m) for (x in 0 until grid.n) {
            if (circle != null && !circle.contains(y, x)) continue
            val cell = grid.cells[y][x]
            if (!cell.isExternal && cell.key != TRANSPARENT_KEY) {
                pixels[y * grid.n + x] = colors.getValue(cell.colorHex.uppercase())
            }
        }
        return Bitmap.createBitmap(pixels, grid.n, grid.m, Bitmap.Config.ARGB_8888)
    }
}
