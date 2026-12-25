package dev.davidv.translator.library.translate

import android.util.Log
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText

/** Every book is translated into Turkish; a Turkish book is never sent to the translator. */
const val TARGET_LANGUAGE_CODE = "tr"

/**
 * Source language of a book as a catalog code ("tr", "en", "zh_hant"), or null when it is not
 * known and the user has to choose it. [translate] is never true for a Turkish book.
 */
data class BookLanguage(
  val code: String?,
  val translate: Boolean,
)

/**
 * Decides the source language of a whole book and keeps it in `book_settings`.
 *
 * A stored language (detected earlier or chosen by the user) always wins. Otherwise two groups of
 * pages vote: the front (the first [MAX_SAMPLED_PAGES] pages with enough text among the first
 * [FRONT_PAGES]) and the body (the pages at 1/5, 1/3 and 1/2 of the book). Each page votes with
 * its letter count, so a short caption or index page counts less than a page of prose. A language
 * wins a group with at least [MIN_MAJORITY_SHARE] of its letters, and the book only when both
 * groups that voted agree: a preface in another language never decides the book. A mixed book, a
 * disagreement or a book with nothing detectable stays unknown and nothing is stored, so the user
 * decides.
 *
 * Turkish text is often detected as Azerbaijani, so the two vote together; the result is Turkish
 * when any page was detected as Turkish. Codes are kept in the form of [catalog]; a language the
 * catalog does not list counts as undetected.
 *
 * Front pages that need OCR while none has a text layer mark a scanned book, whether OCR reads
 * them or not (no OCR pack, a script OCR cannot read); the front scan then stops, so OCR runs on a
 * handful of pages only. [pageText] should read pages at
 * [HeavyWorkQueue.PRIORITY_PREFETCH], so sampling never delays the page on screen.
 */
