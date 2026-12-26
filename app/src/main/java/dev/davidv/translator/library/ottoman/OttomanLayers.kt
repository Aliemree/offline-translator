package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.translate.TranslatedSegment
import dev.davidv.translator.library.translate.TranslationStatus
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.bindings.LexEntryView
import uniffi.bindings.OcrWordSpan
import uniffi.bindings.OtaSentence
import uniffi.bindings.QuoteKind
import uniffi.bindings.TokenOverride
import uniffi.bindings.UserLexEntry

/**
 * The transliteration engine as the reader uses it. In the app it wraps the native engine; tests
 * give a fake. [lexiconVersion] identifies the open lexicon pack by its content (data version and
 * manifest digest), so two packs that share a version string still differ; it is empty while no
 * lexicon pack is installed: words are then read by the spelling rules and the user's own readings
 * only.
 */
interface OtaSentences {
  fun sentence(
    text: String,
    ocr: List<OcrWordSpan>,
    overrides: List<TokenOverride>,
    quoteOff: Boolean,
  ): OtaSentence

  fun setUserLexicon(entries: List<UserLexEntry>)

  val lexiconVersion: String

  /** The lexicon records of the word written [form]; empty when the word is not in the lexicon. */
  fun lookup(form: String): List<LexEntryView> = emptyList()

  /** Lexicon record [lexId] of a reading's candidate; null when the lexicon has no such record. */
  fun lookupRecord(lexId: UInt): LexEntryView? = null

  /**
   * Share (0..1) of [words] the lexicon pack or the user's entries can read; 0 without a reading.
   * Every engine answers it, since the scan review's suggestions rest on it.
   */
  fun hitRate(words: List<String>): Float
}

/**
 * The Latin and present-day layers of one page: one sentence per pane sentence, null for a
 * sentence without an Ottoman original. [lexiconMissing] is true when the readings were made
 * without the lexicon pack. [lexiconVersion] is the lexicon the readings were made with; their
 * candidates' lexicon ids name records of that lexicon only.
 */
data class OtaPageLayers(
  val sentences: List<OtaSentence?>,
  val lexiconMissing: Boolean,
  val lexiconVersion: String = "",
)

/**
 * Transliterates the sentences of Ottoman pages with the user's corrections. Results are kept in
 * memory for the last [CACHE_PAGES] pages, keyed by the book, the sentences' ids and text, the
 * lexicon version and the corrections' version, so switching layers or turning back a page reads
 * no sentence twice; nothing is stored on disk and nothing goes to the translation cache.
 *
 * [engine] is asked on every call, so an installed or removed lexicon pack takes effect on the next
 * page; it returns null when the native engine cannot run at all.
 */
class OttomanLayers(
  private val engine: () -> OtaSentences?,
  private val fixes: OttomanFixes,
  private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
  // A page's text revision is its sentences' ids and text plus the recognizer's word marks and the
  // quotation class of each sentence: a new recognition with the same letters but other word
  // levels draws other marks.
  private data class Key(
    val bookId: String,
    val sentences: List<Pair<String, String>>,
    val marks: List<Pair<List<OtaWordMark>, QuoteKind>?>,
    val lexiconVersion: String,
    val fixVersion: Long,
  )

  private val cache =
    object : LinkedHashMap<Key, OtaPageLayers>(CACHE_PAGES, 0.75f, true) {
      override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, OtaPageLayers>?): Boolean = size > CACHE_PAGES
    }

  // Held while a page is read: from handing the engine the user lexicon to its last sentence.
  private val engineLock = Mutex()

  // The engine and corrections version the user lexicon was last handed to; guarded by [engineLock].
  private var userLexiconOf: Pair<OtaSentences, Long>? = null

  /**
   * The layers of [segments], cut from [window]; [views] holds each sentence's Ottoman original
   * (null for a sentence without one). A sentence without an original and an unreadable line
   * ([OtaSegmentView.unreadableLine]) get no reading. Null when the engine cannot run.
   * Everything runs on [dispatcher]: opening the engine reads the lexicon pack, and handing it the
   * user lexicon rebuilds a native map.
   */
  suspend fun sentences(
    bookId: String,
    segments: List<Segment>,
    views: List<OtaSegmentView?>,
    window: List<PageText>,
  ): OtaPageLayers? {
    require(views.size == segments.size) { "views do not match the sentences" }
    return withContext(dispatcher) {
      val engine = engine() ?: return@withContext null
      val version = fixes.version
      val marks = views.map { view -> view?.let { it.originalMarks to it.quote } }
      val key = Key(bookId, segments.map { it.id to it.text }, marks, engine.lexiconVersion, version)
      synchronized(cache) { cache[key] }?.let { return@withContext it }
      // The engine holds one user lexicon at a time, so handing it the entries and reading the page
      // with them is one step: a second caller cannot swap the lexicon in between.
      engineLock.withLock { readPage(engine, key, version, bookId, segments, views, window) }
    }
  }

  private suspend fun readPage(
    engine: OtaSentences,
    key: Key,
    version: Long,
    bookId: String,
    segments: List<Segment>,
    views: List<OtaSegmentView?>,
    window: List<PageText>,
  ): OtaPageLayers {
    synchronized(cache) { cache[key] }?.let { return it }
    if (userLexiconOf.let { it == null || it.first !== engine || it.second != version }) {
      engine.setUserLexicon(fixes.userEntries())
      userLexiconOf = engine to version
    }
    val pageFixes =
      fixes.forPages(
        bookId,
        segments.flatMap {
          it.pageSpans.map {
              span ->
            span.pageIndex
          }
        } + segments.map { it.pageIndex },
      )
    val sentences =
      segments.mapIndexed { i, segment ->
        // An unreadable line has no reading to make.
        val view = views[i]?.takeUnless { it.unreadableLine } ?: return@mapIndexed null
        val ocr = view.originalMarks.map { OcrWordSpan(it.start.toUInt(), it.end.toUInt(), it.level) }
        val quoteOff = pageFixes.quoteOff(segment, window)
        val plain = engine.sentence(segment.text, ocr, emptyList(), quoteOff)
        val overrides = pageFixes.overrides(segment, window, plain)
        if (overrides.isEmpty()) plain else engine.sentence(segment.text, ocr, overrides, quoteOff)
      }
    val layers = OtaPageLayers(sentences, lexiconMissing = engine.lexiconVersion.isEmpty(), lexiconVersion = engine.lexiconVersion)
    synchronized(cache) { cache[key] = layers }
    return layers
  }

  /**
   * The sentences of [segments] in [layer] for readers of the page pipeline (narration): the
   * Latin or present-day text, or null translations for the original layer, whose sentences are
   * read as written. A sentence without an Ottoman original keeps its own text.
   */
  fun translated(
    segments: List<Segment>,
    layers: OtaPageLayers,
    layer: OtaLayer,
  ): List<TranslatedSegment?> =
    segments.mapIndexed { i, segment ->
      if (layer == OtaLayer.ORIG) return@mapIndexed null
      val sentence = layers.sentences.getOrNull(i)
      val text =
        when {
          sentence == null -> segment.text
          layer == OtaLayer.LATN -> sentence.latin
          else -> sentence.modern
        }
      TranslatedSegment(text, TranslationStatus.TRANSLATED)
    }

  /** Drops every kept page; the next call reads its sentences again. */
  fun trim() {
    // A call in progress keeps its own result and may store it again.
    synchronized(cache) { cache.clear() }
  }

  /** Number of pages kept in memory; for tests. */
  internal val cachedPages: Int get() = synchronized(cache) { cache.size }

  companion object {
    const val CACHE_PAGES = 64
  }
}
