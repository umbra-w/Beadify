package com.perlerbeads.generator.ui.editor

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.perlerbeads.generator.algorithm.ColorStats
import com.perlerbeads.generator.algorithm.autoRemoveBackground
import com.perlerbeads.generator.algorithm.BoardSlice
import com.perlerbeads.generator.algorithm.IslandCleanup
import com.perlerbeads.generator.algorithm.boardCount
import com.perlerbeads.generator.algorithm.boardProgressKey
import com.perlerbeads.generator.algorithm.gridContentKey
import com.perlerbeads.generator.algorithm.isBoardComplete
import com.perlerbeads.generator.algorithm.sliceBoards
import com.perlerbeads.generator.algorithm.sliceValidCellIndices
import com.perlerbeads.generator.algorithm.toggleCellCompletion
import com.perlerbeads.generator.algorithm.toggleColorCompletionOnSlice
import com.perlerbeads.generator.algorithm.toggleSliceCompletion
import com.perlerbeads.generator.algorithm.updateCompletedBoards
import com.perlerbeads.generator.algorithm.excludeColor
import com.perlerbeads.generator.algorithm.floodFillErase
import com.perlerbeads.generator.algorithm.hexToRgb
import com.perlerbeads.generator.algorithm.paintSinglePixel
import com.perlerbeads.generator.algorithm.recalculateColorStats
import com.perlerbeads.generator.algorithm.remapGridToNearestPalette
import com.perlerbeads.generator.algorithm.replaceColor
import com.perlerbeads.generator.data.PaletteRepository
import com.perlerbeads.generator.data.ProjectStore
import com.perlerbeads.generator.data.SavedProject
import com.perlerbeads.generator.data.SettingsStore
import com.perlerbeads.generator.export.ColorStatRow
import com.perlerbeads.generator.export.Exporter
import com.perlerbeads.generator.export.PdfExporter
import com.perlerbeads.generator.model.BeadBrand
import com.perlerbeads.generator.ui.settings.PatternRequest
import com.perlerbeads.generator.ui.settings.PatternResult
import com.perlerbeads.generator.ui.settings.PixelationDraft
import com.perlerbeads.generator.model.ColorSystem
import com.perlerbeads.generator.model.CircleGeometry
import com.perlerbeads.generator.model.GridData
import com.perlerbeads.generator.model.GridShape
import com.perlerbeads.generator.model.MappedPixel
import com.perlerbeads.generator.model.PaletteColor
import com.perlerbeads.generator.model.RgbColor
import com.perlerbeads.generator.model.TRANSPARENT_KEY
import com.perlerbeads.generator.model.circleGeometry
import com.perlerbeads.generator.model.transparentColorData
import com.perlerbeads.generator.navigation.NavigationManager
import com.perlerbeads.generator.navigation.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import android.graphics.Typeface
import com.perlerbeads.generator.algorithm.TextBeadStyle
import com.perlerbeads.generator.algorithm.TextColorMode
import com.perlerbeads.generator.algorithm.TextShadowConfig
import com.perlerbeads.generator.algorithm.TextOutlineConfig
import com.perlerbeads.generator.model.PixelFont

