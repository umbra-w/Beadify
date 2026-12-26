package com.perlerbeads.generator.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.perlerbeads.generator.ui.components.GridRenderer

internal class PreviewImage(val result: PatternResult, val bitmap: ImageBitmap)

@Composable
internal fun PreviewPanel(displayed: PreviewImage?, updating: Boolean, message: String?) {
    val height = (LocalConfiguration.current.screenHeightDp * 0.26f).dp.coerceIn(100.dp, 240.dp)
    var expanded by remember(displayed) { mutableStateOf(false) }
    Box(
        modifier = Modifier.fillMaxWidth().height(height).padding(horizontal = 16.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        when {
            message != null -> Text(message, color = MaterialTheme.colorScheme.error)
            displayed == null -> CircularProgressIndicator()
            else -> Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxSize()
            ) {
                val result = displayed.result
                val stats = result.stats
                val grid = result.grid
                PatternImage(
                    displayed.bitmap,
                    Modifier.weight(1.45f).fillMaxHeight().clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = !updating, onClickLabel = "放大预览") { expanded = true }
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (updating) "正在更新…" else "实时预览",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge
                    )
                    if (!updating) {
                        Text("${grid.n} × ${grid.m} 格", style = MaterialTheme.typography.titleMedium)
                        Text("${stats.counts.size} 色 · ${stats.totalCount} 粒", style = MaterialTheme.typography.bodyMedium)
                        if (height >= 120.dp) {
                            Text("预计难度 · ${result.estimate.label}", style = MaterialTheme.typography.labelMedium)
                        }
                        if (height >= 175.dp) {
                            ColorStrip(result)
                            TextButton(onClick = { expanded = true }) { Text("放大查看") }
                        }
                    }
                }
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    if (expanded && !updating && displayed != null) {
        Dialog(onDismissRequest = { expanded = false }) {
            Surface(shape = RoundedCornerShape(16.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PatternImage(
                        displayed.bitmap,
                        Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp * 0.57f).dp)
                    )
                    val estimate = displayed.result.estimate
                    Text("预计难度 · ${estimate.label}", style = MaterialTheme.typography.titleMedium)
                    Text("散豆 ${estimate.isolated} 颗 · 异色相邻 ${estimate.boundaries} 处",
                        style = MaterialTheme.typography.bodySmall)
                    Text("按粒数、色数、散豆和异色相邻数量估算",
                        style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { expanded = false }) { Text("关闭预览") }
                }
            }
        }
    }
}

@Composable
private fun PatternImage(bitmap: ImageBitmap, modifier: Modifier) {
    Image(
        bitmap, contentDescription = "拼豆图纸预览",
        filterQuality = FilterQuality.None,
        contentScale = ContentScale.Fit,
        modifier = modifier.clip(androidx.compose.ui.graphics.RectangleShape).background(Color(0xFFF4F1EE)).drawBehind {
            val tile = 9.dp.toPx()
            for (y in 0..(size.height / tile).toInt()) {
                for (x in (y % 2)..(size.width / tile).toInt() step 2) {
                    drawRect(Color(0xFFEAE6E2), Offset(x * tile, y * tile), Size(tile, tile))
                }
            }
        }
    )
}

@Composable
private fun ColorStrip(result: PatternResult) {
    val colors = remember(result) {
        result.stats.counts.entries.sortedByDescending { it.value }.map {
            Color(GridRenderer.parseHex(it.key)) to it.value
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).height(10.dp).clip(RoundedCornerShape(4.dp))) {
        for ((color, count) in colors) {
            Box(Modifier.fillMaxHeight().weight(count.toFloat()).background(color))
        }
    }
}
