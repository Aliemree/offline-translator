package dev.davidv.translator.library.text

import android.graphics.Bitmap
import android.graphics.Color
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.NativeBitmap
import dev.davidv.translator.NativeLanguageRuntime
import uniffi.bindings.BookExtractException
import uniffi.bindings.CatalogException
import uniffi.bindings.LatinV5Models
import uniffi.bindings.PageLayout
import uniffi.bindings.releaseBookOcrCache
import java.io.File

/**
 * [BookEngine] backed by the native bindings and the live catalog session. [indexJson] returns
 * the catalog index the session reads; it locates the installed files of a translation pair.
 * [revision] changes whenever the catalog is published or pack files change (see
 * [dev.davidv.translator.CatalogRepository.revision]); model versions are kept per pair until it
 * changes, so cached translations are looked up without reading pack files on every request.
 */
class NativeBookEngine(
  private val catalog: () -> LanguageCatalog,
  private val indexJson: () -> String,
  revision: () -> Long,
) : BookEngine {
  private val languageRuntime = NativeLanguageRuntime()
  private val modelVersions = RevisionCache<Pair<String, String>, String>(revision)

  override fun pageLayouts(
    file: File,
    indices: List<Int>,
  ): List<RawPageLayout> {
    if (indices.any { it < 0 }) throw PageExtractionException("page indices must be non-negative: $indices")
    return try {
      uniffi.bindings
        .pageLayouts(file.absolutePath, indices.map { it.toUInt() })
        .map { it.toRaw() }
    } catch (e: BookExtractException) {
      val reason = if (e is BookExtractException.NeedsPassword) FailureReason.PASSWORD else FailureReason.FILE_UNREADABLE
      throw PageExtractionException(e.describe(), e, reason)
    } catch (e: IllegalArgumentException) {
      // Character edges that do not match the line text cannot be placed on the page.
      throw PageExtractionException("page layout is inconsistent: ${e.message}", e)
    }
  }

  override fun outline(file: File): List<BookOutlineEntry> =
    try {
      uniffi.bindings
        .bookOutline(file.absolutePath)
        .map { BookOutlineEntry(it.title, it.pageIndex.toInt(), it.depth.toInt()) }
    } catch (e: BookExtractException) {
      val reason = if (e is BookExtractException.NeedsPassword) FailureReason.PASSWORD else FailureReason.FILE_UNREADABLE
      throw PageExtractionException(e.describe(), e, reason)
    } catch (e: Exception) {
      // A native panic reaches Kotlin as uniffi's InternalException; a broken outline must not
      // escape as anything but an unreadable file.
      throw PageExtractionException("PDF outline could not be read: ${e.message}", e)
    }

  override fun ocrReady(): Boolean = catalog().ocrEngineReady()

  override fun ocrLines(
    bitmap: Bitmap,
    languageCode: String?,
    models: OcrModelPaths?,
  ): List<OcrTextLine> {
    if (bitmap.isRecycled) throw ocrFailure("OCR bitmap is recycled")
    if (bitmap.config != Bitmap.Config.ARGB_8888) {
      throw ocrFailure("OCR bitmap must be ARGB_8888, was ${bitmap.config}")
    }
    // Page margins are blank, so a transparent corner means the bitmap was not filled white
    // before rendering; the detector would see a black page and return no lines.
    if (Color.alpha(bitmap.getPixel(0, 0)) != OPAQUE) {
      throw ocrFailure("OCR bitmap must be filled opaque white before rendering")
    }
    val address = NativeBitmap.lockPixels(bitmap)
    if (address == 0L) throw ocrFailure("OCR bitmap could not be locked as tightly packed RGBA")
    return try {
      catalog()
        .ocrPageLines(address, bitmap.width, bitmap.height, languageCode, models?.toUniffi())
        .map { OcrTextLine(it.text, it.x0, it.y0, it.x1, it.y1, it.confidence) }
    } catch (e: CatalogException.MissingAsset) {
      throw MissingPackException(MissingPackKind.OCR, languageCode).apply { initCause(e) }
    } catch (e: Exception) {
      throw ocrFailure("OCR failed: ${e.message}", e)
    } finally {
      NativeBitmap.unlockPixels(bitmap)
    }
  }

  override fun detectLanguage(text: String): String? = languageRuntime.detectLanguageRobustCode(text, null, catalog().languageList)

  override fun canTranslate(
    from: String,
    to: String,
  ): Boolean {
    val current = catalog()
    val source = current.languageByCode(from) ?: return false
    val target = current.languageByCode(to) ?: return false
    return current.canTranslate(source, target)
  }

  override fun translateOrdered(
    from: String,
    to: String,
    texts: List<String>,
  ): List<String> {
    val translated =
      try {
        catalog().translateTextsOrdered(from, to, texts)
      } catch (e: CatalogException.MissingAsset) {
        throw MissingPackException(MissingPackKind.TRANSLATION, from).apply { initCause(e) }
      } catch (e: Exception) {
        throw TranslationFailedException("translation $from->$to failed: ${e.message}", e)
      }
    // Pairing sentence i with translation i is only correct when nothing was added or dropped.
    if (translated.size != texts.size) {
      throw TranslationFailedException("translation $from->$to returned ${translated.size} entries for ${texts.size} inputs")
    }
    return translated
  }

  override fun modelVersion(
    from: String,
    to: String,
  ): String = modelVersions.get(from to to) { TranslationPackVersion.of(indexJson(), File(catalog().baseDir), from, to) }

  override fun releaseOcr() = releaseBookOcrCache()

  private companion object {
    const val OPAQUE = 0xFF

    fun ocrFailure(
      message: String,
      cause: Throwable? = null,
    ) = PageExtractionException(message, cause, FailureReason.OCR_FAILED)
  }
}

