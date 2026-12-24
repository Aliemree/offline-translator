package dev.davidv.translator.library.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.scan.engine.NativeScanEngine
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.PickedImage
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.ProcessRequest
import uniffi.bindings.QualityPreset
import uniffi.translator_align.DocumentPoint
import java.io.File
import kotlin.math.hypot

/**
 * Drives a scan session through the packaged native engine: a sideways camera capture tagged with
 * EXIF orientation 6 and optional synthetic photos from the app's external `synth` directory become
 * pages, every page is detected, processed and written to a PDF, the PDF is verified, and the
 * session is finished both with and without kept originals.
 */
@RunWith(AndroidJUnit4::class)
class ScanSessionNativeTest {
  private lateinit var context: Context
  private lateinit var db: OkumaHaneDatabase
  private lateinit var root: File
  private lateinit var repo: ScanRepository
  private val engine = NativeScanEngine { null }

  // Sheet corners in the upright 1600 x 1200 photo.
  private val corners =
    listOf(DocumentPoint(260f, 140f), DocumentPoint(1330f, 210f), DocumentPoint(1270f, 1080f), DocumentPoint(190f, 1010f))

  @Before
  fun setUp() {
    context = InstrumentationRegistry.getInstrumentation().targetContext
    db = OkumaHaneDatabase.inMemory(context)
    root = File(context.noBackupFilesDir, "scan-session-test").apply { deleteRecursively() }
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(root, "scan"),
        booksDir = File(root, "books").apply { mkdirs() },
        stripper = MetadataStripper(TempFileJanitor(File(root, "tmp"))),
      )
  }

  @After
  fun tearDown() {
    db.close()
    root.deleteRecursively()
  }

  @Test
  fun capturedAndPickedPagesBecomeAVerifiedPdf() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val capture = sidewaysCapture()
      val captured = repo.addCapturedPage(session.id) { capture.copyTo(it, overwrite = true) }
      assertTrue("capture result $captured", captured is AddPageResult.Added)

      val synth =
        context.getExternalFilesDir(SYNTH_DIR)?.listFiles().orEmpty().filter {
          it.name.endsWith(".jpg")
        }.sortedBy { it.name }.take(MAX_SYNTH)
      val picked = repo.importPickedImages(session.id, synth.map { file -> PickedImage({ file.inputStream() }, "image/jpeg") })
      Log.i(TAG, "picked added=${picked.added} rejected=${picked.rejected} of ${synth.size}")
      assertEquals(synth.size, picked.added)

      // An export reads the page list only after the state change returns.
      repo.setState(session.id, ScanState.EXPORTING)
      val pages = repo.pages(session.id)
      assertEquals(1 + synth.size, pages.size)

      val first = repo.files.original(session, pages[0].originalName)
      val upright = BitmapFactory.decodeFile(first.path)
      assertEquals(1600, upright.width)
      assertEquals(1200, upright.height)
      assertNull(ExifInterface(first.path).getAttribute(ExifInterface.TAG_MAKE))
      // Inside the sheet next to its top-left corner only when the capture was turned the right way.
      val nearTopLeft = upright.getPixel(285, 175)
      Log.i(TAG, "capture pixel near top-left ${Integer.toHexString(nearTopLeft)}")
      assertTrue("capture is not upright", Color.red(nearTopLeft) > 180)
      context.getExternalFilesDir(null)?.let { out -> first.copyTo(File(out, "scan-session-capture.jpg"), overwrite = true) }

      val pdf = File(repo.files.sessionDir(session.id), "out.pdf")
      val writer = engine.openWriter(pdf.path, PdfMeta("Belge", 1_766_000_000, "scan", null), QualityPreset.BALANCED)
      for ((index, page) in pages.withIndex()) {
        val original = repo.files.original(session, page.originalName)
        var t0 = System.nanoTime()
        val detection = engine.detectQuad(original.path, useModel = false)
        val detectMs = (System.nanoTime() - t0) / 1_000_000
        if (index == 0) {
          val found = listOf(detection.quad.topLeft, detection.quad.topRight, detection.quad.bottomRight, detection.quad.bottomLeft)
          val worst = found.zip(corners).maxOf { (a, b) -> hypot(a.x - b.x, a.y - b.y) }
          Log.i(
            TAG,
            "capture corners worstPx=$worst quality=${detection.quality} found=${found.map { "(${it.x.toInt()},${it.y.toInt()})" }}",
          )
          // Detector accuracy is covered by its own tests; here each found corner must lie nearest
          // to the same corner of the sheet, so the outline matches the upright page.
          found.forEachIndexed { i, point ->
            val nearest = corners.indices.minByOrNull { hypot(point.x - corners[it].x, point.y - corners[it].y) }
            assertEquals("corner $i of the outline", i, nearest)
          }
        }
        val started = repo.updatePage(page.id) { it.copy(quadSource = detection.source.name, processedVersion = it.processedVersion + 1) }!!
        val processed = repo.files.processed(session.id, ScanFiles.processedName(page.id, started.processedVersion, "jpg"))
        t0 = System.nanoTime()
        val info =
          engine.processPage(
            ProcessRequest(
              originalPath = original.path,
              quad = detection.quad,
              rotationQuarters = 0u,
              mode = ColorMode.GRAY,
              params = FilterParams(0f, 1f, 0.5f, shadowRemoval = true, denoise = true, deskew = true),
              outputPath = processed.path,
            ),
            engine.newCancelToken(),
          )
        val processMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(repo.setProcessed(started, processed.name))
        assertEquals(PageEncoding.JPEG, info.encoding)
        val written =
          writer.addPage(PdfPageInput(processed.path, info.encoding, PdfPageMode.IMAGE, false, null), engine.newCancelToken())
        Log.i(
          TAG,
          "page $index source=${detection.source} quality=${detection.quality} detectMs=$detectMs " +
            "processMs=$processMs ${info.width}x${info.height} pdfBytes=${written.bytes}",
        )
      }
      val summary = writer.finish()
      engine.verifyPdf(pdf.path, pages.size)
      Log.i(TAG, "pdf pages=${summary.pageCount} bytes=${summary.bytes} sessionBytes=${repo.sessionBytes(session.id)}")
      assertEquals(pages.size.toUInt(), summary.pageCount)
      context.getExternalFilesDir(null)?.let { out -> pdf.copyTo(File(out, "scan-session-test.pdf"), overwrite = true) }

      insertBook("scan-book")
      repo.finishSession(session.id, "scan-book", keepOriginals = false)
      assertFalse(repo.files.sessionDir(session.id).exists())
      assertNull(repo.session(session.id))
    }

  @Test
  fun handwritingSessionKeepsItsOriginalsWithTheBook() =
    runBlocking {
      val session = repo.createSession(ScanKind.HANDWRITING, "Not")
      val capture = sidewaysCapture()
      val page = (repo.addCapturedPage(session.id) { capture.copyTo(it, overwrite = true) } as AddPageResult.Added).page
      insertBook("hand-book")

      repo.finishSession(session.id, "hand-book", keepOriginals = true)

      val done = repo.session(session.id)!!
      val kept = repo.files.original(done, page.originalName)
      assertEquals(File(repo.files.originalsDir("hand-book"), page.originalName), kept)
      assertTrue(kept.isFile)
      assertEquals(0, repo.cleanupOrphans())
      assertTrue(kept.isFile)
    }

  /** An upright photo of a tilted sheet stored sideways with EXIF orientation 6, as many cameras save portrait shots. */
  private fun sidewaysCapture(): File {
    val upright = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(upright)
    canvas.drawColor(Color.rgb(70, 52, 40))
    val sheet =
      Path().apply {
        moveTo(corners[0].x, corners[0].y)
        corners.drop(1).forEach { lineTo(it.x, it.y) }
        close()
      }
    canvas.drawPath(sheet, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(238, 234, 222) })
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30) }
    for (line in 0 until 14) {
      val y = 260f + line * 52f
      canvas.drawRect(330f + line % 3 * 10f, y, 1180f - line % 4 * 60f, y + 18f, ink)
    }
    val sideways = Bitmap.createBitmap(upright, 0, 0, 1600, 1200, Matrix().apply { setRotate(-90f) }, false)
    val file = File(root, "capture.jpg")
    root.mkdirs()
    file.outputStream().use { sideways.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    ExifInterface(file.path).apply {
      setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
      setAttribute(ExifInterface.TAG_MAKE, "Synthetic Camera")
      saveAttributes()
    }
    return file
  }

  private suspend fun insertBook(id: String) {
    db.bookDao().insert(
      BookEntity(
        id = id,
        title = "Scan",
        fileName = "$id.pdf",
        sha256 = "sha-$id",
        fileSizeBytes = 1,
        pageCount = 1,
        addedAt = 1,
        lastOpenedAt = null,
        coverFileName = null,
      ),
    )
  }

  private companion object {
    const val TAG = "ScanSessionNative"
    const val SYNTH_DIR = "synth"
    const val MAX_SYNTH = 6
  }
}
