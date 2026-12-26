package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.model.RgbColor
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 每次只读取一行拼豆覆盖的像素带。横纵坐标分别放大 cols、rows 倍，
 * 用整数求交，跨格像素按实际覆盖面积分摊，避免边缘重复计票。
 */
internal fun sampleGrid(
    width: Int,
    height: Int,
    cols: Int,
    rows: Int,
    mode: PixelationMode,
    readBand: (top: Int, lines: Int, buffer: IntArray) -> Unit
): Array<Array<RgbColor?>> {
    val band = IntArray(width * minOf(height, (height + rows - 1) / rows + 1))
    val histogram = if (mode == PixelationMode.DOMINANT) DominantColors() else null
    val strokes = Array(rows) { arrayOfNulls<Stroke>(cols) }
    val area = 255.0 * width * height
    // 大倍率缩图时，一条横跨整格的单像素线也可能只占几个百分点。
    val minStroke = minOf(0.07, 0.75 * cols / width, 0.75 * rows / height)
    val samples = Array(rows) { row ->
        val top = row * height
        val bottom = top + height
        val firstY = top / rows
        val lastY = (bottom - 1) / rows
        readBand(firstY, lastY - firstY + 1, band)
        Array<RgbColor?>(cols) { col ->
            val left = col * width
            val right = left + width
            var opacity = 0.0
            var maxAlpha = 0
            var red = 0.0
            var green = 0.0
            var blue = 0.0
            for (y in firstY..lastY) {
                val dy = minOf(bottom, (y + 1) * rows) - maxOf(top, y * rows)
                for (x in left / cols..(right - 1) / cols) {
                    val pixel = band[(y - firstY) * width + x]
                    val alpha = pixel ushr 24
                    if (alpha == 0) continue
                    val dx = minOf(right, (x + 1) * cols) - maxOf(left, x * cols)
                    val weight = alpha.toDouble() * dx * dy
                    val r = (pixel ushr 16) and 255
                    val g = (pixel ushr 8) and 255
                    val b = pixel and 255
                    opacity += weight
                    maxAlpha = maxOf(maxAlpha, alpha)
                    if (histogram == null) {
                        red += r * weight
                        green += g * weight
                        blue += b * weight
                    } else {
                        val central = x == (left + width / 2) / cols && y == (top + height / 2) / rows
                        histogram.add(r, g, b, weight, central)
                    }
                }
            }
            // 半格以下先留空。若确有实色像素，允许相邻格证明它是一条透明底细线。
            val visible = opacity >= area * 0.5
            val candidate = visible || (maxAlpha >= 128 && opacity >= area * minStroke)
            val color = when {
                histogram != null -> histogram.finish(candidate, opacity, strokes[row], col, minStroke)
                !candidate -> null
                else -> RgbColor(
                    (red / opacity).roundToInt(),
                    (green / opacity).roundToInt(),
                    (blue / opacity).roundToInt()
                )
            }
            if (!visible && color != null) strokes[row][col] = Stroke(color, opacity / area, onTransparent = true)
            if (visible) color else null
        }
    }
    preserveStrokes(samples, strokes, minStroke)
    return samples
}

private data class Stroke(val color: RgbColor, val coverage: Double, val onTransparent: Boolean = false)

/** 沿线检查同色支撑，横跨线宽只取覆盖率峰值，避免跨格线条变成双线。 */
private fun preserveStrokes(
    samples: Array<Array<RgbColor?>>,
    strokes: Array<Array<Stroke?>>,
    minStroke: Double
) {
    for (y in strokes.indices) {
        for (x in strokes[y].indices) {
            val stroke = strokes[y][x] ?: continue
            val w = stroke.coverage
            if (samples[y][x] == stroke.color || w < minStroke) continue

            fun coverage(nx: Int, ny: Int): Double {
                val other = strokes.getOrNull(ny)?.getOrNull(nx)
                // 透明边缘紧贴实色区域时不再向外扩张。
                if (stroke.onTransparent && other?.onTransparent != true &&
                    samples.getOrNull(ny)?.getOrNull(nx) != null) return 1.0
                return other?.coverage ?: 0.0
            }

            fun supports(nx: Int, ny: Int): Boolean {
                val other = strokes.getOrNull(ny)?.getOrNull(nx) ?: return false
                val a = other.color
                val b = stroke.color
                return abs(a.r - b.r) + abs(a.g - b.g) + abs(a.b - b.b) <= 75
            }

            fun continuous(before: Boolean, after: Boolean, edge: Boolean) =
                if (stroke.onTransparent || edge) before || after else before && after

            val vertical = w > coverage(x - 1, y) && w >= coverage(x + 1, y) &&
                continuous(
                    (x - 1..x + 1).any { supports(it, y - 1) },
                    (x - 1..x + 1).any { supports(it, y + 1) },
                    y == 0 || y == strokes.lastIndex
                )
            val horizontal = w > coverage(x, y - 1) && w >= coverage(x, y + 1) &&
                continuous(
                    (y - 1..y + 1).any { supports(x - 1, it) },
                    (y - 1..y + 1).any { supports(x + 1, it) },
                    x == 0 || x == strokes[y].lastIndex
                )
            if (vertical || horizontal) samples[y][x] = stroke.color
        }
    }
}

