package dev.davidv.translator.library.text

import dev.davidv.translator.library.ottoman.GateResult
import dev.davidv.translator.library.reader.PdfRect
import kotlinx.serialization.Serializable

/**
 * One PDF text line in points (top-left origin). `charX0` and `charX1` hold one entry per UTF-16
 * unit of [text]: a character outside the BMP repeats its edges for both surrogate units, so
 * `charX0[i]` is always the left edge of `text[i]`. [charSize] and [charBaseline] follow the same
 * rule for each glyph's size and baseline; they are empty when the source has no per-glyph
 * metrics (OCR), so a raised reference mark can only be told apart on a text layer.
 * [unmappedGlyphs] holds the distinct source glyph ids of the glyphs the font maps to no character,
 * each written as U+FFFD in [text]; it is empty for OCR.
 */
data class RawLine(
  val text: String,
  val x0: Float,
  val y0: Float,
  val x1: Float,
  val y1: Float,
  val fontSize: Float,
  val baseline: Float,
  val charX0: List<Float>,
  val charX1: List<Float>,
  val charSize: List<Float> = emptyList(),
  val charBaseline: List<Float> = emptyList(),
  val unmappedGlyphs: List<Int> = emptyList(),
)

data class RawBlock(
  val lines: List<RawLine>,
)

/** Layout of one PDF page as the native extractor reports it, before furniture is classified. */
data class RawPageLayout(
  val pageIndex: Int,
  val widthPt: Float,
  val heightPt: Float,
  val imageCoverage: Float,
  val imagePxPerPt: Float,
  val blocks: List<RawBlock>,
)

/** Where the text of a page came from. */
@Serializable
enum class PageOrigin { TEXT, OCR, EMPTY }

/** One body or furniture line of a page, in PDF points; char edges follow [RawLine]. */
@Serializable
data class TextLine(
  val text: String,
  val rect: PdfRect,
  val fontSize: Float,
  val baseline: Float,
  val blockIndex: Int,
  val charX0: List<Float>,
  val charX1: List<Float>,
)

/**
 * Text of one page. [geometryTrusted] is false when line positions could not be matched to the
 * rendered page. [ocrModel] names the recognizer for OCR pages: `"latin-v5"` or `"default"`.
 * [ocrRecommended] is true when the page is mostly image and its text came from a short text
 * layer only because no OCR engine was installed; OCR would likely read more. [textDamaged] is
 * true when the text layer's font maps many glyphs to no letter (see
 * [TextNormalizer.hasDamagedGlyphs]), so letters and spaces are missing from the text.
 *
 * [wordLevels] holds the recognizer's confidence for words of an Ottoman OCR page, null when the
 * recognizer gives none. [gate] is the Ottoman text-layer quality result, null when the gate did
 * not run. Both fields are optional so text stored before them still decodes.
 *
 * [readOnRequest] is true for an Ottoman page the user asked to recognize again while its text
 * layer held letters, so the reader can offer to go back to that layer.
 */
@Serializable
data class PageText(
  val pageIndex: Int,
  val origin: PageOrigin,
  val lines: List<TextLine>,
  val furniture: List<TextLine>,
  val geometryTrusted: Boolean = true,
  val ocrModel: String? = null,
  val ocrRecommended: Boolean = false,
  val textDamaged: Boolean = false,
  val wordLevels: List<WordLevelSpan>? = null,
  val gate: GateResult? = null,
  val readOnRequest: Boolean = false,
)

/**
 * Confidence of one recognized word: UTF-16 range [start, end) of `PageText.lines[line].text`.
 * [level] is `OK`, `CHECK` or `UNREADABLE`.
 */
@Serializable
data class WordLevelSpan(
  val line: Int,
  val start: Int,
  val end: Int,
  val level: String,
)

/** One OCR line in bitmap pixels (top-left origin). */
data class OcrTextLine(
  val text: String,
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
  val confidence: Float,
)

/** Absolute paths of the PP-OCRv5 Latin model files. */
data class OcrModelPaths(
  val detector: String,
  val recognizer: String,
  val keys: String,
)

enum class MissingPackKind { TRANSLATION, OCR }

/** A model pack needed for the request is not installed; [sourceLanguage] names the language it serves. */
class MissingPackException(
  val kind: MissingPackKind,
  val sourceLanguage: String?,
) : Exception("missing ${kind.name.lowercase()} pack for ${sourceLanguage ?: "unknown language"}")

/**
 * Why a page's text or translation could not be made, as the reader names it to the user. The
 * exception text stays in the log only, so no English message or book text reaches the screen.
 * [ENGINE_STUCK]: text reading or OCR is held by native calls past their time limit, and only a
 * new process frees it.
 */
enum class FailureReason { FILE_UNREADABLE, PASSWORD, OCR_FAILED, TRANSLATION_FAILED, INTERNAL, ENGINE_STUCK }

/**
 * Page text could not be read, either from the PDF text layer or by OCR; [reason] is what the
 * reader shows. [message] is for the log and never holds book text.
 */
class PageExtractionException(
  message: String,
  cause: Throwable? = null,
  val reason: FailureReason = FailureReason.FILE_UNREADABLE,
  /** The call ran past its time limit; the same request may succeed later, so its result is not kept. */
  val timedOut: Boolean = false,
  /**
   * The page was not judged: the call ran out of time or memory, so a later try may read it. A
   * false value with [FailureReason.OCR_FAILED] means OCR ran and could not read the writing.
   */
  val retryable: Boolean = timedOut,
) : Exception(message, cause)

/** The translation engine failed for an installed language pair. */
class TranslationFailedException(
  message: String,
  cause: Throwable? = null,
) : Exception(message, cause)
