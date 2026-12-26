package com.perlerbeads.generator

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Paint
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.perlerbeads.generator.algorithm.TextColorMode
import com.perlerbeads.generator.algorithm.gridContentKey
import com.perlerbeads.generator.data.SavedProject
import com.perlerbeads.generator.ui.components.GridRenderer
import com.perlerbeads.generator.model.*
import com.perlerbeads.generator.ui.editor.AppViewModel
import com.perlerbeads.generator.ui.settings.PatternRequest
import com.perlerbeads.generator.ui.settings.PixelationDraft
import com.perlerbeads.generator.navigation.Screen
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket

@RunWith(AndroidJUnit4::class)
class PatternWorkflowTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    // 每条用例使用独立偏好文件，不改用户的色板、库存和逐格进度。
    private fun withEditor(check: AppViewModel.() -> Unit) {
        val base = runner.targetContext
        val prefix = "workflow_${System.nanoTime()}_"
        val files = mutableSetOf<String>()
        val dir = java.io.File(base.cacheDir, prefix).apply { mkdirs() }
        val app = object : Application() {
            init { attachBaseContext(base) }
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = dir
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                files.add(prefix + name)
                return base.getSharedPreferences(prefix + name, mode)
            }
        }
        try {
            AppViewModel(app).check()
        } finally {
            files.forEach { base.deleteSharedPreferences(it) }
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyOrDisjointInventoryNeverWidensPalette() = withEditor {
        val full = paletteRepository.fullBeadPalette
        fun choose(only: String?, stock: Set<String>) = paletteRepository.buildActivePalette(
            BeadBrand.MARD, full.associate { it.hex to (it.key == only) }, ColorSystem.MARD, true, stock
        )
        assertTrue(choose("A02", emptySet()).isEmpty())
        assertTrue(choose("A02", setOf("#FAF4C8")).isEmpty())
        assertTrue(choose(null, setOf("#FAF4C8")).isEmpty())
        assertEquals("A01", choose("A01", setOf("#FAF4C8")).single().key)
    }

    @Test
    fun undoRestoresBrandPaintAndCodesAndNoOpStrokeKeepsRedo() = withEditor {
        importPatternCsv("A01,A02")
        val brush = selectedPaintColor
        switchColorSystemAndRemap(ColorSystem.COCO)
        assertEquals("E02", gridData!!.cells[0][0].key)
        switchBeadBrandAndRemap(BeadBrand.PERLER)
        undo()
        assertEquals(BeadBrand.MARD, currentBrand)
        assertEquals("E02", gridData!!.cells[0][0].key)
        undo()
        assertEquals(ColorSystem.MARD, settings.colorSystem)
        assertEquals(brush, selectedPaintColor)
        assertEquals(setOf("A01", "A02"), gridPalette.map { it.key }.toSet())
        replaceAll(selectedPaintColor)
        beginStroke()
        endStroke()
        redo()
        assertEquals(ColorSystem.COCO, settings.colorSystem)
        redo()
        assertEquals(BeadBrand.PERLER, currentBrand)
    }

    @Test
    fun importsUseSelectedCatalog() = withEditor {
        setColorSystem(ColorSystem.COCO)
        importPatternCsv("E02")
        assertEquals("#FAF4C8", gridData!!.cells[0][0].colorHex)
        setBeadBrand(BeadBrand.PERLER)
        importPatternCsv("P15179")
        assertEquals("#305545", gridData!!.cells[0][0].colorHex)
    }

    @Test
    fun projectKeepsBrandAndExclusionIsUndoable() = withEditor {
        setBeadBrand(BeadBrand.HAMA)
        val colors = activePalette.take(2)
        importPatternCsv(colors.joinToString(",") { it.hex })
        val name = "workflow-" + System.nanoTime()
        saveCurrentProject(name)
        val id = projects.first { it.name == name }.id
        try {
            setBeadBrand(BeadBrand.PERLER)
            openProject(id)
            assertEquals(BeadBrand.HAMA, currentBrand)
            toggleExclude(colors.first().hex)
            assertEquals(1, gridPalette.size)
            undo()
            assertEquals(2, gridPalette.size)
            redo()
            assertEquals(1, gridPalette.size)
        } finally {
            deleteProject(id)
        }
    }

    @Test
    fun repeatedStoreCodesRemainDistinct() = withEditor {
        setColorSystem(ColorSystem.MAN_MAN)
        importPatternCsv("#7FCD9D,#F3C1C0")
        assertEquals(2, gridPalette.map { it.key }.distinct().size)
        floodErase(0, 0)
        assertEquals(1, totalBeadCount)
        assertEquals("#F3C1C0", gridData!!.cells[0][1].colorHex)
    }

    private fun AppViewModel.generateAndWait(action: () -> Unit) {
        runner.runOnMainSync(action)
        val deadline = System.currentTimeMillis() + 5000
        while (processing && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertFalse(processing)
        assertNotNull(toast, gridData)
    }

    @Test
    fun circleEditsPreserveHiddenCellsAndUndoRestoresCleanState() = withEditor {
        val bmp = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)
        try {
            settings.gridShape = GridShape.CIRCLE
            settings.granularity = 50
            bmp.eraseColor(0xffffffff.toInt())
            onCropDone(bmp)
            generateAndWait { generate() }
            val g = gridData!!
            val before = g.deepCopyCells()
            val frame = circleFrame!!
            val src = gridPalette.single()
            val other = activePalette.first { it.hex != src.hex }
            assertEquals(1976, totalBeadCount)
            fun unchangedOutside() {
                for (r in g.cells.indices) for (c in g.cells[r].indices) {
                    if (!frame.contains(r, c)) assertEquals(before[r][c], g.cells[r][c])
                }
            }
            assertFalse(hasUnsavedChanges())
            autoRemoveBackground()
            assertEquals(0, totalBeadCount)
            assertEquals("已去除背景 1976 粒", toast)
            unchangedOutside()
            undo()
            assertFalse(hasUnsavedChanges())
            floodErase(25, 25)
            assertEquals(0, totalBeadCount)
            unchangedOutside()
            undo()
            replaceAll(other)
            assertEquals("已替换 1976 粒", toast)
            unchangedOutside()
            undo()
            substituteColorInGrid(src.hex, other)
            assertEquals(other.hex, gridPalette.single().hex)
            unchangedOutside()
            undo()
            setSelectedPaint(other)
            strokePaint(25, 25)
            endStroke()
            toggleExclude(src.hex)
            assertEquals(other.hex, gridPalette.single().hex)
            unchangedOutside()
            undo()
            cleanSpeckles()
            unchangedOutside()
            updateCircleFrame(CircleGeometry(14f, 25f, 5f))
            assertTrue(hasUnsavedChanges())
            keepDraft()
            val recovered = AppViewModel(getApplication<Application>())
            recovered.restoreDraft()
            assertEquals(Screen.Editor, recovered.screen)
            assertEquals(circleFrame, recovered.circleFrame)
            assertTrue(g.cells.contentDeepEquals(recovered.gridData!!.cells))
            assertTrue(recovered.hasUnsavedChanges())
            assertTrue(recovered.saveCurrentProject("恢复"))
            assertFalse(recovered.hasUnsavedChanges())
            assertNull(projectStore.readDraft())
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun editingDraftIsClearedOnUndoOrDiscard() = withEditor {
        importPatternCsv("A01,A02")
        strokeErase(0, 0)
        endStroke()
        enterBoardWork()
        keepDraft()
        assertNotNull(projectStore.readDraft())
        goBack()
        undo()
        keepDraft()
        assertNull(projectStore.readDraft())
        redo()
        keepDraft()
        leaveEditor()
        assertEquals(Screen.Home, screen)
        assertNull(projectStore.readDraft())
    }

    @Test
    fun nextBoardWrapsAndNeverJumpsToAnEmptyBoard() = withEditor {
        importPatternCsv((0..49).joinToString(",") { if (it < 48) "A01" else "ERASE" })
        changeBoardSize(16)
        enterBoardWork()
        selectBoard(1)
        assertEquals(2, nextIncompleteBoard())
        toggleBoardDone(1)
        assertEquals(2, currentBoard)
        assertEquals(0, nextIncompleteBoard())
        toggleBoardDone(2)
        assertEquals(0, currentBoard)
        assertNull(nextIncompleteBoard())
        toggleBoardDone(0)
        assertEquals(0, currentBoard)
        assertEquals(48, completedCells.size)
        assertNull(nextIncompleteBoard())
        toggleBoardDone(0)
        assertEquals(32, completedCells.size)
    }

    @Test
    fun badImportsAndEmptyTextNeverReplaceTheCurrentPattern() = withEditor {
        importPatternCsv("A01,A02")
        val before = gridData
        val missing = android.net.Uri.fromFile(java.io.File(getApplication<Application>().filesDir, "missing"))
        importPatternUri(getApplication(), missing)
        assertTrue(toast.orEmpty().contains("无法读取"))
        onImagePicked(getApplication(), missing)
        assertTrue(toast.orEmpty().contains("无法读取"))
        for (invalid in listOf("", "色号,数量", "A01,A02\nA03", "invalid")) {
            importPatternCsv(invalid)
            assertTrue(toast.orEmpty().contains("导入失败"))
        }
        textBeadText = " "
        generateTextBeads()
        assertEquals("请输入文字", toast)
        assertSame(before, gridData)
        assertFalse(processing)
    }

    @Test
    fun changingCircleDoesNotCompleteNewCells() = withEditor {
        val bmp = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        try {
            settings.gridShape = GridShape.CIRCLE
            settings.granularity = 29
            bmp.eraseColor(0xff344556.toInt())
            onCropDone(bmp)
            generateAndWait { generate() }
            val key = gridContentKey(gridData!!)
            assertFalse(settings.hasCellProgress(key))
            settings.saveCellProgress(key, emptySet())
            assertTrue(settings.hasCellProgress(key))
            changeBoardSize(29)
            updateCircleFrame(CircleGeometry(14.5f, 14.5f, 4f))
            enterBoardWork()
            toggleBoardDone(0)
            val small = completedCells
            assertTrue(small.isNotEmpty())
            goBack()
            updateCircleFrame(CircleGeometry(14.5f, 14.5f, 10f))
            enterBoardWork()
            assertEquals(small.size, completedCells.size)
            assertTrue(completedBoards.isEmpty())
        } finally {
            bmp.recycle()
        }
    }

    @Test
    fun legacyAmbiguousCodesAndLongLabels() = withEditor {
        val cells = arrayOf(arrayOf(MappedPixel("S4", "#7FCD9D"), MappedPixel("S4", "#F3C1C0")))
        val id = projectStore.save(SavedProject(
            "legacy", GridShape.SQUARE, null, 50, PixelationMode.DOMINANT, false,
            ColorSystem.MAN_MAN.key, cells
        ))
        try {
            setBeadBrand(BeadBrand.PERLER)
            openProject(id)
            assertEquals(BeadBrand.MARD, currentBrand)
            val keys = gridData!!.cells[0].map { it.key }
            assertEquals(2, keys.distinct().size)
            val paint = Paint().apply { isFakeBoldText = true }
            for (key in keys + "P15179") {
                GridRenderer.fitKey(paint, key, 36f, 18f)
                assertTrue(paint.measureText(key) <= 36f)
            }
            floodErase(0, 0)
            assertEquals(1, totalBeadCount)
        } finally {
            deleteProject(id)
        }
    }

    @Test
    fun emptyBrandCannotReplaceCurrentGrid() = withEditor {
        importPatternCsv("A01,A02")
        val other = BeadBrand.HAMA
        inventoryStore.resetAll(other, paletteRepository.getPaletteForBrand(other), false)
        settings.onlyInStockGeneration = true
        switchBeadBrandAndRemap(other)
        assertEquals(BeadBrand.MARD, currentBrand)
        assertFalse(canUndo)
        assertEquals("A01", gridData!!.cells[0][0].key)
    }

    @Test
    fun staleGenerationCannotOverwriteANewPalette() = withEditor {
        val image = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(0xff112233.toInt())
            onCropDone(image)
            runner.runOnMainSync {
                generate()
                setBeadBrand(BeadBrand.HAMA)
            }
            val deadline = System.currentTimeMillis() + 5000
            while (processing && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertFalse(processing)
            assertNull(gridData)
            assertEquals(BeadBrand.HAMA, currentBrand)
        } finally {
            image.recycle()
        }
    }

    @Test
    fun previewTransfersTheSameCellsCircleStatsAndSettingsAcrossModes() = withEditor {
        val image = Bitmap.createBitmap(72, 48, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until 48) for (x in 0 until 72) {
                if (x in 30..36) continue
                image.setPixel(x, y, android.graphics.Color.rgb(x * 3, y * 5, (x + y) * 2))
            }
            for (mode in PixelationMode.entries) for (effect in PatternEffect.entries) {
                onCropDone(image)
                val previous = settings.mode
                val draft = PixelationDraft(
                    30, mode, GridShape.SQUARE, true, 16, 0, false, 0f, 0.5f, effect = effect, pixelMaxColors = 16
                )
                val square = PatternRequest(image, activePalette, draft).render()
                val circle = draft.copy(gridShape = GridShape.CIRCLE, circleOffsetX = 1f)
                settingsDraft = circle
                val result = PatternRequest(image, activePalette, circle).render(square)
                assertSame(square.grid.cells, result.grid.cells)
                assertEquals(previous, settings.mode)
                assertEquals(30, result.grid.n)
                assertEquals(20, result.grid.m)
                assertEquals(20f, result.circle!!.centerX)
                assertTrue(result.stats.counts.size in 1..16)
                val preview = result.thumbnail()
                var beads = 0
                for (y in 0 until preview.height) for (x in 0 until preview.width) {
                    val cell = result.grid.cells[y][x]
                    val included = result.circle!!.contains(y, x) && !cell.isExternal
                    val argb = if (included) GridRenderer.parseHex(cell.colorHex) else 0
                    assertEquals(argb, preview.getPixel(x, y))
                    if (included) beads++
                }
                preview.recycle()
                generateAndWait { generate(result) }
                assertSame(result.grid, gridData)
                assertEquals(result.circle, circleFrame)
                assertEquals(beads, totalBeadCount)
                assertEquals(result.stats, stats)
                assertEquals(mode, settings.mode)
                assertEquals(effect, settings.effect)
                assertTrue(settings.dithering)
                assertEquals(Screen.Editor, screen)
                assertNull(settingsDraft)
                goBack()
            }
        } finally {
            image.recycle()
        }
    }

    @Test
    fun oldPreferencesAndPixelBudgetAreIndependent() = withEditor {
        val app = getApplication<Application>()
        val prefs = app.getSharedPreferences("perler_prefs", Context.MODE_PRIVATE)
        for (name in listOf("EASY", "DETAIL", "DOMINANT", "AVERAGE", "PIXEL_ART")) {
            prefs.edit().clear().putString("pixelation_mode", name).putInt("max_colors", 16)
                .putBoolean("dithering", name == "AVERAGE").commit()
            val store = com.perlerbeads.generator.data.SettingsStore(app)
            val draft = PixelationDraft.from(store)
            assertEquals(if (name == "PIXEL_ART") 16 else 0, draft.pixelMaxColors)
            assertEquals(when (name) {
                "EASY" -> PatternEffect.EASY
                "DETAIL", "AVERAGE" -> PatternEffect.DETAIL
                else -> PatternEffect.BALANCED
            }, draft.effect)
            if (name in listOf("EASY", "DETAIL")) assertEquals(PixelationMode.AVERAGE, draft.mode)
            store.mode = PixelationMode.PIXEL_ART
            assertEquals(draft.pixelMaxColors, com.perlerbeads.generator.data.SettingsStore(app).pixelMaxColors)
            val pixel = draft.copy(mode = PixelationMode.PIXEL_ART).withLimit(32)
            pixel.save(store)
            val next = PixelationDraft.from(store)
            assertEquals(32, next.colorLimit)
            assertEquals(16, next.copy(mode = PixelationMode.AVERAGE).colorLimit)
            assertEquals(draft.effect, next.effect)
            assertEquals(draft.dithering, next.dithering)
        }
    }

    @Test
    fun pixelArtIgnoresHiddenAdjustmentsAndPreservesOriginalColors() = withEditor {
        val image = Bitmap.createBitmap(28, 28, Bitmap.Config.ARGB_8888)
        try {
            val colors = activePalette.take(28)
            for (r in 0..27) for (c in 0..27) {
                val index = if (r == 1 && c == 2) 0 else c
                image.setPixel(c, r, android.graphics.Color.parseColor(colors[index].hex))
            }
            image.setPixel(5, 5, 0)
            val draft = PixelationDraft(28, PixelationMode.PIXEL_ART, GridShape.SQUARE, true, 16, 60, true, 0f, 0f)
            for (effect in PatternEffect.entries) {
                val request = PatternRequest(image, activePalette, draft.copy(effect = effect))
                val result = request.render()
                assertEquals(28, result.stats.counts.size)
                assertEquals(783, result.stats.totalCount)
                assertTrue(result.grid.cells[5][5].isExternal)
                assertEquals(colors.first().hex, result.grid.cells[1][2].colorHex)
                assertTrue(request.copy(draft = draft.withLimit(16)).render().stats.counts.size <= 16)
            }
        } finally { image.recycle() }
    }

    @Test
    fun budgetsAndEffectsReachThePreviewAndAiPath() = withEditor {
        val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0..79) for (x in 0..79) {
                image.setPixel(x, y, android.graphics.Color.rgb(x * 3, y * 3, 50 + (x + y) % 100))
            }
            val base = PixelationDraft(50, PixelationMode.AVERAGE, GridShape.SQUARE, false, -1, 0, false, 0f, 0f)
            for ((w, cap) in listOf(30 to 16, 31 to 24, 50 to 24, 51 to 32, 80 to 32, 81 to 48)) {
                assertEquals(cap, PatternRequest(image, activePalette, base.copy(granularity = w)).limit)
            }
            val balanced = PatternRequest(image, activePalette, base).render()
            val easy = PatternRequest(image, activePalette, base.copy(effect = PatternEffect.EASY)).render(balanced)
            val fine = base.copy(effect = PatternEffect.DETAIL, diffusionStrength = 60)
            val detail = PatternRequest(image, activePalette, fine).render(easy)
            assertTrue(easy.estimate.boundaries < balanced.estimate.boundaries)
            assertFalse(detail.grid.cells.contentDeepEquals(balanced.grid.cells))
            assertTrue(detail.grid.cells.contentDeepEquals(
                PatternRequest(image, activePalette, fine.copy(cleanupIslands = true)).render().grid.cells))
            onCropDone(image)
            settingsDraft = fine
            generateAndWait { generate(detail) }
            val beforeAi = gridData
            replyToAi(image)
            assertNotSame(toast, beforeAi, gridData)
            assertTrue(toast, detail.grid.cells.contentDeepEquals(gridData!!.cells))
            assertEquals(60, settings.diffusionStrength)
            assertEquals(PatternEffect.DETAIL, settings.effect)
        } finally { image.recycle() }
    }

    @Test
    fun largePhotoPreviewUsesTheSelectedBudgetAndRetainsSmallCircleOffsets() = withEditor {
        val image = Bitmap.createBitmap(1500, 1440, Bitmap.Config.ARGB_8888)
        try {
            val line = IntArray(image.width)
            for (y in 0 until image.height) {
                for (x in line.indices) {
                    line[x] = android.graphics.Color.rgb(x % 256, y % 256, (x * 7 + y * 5) % 256)
                }
                image.setPixels(line, 0, line.size, 0, y, line.size, 1)
            }
            val draft = PixelationDraft(50, PixelationMode.AVERAGE, GridShape.CIRCLE,
                false, 16, 0, false, 1f, 0.5f)
            val start = android.os.SystemClock.elapsedRealtime()
            val result = PatternRequest(image, activePalette, draft).render()
            val thumb = result.thumbnail()
            val elapsed = android.os.SystemClock.elapsedRealtime() - start
            android.util.Log.i("BeadifyPreview", "1500x1440 -> 50x48, 16 colors, ${elapsed}ms")
            assertEquals(48, thumb.height)
            assertEquals(26f, result.circle!!.centerX)
            assertTrue(result.stats.counts.size in 1..16)
            assertTrue("预览耗时 $elapsed ms", elapsed < 2000)
            thumb.recycle()
        } finally {
            image.recycle()
        }
    }

    @Test
    fun obsoletePreviewIsRejectedAfterWidthPaletteOrSourceChanges() = withEditor {
        val image = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        val other = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(0xff112233.toInt())
            onCropDone(image)
            val draft = PixelationDraft.from(settings)
            val result = PatternRequest(image, activePalette, draft).render()
            fun reject() {
                runner.runOnMainSync { generate(result) }
                assertNull(gridData)
                assertEquals(Screen.Settings, screen)
            }
            settingsDraft = draft.copy(effect = PatternEffect.DETAIL)
            reject()
            settingsDraft = draft.copy(granularity = 28)
            reject()
            assertEquals(draft.granularity, settings.granularity)
            settingsDraft = draft
            setBeadBrand(BeadBrand.HAMA)
            reject()
            setBeadBrand(BeadBrand.MARD)
            onCropDone(other)
            reject()
        } finally {
            image.recycle()
            other.recycle()
        }
    }

    // 读到完整请求后再切换图纸，避免靠固定延迟猜测请求时序。
    private fun AppViewModel.replyToAi(image: Bitmap, beforeReply: () -> Unit = {}) {
        val png = ByteArrayOutputStream()
        check(image.compress(Bitmap.CompressFormat.PNG, 100, png))
        val data = Base64.encodeToString(png.toByteArray(), Base64.NO_WRAP)
        val body = """{"success":true,"imageUrl":"data:image/png;base64,$data"}""".toByteArray()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            settings.aiServiceUrl = "http://127.0.0.1:${server.localPort}/api/ai-optimize"
            runner.runOnMainSync { aiOptimize() }
            server.accept().use { socket ->
                socket.soTimeout = 5000
                val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                assertTrue(input.readLine().startsWith("POST /api/ai-optimize "))
                var length = 0
                while (true) {
                    val header = input.readLine() ?: error("请求头不完整")
                    if (header.isEmpty()) break
                    if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                }
                check(length > 0)
                repeat(length) { check(input.read() >= 0) }
                beforeReply()
                val headers = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().apply {
                    write(headers.toByteArray())
                    write(body)
                    flush()
                }
            }
        }
        val deadline = android.os.SystemClock.elapsedRealtime() + 5000
        while (aiProcessing && android.os.SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
        assertFalse("AI 请求未按时结束", aiProcessing)
    }

    @Test
    fun lateAiReplyCannotReplaceAnotherImagesDraftOrGrid() {
        for (generated in listOf(false, true)) withEditor {
            val first = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
            val second = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
            try {
                first.eraseColor(0xff224488.toInt())
                second.eraseColor(0xffee9944.toInt())
                onCropDone(first)
                generateAndWait { generate() }
                val draft = PixelationDraft.from(settings).copy(granularity = 28)
                var expected: GridData? = null
                replyToAi(first) {
                    runner.runOnMainSync {
                        goBack()
                        onCropDone(second)
                        settingsDraft = draft
                    }
                    val preview = PatternRequest(second, activePalette, draft).render()
                    if (generated) {
                        generateAndWait { generate(preview) }
                        expected = preview.grid
                    }
                }
                assertSame(second, bitmap)
                assertSame(expected, gridData)
                assertEquals(if (generated) Screen.Editor else Screen.Settings, screen)
                assertEquals(if (generated) null else draft, settingsDraft)
            } finally {
                first.recycle()
                second.recycle()
            }
        }
    }

    @Test
    fun currentAiReplyReplacesSourceOnlyAfterRendering() = withEditor {
        val first = Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)
        val tall = Bitmap.createBitmap(1, 2400, Bitmap.Config.ARGB_8888)
        val reply = Bitmap.createBitmap(48, 24, Bitmap.Config.ARGB_8888)
        try {
            first.eraseColor(0xff224488.toInt())
            reply.eraseColor(0xffee9944.toInt())
            settings.granularity = 200
            onCropDone(first)
            generateAndWait { generate() }
            floodErase(0, 0)
            val original = gridData
            val edited = original!!.cells
            replyToAi(tall)
            assertTrue(toast, toast?.contains("失败") == true)
            assertSame(first, bitmap)
            assertSame(original, gridData)
            assertSame(edited, gridData!!.cells)
            assertTrue(canUndo)
            assertEquals(Screen.Editor, screen)
            replyToAi(reply)
            assertNotSame(original, gridData)
            assertEquals(reply.getPixel(0, 0), bitmap!!.getPixel(0, 0))
            assertEquals(100, gridData!!.m)
            assertFalse(canUndo)
            assertEquals(Screen.Editor, screen)
        } finally {
            bitmap?.takeIf { it !== first }?.recycle()
            first.recycle()
            tall.recycle()
            reply.recycle()
        }
    }

    @Test
    fun cameraJpegRespectsExifOrientationBeforeCropping() = withEditor {
        val file = java.io.File(getApplication<Application>().filesDir, "portrait.jpg")
        val image = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        android.graphics.Canvas(image).drawRect(0f, 0f, 40f, 40f, Paint().apply { color = android.graphics.Color.RED })
        file.outputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        image.recycle()
        android.media.ExifInterface(file.absolutePath).apply {
            setAttribute(android.media.ExifInterface.TAG_ORIENTATION, "6")
            saveAttributes()
        }
        onImagePicked(getApplication(), android.net.Uri.fromFile(file))
        assertEquals(Screen.Crop, screen)
        val photo = sourceBitmap!!
        assertEquals(40, photo.width)
        assertEquals(80, photo.height)
        assertTrue(android.graphics.Color.red(photo.getPixel(20, 12)) > 240)
        assertTrue(android.graphics.Color.blue(photo.getPixel(20, 65)) > 240)
        photo.recycle()
    }

    @Test
    fun editingTextBeforeRenderReturnsRejectsTheOldResult() = withEditor {
        importPatternCsv("A01")
        val old = gridData
        navigate(Screen.TextBeads)
        textBeadText = "First"
        generateAndWait {
            generateTextBeads()
            textBeadText = "Second"
        }
        assertSame(old, gridData)
        assertEquals(Screen.TextBeads, screen)
        generateAndWait {
            generateTextBeads()
            textBeadShadowEnabled = true
        }
        assertSame(old, gridData)
        textBeadText = "Long".repeat(60)
        generateAndWait { generateTextBeads() }
        assertNotSame(old, gridData)
        assertEquals(200, gridData!!.n)
    }

    @Test
    fun textColorsFollowPaletteAcrossFontsAndModes() = withEditor {
        textBeadText = "Ab7"
        textBeadColor = activePalette.first()
        textBeadOutlineColor = activePalette[1]
        textBeadShadowColor = activePalette[2]
        textBeadGradientEndColor = activePalette[3]
        setBeadBrand(BeadBrand.HAMA)
        val valid = activePalette.map { it.hex }.toSet()
        for (font in PixelFont.entries) for (mode in TextColorMode.entries) {
            for (size in listOf(24, 32, 50, 72)) {
                textBeadFont = font
                textBeadRows = size
                textBeadColorMode = mode
                textBeadBgWhite = size == 72
                textBeadOutlineEnabled = size == 32 || size == 72
                textBeadShadowEnabled = size >= 50
                val old = gridData
                generateAndWait { generateTextBeads() }
                assertNotSame(old, gridData)
                assertEquals(size, gridData!!.m)
                assertTrue(totalBeadCount > 0)
                assertTrue(valid.containsAll(stats!!.counts.keys))
                assertTrue(selectedPaintColor?.hex in stats!!.counts.keys)
            }
        }
    }
}
