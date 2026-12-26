package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.library.scan.lexicon.TurkishDottedI
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import uniffi.bindings.CancelToken
import uniffi.bindings.LatinV5Models
import uniffi.bindings.RecognizedPage
import uniffi.bindings.WordList
import java.io.File

/**
 * Printed text recognition of processed scan pages with the book OCR engine, sharing its cached
 * models with the reader (one model copy in memory).
 *
 * With the OCR quality pack installed ([models]) every line is read by the Latin v5 recognizer,
 * which reads Turkish letters best; otherwise by the catalog's installed OCR engine, for
 * [language] or per line by script when [language] is null. The catalog engine counts only when
 * [latinRecognizerInstalled]: its detector, installed with any OCR pack, finds lines but cannot
 * read Latin text without the Latin recognizer. Without either the recognizer needs the pack
 * ([Availability.NeedsPack], [packBytes] its download size, 0 when unknown).
 *
 * [governed] wraps the native call, so the app's engine memory budget counts the OCR models while
 * they are loaded. With the Turkish word list installed ([wordList], handed back through
 * [wordListDone] after each page) the dots of i and ı the recognizer misread are put back in each
 * word ([TurkishDottedI]).
 */
class PrintedRecognizer(
  private val catalog: () -> LanguageCatalog,
  private val models: () -> OcrModelPaths?,
  private val language: String?,
  private val packBytes: () -> Long = { 0L },
  private val governed: (() -> RecognizedPage) -> RecognizedPage = { it() },
  private val latinRecognizerInstalled: () -> Boolean,
  private val wordList: () -> WordList? = { null },
  private val wordListDone: (WordList?) -> Unit = {},
) : PageRecognizer {
  override val id: String = ID

  /** `latin-v5:<recognizer file size>` with the quality pack, else [CATALOG_VERSION]. */
  override val version: String
    get() = models()?.let { LATIN_V5_PREFIX + File(it.recognizer).length() } ?: CATALOG_VERSION

  override fun availability(): Availability =
    if (models() != null || latinRecognizerInstalled()) Availability.Ready else Availability.NeedsPack(OcrQualityPack.PACK_ID, packBytes())

  override suspend fun recognize(
    page: ProcessedPage,
    cancel: CancelToken,
  ): RecognizedPage {
    val latinV5 = models()?.let { LatinV5Models(detectorPath = it.detector, recognizerPath = it.recognizer, keysPath = it.keys) }
    val current = catalog()
    val read = governed { current.recognizePrintedPage(page.path, language, latinV5, cancel) }
    val list = wordList() ?: return read
    return try {
      val known: (String) -> Boolean = list::contains
      read.copy(
        lines = read.lines.map { line -> line.copy(words = line.words.map { it.copy(text = TurkishDottedI.fixWord(it.text, known)) }) },
      )
    } finally {
      wordListDone(list)
    }
  }

  companion object {
    /** Recognizer id stored with every printed result; the same id the native recognizer reports. */
    const val ID = "printed-ppocr"
    private const val LATIN_V5_PREFIX = "latin-v5:"

    /**
     * Catalog results whose Arabic-Indic and Persian digit runs are in reading order. Pages stored
     * under an older catalog version are recognized again instead of reused, so one document never
     * mixes both digit orders.
     */
    const val CATALOG_VERSION = "catalog-3"

    /** Catalog versions stored under earlier digit-run reading rules. */
    private val OLDER_CATALOG_VERSIONS = setOf("catalog", "ppocr-catalog", "catalog-2")

    /** True when [version], a stored recognizer version, says the catalog recognizer read the text. */
    fun readByCatalog(version: String?): Boolean = version == CATALOG_VERSION || version in OLDER_CATALOG_VERSIONS
  }
}
