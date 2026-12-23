package dev.davidv.translator.library

import android.graphics.Bitmap
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.BookOutlineEntry
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrTextLine
import dev.davidv.translator.library.text.RawPageLayout
import java.io.File
import java.util.Collections

/**
 * Book engine for instrumented tests: page text, OCR and language detection come from [real], and
 * translation is scripted. A translation wraps each text in "⟦" and "⟧", so tests can tell
 * translations from sources without translation models on the device. Only the pairs in [pairs]
 * translate; [ocrReadyValue] decides whether OCR counts as installed.
 */
class ScriptedBookEngine(
  private val real: BookEngine,
  @Volatile var pairs: Set<Pair<String, String>>,
  @Volatile var ocrReadyValue: Boolean = false,
) : BookEngine {
  /** Every translated batch, in call order. */
  val translateCalls: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> = real.pageLayouts(file, indices)

  override fun outline(file: File): List<BookOutlineEntry> = real.outline(file)

  override fun ocrReady(): Boolean = ocrReadyValue

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> = real.ocrLines(bitmap, languageCode, models)

  override fun detectLanguage(text: String): String? = real.detectLanguage(text)

  override fun canTranslate(
    from: String,
    to: String,
  ): Boolean = (from to to) in pairs

  override fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String> {
    if ((from to to) !in pairs) throw MissingPackException(MissingPackKind.TRANSLATION, from)
    translateCalls += texts
    return texts.map { if (it.isBlank()) it else "⟦$it⟧" }
  }

  override fun modelVersion(
    from: String,
    to: String,
  ): String = "scripted"

  override fun releaseOcr() = real.releaseOcr()
}
