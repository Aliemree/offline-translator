package dev.davidv.translator.library.translate

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.util.Log
import dev.davidv.translator.library.data.SegmentTranslationDao
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.storage.DiskFullNotice
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** How far a segment's translation can be trusted. */
enum class TranslationStatus {
  TRANSLATED,

  /** Translated, but a number of the source is missing from the translation. */
  SUSPECT,

  /** The engine could not translate this segment; [TranslatedSegment.text] is the source text. */
  FAILED,
}

data class TranslatedSegment(
  val text: String,
  val status: TranslationStatus,
)

/**
 * Turkish translations of the segments of one book, cached in Room per page, segment index and
 * source text hash, so a segment whose text changes is translated again and a cached row never
 * lands on another sentence.
 *
 * Missing segments are translated with the book's source language forced (automatic detection
 * drops short sentences) through [queue], at most [MAX_BATCH_SEGMENTS] segments or
 * [MAX_BATCH_CHARS] characters per engine call, so translation never runs beside OCR and a long
 * page does not hold the queue against the page on screen. When a batch fails it is split in
 * halves until the failing segments are isolated; only those are marked
 * [TranslationStatus.FAILED]. Cached rows are keyed by the model version of the book's pair, so
 * a change to an unrelated pack keeps them.
 *
 * A request for pages that already wait in the queue moves those jobs up to its priority; the
 * later request then finds their translations in the cache instead of translating again.
 */
