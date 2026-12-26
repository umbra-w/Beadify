package com.perlerbeads.generator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.perlerbeads.generator.algorithm.detectPixelWidth
import com.perlerbeads.generator.model.ColorSystem
import com.perlerbeads.generator.model.GridShape
import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.navigation.Screen
import com.perlerbeads.generator.ui.editor.AppViewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// 快速拖动时最多只运行一次量化，取消的请求不会在后台堆积。
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private val previewDispatcher = Dispatchers.Default.limitedParallelism(1)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val source = vm.bitmap ?: return
    val initial = remember(source) { PixelationDraft.from(vm.settings) }
    val draft = vm.settingsDraft ?: initial
    val (granularity, mode, gridShape, dithering, maxColors, similarityThreshold,
        cleanupIslands, circleOffsetX, circleOffsetY) = draft
    val request = PatternRequest(source, vm.activePalette, draft)
    var displayed by remember(source) { mutableStateOf<PreviewImage?>(null) }
    var error by remember(request) { mutableStateOf<String?>(null) }
    val ready = displayed?.result?.takeIf { it.request == request }
    LaunchedEffect(request) {
        if (request.palette.isEmpty()) {
            displayed = null
            return@LaunchedEffect
        }
        if (ready != null) return@LaunchedEffect
        if (displayed != null) delay(150)
        val previous = displayed?.result
        try {
            displayed = withContext(previewDispatcher) {
                val result = request.render(previous)
                PreviewImage(result, result.thumbnail().asImageBitmap())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            displayed = null
            error = e.message ?: "预览失败，请调整参数"
        }
    }
    var suggestedWidth by remember(source) { mutableStateOf<Int?>(null) }
    var analyzed by remember(source) { mutableStateOf(false) }
    if (mode == PixelationMode.PIXEL_ART && !analyzed) {
        LaunchedEffect(source) {
            suggestedWidth = withContext(Dispatchers.Default) {
                detectPixelWidth(source.width, source.height) { top, lines, buffer ->
                    source.getPixels(buffer, 0, source.width, 0, top, source.width, lines)
                }
            }
            analyzed = true
        }
    }
    var onlyInStock by remember { mutableStateOf(vm.settings.onlyInStockGeneration) }
    var colorSystem by remember { mutableStateOf(vm.settings.colorSystem) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = { Text("像素化设置") },
            navigationIcon = {
                TextButton(onClick = { vm.goBack() }) { Text("返回") }
            },
            actions = {
                Button(
                    onClick = { ready?.let { vm.generate(it) } },
                    enabled = !vm.processing && ready != null,
                    modifier = Modifier.padding(end = 12.dp)
                ) { Text("生成图纸") }
            }
        )
        PreviewPanel(
            displayed = displayed,
            updating = ready == null,
            message = if (request.palette.isEmpty()) "无可用豆色，请检查色板和库存" else error
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Text("生成模式", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val modes = listOf(
                    PixelationMode.DETAIL to "精细还原",
                    PixelationMode.EASY to "易拼模式",
                    PixelationMode.PIXEL_ART to "像素画还原",
                    PixelationMode.DOMINANT to "卡通（主色）",
                    PixelationMode.AVERAGE to "真实（平均）"
                )
                modes.forEach { (option, label) ->
                    FilterChip(
                        enabled = !vm.processing,
                        selected = mode == option,
                        onClick = { vm.settingsDraft = draft.copy(mode = option) },
                        label = { Text(label) }
                    )
                }
            }
            Text(
                when (mode) {
                    PixelationMode.DETAIL -> "适合照片。只在平缓的区域轻微抖动，保留明暗层次和轮廓。"
                    PixelationMode.EASY -> "让相近的颜色连成片，减少零散单颗。想再简化，可开启自动清理。"
                    PixelationMode.PIXEL_ART -> "按格心取色，避开模糊边缘。规则放大的像素画建议使用整图。"
                    PixelationMode.DOMINANT -> "保留大色块、细线和高光，适合卡通和插画。"
                    PixelationMode.AVERAGE -> "按人眼感知混合颜色，限色时优先降低全图色差，适合照片。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(8.dp))
            // 粒度
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "横向格子数量：$granularity",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { vm.settingsDraft = draft.copy(granularity = granularity - 1) }, enabled = !vm.processing && granularity > 20) {
                    Icon(Icons.Filled.Remove, contentDescription = "减少一格")
                }
                IconButton(onClick = { vm.settingsDraft = draft.copy(granularity = granularity + 1) }, enabled = !vm.processing && granularity < 200) {
                    Icon(Icons.Filled.Add, contentDescription = "增加一格")
                }
            }
            Slider(
                enabled = !vm.processing,
                value = granularity.toFloat(),
                onValueChange = { vm.settingsDraft = draft.copy(granularity = it.roundToInt()) },
                valueRange = 20f..200f
            )

            if (mode == PixelationMode.PIXEL_ART) {
                val width = suggestedWidth
                if (width != null && width != granularity) {
                    OutlinedButton(
                        onClick = { vm.settingsDraft = draft.copy(granularity = width) },
                        enabled = !vm.processing
                    ) { Text("采用检测到的 $width 格") }
                } else {
                    Text(
                        when {
                            !analyzed -> "正在检测原图网格…"
                            width == null -> "未检测到稳定的网格，可手动调节宽度。"
                            else -> "已匹配原图网格宽度"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (mode.classicDithering) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("抖动过渡", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "适合部分照片渐变，可能增加单颗杂色。卡通图建议关闭。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        enabled = !vm.processing, checked = dithering,
                        onCheckedChange = { vm.settingsDraft = draft.copy(dithering = it) }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 受控色数限制 (Max Colors)
            Text("色数上限", style = MaterialTheme.typography.titleMedium)
            Text(
                "限制图纸使用的最大颜色数量，精简配料成本，突出画面主体",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val limits = listOf(
                    0 to "不限制",
                    16 to "16 色",
                    24 to "24 色",
                    32 to "32 色",
                    48 to "48 色"
                )
                limits.forEach { (limit, label) ->
                    FilterChip(
                        enabled = !vm.processing,
                        selected = maxColors == limit,
                        onClick = { vm.settingsDraft = draft.copy(maxColors = limit) },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 相似颜色合并 (Similarity Threshold)
            val stVal = similarityThreshold
            val stDesc = when {
                stVal == 0 -> "0（关闭）"
                stVal <= 5 -> "$stVal（轻度合并）"
                stVal < 15 -> "$stVal（适度合并）"
                else -> "$stVal（强力合并）"
            }
            Text("相似颜色合并：$stDesc", style = MaterialTheme.typography.titleMedium)
            Text(
                "限色后再合并近色。照片建议从 0 或 5 开始，数值越高越容易丢失明暗层次。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Slider(
                enabled = !vm.processing,
                value = similarityThreshold.toFloat(),
                onValueChange = { vm.settingsDraft = draft.copy(similarityThreshold = it.roundToInt()) },
                valueRange = 0f..60f,
                steps = 11
            )

            Spacer(Modifier.height(16.dp))

            // 孤立噪点自动清理 (Island Cleanup)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("自动清理孤立飞点", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "合并 1～2 格的近色杂点，保留反差明显的眼睛和高光。编辑页可手动加强清理。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(enabled = !vm.processing, checked = cleanupIslands, onCheckedChange = { vm.settingsDraft = draft.copy(cleanupIslands = it) })
            }

            Spacer(Modifier.height(16.dp))

            // 画板形状
            Text("画板形状", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    enabled = !vm.processing,
                    selected = gridShape == GridShape.SQUARE,
                    onClick = { vm.settingsDraft = draft.copy(gridShape = GridShape.SQUARE) },
                    label = { Text("方形") }
                )
                FilterChip(
                    enabled = !vm.processing,
                    selected = gridShape == GridShape.CIRCLE,
                    onClick = { vm.settingsDraft = draft.copy(gridShape = GridShape.CIRCLE) },
                    label = { Text("圆形") }
                )
            }

            // 圆形模式下显示圆板覆盖范围控制：
            // 横图只有左右位置有意义，竖图只有上下位置有意义，行列数相等时无需调整
            if (gridShape == GridShape.CIRCLE) {
                Spacer(Modifier.height(12.dp))
                Text("圆形画板覆盖范围", style = MaterialTheme.typography.titleMedium)
                Text(
                    "生成图纸后可双指缩放/拖动取位，拖动圆环边缘调整圆板大小",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (request.rows > granularity) {
                    Text(
                        "图案比圆形画板高，选择圆板圈住图案的哪一段：${describeCircleOffset(circleOffsetY, true)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(enabled = !vm.processing, value = circleOffsetY, onValueChange = { vm.settingsDraft = draft.copy(circleOffsetY = it) }, valueRange = 0f..1f)
                } else if (request.rows < granularity) {
                    Text(
                        "图案比圆形画板宽，选择圆板圈住图案的哪一段：${describeCircleOffset(circleOffsetX, false)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(enabled = !vm.processing, value = circleOffsetX, onValueChange = { vm.settingsDraft = draft.copy(circleOffsetX = it) }, valueRange = 0f..1f)
                } else {
                    Text(
                        "圆板居中取景，预览和用量只包含圆内的格子。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // 拼豆品牌与色板
            Text("拼豆品牌与色卡", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.perlerbeads.generator.model.BeadBrand.entries.forEach { brand ->
                    FilterChip(
                        enabled = !vm.processing,
                        selected = vm.currentBrand == brand,
                        onClick = { vm.setBeadBrand(brand) },
                        label = { Text(brand.displayName) }
                    )
                }
            }

            // 若选国内通用，则显示店家色号系统
            if (vm.currentBrand == com.perlerbeads.generator.model.BeadBrand.MARD) {
                Spacer(Modifier.height(12.dp))
                Text("色号系统", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ColorSystem.entries.forEach { cs ->
                        FilterChip(
                            enabled = !vm.processing,
                            selected = colorSystem == cs,
                            onClick = {
                                colorSystem = cs
                                vm.setColorSystem(cs)
                            },
                            label = { Text(cs.key) }
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // 豆仓库存约束
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("只用豆仓库存颜色生成", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "只从已启用且标记为有库存的颜色中选色",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    enabled = !vm.processing,
                    checked = onlyInStock,
                    onCheckedChange = {
                        onlyInStock = it
                        vm.settings.onlyInStockGeneration = it
                        vm.refreshActivePalette()
                    }
                )
            }

            Spacer(Modifier.height(16.dp))

            // 当前色板概览
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "当前色板：${vm.activePalette.size} 色",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    enabled = !vm.processing,
                    onClick = {
                        vm.navigate(Screen.Palette)
                    }
                ) {
                    Text("管理色板与豆仓")
                }
            }

            if (vm.activePalette.isEmpty()) {
                Text(
                    if (onlyInStock) "没有可用库存色，请检查已启用的颜色和豆仓库存。"
                    else "色板为空，请至少启用一种颜色。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

/**
 * 把圆板覆盖位置的 0..1 滑块值转成用户能读懂的描述。
 * @param vertical 竖图（上下取景）用「顶部/底部」，横图（左右取景）用「左侧/右侧」。
 */
private fun describeCircleOffset(v: Float, vertical: Boolean): String {
    val pct = (v * 100).toInt()
    val pos = when {
        v < 0.2f -> if (vertical) "最顶部" else "最左侧"
        v < 0.4f -> if (vertical) "偏上" else "偏左"
        v < 0.6f -> "居中"
        v < 0.8f -> if (vertical) "偏下" else "偏右"
        else -> if (vertical) "最底部" else "最右侧"
    }
    return "$pos（$pct%）"
}
