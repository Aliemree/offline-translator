package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import uniffi.bindings.CancelToken
import uniffi.bindings.HandwritingOptions
import uniffi.bindings.LatinV5Models
import uniffi.bindings.RecognizedPage
import uniffi.bindings.WordList
import uniffi.bindings.recognizeHandwritingPage
import java.io.File

/**
 * Handwriting recognition of processed scan pages with the Latin v5 recognizer of the OCR quality
 * pack ([models]), sharing the book OCR engine's cached models (one model copy in memory).
 *
 * Every word comes back with a level from [options]' thresholds; the review screen shows the
 * doubtful ones. The user's own words ([userWords], from the user dictionary) count as known words
 * while a page is read, so a name the user added is not flagged again. With the Turkish word list
 * installed ([wordList], handed back through [wordListDone] after the page), a word found in it is trusted more and a word with letters missing from it
 * is flagged sooner; without it the recognizer reads pages the same way, minus that evidence. Without the quality pack the
 * recognizer needs it first ([Availability.NeedsPack], [packBytes] its download size, 0 when
 * unknown). [governed] wraps the native call, so the app's engine memory budget counts the models
 * while they are loaded.
 *
 * [version] names the recognizer model by its file size, the two thresholds, whether the lines of
 * ruled paper are removed before reading ([HandwritingOptions.removeRules]) and, when it opens and
 * takes part, the word list by its size ([wordListBytes], 0 otherwise), so a stored result read with
 * another model, other thresholds, the other ruled-paper setting or another word list is read again
 * rather than reused. Pages the
 * user corrected in review keep their words whatever the version (see the exporter).
 */
class HandwritingRecognizer(
  private val models: () -> OcrModelPaths?,
  private val options: () -> HandwritingOptions,
  private val userWords: suspend () -> List<String>,
  private val packBytes: () -> Long = { 0L },
  private val governed: (() -> RecognizedPage) -> RecognizedPage = { it() },
  private val wordList: () -> WordList? = { null },
  private val wordListDone: (WordList?) -> Unit = {},
  private val wordListBytes: () -> Long = { 0L },
  private val native: (LatinV5Models, String, HandwritingOptions, WordList?, List<String>, CancelToken) -> RecognizedPage =
    ::recognizeHandwritingPage,
) : PageRecognizer {
  override val id: String = ID

  /** `latin-v5:<recognizer file size>;t=<ok threshold>/<unreadable threshold>[;r][;w=<word list size>]`, `r` when ruled lines are removed. */
  override val version: String
    get() {
      val size = models()?.let { File(it.recognizer).length() } ?: 0L
      val current = options()
      val list = wordListBytes()
      val listPart = if (list > 0) ";w=$list" else ""
      val rulesPart = if (current.removeRules) ";r" else ""
      return "$LATIN_V5_PREFIX$size;t=${current.okThreshold}/${current.unreadableThreshold}$rulesPart$listPart"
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
    val list = wordList()
    try {
      return governed { native(latinV5, page.path, current, list, words, cancel) }
    } finally {
      wordListDone(list)
    }
  }

  companion object {
    /** Recognizer id stored with every handwriting result; the same id the native recognizer reports. */
    const val ID = "handwriting-tr"
    private const val LATIN_V5_PREFIX = "latin-v5:"
  }
}