private fun OcrModelPaths.toUniffi(): LatinV5Models = LatinV5Models(detectorPath = detector, recognizerPath = recognizer, keysPath = keys)

private fun BookExtractException.describe(): String =
  when (this) {
    is BookExtractException.Open -> "PDF could not be opened: $reason"
    is BookExtractException.NeedsPassword -> "PDF is password protected"
    is BookExtractException.Page -> "page $index could not be read: $reason"
  }

/** Maps the native layout, widening per-character values from Unicode scalars to UTF-16 units. */
internal fun PageLayout.toRaw(): RawPageLayout =
  RawPageLayout(
    pageIndex = pageIndex.toInt(),
    widthPt = widthPt,
    heightPt = heightPt,
    imageCoverage = imageCoverage,
    imagePxPerPt = imagePxPerPt,
    blocks =
      blocks.map { block ->
        RawBlock(
          block.lines.map { line ->
            RawLine(
              text = line.text,
              x0 = line.x0,
              y0 = line.y0,
              x1 = line.x1,
              y1 = line.y1,
              fontSize = line.fontSize,
              baseline = line.baseline,
              charX0 = expandScalarPositions(line.text, line.charX0),
              charX1 = expandScalarPositions(line.text, line.charX1),
              charSize = expandScalarPositions(line.text, line.charSize),
              charBaseline = expandScalarPositions(line.text, line.charBaseline),
              unmappedGlyphs = line.unmappedGlyphs.map { it.toInt() },
            )
          },
        )
      },
  )

/**
 * Turns one position per Unicode scalar of [text] into one per UTF-16 unit, repeating the
 * position for both units of a surrogate pair so `result[i]` belongs to `text[i]`.
 */
internal fun expandScalarPositions(
  text: String,
  scalar: List<Float>,
): List<Float> {
  // The message names only the counts: it reaches the log, and the line is book text.
  require(text.codePointCount(0, text.length) == scalar.size) {
    "expected one position per code point (${text.codePointCount(0, text.length)}), got ${scalar.size}"
  }
  val result = ArrayList<Float>(text.length)
  var offset = 0
  for (position in scalar) {
    val units = Character.charCount(text.codePointAt(offset))
    repeat(units) { result.add(position) }
    offset += units
  }
  return result
}
