package dev.davidv.translator.library.translate

import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaSegmentView
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageSpan

/** Which panels the reader shows: the PDF page, the text pane, or both side by side. */
enum class ViewMode { ORIGINAL, PANE, BOTH }

/**
 * What the pane waits for: the book's language, the page's text, OCR of a scanned page, or the
 * cached translations of the page. Translation by the engine shows as `Ready(translating = true)`.
 */
enum class LoadingStage { LANGUAGE, PAGE_TEXT, OCR, TRANSLATION }

/** Which step failed; a [LANGUAGE] failure names no reason to the user, only the log does. */
enum class FailedStep { LANGUAGE, PAGE_TEXT, TRANSLATION }

/**
 * One sentence of the pane. [translation] is null while it is being translated, for a book that
 * is not translated, and when [status] is [TranslationStatus.FAILED]; the pane then shows
 * [source]. [paragraphIndex] only orders paragraphs within one page result and is never a key.
 * [ota] is the Ottoman original of a sentence in Arabic script of an Ottoman book, drawn right to
 * left with the recognizer's marks; null for any other sentence.
 */
data class PaneSegment(
  val id: String,
  val source: String,
  val translation: String?,
  val paragraphIndex: Int,
  val pageSpans: List<PageSpan>,
  val status: TranslationStatus? = null,
  val ota: OtaSegmentView? = null,
)

/**
 * What the pane says about a page of an Ottoman book. [recognized] is true when the page was read
 * from its image by the Ottoman recognizer, [checkWords] how many marked words its sentences show,
 * and [gateRejected] true when the page has a text layer the quality gate rejected, which the user
 * may choose to use instead unless [layerUsable] is false (a layer without a single letter).
 * [layerKept] is true when the page shows such a rejected layer because the book trusts its text
 * layers, a choice the user may undo. [layerUntrusted] is true when the page shows a rejected layer
 * for any other reason (no recognizer, or one that read no word). [readOnRequest] is true when the
 * user asked to recognize a page whose layer passed the gate, which the user may undo.
 * [lexicon] is the state of the lexicon pack the Latin layer was read with, [lexiconReleased]
 * whether that pack can be downloaded, and [guessWords] how many words of the Latin layer are
 * reading guesses. [machineRead] is true when the Kraken recognizer read the page from its image,
 * or when the page shows the text layer of a book the app's scanner made: unmarked words may be wrong too, so the pane
 * tells the reader to check the whole page. [fallbackRecognizer] is true when a page was read
 * from its image without the Ottoman printed-page recognizer (Kraken): its note says the reading
 * quality is low and stands in for the machine-reading note.
 */
data class OtaPageInfo(
  val recognized: Boolean,
  val checkWords: Int,
  val gateRejected: Boolean,
  val layerKept: Boolean = false,
  val layerUsable: Boolean = true,
  val layerUntrusted: Boolean = false,
  val readOnRequest: Boolean = false,
  val lexicon: LexiconState = LexiconState.INSTALLED,
  val lexiconReleased: Boolean = false,
  val guessWords: Int = 0,
  val unmatchedFixes: Int = 0,
  val machineRead: Boolean = false,
  val fallbackRecognizer: Boolean = false,
)

/** A note of the Latin layer the screen announces once. */
enum class OtaMessage { SAVED, }

sealed interface PaneState {
  data class Loading(
    val pageIndex: Int,
    val stage: LoadingStage,
  ) : PaneState

  /**
   * [translating] is true while the translations of [segments] are still being made.
   * [textDamaged] is true when the page's PDF font loses letters (see
   * [dev.davidv.translator.library.text.PageText.textDamaged]). [ota] is set for every page of an
   * Ottoman book.
   */
  data class Ready(
    val pageIndex: Int,
    val segments: List<PaneSegment>,
    val translating: Boolean,
    val ocrQualityLow: Boolean,
    val textDamaged: Boolean = false,
    val ota: OtaPageInfo? = null,
  ) : PaneState

  /** [sourceLanguage] is the catalog code of the book's language when it is known. */
  data class MissingPack(
    val pageIndex: Int,
    val kind: MissingPackKind,
    val sourceLanguage: String?,
  ) : PaneState

  /**
   * [segments] holds the untranslated sentences when only the translation failed. [reason] is
   * shown in the user's language; the exception itself is only logged. [retryable] marks a
   * failure that says nothing about the page itself (out of time or memory), so a later try may
   * succeed.
   */
  data class Failed(
    val pageIndex: Int,
    val reason: FailureReason,
    val segments: List<PaneSegment>,
    val step: FailedStep = if (segments.isEmpty()) FailedStep.PAGE_TEXT else FailedStep.TRANSLATION,
    val retryable: Boolean = false,
  ) : PaneState

  data class EmptyPage(
    val pageIndex: Int,
  ) : PaneState

  /** The book's language could not be detected; the user has to choose it. */
  data object LanguageUnknown : PaneState
}

/**
 * The pane's own pack download: [Confirm] asks before anything is downloaded, [Running] shows
 * [Running.percent] of the offer's bytes, and [Failed] offers to try again.
 */
sealed interface PackDownload {
  data object Idle : PackDownload

  data class Confirm(
    val offer: PackOffer,
  ) : PackDownload

  data class Running(
    val offer: PackOffer,
    val percent: Int,
  ) : PackDownload

  data class Failed(
    val offer: PackOffer,
  ) : PackDownload
}

/** Highlight boxes of the selected sentence, only on pages whose text geometry is trusted. */
data class SegmentSelection(
  val segmentId: String,
  val rectsByPage: Map<Int, List<PdfRect>>,
)

/** [sourceLanguage] is a catalog code, or null while the language is unknown. */
data class BookTextSettings(
  val sourceLanguage: String?,
  val translate: Boolean,
  val viewMode: ViewMode,
)

/**
 * The panels to show. The stored or default setting decides once it is known. Before that the
 * page is shown alone while the language is still being worked out, and both panels as soon as
 * the language step needs the user (unknown language, missing OCR pack, failure), so the pane
 * that offers the choice or the download is on screen.
 */
fun effectiveViewMode(
  settings: BookTextSettings?,
  pane: PaneState,
): ViewMode {
  if (settings != null) return settings.viewMode
  return when (pane) {
    is PaneState.LanguageUnknown, is PaneState.MissingPack, is PaneState.Failed -> ViewMode.BOTH
    else -> ViewMode.ORIGINAL
  }
}
