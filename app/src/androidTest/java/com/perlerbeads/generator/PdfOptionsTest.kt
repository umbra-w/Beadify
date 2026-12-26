package com.perlerbeads.generator

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.perlerbeads.generator.export.PdfExporter
import com.perlerbeads.generator.model.BeadPitch
import com.perlerbeads.generator.model.GridData
import com.perlerbeads.generator.model.GridShape
import com.perlerbeads.generator.model.MappedPixel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfOptionsTest {
    @Test
    fun optionsApplyAcrossPageBreaks() {
        // 标准豆每页 36 列。镜像后第 42 列绿豆应在第一页左上角。
        val row = Array(42) { MappedPixel("W", "#FFFFFF") }
        row[41] = MappedPixel("G", "#00FF00")
        val grid = GridData(42, 1, arrayOf(row), emptySet(), GridShape.SQUARE)
        val pitch = BeadPitch.STANDARD_5_0
        val bytes = PdfExporter.buildPatternPdf(
            grid, null, emptyList(), row.size, pitch,
            gridInterval = 5, gridLineColorHex = "#FF0000",
            hideWhite = false, mirror = true, attachStats = false
        )
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("pattern", ".pdf", context.cacheDir)
        val bitmap = Bitmap.createBitmap(1800, 300, Bitmap.Config.ARGB_8888)
        val scale = Matrix().apply { setScale(3f, 3f) }
        fun x(col: Float) = ((36f + col * pitch.cellPt) * 3).toInt()
        fun y(row: Float) = ((66f + row * pitch.cellPt) * 3).toInt()
        try {
            file.writeBytes(bytes)
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                assertEquals(2, pdf.pageCount)
                pdf.openPage(0).use { page ->
                    page.render(bitmap, null, scale, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val green = bitmap.getPixel(x(0.2f), y(0.2f))
                    assertTrue(Color.green(green) > 200 && Color.red(green) < 50)
                    val hasKey = (x(1.1f)..x(1.9f)).any { px ->
                        (y(0.1f)..y(0.9f)).any { py -> Color.red(bitmap.getPixel(px, py)) < 100 }
                    }
                    assertTrue("白色格应显示色号", hasKey)
                }
                pdf.openPage(1).use { page ->
                    page.render(bitmap, null, scale, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val guide = bitmap.getPixel(x(4f), y(0.2f))
                    assertTrue(Color.red(guide) > 200 && Color.green(guide) < 50)
                    assertTrue(Color.green(bitmap.getPixel(x(5f), y(0.2f))) > 200)
                }
            }
        } finally {
            bitmap.recycle()
            file.delete()
        }
    }
}
