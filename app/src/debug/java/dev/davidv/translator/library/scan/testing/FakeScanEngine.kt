package dev.davidv.translator.library.scan.testing

import android.graphics.BitmapFactory
import android.os.SystemClock
import dev.davidv.translator.library.scan.engine.ScanEngine
import uniffi.bindings.CancelToken
import uniffi.bindings.CancelTokenInterface
import uniffi.bindings.ColorMode
import uniffi.bindings.NoHandle
import uniffi.bindings.PageEncoding
import uniffi.bindings.PageWriteResult
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.PdfWriteSummary
import uniffi.bindings.ProcessRequest
import uniffi.bindings.ProcessedPageInfo
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanException
import uniffi.bindings.ScanPdfWriterInterface
import uniffi.bindings.WordLevel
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
 * - [detectLiveQuad] does the same for a camera frame and records the time of the call in
 *   [liveCalls] (milliseconds of `SystemClock.elapsedRealtime`), not in [calls].
 * - [processPage] copies the original to the output path (through a `.part` file) and reports
 *   the original's size; a cancelled token throws [ScanException.Cancelled] without output.
 * - [estimatePageBytes] is the file size.
 * - [openWriter] returns a [FakePdfWriter] that writes a small placeholder file on finish.
 * - [verifyPdf] accepts a placeholder whose page count matches.
 *
 * [calls] lists every call in order as `"<operation>:<file name>"`; [failProcess] makes
 * [processPage] throw [ScanException.Io] for the paths it matches, [failAddPage] does the same
 * for the writer's pages, and [failVerify] makes [verifyPdf] reject every file. [onAddPage] runs
 * inside every page write before it is recorded, so a test can hold the writer on a page.
 */
