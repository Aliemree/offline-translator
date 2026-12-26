package dev.davidv.translator.library.text

import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.BookLanguageResolver
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageSamplingTest {
  @Test
  fun visiblePageFirstAtMostThree() {
    for (pageCount in listOf(1, 2, 3, 5, 64, 100, 10_000)) {
      for (visible in listOf(0, 1, pageCount / 2, pageCount - 1)) {
        val pages = samplePages(pageCount, visible)
        assertEquals("first sample of $pageCount pages at $visible", visible.coerceIn(0, pageCount - 1), pages.first())
        assertTrue("at most three samples: $pages", pages.size <= 3)
        assertEquals("three samples or every page: $pages", minOf(3, pageCount), pages.size)
        assertEquals("no page twice: $pages", pages.size, pages.toSet().size)
        assertTrue("every sample is a page: $pages", pages.all { it in 0 until pageCount })
      }
    }
    // Beyond the visible page the samples come from the body, where pages hold prose.
    assertEquals(listOf(0, 33, 50), samplePages(100, 0))
    assertEquals(listOf(40, 33, 50), samplePages(100, 40))
    assertEquals(listOf(99, 33, 50), samplePages(100, 400))
    assertEquals(listOf(0), samplePages(100, 0, max = 1))
    assertEquals(emptyList<Int>(), samplePages(0, 0))
  }

  @Test
  fun scannedBookOcrsAtMostThreePagesVisibleFirst() =
    runTest {
      val dao = MemorySettingsDao()
      val book = ScannedBook("it")
      val language = resolver(dao, book).resolve("a", 64, visiblePage = 26)

      assertEquals(BookLanguage("it", true), language)
      assertEquals(listOf(26, 21, 32), book.reads)
    }

  @Test
  fun detectedLanguagePersistedPerBook() =
    runTest {
      val dao = MemorySettingsDao()
      val italian = ScannedBook("it")
      val english = ScannedBook("en")

      assertEquals(BookLanguage("it", true), resolver(dao, italian).resolve("a", 64, visiblePage = 0))
      assertEquals(BookLanguage("en", true), resolver(dao, english).resolve("b", 64, visiblePage = 5))
      assertEquals(BookSettingsEntity("a", "it", true, null), dao.get("a"))
      assertEquals(BookSettingsEntity("b", "en", true, null), dao.get("b"))

      // Opening a book again reads its stored language and runs no OCR.
      val again = ScannedBook("en")
      assertEquals(BookLanguage("it", true), resolver(dao, again).resolve("a", 64, visiblePage = 30))
      assertEquals(emptyList<Int>(), again.reads)
    }

  /** A scanned book whose every page reads as OCR text in [language]. */
  private class ScannedBook(
    val language: String,
  ) {
    val reads = mutableListOf<Int>()

    fun page(index: Int): PageText {
      reads += index
      val line = TextLine("<$language> " + "a".repeat(300), PdfRect(0f, 0f, 1f, 1f), 10f, 1f, 0, emptyList(), emptyList())
      return PageText(index, PageOrigin.OCR, listOf(line), emptyList())
    }
  }

  private fun resolver(
    dao: BookSettingsDao,
    book: ScannedBook,
  ) = BookLanguageResolver(
    dao = dao,
    pageText = { index, _ -> book.page(index) },
    detect = { text -> text.substringAfter('<').substringBefore('>') },
    catalog = { setOf("en", "it", "tr") },
  )

  /** The language columns of `book_settings`, kept in memory. */
  private class MemorySettingsDao : BookSettingsDao {
    private val rows = HashMap<String, BookSettingsEntity>()

    override suspend fun get(bookId: String): BookSettingsEntity? = rows[bookId]

    override fun observe(bookId: String): Flow<BookSettingsEntity?> = flowOf(rows[bookId])

    override suspend fun upsert(settings: BookSettingsEntity) {
      rows[settings.bookId] = settings
    }

    override suspend fun insertIfAbsent(settings: BookSettingsEntity): Long {
      if (settings.bookId in rows) return -1L
      rows[settings.bookId] = settings
      return rows.size.toLong()
    }

    override suspend fun setViewMode(
      bookId: String,
      viewMode: String,
    ): Int = update(bookId) { it.copy(viewMode = viewMode) }

    override suspend fun setNarrationVoice(
      bookId: String,
      voiceName: String?,
      speed: Float?,
    ): Int = update(bookId) { it.copy(voiceName = voiceName, speechSpeed = speed) }

    override suspend fun setReadMode(
      bookId: String,
      mode: String,
    ): Int = update(bookId) { it.copy(readMode = mode) }

    override suspend fun setOtaLayer(
      bookId: String,
      layer: String?,
    ): Int = update(bookId) { it.copy(otaLayer = layer) }

    override suspend fun setTrustTextLayer(
      bookId: String,
      trust: Boolean,
    ): Int = update(bookId) { it.copy(trustTextLayer = trust) }

    override suspend fun setLanguageIfUnset(
      bookId: String,
      language: String,
      translate: Boolean,
    ): Int {
      val row = rows[bookId] ?: return 0
      if (row.sourceLanguage != null) return 0
      rows[bookId] = row.copy(sourceLanguage = language, translate = translate)
      return 1
    }

    private fun update(
      bookId: String,
      change: (BookSettingsEntity) -> BookSettingsEntity,
    ): Int {
      val row = rows[bookId] ?: return 0
      rows[bookId] = change(row)
      return 1
    }
  }
}
