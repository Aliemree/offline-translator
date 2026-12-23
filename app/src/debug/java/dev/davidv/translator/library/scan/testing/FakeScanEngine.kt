package dev.davidv.translator.library.scan.testing

import android.graphics.BitmapFactory
import dev.davidv.translator.library.scan.engine.ScanEngine
import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.ColorMode
import uniffi.bindings.NoHandle
import uniffi.bindings.PageEncoding
import uniffi.bindings.PageWriteResult
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfWriteSummary
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** A cancel flag that needs no native library; accepted by [FakeScanEngine] and its writers. */
class FakeCancelToken : CancelToken(NoHandle) {
  private val cancelled = AtomicBoolean(false)

  override fun cancel() = cancelled.set(true)

  override fun isCancelled(): Boolean = cancelled.get()
}

/**
 * A [ScanEngine] with predictable results and no native code, for tests and debug screens.
 *
 * - [detectQuad] returns the outline 5 % inside each image edge, graded [quality] (`CLASSIC`).
 * - [processPage] copies the original to the output path (through a `.part` file) and reports
 *   the original's size; a cancelled token throws [ScanException.Cancelled] without output.
 * - [estimatePageBytes] is the file size.
 * - [openWriter] returns a [FakePdfWriter] that writes a small placeholder file on finish.
 * - [verifyPdf] accepts a placeholder whose page count matches.
 *
 * [calls] lists every call in order as `"<operation>:<file name>"`; [failProcess] makes
 * [processPage] throw [ScanException.Io] for the paths it matches.
 */
class FakeScanEngine(
  var quality: QuadQuality = QuadQuality.GOOD,
) : ScanEngine {
  var failProcess: (ProcessRequest) -> Boolean = { false }

  private val recorded = ArrayList<String>()

  val calls: List<String>
    get() = synchronized(recorded) { recorded.toList() }

  private fun record(call: String) {
    synchronized(recorded) { recorded += call }
  }

  override fun newCancelToken(): CancelToken = FakeCancelToken()

  override fun detectQuad(
    imagePath: String,
    useModel: Boolean,
  ): QuadDetection {
    record("detect:${File(imagePath).name}")
    val (width, height) = bounds(imagePath)
    val dx = width * INSET
    val dy = height * INSET
    val quad =
      DocumentQuad(
        topLeft = DocumentPoint(dx, dy),
        topRight = DocumentPoint(width - dx, dy),
        bottomRight = DocumentPoint(width - dx, height - dy),
        bottomLeft = DocumentPoint(dx, height - dy),
      )
    return QuadDetection(quad, QuadSource.CLASSIC, quality)
  }

  override fun processPage(
    request: ProcessRequest,
    cancel: CancelTokenInterface,
  ): ProcessedPageInfo {
    record("process:${File(request.originalPath).name}")
    if (cancel.isCancelled()) throw ScanException.Cancelled()
    if (failProcess(request)) throw ScanException.Io("fake failure")
    val (width, height) = bounds(request.originalPath)
    val output = File(request.outputPath)
    val part = File(request.outputPath + ".part")
    File(request.originalPath).copyTo(part, overwrite = true)
    if (!part.renameTo(output)) {
      part.delete()
      throw ScanException.Io("rename failed")
    }
    val encoding = if (request.mode == ColorMode.BLACK_WHITE) PageEncoding.BILEVEL else PageEncoding.JPEG
    return ProcessedPageInfo(width.toUInt(), height.toUInt(), encoding, 0f)
  }

  override fun estimatePageBytes(
    path: String,
    encoding: PageEncoding,
    preset: QualityPreset,
  ): Long {
    record("estimate:${File(path).name}")
    return File(path).length()
  }

  override fun openWriter(
    outputPath: String,
    meta: PdfMeta,
    preset: QualityPreset,
  ): ScanPdfWriterInterface {
    record("open:${File(outputPath).name}")
    if (File(outputPath).exists()) throw ScanException.InvalidInput("output exists")
    return FakePdfWriter(File(outputPath), meta, preset)
  }

  override fun verifyPdf(
    path: String,
    expectedPages: Int,
  ) {
    record("verify:${File(path).name}")
    val file = File(path)
    if (!file.isFile) throw ScanException.Pdf("missing")
    val header = file.readText().lineSequence().firstOrNull().orEmpty()
    if (header != "${FakePdfWriter.HEADER} $expectedPages") throw ScanException.Pdf("page count")
  }

  private fun bounds(path: String): Pair<Float, Float> {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) throw ScanException.InvalidInput("not an image")
    return options.outWidth.toFloat() to options.outHeight.toFloat()
  }

  private companion object {
    const val INSET = 0.05f
  }
}

/**
 * Collects pages in memory and on [finish] writes a text placeholder (`FAKE-PDF <pages>` and one
 * line per page) to the output path. Added pages must exist; a cancelled token adds nothing.
 */
class FakePdfWriter(
  private val output: File,
  val meta: PdfMeta,
  val preset: QualityPreset,
) : ScanPdfWriterInterface {
  private val added = ArrayList<PdfPageInput>()
  private var closed = false

  val pages: List<PdfPageInput>
    get() = synchronized(this) { added.toList() }

  @Synchronized
  override fun addPage(
    page: PdfPageInput,
    cancel: CancelToken,
  ): PageWriteResult {
    if (closed) throw ScanException.InvalidInput("writer is closed")
    if (cancel.isCancelled()) throw ScanException.Cancelled()
    val source = File(page.processedPath)
    if (!source.isFile) throw ScanException.Io("not found")
    added += page
    return PageWriteResult(1u, source.length().toULong(), false)
  }

  @Synchronized
  override fun finish(): PdfWriteSummary {
    if (closed) throw ScanException.InvalidInput("writer is closed")
    if (added.isEmpty()) throw ScanException.InvalidInput("document has no pages")
    closed = true
    val text =
      buildString {
        append(HEADER).append(' ').append(added.size).append('\n')
        added.forEach { append(File(it.processedPath).name).append('\n') }
      }
    output.writeText(text)
    return PdfWriteSummary(added.size.toUInt(), output.length().toULong(), 0u)
  }

  @Synchronized
  override fun abort() {
    closed = true
  }

  companion object {
    const val HEADER = "FAKE-PDF"
  }
}
