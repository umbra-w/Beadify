package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.RgbColor

/**
 * 受控色数限制器（基于 Oklab 感知空间的中位切割算法 Median Cut）。
 *
 * 核心目标：
 * 1. 严格防止「色号爆炸」：将整图使用的拼豆色号控制在用户指定的色数上限（如 16 / 24 / 32 / 48 色）内。
 * 2. 感知保真度优异：在 Oklab 空间进行颜色聚类，相比 RGB 空间能更自然地保留画面中的微小高饱和特征（如唇色、高光）。
 * 3. 纯 Kotlin 实现，零依赖，高确定性。
 */
object ColorQuantizer {

    private data class ColorPoint(
        val rgb: RgbColor,
        val lab: Oklab,
        val count: Int
    )

    private class ColorBox(val points: MutableList<ColorPoint>) {
        var count: Int = points.sumOf { it.count }
        var minL: Double = 0.0; var maxL: Double = 0.0
        var minA: Double = 0.0; var maxA: Double = 0.0
        var minB: Double = 0.0; var maxB: Double = 0.0

        init {
            recalculateBounds()
        }

        fun recalculateBounds() {
            count = points.sumOf { it.count }
            if (points.isEmpty()) return
            minL = points[0].lab.l; maxL = points[0].lab.l
            minA = points[0].lab.a; maxA = points[0].lab.a
            minB = points[0].lab.b; maxB = points[0].lab.b
            for (p in points) {
                if (p.lab.l < minL) minL = p.lab.l
                if (p.lab.l > maxL) maxL = p.lab.l
                if (p.lab.a < minA) minA = p.lab.a
                if (p.lab.a > maxA) maxA = p.lab.a
                if (p.lab.b < minB) minB = p.lab.b
                if (p.lab.b > maxB) maxB = p.lab.b
            }
        }

        val spanL: Double get() = maxL - minL
        val spanA: Double get() = maxA - minA
        val spanB: Double get() = maxB - minB

        /** 加权离散体积：用于优先选择分布范围最广、数量最多的箱体进行切分 */
        val volume: Double get() = (spanL * 1.5 + spanA + spanB) * (count.coerceAtLeast(1))

        /** 找出离散跨度最大的坐标轴：0 -> L, 1 -> a, 2 -> b */
        val longestAxis: Int
            get() {
                val sl = spanL * 1.5
                val sa = spanA
                val sb = spanB
                return if (sl >= sa && sl >= sb) 0 else if (sa >= sb) 1 else 2
            }

        /** 计算箱体内颜色的加权中心 RGB */
        fun averageRgb(): RgbColor {
            if (points.isEmpty()) return RgbColor(128, 128, 128)
            var sumR = 0L; var sumG = 0L; var sumB = 0L
            for (p in points) {
                sumR += p.rgb.r * p.count
                sumG += p.rgb.g * p.count
                sumB += p.rgb.b * p.count
            }
            val total = count.coerceAtLeast(1)
            return RgbColor(
                (sumR / total).toInt().coerceIn(0, 255),
                (sumG / total).toInt().coerceIn(0, 255),
                (sumB / total).toInt().coerceIn(0, 255)
            )
        }
    }

