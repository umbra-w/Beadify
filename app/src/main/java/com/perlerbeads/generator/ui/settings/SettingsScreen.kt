package com.perlerbeads.generator.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.perlerbeads.generator.model.GridShape
import com.perlerbeads.generator.model.PixelationMode
import com.perlerbeads.generator.model.ColorSystem
import com.perlerbeads.generator.navigation.Screen
import com.perlerbeads.generator.ui.editor.AppViewModel
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import kotlin.math.roundToInt

/** 色板管理是设置页的子流程，返回时继续使用当前图片的未提交参数。 */
data class PixelationDraft(
    val granularity: Int,
    val mode: PixelationMode,
    val gridShape: GridShape,
    val dithering: Boolean,
    val maxColors: Int,
    val similarityThreshold: Int,
    val cleanupIslands: Boolean,
    val circleOffsetX: Float,
    val circleOffsetY: Float
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: AppViewModel) {
    val draft = vm.settingsDraft
    var granularity by remember { mutableIntStateOf((draft?.granularity ?: vm.settings.granularity).coerceIn(20, 200)) }
    var mode by remember { mutableStateOf(draft?.mode ?: vm.settings.mode) }
    var gridShape by remember { mutableStateOf(draft?.gridShape ?: vm.settings.gridShape) }
    var dithering by remember { mutableStateOf(draft?.dithering ?: vm.settings.dithering) }
    var maxColors by remember { mutableIntStateOf(draft?.maxColors ?: vm.settings.maxColors) }
    var similarityThreshold by remember { mutableIntStateOf(draft?.similarityThreshold ?: vm.settings.similarityThreshold) }
    var cleanupIslands by remember { mutableStateOf(draft?.cleanupIslands ?: vm.settings.cleanupIslands) }
    var circleOffsetX by remember { mutableFloatStateOf(draft?.circleOffsetX ?: vm.settings.circleOffsetX) }
    var circleOffsetY by remember { mutableFloatStateOf(draft?.circleOffsetY ?: vm.settings.circleOffsetY) }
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
            }
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            // 粒度
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "横向格子数量：$granularity",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { granularity-- }, enabled = !vm.processing && granularity > 20) {
                    Icon(Icons.Filled.Remove, contentDescription = "减少一格")
                }
                IconButton(onClick = { granularity++ }, enabled = !vm.processing && granularity < 200) {
                    Icon(Icons.Filled.Add, contentDescription = "增加一格")
                }
            }
            Slider(
                enabled = !vm.processing,
                value = granularity.toFloat(),
                onValueChange = { granularity = it.roundToInt() },
                valueRange = 20f..200f
            )

            Spacer(Modifier.height(16.dp))

            // 模式
            Text("像素化模式", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    enabled = !vm.processing,
                    selected = mode == PixelationMode.DOMINANT,
                    onClick = { mode = PixelationMode.DOMINANT },
                    label = { Text("卡通（主色）") }
                )
                FilterChip(
                    enabled = !vm.processing,
                    selected = mode == PixelationMode.AVERAGE,
                    onClick = { mode = PixelationMode.AVERAGE },
                    label = { Text("真实（平均）") }
                )
            }

            Spacer(Modifier.height(16.dp))

            // 抖动过渡
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("抖动过渡", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "适合部分照片渐变，可能增加单颗杂色。卡通图建议关闭。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(enabled = !vm.processing, checked = dithering, onCheckedChange = { dithering = it })
            }

            Spacer(Modifier.height(16.dp))

            // 受控色数限制 (Max Colors)
            Text("色数控制 (Max Colors)", style = MaterialTheme.typography.titleMedium)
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
                        onClick = { maxColors = limit },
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
                onValueChange = { similarityThreshold = it.roundToInt() },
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
                Switch(enabled = !vm.processing, checked = cleanupIslands, onCheckedChange = { cleanupIslands = it })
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
                    onClick = { gridShape = GridShape.SQUARE },
                    label = { Text("方形") }
                )
                FilterChip(
                    enabled = !vm.processing,
                    selected = gridShape == GridShape.CIRCLE,
                    onClick = { gridShape = GridShape.CIRCLE },
                    label = { Text("圆形") }
                )
            }

            // 圆形模式下显示圆板覆盖范围控制：
            // 横图只有左右位置有意义，竖图只有上下位置有意义，接近正方形时无需调整
            if (gridShape == GridShape.CIRCLE) {
                Spacer(Modifier.height(12.dp))
                Text("圆形画板覆盖范围", style = MaterialTheme.typography.titleMedium)
                Text(
                    "生成图纸后可双指缩放/拖动取位，拖动圆环边缘调整圆板大小",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val imgAspect = vm.bitmap?.let { it.height.toFloat() / it.width.toFloat() } ?: 1f
                if (imgAspect > 1.05f) {
                    Text(
                        "图案比圆形画板高，选择圆板圈住图案的哪一段：${describeCircleOffset(circleOffsetY, true)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(enabled = !vm.processing, value = circleOffsetY, onValueChange = { circleOffsetY = it }, valueRange = 0f..1f)
                } else if (imgAspect < 0.95f) {
                    Text(
                        "图案比圆形画板宽，选择圆板圈住图案的哪一段：${describeCircleOffset(circleOffsetX, false)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(enabled = !vm.processing, value = circleOffsetX, onValueChange = { circleOffsetX = it }, valueRange = 0f..1f)
                } else {
                    Text(
                        "图案接近正方形，圆板可完整覆盖，无需调整",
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
                        vm.settingsDraft = PixelationDraft(
                            granularity, mode, gridShape, dithering, maxColors,
                            similarityThreshold, cleanupIslands, circleOffsetX, circleOffsetY
                        )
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

            // 生成按钮
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
                Button(
                    enabled = !vm.processing && vm.activePalette.isNotEmpty(),
                    onClick = {
                        vm.settingsDraft = null
                        vm.settings.granularity = granularity
                        vm.settings.mode = mode
                        vm.settings.gridShape = gridShape
                        vm.settings.dithering = dithering
                        vm.settings.maxColors = maxColors
                        vm.settings.similarityThreshold = similarityThreshold
                        vm.settings.cleanupIslands = cleanupIslands
                        vm.settings.circleOffsetX = circleOffsetX
                        vm.settings.circleOffsetY = circleOffsetY
                        vm.generate()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                ) {
                    Text("生成图纸", style = MaterialTheme.typography.titleMedium)
                }
            }

            if (vm.processing) {
                Spacer(Modifier.height(16.dp))
                Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxWidth()) {
                    CircularProgressIndicator()
                }
            }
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
