package dev.davidv.translator.library.scan.testing

import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.ScanException
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * A [PageRecognizer] with scripted results and no native code, for tests and debug screens.
 *
 * Page [ProcessedPage.index] reads as [pages] at that index, with its boxes scaled from the
 * scripted page size to the processed page's size, so the text layer lands on the same spots
 * whatever the processed resolution. An index in [fail] throws [ScanException.Io], an index in
 * [failModel] throws [ScanException.Model] (a model that cannot be loaded), an index in
 * [failEngine] throws [ScanException.Engine] (loaded models failing, as when memory runs out); an index with
 * no script reads as a page without lines. A cancelled token throws [ScanException.Cancelled].
 * [availability] is what [availability] returns. [calls] lists the indexes read, in order.
 */
class ScriptedRecognizer(
  private val pages: Map<Int, RecognizedPage>,
  private val fail: Set<Int> = emptySet(),
  private val failModel: Set<Int> = emptySet(),
  private val failEngine: Set<Int> = emptySet(),
  @Volatile var available: Availability = Availability.Ready,
  override val id: String = "scripted",
  override val version: String = "1",
) : PageRecognizer {
  private val recorded = ArrayList<Int>()

  val calls: List<Int>
    get() = synchronized(recorded) { recorded.toList() }

  override fun availability(): Availability = available

  override suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage {
    synchronized(recorded) { recorded += page.index }
    if (cancel.isCancelled()) throw ScanException.Cancelled()
    if (page.index in fail) throw ScanException.Io("scripted failure")
    if (page.index in failModel) throw ScanException.Model("scripted model failure")
    if (page.index in failEngine) throw ScanException.Engine("scripted engine failure")
    val script = pages[page.index] ?: return RecognizedPage(id, version, page.width.toUInt(), page.height.toUInt(), emptyList())
    val sx = if (script.width > 0u) page.width.toFloat() / script.width.toFloat() else 1f
    val sy = if (script.height > 0u) page.height.toFloat() / script.height.toFloat() else 1f
    return RecognizedPage(
      recognizerId = id,
      recognizerVersion = version,
      width = page.width.toUInt(),
      height = page.height.toUInt(),
      lines =
        script.lines.map { line ->
          RecognizedLine(
            words = line.words.map { word -> RecognizedWord(word.text, word.quad.scaled(sx, sy), word.confidence, word.level) },
            direction = line.direction,
            script = line.script,
            lineConfidence = line.lineConfidence,
            quad = line.quad.scaled(sx, sy),
          )
        },
    )
  }

  private fun DocumentQuad.scaled(
    sx: Float,
    sy: Float,
  ): DocumentQuad {
    fun DocumentPoint.scaled() = DocumentPoint(x * sx, y * sy)
    return DocumentQuad(topLeft.scaled(), topRight.scaled(), bottomRight.scaled(), bottomLeft.scaled())
  }
}
