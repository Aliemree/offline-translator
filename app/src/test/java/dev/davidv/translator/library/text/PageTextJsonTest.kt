package dev.davidv.translator.library.text

import dev.davidv.translator.library.ottoman.GateResult
import dev.davidv.translator.library.reader.PdfRect
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageTextJsonTest {
  /** The configuration [PageTextSource] stores and reads `page_texts.json` with. */
  private val json = Json { ignoreUnknownKeys = true }

  private val line =
    TextLine(
      text = "کتاب",
      rect = PdfRect(10f, 20f, 110f, 34f),
      fontSize = 12f,
      baseline = 31f,
      blockIndex = 0,
      charX0 = listOf(100f, 90f, 80f, 70f),
      charX1 = listOf(110f, 100f, 90f, 80f),
    )

  @Test
  fun oldJsonWithoutOttomanFieldsDecodes() {
    val stored =
      """{"pageIndex":4,"origin":"OCR","lines":[{"text":"Merhaba","rect":{"left":1.0,"top":2.0,"right":3.0,"bottom":4.0},""" +
        """"fontSize":10.0,"baseline":3.5,"blockIndex":0,"charX0":[],"charX1":[]}],"furniture":[],""" +
        """"geometryTrusted":false,"ocrModel":"latin-v5"}"""

    val page = json.decodeFromString(PageText.serializer(), stored)

    assertEquals(4, page.pageIndex)
    assertEquals(PageOrigin.OCR, page.origin)
    assertEquals("Merhaba", page.lines.single().text)
    assertEquals("latin-v5", page.ocrModel)
    assertNull(page.wordLevels)
    assertNull(page.gate)
  }

  @Test
  fun wordLevelsAndGateRoundTrip() {
    val page =
      PageText(
        pageIndex = 2,
        origin = PageOrigin.OCR,
        lines = listOf(line),
        furniture = emptyList(),
        ocrModel = "arabic-v5",
        wordLevels =
          listOf(
            WordLevelSpan(line = 0, start = 0, end = 4, level = "OK"),
            WordLevelSpan(line = 0, start = 5, end = 9, level = "CHECK"),
            WordLevelSpan(line = 1, start = 0, end = 3, level = "UNREADABLE"),
          ),
        gate = GateResult(arabicShare = 0.93f, badShare = 0.01f, lexiconHit = null, passed = true, fragmentShare = 0.02f),
      )

    val decoded = json.decodeFromString(PageText.serializer(), json.encodeToString(PageText.serializer(), page))

    assertEquals(page, decoded)
    assertEquals("CHECK", decoded.wordLevels!![1].level)
    assertNull(decoded.gate!!.lexiconHit)
  }
}