    /**
     * 根据输入图像各单元格的代表色，计算限制在 maxColors 个以内的受控拼豆子色板。
     *
     * @param reps 图像网格下采样得到的各单元格代表颜色（可含 null/透明）
     * @param fullPalette 当前激活的完整候选色板
     * @param maxColors 目标色数上限（<= 0 表示不限制，直接返回 fullPalette）
     * @return 过滤出的候选色板子集（大小保证 <= maxColors 且包含至少 1 个回退色）
     */
    fun computeControlledPalette(
        reps: Array<out Array<out RgbColor?>>,
        fullPalette: List<PaletteColor>,
        maxColors: Int,
        optimizePhoto: Boolean = false
    ): List<PaletteColor> {
        if (fullPalette.isEmpty() || maxColors <= 0 || maxColors >= fullPalette.size) {
            return fullPalette
        }

        // 1. 统计下采样网格中各 RGB 颜色的频次
        val freqMap = HashMap<RgbColor, Int>()
        for (row in reps) {
            for (cell in row) {
                if (cell != null) {
                    freqMap[cell] = (freqMap[cell] ?: 0) + 1
                }
            }
        }
        if (freqMap.isEmpty()) return fullPalette.take(maxColors)

        // 若原图实际颜色种类本就小于等于限制，直接映射即可
        val distinctColors = freqMap.keys.toList()
        if (distinctColors.size <= maxColors) {
            val mapped = distinctColors.map { ColorMath.findClosestPaletteColor(it, fullPalette) }.distinctBy { it.key }
            return if (mapped.isNotEmpty()) mapped else fullPalette
        }

        // 2. 转换至 Oklab 空间并构造点集
        val points = distinctColors.map { rgb ->
            val lab = ColorMath.rgbToOklab(rgb)
            ColorPoint(rgb, lab, freqMap.getValue(rgb))
        }.toMutableList()

        // 3. 中位切割细分箱体
        val boxes = mutableListOf(ColorBox(points))
        val targetK = maxColors.coerceIn(1, fullPalette.size)

        while (boxes.size < targetK) {
            // 每次选取体积最大的可切分箱子进行分裂
            val splittable = boxes.filter { it.points.size >= 2 }.maxByOrNull { it.volume } ?: break
            boxes.remove(splittable)

            val axis = splittable.longestAxis
            when (axis) {
                0 -> splittable.points.sortBy { it.lab.l }
                1 -> splittable.points.sortBy { it.lab.a }
                else -> splittable.points.sortBy { it.lab.b }
            }

            // 按频次权重寻找中位数切分点
            val targetHalfCount = splittable.count / 2
            var acc = 0
            var splitIdx = 1
            for (i in 0 until splittable.points.size - 1) {
                acc += splittable.points[i].count
                if (acc >= targetHalfCount) {
                    splitIdx = i + 1
                    break
                }
            }
            splitIdx = splitIdx.coerceIn(1, splittable.points.size - 1)

            val leftList = splittable.points.subList(0, splitIdx).toMutableList()
            val rightList = splittable.points.subList(splitIdx, splittable.points.size).toMutableList()

            boxes.add(ColorBox(leftList))
            boxes.add(ColorBox(rightList))
        }

        // 4. 将每个箱体的代表色投影到完整调色板中最近的实体拼豆色号
        val selected = LinkedHashSet<PaletteColor>()
        for (box in boxes) {
            val avg = box.averageRgb()
            val closest = ColorMath.findClosestPaletteColor(avg, fullPalette)
            selected.add(closest)
        }

        val refined = refinePalette(points, selected.toList(), fullPalette, targetK)
        return if (optimizePhoto) improvePhotoPalette(points, refined, fullPalette) else refined
    }

