package dev.davidv.translator.library.scan.recognize

import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedPage

/**
 * Reads the text of processed scan pages. Printed and handwriting recognizers implement it, so the
 * exporter and the review screen do not depend on which one runs.
 *
 * [id] and [version] are stored with every result, so a result made by another recognizer or an
 * older model can be told apart. [recognize] blocks for seconds; callers run it on the heavy-work
 * queue, one page at a time. It throws [uniffi.bindings.ScanException.Cancelled] when [cancel] is
 * set while it runs, and another exception when the page cannot be read.
 */
interface PageRecognizer {
  val id: String
  val version: String

  /** Whether [recognize] can run now, or which pack it needs first. */
  fun availability(): Availability

  suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage
}

/** Whether a [PageRecognizer] can run. */
sealed interface Availability {
  data object Ready : Availability

  /** Pack [packId] of [bytes] bytes (0 when unknown) must be downloaded first. */
  data class NeedsPack(
    val packId: String,
    val bytes: Long,
  ) : Availability

  /** This device or build cannot run the recognizer at all. */
  data object Unsupported : Availability
}

/**
 * A processed page image at [path], [width] x [height] pixels, of scan page [pageId]. [index] is the
 * page's place in the session (0-based), which lets a scripted test recognizer answer by page.
 */
data class ProcessedPage(
  val pageId: String,
  val path: String,
  val width: Int,
  val height: Int,
  val index: Int = 0,
)
