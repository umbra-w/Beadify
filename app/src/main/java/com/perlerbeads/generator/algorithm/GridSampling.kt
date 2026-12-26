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
    val perceptual = mode == PixelationMode.AVERAGE
    var lastPixel = 0
    var lastLab = Oklab(0.0, 0.0, 0.0)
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
            var channel1 = 0.0
            var channel2 = 0.0
            var channel3 = 0.0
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
                    if (perceptual) {
                        // 真实模式在选色所用的感知空间求质心。连续同色的源像素只转换一次。
                        if (pixel != lastPixel) {
                            lastPixel = pixel
                            lastLab = ColorMath.sampleOklab(r, g, b)
                        }
                        channel1 += lastLab.l * weight
                        channel2 += lastLab.a * weight
                        channel3 += lastLab.b * weight
                    } else if (histogram == null) {
                        channel1 += r * weight
                        channel2 += g * weight
                        channel3 += b * weight
                    } else {
                        val central = x == (left + width / 2) / cols && y == (top + height / 2) / rows
                        val edges = (if (x == left / cols) 1 else 0) or
                            (if (x == (right - 1) / cols) 2 else 0) or
                            (if (y == firstY) 4 else 0) or (if (y == lastY) 8 else 0)
                        histogram.add(r, g, b, weight, central, edges)
                    }
                }
            }
            // 半格以下先留空。若确有实色像素，允许相邻格证明它是一条透明底细线。
            val visible = opacity >= area * 0.5
            val candidate = visible || (maxAlpha >= 128 && opacity >= area * minStroke)
            val color = when {
                histogram != null -> histogram.finish(candidate, opacity, strokes[row], col, minStroke)
                !candidate -> null
                perceptual -> ColorMath.oklabToRgb(Oklab(channel1 / opacity, channel2 / opacity, channel3 / opacity))
                else -> RgbColor(
                    (channel1 / opacity).roundToInt(),
                    (channel2 / opacity).roundToInt(),
                    (channel3 / opacity).roundToInt()
                )
            }
            if (!visible && color != null) strokes[row][col] = Stroke(color, opacity / area, onTransparent = true)
            if (visible) color else null
        }
    }
    preserveStrokes(samples, strokes, minStroke)
    return samples
}

private fun similar(a: RgbColor, b: RgbColor) =
    abs(a.r - b.r) + abs(a.g - b.g) + abs(a.b - b.b) <= 75

private data class Stroke(
    val color: RgbColor,
    val coverage: Double,
    val onTransparent: Boolean = false,
    val span: Int = 0
)

/** 沿线检查同色支撑，横跨线宽只取覆盖率峰值，避免跨格线条变成双线。 */
private fun preserveStrokes(
    samples: Array<Array<RgbColor?>>,
    strokes: Array<Array<Stroke?>>,
    minStroke: Double
) {
    // 只在原始采样上判断贴格边的候选是否是相邻实色背景的延伸。
    for (y in strokes.indices) for (x in strokes[y].indices) {
        val stroke = strokes[y][x] ?: continue
        if (stroke.span == 0 || stroke.span == 15) continue
        val dx = if (stroke.span == 12) 1 else 0
        val dy = 1 - dx
        if (samples.getOrNull(y - dy)?.getOrNull(x - dx) == stroke.color ||
            samples.getOrNull(y + dy)?.getOrNull(x + dx) == stroke.color) {
            strokes[y][x] = samples[y][x]?.let { Stroke(it, 1.0 - stroke.coverage) }
        }
    }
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
                if (other == null || !similar(stroke.color, other.color)) return 0.0
                if (stroke.span != 0 && other.span != 0 && stroke.span != other.span) return 0.0
                return other.coverage
            }

            fun supports(nx: Int, ny: Int): Boolean {
                val other = strokes.getOrNull(ny)?.getOrNull(nx) ?: return false
                return similar(stroke.color, other.color)
            }

            fun continuous(before: Boolean, after: Boolean, edge: Boolean) =
                if (stroke.onTransparent || stroke.span == 3 || stroke.span == 12 || edge) before || after else before && after

            val vertical = stroke.span != 3 && w > coverage(x - 1, y) && w >= coverage(x + 1, y) &&
                continuous(
                    (x - 1..x + 1).any { supports(it, y - 1) },
                    (x - 1..x + 1).any { supports(it, y + 1) },
                    y == 0 || y == strokes.lastIndex
                )
            val horizontal = stroke.span != 12 && w > coverage(x, y - 1) && w >= coverage(x, y + 1) &&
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
    private val borders = IntArray(weights.size)
    private val touched = IntArray(weights.size)
    private var size = 0
    private var center = -1
    private var shiftedCenter = -1

    fun add(r: Int, g: Int, b: Int, weight: Double, central: Boolean, edges: Int) {
        val bin = (r / 32 * 8 + g / 32) * 8 + b / 32
        val shifted = 512 + ((r + 16) / 32 * 9 + (g + 16) / 32) * 9 + (b + 16) / 32
        if (central) {
            center = bin
            shiftedCenter = shifted
        }
        borders[bin] = borders[bin] or edges
        borders[shifted] = borders[shifted] or edges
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
            val light = luma(result)
            var strongest = 0.0
            for (i in 0 until size) {
                val bin = touched[i]
                if (bin == best || weights[bin] < opacity * minOf(0.05, minStroke) ||
                    weights[bin] <= strongest) continue
                // 两个低位表示左右边界，两个高位表示上下边界。交点同时贯穿两轴。
                val edges = borders[bin]
                val crosses = ((edges and 3) == 3 || (edges and 12) == 12) &&
                    weights[bin] <= opacity * 0.30 && weights[best] >= opacity * 0.65
                if (!crosses && light <= 90) continue
                val ink = color(bin)
                val darkOutline = light > 90 && luma(ink) <= minOf(90, light - 65)
                if (darkOutline || (crosses && contrasts(ink, result))) {
                    strongest = weights[bin]
                    val span = when {
                        darkOutline -> 0
                        edges == 15 -> 15
                        (edges and 3) == 3 -> 3
                        else -> 12
                    }
                    strokes[col] = Stroke(ink, strongest / opacity, span = span)
                }
            }
            if (strongest == 0.0 && light <= 90) strokes[col] = Stroke(result, weights[best] / opacity)

            // 格心完全被包围的小色块可能是眼睛或高光。边界插值和散点仍由主色吸收。
            if (center >= 0) {
                val mid = if (weights[center] >= weights[shiftedCenter]) center else shiftedCenter
                if (mid != best) {
                    val ink = color(mid)
                    val accent = borders[mid] == 0 && weights[mid] >= opacity * 0.12 && contrasts(ink, result)
                    if (accent || (weights[mid] >= opacity * 0.25 &&
                        (light - luma(ink) >= 80 || weights[mid] == weights[best]))) {
                        result = ink
                        if (accent) strokes[col] = Stroke(ink, weights[mid] / opacity)
                    }
                }
            }
        }
        for (i in 0 until size) {
            val bin = touched[i]
            borders[bin] = 0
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

    private fun contrasts(a: RgbColor, b: RgbColor) =
        maxOf(abs(a.r - b.r), abs(a.g - b.g), abs(a.b - b.b)) >= 130

    private fun luma(c: RgbColor) = (c.r * 299 + c.g * 587 + c.b * 114) / 1000
}