/** 应用级共享状态与编辑操作。 */
private const val DEFAULT_AI_PROMPT =
    "图片修改为：chibi画风，背景白底。pixel art style, 16-bit, retro game aesthetic, sharp focus, high contrast, clean lines, detailed pixel art, masterpiece, best quality"

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val settings = SettingsStore(app)
    val paletteRepository = PaletteRepository(app)
    val projectStore = ProjectStore(app)
    val inventoryStore = com.perlerbeads.generator.data.InventoryStore(app)

    var currentBrand by mutableStateOf(settings.beadBrand)
        private set

    private val navManager = NavigationManager(Screen.Home)

    var screen by mutableStateOf<Screen>(Screen.Home)
        private set

    fun canGoBack(): Boolean = navManager.canGoBack

    var sourceBitmap by mutableStateOf<Bitmap?>(null)
        private set
    var settingsDraft by mutableStateOf<PixelationDraft?>(null)

    var bitmap by mutableStateOf<Bitmap?>(null)
        private set

    var activePalette by mutableStateOf<List<PaletteColor>>(emptyList())
        private set

    var gridData by mutableStateOf<GridData?>(null)
        private set

    /** 网格每次变更自增，用于驱动画布重新渲染。 */
    var gridVersion by mutableIntStateOf(0)
        private set

    var displayPalette by mutableStateOf<List<PaletteColor>>(emptyList())
        private set

    var selectedPaintColor by mutableStateOf<PaletteColor?>(null)
        private set

    var stats by mutableStateOf<ColorStats?>(null)
        private set

    /**
     * 圆形画板几何（网格坐标系，单位=格）：圆框圈住的格子 = 最终产品。
     * 生成时由设置里的覆盖范围滑块初始化，编辑页双指缩放/平移会实时更新它，
     * 统计、可编辑区域、导出全部以此为准。方形画板为 null。
     */
    var circleFrame by mutableStateOf<CircleGeometry?>(null)
        private set

    var processing by mutableStateOf(false)
        private set

    var aiProcessing by mutableStateOf(false)
        private set

    var toast by mutableStateOf<String?>(null)
        private set

    // ---------- 编辑历史（撤回/重做） ----------

    private data class Snapshot(
        val cells: Array<Array<MappedPixel>>,
        val brand: BeadBrand,
        val colorSystem: ColorSystem,
        val paint: PaletteColor?
    )

    private val editHistory = mutableStateListOf<Snapshot>()
    private val redoStack = mutableStateListOf<Snapshot>()
    val canUndo: Boolean get() = editHistory.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private fun snapshot(g: GridData) =
        Snapshot(g.deepCopyCells(), currentBrand, settings.colorSystem, selectedPaintColor)

    private fun saveSnapshot(state: Snapshot = snapshot(requireNotNull(gridData))) {
        if (editHistory.size >= 50) editHistory.removeAt(0)
        editHistory.add(state)
        redoStack.clear()
    }

    private fun restore(state: Snapshot) {
        val g = gridData ?: return
        if (currentBrand != state.brand || settings.colorSystem != state.colorSystem) {
            settings.beadBrand = state.brand
            settings.colorSystem = state.colorSystem
            refreshActivePalette()
        }
        g.cells = state.cells
        selectedPaintColor = state.paint
        gridVersion++
        recomputeStats()
    }

    fun undo() {
        val g = gridData ?: return
        if (!canUndo) return
        redoStack.add(snapshot(g))
        restore(editHistory.removeAt(editHistory.lastIndex))
        toast = "已撤回"
    }

    fun redo() {
        val g = gridData ?: return
        if (!canRedo) return
        editHistory.add(snapshot(g))
        restore(redoStack.removeAt(redoStack.lastIndex))
        toast = "已重做"
    }

    private var savedState: Snapshot? = null
    private var savedCircle: CircleGeometry? = null

    private fun markSaved() {
        savedState = gridData?.let { snapshot(it) }
        savedCircle = circleFrame
    }

    fun hasUnsavedChanges(): Boolean {
        val g = gridData ?: return false
        val saved = savedState ?: return true
        return circleFrame != savedCircle || currentBrand != saved.brand ||
            settings.colorSystem != saved.colorSystem || !saved.cells.contentDeepEquals(g.cells)
    }

    private fun clearEditHistory() {
        markSaved()
        editHistory.clear()
        redoStack.clear()
        strokeStart = null
    }

    // ---------- 色板与品牌 ----------

    private fun availableColors(brand: BeadBrand, system: ColorSystem): List<PaletteColor> {
        val onlyStock = settings.onlyInStockGeneration
        val stock = if (onlyStock) inventoryStore.getInStockHexes(
            brand, paletteRepository.getPaletteForBrand(brand)
        ) else null
        return paletteRepository.buildActivePalette(
            brand, settings.loadPaletteSelections(brand), system, onlyStock, stock
        )
    }

    fun refreshActivePalette() {
        currentBrand = settings.beadBrand
        displayPalette = paletteRepository.convertPaletteToColorSystem(
            paletteRepository.getPaletteForBrand(currentBrand), settings.colorSystem
        )
        activePalette = availableColors(currentBrand, settings.colorSystem)
        fun active(c: PaletteColor?) = c?.let { old ->
            activePalette.firstOrNull { it.hex.equals(old.hex, ignoreCase = true) }
        }
        selectedPaintColor = active(selectedPaintColor) ?: activePalette.firstOrNull()
        textBeadColor = active(textBeadColor)
        textBeadGradientEndColor = active(textBeadGradientEndColor)
        textBeadOutlineColor = active(textBeadOutlineColor)
        textBeadShadowColor = active(textBeadShadowColor)
    }

    fun setColorSystem(cs: ColorSystem) {
        settings.colorSystem = cs
        refreshActivePalette()
    }

    fun setBeadBrand(brand: com.perlerbeads.generator.model.BeadBrand) {
        if (settings.beadBrand == brand) return
        settings.beadBrand = brand
        currentBrand = brand
        refreshActivePalette()
    }

    fun switchBeadBrandAndRemap(brand: BeadBrand) =
        switchPalette(brand, settings.colorSystem)

    fun switchColorSystemAndRemap(cs: ColorSystem) =
        switchPalette(currentBrand, cs)

    private fun switchPalette(brand: BeadBrand, system: ColorSystem) {
        val g = gridData ?: return
        if (brand == currentBrand && system == settings.colorSystem) return
        val target = availableColors(brand, system)
        if (target.isEmpty()) {
            toast = "目标色板没有可用色，请检查色板和库存"
            return
        }
        saveSnapshot()
        settings.beadBrand = brand
        settings.colorSystem = system
        refreshActivePalette()
        g.cells = remapGridToNearestPalette(g.cells, target)
        gridVersion++
        recomputeStats()
        selectedPaintColor = gridPalette.firstOrNull()
        val label = if (brand == BeadBrand.MARD) system.key else brand.displayName
        toast = "已切换到 $label（可撤回）"
    }

    /** 分析当前图纸的缺料情况。 */
    fun getMissingColorAnalysis(): List<com.perlerbeads.generator.algorithm.MissingColorItem> {
        val g = gridData ?: return emptyList()
        val brand = settings.beadBrand
        val fullList = displayPalette
        val inStockHexes = inventoryStore.getInStockHexes(brand, fullList)
        val inStockPalette = fullList.filter { inStockHexes.contains(it.hex.uppercase()) }
        val lookup = fullList.associateBy { it.hex.uppercase() }

        return com.perlerbeads.generator.algorithm.ColorSubstitution.analyzeMissingColors(
            cells = g.cells,
            inStockHexes = inStockHexes,
            inStockPalette = inStockPalette,
            paletteLookup = lookup,
            cellFilter = circleFilter(g)
        )
    }

    /** 一键将图纸中指定颜色格子替换为平替色。 */
    fun substituteColorInGrid(fromHex: String, toColor: PaletteColor) {
        val g = gridData ?: return
        if (editVisible(g) { cells ->
                com.perlerbeads.generator.algorithm.ColorSubstitution.substituteColorInCells(
                    cells, fromHex, toColor
                )
            } == 0) return
        toast = "已将 ${fromHex} 批量平替为 ${toColor.key}"
    }

    fun setSelectedPaint(color: PaletteColor) {
        selectedPaintColor = color
    }

    fun consumeToast() {
        toast = null
    }

    // ---------- 图片 ----------

    fun onImagePicked(context: Context, uri: Uri) {
        val bmp = runCatching { decodeSampledBitmap(context, uri) }.getOrNull() ?: run {
            toast = "无法读取图片，请重新选择"
            return
        }
        sourceBitmap = bmp
        settingsDraft = null
        bitmap = bmp
        gridData = null
        stats = null
        circleFrame = null
        navigate(Screen.Crop)
    }

    fun onCropDone(bmp: Bitmap) {
        settingsDraft = null
        bitmap = bmp
        gridData = null
        stats = null
        circleFrame = null
        navigate(Screen.Settings)
    }

    fun goHome() {
        navManager.goHome()
        screen = navManager.current
    }

    fun navigate(target: Screen) {
        navManager.navigate(target)
        screen = navManager.current
    }

    fun goBack(): Boolean {
        val changed = navManager.goBack()
        screen = navManager.current
        return changed
    }

    // ---------- 生成 ----------

    internal fun generate(preview: PatternResult? = null) {
        if (processing) return
        val bmp = bitmap ?: return
        refreshActivePalette()
        val palette = activePalette
        if (palette.isEmpty()) {
            toast = "当前可用颜色为空，请先恢复或更换色板"
            return
        }
        val origin = screen
        val params = settingsDraft ?: PixelationDraft.from(settings)
        val request = PatternRequest(bmp, palette, params)
        if (preview != null && (screen != Screen.Settings || preview.request != request)) return
        processing = true
        viewModelScope.launch {
            try {
                val result = preview ?: withContext(Dispatchers.Default) { request.render() }
                if (bitmap !== bmp || screen != origin || palette != activePalette) return@launch
                if (origin == Screen.Settings) {
                    params.save(settings)
                    settingsDraft = null
                }
                openPattern(result)
            } catch (e: Throwable) {
                android.util.Log.e("AppViewModel", "generate failed", e)
                toast = "生成图纸失败: ${e.message ?: "未知错误"}"
            } finally {
                processing = false
            }
        }
    }

    private fun openPattern(result: PatternResult) {
        gridData = result.grid
        circleFrame = result.circle
        clearEditHistory()
        stats = result.stats
        selectedPaintColor = gridPalette.firstOrNull()
        navigate(Screen.Editor)
    }

    fun recomputeStats() {
        val g = gridData ?: return
        stats = recalculateColorStats(g.cells, circleFilter(g))
    }

    /** 圆形画板：只统计/编辑圆框内格子；方形返回 null（不过滤）。 */
    private fun circleFilter(g: GridData): ((Int, Int) -> Boolean)? {
        val geo = effectiveCircleFrame(g) ?: return null
        return { row, col -> geo.contains(row, col) }
    }

    /** 当前生效的圆框：编辑页手势更新过的优先，否则用设置的覆盖范围滑块推导。 */
    private fun effectiveCircleFrame(g: GridData): CircleGeometry? {
        if (g.shape != GridShape.CIRCLE) return null
        return circleFrame ?: circleGeometry(g.n, g.m, settings.circleOffsetX, settings.circleOffsetY)
    }

    /** 该格子是否可编辑（越界或圆形画板圆框外不可编辑）。 */
    private fun isEditable(g: GridData, row: Int, col: Int): Boolean {
        if (row !in 0 until g.m || col !in 0 until g.n) return false
        val geo = effectiveCircleFrame(g) ?: return true
        return geo.contains(row, col)
    }

    /** 编辑页双指调整圆框取位后调用：更新几何并重算统计。 */
    fun updateCircleFrame(geo: CircleGeometry) {
        val g = gridData ?: return
        if (g.shape != GridShape.CIRCLE) return
        circleFrame = geo
        recomputeStats()
    }

    // ---------- 编辑 ----------

    // 完成一次确实改动了格子的笔画时，才提交历史并清空重做栈。
    private var strokeStart: Snapshot? = null
    private var strokeChanged = false

    fun beginStroke() {
        if (strokeStart != null) return
        strokeStart = snapshot(gridData ?: return)
        strokeChanged = false
    }

    fun strokePaint(row: Int, col: Int) {
        val g = gridData ?: return
        if (!isEditable(g, row, col)) return
        val c = selectedPaintColor ?: return
        if (strokeStart == null) beginStroke()
        val res = paintSinglePixel(g.cells, row, col, MappedPixel(c.key, c.hex, false))
        if (res.hasChange) {
            g.cells = res.grid
            strokeChanged = true
            gridVersion++
        }
    }

    fun strokeErase(row: Int, col: Int) {
        val g = gridData ?: return
        if (!isEditable(g, row, col)) return
        val cell = g.cells.getOrNull(row)?.getOrNull(col) ?: return
        if (cell.isExternal) return
        if (strokeStart == null) beginStroke()
        val res = paintSinglePixel(g.cells, row, col, transparentColorData)
        if (res.hasChange) {
            g.cells = res.grid
            strokeChanged = true
            gridVersion++
        }
    }

    fun endStroke() {
        val start = strokeStart ?: return
        strokeStart = null
        if (strokeChanged) {
            saveSnapshot(start)
            recomputeStats()
        }
    }

    fun cancelStroke() {
        val start = strokeStart ?: return
        strokeStart = null
        if (strokeChanged) restore(start)
    }

    // 框外既不能充当连通路径或飞点邻居，也不能被改写。提交时只统计框内实际变化。
    private inline fun editVisible(
        g: GridData,
        edit: (Array<Array<MappedPixel>>) -> Array<Array<MappedPixel>>
    ): Int {
        val inside = circleFilter(g)
        val input = if (inside == null) g.cells else Array(g.m) { r ->
            Array(g.n) { c -> if (inside(r, c)) g.cells[r][c] else transparentColorData }
        }
        val result = edit(input)
        var changes = 0
        for (r in result.indices) for (c in result[r].indices) {
            if (inside?.invoke(r, c) == false) result[r][c] = g.cells[r][c]
            else if (result[r][c] != g.cells[r][c]) changes++
        }
        if (changes > 0) {
            saveSnapshot()
            g.cells = result
            gridVersion++
            recomputeStats()
        }
        return changes
    }

    fun floodErase(row: Int, col: Int) {
        val g = gridData ?: return
        if (!isEditable(g, row, col)) return
        val cell = g.cells[row][col]
        if (!cell.isExternal) editVisible(g) { floodFillErase(it, row, col, cell.key) }
    }

    fun replaceAll(target: PaletteColor?) {
        val g = gridData ?: return
        val src = selectedPaintColor ?: return
        val t = target ?: return
        if (src.hex.equals(t.hex, ignoreCase = true)) return
        val count = editVisible(g) {
            replaceColor(it, MappedPixel(src.key, src.hex), MappedPixel(t.key, t.hex)).grid
        }
        toast = if (count > 0) "已替换 $count 粒" else "没有可替换的单元格"
    }

    fun autoRemoveBackground() {
        val g = gridData ?: return
        val res = autoRemoveBackground(g.cells, circleFilter(g))
        if (res.removedCount > 0) {
            saveSnapshot()
            g.cells = res.grid
            gridVersion++
            recomputeStats()
            toast = "已去除背景 ${res.removedCount} 粒"
        } else {
            toast = "边缘未识别到可去除的背景"
        }
    }

    /**
     * 自动清理孤立飞点（1格孤岛），并保护连续线条与笔画。
     * 支持在画布编辑阶段主动触发，并存入撤回栈支持一键回退。
     */
    fun cleanSpeckles(maxIslandSize: Int = 1, protectDiagonal: Boolean = true) {
        val g = gridData ?: return
        val changeCount = editVisible(g) {
            IslandCleanup.cleanupSpeckles(it, maxIslandSize = maxIslandSize, protectDiagonalLines = protectDiagonal)
        }
        if (changeCount > 0) {
            toast = "已清理 ${changeCount} 处孤立飞点（可撤回）"
        } else {
            toast = "未检测到孤立飞点"
        }
    }

    /** 仅排除当前图纸中的颜色，不影响下一张图或用户保存的色板。 */
    fun toggleExclude(hex: String) {
        val g = gridData ?: return
        val colors = gridPalette
        val used = colors.map { it.hex.uppercase() }.toSet()
        val changed = editVisible(g) { excludeColor(it, hex.uppercase(), used, colors, emptySet()).grid }
        if (changed == 0) {
            toast = "图中没有可替代的颜色"
            return
        }
        if (selectedPaintColor?.hex.equals(hex, ignoreCase = true)) {
            selectedPaintColor = gridPalette.firstOrNull()
        }
        toast = "已排除该颜色（可撤回）"
    }

    // ---------- AI 优化 ----------

    /**
     * 调用后端 AI 优化接口（网页版 /api/ai-optimize 契约）。
     * 流程：压缩编码当前源图 → POST {imageBase64, prompt, reqKey} → 下载结果图 → 替换源图并重新生成。
     * 密钥只存服务端，App 只配服务地址。
     */
    fun aiOptimize() {
        val bmp = bitmap ?: return
        val url = settings.aiServiceUrl.trim()
        if (url.isEmpty()) {
            toast = "请先在「设置」中配置 AI 服务地址"
            return
        }
        if (aiProcessing || screen != Screen.Editor) return
        val original = gridData ?: return
        val version = gridVersion
        val frame = circleFrame
        val palette = activePalette
        val params = PixelationDraft.from(settings)
        fun stillEditing() = screen == Screen.Editor && gridData === original && gridVersion == version &&
            bitmap === bmp && circleFrame == frame && activePalette == palette
        aiProcessing = true
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val encoded = encodeBitmapForUpload(bmp)
                    val reqBody = JSONObject().apply {
                        put("imageBase64", encoded)
                        put("prompt", DEFAULT_AI_PROMPT)
                        put("reqKey", settings.aiReqKey)
                    }.toString()

                    val conn = URL(url).openConnection() as HttpURLConnection
                    try {
                        conn.requestMethod = "POST"
                        conn.doOutput = true
                        conn.connectTimeout = 15000
                        conn.readTimeout = 120000
                        conn.setRequestProperty("Content-Type", "application/json")
                        conn.outputStream.use { it.write(reqBody.toByteArray(Charsets.UTF_8)) }
                        val code = conn.responseCode
                        val text = conn.inputStream?.bufferedReader()?.use { it.readText() } ?: ""
                        if (code !in 200..299) error("服务返回 HTTP $code")
                        val json = JSONObject(text)
                        if (!json.optBoolean("success")) {
                            error(json.optString("error", json.optString("message", "未知错误")))
                        }
                        val imageUrl = json.optString("imageUrl")
                        if (imageUrl.isEmpty()) error("服务未返回 imageUrl")
                        downloadBitmap(imageUrl) ?: error("下载优化图失败")
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            try {
                if (!stillEditing()) return@launch
                val newBmp = result.getOrThrow()
                val pattern = withContext(Dispatchers.Default) {
                    PatternRequest(newBmp, palette, params).render()
                }
                if (!stillEditing()) return@launch
                // 确认仍在编辑同一张图且新图纸已生成，再替换旧图和草稿。
                bitmap = newBmp
                sourceBitmap = newBmp
                settingsDraft = null
                openPattern(pattern)
                savedState = null
                toast = "AI 优化完成"
            } catch (e: Exception) {
                if (stillEditing()) toast = "AI 优化失败：${e.message ?: "未知错误"}"
            } finally {
                aiProcessing = false
            }
        }
    }

    private fun encodeBitmapForUpload(src: Bitmap): String {
        var bmp = src
        val maxDim = max(src.width, src.height)
        if (maxDim > 2048) {
            val scale = 2048f / maxDim
            bmp = Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
        }
        var quality = 90
        var encoded = ""
        while (quality >= 40) {
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)
            encoded = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
            if (encoded.length * 3L / 4 / 1024 <= 4096) break
            quality -= 10
        }
        return encoded
    }

    private fun downloadBitmap(imageUrl: String): Bitmap? {
        if (imageUrl.startsWith("data:")) {
            val b64 = imageUrl.substringAfter(",")
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        val conn = URL(imageUrl).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.setRequestProperty("User-Agent", "PerlerBeads-Android")
            return conn.inputStream?.use { BitmapFactory.decodeStream(it) }
        } finally {
            conn.disconnect()
        }
    }

    // ---------- 分板跟做 ----------

    var boardSize by mutableIntStateOf(settings.boardSize)
        private set

    var completedBoards by mutableStateOf<Set<Int>>(emptySet())
        private set

    var completedCells by mutableStateOf<Set<Int>>(emptySet())
        private set

    var spotlightKey by mutableStateOf<String?>(null)

    var currentBoard by mutableIntStateOf(0)
        private set

    /** 当前网格的归属判定（圆形画板 = 圆框内），供分板统计使用。 */
    fun scopeFilter(): ((row: Int, col: Int) -> Boolean)? {
        val g = gridData ?: return null
        return circleFilter(g)
    }

    /** 切换或清除当前高亮色号。若点击相同色号则取消高亮。 */
    fun setSpotlight(key: String?) {
        spotlightKey = if (spotlightKey == key) null else key
    }

    /** 进入分板页：加载进度并定位到第一块未完成板。 */
    fun enterBoardWork() {
        val g = gridData ?: return
        val scope = scopeFilter()
        val key = gridContentKey(g)
        val slices = sliceBoards(g, boardSize, scope)
        // 有逐格记录（包括已清空）时，不把旧板号重新应用到移动或放大的圆框中。
        val mergedCells = if (settings.hasCellProgress(key)) {
            settings.loadCellProgress(key)
        } else {
            val legacy = settings.loadBoardProgress(boardProgressKey(g, boardSize))
            val migrated = legacy.mapNotNull { slices.getOrNull(it) }
                .flatMap { sliceValidCellIndices(g, it, scope) }.toSet()
            settings.saveCellProgress(key, migrated)
            migrated
        }

        completedCells = mergedCells
        val updatedBoards = updateCompletedBoards(g, slices, mergedCells, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)

        spotlightKey = null
        currentBoard = firstIncompleteBoard(g)
        navigate(Screen.BoardWork)
    }

    fun changeBoardSize(size: Int) {
        val next = size.coerceIn(8, 96)
        if (next == boardSize) return
        spotlightKey = null
        boardSize = next
        settings.boardSize = next
        val g = gridData ?: return
        val scope = scopeFilter()
        val slices = sliceBoards(g, boardSize, scope)
        val updatedBoards = updateCompletedBoards(g, slices, completedCells, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)
        currentBoard = firstIncompleteBoard(g)
    }

    fun nextIncompleteBoard(): Int? {
        val g = gridData ?: return null
        val count = com.perlerbeads.generator.algorithm.boardCount(g.n, g.m, boardSize)
        for (step in 1 until count) {
            val index = (currentBoard + step) % count
            if (index !in completedBoards) return index
        }
        return null
    }

    fun selectBoard(index: Int) {
        if (index != currentBoard) spotlightKey = null
        currentBoard = index
    }

    /** 切换单个格子的打勾状态。 */
    fun toggleCellDone(row: Int, col: Int, slice: BoardSlice) {
        val g = gridData ?: return
        val scope = scopeFilter()
        if (scope?.invoke(row, col) == false) return
        val next = toggleCellCompletion(g, row, col, completedCells)
        completedCells = next
        settings.saveCellProgress(gridContentKey(g), next)
        val slices = sliceBoards(g, boardSize, scope)
        val updatedBoards = updateCompletedBoards(g, slices, next, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)
    }

    /** 批量切换当前板上指定色号的打勾状态。 */
    fun toggleColorDoneOnBoard(slice: BoardSlice, colorKey: String) {
        val g = gridData ?: return
        val scope = scopeFilter()
        val next = toggleColorCompletionOnSlice(g, slice, colorKey, completedCells, scope)
        completedCells = next
        settings.saveCellProgress(gridContentKey(g), next)
        val slices = sliceBoards(g, boardSize, scope)
        val updatedBoards = updateCompletedBoards(g, slices, next, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)
    }

    /** 标记/取消标记一块板完成；标记后自动跳到下一块未完成板。 */
    fun toggleBoardDone(index: Int) {
        val g = gridData ?: return
        val scope = scopeFilter()
        val slices = sliceBoards(g, boardSize, scope)
        val slice = slices.getOrNull(index) ?: return
        if (slice.total == 0) return
        val next = toggleSliceCompletion(g, slice, completedCells, scope)
        completedCells = next
        settings.saveCellProgress(gridContentKey(g), next)
        val updatedBoards = updateCompletedBoards(g, slices, next, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)
        if (index in updatedBoards) {
            selectBoard(nextIncompleteBoard() ?: index)
        }
    }

    /** 重置本板跟做进度（清空本板所有已勾选格子）。 */
    fun resetSliceProgress(slice: BoardSlice) {
        val g = gridData ?: return
        val scope = scopeFilter()
        val validIndices = sliceValidCellIndices(g, slice, scope).toSet()
        val next = completedCells - validIndices
        completedCells = next
        settings.saveCellProgress(gridContentKey(g), next)
        val slices = sliceBoards(g, boardSize, scope)
        val updatedBoards = updateCompletedBoards(g, slices, next, scope)
        completedBoards = updatedBoards
        settings.saveBoardProgress(boardProgressKey(g, boardSize), updatedBoards)
    }

    private fun firstIncompleteBoard(g: GridData): Int {
        val scope = scopeFilter()
        val slices = sliceBoards(g, boardSize, scope)
        if (slices.isEmpty()) return 0
        return slices.firstOrNull { it.index !in completedBoards }?.index ?: slices.lastOrNull { it.total > 0 }?.index ?: 0
    }

    // ---------- 文字拼豆 ----------

    // 输入状态放 VM，重进页面不丢失
    var textBeadText by mutableStateOf("")
    var textBeadRows by mutableIntStateOf(32)
    var textBeadBgWhite by mutableStateOf(false)
    var textBeadColor by mutableStateOf<PaletteColor?>(null)

    // 进阶功能状态
    var textBeadFont by mutableStateOf(PixelFont.SYSTEM)
    var textBeadColorMode by mutableStateOf(TextColorMode.SINGLE)
    var textBeadGradientEndColor by mutableStateOf<PaletteColor?>(null)
    var textBeadShadowEnabled by mutableStateOf(false)
    var textBeadShadowColor by mutableStateOf<PaletteColor?>(null)
    var textBeadOutlineEnabled by mutableStateOf(false)
    var textBeadOutlineColor by mutableStateOf<PaletteColor?>(null)

    init {
        refreshActivePalette()
    }

    // 字体缓存，避免重复从 assets 加载
    private val typefaceCache = mutableMapOf<PixelFont, Typeface>()

    private fun loadTypeface(font: PixelFont): Typeface? {
        if (font.isSystem) return null
        return typefaceCache.getOrPut(font) {
            Typeface.createFromAsset(getApplication<Application>().assets, font.assetPath)
        }
    }

    /** 由文字直接生成网格，成功后进入编辑器。 */
    private fun textInputs() = listOf(
        textBeadText, textBeadRows, textBeadFont, textBeadBgWhite, textBeadColorMode,
        textBeadColor, textBeadGradientEndColor, textBeadShadowEnabled, textBeadShadowColor,
        textBeadOutlineEnabled, textBeadOutlineColor
    )

    fun generateTextBeads() {
        if (processing) return
        val c = textBeadColor ?: activePalette.firstOrNull() ?: run {
            toast = "当前色板为空，请先在色板设置中选择颜色"
            return
        }
        if (textBeadText.isBlank()) {
            toast = "请输入文字"
            return
        }
        // 背景填白：从当前色板里找最接近纯白的颜色
        val bg = if (textBeadBgWhite) {
            activePalette.minByOrNull {
                val r = hexToRgb(it.hex)?.r ?: 255
                val g2 = hexToRgb(it.hex)?.g ?: 255
                val b = hexToRgb(it.hex)?.b ?: 255
                (255 - r) * (255 - r) + (255 - g2) * (255 - g2) + (255 - b) * (255 - b)
            }
        } else null

        // 构建进阶风格
        val shadow = if (textBeadShadowEnabled) {
            val sc = textBeadShadowColor ?: activePalette.minByOrNull {
                // 默认用最深色做阴影
                val rgb = hexToRgb(it.hex) ?: return@minByOrNull Int.MAX_VALUE
                rgb.r + rgb.g + rgb.b
            } ?: c
            TextShadowConfig(offsetCol = 1, offsetRow = 1, color = sc)
        } else null

        val outline = if (textBeadOutlineEnabled) {
            val oc = textBeadOutlineColor ?: activePalette.minByOrNull {
                val rgb = hexToRgb(it.hex) ?: return@minByOrNull Int.MAX_VALUE
                rgb.r + rgb.g + rgb.b
            } ?: c
            TextOutlineConfig(thickness = 1, color = oc)
        } else null

        val style = TextBeadStyle(
            colorMode = textBeadColorMode,
            primaryColor = c,
            secondaryColor = if (textBeadColorMode == TextColorMode.GRADIENT)
                (textBeadGradientEndColor ?: activePalette.lastOrNull() ?: c) else null,
            shadow = shadow,
            outline = outline,
            typeface = loadTypeface(textBeadFont),
            palette = activePalette
        )

        val origin = screen
        val inputs = textInputs()
        val text = textBeadText
        val rows = textBeadRows
        processing = true
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    com.perlerbeads.generator.algorithm.TextBeads.renderTextGrid(
                        text, rows, style, true, bg
                    )
                }
                if (screen != origin || activePalette != style.palette || inputs != textInputs()) return@launch
                if (result == null) {
                    toast = "文字无法生成有效笔画"
                    return@launch
                }
                gridData = result
                circleFrame = null
                bitmap = null
                sourceBitmap = null
                settingsDraft = null
                clearEditHistory()
                recomputeStats()
                selectedPaintColor = gridPalette.firstOrNull { it.hex == c.hex } ?: gridPalette.firstOrNull() ?: c
                toast = null
                navigate(Screen.Editor)
            } catch (e: Exception) {
                toast = "文字生成失败：${e.message ?: "请调整内容"}"
            } finally {
                processing = false
            }
        }
    }


    // ---------- 图纸 CSV 导入 ----------

    /** 导入 CSV 图纸并进入编辑器。 */
    fun importPatternUri(context: Context, uri: Uri) {
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull()
        if (text == null) toast = "无法读取图纸文件，请重新选择" else importPatternCsv(text)
    }

    fun importPatternCsv(csvContent: String) {
        try {
            val grid = com.perlerbeads.generator.data.CsvCodec.importPatternCsv(
                csvContent,
                displayPalette
            )
            gridData = grid
            circleFrame = null
            bitmap = null
            sourceBitmap = null
            settingsDraft = null
            clearEditHistory()
            recomputeStats()
            selectedPaintColor = gridPalette.firstOrNull()
            toast = "已导入图纸：${grid.n}×${grid.m} 格"
            navigate(Screen.Editor)
        } catch (e: Exception) {
            toast = "导入失败：${e.message ?: "格式错误"}"
        }
    }

    // ---------- 项目保存/加载 ----------

    var projects by mutableStateOf<List<ProjectStore.ProjectMeta>>(emptyList())
        private set

    fun refreshProjects() {
        projects = projectStore.list()
    }

    /** 保存当前图纸为项目（不含原图，打开后可编辑/导出/分板，无法重新像素化）。 */
    private fun currentProject(name: String): SavedProject {
        val g = requireNotNull(gridData)
        return SavedProject(
            name = name.ifBlank { "未命名" },
            shape = g.shape,
            circle = circleFrame,
            granularity = settings.granularity,
            mode = settings.mode,
            dithering = settings.dithering,
            colorSystemKey = settings.colorSystem.key,
            brand = currentBrand,
            effect = settings.effect,
            diffusionStrength = settings.diffusionStrength,
            protectOutlines = settings.protectOutlines,
            cells = g.cells
        )
    }

    fun saveCurrentProject(name: String): Boolean {
        if (gridData == null) return false
        try {
            projectStore.save(currentProject(name))
        } catch (e: Exception) {
            toast = "保存失败，请检查存储空间后重试"
            return false
        }
        markSaved()
        projectStore.clearDraft()
        refreshProjects()
        toast = "已保存到我的项目"
        return true
    }

    fun keepDraft() {
        if (screen != Screen.Editor && screen != Screen.BoardWork) return
        try {
            if (hasUnsavedChanges()) projectStore.writeDraft(currentProject("未保存的编辑"))
            else projectStore.clearDraft()
        } catch (e: Exception) {
            toast = "未能暂存修改，请手动保存项目"
        }
    }

    fun restoreDraft() {
        if (screen != Screen.Home) return
        val draft = runCatching { projectStore.readDraft() }.getOrNull() ?: return
        openSaved(draft)
        savedState = null
        toast = "已恢复上次未保存的图纸"
    }

    fun leaveEditor() {
        projectStore.clearDraft()
        goBack()
    }

    fun openProject(id: String) {
        val p = runCatching { projectStore.load(id) }.getOrNull() ?: run {
            toast = "项目读取失败"
            return
        }
        openSaved(p)
    }

    private fun openSaved(p: SavedProject) {
        circleFrame = p.circle
        bitmap = null
        sourceBitmap = null
        settingsDraft = null
        settings.granularity = p.granularity
        settings.mode = p.mode
        settings.dithering = p.dithering
        settings.effect = p.effect
        settings.diffusionStrength = p.diffusionStrength
        settings.protectOutlines = p.protectOutlines
        settings.colorSystem = ColorSystem.fromKey(p.colorSystemKey)
        // 旧项目没有品牌，只有色号与 HEX 均唯一对应时才能推断。
        val first = p.cells.firstNotNullOfOrNull { row -> row.firstOrNull { !it.isExternal } }
        val brand = p.brand ?: first?.let { cell ->
            BeadBrand.entries.singleOrNull { candidate ->
                paletteRepository.convertPaletteToColorSystem(
                    paletteRepository.getPaletteForBrand(candidate), settings.colorSystem
                ).any { it.hex.equals(cell.colorHex, true) && it.key.substringBefore('(') == cell.key }
            }
        }
        if (brand != null) settings.beadBrand = brand
        refreshActivePalette()
        val byHex = displayPalette.associateBy { it.hex.uppercase() }
        for (row in p.cells) for (i in row.indices) {
            val cell = row[i]
            val pc = byHex[cell.colorHex.uppercase()] ?: continue
            if (!cell.isExternal && pc.key.substringBefore('(') == cell.key && pc.key != cell.key) {
                row[i] = cell.copy(key = pc.key)
            }
        }
        gridData = GridData(p.n, p.m, p.cells, emptySet(), p.shape)
        clearEditHistory()
        recomputeStats()
        selectedPaintColor = gridPalette.firstOrNull()
        toast = "已打开项目"
        navigate(Screen.Editor)
    }

    fun deleteProject(id: String) {
        projectStore.delete(id)
        refreshProjects()
    }

    // ---------- 导出（后台线程，避免主线程卡顿；失败必须提示） ----------

    var exporting by mutableStateOf(false)
        private set

    /** 当前图纸的颜色统计行（导出用）。 */
    fun statRows(): List<ColorStatRow> {
        val counts = stats?.counts ?: return emptyList()
        return gridPalette.mapNotNull { pc ->
            counts[pc.hex.uppercase()]?.let { ColorStatRow(pc.key, pc.hex, it) }
        }
    }

    fun exportPatternPng(
        hideWhite: Boolean,
        mirror: Boolean,
        attachStats: Boolean,
        gridInterval: Int = settings.gridInterval,
        gridLineColorHex: String = settings.gridLineColorHex
    ) {
        val current = gridData ?: run { toast = "请先生成图纸"; return }
        if (exporting) return
        val g = GridData(current.n, current.m, current.cells, current.initialColorKeys, current.shape)
        val frame = effectiveCircleFrame(g)
        val rows = statRows()
        val count = totalBeadCount
        exporting = true
        toast = "正在导出图纸…"
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = Exporter.renderPatternBitmap(
                        g, frame, rows, count,
                        hideWhite, mirror, attachStats,
                        gridInterval = gridInterval,
                        gridLineColorHex = gridLineColorHex
                    )
                    Exporter.savePngToPictures(app, bmp, "拼豆图纸_${g.n}x${g.m}.png")
                }
            }
            exporting = false
            result.onSuccess {
                toast = "已导出到 相册/PerlerBeads"
            }.onFailure {
                toast = "导出失败：${it.message ?: "图片过大内存不足，请调小粒度重试"}"
            }
        }
    }

    fun exportPatternPdf(
        pitch: com.perlerbeads.generator.model.BeadPitch,
        hideWhite: Boolean,
        mirror: Boolean,
        attachStats: Boolean,
        gridInterval: Int,
        gridLineColorHex: String
    ) {
        val current = gridData ?: run { toast = "请先生成图纸"; return }
        if (exporting) return
        val g = GridData(current.n, current.m, current.cells, current.initialColorKeys, current.shape)
        val frame = effectiveCircleFrame(g)
        val rows = statRows()
        val count = totalBeadCount
        exporting = true
        settings.pdfBeadPitch = pitch
        toast = "正在生成 PDF（${pitch.label}）…"
        viewModelScope.launch {
            val app = getApplication<Application>()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = PdfExporter.buildPatternPdf(
                        g, frame, rows, count, pitch,
                        gridInterval = gridInterval, gridLineColorHex = gridLineColorHex,
                        hideWhite = hideWhite, mirror = mirror, attachStats = attachStats
                    )
                    Exporter.savePdfToDownloads(app, bytes, "拼豆图纸_${g.n}x${g.m}_${pitch.mm}mm.pdf")
                }
            }
            exporting = false
            result.onSuccess {
                toast = "PDF 已保存到 下载/PerlerBeads"
            }.onFailure {
                toast = "PDF 生成失败：${it.message ?: "未知错误"}"
            }
        }
    }

    // ---------- 派生 ----------

    /** 网格中实际出现的颜色（hex 去重），按使用量降序。 */
    val gridPalette: List<PaletteColor>
        get() {
            val g = gridData ?: return emptyList()
            val statsMap = stats?.counts ?: return emptyList()
            val unique = LinkedHashMap<String, PaletteColor>()
            for ((hex, _) in statsMap.entries.sortedByDescending { it.value }) {
                val pc = displayPalette.firstOrNull { it.hex.uppercase() == hex }
                unique[hex] = pc ?: PaletteColor(
                    key = hex,
                    hex = hex,
                    rgb = hexToRgb(hex) ?: RgbColor(0, 0, 0)
                )
            }
            return unique.values.toList()
        }

    val totalBeadCount: Int
        get() = stats?.totalCount ?: 0

    // ---------- 工具 ----------

    private fun decodeSampledBitmap(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val maxDim = Math.max(bounds.outWidth, bounds.outHeight)
        // 适度降采样阈值（2400px）：对于最大 200x200 的拼豆网格，2400px 提供了高达 12 倍的超采样密度，
        // 既能保留全部细微色彩特征，又彻底避免了 1200 万像素直接解码造成的内存溢出与 GC 卡顿。
        var sample = 1
        while (maxDim / sample > 2400) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull()
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> matrix.apply { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> matrix.apply { setRotate(90f); postScale(1f, -1f) }
            else -> return decoded
        }
        val oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (oriented !== decoded) decoded.recycle()
        return oriented
    }
}
