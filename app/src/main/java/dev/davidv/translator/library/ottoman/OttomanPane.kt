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

  /**
   * The lexicon records of the word written [form], or, when it has none, of its [stem] (the
   * word without the suffixes the reading split off); empty when neither is in the lexicon.
   */
  suspend fun lookup(
    form: String,
    stem: String?,
  ): List<LexEntryView> = emptyList()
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

  override suspend fun lookup(
    form: String,
    stem: String?,
  ): List<LexEntryView> =
    withContext(Dispatchers.Default) {
      lexicon.engine()?.lookupWord(form, stem).orEmpty()
    }
}

/**
 * The records of the word written [form], or, when it has none, of its [stem]: a suffixed word
 * such as کتابلر is not a headword, but the stem its reading split off is. Empty when neither is
 * in the lexicon.
 */
internal fun OtaSentences.lookupWord(
  form: String,
  stem: String?,
): List<LexEntryView> = lookup(form).ifEmpty { stem?.takeIf { it.isNotBlank() && it != form }?.let(::lookup).orEmpty() }
