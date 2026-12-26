package com.perlerbeads.generator.algorithm

import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.RgbColor
import com.perlerbeads.generator.model.transparentColorData
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** 蛇形 Floyd–Steinberg。只在平坦区域传递有限误差，保护轮廓和透明格。 */
internal fun quantizeEdgeAware(
    reps: Array<Array<RgbColor?>>,
    palette: List<PaletteColor>,
    strength: Double = 0.4,
    preserveSolidFills: Boolean = false
): Array<Array<MappedPixel>> {
    val width = reps.firstOrNull()?.size ?: 0
    val height = reps.size
    val samples = Array(height) { y -> Array(width) { x -> reps[y][x]?.let(ColorMath::rgbToOklab) } }
    val flat = Array(height) { y -> BooleanArray(width) { x -> samples[y][x] != null } }

    // 按原始代表色检测四邻边界，避免抖动生成的颜色反过来影响检测。
    for (y in reps.indices) for (x in 0 until width) {
        val lab = samples[y][x] ?: continue
        // 卡通的纯色块没有渐变需要恢复，扩散量化误差只会凭空增加杂点。
        if (preserveSolidFills && listOfNotNull(
                samples[y].getOrNull(x - 1), samples[y].getOrNull(x + 1),
                samples.getOrNull(y - 1)?.get(x), samples.getOrNull(y + 1)?.get(x)
            ).none { lab.distance(it) in 0.6..8.0 }) {
            flat[y][x] = false
        }
        val left = samples[y].getOrNull(x - 1)
        val above = samples.getOrNull(y - 1)?.get(x)
        if (left != null && lab.distance(left) > 8.0) {
            flat[y][x] = false
            flat[y][x - 1] = false
        }
        if (above != null && lab.distance(above) > 8.0) {
            flat[y][x] = false
            flat[y - 1][x] = false
        }
    }

    val labs = palette.map { ColorMath.rgbToOklab(it.rgb) }
    val pixels = palette.map { MappedPixel(it.key, it.hex) }
    val out = Array(height) { Array(width) { transparentColorData } }
    // 误差只需暂存当前行和下一行，每格三个通道。
    val errors = Array(2) { DoubleArray(width * 3) }
    for (y in reps.indices) {
        val direction = if (y % 2 == 0) 1 else -1
        val current = errors[y % 2]
        for (step in 0 until width) {
            val x = if (direction == 1) step else width - 1 - step
            val rep = reps[y][x] ?: continue
            val r = rep.r + current[x * 3]
            val g = rep.g + current[x * 3 + 1]
            val b = rep.b + current[x * 3 + 2]
            val target = ColorMath.rgbToOklab(
                r.roundToInt().coerceIn(0, 255),
                g.roundToInt().coerceIn(0, 255),
                b.roundToInt().coerceIn(0, 255)
            )
            val index = labs.indices.minBy { target.distanceSquared(labs[it]) }
            out[y][x] = pixels[index]
            if (!flat[y][x]) continue

            val bead = palette[index].rgb
            val er = ((r - bead.r) * strength).coerceIn(-12.0, 12.0)
            val eg = ((g - bead.g) * strength).coerceIn(-12.0, 12.0)
            val eb = ((b - bead.b) * strength).coerceIn(-12.0, 12.0)
            fun spread(nx: Int, ny: Int, weight: Double) {
                if (nx !in 0 until width || ny >= height || !flat[ny][nx]) return
                if (samples[y][x]!!.distance(samples[ny][nx]!!) > 13.0) return
                val row = errors[ny % 2]
                row[nx * 3] += er * weight
                row[nx * 3 + 1] += eg * weight
                row[nx * 3 + 2] += eb * weight
            }
            spread(x + direction, y, 7.0 / 16)
            spread(x - direction, y + 1, 3.0 / 16)
            spread(x, y + 1, 5.0 / 16)
            spread(x + direction, y + 1, 1.0 / 16)
        }
        current.fill(0.0)
    }
    return out
}

/** 从最近色匹配结果出发，仅让近似等价的豆色跟随原图中相近的邻格。 */
internal fun refineNeighborhood(
    reps: Array<Array<RgbColor?>>,
    grid: Array<Array<MappedPixel>>,
    palette: List<PaletteColor>
): Array<Array<MappedPixel>> {
    val height = reps.size
    val width = reps.firstOrNull()?.size ?: 0
    val out = Array(height) { grid[it].copyOf() }
    if (palette.size < 2 || width == 0) return out

    val pixels = palette.map { MappedPixel(it.key, it.hex) }
    val byPixel = pixels.withIndex().associate { it.value to it.index }
    val labs = palette.map { ColorMath.rgbToOklab(it.rgb) }
    val samples = Array(height) { arrayOfNulls<Oklab>(width) }
    val nearest = Array(height) { IntArray(width) }
    var squaredError = 0.0
    var visible = 0
    for (y in reps.indices) for (x in 0 until width) {
        val rgb = reps[y][x] ?: continue
        val idx = byPixel[grid[y][x]] ?: continue
        val target = ColorMath.rgbToOklab(rgb)
        samples[y][x] = target
        nearest[y][x] = idx
        squaredError += target.distanceSquared(labs[idx])
        visible++
    }
    if (visible == 0) return out

    val beta = 0.35 * (squaredError / visible).coerceAtLeast(1e-6)
    val assigned = Array(height) { nearest[it].copyOf() }
    val support = DoubleArray(palette.size)
    // 除原最近色外，只有邻格正在使用的色号才可能降低代价。
    val candidates = IntArray(9)
    repeat(3) { pass ->
        var changed = false
        for (step in 0 until width * height) {
            val pos = if (pass % 2 == 0) step else width * height - 1 - step
            val y = pos / width
            val x = pos % width
            val target = samples[y][x] ?: continue
            val original = nearest[y][x]
            candidates[0] = original
            var count = 1
            for (ny in maxOf(0, y - 1)..minOf(height - 1, y + 1)) {
                for (nx in maxOf(0, x - 1)..minOf(width - 1, x + 1)) {
                    if (nx == x && ny == y) continue
                    val neighbor = samples[ny][nx] ?: continue
                    val distance = sqrt(target.distanceSquared(neighbor))
                    if (distance >= 0.10) continue
                    val index = assigned[ny][nx]
                    if (support[index] == 0.0 && index != original) candidates[count++] = index
                    val weight = if (nx == x || ny == y) 1.0 else 0.7
                    support[index] += weight * ((0.10 - distance) / 0.06).coerceAtMost(1.0)
                }
            }
            val limit = sqrt(target.distanceSquared(labs[original])) + 0.03
            var winner = assigned[y][x]
            var best = target.distanceSquared(labs[winner]) - beta * support[winner]
            // 按色板顺序打破同分，保证重复生成的图纸一致。
            candidates.sort(0, count)
            for (i in 0 until count) {
                val index = candidates[i]
                val error = target.distanceSquared(labs[index])
                val cost = error - beta * support[index]
                support[index] = 0.0
                if (error <= limit * limit && cost < best - 1e-9) {
                    winner = index
                    best = cost
                }
            }
            if (winner != assigned[y][x]) {
                assigned[y][x] = winner
                out[y][x] = pixels[winner]
                changed = true
            }
        }
        if (!changed) return out
    }
    return out
}
