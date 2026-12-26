package dev.davidv.translator.library.ottoman

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.OtaFixEntity
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.WordLevelSpan
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.OtaLayerKind
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TokenOverride
import uniffi.bindings.WordLevel
import java.util.Locale

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanFixesTest {
  private lateinit var db: OkumaHaneDatabase
  private lateinit var fixes: OttomanFixes
  private var now = 100L

  @Before
  fun setUp() =
    runTest {
      db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
      db.bookDao().insert(
        BookEntity(
          id = BOOK,
          title = "Kitap",
          fileName = "b.pdf",
          sha256 = "sha",
          fileSizeBytes = 1,
          pageCount = 2,
          addedAt = 1,
          lastOpenedAt = null,
          coverFileName = null,
        ),
      )
      fixes = OttomanFixes(db.otaFixDao(), db.otaUserLexiconDao()) { now++ }
    }

  @After
  fun tearDown() {
    db.close()
  }

  // A right-to-left line: the first letter at the right edge, 10 units per letter.
  private fun line(
    text: String,
    row: Int,
  ): TextLine {
    val width = text.length * 10f
    val x0 = text.indices.map { width - (it + 1) * 10f }
    val top = row * 20f
    return TextLine(text, PdfRect(0f, top, width, top + 12f), 12f, top + 10f, 0, x0, x0.map { it + 10f })
  }

  private val first = "بو کتاب"
  private val second = "غایت گوزلدر."
  private val levels =
    listOf(
      WordLevelSpan(1, 0, 4, "CHECK"),
      WordLevelSpan(1, 5, 12, "OK"),
    )
  private val page = PageText(0, PageOrigin.OCR, listOf(line(first, 0), line(second, 1)), emptyList(), wordLevels = levels)
  private val window = listOf(page)
  private val segment: Segment = Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true).single()

  private fun token(
    index: Int,
    start: Int,
    end: Int,
    form: String,
  ) = OtaToken(index.toUInt(), start.toUInt(), end.toUInt(), form, emptyList(), 0u, OtaSource.RULE, OtaLevel.GUESS, WordLevel.OK)

  // "بو کتاب غایت گوزلدر." — tokens: بو 0..2, کتاب 3..7, غایت 8..12, گوزلدر 13..19.
  private val kitab = token(1, 3, 7, "کتاب")
  private val gayet = token(2, 8, 12, "غایت")
  private val sentence =
    OtaSentence(
      tokens = listOf(token(0, 0, 2, "بو"), kitab, gayet, token(3, 13, 19, "گوزلدر")),
      latin = "",
      latinRanges = emptyList(),
      modern = "",
      modernRanges = emptyList(),
      modernReplaced = emptyList(),
      quote = QuoteKind.NONE,
    )

  private suspend fun storeOriginalFix(
    charStart: Int,
    source: String,
    corrected: String,
  ) {
    db.otaFixDao().insert(
      OtaFixEntity(
        bookId = BOOK,
        pageIndex = 0,
        charStart = charStart,
        layer = "ORIG",
        source = source,
        corrected = corrected,
        updatedAt = now++,
      ),
    )
  }

  @Test
  fun originalFixAppliedWhenSourceMatches() =
    runTest {
      // "غایت" starts line 1, at body offset 8 ("بو کتاب\n").
      storeOriginalFix(8, "غایت", "غایتله")

      val applied = fixes.applyOriginal(BOOK, page)

      assertEquals(0, applied.unmatched)
      val fixed = applied.page.lines[1]
      assertEquals("غایتله گوزلدر.", fixed.text)
      assertEquals(fixed.text.length, fixed.charX0.size)
      assertEquals(fixed.text.length, fixed.charX1.size)
      // The new word fills the old word's box, right to left: 120..80 before, still 120..80.
      assertEquals(120f, fixed.charX1[0], 0.01f)
      assertEquals(80f, fixed.charX0[5], 0.01f)
      assertEquals(70f, fixed.charX0[6], 0.01f)
      assertEquals(
        listOf(WordLevelSpan(1, 0, 6, "OK"), WordLevelSpan(1, 7, 14, "OK")),
        applied.page.wordLevels,
      )
      assertEquals(page.lines[0], applied.page.lines[0])
    }

  @Test
  fun fixesNotMatchingNewTextAreCounted() =
    runTest {
      storeOriginalFix(8, "غایت", "غایتله")
      storeOriginalFix(3, "کتاب", "کتابی")
      storeOriginalFix(0, "بو", "بوی")
      // A new text revision: the first line now reads "شو دفتر", the second is unchanged.
      val changed = page.copy(lines = listOf(line("شو دفتر", 0), page.lines[1]))

      val applied = fixes.applyOriginal(BOOK, changed)

      // Only the fix on the unchanged line still finds its word.
      assertEquals(2, applied.unmatched)
      assertEquals("شو دفتر", applied.page.lines[0].text)
      assertEquals("غایتله گوزلدر.", applied.page.lines[1].text)
    }

  @Test
  fun everywhereGoesToUserLexicon() =
    runTest {
      fixes.saveReading(BOOK, segment, window, kitab, OtaLayer.LATN, " kitâb ", everywhere = true)

      val entries = db.otaUserLexiconDao().all()
      assertEquals(1, entries.size)
      assertEquals("کتاب", entries[0].form)
      assertEquals("kitâb", entries[0].latin)
      assertNull(entries[0].modern)
      assertTrue(db.otaFixDao().forBook(BOOK).isEmpty())
      assertEquals(1, fixes.userEntries().size)
    }

  @Test
  fun readingEverywhereAndReviewWordShareOneRow() =
    runTest {
      // The reader's token form keeps ة and گ; the lexicon key folds them.
      val hukumet = token(1, 3, 7, "حکومة")
      fixes.saveReading(BOOK, segment, window, hukumet, OtaLayer.LATN, "hükûmet", everywhere = true)
      val gozel = token(3, 13, 19, "گوزلدر")
      fixes.saveReading(BOOK, segment, window, gozel, OtaLayer.MODERN, "güzeldir", everywhere = true)
      val words = OttomanUserWords(db.otaUserLexiconDao()) { now++ }

      assertFalse(words.add("حکومة", UserLexicon.SOURCE_ADDED))
      assertFalse(words.add("كوزلدر", UserLexicon.SOURCE_ADDED))

      val entries = fixes.userEntries()
      assertEquals(2, entries.size)
      assertEquals("hükûmet", entries.single { it.form == OttomanToggles.key("حکومه") }.latin)
      assertEquals("güzeldir", entries.single { it.form == OttomanToggles.key("کوزلدر") }.modern)
    }

  @Test
  fun hereOnlyStoredAsLatnFixAtTokenOffset() =
    runTest {
      val before = fixes.version
      fixes.saveReading(BOOK, segment, window, gayet, OtaLayer.LATN, "gâyet", everywhere = false)

      val stored = db.otaFixDao().forBook(BOOK).single()
      assertEquals("LATN", stored.layer)
      assertEquals(OttomanAnchors.pageOffset(page, 1, 0), stored.charStart)
      assertEquals("غایت", stored.source)
      assertEquals("gâyet", stored.corrected)
      assertTrue(db.otaUserLexiconDao().all().isEmpty())
      assertTrue(fixes.version > before)

      val overrides = fixes.forPages(BOOK, listOf(0)).overrides(segment, window, sentence)
      assertEquals(listOf(TokenOverride(2u, OtaLayerKind.LATIN, "gâyet")), overrides)
    }

  @Test
  fun overrideNeedsTheSameWordAtTheOffset() =
    runTest {
      fixes.saveReading(BOOK, segment, window, gayet, OtaLayer.MODERN, "gayet", everywhere = false)
      val changed = page.copy(lines = listOf(page.lines[0], line("عالی گوزلدر.", 1)))
      val changedSegment = Segmenter.paneSegments(listOf(changed), 0, Locale.forLanguageTag("ota"), keepSources = true).single()

      val overrides = fixes.forPages(BOOK, listOf(0)).overrides(changedSegment, listOf(changed), sentence)

      assertTrue(overrides.isEmpty())
    }

  @Test
  fun quoteOffStored() =
    runTest {
      assertFalse(fixes.forPages(BOOK, listOf(0)).quoteOff(segment, window))

      fixes.setQuoteOff(BOOK, segment, window)

      val stored = db.otaFixDao().forBook(BOOK).single()
      assertEquals("QUOTE_OFF", stored.layer)
      assertEquals(0, stored.charStart)
      assertEquals(segment.text, stored.source)
      assertTrue(fixes.forPages(BOOK, listOf(0)).quoteOff(segment, window))
    }

  @Test
  fun clearAllEmptiesBoth() =
    runTest {
      fixes.saveReading(BOOK, segment, window, kitab, OtaLayer.LATN, "kitâb", everywhere = true)
      fixes.saveReading(BOOK, segment, window, gayet, OtaLayer.LATN, "gâyet", everywhere = false)
      val before = fixes.version

      fixes.clearAll()

      assertTrue(db.otaFixDao().forBook(BOOK).isEmpty())
      assertTrue(db.otaUserLexiconDao().all().isEmpty())
      assertTrue(fixes.version > before)
    }

  private companion object {
    const val BOOK = "b1"
  }
}
