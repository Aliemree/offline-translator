package dev.davidv.translator.library

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import dev.davidv.translator.library.pdf.PdfPageSize
import java.io.File
import java.util.UUID

/** Generates PDFs with the platform [PdfDocument] so tests need no binary fixtures. */
object TestPdfs {
  val A4 = PdfPageSize(595f, 842f)

  /** Blank border around the grid; it stays unpainted so tests can check the page background. */
  const val MARGIN_PT = 20f
  const val GRID = 8

  fun uniform(
    context: Context,
    pages: Int,
    size: PdfPageSize = A4,
  ): File = create(context, List(pages) { size })

  fun create(
    context: Context,
    pageSizes: List<PdfPageSize>,
  ): File {
    val document = PdfDocument()
    val fill = Paint()
    val text =
      Paint().apply {
        color = Color.BLACK
        isAntiAlias = true
      }
    pageSizes.forEachIndexed { index, size ->
      val width = size.widthPt.toInt()
      val height = size.heightPt.toInt()
      val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
      val canvas = page.canvas
      // A colored grid covering the page inside the margin makes pixel comparisons meaningful in any region.
      val cellW = (width - 2 * MARGIN_PT) / GRID
      val cellH = (height - 2 * MARGIN_PT) / GRID
      for (row in 0 until GRID) {
        for (col in 0 until GRID) {
          fill.color =
            Color.rgb(
              (col * 255 / (GRID - 1)),
              (row * 255 / (GRID - 1)),
              ((row + col + index * 3) * 37) % 256,
            )
          canvas.drawRect(
            MARGIN_PT + col * cellW,
            MARGIN_PT + row * cellH,
            MARGIN_PT + (col + 1) * cellW,
            MARGIN_PT + (row + 1) * cellH,
            fill,
          )
        }
      }
      text.textSize = minOf(width, height) / 3f
      canvas.drawText("${index + 1}", width / 8f, height / 2f, text)
      document.finishPage(page)
    }
    val file = File(context.cacheDir, "test-${UUID.randomUUID()}.pdf")
    file.outputStream().use { document.writeTo(it) }
    document.close()
    return file
  }
}
