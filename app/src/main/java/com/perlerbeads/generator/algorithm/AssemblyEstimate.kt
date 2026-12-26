package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.TRANSPARENT_KEY

/** 以实际可见豆子估计工作量。孤点按八邻域判断，异色边只数右、下两条，避免重复。 */
internal data class AssemblyEstimate(val isolated: Int, val boundaries: Int, val label: String)

internal fun estimateAssembly(
    cells: Array<Array<MappedPixel>>,
    stats: ColorStats,
    inScope: ((Int, Int) -> Boolean)? = null
): AssemblyEstimate {
    if (stats.totalCount == 0) return AssemblyEstimate(0, 0, "空图")
    fun color(y: Int, x: Int): String? {
        val cell = cells.getOrNull(y)?.getOrNull(x) ?: return null
        return if (cell.isExternal || cell.key == TRANSPARENT_KEY || inScope?.invoke(y, x) == false) null
            else cell.colorHex
    }
    var isolated = 0
    var boundaries = 0
    for (y in cells.indices) for (x in cells[y].indices) {
        val hex = color(y, x) ?: continue
        var alone = true
        for (dy in -1..1) for (dx in -1..1) {
            if (dy == 0 && dx == 0) continue
            val other = color(y + dy, x + dx) ?: continue
            if (other.equals(hex, ignoreCase = true)) alone = false
            else if ((dy == 0 && dx == 1) || (dy == 1 && dx == 0)) boundaries++
        }
        if (alone) isolated++
    }
    // 相对分档，不换算为工时。大量铺底和频繁换色分别影响难度。
    val work = stats.totalCount + stats.counts.size * 20 + isolated * 3 + boundaries / 2
    return AssemblyEstimate(isolated, boundaries, when {
        work <= 1200 -> "轻松"
        work <= 4000 -> "适中"
        else -> "较难"
    })
}
