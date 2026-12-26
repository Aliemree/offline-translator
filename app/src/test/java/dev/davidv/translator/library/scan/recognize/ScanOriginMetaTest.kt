package dev.davidv.translator.library.scan.recognize

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ScanOriginMetaTest {
  private val meta =
    ScanOriginMeta(
      recognizer = "handwriting",
      recognizerVersion = "1",
      pdfPages =
        listOf(
          // Scan page 0: Text page followed by its original photo.
          PdfPageMeta(scanPage = 0, mode = "TEXT", verified = false, flagged = 1, appendedOriginal = true),
          PdfPageMeta(scanPage = 1, mode = "HYBRID", verified = true, flagged = 0, appendedOriginal = false),
          PdfPageMeta(scanPage = 2, mode = "IMAGE", verified = false, flagged = 0, appendedOriginal = false),
          PdfPageMeta(scanPage = 3, mode = "HYBRID", verified = false, flagged = 4, appendedOriginal = true),
          PdfPageMeta(scanPage = 4, mode = "HYBRID", verified = false, flagged = 0, appendedOriginal = false),
        ),
    )

  @Test
  fun unverifiedByPdfPageWithAppendedOriginals() {
    // PDF pages: 0 text of scan 0, 1 its original, 2 scan 1, 3 scan 2, 4 scan 3, 5 its original, 6 scan 4.
    assertEquals(
      listOf(true, false, false, false, true, false, true),
      (0 until 7).map { meta.unverified(it) },
    )
    assertFalse(meta.unverified(-1))
    assertFalse(meta.unverified(7))
    assertEquals(7, meta.pdfPageCount)
  }

  @Test
  fun textRunningOverPagesKeepsLaterPagesInPlace() {
    val long =
      ScanOriginMeta(
        pdfPages =
          listOf(
            // Scan page 0: Text over two PDF pages, then its original.
            PdfPageMeta(scanPage = 0, mode = "TEXT", verified = false, flagged = 0, appendedOriginal = true, textPages = 2),
            PdfPageMeta(scanPage = 1, mode = "HYBRID", verified = false, flagged = 0, appendedOriginal = false),
          ),
      )
    assertEquals(4, long.pdfPageCount)
    assertEquals(listOf(true, true, false, true), (0 until 4).map { long.unverified(it) })
    assertEquals(listOf(0, 0, 0, 1, null), (0 until 5).map { long.scanPageOf(it) })
    assertNull(long.scanPageOf(-1))
    // Origin data written before the count existed reads as one page each.
    assertEquals(
      1,
      ScanOriginMeta.decode(
        """{"pdfPages":[{"scanPage":0,"mode":"TEXT","verified":true,"flagged":0,"appendedOriginal":false}]}""",
      )!!.pdfPageCount,
    )
  }

  @Test
  fun pageForFollowsTheSameScanPageAcrossARewrite() {
    // Old: 0 text of scan 0, 1 its original, 2 scan 1. New: scan 0 over three pages, original
    // left out; scan 1 now with its original.
    val old =
      ScanOriginMeta(
        pdfPages =
          listOf(
            PdfPageMeta(scanPage = 0, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = true),
            PdfPageMeta(scanPage = 1, mode = "HYBRID", verified = false, flagged = 0, appendedOriginal = false),
          ),
      )
    val new =
      ScanOriginMeta(
        pdfPages =
          listOf(
            PdfPageMeta(scanPage = 0, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = false, textPages = 3),
            PdfPageMeta(scanPage = 1, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = true),
          ),
      )
    assertEquals(listOf(0, 2, 3, null), (0 until 4).map { new.pageFor(old, it) })
    // Back: text pages beyond the old count land on its last text page, the original on its original.
    assertEquals(listOf(0, 0, 0, 2, 2), (0 until 5).map { old.pageFor(new, it) })
    assertNull(new.pageFor(old, -1))
  }

  @Test
  fun exportChoicesRoundTripAndOlderMetaHasNone() {
    val chosen =
      meta.copy(
        pdfType = "TEXT",
        appendOriginals = true,
        pdfPages = listOf(meta.pdfPages[0].copy(requested = "TEXT")),
      )
    val back = ScanOriginMeta.decode(chosen.encode())!!
    assertEquals("TEXT", back.pdfType)
    assertEquals(true, back.appendOriginals)
    assertEquals("TEXT", back.pdfPages[0].requested)
    val older =
      ScanOriginMeta.decode(
        """{"pdfPages":[{"scanPage":0,"mode":"HYBRID","verified":false,"flagged":0,"appendedOriginal":false}]}""",
      )!!
    assertNull(older.pdfType)
    assertNull(older.appendOriginals)
    assertNull(older.pdfPages[0].requested)
    assertFalse(older.pdfPages[0].readerText)
  }

  @Test
  fun readerTextFollowsPdfPagesAndSkipsAppendedOriginals() {
    val meta =
      ScanOriginMeta(
        pdfPages =
          listOf(
            PdfPageMeta(scanPage = 0, mode = "TEXT", verified = true, flagged = 0, appendedOriginal = true, readerText = true),
            PdfPageMeta(scanPage = 1, mode = "HYBRID", verified = true, flagged = 0, appendedOriginal = false),
            PdfPageMeta(scanPage = 2, mode = "HYBRID", verified = false, flagged = 0, appendedOriginal = false, readerText = true),
          ),
      )
    assertEquals(listOf(true, false, false, true), (0 until 4).map { meta.readerTextOn(it) })
    assertFalse(meta.readerTextOn(-1))
    assertFalse(meta.readerTextOn(4))
    assertTrue(ScanOriginMeta.decode(meta.encode())!!.readerTextOn(3))
  }

  @Test
  fun roundTripKeepsTheSessionLinkTheLibraryReads() {
    val withSession = meta.copy(sessionId = "s-1", kind = "DOCUMENT", pages = 5, preset = "BALANCED", pageStamp = "a:1,b:2")

    val json = withSession.encode()

    assertEquals(withSession, ScanOriginMeta.decode(json))
    // The library finds a session's book and an export compares page stamps with these keys.
    val plain = JSONObject(json)
    assertEquals("s-1", plain.getString("sessionId"))
    assertEquals("a:1,b:2", plain.getString("pageStamp"))
  }

  @Test
  fun metaOfAnOlderExportReadsAsImagePages() {
    val older = """{"sessionId":"s-2","kind":"DOCUMENT","pages":3,"preset":"SMALL","pageStamp":"x:0"}"""

    val decoded = ScanOriginMeta.decode(older)!!

    assertEquals("s-2", decoded.sessionId)
    assertTrue(decoded.pdfPages.isEmpty())
    assertFalse(decoded.unverified(0))
    assertEquals(null, ScanOriginMeta.decode("not json"))
    assertEquals(null, ScanOriginMeta.decode(null))
  }

  @Test
  fun pageRecognizerVersionFallsBackToTheDocument() {
    val meta =
      ScanOriginMeta(
        recognizerVersion = "catalog",
        pdfPages =
          listOf(
            PdfPageMeta(0, "HYBRID", false, 0, appendedOriginal = false, recognizerVersion = "latin-v5:7"),
            PdfPageMeta(1, "HYBRID", false, 0, appendedOriginal = true),
            PdfPageMeta(2, "IMAGE", false, 0, appendedOriginal = false),
          ),
      )

    assertEquals("latin-v5:7", meta.recognizerVersionOf(0))
    assertEquals("catalog", meta.recognizerVersionOf(1))
    // The appended original of page 1 carries no text layer.
    assertNull(meta.recognizerVersionOf(2))
    // An Image page has no text layer.
    assertNull(meta.recognizerVersionOf(3))
    assertNull(meta.recognizerVersionOf(4))
    assertNull(meta.recognizerVersionOf(-1))
    // A book written before per-page versions were stored still decodes.
    assertNull(ScanOriginMeta.decode(meta.copy(pdfPages = emptyList()).encode())!!.recognizerVersionOf(0))
  }

  @Test
  fun catalogVersionsAreRecognized() {
    assertTrue(PrintedRecognizer.readByCatalog(PrintedRecognizer.CATALOG_VERSION))
    assertTrue(PrintedRecognizer.readByCatalog("catalog"))
    assertTrue(PrintedRecognizer.readByCatalog("ppocr-catalog"))
    assertTrue(PrintedRecognizer.readByCatalog("catalog-2"))
    // Pages stored under earlier digit-run reading rules are not reused.
    assertFalse(PrintedRecognizer.CATALOG_VERSION in setOf("catalog", "ppocr-catalog", "catalog-2"))
    assertFalse(PrintedRecognizer.readByCatalog("latin-v5:7340032"))
    assertFalse(PrintedRecognizer.readByCatalog(null))
  }
}
