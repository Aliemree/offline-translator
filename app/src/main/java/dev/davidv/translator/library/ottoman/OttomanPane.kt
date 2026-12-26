package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import uniffi.bindings.LexEntryView
import uniffi.bindings.OtaToken

/** The Latin layer and the user's corrections as one book's pane uses them. */
interface OttomanPane {
  /** The layers of a page's sentences; see [OttomanLayers.sentences]. */
  suspend fun layers(
    segments: List<Segment>,
    views: List<OtaSegmentView?>,
    window: List<PageText>,
  ): OtaPageLayers?

  /** Saves the user's reading of [token]; see [OttomanFixes.saveReading]. */
  suspend fun saveReading(
    segment: Segment,
    window: List<PageText>,
    token: OtaToken,
    layer: OtaLayer,
    text: String,
    everywhere: Boolean,
  )

  /** Marks [segment] as Ottoman text rather than a quotation. */
  suspend fun setQuoteOff(
    segment: Segment,
    window: List<PageText>,
  )

  /** How many of the user's original-text corrections of [pageIndex] no longer fit its text. */
  fun unmatchedFixes(pageIndex: Int): Int

  /** The lexicon pack's state, read off the main thread. */
  suspend fun lexiconState(): LexiconState

  /** Whether the lexicon pack is published, so a download can be offered. */
  val lexiconReleased: Boolean

  /** Emits when the lexicon pack was installed or removed; kept pages must be read again. */
  val changes: Flow<Unit>

  /** What the dictionary says about [word] for the meaning card; see [meaningOf]. */
  suspend fun lookup(word: OtaToken): OtaMeaning = OtaMeaning.Failed
}

/**
 * The app's lexicon holder and its change signal: the language manager calls [changed] after it
 * installed or removed the pack, which reopens the engine and tells open panes.
 */
class OttomanLexiconChanges(
  private val lexicon: OttomanLexicon,
) {
  private val events = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
  val changes: SharedFlow<Unit> = events.asSharedFlow()

  fun changed() {
    lexicon.reload()
    events.tryEmit(Unit)
  }
}

/** [OttomanPane] of book [bookId] over the app's shared [layers], [fixes] and [lexicon]. */
class BookOttomanPane(
  private val bookId: String,
  private val layers: OttomanLayers,
  private val fixes: OttomanFixes,
  private val lexicon: OttomanLexicon,
  private val lexiconChanges: OttomanLexiconChanges,
) : OttomanPane {
  override suspend fun layers(
    segments: List<Segment>,
    views: List<OtaSegmentView?>,
    window: List<PageText>,
  ): OtaPageLayers? = layers.sentences(bookId, segments, views, window)

  override suspend fun saveReading(
    segment: Segment,
    window: List<PageText>,
    token: OtaToken,
    layer: OtaLayer,
    text: String,
    everywhere: Boolean,
  ) = fixes.saveReading(bookId, segment, window, token, layer, text, everywhere)

  override suspend fun setQuoteOff(
    segment: Segment,
    window: List<PageText>,
  ) = fixes.setQuoteOff(bookId, segment, window)

  override fun unmatchedFixes(pageIndex: Int): Int = fixes.unmatched(bookId, pageIndex)

  override suspend fun lexiconState(): LexiconState = withContext(Dispatchers.IO) { lexicon.state() }

  override val lexiconReleased: Boolean get() = OttomanPacks.lexiconReleased()

  override val changes: Flow<Unit> get() = lexiconChanges.changes

  override suspend fun lookup(word: OtaToken): OtaMeaning =
    withContext(Dispatchers.Default) {
      val engine = lexicon.engine() ?: return@withContext OtaMeaning.Failed
      engine.meaningOf(word, packInstalled = lexicon.state() == LexiconState.INSTALLED)
    }
}

/** What the meaning card shows for one word. */
sealed interface OtaMeaning {
  /**
   * The word's lexicon [entries]. [readAs] is the Latin stem when the word is no headword itself
   * and the entry is the record its reading used (a suffixed word, an izafet ending); null when
   * the word as written is the headword.
   */
  data class Found(
    val entries: List<LexEntryView>,
    val readAs: String?,
  ) : OtaMeaning

  /**
   * Neither the word nor its reading is in the lexicon. When [packMissing], no lexicon pack is
   * installed and only the built-in list of common words was searched.
   */
  data class NotFound(
    val packMissing: Boolean,
  ) : OtaMeaning

  /** The lexicon could not be searched. */
  data object Failed : OtaMeaning
}

/**
 * The records of [word] as written; when it is no headword, the record its chosen reading used,
 * found by the candidate's lexicon id. A suffixed word such as کتابلری or an izafet ending such as
 * دریای is read by a headword's record, and the card shows that record, so the card and the Latin
 * layer never disagree on whether the word is in the lexicon. [packInstalled] tells a word missing
 * from the pack from one searched only in the built-in list.
 */
internal fun OtaSentences.meaningOf(
  word: OtaToken,
  packInstalled: Boolean,
): OtaMeaning {
  val exact = lookup(word.form)
  if (exact.isNotEmpty()) return OtaMeaning.Found(exact, readAs = null)
  val chosen = word.latin.getOrNull(word.chosen.toInt())
  val record = chosen?.lexId?.let(::lookupRecord)
  if (record != null) return OtaMeaning.Found(listOf(record), readAs = chosen.stem?.takeIf { it.isNotBlank() })
  return OtaMeaning.NotFound(packMissing = !packInstalled)
}
