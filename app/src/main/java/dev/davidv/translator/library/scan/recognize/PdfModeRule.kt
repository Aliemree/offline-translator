package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanKind
import uniffi.bindings.PdfPageMode
import uniffi.bindings.RecognizedPage
import uniffi.bindings.WordLevel

/** Why the automatic rule chose a page's PDF mode. */
enum class AutoReason { NO_RECOGNITION, FAILED, CANCELLED, NO_PACK, NO_TEXT, PRINTED_OK, HANDWRITING_OK, HANDWRITING_REVIEWED }

/**
 * The PDF mode of one page and why. [suggestText] says that the page is clean enough for a Text
 * page and the user may be offered one; it is never chosen automatically.
 */
data class ModeDecision(
  val mode: PdfPageMode,
  val reason: AutoReason,
  val suggestText: Boolean,
)

/**
 * The PDF mode of a scan page from its recognition.
 *
 * | Page | Mode |
 * |---|---|
 * | no recognition, failed, cancelled, no pack, no text | Image |
 * | printed text recognized | Hybrid |
 * | handwriting recognized, reviewed or not | Hybrid |
 * | handwriting reviewed with at most 2 % of its words flagged | Hybrid, Text suggested |
 *
 * An Image page has no text layer, so it is never shown with text that was not read. A user's
 * [override] always wins, except Text where the PDF cannot be written in Text mode
 * ([textModeAvailable] false): the page then gets its automatic mode. No automatic path gives
 * Text, so handwriting nobody checked never becomes a page of plain, unmarked text.
 */
object PdfModeRule {
  /** Share of flagged words (CHECK and UNREADABLE) up to which a reviewed page suggests Text: 1/50 = 2 %. */
  private const val FLAGGED_PER_SUGGESTION = 50

  fun decide(
    status: RecognitionStatus,
    kind: ScanKind,
    recognized: RecognizedPage?,
    review: ReviewState,
    override: PdfPageMode?,
    textModeAvailable: Boolean,
  ): ModeDecision {
    val auto = automatic(status, kind, recognized, review, textModeAvailable)
    return when {
      override == null -> auto
      override == PdfPageMode.TEXT && !textModeAvailable -> auto
      else -> auto.copy(mode = override)
    }
  }

  private fun automatic(
    status: RecognitionStatus,
    kind: ScanKind,
    recognized: RecognizedPage?,
    review: ReviewState,
    textModeAvailable: Boolean,
  ): ModeDecision {
    val image = { reason: AutoReason -> ModeDecision(PdfPageMode.IMAGE, reason, false) }
    return when (status) {
      RecognitionStatus.NONE -> image(AutoReason.NO_RECOGNITION)
      RecognitionStatus.FAILED -> image(AutoReason.FAILED)
      RecognitionStatus.CANCELLED -> image(AutoReason.CANCELLED)
      RecognitionStatus.NO_PACK -> image(AutoReason.NO_PACK)
      RecognitionStatus.NO_TEXT -> image(AutoReason.NO_TEXT)
      RecognitionStatus.DONE ->
        when {
          recognized == null || !hasWritableWords(recognized) -> image(AutoReason.NO_TEXT)
          kind == ScanKind.DOCUMENT -> ModeDecision(PdfPageMode.HYBRID, AutoReason.PRINTED_OK, false)
          review == ReviewState.REVIEWED && fewFlags(recognized) ->
            ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_REVIEWED, textModeAvailable)
          else -> ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_OK, false)
        }
    }
  }

  /**
   * True when [page] has text worth a text layer: readable words of at least [MIN_WORD_LETTERS]
   * letters that hold [MIN_PAGE_LETTERS] letters together. A page whose only words are single
   * letters, marks or one short fragment (noise on a photo, a blank page read as `l` or `|`, a
   * stray `nee` read on a page of another script) is kept a picture, so the reader never shows or
   * reads that noise as the page's text.
   */
  fun hasWritableWords(page: RecognizedPage): Boolean =
    page.lines.sumOf { line ->
      line.words
        .filter { it.level != WordLevel.UNREADABLE }
        .map { word -> word.text.count(Char::isLetter) }
        .filter { it >= MIN_WORD_LETTERS }
        .sum()
    } >= MIN_PAGE_LETTERS

  private const val MIN_WORD_LETTERS = 2
  private const val MIN_PAGE_LETTERS = 4

  /** Number of words of [page] marked CHECK or UNREADABLE. */
  fun flaggedWords(page: RecognizedPage): Int = page.lines.sumOf { line -> line.words.count { it.level != WordLevel.OK } }

  private fun fewFlags(page: RecognizedPage): Boolean {
    val total = page.lines.sumOf { it.words.size }
    return total > 0 && flaggedWords(page) * FLAGGED_PER_SUGGESTION <= total
  }
}
