package dev.davidv.translator.library.scan.session

import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.files.RejectReason
import java.io.InputStream

/** What a scan session holds; stored by name in `scan_sessions.kind`. */
enum class ScanKind { DOCUMENT, HANDWRITING }

/** Lifecycle of a scan session; stored by name in `scan_sessions.state`. */
enum class ScanState { DRAFT, EXPORTING, DONE }

/** How far the user checked a page's recognized text; stored by name in `scan_pages.reviewState`. */
enum class ReviewState { NOT_REVIEWED, PARTIAL, REVIEWED }

/** Outcome of the last text recognition of a page; stored by name in `scan_pages.recognitionStatus`. */
enum class RecognitionStatus { NONE, DONE, FAILED, CANCELLED, NO_PACK, NO_TEXT }

val ScanSessionEntity.scanKind: ScanKind get() = ScanKind.valueOf(kind)

val ScanSessionEntity.scanState: ScanState get() = ScanState.valueOf(state)

/** Result of adding or replacing one page image. */
sealed interface AddPageResult {
  data class Added(
    val page: ScanPageEntity,
  ) : AddPageResult

  /** The image could not be read or is not a supported format; nothing was stored. */
  data class Rejected(
    val reason: RejectReason,
  ) : AddPageResult

  /** The session already has [ScanRepository.MAX_PAGES] pages; nothing was written. */
  data object SessionFull : AddPageResult

  /** Free storage is below the safety margin or ran out while writing; nothing was kept. */
  data object NoSpace : AddPageResult

  /** The image was read but storing the page failed for another storage reason; nothing was kept. */
  data object WriteFailed : AddPageResult
}

/** An image chosen in the system picker; [open] is called once and its stream closed by the reader. */
class PickedImage(
  val open: () -> InputStream,
  val mimeType: String?,
)

/**
 * Outcome of importing picked images. [rejected] counts unreadable or unsupported images, of which
 * [tooLarge] were over the source size limit. [stoppedFull], [stoppedNoSpace] and
 * [stoppedWriteFailed] say that the remaining images were not tried because the session reached
 * its page limit, storage ran low, or a page could not be written for another storage reason.
 * [stoppedSessionClosed] says the same when the session stopped being a draft (its export
 * started or it was finished) or was deleted while the import ran.
 */
data class ImportPickedResult(
  val added: Int,
  val rejected: Int,
  val stoppedFull: Boolean,
  val tooLarge: Int = 0,
  val stoppedNoSpace: Boolean = false,
  val stoppedWriteFailed: Boolean = false,
  val stoppedSessionClosed: Boolean = false,
)
