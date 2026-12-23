package dev.davidv.translator.library.text

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/**
 * Text-layer boxes from the native extractor, scaled by [PageGeometry.reconcile], must land on the
 * text the platform renderer draws. The fixture has a CropBox page and a /Rotate 90 page, the two
 * cases where the extractor and the renderer can disagree about the page frame.
 */
@RunWith(AndroidJUnit4::class)
class PageGeometryInstrumentedTest {
  private lateinit var context: Context
  private lateinit var file: File
  private lateinit var document: PdfDocumentHandle
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    context = InstrumentationRegistry.getInstrumentation().targetContext
    file = File(context.cacheDir, "geometry-${System.nanoTime()}.pdf")
    InstrumentationRegistry
      .getInstrumentation()
      .context.assets
      .open("library/geometry.pdf")
      .use { input -> file.outputStream().use { input.copyTo(it) } }
    val opened = runBlocking { AndroidPdfOpener().open(file) }
    assertTrue("expected Opened but was $opened", opened is PdfOpenResult.Opened)
    document = (opened as PdfOpenResult.Opened).document
    db = OkumaHaneDatabase.inMemory(context)
    runBlocking { db.bookDao().insert(BookEntity(BOOK, "Geometry", file.name, "sha", file.length(), document.pageCount, 0, null, null)) }
  }

  @After
  fun tearDown() {
    document.close()
    db.close()
    file.delete()
  }

  @Test
  fun boxesLandOnRenderedText() {
    val app = context.applicationContext as TranslatorApplication
    val engine =
      NativeBookEngine(
        { app.catalogRepository.catalog.value },
        { app.catalogRepository.currentIndexJson() },
        { app.catalogRepository.revision },
      )
    val layouts = engine.pageLayouts(file, document.pageSizes.indices.toList())
    for (layout in layouts) {
      val page = layout.pageIndex
      val renderer = document.pageSizes[page]
      val transform = PageGeometry.reconcile(layout.widthPt, layout.heightPt, renderer)
      Log.i(TAG, "page $page: text layer ${layout.widthPt}x${layout.heightPt}, renderer $renderer -> $transform")
      if (transform == null) {
        assertFalse("page $page boxes must be marked untrusted", pageText(engine, page).geometryTrusted)
        continue
      }
      val line =
        layout.blocks.flatMap { it.lines }.firstOrNull { it.text.contains("GEOMETRY") }
          ?: throw AssertionError("page $page has no GEOMETRY line: $layout")
      val bitmap = runBlocking { document.renderPage(page, RENDER_WIDTH_PX) }
      try {
        val pxPerPt = RENDER_WIDTH_PX / renderer.widthPt
        val left = (line.x0 * transform.scaleX * pxPerPt).roundToInt().coerceIn(0, bitmap.width - 1)
        val right = (line.x1 * transform.scaleX * pxPerPt).roundToInt().coerceIn(left + 1, bitmap.width)
        val top = (line.y0 * transform.scaleY * pxPerPt).roundToInt().coerceIn(0, bitmap.height - 1)
        val bottom = (line.y1 * transform.scaleY * pxPerPt).roundToInt().coerceIn(top + 1, bitmap.height)
        val share = darkShare(bitmap, left, top, right, bottom)
        Log.i(TAG, "page $page: box [$left,$top,$right,$bottom] px, dark share $share")
        assertTrue("page $page: box [$left,$top,$right,$bottom] misses the drawn text (dark share $share)", share >= MIN_DARK_SHARE)
      } finally {
        bitmap.recycle()
      }
    }
  }

  private fun pageText(
    engine: BookEngine,
    page: Int,
  ): PageText =
    runBlocking {
      PageTextSource(
        bookId = BOOK,
        bookFile = file,
        rendererSizes = document.pageSizes,
        engine = engine,
        dao = db.pageTextDao(),
        queue = HeavyWorkQueue(),
        render = { index, width -> document.renderPage(index, width) },
        ocrModels = { null },
        scope = this,
      ).pageText(page, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
    }

  private fun darkShare(
    bitmap: Bitmap,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
  ): Float {
    var dark = 0
    for (y in top until bottom) {
      for (x in left until right) {
        val pixel = bitmap.getPixel(x, y)
        val luminance = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
        if (luminance < DARK_LUMINANCE) dark++
      }
    }
    return dark.toFloat() / ((right - left) * (bottom - top))
  }

  private companion object {
    const val TAG = "PageGeometryTest"
    const val BOOK = "geometry-book"
    const val RENDER_WIDTH_PX = 1000
    const val DARK_LUMINANCE = 128
    const val MIN_DARK_SHARE = 0.05f
  }
}
