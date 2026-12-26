package dev.davidv.translator.library.scan.recognize

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Origin data of a book made from a scan (`books.originMeta`): the session it came from and, per
 * scan page, how the page was written into the PDF.
 *
 * [sessionId], [kind], [pages], [preset] and [pageStamp] link the book to its scan session: the
 * library finds a session's book by [sessionId], and an export compares [pageStamp] (the
 * `id:processedVersion` list of the written pages, comma-separated) to tell whether a book was made
 * from the same pages. [recognizer] and [recognizerVersion] name the recognizer of the first page
 * with text, null when no page has any; each page's own version is in [PdfPageMeta.recognizerVersion]. [pdfPages] lists the scan pages in PDF order; a
 * book written before this list existed has none, and all its pages read as images.
 *
 * [pdfType] (a `PdfType` name) and [appendOriginals] are what the user chose on the export screen,
 * kept apart from the modes the pages were written in: a page asked to be Text is written in its
 * automatic mode until it is reviewed, and writing the book again after a review must still honour
 * the choice. Both are null for a book written before they were recorded.
 *
 * [lang] is the session's language (`tr` or `ota`), null for a book written before it was recorded.
 */
@Serializable
data class ScanOriginMeta(
  val recognizer: String? = null,
  val recognizerVersion: String? = null,
  val pdfPages: List<PdfPageMeta> = emptyList(),
  val sessionId: String? = null,
  val kind: String? = null,
  val pages: Int = 0,
  val preset: String? = null,
  val pageStamp: String? = null,
  val pdfType: String? = null,
  val appendOriginals: Boolean? = null,
  val lang: String? = null,
) {
  /**
   * Number of PDF pages [pdfPages] describe: per scan page its own pages ([PdfPageMeta.textPages]
   * for a Text page that runs over, else one) and one more when its original follows them.
   */
  val pdfPageCount: Int get() = pdfPages.sumOf { it.span }

  fun encode(): String = json.encodeToString(serializer(), this)

  companion object {
    private val json =
      Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
      }

    /** The origin data in [text]; null when there is none or it is not origin data of a scan. */
    fun decode(text: String?): ScanOriginMeta? {
      if (text.isNullOrBlank()) return null
      return try {
        json.decodeFromString(serializer(), text)
      } catch (e: SerializationException) {
        null
      } catch (e: IllegalArgumentException) {
        null
      }
    }
  }
}

/**
 * One scan page in the PDF. [scanPage] is its place in the session (0-based), [mode] the PDF mode
 * name (`IMAGE`, `HYBRID` or `TEXT`), [verified] whether the user reviewed its recognized text,
 * [flagged] the number of its words marked for checking or unreadable, and [appendedOriginal]
 * whether the original page image follows it as a PDF page of its own. [recognizerVersion] is the
 * [PageRecognizer.version] that read the page's text layer, null for a page without one or written
 * before it was recorded. [textPages] is the number of PDF pages the page's own content takes: more
 * than one only for a Text page whose text runs over. [requested] is the mode the export asked for
 * this page on its own (a `PdfPageMode` name), null when the page followed the document's choice.
 * [readerText] is true when the reader wrote most of the page's text: a typed page, or a page where
 * more than half of the words were written or changed in review (`ReviewText.holdsMostlyWrittenText`);
 * false for a recognizer's page with a few corrections, or a page written before it was recorded.
 */
@Serializable
data class PdfPageMeta(
  val scanPage: Int,
  val mode: String,
  val verified: Boolean,
  val flagged: Int,
  val appendedOriginal: Boolean,
  val recognizerVersion: String? = null,
  val textPages: Int = 1,
  val requested: String? = null,
  val readerText: Boolean = false,
) {
  /** PDF pages this scan page takes, its appended original included. */
  val span: Int get() = textPages.coerceAtLeast(1) + if (appendedOriginal) 1 else 0
}

/**
 * The recognizer version of the text layer on PDF page [pdfPage] (0-based): the page's own, else
 * the document's [ScanOriginMeta.recognizerVersion]; null for an Image page, an appended original
 * or a page this data does not describe.
 */
fun ScanOriginMeta.recognizerVersionOf(pdfPage: Int): String? {
  val (page, offset) = ownPage(pdfPage) ?: return null
  if (offset >= page.textPages.coerceAtLeast(1)) return null
  return if (page.mode == IMAGE_MODE) null else page.recognizerVersion ?: recognizerVersion
}

/**
 * True when the text of PDF page [pdfPage] (0-based) holds words the reader wrote
 * ([PdfPageMeta.readerText]); false for an appended original or a page this data does not describe.
 */
fun ScanOriginMeta.readerTextOn(pdfPage: Int): Boolean {
  val (page, offset) = ownPage(pdfPage) ?: return false
  return offset < page.textPages.coerceAtLeast(1) && page.mode != IMAGE_MODE && page.readerText
}

/**
 * The scan page shown on PDF page [pdfPage] (0-based): its text, the pages its text runs over or
 * its appended original; null for a page this data does not describe.
 */
fun ScanOriginMeta.scanPageOf(pdfPage: Int): Int? = ownPage(pdfPage)?.first?.scanPage

/**
 * The PDF page (0-based) that shows in this data what PDF page [pdfPage] of [old] showed, for a
 * book written again: the same scan page at the same place among its text pages, its last text
 * page when it now has fewer, or its appended original (else its last text page). Null when
 * either data does not describe the page.
 */
fun ScanOriginMeta.pageFor(
  old: ScanOriginMeta,
  pdfPage: Int,
): Int? {
  val (before, offset) = old.ownPage(pdfPage) ?: return null
  var start = 0
  for (page in pdfPages) {
    if (page.scanPage == before.scanPage) {
      val own = page.textPages.coerceAtLeast(1)
      val wasOriginal = offset >= before.textPages.coerceAtLeast(1)
      return start +
        when {
          wasOriginal && page.appendedOriginal -> own
          wasOriginal -> own - 1
          else -> offset.coerceAtMost(own - 1)
        }
    }
    start += page.span
  }
  return null
}

/** The scan page of [pdfPage] and the place of [pdfPage] among that scan page's PDF pages. */
private fun ScanOriginMeta.ownPage(pdfPage: Int): Pair<PdfPageMeta, Int>? {
  if (pdfPage < 0) return null
  var start = 0
  for (page in pdfPages) {
    if (pdfPage < start + page.span) return page to (pdfPage - start)
    start += page.span
  }
  return null
}

/**
 * True when PDF page [pdfPage] (0-based) shows recognized text that nobody verified: a Hybrid or
 * Text page whose review is not done. The original image appended after a page carries no text, so
 * it is never unverified; neither is a page this data does not describe.
 */
fun ScanOriginMeta.unverified(pdfPage: Int): Boolean {
  val (page, offset) = ownPage(pdfPage) ?: return false
  if (offset >= page.textPages.coerceAtLeast(1)) return false
  return page.mode != IMAGE_MODE && !page.verified
}

private const val IMAGE_MODE = "IMAGE"
