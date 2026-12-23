package dev.davidv.translator.library.translate

import android.util.Log
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.primaryLanguageSubtag

/** Every book is translated into Turkish; a Turkish book is never sent to the translator. */
const val TARGET_LANGUAGE_CODE = "tr"

/**
 * Source language of a book as a primary subtag ("tr", "en"), or null when it is not known and the
 * user has to choose it. [translate] is never true for a Turkish book.
 */
data class BookLanguage(
  val code: String?,
  val translate: Boolean,
)

/**
 * Decides the source language of a whole book once and keeps it in `book_settings`.
 *
 * A stored language (detected earlier or chosen by the user) always wins. Otherwise pages are
 * sampled: the first [MAX_SAMPLED_PAGES] pages with enough text among the first [FRONT_PAGES],
 * then, for a book without a text layer, the fixed pages at 1/5, 1/3 and 1/2 of the book, so a
 * scanned book is read by OCR on a handful of pages only. Each sampled page votes with its letter
 * count, so a short caption or index page counts less than a page of prose. A language wins only
 * with at least [MIN_MAJORITY_SHARE] of the voted letters; a mixed book without a clear majority,
 * or a book with nothing detectable, stays unknown and nothing is stored, so the user decides.
 *
 * [pageText] should read pages at [HeavyWorkQueue.PRIORITY_PREFETCH], so sampling never delays
 * the page on screen. Pages are read one at a time.
 */
class BookLanguageResolver(
  private val dao: BookSettingsDao,
  private val pageText: suspend (pageIndex: Int, language: String?) -> PageText,
  private val detect: suspend (text: String) -> String?,
) {
  /**
   * The book's language, detected and stored on first use.
   *
   * @throws MissingPackException when no sampled page could be read because the book needs OCR
   *   and no OCR engine is installed.
   */
  suspend fun resolve(
    bookId: String,
    pageCount: Int,
  ): BookLanguage {
    stored(dao.get(bookId))?.let { return it }
    val code = detectBookLanguage(pageCount) ?: return BookLanguage(null, false)
    // A choice the user made while pages were being sampled is kept.
    val current = dao.get(bookId)
    stored(current)?.let { return it }
    val language = BookLanguage(code, code != TARGET_LANGUAGE_CODE)
    dao.upsert(
      current?.copy(sourceLanguage = code, translate = language.translate)
        ?: BookSettingsEntity(bookId, code, language.translate, viewMode = null),
    )
    return language
  }

  /** Stores the user's choice; "Turkish, do not translate" is `("tr", false)`. Other settings are kept. */
  suspend fun setChoice(
    bookId: String,
    code: String,
    translate: Boolean,
  ) {
    val language = requireNotNull(primaryLanguageSubtag(code)) { "blank language code" }
    val doTranslate = translate && language != TARGET_LANGUAGE_CODE
    val current = dao.get(bookId)
    dao.upsert(
      current?.copy(sourceLanguage = language, translate = doTranslate)
        ?: BookSettingsEntity(bookId, language, doTranslate, viewMode = null),
    )
  }

  private fun stored(settings: BookSettingsEntity?): BookLanguage? {
    val code = primaryLanguageSubtag(settings?.sourceLanguage) ?: return null
    return BookLanguage(code, settings?.translate == true && code != TARGET_LANGUAGE_CODE)
  }

  private suspend fun detectBookLanguage(pageCount: Int): String? {
    val votes = Votes()
    var textPages = 0
    var scannedPages = 0
    var scanned = false
    for (index in 0 until minOf(FRONT_PAGES, pageCount)) {
      if (votes.done()) break
      val missingBefore = votes.missingPages
      val page = votes.read(index)
      when {
        page == null -> if (votes.missingPages > missingBefore) scannedPages++
        page.origin == PageOrigin.TEXT -> textPages++
        page.origin == PageOrigin.OCR -> scannedPages++
      }
      if (page != null) votes.add(page)
      // Front pages that need OCR while none has a text layer mark a scanned book; reading on
      // would run OCR on every front page, so only the fixed samples below are read.
      if (textPages == 0 && scannedPages >= SCANNED_FRONT_PAGES) {
        scanned = true
        break
      }
    }
    if (scanned || votes.isEmpty()) {
      for (index in listOf(pageCount / 5, pageCount / 3, pageCount / 2).distinct()) {
        if (votes.done()) break
        if (index !in 0 until pageCount || index in votes.sampled) continue
        votes.read(index)?.let { votes.add(it) }
      }
    }
    if (votes.detections == 0) votes.missingPack?.let { throw it }
    return votes.winner()
  }

  private inner class Votes {
    val sampled = HashSet<Int>()
    private val weights = LinkedHashMap<String, Long>()
    private val counts = HashMap<String, Int>()
    var detections = 0
      private set
    var missingPack: MissingPackException? = null
      private set
    var missingPages = 0
      private set

    /** The page, or null when it cannot be read; such a page is skipped. */
    suspend fun read(index: Int): PageText? {
      sampled += index
      return try {
        pageText(index, null)
      } catch (e: MissingPackException) {
        missingPack = e
        missingPages++
        null
      } catch (e: PageExtractionException) {
        Log.w(TAG, "Page $index skipped for language detection", e)
        null
      }
    }

    suspend fun add(page: PageText) {
      if (page.origin == PageOrigin.EMPTY) return
      val letters = page.lines.sumOf { line -> line.text.count(Char::isLetter) }
      if (letters < MIN_PAGE_LETTERS) return
      detections++
      val language = primaryLanguageSubtag(detect(page.lines.joinToString("\n") { it.text })) ?: return
      weights[language] = (weights[language] ?: 0L) + minOf(letters, MAX_PAGE_WEIGHT)
      counts[language] = (counts[language] ?: 0) + 1
    }

    fun isEmpty(): Boolean = weights.isEmpty()

    /**
     * Sampling ends at the cap, or once [EARLY_STOP_VOTES] pages agree and none disagrees: the
     * remaining samples could then no longer outvote them by count.
     */
    fun done(): Boolean = detections >= MAX_SAMPLED_PAGES || (counts.size == 1 && counts.values.first() >= EARLY_STOP_VOTES)

    fun winner(): String? {
      val total = weights.values.sum()
      val (language, weight) = weights.maxByOrNull { it.value } ?: return null
      return language.takeIf { weight >= total * MIN_MAJORITY_SHARE }
    }
  }

  companion object {
    /** Text pages are looked for only among the first pages, which every book reaches quickly. */
    const val FRONT_PAGES = 40

    /** At most this many pages are run through the detector. */
    const val MAX_SAMPLED_PAGES = 15

    /** A page with fewer body letters is too short to say which language it is in. */
    const val MIN_PAGE_LETTERS = 50

    /** One page never weighs more than this many letters, so a single dense page cannot decide. */
    const val MAX_PAGE_WEIGHT = 2000

    /** Share of the voted letters the winning language needs; below it the book stays unknown. */
    const val MIN_MAJORITY_SHARE = 2.0 / 3.0

    /** Agreeing pages after which sampling stops: a majority of [MAX_SAMPLED_PAGES]. */
    const val EARLY_STOP_VOTES = MAX_SAMPLED_PAGES / 2 + 1

    /** Front pages that need OCR, with no text page among them, after which a book counts as scanned. */
    const val SCANNED_FRONT_PAGES = 2

    private const val TAG = "BookLanguageResolver"
  }
}
