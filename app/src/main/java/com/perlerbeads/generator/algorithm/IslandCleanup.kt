package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.TRANSPARENT_KEY

/**
 * 孤立噪点与飞点清理器（基于连通域分析与邻域感知平滑）。
 *
 * 核心目标：
 * 1. 消除手工痛点：清理因图像缩放或 JPEG 伪影产生的 1~2 格孤立杂色点，避免玩家为 1 颗豆专门拆一包。
 * 2. 细线保护（Thinlines Protection）：识别对角线连续的单像素描边线条，保护艺术轮廓不被误抹。
 * 3. 确定性与安全性：基于原图做判断，返回新矩阵。
 */
object IslandCleanup {

    /**
     * 清理网格中面积 <= maxIslandSize 的孤立飞点。
     *
     * @param cells 输入网格矩阵
     * @param maxIslandSize 孤岛阈值（1 表示仅清理单格孤立点；2 表示清理 1~2 格连通块；<=0 表示不清理）
     * @param protectDiagonalLines 是否保护 8-邻域对角连续细线（默认 true）
     * @param maxColorDistance 自动清理时限制与目标色的感知色差，手动清理默认不限
     * @return 清理后的新网格矩阵
     */
    fun cleanupSpeckles(
        cells: Array<Array<MappedPixel>>,
        maxIslandSize: Int = 2,
        protectDiagonalLines: Boolean = true,
        maxColorDistance: Double = Double.POSITIVE_INFINITY
    ): Array<Array<MappedPixel>> {
        val m = cells.size
        if (m == 0 || maxIslandSize <= 0) return cells
        val n = cells[0].size
        if (n == 0) return cells

        // 只从原图判断连通性和投票，避免先处理的格子改变后续决定。
        val out = Array(m) { cells[it].copyOf() }

        val visited = Array(m) { BooleanArray(n) }
        val dr = intArrayOf(-1, 1, 0, 0)
        val dc = intArrayOf(0, 0, -1, 1)

        // 8 邻域偏移
        val dr8 = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
        val dc8 = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)

        val islands = mutableListOf<List<Pair<Int, Int>>>()
        val unstable = Array(m) { BooleanArray(n) }
        for (r in 0 until m) {
            for (c in 0 until n) {
                if (visited[r][c]) continue
                val start = cells[r][c]
                if (start.isExternal || start.key == TRANSPARENT_KEY) {
                    visited[r][c] = true
                    continue
                }

                // 1. BFS 搜寻 4-连通块
                val component = ArrayList<Pair<Int, Int>>()
                val queue = ArrayDeque<Pair<Int, Int>>()
                val compKey = start.key
                queue.add(Pair(r, c))
                visited[r][c] = true

                while (queue.isNotEmpty()) {
                    val (cr, cc) = queue.removeFirst()
                    component.add(Pair(cr, cc))

                    for (d in 0 until 4) {
                        val nr = cr + dr[d]
                        val nc = cc + dc[d]
                        if (nr in 0 until m && nc in 0 until n && !visited[nr][nc]) {
                            val neighbor = cells[nr][nc]
                            if (!neighbor.isExternal && neighbor.key == compKey) {
                                visited[nr][nc] = true
                                queue.add(Pair(nr, nc))
                            }
                        }
                    }
                }

                // 2. 面积超过上限则不是噪点，保留
                if (component.size > maxIslandSize) {
                    continue
                }

                // 阶梯状笔画可能由多个两格小块斜接而成。
                if (protectDiagonalLines && component.any { (cr, cc) ->
                    dr8.indices.any { d ->
                        val nr = cr + dr8[d]
                        val nc = cc + dc8[d]
                        val other = cells.getOrNull(nr)?.getOrNull(nc)
                        other != null && !other.isExternal && other.key == compKey &&
                            (nr to nc) !in component
                    }
                }) continue

                islands.add(component)
                for ((cr, cc) in component) unstable[cr][cc] = true
            }
        }

        // 只向稳定的邻块合并，避免两个小块互相交换颜色。
        for (component in islands) {
            val (r, c) = component.first()
            val start = cells[r][c]
            val compKey = start.key
            val votes = mutableMapOf<MappedPixel, Int>()
            fun collect(rows: IntArray, cols: IntArray) {
                for ((cr, cc) in component) {
                    for (d in rows.indices) {
                        val nr = cr + rows[d]
                        val nc = cc + cols[d]
                        val nb = cells.getOrNull(nr)?.getOrNull(nc) ?: continue
                        if (unstable[nr][nc] || nb.key == compKey || nb.isExternal || nb.key == TRANSPARENT_KEY) continue
                        votes[nb] = (votes[nb] ?: 0) + 1
                    }
                }
            }
            collect(dr, dc)
            if (votes.isEmpty()) collect(dr8, dc8)

            val origRgb = hexToRgb(start.colorHex) ?: continue
            fun distance(pixel: MappedPixel): Double {
                val rgb = hexToRgb(pixel.colorHex) ?: return Double.POSITIVE_INFINITY
                return ColorMath.oklabDistance(origRgb, rgb)
            }
            val best = votes.keys.minWithOrNull(
                compareByDescending<MappedPixel> { votes.getValue(it) }
                    .thenBy { distance(it) }.thenBy { it.key }
            ) ?: continue
            if (maxColorDistance.isFinite() &&
                (votes.getValue(best) < 2 || distance(best) > maxColorDistance)) continue
            for ((cr, cc) in component) out[cr][cc] = best
        }

        return out
    }

    /** 统计当前网格中面积 <= maxSize 的有效实体小孤岛数量（用于测试与算法打分） */
    fun countSmallIslands(cells: Array<Array<MappedPixel>>, maxSize: Int = 2): Int {
        val m = cells.size
        if (m == 0) return 0
        val n = cells[0].size
        if (n == 0) return 0

        val visited = Array(m) { BooleanArray(n) }
        val dr = intArrayOf(-1, 1, 0, 0)
        val dc = intArrayOf(0, 0, -1, 1)
        var count = 0

        for (r in 0 until m) {
            for (c in 0 until n) {
                if (visited[r][c]) continue
                val start = cells[r][c]
                if (start.isExternal || start.key == TRANSPARENT_KEY) {
                    visited[r][c] = true
                    continue
                }

                var size = 0
                val queue = ArrayDeque<Pair<Int, Int>>()
                queue.add(Pair(r, c))
                visited[r][c] = true

                while (queue.isNotEmpty()) {
                    val (cr, cc) = queue.removeFirst()
                    size++
                    for (d in 0 until 4) {
                        val nr = cr + dr[d]
                        val nc = cc + dc[d]
                        if (nr in 0 until m && nc in 0 until n && !visited[nr][nc]) {
                            val nb = cells[nr][nc]
                            if (!nb.isExternal && nb.key == start.key) {
                                visited[nr][nc] = true
                                queue.add(Pair(nr, nc))
                            }
                        }
                    }
                }

                if (size in 1..maxSize) {
                    count++
                }
            }
        }
        return count
    }
}