    /**
     * 真实模式尝试用一个未选色替换一个已选色。加入候选的收益由所有格子共享，
     * 移除某色的损失只由最接近该色的格子承担，改用候选和原次近色中的较优者。
     * 每轮只接受全图加权平方误差确实下降的最佳交换。
     */
    private fun improvePhotoPalette(
        points: List<ColorPoint>,
        initial: List<PaletteColor>,
        palette: List<PaletteColor>
    ): List<PaletteColor> {
        val selected = initial.toMutableList()
        val nearest = IntArray(points.size)
        val best = DoubleArray(points.size)
        val second = DoubleArray(points.size)
        val loss = DoubleArray(selected.size)
        // 大画板减少轮数，限制交互预览时的全色板扫描次数。
        val rounds = (8_000_000 / palette.size / points.size).coerceIn(1, 4)
        repeat(rounds) {
            val labs = selected.map { ColorMath.rgbToOklab(it.rgb) }
            for (i in points.indices) {
                best[i] = Double.POSITIVE_INFINITY
                second[i] = Double.POSITIVE_INFINITY
                for (j in labs.indices) {
                    val d = points[i].lab.distanceSquared(labs[j])
                    if (d < best[i]) {
                        second[i] = best[i]
                        best[i] = d
                        nearest[i] = j
                    } else if (d < second[i]) second[i] = d
                }
            }
            var gain = 1e-10
            var slot = -1
            var replacement: PaletteColor? = null
            for (candidate in palette) {
                if (candidate in selected) continue
                val lab = ColorMath.rgbToOklab(candidate.rgb)
                var saving = 0.0
                loss.fill(0.0)
                for (i in points.indices) {
                    val point = points[i]
                    val dist = point.lab.distanceSquared(lab)
                    if (dist < best[i]) {
                        saving += (best[i] - dist) * point.count
                    } else {
                        loss[nearest[i]] += (minOf(second[i], dist) - best[i]) * point.count
                    }
                }
                if (saving <= gain) continue
                val j = loss.indices.minBy { loss[it] }
                if (saving - loss[j] > gain) {
                    gain = saving - loss[j]
                    slot = j
                    replacement = candidate
                }
            }
            selected[slot] = replacement ?: return selected
        }
        return selected
    }

    /**
     * 固定分组时，离加权 Oklab 质心最近的实体豆色使组内平方误差最小。
     * 重新分配到最近色、合并重复色、增补色位都不会增加该误差。
     */
    private fun refinePalette(
        points: List<ColorPoint>,
        seeds: List<PaletteColor>,
        palette: List<PaletteColor>,
        limit: Int
    ): List<PaletteColor> {
        val labs = palette.map { ColorMath.rgbToOklab(it.rgb) }
        fun nearest(target: Oklab): Int = labs.indices.minBy { labs[it].distanceSquared(target) }

        var colors = seeds
        // 中位切割的多个分组可能落到同一色号。优先补回可减少最多误差的原图颜色。
        val nearestBead = IntArray(points.size) { -1 }
        fun fillVacancies() {
            if (colors.size >= limit) return
            val seedLabs = colors.map { ColorMath.rgbToOklab(it.rgb) }
            val errors = DoubleArray(points.size) { i ->
                val lab = points[i].lab
                if (nearestBead[i] < 0) nearestBead[i] = nearest(lab)
                seedLabs.minOf { lab.distanceSquared(it) }
            }
            while (colors.size < limit) {
                var bestGain = 0.0
                var best = -1
                for (i in points.indices) {
                    val point = points[i]
                    val candidate = nearestBead[i]
                    val gain = point.count * (errors[i] - point.lab.distanceSquared(labs[candidate]))
                    if (gain > bestGain) {
                        bestGain = gain
                        best = candidate
                    }
                }
                if (best < 0) break
                colors = colors + palette[best]
                for (i in points.indices) {
                    errors[i] = minOf(errors[i], points[i].lab.distanceSquared(labs[best]))
                }
            }
        }

        fillVacancies()
        repeat(4) {
            val centers = colors.map { ColorMath.rgbToOklab(it.rgb) }
            val weight = IntArray(centers.size)
            val sumL = DoubleArray(centers.size)
            val sumA = DoubleArray(centers.size)
            val sumB = DoubleArray(centers.size)
            for (p in points) {
                val idx = centers.indices.minBy { centers[it].distanceSquared(p.lab) }
                weight[idx] += p.count
                sumL[idx] += p.lab.l * p.count
                sumA[idx] += p.lab.a * p.count
                sumB[idx] += p.lab.b * p.count
            }
            val previous = colors
            colors = centers.indices.mapNotNull { idx ->
                val w = weight[idx]
                if (w == 0) return@mapNotNull null
                val mean = Oklab(sumL[idx] / w, sumA[idx] / w, sumB[idx] / w)
                palette[nearest(mean)]
            }.distinct()
            fillVacancies()
            if (colors == previous) return colors
        }
        return colors
    }

