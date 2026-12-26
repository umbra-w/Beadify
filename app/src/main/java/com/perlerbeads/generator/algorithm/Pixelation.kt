package com.perlerbeads.generator.algorithm

import android.graphics.Bitmap
import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.model.PatternEffect
import com.perlerbeads.generator.model.RgbColor
import com.perlerbeads.generator.model.transparentColorData

/** 解析 "#RRGGBB"。对应 pixelation.ts L34。 */
fun hexToRgb(hex: String): RgbColor? {
    val h = hex.removePrefix("#")
    if (h.length != 6) return null
    val r = h.substring(0, 2).toIntOrNull(16) ?: return null
    val g = h.substring(2, 4).toIntOrNull(16) ?: return null
    val b = h.substring(4, 6).toIntOrNull(16) ?: return null
    return RgbColor(r, g, b)
}

/**
 * 颜色感知距离（基于 Oklab 感知色彩空间，对应 Zippland PR #10 与 QiaoGrid）。
 * 消除 RGB 欧氏距离在深色/蓝紫色相上的失真，平滑兼容 0..100 阈值。
 */
fun colorDistance(rgb1: RgbColor, rgb2: RgbColor): Double =
    ColorMath.oklabDistance(rgb1, rgb2)

/** 查找最近色板色；基于 Oklab 感知色彩空间。空色板回退 ERR。 */
fun findClosestPaletteColor(target: RgbColor, palette: List<PaletteColor>): PaletteColor =
    ColorMath.findClosestPaletteColor(target, palette)

/**
 * 根据 Bitmap、网格尺寸、色板与模式计算像素网格。
 * 对应 pixelation.ts L162（calculatePixelGrid）。
 * 按像素带读取原图，按覆盖面积和透明度计算每格代表色。
 *
 * @param dithering 精细档使用传统抖动，关闭时只在平缓区域做保边抖动
 * @param maxColors 限制最大使用颜色数（0 为不限制，如 16/24/32/48）
 * @param cleanupIslands 是否自动清理孤立的 1～2 格近色杂点
 */
fun calculatePixelGrid(
    bitmap: Bitmap,
    n: Int,
    m: Int,
    palette: List<PaletteColor>,
    mode: PixelationMode,
    fallback: PaletteColor,
    dithering: Boolean = false,
    maxColors: Int = 0,
    cleanupIslands: Boolean = false,
    similarityThreshold: Int = 0,
    effect: PatternEffect = if (dithering) PatternEffect.DETAIL else PatternEffect.BALANCED,
    diffusionStrength: Int = if (dithering) 100 else 40,
    protectOutlines: Boolean = true
): Array<Array<MappedPixel>> {
    val readBand = { top: Int, lines: Int, buffer: IntArray ->
        bitmap.getPixels(buffer, 0, bitmap.width, 0, top, bitmap.width, lines)
    }
    val reps = if (mode == PixelationMode.PIXEL_ART) {
        samplePixelArt(bitmap.width, bitmap.height, n, m, readBand)
    } else {
        sampleGrid(bitmap.width, bitmap.height, n, m, mode, mode == PixelationMode.AVERAGE || protectOutlines, readBand)
    }

    // 1. 如果启用了受控色数限制且候选色大于上限，先由 Oklab 中位切割聚类计算优选子色板
    val activePalette = if (maxColors > 0 && palette.size > maxColors) {
        ColorQuantizer.computeControlledPalette(
            reps, palette, maxColors, optimizePhoto = mode == PixelationMode.AVERAGE
        )
    } else {
        palette
    }

    // 点阵只校正格心和匹配实体豆色。即使从旧偏好或 AI 进入也不重排格子。
    if (mode == PixelationMode.PIXEL_ART) return nearestGrid(reps, activePalette)

    val strength = diffusionStrength.coerceIn(10, 100) / 100.0
    var grid = when (effect) {
        PatternEffect.BALANCED -> nearestGrid(reps, activePalette)
        PatternEffect.EASY -> refineNeighborhood(reps, nearestGrid(reps, activePalette), activePalette)
        PatternEffect.DETAIL -> if (dithering) {
            quantizeWithDithering(reps, activePalette, fallback, strength.toFloat())
        } else quantizeEdgeAware(reps, activePalette, strength, preserveSolidFills = mode == PixelationMode.DOMINANT)
    }

    // 3. 如果开启了相似颜色合并，基于 Oklab 色差频次优先归并微小散色
    if (similarityThreshold > 0) {
        grid = ColorQuantizer.mergeSimilarColors(grid, activePalette, similarityThreshold)
    }

    // 4. 如果开启了噪点清理，只平滑近色小块，保留高反差的眼睛、笔画和高光
    grid = when {
        effect == PatternEffect.DETAIL -> grid
        cleanupIslands -> IslandCleanup.cleanupSpeckles(grid, maxIslandSize = 2, maxColorDistance = 15.0)
        effect == PatternEffect.EASY -> IslandCleanup.cleanupSpeckles(grid, maxIslandSize = 1, maxColorDistance = 8.0)
        else -> grid
    }

    return grid
}

