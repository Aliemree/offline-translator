package dev.davidv.translator.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import dev.davidv.translator.library.pdf.PdfPageSize
import java.io.File
import java.util.UUID

/** Generates PDFs with the platform [PdfDocument] so tests need no binary fixtures. */
object TestPdfs {
  /**
   * Text wrapped at [widthPt] and drawn with its top-left corner at ([leftPt], [topPt]) in points
   * from the top-left of the page. [text] may carry spans, such as the one [superscript] makes.
   */
  data class TextBox(
    val text: CharSequence,
    val leftPt: Float,
    val topPt: Float,
    val widthPt: Float,
    val sizePt: Float = 16f,
  )

  val A4 = PdfPageSize(595f, 842f)

  /** Margin around the text of [textPages] and [scannedPage]. */
  const val TEXT_MARGIN_PT = 56f

  private const val SCAN_DPI = 150f
  private const val POINTS_PER_INCH = 72f
  private const val SCAN_TEXT_SIZE_PT = 16f
  private const val FOOTNOTE_MARK_SCALE = 0.6f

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
    return write(context, document)
  }

  /**
   * One page per entry of [pages], each laid out with [StaticLayout] inside a [TEXT_MARGIN_PT]
   * margin. Paragraphs within a page are separated by a blank line ("\n\n"). The text is drawn as
   * text, so the PDF has a real text layer.
   */
  fun textPages(
    context: Context,
    pages: List<String>,
    size: PdfPageSize = A4,
    textSizePt: Float = 16f,
  ): File {
    val document = PdfDocument()
    val paint = textPaint(textSizePt)
    pages.forEachIndexed { index, text ->
      val page = document.startPage(PdfDocument.PageInfo.Builder(size.widthPt.toInt(), size.heightPt.toInt(), index + 1).create())
      drawText(page.canvas, text, paint, size.widthPt - 2 * TEXT_MARGIN_PT)
      document.finishPage(page)
    }
    return write(context, document)
  }

  /** One page per entry of [pages], each holding its [TextBox]es in drawing order. */
  fun boxPages(
    context: Context,
    pages: List<List<TextBox>>,
    size: PdfPageSize = A4,
  ): File {
    val document = PdfDocument()
    pages.forEachIndexed { index, boxes ->
      val page = document.startPage(PdfDocument.PageInfo.Builder(size.widthPt.toInt(), size.heightPt.toInt(), index + 1).create())
      for (box in boxes) drawText(page.canvas, box.text, textPaint(box.sizePt), box.widthPt, box.leftPt, box.topPt)
      document.finishPage(page)
    }
    return write(context, document)
  }

  /** [before], then [mark] raised and at 60 % size like a footnote reference, then [after]. */
  fun superscript(
    before: String,
    mark: String,
    after: String,
  ): CharSequence =
    SpannableStringBuilder(before).apply {
      val start = length
      append(mark)
      setSpan(SuperscriptSpan(), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      setSpan(RelativeSizeSpan(FOOTNOTE_MARK_SCALE), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
      append(after)
    }

  /**
   * A single page whose [text] exists only as pixels: it is drawn into a white bitmap at 150 dpi
   * that covers the whole page. The PDF has no text layer, like a scanned page.
   */
  fun scannedPage(
    context: Context,
    text: String,
    size: PdfPageSize = A4,
  ): File {
    val scale = SCAN_DPI / POINTS_PER_INCH
    val bitmap = Bitmap.createBitmap((size.widthPt * scale).toInt(), (size.heightPt * scale).toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    canvas.scale(scale, scale)
    drawText(canvas, text, textPaint(SCAN_TEXT_SIZE_PT), size.widthPt - 2 * TEXT_MARGIN_PT)
    val document = PdfDocument()
    val page = document.startPage(PdfDocument.PageInfo.Builder(size.widthPt.toInt(), size.heightPt.toInt(), 1).create())
    page.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, size.widthPt, size.heightPt), null)
    document.finishPage(page)
    bitmap.recycle()
    return write(context, document)
  }

  private fun textPaint(sizePt: Float) =
    TextPaint().apply {
      color = Color.BLACK
      isAntiAlias = true
      textSize = sizePt
    }

  private fun drawText(
    canvas: Canvas,
    text: CharSequence,
    paint: TextPaint,
    widthPt: Float,
    leftPt: Float = TEXT_MARGIN_PT,
    topPt: Float = TEXT_MARGIN_PT,
  ) {
    val layout =
      StaticLayout.Builder
        .obtain(text, 0, text.length, paint, widthPt.toInt())
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .build()
    canvas.save()
    canvas.translate(leftPt, topPt)
    layout.draw(canvas)
    canvas.restore()
  }

  private fun write(
    context: Context,
    document: PdfDocument,
  ): File {
    val file = File(context.cacheDir, "test-${UUID.randomUUID()}.pdf")
    file.outputStream().use { document.writeTo(it) }
    document.close()
    return file
  }
}