    /**
     * 相似颜色合并（基于 Oklab 色彩空间的频次优先软性合并）。
     *
     * 算法逻辑：
     * 1. 统计当前网格中非外部、非透明格子的颜色使用频次；
     * 2. 按频次降序排序，由使用最多的颜色作为聚类主色（anchor）；
     * 3. 遍历后续次要颜色，若与某一已保留的主色在 Oklab 空间色差 <= threshold，则建立重映射；
     * 4. 批量替换网格像素，保持纯函数式不可变性与高度确定性。
     *
     * @param grid 当前待处理的网格
     * @param palette 完整或可用色板（用于查找/构造色号）
     * @param threshold 色差容差阈值（0 表示不合并，1..60，推荐 15）
     * @return 消除相似孤立色后的新网格
     */
    fun mergeSimilarColors(
        grid: Array<Array<com.perlerbeads.generator.model.MappedPixel>>,
        palette: List<PaletteColor>,
        threshold: Int
    ): Array<Array<com.perlerbeads.generator.model.MappedPixel>> {
        if (threshold <= 0 || grid.isEmpty() || grid[0].isEmpty()) return grid

        val paletteByKey = palette.associateBy { it.key }

        // 1. 统计有效非透明格子的频次
        val freqMap = HashMap<String, Int>()
        for (row in grid) {
            for (cell in row) {
                if (!cell.isExternal && cell.key != com.perlerbeads.generator.model.TRANSPARENT_KEY) {
                    freqMap[cell.key] = (freqMap[cell.key] ?: 0) + 1
                }
            }
        }
        if (freqMap.size <= 1) return grid

        // 2. 按频次降序排序（频次相同按 key 字典序稳定排列）
        val sortedKeys = freqMap.keys.sortedWith(
            compareByDescending<String> { freqMap[it] ?: 0 }.thenBy { it }
        )

        // 3. 建立重映射表：高频色吸收相近的低频色
        val remap = HashMap<String, String>() // lowFreqKey -> targetMainKey
        val activeKeys = mutableListOf<String>()

        fun resolveColor(key: String): PaletteColor? {
            return paletteByKey[key] ?: run {
                for (row in grid) {
                    for (cell in row) {
                        if (cell.key == key) {
                            val rgb = hexToRgb(cell.colorHex) ?: RgbColor(0, 0, 0)
                            return PaletteColor(key, cell.colorHex, rgb)
                        }
                    }
                }
                null
            }
        }

        for (candidateKey in sortedKeys) {
            val candidateColor = resolveColor(candidateKey) ?: continue
            var mergedInto: String? = null
            var closestDistance = Double.POSITIVE_INFINITY

            for (mainKey in activeKeys) {
                val mainColor = resolveColor(mainKey) ?: continue
                val dist = ColorMath.oklabDistance(candidateColor.rgb, mainColor.rgb)
                if (dist <= threshold && dist < closestDistance) {
                    mergedInto = mainKey
                    closestDistance = dist
                }
            }

            if (mergedInto != null) {
                remap[candidateKey] = mergedInto
            } else {
                activeKeys.add(candidateKey)
            }
        }

        if (remap.isEmpty()) return grid

        // 4. 重建网格
        val m = grid.size
        val n = grid[0].size
        return Array(m) { r ->
            Array(n) { c ->
                val cell = grid[r][c]
                if (!cell.isExternal && cell.key != com.perlerbeads.generator.model.TRANSPARENT_KEY) {
                    val targetKey = remap[cell.key]
                    if (targetKey != null) {
                        val targetColor = resolveColor(targetKey)
                        if (targetColor != null) {
                            com.perlerbeads.generator.model.MappedPixel(targetColor.key, targetColor.hex, false)
                        } else {
                            cell
                        }
                    } else {
                        cell
                    }
                } else {
                    cell
                }
            }
        }
    }
}
