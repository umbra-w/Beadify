package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.RgbColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** 只建议放大过的方形像素图。两个方向都要有重复边缘，单向条纹不足以判定。 */
internal fun detectPixelWidth(
    width: Int,
    height: Int,
    readBand: (top: Int, lines: Int, buffer: IntArray) -> Unit
): Int? {
    if (width < 40 || height < 12) return null
    val (horizontal, vertical) = projectEdges(width, height, readBand)
    // 插值可能使倍频强于基频。选两轴共同的第一个局部峰顶，避免误取宽峰的左沿。
    var peak = 0.0
    var widthInCells = 0
    for (cols in 2..minOf(200, width / 2)) {
        val rows = (height.toDouble() * cols / width).roundToInt()
        val x = horizontal.peak(cols)
        val y = if (x != null) vertical.peak(rows) else null
        val score = if (x != null && y != null) x.strength * y.strength else 0.0
        if (score < peak) break
        if (score > peak) {
            widthInCells = cols
            peak = score
        }
    }
    return widthInCells.takeIf { it >= 20 }
}

/** 保留指定的行列数，只校正格心位置。直接取原色，不将插值边缘混入色块。 */
internal fun samplePixelArt(
    width: Int,
    height: Int,
    cols: Int,
    rows: Int,
    readBand: (top: Int, lines: Int, buffer: IntArray) -> Unit
): Array<Array<RgbColor?>> {
    val (horizontal, vertical) = projectEdges(width, height, readBand)
    fun centers(edges: DoubleArray, count: Int): IntArray {
        val pitch = edges.size.toDouble() / count
        val offset = edges.peak(count)?.offset ?: 0.0
        return IntArray(count) { ((it + 0.5) * pitch + offset).toInt().coerceIn(edges.indices) }
    }
    val xs = centers(horizontal, cols)
    val ys = centers(vertical, rows)
    val line = IntArray(width)
    return Array(rows) { r ->
        if (r == 0 || ys[r] != ys[r - 1]) readBand(ys[r], 1, line)
        Array(cols) { c ->
            val p = line[xs[c]]
            if ((p ushr 24) < 128) null else RgbColor((p ushr 16) and 255, (p ushr 8) and 255, p and 255)
        }
    }
}

/** 累加两个方向的边缘能量，保留上一行以覆盖条带交界处。 */
private fun projectEdges(
    width: Int,
    height: Int,
    readBand: (Int, Int, IntArray) -> Unit
): Pair<DoubleArray, DoubleArray> {
    val horizontal = DoubleArray(width)
    val vertical = DoubleArray(height)
    val previous = IntArray(width)
    val bandHeight = minOf(32, height)
    val band = IntArray(width * bandHeight)
    for (top in 0 until height step bandHeight) {
        val lines = minOf(bandHeight, height - top)
        readBand(top, lines, band)
        for (dy in 0 until lines) {
            var left = 0
            for (x in 0 until width) {
                val p = band[dy * width + x]
                if (x > 0) horizontal[x] += edgeEnergy(left, p)
                if (top + dy > 0) vertical[top + dy] += edgeEnergy(previous[x], p)
                previous[x] = p
                left = p
            }
        }
    }
    return horizontal to vertical
}

private fun edgeEnergy(a: Int, b: Int): Double {
    if (a == b) return 0.0
    val alphaA = a ushr 24
    val alphaB = b ushr 24
    val delta = maxOf(
        abs((a and 255) - (b and 255)),
        abs(((a ushr 8) and 255) - ((b ushr 8) and 255)),
        abs(((a ushr 16) and 255) - ((b ushr 16) and 255))
    )
    // 全透明像素的隐藏 RGB 不应贡献边缘。
    val contrast = maxOf(abs(alphaA - alphaB), delta * minOf(alphaA, alphaB) / 255)
    return (contrast * contrast).toDouble()
}

private data class Peak(val strength: Double, val offset: Double)

/** 将边缘位置按候选周期折叠到单位圆上。合向量长度代表集中度，辐角给出边界偏移。 */
private fun DoubleArray.peak(count: Int): Peak? {
    if (count < 2 || count > size / 2) return null
    val angle = 2 * PI * count / size
    var re = 0.0
    var im = 0.0
    var total = 0.0
    var strongest = 0.0
    var first = size
    var last = 0
    for (i in indices) {
        val weight = this[i]
        if (weight == 0.0) continue
        first = minOf(first, i)
        last = i
        total += weight
        strongest = maxOf(strongest, weight)
        re += weight * cos(angle * i)
        im += weight * sin(angle * i)
    }
    // 单个轮廓或少数强边缘可在许多频率上产生假峰。
    // 主体周围留白较多时，过长的候选周期也会产生假峰，至少要横跨三个周期。
    if (total == 0.0 || total < 4 * strongest || (last - first) * count < 3 * size) return null
    val strength = hypot(re, im) / total
    if (strength < 0.60) return null
    return Peak(strength, atan2(im, re) / angle)
}