class BookLanguageResolver(
  private val dao: BookSettingsDao,
  private val pageText: suspend (pageIndex: Int, language: String?) -> PageText,
  private val detect: suspend (text: String) -> String?,
  private val catalog: () -> Set<String>,
) {
  /**
   * The book's language. A detection is stored only when it rests on at least
   * [MIN_STORED_PAGES] pages or [MIN_STORED_LETTERS] letters; a weaker one is returned only.
   * Ottoman Turkish is stored only when at least [MIN_STORED_OTTOMAN_PAGES] pages voted for it:
   * the Ottoman rules leave most Persian and Arabic pages undecided, so one long page they label
   * Ottoman must not fix the language of a Persian book.
   *
   * @throws MissingPackException when no sampled page could be read because the book needs OCR
   *   and no OCR engine is installed.
   */
  suspend fun resolve(
    bookId: String,
    pageCount: Int,
  ): BookLanguage {
    stored(dao.get(bookId))?.let { return it }
    val detection = detectBookLanguage(pageCount)
    val code = detection.code ?: return stored(dao.get(bookId)) ?: BookLanguage(null, false)
    val language = BookLanguage(code, code != TARGET_LANGUAGE_CODE)
    val strongEnough = detection.pages >= MIN_STORED_PAGES || detection.letters >= MIN_STORED_LETTERS
    val ottomanConfirmed = !AppLanguages.isOttoman(code) || detection.winnerPages >= MIN_STORED_OTTOMAN_PAGES
    if (strongEnough && ottomanConfirmed) {
      // Written only while the book has no language, so a choice the user made while pages
      // were sampled is kept.
      if (dao.insertIfAbsent(BookSettingsEntity(bookId, code, language.translate, viewMode = null)) == -1L) {
        dao.setLanguageIfUnset(bookId, code, language.translate)
      }
    }
    return stored(dao.get(bookId)) ?: language
  }

  /** Stores the user's choice; "Turkish, do not translate" is `("tr", false)`. Other settings are kept. */
  suspend fun setChoice(
    bookId: String,
    code: String,
    translate: Boolean,
  ) {
    val language = requireNotNull(catalogCode(code)) { "blank language code" }
    val doTranslate = translate && language != TARGET_LANGUAGE_CODE
    val current = dao.get(bookId)
    dao.upsert(
      current?.copy(sourceLanguage = language, translate = doTranslate)
        ?: BookSettingsEntity(bookId, language, doTranslate, viewMode = null),
    )
  }

  /** [tag] as a catalog code; a tag the catalog does not list is kept in catalog form. */
  private fun catalogCode(tag: String?): String? = LanguageCodes.toCatalog(tag, catalog()) ?: LanguageCodes.canonical(tag)

  private fun stored(settings: BookSettingsEntity?): BookLanguage? {
    val code = catalogCode(settings?.sourceLanguage) ?: return null
    return BookLanguage(code, settings?.translate == true && code != TARGET_LANGUAGE_CODE)
  }

  private class Detection(
    val code: String?,
    val pages: Int,
    val letters: Long,
    val winnerPages: Int,
  )

  private suspend fun detectBookLanguage(pageCount: Int): Detection {
    val sampler = Sampler(catalog())
    val front = Votes()
    val body = Votes()
    var textPages = 0
    var scannedPages = 0
    for (index in 0 until minOf(FRONT_PAGES, pageCount)) {
      if (front.done()) break
      val unreadScansBefore = sampler.unreadScans
      val page = sampler.read(index)
      when {
        page == null -> if (sampler.unreadScans > unreadScansBefore) scannedPages++
        page.origin == PageOrigin.TEXT -> textPages++
        page.origin == PageOrigin.OCR -> scannedPages++
      }
      if (page != null) sampler.vote(page, front)
      if (textPages == 0 && scannedPages >= SCANNED_FRONT_PAGES) break
    }
    for (index in listOf(pageCount / 5, pageCount / 3, pageCount / 2).distinct()) {
      if (index !in 0 until pageCount || index in sampler.sampled) continue
      sampler.read(index)?.let { sampler.vote(it, body) }
    }
    if (sampler.detections == 0) sampler.missingPack?.let { throw it }

    val group =
      when {
        front.isEmpty() -> body.winner()
        body.isEmpty() -> front.winner()
        else -> front.winner()?.takeIf { it == body.winner() }
      }
    val code =
      when (group) {
        null -> null
        TURKIC_GROUP -> if (front.turkishPages + body.turkishPages > 0) TARGET_LANGUAGE_CODE else AZERBAIJANI
        else -> group
      }
    val winnerPages = group?.let { front.pagesOf(it) + body.pagesOf(it) } ?: 0
    return Detection(code, front.pages + body.pages, front.letters + body.letters, winnerPages)
  }

  /** Reads pages for the votes and remembers which were read and why some could not be. */
  private inner class Sampler(
    private val catalog: Set<String>,
  ) {
    val sampled = HashSet<Int>()
    var detections = 0
      private set
    var missingPack: MissingPackException? = null
      private set

    // Pages that needed OCR and could not be read: no OCR pack, or OCR found no readable text.
    var unreadScans = 0
      private set

    /** The page, or null when it cannot be read; such a page is skipped. */
    suspend fun read(index: Int): PageText? {
      sampled += index
      return try {
        pageText(index, null).also { page ->
          // A scanned page read without OCR keeps only its short text layer; if no page names
          // the language, the missing OCR pack is the reason, not an unknown language.
          if (page.ocrRecommended && missingPack == null) missingPack = MissingPackException(MissingPackKind.OCR, null)
        }
      } catch (e: MissingPackException) {
        missingPack = e
        unreadScans++
        null
      } catch (e: PageExtractionException) {
        if (e.reason == FailureReason.OCR_FAILED) unreadScans++
        Log.w(TAG, "Page $index skipped for language detection", e)
        null
      }
    }

    suspend fun vote(
      page: PageText,
      votes: Votes,
    ) {
      if (page.origin == PageOrigin.EMPTY) return
      val letters = page.lines.sumOf { line -> line.text.count(Char::isLetter) }
      if (letters < MIN_PAGE_LETTERS) return
      detections++
      votes.detections++
      val language = LanguageCodes.toCatalog(detect(page.lines.joinToString("\n") { it.text }), catalog) ?: return
      votes.add(language, letters)
    }
  }

  /** Letter-weighted votes of one group of pages; Turkish and Azerbaijani share [TURKIC_GROUP]. */
  private class Votes {
    private val weights = LinkedHashMap<String, Long>()
    private val counts = HashMap<String, Int>()
    var detections = 0
    var pages = 0
      private set
    var letters = 0L
      private set
    var turkishPages = 0
      private set

    fun add(
      language: String,
      pageLetters: Int,
    ) {
      val group = if (language == TARGET_LANGUAGE_CODE || language == AZERBAIJANI) TURKIC_GROUP else language
      val weight = minOf(pageLetters, MAX_PAGE_WEIGHT).toLong()
      weights[group] = (weights[group] ?: 0L) + weight
      counts[group] = (counts[group] ?: 0) + 1
      pages++
      letters += weight
      if (language == TARGET_LANGUAGE_CODE) turkishPages++
    }

    fun isEmpty(): Boolean = weights.isEmpty()

    /** Pages that voted for [group]. */
    fun pagesOf(group: String): Int = counts[group] ?: 0

    /**
     * The front scan ends at the cap, or once [EARLY_STOP_VOTES] pages agree and none disagrees:
     * the remaining front samples could then no longer outvote them by count.
     */
    fun done(): Boolean = detections >= MAX_SAMPLED_PAGES || (counts.size == 1 && counts.values.first() >= EARLY_STOP_VOTES)

    fun winner(): String? {
      val total = weights.values.sum()
      val (group, weight) = weights.maxByOrNull { it.value } ?: return null
      return group.takeIf { weight >= total * MIN_MAJORITY_SHARE }
    }
  }

  companion object {
    /** Text pages are looked for only among the first pages, which every book reaches quickly. */
    const val FRONT_PAGES = 40

    /** At most this many front pages are run through the detector. */
    const val MAX_SAMPLED_PAGES = 15

    /** A page with fewer body letters is too short to say which language it is in. */
    const val MIN_PAGE_LETTERS = 50

    /** One page never weighs more than this many letters, so a single dense page cannot decide. */
    const val MAX_PAGE_WEIGHT = 2000

    /** Share of a group's voted letters the winning language needs; below it the group has none. */
    const val MIN_MAJORITY_SHARE = 2.0 / 3.0

    /** Agreeing front pages after which the front scan stops: a majority of [MAX_SAMPLED_PAGES]. */
    const val EARLY_STOP_VOTES = MAX_SAMPLED_PAGES / 2 + 1

    /** Front pages that need OCR, with no text page among them, after which a book counts as scanned. */
    const val SCANNED_FRONT_PAGES = 2

    /** A detection resting on fewer voting pages and fewer letters is returned but not stored. */
    const val MIN_STORED_PAGES = 2
    const val MIN_STORED_LETTERS = 300L

    /** Pages that must vote Ottoman Turkish before it is stored. */
    const val MIN_STORED_OTTOMAN_PAGES = 2

    private const val AZERBAIJANI = "az"
    private const val TURKIC_GROUP = "tr+az"
    private const val TAG = "BookLanguageResolver"
  }
}
