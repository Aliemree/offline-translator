package dev.davidv.translator.library.reader

import dev.davidv.translator.library.text.BookOutlineEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TocModelTest {
  private fun entry(
    title: String,
    page: Int,
    depth: Int = 0,
  ) = BookOutlineEntry(title, page, depth)

  private fun outline(model: TocModel): List<TocItem> = (model as TocModel.Outline).items

  @Test
  fun outlineKeptInDocumentOrder() {
    // A preface listed after the first chapter stays where the book lists it.
    val entries = listOf(entry("Birinci Bölüm", 4), entry("1.1", 5, 1), entry("Önsöz", 1), entry("İkinci Bölüm", 9))
    val items = outline(buildToc(entries, pageCount = 12))
    assertEquals(listOf("Birinci Bölüm", "1.1", "Önsöz", "İkinci Bölüm"), items.map { it.title })
    assertEquals(listOf(4, 5, 1, 9), items.map { it.pageIndex })
    assertEquals(listOf(0, 1, 0, 0), items.map { it.depth })
  }

  @Test
  fun malformedOutlineIsSanitized() {
    val entries =
      listOf(
        entry("A", 0),
        entry("Dışarıda", 30),
        entry("Eksi", -2),
        entry("A", 0),
        entry("  ", 3),
        entry("Derin", 4, 7),
        entry("B", 5, -1),
        entry("C", 6),
      )
    val items = outline(buildToc(entries, pageCount = 10))
    assertEquals(listOf("A", "", "C"), items.map { it.title })
    assertEquals(listOf(0, 3, 6), items.map { it.pageIndex })
    // A blank title stays blank; the sheet shows "Page N" for it.
    assertTrue(items[1].title.isBlank())
  }

  @Test
  fun lineBreaksInTitlesBecomeSpaces() {
    // Outline titles copied from a multi-line heading keep their words apart.
    val items =
      outline(
        buildToc(
          listOf(entry("The Strange Case\rOf Dr. Jekyll\r\nAnd Mr. Hyde", 0), entry("  FULL STATEMENT OF\nTHE CASE \t", 5)),
          pageCount = 10,
        ),
      )
    assertEquals(listOf("The Strange Case Of Dr. Jekyll And Mr. Hyde", "FULL STATEMENT OF THE CASE"), items.map { it.title })
  }

  @Test
  fun unicodeLineAndParagraphSeparatorsBecomeSpaces() {
    // The one-line chapter line under the book title shows the whole title, not only its first line.
    val items =
      outline(
        buildToc(
          listOf(entry("Birinci\u2028Bölüm", 0), entry("İkinci\u2029Bölüm\u0085Son", 3), entry("Üçüncü\u00A0\u3000Bölüm", 6)),
          pageCount = 10,
        ),
      )
    assertEquals(listOf("Birinci Bölüm", "İkinci Bölüm Son", "Üçüncü Bölüm"), items.map { it.title })
  }

  @Test
  fun duplicateTitleOnAnotherPageIsKept() {
    val items = outline(buildToc(listOf(entry("Notlar", 2), entry("Notlar", 8)), pageCount = 10))
    assertEquals(listOf(2, 8), items.map { it.pageIndex })
  }

  @Test
  fun singleEntryFallsBackToPageRanges() {
    val model = buildToc(listOf(entry("Kitap", 0), entry("Dışarıda", 99)), pageCount = 25)
    assertEquals(TocModel.PageRanges(listOf(0..9, 10..19, 20..24)), model)
    assertTrue(buildToc(emptyList(), pageCount = 3) is TocModel.PageRanges)
  }

  @Test
  fun singleNamedEntryAfterTheFirstPageIsListedAfterTheBookStart() {
    // A Russian e-text whose outline names only its notes ("Примечания").
    val items = outline(buildToc(listOf(entry("Примечания", 40)), pageCount = 45))
    assertEquals(listOf("" to 0, "Примечания" to 40), items.map { it.title to it.pageIndex })
  }

  @Test
  fun rangeStepScalesWithPageCount() {
    fun ranges(count: Int) = (buildToc(emptyList(), count) as TocModel.PageRanges).ranges
    assertEquals(8, ranges(80).size)
    assertEquals(0..9, ranges(80).first())
    assertEquals(70..79, ranges(80).last())
    assertEquals(0..24, ranges(312).first())
    assertEquals(300..311, ranges(312).last())
    assertEquals(13, ranges(312).size)
    assertEquals(0..49, ranges(557).first())
    assertEquals(550..556, ranges(557).last())
    assertEquals(0..9, ranges(100).first())
    assertEquals(0..24, ranges(500).first())
    assertEquals(0..49, ranges(501).first())
    assertEquals(emptyList<IntRange>(), ranges(0))
  }

  @Test
  fun currentIndexIsLastEntryAtOrBeforePage() {
    val model = buildToc(listOf(entry("Önsöz", 1), entry("Bir", 4), entry("1.1", 4, 1), entry("İki", 9)), pageCount = 12)
    assertNull(currentTocIndex(model, 0))
    assertEquals(0, currentTocIndex(model, 3))
    // A chapter and its first section on one page: the section is the closer match.
    assertEquals(2, currentTocIndex(model, 4))
    assertEquals(2, currentTocIndex(model, 8))
    assertEquals(3, currentTocIndex(model, 11))

    val ranges = buildToc(emptyList(), pageCount = 25)
    assertEquals(0, currentTocIndex(ranges, 0))
    assertEquals(1, currentTocIndex(ranges, 10))
    assertEquals(2, currentTocIndex(ranges, 24))
    assertNull(currentTocIndex(ranges, 25))
  }

  @Test
  fun currentIndexFollowsPagesNotListOrder() {
    // A preface listed last still does not hold the pages of the chapters after it.
    val model = buildToc(listOf(entry("Bir", 4), entry("İki", 9), entry("Önsöz", 1)), pageCount = 12)
    assertEquals(2, currentTocIndex(model, 2))
    assertEquals(0, currentTocIndex(model, 5))
    assertEquals(1, currentTocIndex(model, 10))
  }

  @Test
  fun arabicTitleMarkedRtl() {
    val items =
      outline(
        buildToc(
          listOf(entry("مقدمه", 0), entry("1. فصل", 1), entry("Giriş", 2), entry("(١٢٣) باب", 3), entry("123", 4)),
          pageCount = 5,
        ),
      )
    assertEquals(listOf(true, true, false, true, false), items.map { it.rtl })
    assertFalse(items[2].rtl)
  }

  @Test
  fun hugeOutlineCappedAt1000() {
    val entries = (0 until 2_000).map { entry("Bölüm $it", it / 4) }
    val items = outline(buildToc(entries, pageCount = 500))
    assertEquals(MAX_TOC_ITEMS, items.size)
    assertEquals(1_000, MAX_TOC_ITEMS)
    assertEquals("Bölüm 0", items.first().title)
    assertEquals("Bölüm 999", items.last().title)
  }

  @Test
  fun longTitleIsCutAndDirectionControlsRemoved() {
    val long = "Ş".repeat(MAX_TOC_TITLE_CHARS * 3)
    // U+202E would show "abc" as "cba"; U+2066..U+2069 and the marks steer direction the same way.
    val spoofed = "\u202Eabc\u2066d\u2069\u200Fe\u200E\u061C"
    val items = outline(buildToc(listOf(entry(long, 0), entry(spoofed, 1)), pageCount = 2))
    assertEquals("Ş".repeat(MAX_TOC_TITLE_CHARS), items[0].title)
    assertEquals("abcde", items[1].title)
  }

  @Test
  fun cutTitleNeverEndsInHalfACharacter() {
    // U+1F4D6 takes two UTF-16 units; a cut between them would leave a lone surrogate.
    val title = "a" + "\uD83D\uDCD6".repeat(MAX_TOC_TITLE_CHARS)
    val items = outline(buildToc(listOf(entry(title, 0), entry("B", 1)), pageCount = 2))
    val cut = items[0].title
    assertFalse(Character.isHighSurrogate(cut.last()))
    assertTrue(cut.length <= MAX_TOC_TITLE_CHARS)
  }

  @Test
  fun noOutlineAndUnreadableOutlineAreTold() {
    val none = buildToc(emptyList(), pageCount = 20) as TocModel.PageRanges
    assertFalse(none.outlineUnavailable)
    val unreadable = unavailableToc(pageCount = 20)
    assertTrue(unreadable.outlineUnavailable)
    assertEquals(none.ranges, unreadable.ranges)
  }
}
