package dev.davidv.translator.library.text

import android.graphics.Bitmap
import java.io.File

/**
 * Text extraction, OCR, language detection and translation for book pages. Every call blocks and
 * may take seconds, so callers run it off the main thread.
 */
interface BookEngine {
  /**
   * Layouts of the pages in [indices] (0-based), in the same order.
   *
   * @throws PageExtractionException when an index is negative or out of range, the file cannot
   *   be opened, or a page cannot be read.
   */
  fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout>

  /**
   * Table of contents of [file], flattened in reading order. Entries that do not point at a page
   * of the file are left out.
   *
   * @throws PageExtractionException when the file cannot be opened or its outline cannot be read.
   */
  fun outline(file: File): List<BookOutlineEntry>

  /** Whether an OCR detector and recognizer are installed. */
  fun ocrReady(): Boolean

  /**
   * OCR lines of [bitmap] in its pixel coordinates.
   *
   * [bitmap] must be a software `ARGB_8888` bitmap filled opaque white before the page was drawn
   * on it: transparent pixels read as black and the detector then finds no text. Pass [models]
   * whenever the Latin v5 files are installed and the book is in a Latin-script language; every
   * line is then read with that recognizer and the catalog OCR engine is never loaded.
   *
   * @throws MissingPackException when the needed OCR models are not installed.
   * @throws PageExtractionException when [bitmap] breaks these preconditions or OCR fails.
   */
  fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine>

  /** Language code of [text] among every catalog language, or null when it cannot be decided. */
  fun detectLanguage(text: String): String?

  fun canTranslate(
    from: String,
    to: String,
  ): Boolean

  /**
   * One translation per entry of [texts], in the same order; blank entries come back unchanged.
   *
   * @throws MissingPackException when the pair is not installed.
   * @throws TranslationFailedException for any other engine failure.
   */
  fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String>

  /**
   * Identity of the installed model files that translate [from] into [to]; a translation cached
   * under another identity is stale. It changes only when a pack used for this pair changes.
   */
  fun modelVersion(
    from: String,
    to: String,
  ): String

  /** Frees the cached OCR engines; the next [ocrLines] call loads them again. */
  fun releaseOcr()
}
