package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import uniffi.bindings.CancelToken
import uniffi.bindings.HandwritingOptions
import uniffi.bindings.LatinV5Models
import uniffi.bindings.RecognizedPage
import uniffi.bindings.recognizeHandwritingPage
import java.io.File

/**
 * Handwriting recognition of processed scan pages with the Latin v5 recognizer of the OCR quality
 * pack ([models]), sharing the book OCR engine's cached models (one model copy in memory).
 *
 * Every word comes back with a level from [options]' thresholds; the review screen shows the
 * doubtful ones. The user's own words ([userWords], from the user dictionary) count as known words
 * while a page is read, so a name the user added is not flagged again. Without the quality pack the
 * recognizer needs it first ([Availability.NeedsPack], [packBytes] its download size, 0 when
 * unknown). [governed] wraps the native call, so the app's engine memory budget counts the models
 * while they are loaded.
 *
 * [version] names the recognizer model by its file size and the two thresholds, so a stored result
 * read with another model or other thresholds is read again rather than reused.
 */
class HandwritingRecognizer(
  private val models: () -> OcrModelPaths?,
  private val options: () -> HandwritingOptions,
  private val userWords: suspend () -> List<String>,
  private val packBytes: () -> Long = { 0L },
  private val governed: (() -> RecognizedPage) -> RecognizedPage = { it() },
  private val native: (LatinV5Models, String, HandwritingOptions, List<String>, CancelToken) -> RecognizedPage = ::recognizeHandwritingPage,
) : PageRecognizer {
  override val id: String = ID

  /** `latin-v5:<recognizer file size>;t=<ok threshold>/<unreadable threshold>`. */
  override val version: String
    get() {
      val size = models()?.let { File(it.recognizer).length() } ?: 0L
      val current = options()
      return "$LATIN_V5_PREFIX$size;t=${current.okThreshold}/${current.unreadableThreshold}"
    }

  override fun availability(): Availability =
    if (models() != null) Availability.Ready else Availability.NeedsPack(OcrQualityPack.PACK_ID, packBytes())

  override suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage {
    val paths = models() ?: throw IllegalStateException("handwriting recognition needs the OCR quality pack")
    val latinV5 = LatinV5Models(detectorPath = paths.detector, recognizerPath = paths.recognizer, keysPath = paths.keys)
    val words = userWords()
    val current = options()
    return governed { native(latinV5, page.path, current, words, cancel) }
  }

  companion object {
    /** Recognizer id stored with every handwriting result; the same id the native recognizer reports. */
    const val ID = "handwriting-tr"
    private const val LATIN_V5_PREFIX = "latin-v5:"
  }
}
