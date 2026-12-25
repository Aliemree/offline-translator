package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChapterIndexTest {
  private fun entry(
    title: String,
    page: Int,
    depth: Int,
  ) = BookOutlineEntry(title, page, depth)

  @Test
  fun topLevelChaptersGiveLastPages() {
    val index = ChapterIndex(listOf(entry("A", 2, 0), entry("a1", 3, 1), entry("B", 10, 0)), pageCount = 20)
    assertTrue(index.available)
    assertEquals(9, index.lastPageOfChapter(4))
    assertEquals(9, index.lastPageOfChapter(2))
    assertEquals(19, index.lastPageOfChapter(10))
    assertEquals(19, index.lastPageOfChapter(19))
    // Pages before the first chapter end where the first chapter starts.
    assertEquals(1, index.lastPageOfChapter(0))
  }

  @Test
  fun singleEntryIsUnavailable() {
    val index = ChapterIndex(listOf(entry("Tek", 0, 0)), pageCount = 10)
    assertFalse(index.available)
    assertNull(index.lastPageOfChapter(3))
  }

  @Test
  fun deeperLevelUsedWhenTopHasOne() {
    val index = ChapterIndex(listOf(entry("Kitap", 0, 0), entry("1", 0, 1), entry("2", 5, 1)), pageCount = 12)
    assertTrue(index.available)
    assertEquals(4, index.lastPageOfChapter(1))
    assertEquals(11, index.lastPageOfChapter(5))
  }

  @Test
  fun duplicateStartsCollapse() {
    val index =
      ChapterIndex(
        listOf(entry("A", 0, 0), entry("B", 4, 0), entry("B'", 4, 0), entry("C", 8, 0)),
        pageCount = 10,
      )
    assertEquals(3, index.lastPageOfChapter(0))
    assertEquals(7, index.lastPageOfChapter(4))
    assertEquals(9, index.lastPageOfChapter(8))
  }

  @Test
  fun levelWithOneDistinctStartIsSkipped() {
    // Two top-level entries on the same page do not split the book; the next level does.
    val index =
      ChapterIndex(
        listOf(entry("Kapak", 0, 0), entry("Kitap", 0, 0), entry("1", 1, 1), entry("2", 6, 1)),
        pageCount = 9,
      )
    assertTrue(index.available)
    assertEquals(5, index.lastPageOfChapter(2))
  }

  @Test
  fun emptyIsUnavailable() {
    val index = ChapterIndex(emptyList(), pageCount = 5)
    assertFalse(index.available)
    assertNull(index.lastPageOfChapter(0))
  }

  @Test
  fun entriesOutsideTheBookAreIgnored() {
    val index = ChapterIndex(listOf(entry("A", 0, 0), entry("B", 3, 0), entry("X", 40, 0), entry("Y", -1, 0)), pageCount = 6)
    assertEquals(2, index.lastPageOfChapter(0))
    assertEquals(5, index.lastPageOfChapter(3))
  }

  @Test
  fun pagesOutsideTheBookHaveNoChapter() {
    val index = ChapterIndex(listOf(entry("A", 0, 0), entry("B", 3, 0)), pageCount = 6)
    assertNull(index.lastPageOfChapter(-1))
    assertNull(index.lastPageOfChapter(6))
    assertEquals(5, index.lastPageOfChapter(5))
  }

  @Test
  fun outlineIsReadFromTheEngine() {
    val engine = FakeBookEngine().apply { outline = listOf(entry("A", 0, 0), entry("B", 2, 0)) }
    val index = ChapterIndex.read(engine, File("book.pdf"), pageCount = 4)
    assertEquals(1, index.lastPageOfChapter(0))
    assertEquals(listOf(File("book.pdf")), engine.outlineCalls)
  }

  @Test
  fun outlineRuntimeFailureGivesNoChapters() {
    val engine =
      FakeBookEngine().apply {
        failOutlineWith = PageExtractionException("outline could not be read", RuntimeException("panic"))
      }
    val failures = mutableListOf<PageExtractionException>()
    val index = ChapterIndex.read(engine, File("book.pdf"), pageCount = 4) { failures += it }
    assertFalse(index.available)
    assertNull(index.lastPageOfChapter(0))
    assertEquals(listOf(engine.failOutlineWith), failures)
  }

  @Test
  fun readableOutlineReportsNoFailure() {
    val engine = FakeBookEngine()
    var failed = false
    val index = ChapterIndex.read(engine, File("book.pdf"), pageCount = 4) { failed = true }
    assertFalse(index.available)
    assertFalse(failed)
  }

  @Test
  fun entriesExposeValidItemsOnly() {
    val index =
      ChapterIndex(
        listOf(
          entry("Önsöz", 0, 0),
          entry("Dışarıda", 12, 0),
          entry("Eksi", -1, 0),
          entry("1", 2, 1),
          entry("Çok derin", 3, 4),
          entry("1.1.1", 3, 3),
          entry("Son", 9, 0),
        ),
        pageCount = 10,
      )
    assertEquals(
      listOf(entry("Önsöz", 0, 0), entry("1", 2, 1), entry("1.1.1", 3, 3), entry("Son", 9, 0)),
      index.entries,
    )
  }
}
