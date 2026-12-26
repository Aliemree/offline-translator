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
import dev.davidv.translator.library.text.samplePages

/** Every book is translated into Turkish; a Turkish book is never sent to the translator. */
const val TARGET_LANGUAGE_CODE = "tr"

/**
 * Source language of a book as a catalog code ("tr", "en", "zh_hant"), or null when it is not
 * known and the user has to choose it. [translate] is never true for a Turkish or an Ottoman
 * Turkish book: no translation pack reads Ottoman Turkish, which is read through its layers.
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
 * A scanned book is told first: the pages of [samplePages] are read, the visible page first. When
 * none of them has a text layer and at least one needed OCR (read or not: no OCR pack, a script OCR
 * cannot read), the book counts as scanned and those pages alone vote, so OCR runs on at most
 * [MAX_SCANNED_PAGES] pages. A text layer on any of them sends the book through the front and body
 * votes above; pages already read are not read again. Front pages that need OCR while none has a
 * text layer also end the front scan. [pageText] should read pages at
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
   * [visiblePage] is the page the reader shows, sampled first in a scanned book.
   *
   * @throws MissingPackException when no sampled page could be read because the book needs OCR
   *   and no OCR engine is installed.
   */
  suspend fun resolve(
    bookId: String,
    pageCount: Int,
    visiblePage: Int = 0,
  ): BookLanguage {
    stored(dao.get(bookId))?.let { return it }
    val detection = detectBookLanguage(pageCount, visiblePage)
    val code = detection.code ?: return stored(dao.get(bookId)) ?: BookLanguage(null, false)
    val language = BookLanguage(code, translatable(code))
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

  /**
   * The language page [pageIndex] alone reads as, for a book whose language stayed unknown; nothing
   * is stored, the user decides. A page that reads as Arabic script the rules leave undecided, as
   * Arabic, Persian or Urdu, or as nothing at all while it has text or a page image (a broken OCR
   * layer, a newspaper page general OCR cannot read) is read once more as Ottoman Turkish, so the
   * Ottoman recognizer gets the page; that reading names the page Ottoman only when the rules do.
   * Null when the page names no language of the catalog.
   */
  suspend fun probePage(pageIndex: Int): String? {
    val catalog = catalog()
    val page = readForProbe(pageIndex, null) ?: return null
    val code = detectPage(page, catalog)
    if (code != null && code !in ARABIC_SCRIPT_CODES) return code
    if (page.origin == PageOrigin.EMPTY || AppLanguages.OTTOMAN !in catalog) return code
    val ottoman = readForProbe(pageIndex, AppLanguages.OTTOMAN) ?: return code
    return detectPage(ottoman, catalog)?.takeIf(AppLanguages::isOttoman) ?: code
  }

  private suspend fun readForProbe(
    pageIndex: Int,
    language: String?,
  ): PageText? =
    try {
      pageText(pageIndex, language)
    } catch (e: MissingPackException) {
      null
    } catch (e: PageExtractionException) {
      Log.w(TAG, "Page $pageIndex could not be read for its language", e)
      null
    }

  private suspend fun detectPage(
    page: PageText,
    catalog: Set<String>,
  ): String? {
    val text = page.lines.joinToString("\n") { it.text }
    if (text.count(Char::isLetter) < MIN_PAGE_LETTERS) return null
    return LanguageCodes.toCatalog(detect(text), catalog)
  }

  /** Stores the user's choice; "Turkish, do not translate" is `("tr", false)`. Other settings are kept. */
  suspend fun setChoice(
    bookId: String,
    code: String,
    translate: Boolean,
  ) {
    val language = requireNotNull(catalogCode(code)) { "blank language code" }
    val doTranslate = translate && translatable(language)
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
    return BookLanguage(code, settings?.translate == true && translatable(code))
  }

  /** False for Turkish, the target, and for Ottoman Turkish, which no translation pack reads. */
  private fun translatable(code: String): Boolean = code != TARGET_LANGUAGE_CODE && !AppLanguages.isOttoman(code)

  private class Detection(
    val code: String?,
    val pages: Int,
    val letters: Long,
    val winnerPages: Int,
  )

  private suspend fun detectBookLanguage(
    pageCount: Int,
    visiblePage: Int,
  ): Detection {
    val sampler = Sampler(catalog())
    scannedBookLanguage(sampler, pageCount, visiblePage)?.let { return it }
    val front = Votes()
    val body = Votes()
    val frontPages = HashSet<Int>()
    var textPages = 0
    var scannedPages = 0
    for (index in 0 until minOf(FRONT_PAGES, pageCount)) {
      if (front.done()) break
      frontPages += index
      val page = sampler.read(index)
      when {
        page == null -> if (sampler.unreadScan(index)) scannedPages++
        page.origin == PageOrigin.TEXT -> textPages++
        page.origin == PageOrigin.OCR -> scannedPages++
      }
      if (page != null) sampler.vote(page, front)
      if (textPages == 0 && scannedPages >= SCANNED_FRONT_PAGES) break
    }
    for (index in listOf(pageCount / 5, pageCount / 3, pageCount / 2).distinct()) {
      if (index !in 0 until pageCount || index in frontPages) continue
      sampler.read(index)?.let { sampler.vote(it, body) }
    }
    if (sampler.detections == 0) sampler.missingPack?.let { throw it }

    val group =
      when {
        front.isEmpty() -> body.winner()
        body.isEmpty() -> front.winner()
        else -> front.winner()?.takeIf { it == body.winner() }
      }
    return detection(group, front, body)
  }

  /**
   * The language of a scanned book from the pages of [samplePages], or null when one of them has
   * a text layer or none needed OCR: the text sampling then decides.
   */
  private suspend fun scannedBookLanguage(
    sampler: Sampler,
    pageCount: Int,
    visiblePage: Int,
  ): Detection? {
    val read = ArrayList<PageText>()
    var scannedPages = 0
    for (index in samplePages(pageCount, visiblePage, MAX_SCANNED_PAGES)) {
      val page = sampler.read(index)
      when {
        page == null -> if (sampler.unreadScan(index)) scannedPages++
        page.origin == PageOrigin.TEXT -> return null
        page.origin == PageOrigin.OCR -> scannedPages++
      }
      if (page != null) read += page
    }
    if (scannedPages == 0) return null
    // Votes are cast only once the book is known to be scanned, so a text book never counts a
    // probed page twice.
    val votes = Votes()
    for (page in read) sampler.vote(page, votes)
    if (sampler.detections == 0) sampler.missingPack?.let { throw it }
    return detection(votes.winner(), votes)
  }

  private fun detection(
    group: String?,
    vararg groups: Votes,
  ): Detection {
    val code =
      when (group) {
        null -> null
        TURKIC_GROUP -> if (groups.sumOf { it.turkishPages } > 0) TARGET_LANGUAGE_CODE else AZERBAIJANI
        else -> group
      }
    val winnerPages = group?.let { winner -> groups.sumOf { it.pagesOf(winner) } } ?: 0
    return Detection(code, groups.sumOf { it.pages }, groups.sumOf { it.letters }, winnerPages)
  }

  /**
   * Reads pages for the votes and remembers what each read gave, so a page sampled twice (by the
   * scanned-book probe and the front scan) is read once, and why some could not be read.
   */
  private inner class Sampler(
    private val catalog: Set<String>,
  ) {
    private val pages = HashMap<Int, PageText?>()

    // Pages that needed OCR and could not be read: no OCR pack, or OCR found no readable text.
    private val unreadScans = HashSet<Int>()

    var detections = 0
      private set
    var missingPack: MissingPackException? = null
      private set

    /** True when page [index] needed OCR and could not be read. */
    fun unreadScan(index: Int): Boolean = index in unreadScans

    /** The page, or null when it cannot be read; such a page is skipped. */
    suspend fun read(index: Int): PageText? {
      if (index in pages) return pages[index]
      val page =
        try {
          pageText(index, null).also { page ->
            // A scanned page read without OCR keeps only its short text layer; if no page names
            // the language, the missing OCR pack is the reason, not an unknown language.
            if (page.ocrRecommended && missingPack == null) missingPack = MissingPackException(MissingPackKind.OCR, null)
          }
        } catch (e: MissingPackException) {
          missingPack = e
          unreadScans += index
          null
        } catch (e: PageExtractionException) {
          if (e.reason == FailureReason.OCR_FAILED) unreadScans += index
          Log.w(TAG, "Page $index skipped for language detection", e)
          null
        }
      pages[index] = page
      return page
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

    /** Pages run through OCR to tell a scanned book's language, see [samplePages]. */
    const val MAX_SCANNED_PAGES = 3

    /** A detection resting on fewer voting pages and fewer letters is returned but not stored. */
    const val MIN_STORED_PAGES = 2
    const val MIN_STORED_LETTERS = 300L

    /** Pages that must vote Ottoman Turkish before it is stored. */
    const val MIN_STORED_OTTOMAN_PAGES = 2

    /** Arabic-script languages an Ottoman page is often detected as. */
    private val ARABIC_SCRIPT_CODES = setOf("ar", "fa", "ur")

    private const val AZERBAIJANI = "az"
    private const val TURKIC_GROUP = "tr+az"
    private const val TAG = "BookLanguageResolver"
  }
}