private fun nearestGrid(
    reps: Array<Array<RgbColor?>>,
    activePalette: List<PaletteColor>
): Array<Array<MappedPixel>> {
    val paletteArray = activePalette.toTypedArray()
    val paletteLabs = Array(activePalette.size) { ColorMath.rgbToOklab(activePalette[it].rgb) }
    val repCache = HashMap<RgbColor, MappedPixel>()

    return Array(reps.size) { j ->
        Array(reps[j].size) { i ->
            val rep = reps[j][i]
            if (rep == null) {
                transparentColorData
            } else {
                repCache.getOrPut(rep) {
                    val targetLab = ColorMath.rgbToOklab(rep)
                    var minD2 = Double.MAX_VALUE
                    var bestIdx = 0
                    for (idx in paletteLabs.indices) {
                        val d2 = targetLab.distanceSquared(paletteLabs[idx])
                        if (d2 < minD2) {
                            minD2 = d2
                            bestIdx = idx
                            if (d2 == 0.0) break
                        }
                    }
                    val chosen = paletteArray[bestIdx]
                    MappedPixel(chosen.key, chosen.hex, false)
                }
            }
        }
    }
}

/**
 * Floyd-Steinberg 误差扩散量化（纯函数，无 Android 依赖，便于单测）。
 * 逐格取「代表色 + 累积误差」的最近色板色，把量化误差按经典权重扩散：
 * 右 7/16、下左 3/16、下 5/16、下右 1/16。透明格（rep=null）不产生误差。
 * 输出确定性（无随机数），同输入必同输出。
 */
fun quantizeWithDithering(
    reps: Array<Array<RgbColor?>>,
    palette: List<PaletteColor>,
    fallback: PaletteColor,
    strength: Float = 1f
): Array<Array<MappedPixel>> {
    val m = reps.size
    val n = if (m > 0) reps[0].size else 0
    val out = Array(m) { Array(n) { MappedPixel(fallback.key, fallback.hex, false) } }
    val errR = Array(m) { FloatArray(n) }
    val errG = Array(m) { FloatArray(n) }
    val errB = Array(m) { FloatArray(n) }

    fun push(j: Int, i: Int, er: Float, eg: Float, eb: Float, weight: Float) {
        if (j < 0 || j >= m || i < 0 || i >= n) return
        errR[j][i] += er * weight * strength
        errG[j][i] += eg * weight * strength
        errB[j][i] += eb * weight * strength
    }

    for (j in 0 until m) {
        for (i in 0 until n) {
            val rep = reps[j][i]
            if (rep == null) {
                out[j][i] = transparentColorData
                continue
            }
            // 目标色 = 代表色 + 累积误差（钳制到有效范围）
            val tr = (rep.r + errR[j][i]).toInt().coerceIn(0, 255)
            val tg = (rep.g + errG[j][i]).toInt().coerceIn(0, 255)
            val tb = (rep.b + errB[j][i]).toInt().coerceIn(0, 255)
            val chosen = findClosestPaletteColor(RgbColor(tr, tg, tb), palette)
            out[j][i] = MappedPixel(chosen.key, chosen.hex, false)

            // 新误差 = 目标色 - 实际选中的色板色
            val er = (rep.r + errR[j][i]) - chosen.rgb.r
            val eg = (rep.g + errG[j][i]) - chosen.rgb.g
            val eb = (rep.b + errB[j][i]) - chosen.rgb.b
            push(j, i + 1, er, eg, eb, 7f / 16f)
            push(j + 1, i - 1, er, eg, eb, 3f / 16f)
            push(j + 1, i, er, eg, eb, 5f / 16f)
            push(j + 1, i + 1, er, eg, eb, 1f / 16f)
        }
    }
    return out
}