/** 两组错开半档的直方图，让跨分箱边界的近似色也能一起投票。输出仍是原像素加权均值。 */
private class DominantColors {
    private val weights = DoubleArray(512 + 729)
    private val red = DoubleArray(weights.size)
    private val green = DoubleArray(weights.size)
    private val blue = DoubleArray(weights.size)
    private val touched = IntArray(weights.size)
    private var size = 0
    private var center = -1
    private var shiftedCenter = -1

    fun add(r: Int, g: Int, b: Int, weight: Double, central: Boolean) {
        val bin = (r / 32 * 8 + g / 32) * 8 + b / 32
        val shifted = 512 + ((r + 16) / 32 * 9 + (g + 16) / 32) * 9 + (b + 16) / 32
        if (central) {
            center = bin
            shiftedCenter = shifted
        }
        vote(bin, r, g, b, weight)
        vote(shifted, r, g, b, weight)
    }

    private fun vote(bin: Int, r: Int, g: Int, b: Int, weight: Double) {
        if (weights[bin] == 0.0) touched[size++] = bin
        weights[bin] += weight
        red[bin] += r * weight
        green[bin] += g * weight
        blue[bin] += b * weight
    }

    private fun color(bin: Int) = RgbColor(
        (red[bin] / weights[bin]).roundToInt(),
        (green[bin] / weights[bin]).roundToInt(),
        (blue[bin] / weights[bin]).roundToInt()
    )

    fun finish(visible: Boolean, opacity: Double, strokes: Array<Stroke?>, col: Int, minStroke: Double): RgbColor? {
        var result: RgbColor? = null
        if (visible) {
            var best = touched[0]
            for (i in 1 until size) {
                val bin = touched[i]
                if (weights[bin] > weights[best] ||
                    (weights[bin] == weights[best] && bin < best)) best = bin
            }
            result = color(best)
            // 深色实块只作为相邻笔画的支撑点。亮底的较弱线段可为邻格提供支撑。
            val light = luma(result)
            if (light <= 90) {
                strokes[col] = Stroke(result, weights[best] / opacity)
            } else {
                var strongest = 0.0
                for (i in 0 until size) {
                    val bin = touched[i]
                    if (weights[bin] < opacity * minOf(0.05, minStroke) || weights[bin] <= strongest) continue
                    val ink = color(bin)
                    if (luma(ink) <= minOf(90, light - 65)) {
                        strongest = weights[bin]
                        strokes[col] = Stroke(ink, strongest / opacity)
                    }
                }
            }
            // 格心的深色笔画占到四分之一格时保留，零星深色像素仍由主色吸收。
            if (center >= 0) {
                val mid = if (weights[center] >= weights[shiftedCenter]) center else shiftedCenter
                if (mid != best && weights[mid] >= opacity * 0.25) {
                    val ink = color(mid)
                    if (luma(result) - luma(ink) >= 80 || weights[mid] == weights[best]) result = ink
                }
            }
        }
        for (i in 0 until size) {
            val bin = touched[i]
            weights[bin] = 0.0
            red[bin] = 0.0
            green[bin] = 0.0
            blue[bin] = 0.0
        }
        size = 0
        center = -1
        shiftedCenter = -1
        return result
    }

    private fun luma(c: RgbColor) = (c.r * 299 + c.g * 587 + c.b * 114) / 1000
}
