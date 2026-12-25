package dev.davidv.translator.audit

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import dev.davidv.translator.library.OutlinedPdf
import dev.davidv.translator.library.TestPdfs
import java.io.File
import java.util.UUID
import kotlin.random.Random

/**
 * The books the screen matrix opens. They are generated in the test, so no personal or copyrighted
 * book is needed: a book with a table of contents, a scanned page without a text layer and a page
 * heavy with vector drawing.
 */
object SyntheticBooks {
  const val OUTLINED_PAGES = 40

  val OUTLINE =
    listOf(
      OutlinedPdf.Entry("Önsöz", 0),
      OutlinedPdf.Entry("Birinci Bölüm: Yolculuğun Başlangıcı", 2),
      OutlinedPdf.Entry("1.1 Giriş", 3, 1),
      OutlinedPdf.Entry("İkinci Bölüm: Şehir", 14),
      OutlinedPdf.Entry("Üçüncü Bölüm: Dönüş", 26),
      OutlinedPdf.Entry("Sonsöz", 38),
    )

  /** [OUTLINED_PAGES] A4 pages with [OUTLINE] as the table of contents. */
  fun outlined(ctx: Context): File = OutlinedPdf.create(ctx, OUTLINED_PAGES, OUTLINE)

  /** One page whose Turkish text exists only as pixels, like a scanned book. */
  fun scanned(ctx: Context): File =
    TestPdfs.scannedPage(
      ctx,
      "Çağlar boyunca ışığın gölgesinde öğrenen çocuklar, şehrin eski kütüphanesinde buluştu.\n\n" +
        "Yaşlı kütüphaneci onlara sayfaları özenle çevirmeyi öğretti.",
    )

  /** Two pages of thousands of thin vector strokes, which take long to draw. */
  fun heavyVector(ctx: Context): File {
    val document = PdfDocument()
    val paint =
      Paint().apply {
        color = Color.DKGRAY
        strokeWidth = 0.3f
        isAntiAlias = true
      }
    val random = Random(SEED)
    repeat(2) { index ->
      val page = document.startPage(PdfDocument.PageInfo.Builder(A4_WIDTH, A4_HEIGHT, index + 1).create())
      repeat(STROKES) {
        page.canvas.drawLine(
          random.nextFloat() * A4_WIDTH,
          random.nextFloat() * A4_HEIGHT,
          random.nextFloat() * A4_WIDTH,
          random.nextFloat() * A4_HEIGHT,
          paint,
        )
      }
      document.finishPage(page)
    }
    val file = File(ctx.cacheDir, "heavy-${UUID.randomUUID()}.pdf")
    file.outputStream().use { document.writeTo(it) }
    document.close()
    return file
  }

  private const val A4_WIDTH = 595
  private const val A4_HEIGHT = 842
  private const val STROKES = 20_000
  private const val SEED = 7
}