class FakeScanEngine(
  var quality: QuadQuality = QuadQuality.GOOD,
) : ScanEngine {
  var failProcess: (ProcessRequest) -> Boolean = { false }

  @Volatile var failAddPage: (PdfPageInput) -> Boolean = { false }

  @Volatile var failVerify: Boolean = false

  /** Called at the start of every [verifyPdf], on the calling thread; a test can block it there. */
  @Volatile var onVerify: () -> Unit = {}

  /** When true, every writer's [FakePdfWriter.abort] throws after it has cleaned up. */
  @Volatile var failAbort: Boolean = false

  @Volatile var onAddPage: (PdfPageInput) -> Unit = {}

  /** Writers opened so far, oldest first. */
  val writers: List<FakePdfWriter>
    get() = synchronized(recorded) { openedWriters.toList() }

  private val openedWriters = ArrayList<FakePdfWriter>()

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

  /** Times of the live frame analyses so far, oldest first. */
  val liveCalls: List<Long>
    get() = synchronized(liveTimes) { liveTimes.toList() }

  private val liveTimes = ArrayList<Long>()

  override fun detectLiveQuad(
    rgba: ByteArray,
    width: Int,
    height: Int,
  ): QuadDetection {
    synchronized(liveTimes) { liveTimes += SystemClock.elapsedRealtime() }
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
    val writer = FakePdfWriter(File(outputPath), meta, preset, { failAddPage(it) }, { onAddPage(it) }, { failAbort })
    synchronized(recorded) { openedWriters += writer }
    return writer
  }

  override fun verifyPdf(
    path: String,
    expectedPages: Int,
  ) {
    record("verify:${File(path).name}")
    onVerify()
    val file = File(path)
    if (failVerify) throw ScanException.Pdf("fake verify failure")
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
 * Collects pages and on [finish] writes a text placeholder (`%PDF-FAKE <pages>`, the title and one
 * line per page: file name, mode and the text-layer words) to the output path. Like the native writer it holds `<output>.part` from creation until
 * [finish] renames it or [abort] or a failed page write deletes it. Added pages must exist; a
 * cancelled token adds nothing.
 */
class FakePdfWriter(
  private val output: File,
  val meta: PdfMeta,
  val preset: QualityPreset,
  private val failAddPage: (PdfPageInput) -> Boolean = { false },
  private val onAddPage: (PdfPageInput) -> Unit = {},
  private val failAbort: () -> Boolean = { false },
) : ScanPdfWriterInterface {
  private val added = ArrayList<PdfPageInput>()
  private var closed = false

  /** The partial file this writer holds while it is open. */
  val part = File(output.path + ".part")

  init {
    part.writeText("$HEADER\n")
  }

  val pages: List<PdfPageInput>
    get() = synchronized(this) { added.toList() }

  /** True once [abort] ran or a page write failed. */
  val aborted: Boolean
    get() = synchronized(this) { wasAborted }

  private var wasAborted = false

  override fun addPage(
    page: PdfPageInput,
    cancel: CancelToken,
  ): PageWriteResult {
    onAddPage(page)
    synchronized(this) {
      if (closed) throw ScanException.InvalidInput("writer is closed")
      if (cancel.isCancelled()) throw ScanException.Cancelled()
      val source = File(page.processedPath)
      if (!source.isFile) throw ScanException.Io("not found")
      if (failAddPage(page)) {
        closed = true
        wasAborted = true
        part.delete()
        throw ScanException.Io("fake write failure")
      }
      if (page.mode == PdfPageMode.TEXT) {
        // As the native writer: a Text page needs the document's font and text of its own.
        if (meta.textFont == null) throw ScanException.InvalidInput("text pages need a font")
        if (page.textParagraphs.all { it.isBlank() }) throw ScanException.InvalidInput("text page has no text")
        val glyphs = meta.textGlyphs.orEmpty()
        if (page.textParagraphs.any { p -> p.any { !it.isWhitespace() && it !in glyphs } }) {
          throw ScanException.InvalidInput("text page holds characters not prepared")
        }
      }
      added += page
      return PageWriteResult(pdfPages(page).toUInt(), source.length().toULong(), hasTextLayer(page))
    }
  }

  @Synchronized
  override fun finish(): PdfWriteSummary {
    if (closed) throw ScanException.InvalidInput("writer is closed")
    if (added.isEmpty()) throw ScanException.InvalidInput("document has no pages")
    closed = true
    val text =
      buildString {
        append(HEADER).append(' ').append(added.sumOf(::pdfPages)).append('\n')
        append(meta.title).append('\n')
        added.forEach { page ->
          append(File(page.processedPath).name).append(' ').append(page.mode.name)
          if (page.mode == PdfPageMode.TEXT) {
            append(' ').append(page.textParagraphs.joinToString(" "))
            if (page.appendOriginal) append(" +original")
          }
          // The words of the text layer, so a test can read what the PDF would hold.
          page.recognized?.takeIf { hasTextLayer(page) }?.let { rec ->
            append(' ').append(
              rec.lines.joinToString(" ") { line ->
                line.words.filter {
                  it.level != WordLevel.UNREADABLE
                }.joinToString(" ") { it.text }
              },
            )
          }
          append('\n')
        }
      }
    part.writeText(text)
    if (!part.renameTo(output)) throw ScanException.Io("rename failed")
    return PdfWriteSummary(added.sumOf(::pdfPages).toUInt(), output.length().toULong(), added.count(::hasTextLayer).toUInt())
  }

  /** PDF pages one input takes: one, and one more for a Text page's appended original. */
  private fun pdfPages(page: PdfPageInput): Int = if (page.mode == PdfPageMode.TEXT && page.appendOriginal) 2 else 1

  /** A Hybrid page with a readable word, or a Text page, gets text, as the native writer decides. */
  private fun hasTextLayer(page: PdfPageInput): Boolean =
    page.mode == PdfPageMode.TEXT ||
      page.mode == PdfPageMode.HYBRID &&
      page.recognized?.lines.orEmpty().any { line -> line.words.any { it.level != WordLevel.UNREADABLE && it.text.isNotBlank() } }

  @Synchronized
  override fun abort() {
    closed = true
    wasAborted = true
    part.delete()
    if (failAbort()) throw ScanException.Io("fake abort failure")
  }

  companion object {
    /** Starts with the PDF signature, so the library accepts the placeholder as a PDF. */
    const val HEADER = "%PDF-FAKE"
  }
}