class TranslationRepository(
  private val dao: SegmentTranslationDao,
  private val engine: BookEngine,
  private val queue: HeavyWorkQueue,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val diskFull: DiskFullNotice = DiskFullNotice.shared,
) {
  private class Key(
    val pageIndex: Int,
    val segmentIndex: Int,
    val hash: String,
  )

  private val lock = Any()

  // Priorities of the queued jobs of each page, so a later request for the page can boost them.
  private val waiting = HashMap<Int, MutableList<WorkPriority>>()

  /**
   * One result per entry of [segments], in the same order. [sourceLanguage] is the book's
   * language as any tag; [priority] is the [HeavyWorkQueue] priority of the engine calls.
   *
   * @throws IllegalArgumentException when [sourceLanguage] is blank or Turkish: a Turkish book is
   *   shown as it is and never reaches the engine.
   * @throws MissingPackException when the language pair is not installed; the engine is not called.
   * @throws TranslationFailedException when no segment could be translated.
   */
  suspend fun translations(
    bookId: String,
    segments: List<Segment>,
    sourceLanguage: String,
    priority: Int,
  ): List<TranslatedSegment> {
    val source = LanguageCodes.canonical(sourceLanguage)
    require(source != null) { "source language is blank" }
    require(LanguageCodes.primary(source) != TARGET_LANGUAGE_CODE) { "a Turkish book is not translated" }
    if (segments.isEmpty()) return emptyList()
    if (!withContext(ioDispatcher) { engine.canTranslate(source, TARGET_LANGUAGE_CODE) }) {
      throw MissingPackException(MissingPackKind.TRANSLATION, source)
    }
    val pair = "$source>$TARGET_LANGUAGE_CODE"
    val version = withContext(ioDispatcher) { engine.modelVersion(source, TARGET_LANGUAGE_CODE) }
    val keys = withContext(ioDispatcher) { keysOf(segments, source) }
    val results = arrayOfNulls<TranslatedSegment>(segments.size)
    segments.forEachIndexed { i, segment ->
      if (segment.text.isBlank()) results[i] = TranslatedSegment(segment.text, TranslationStatus.TRANSLATED)
    }
    fillFromCache(bookId, pair, version, segments, keys, results, segments.indices.toList())

    val missing = segments.indices.filter { results[it] == null }
    val lastIndices = keys.groupBy { it.pageIndex }.mapValues { (_, onPage) -> onPage.maxOf { it.segmentIndex } }
    var firstError: TranslationFailedException? = null
    if (missing.isNotEmpty()) {
      val pages = missing.map { keys[it].pageIndex }.toSet()
      val workPriority = register(pages, priority)
      try {
        for (batch in batches(missing, segments)) {
          queue.run(workPriority) {
            // A job queued earlier for the same page may have filled the cache meanwhile.
            fillFromCache(bookId, pair, version, segments, keys, results, batch)
            val todo = batch.filter { results[it] == null }
            if (todo.isNotEmpty()) {
              try {
                val error = translateSplitting(source, todo, segments, results)
                if (firstError == null) firstError = error
              } finally {
                // A caller that leaves while the engine runs (the reader moved to another page)
                // still keeps what the engine finished; batches not started yet are dropped.
                withContext(NonCancellable) { store(bookId, pair, version, todo, keys, results, lastIndices) }
              }
            }
          }
        }
      } finally {
        unregister(pages, workPriority)
      }
    }
    // Blank segments are returned as they are and do not count as translated.
    val error = firstError
    val anyTranslated = segments.indices.any { i -> segments[i].text.isNotBlank() && results[i]?.status != TranslationStatus.FAILED }
    if (error != null && !anyTranslated) throw error
    return results.map { checkNotNull(it) }
  }

  /**
   * The cached translations of [segments], in the same order, without calling the engine; null
   * for a segment that has none. All null when the pair is not installed, because the cache is
   * keyed by the installed model version. Blank segments come back as they are.
   */
  suspend fun cached(
    bookId: String,
    segments: List<Segment>,
    sourceLanguage: String,
  ): List<TranslatedSegment?> {
    val source = LanguageCodes.canonical(sourceLanguage)
    val results = arrayOfNulls<TranslatedSegment>(segments.size)
    if (source == null || LanguageCodes.primary(source) == TARGET_LANGUAGE_CODE || segments.isEmpty()) return results.toList()
    if (!withContext(ioDispatcher) { engine.canTranslate(source, TARGET_LANGUAGE_CODE) }) return results.toList()
    val version = withContext(ioDispatcher) { engine.modelVersion(source, TARGET_LANGUAGE_CODE) }
    val keys = withContext(ioDispatcher) { keysOf(segments, source) }
    segments.forEachIndexed { i, segment ->
      if (segment.text.isBlank()) results[i] = TranslatedSegment(segment.text, TranslationStatus.TRANSLATED)
    }
    fillFromCache(bookId, "$source>$TARGET_LANGUAGE_CODE", version, segments, keys, results, segments.indices.toList())
    return results.toList()
  }

  /**
   * Cache keys of [segments]; the hash covers the engine input too (see [TranslationInput.cacheText]).
   * Callers run it on [ioDispatcher]: the first Japanese key loads the kyujitai table from the APK,
   * and every key runs the old-spelling passes.
   */
  private fun keysOf(
    segments: List<Segment>,
    source: String,
  ): List<Key> = segments.map { Key(it.pageIndex, it.index, sourceHash(TranslationInput.cacheText(it.text, source))) }

  /** Forgets the queued jobs of a request, so later requests no longer boost them. */
  private fun unregister(
    pages: Set<Int>,
    priority: WorkPriority,
  ) {
    synchronized(lock) {
      for (page in pages) {
        val list = waiting[page] ?: continue
        list.remove(priority)
        if (list.isEmpty()) waiting.remove(page)
      }
    }
  }

  private fun register(
    pages: Set<Int>,
    priority: Int,
  ): WorkPriority =
    synchronized(lock) {
      for (page in pages) waiting[page]?.forEach { it.boost(priority) }
      WorkPriority(priority).also { created -> pages.forEach { page -> waiting.getOrPut(page) { mutableListOf() }.add(created) } }
    }

  /**
   * Fills the entries of [indices] that have a cached row with the current source hash. Rows of
   * an older text of the same segment stay in the table until the segment is translated again.
   */
  private suspend fun fillFromCache(
    bookId: String,
    pair: String,
    version: String,
    segments: List<Segment>,
    keys: List<Key>,
    results: Array<TranslatedSegment?>,
    indices: List<Int>,
  ) {
    val open = indices.filter { results[it] == null }
    for ((page, onPage) in open.groupBy { keys[it].pageIndex }) {
      val rows = dao.find(bookId, page, pair, version).associateBy { it.segmentIndex to it.sourceHash }
      for (i in onPage) {
        val row = rows[keys[i].segmentIndex to keys[i].hash] ?: continue
        // Rows cached before the cleanup existed may still hold stray spaces, or a chapter numeral
        // translated as a word ("I." as "Ben.").
        val source = segments[i].text
        val text = if (TranslationInput.isNumeralLabel(source)) source else tidyTranslation(row.text)
        results[i] = TranslatedSegment(text, status(source, text))
      }
    }
  }

  /**
   * Translates [todo] into [results]. A failed call is split in halves and each half is tried
   * again, so one unroutable segment costs about two calls per halving instead of one call per
   * segment; a single segment that still fails keeps its source text. Returns the first segment
   * failure, or null. Stops early when the caller is cancelled.
   */
  private suspend fun translateSplitting(
    source: String,
    todo: List<Int>,
    segments: List<Segment>,
    results: Array<TranslatedSegment?>,
  ): TranslationFailedException? {
    currentCoroutineContext().ensureActive()
    val texts = todo.map { segments[it].text }
    try {
      put(todo, texts, translateChecked(source, texts.map { TranslationInput.forEngine(it, source) }), results)
      retryNumbers(source, todo.filter { results[it]?.status == TranslationStatus.SUSPECT }, segments, results)
      return null
    } catch (e: TranslationFailedException) {
      if (todo.size == 1) {
        Log.w(TAG, "Segment ${segments[todo[0]].id} could not be translated", e)
        results[todo[0]] = TranslatedSegment(texts[0], TranslationStatus.FAILED)
        return e
      }
    }
    val half = todo.size / 2
    val first = translateSplitting(source, todo.subList(0, half), segments, results)
    val second = translateSplitting(source, todo.subList(half, todo.size), segments, results)
    return first ?: second
  }

  /**
   * Translates [suspect] segments, whose translation changed or lost a number, once more with
   * every number replaced by a placeholder (see [TranslationInput.protectNumbers]). A segment
   * takes the new translation only when every placeholder came back once and no digit was added;
   * otherwise, or when the engine fails, it keeps its first translation and stays suspect. A
   * segment whose first translation wrote each lost number as a Turkish word ("3" as "üç") is not
   * tried again: that translation is right, and the placeholder one is often clumsier.
   */
  private fun retryNumbers(
    source: String,
    suspect: List<Int>,
    segments: List<Segment>,
    results: Array<TranslatedSegment?>,
  ) {
    val retried = suspect.filterNot { i -> TranslationInput.missingNumbersAreWords(segments[i].text, results[i]?.text.orEmpty()) }
    if (retried.isEmpty()) return
    val protected = retried.map { TranslationInput.protectNumbers(TranslationInput.forEngine(segments[it].text, source)) }
    val translated =
      try {
        translateChecked(source, protected.map { it.text })
      } catch (e: TranslationFailedException) {
        Log.w(TAG, "Number retry of ${retried.size} segments failed", e)
        return
      }
    retried.forEachIndexed { n, i ->
      val restored = TranslationInput.restoreNumbers(translated[n], protected[n]) ?: return@forEachIndexed
      val original = segments[i].text
      val text = tidyTranslation(withoutAddedDash(original, TranslationInput.fromEngine(original, restored)))
      if (status(original, text) == TranslationStatus.TRANSLATED) results[i] = TranslatedSegment(text, TranslationStatus.TRANSLATED)
    }
  }

  private fun translateChecked(
    source: String,
    texts: List<String>,
  ): List<String> {
    val translated = engine.translateOrdered(source, TARGET_LANGUAGE_CODE, texts)
    if (translated.size != texts.size) {
      throw TranslationFailedException("translation returned ${translated.size} entries for ${texts.size} inputs")
    }
    return translated
  }

  private fun put(
    indices: List<Int>,
    texts: List<String>,
    translated: List<String>,
    results: Array<TranslatedSegment?>,
  ) {
    indices.forEachIndexed { n, i ->
      val text = tidyTranslation(withoutAddedDash(texts[n], TranslationInput.fromEngine(texts[n], translated[n])))
      results[i] = TranslatedSegment(text, status(texts[n], text))
    }
  }

  /**
   * Replaces the rows of the translated segments and the stale rows of their pages (see
   * [SegmentTranslationDao.replaceSegments]); failed segments and segments the engine did not
   * reach are not stored, so they are tried again later. [lastIndices] holds the last segment index of each page in the request: the
   * segments a caller passes for a page always include the page's last sentence. A failed write
   * (the book was deleted meanwhile) only costs a later re-translation, so it is logged and the
   * translations are still returned. A full disk also raises [diskFull] once per process.
   */
  private suspend fun store(
    bookId: String,
    pair: String,
    version: String,
    todo: List<Int>,
    keys: List<Key>,
    results: Array<TranslatedSegment?>,
    lastIndices: Map<Int, Int>,
  ) {
    val done = todo.filter { i -> results[i].let { it != null && it.status != TranslationStatus.FAILED } }
    if (done.isEmpty()) return
    try {
      for ((page, onPage) in done.groupBy { keys[it].pageIndex }) {
        val rows =
          onPage.map { i ->
            val key = keys[i]
            SegmentTranslationEntity(bookId, key.pageIndex, key.segmentIndex, key.hash, pair, version, checkNotNull(results[i]).text)
          }
        dao.replaceSegments(bookId, page, pair, lastIndices.getValue(page), rows)
      }
    } catch (e: SQLiteFullException) {
      // The translations are still shown; the reader is told once that they are not kept.
      Log.w(TAG, "Translations of book $bookId were not cached: the disk is full")
      diskFull.report()
    } catch (e: SQLiteException) {
      Log.w(TAG, "Translations of book $bookId were not cached", e)
    }
  }

  companion object {
    const val MAX_BATCH_SEGMENTS = 40
    const val MAX_BATCH_CHARS = 6000
    private const val TAG = "TranslationRepository"

    /**
     * Splits [indices] into runs of at most [MAX_BATCH_SEGMENTS] segments and [MAX_BATCH_CHARS]
     * characters; a longer single segment forms a batch of its own.
     */
    private fun batches(
      indices: List<Int>,
      segments: List<Segment>,
    ): List<List<Int>> {
      val batches = mutableListOf<List<Int>>()
      var current = mutableListOf<Int>()
      var chars = 0
      for (i in indices) {
        val length = segments[i].text.length
        if (current.isNotEmpty() && (current.size == MAX_BATCH_SEGMENTS || chars + length > MAX_BATCH_CHARS)) {
          batches += current
          current = mutableListOf()
          chars = 0
        }
        current += i
        chars += length
      }
      if (current.isNotEmpty()) batches += current
      return batches
    }

    /** The engine sometimes opens a translation with a dialogue dash the source does not have. */
    internal fun withoutAddedDash(
      source: String,
      translated: String,
    ): String {
      if (source.trimStart().firstOrNull()?.let(::isDash) == true) return translated
      val trimmed = translated.trimStart()
      return if (trimmed.length >= 2 && isDash(trimmed[0]) && trimmed[1] == ' ') trimmed.substring(2).trimStart() else translated
    }

    /** Any Unicode dash, the horizontal bar used for dialogue, or the minus sign. */
    private fun isDash(c: Char): Boolean = Character.getType(c) == Character.DASH_PUNCTUATION.toInt() || c == '\u2015' || c == '\u2212'

    /**
     * [TranslationStatus.SUSPECT] when a digit run of [source] (a year, a note marker) does not
     * appear in [translated]. Digits are compared by value, so other digit scripts match; a
     * separator between a digit and a following group of exactly three digits is removed and
     * leading zeros are dropped, so "10000" and "10.000" agree, and so do "3:00" and "03.00".
     */
    internal fun status(
      source: String,
      translated: String,
    ): TranslationStatus {
      val wanted = digitRuns(source)
      if (wanted.isEmpty()) return TranslationStatus.TRANSLATED
      val found = digitRuns(translated)
      return if (found.containsAll(wanted)) TranslationStatus.TRANSLATED else TranslationStatus.SUSPECT
    }

    private fun digitRuns(text: String): Set<String> {
      val ascii = StringBuilder(text.length)
      for (c in text) ascii.append(if (c.isDigit()) Character.forDigit(c.digitToInt(), RADIX) else c)
      val joined = groupSeparator.replace(ascii, "")
      return digitRun.findAll(joined).mapTo(HashSet()) { it.value.trimStart('0').ifEmpty { "0" } }
    }

    private val digitRun = Regex("[0-9]+")

    // Thousands separators: period, comma, apostrophes and spaces, before a group of three digits.
    private val groupSeparator = Regex("(?<=[0-9])[.,'’ \u00A0\u202F\u2009](?=[0-9]{3}(?![0-9]))")

    private const val RADIX = 10
  }
}

/** First 16 hex characters of the SHA-256 of [text] in UTF-8. */
internal fun sourceHash(text: String): String =
  MessageDigest
    .getInstance("SHA-256")
    .digest(text.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }
    .take(16)
