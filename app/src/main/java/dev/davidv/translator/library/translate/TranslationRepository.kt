package dev.davidv.translator.library.translate

import android.database.sqlite.SQLiteException
import android.util.Log
import dev.davidv.translator.library.data.SegmentTranslationDao
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.Segment
import dev.davidv.translator.library.text.TranslationFailedException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
 * page does not hold the queue against the page on screen. When a batch fails, its segments are
 * translated one by one and only the ones that still fail are marked [TranslationStatus.FAILED].
 *
 * A request for pages that already wait in the queue moves those jobs up to its priority; the
 * later request then finds their translations in the cache instead of translating again.
 */
class TranslationRepository(
  private val dao: SegmentTranslationDao,
  private val engine: BookEngine,
  private val queue: HeavyWorkQueue,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    val version = withContext(ioDispatcher) { engine.modelVersion() }
    val keys = segments.map { Key(it.pageIndex, it.index, sourceHash(it.text)) }
    val results = arrayOfNulls<TranslatedSegment>(segments.size)
    segments.forEachIndexed { i, segment ->
      if (segment.text.isBlank()) results[i] = TranslatedSegment(segment.text, TranslationStatus.TRANSLATED)
    }
    fillFromCache(bookId, pair, version, segments, keys, results, segments.indices.toList())

    val missing = segments.indices.filter { results[it] == null }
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
              val error = translateBatch(source, todo, segments, results)
              if (firstError == null) firstError = error
              currentCoroutineContext().ensureActive()
              store(bookId, pair, version, todo, keys, results)
            }
          }
        }
      } finally {
        unregister(pages, workPriority)
      }
    }
    val error = firstError
    if (error != null && results.all { it == null || it.status == TranslationStatus.FAILED }) throw error
    return results.map { checkNotNull(it) }
  }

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
        results[i] = TranslatedSegment(row.text, status(segments[i].text, row.text))
      }
    }
  }

  /**
   * Translates [todo] into [results]. A failed batch is retried one segment at a time; a segment
   * that still fails keeps its source text. Returns the first segment failure, or null.
   */
  private fun translateBatch(
    source: String,
    todo: List<Int>,
    segments: List<Segment>,
    results: Array<TranslatedSegment?>,
  ): TranslationFailedException? {
    val texts = todo.map { segments[it].text }
    try {
      put(todo, texts, translateChecked(source, texts), results)
      return null
    } catch (e: TranslationFailedException) {
      if (todo.size == 1) {
        results[todo[0]] = TranslatedSegment(texts[0], TranslationStatus.FAILED)
        return e
      }
      Log.w(TAG, "Batch of ${todo.size} segments failed; translating them one by one", e)
    }
    var firstError: TranslationFailedException? = null
    todo.forEachIndexed { n, i ->
      try {
        put(listOf(i), listOf(texts[n]), translateChecked(source, listOf(texts[n])), results)
      } catch (e: TranslationFailedException) {
        Log.w(TAG, "Segment ${segments[i].id} could not be translated", e)
        results[i] = TranslatedSegment(texts[n], TranslationStatus.FAILED)
        if (firstError == null) firstError = e
      }
    }
    return firstError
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
      val text = withoutAddedDash(texts[n], translated[n])
      results[i] = TranslatedSegment(text, status(texts[n], text))
    }
  }

  /**
   * Replaces the rows of the translated segments; failed segments are not stored, so they are
   * tried again later. A failed write (the book was deleted meanwhile) only costs a later
   * re-translation, so it is logged and the translations are still returned.
   */
  private suspend fun store(
    bookId: String,
    pair: String,
    version: String,
    todo: List<Int>,
    keys: List<Key>,
    results: Array<TranslatedSegment?>,
  ) {
    val done = todo.filter { results[it]?.status != TranslationStatus.FAILED }
    if (done.isEmpty()) return
    try {
      for ((page, onPage) in done.groupBy { keys[it].pageIndex }) {
        dao.deleteSegments(bookId, page, pair, onPage.map { keys[it].segmentIndex })
      }
      dao.upsertAll(
        done.map { i ->
          val key = keys[i]
          SegmentTranslationEntity(bookId, key.pageIndex, key.segmentIndex, key.hash, pair, version, checkNotNull(results[i]).text)
        },
      )
    } catch (e: SQLiteException) {
      Log.w(TAG, "Translations of book $bookId were not cached", e)
    }
  }

  companion object {
    const val MAX_BATCH_SEGMENTS = 40
    const val MAX_BATCH_CHARS = 6000
    private const val TAG = "TranslationRepository"
    private const val DASHES = "-–—"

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
      if (source.trimStart().firstOrNull()?.let { it in DASHES } == true) return translated
      val trimmed = translated.trimStart()
      return if (trimmed.length >= 2 && trimmed[0] in DASHES && trimmed[1] == ' ') trimmed.substring(2).trimStart() else translated
    }

    /**
     * [TranslationStatus.SUSPECT] when a digit run of [source] (a year, a note marker) does not
     * appear in [translated]. Digits are compared by value, so other digit scripts match, and runs
     * are compared whole, so "1,000" and "1.000" agree.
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
      val runs = HashSet<String>()
      val run = StringBuilder()
      for (c in text) {
        if (c.isDigit()) {
          run.append(Character.forDigit(c.digitToInt(), RADIX))
        } else if (run.isNotEmpty()) {
          runs += run.toString()
          run.setLength(0)
        }
      }
      if (run.isNotEmpty()) runs += run.toString()
      return runs
    }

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
