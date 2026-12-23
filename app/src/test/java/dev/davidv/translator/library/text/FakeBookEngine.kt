package dev.davidv.translator.library.text

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Collections

/**
 * Scripted [BookEngine] for JVM tests. Layouts, OCR lines, language detection and translations
 * come from the public fields; every call is recorded.
 */
class FakeBookEngine : BookEngine {
  val layouts: MutableMap<Int, RawPageLayout> = mutableMapOf()
  var ocrResult: (Int) -> List<OcrTextLine> = { emptyList() }
  var ocrReady: Boolean = true
  var pairs: Set<Pair<String, String>> = emptySet()
  var translate: (String) -> String = { "tr:$it" }
  var detect: (String) -> String? = { null }
  var failTranslationWith: Exception? = null

  /** Applied to the list of translations before [translateOrdered] returns it. */
  var transformTranslations: (List<String>) -> List<String> = { it }
  var failLayoutsWith: Exception? = null

  /** What [outline] returns, unless [failOutlineWith] is set. */
  var outline: List<BookOutlineEntry> = emptyList()
  var failOutlineWith: Exception? = null
  val outlineCalls: MutableList<File> = mutableListOf()
  var version: String = "v1"

  /** Model version per pair; a pair without an entry uses [version]. */
  val versions: MutableMap<Pair<String, String>, String> = mutableMapOf()

  /** When set, [translateOrdered] blocks until it completes. */
  var translationGate: CompletableDeferred<Unit>? = null

  val layoutCalls: MutableList<List<Int>> = mutableListOf()
  val ocrCalls: MutableList<Pair<String?, OcrModelPaths?>> = mutableListOf()
  val ocrBitmapSizes: MutableList<Pair<Int, Int>> = mutableListOf()
  val translateCalls: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())

  /** Page index the next [ocrLines] call reads; [ocrResult] receives it. */
  var ocrPage: Int = 0

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> {
    layoutCalls += indices
    failLayoutsWith?.let { throw it }
    return indices.map { index ->
      layouts[index] ?: throw PageExtractionException("page $index is out of range")
    }
  }

  override fun outline(file: File): List<BookOutlineEntry> {
    outlineCalls += file
    failOutlineWith?.let { throw it }
    return outline
  }

  override fun ocrReady(): Boolean = ocrReady

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> {
    if (!ocrReady) throw MissingPackException(MissingPackKind.OCR, languageCode)
    ocrCalls += languageCode to models
    ocrBitmapSizes += bitmap.width to bitmap.height
    return ocrResult(ocrPage)
  }

  override fun detectLanguage(text: String): String? = detect(text)

  override fun canTranslate(
    from: String,
    to: String,
  ): Boolean = (from to to) in pairs

  override fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String> {
    translateCalls += texts
    translationGate?.let { gate -> runBlocking { gate.await() } }
    failTranslationWith?.let { throw it }
    if ((from to to) !in pairs) throw MissingPackException(MissingPackKind.TRANSLATION, from)
    return transformTranslations(texts.map { if (it.isBlank()) it else translate(it) })
  }

  override fun modelVersion(
    from: String,
    to: String,
  ): String = versions[from to to] ?: version

  override fun releaseOcr() = Unit
}
