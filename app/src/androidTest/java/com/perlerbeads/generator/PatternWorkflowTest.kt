package com.perlerbeads.generator

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.perlerbeads.generator.algorithm.TextColorMode
import com.perlerbeads.generator.algorithm.gridContentKey
import com.perlerbeads.generator.data.SavedProject
import com.perlerbeads.generator.ui.components.GridRenderer
import com.perlerbeads.generator.model.*
import com.perlerbeads.generator.ui.editor.AppViewModel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PatternWorkflowTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    // 每条用例使用独立偏好文件，不改用户的色板、库存和逐格进度。
    private fun withEditor(check: AppViewModel.() -> Unit) {
        val base = runner.targetContext
        val prefix = "workflow_${System.nanoTime()}_"
        val files = mutableSetOf<String>()
        val app = object : Application() {
            init { attachBaseContext(base) }
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                files.add(prefix + name)
                return base.getSharedPreferences(prefix + name, mode)
            }
        }
        try {
            AppViewModel(app).check()
        } finally {
            files.forEach { base.deleteSharedPreferences(it) }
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
            }
        }
    }
}
