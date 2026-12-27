package dev.davidv.translator.library.narration

import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageSpan
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE

/** What narration reads for a foreign book; the names are the stored `book_settings.readMode` values. */
enum class ReadMode { TRANSLATION, ORIGINAL }

/**
 * How a book is narrated: its text is read in [bookLanguage], translated into Turkish first when
 * [translate] is true, and spoken with a voice for [voiceLanguage]. [normalize] is true only when
 * the spoken text is Turkish, because the speech normalizer knows Turkish numbers and
 * abbreviations only. [otaLayer] is set for a book in Ottoman Turkish: its sentences are read from
 * that layer (Latin-letter or present-day Turkish), never in Arabic script and never translated.
 */
data class NarrationSource(
  val bookLanguage: String,
  val voiceLanguage: String,
  val translate: Boolean,
  val normalize: Boolean,
  val otaLayer: OtaLayer? = null,
)

object NarrationSourceResolver {
  /**
   * The narration source of a book in [language] read in [readMode]. A Turkish book is always read
   * as written, whatever [readMode] says. A foreign book is read as a Turkish translation only in
   * [ReadMode.TRANSLATION] and only when the user lets the book be translated
   * ([BookLanguage.translate]); otherwise its original text is read with a voice of its own
   * language, so narration never translates a book the reader shows untranslated.
   *
   * A book in Ottoman Turkish is read by the Turkish voice in either mode: the present-day layer in
   * [ReadMode.TRANSLATION] and the Latin-letter layer in [ReadMode.ORIGINAL]. No voice reads
   * Arabic script, so neither mode reads the original letters.
   *
   * Returns null while the book language is not known (for example a scanned book not detected
   * yet); the caller then asks the user for it.
   */
  fun resolve(
    language: BookLanguage,
    readMode: ReadMode,
  ): NarrationSource? {
    val code = language.code ?: return null
    if (AppLanguages.isOttoman(code)) {
      val layer = if (readMode == ReadMode.TRANSLATION) OtaLayer.MODERN else OtaLayer.LATN
      return NarrationSource(code, TARGET_LANGUAGE_CODE, translate = false, normalize = true, otaLayer = layer)
    }
    if (LanguageCodes.primary(code) == TARGET_LANGUAGE_CODE) {
      return NarrationSource(code, TARGET_LANGUAGE_CODE, translate = false, normalize = true)
    }
    return if (readMode == ReadMode.TRANSLATION && language.translate) {
      NarrationSource(code, TARGET_LANGUAGE_CODE, translate = true, normalize = true)
    } else {
      NarrationSource(code, code, translate = false, normalize = false)
    }
  }
}

/**
 * The read mode of an Ottoman book's narration layer, and back: the present-day layer stands where
 * a foreign book has its translation, the Latin-letter layer where it has its original.
 */
object OttomanReadMode {
  fun of(layer: OtaLayer): ReadMode = if (layer == OtaLayer.LATN) ReadMode.ORIGINAL else ReadMode.TRANSLATION

  fun layer(mode: ReadMode): OtaLayer = if (mode == ReadMode.ORIGINAL) OtaLayer.LATN else OtaLayer.MODERN
}

/**
 * One sentence as narration speaks it. [segmentId], [pageIndex] and [index] are those of the
 * source [dev.davidv.translator.library.text.Segment], so the pane and the saved reading position
 * name the same sentence. [index] is `Segment.index`, not a position in [PageScript.Items.items];
 * use [segmentId] for identity. [spans] holds highlight boxes only on pages whose geometry is
 * trusted. [guessedReading] is true for an Ottoman reading made without the lexicon pack, so the
 * listener is told it is an estimate.
 */
data class NarrationItem(
  val segmentId: String,
  val pageIndex: Int,
  val index: Int,
  val spokenText: String,
  val language: String,
  val spans: List<PageSpan>,
  val guessedReading: Boolean = false,
  val endsParagraph: Boolean = false,
)

/**
 * Why a sentence, or part of one, was not spoken. [QUOTE] is an Arabic or Persian quotation in an
 * Ottoman book, the whole sentence or a part of a spoken one: it is kept in Arabic script, which no
 * voice reads, and the pane shows its note instead.
 */
enum class SkipReason { SYNTHESIS, TRANSLATION, QUOTE }

data class SkippedSegment(
  val segmentId: String,
  val pageIndex: Int,
  val reason: SkipReason,
)

/** The narration of one page. */
sealed interface PageScript {
  val pageIndex: Int

  /**
   * The sentences that start on [pageIndex], in reading order. Both lists are empty when the page
   * holds only the end of a sentence from the page before.
   */
  data class Items(
    override val pageIndex: Int,
    val items: List<NarrationItem>,
    val skipped: List<SkippedSegment>,
  ) : PageScript

  /** The page has no body text. */
  data class NoText(
    override val pageIndex: Int,
  ) : PageScript
}

/** The pages of one book as narration reads them. */
interface NarrationPages {
  val pageCount: Int

  /**
   * The narration of page [pageIndex], read at [priority].
   *
   * @throws dev.davidv.translator.library.text.MissingPackException when the page or its
   *   translation needs a pack that is not installed.
   * @throws dev.davidv.translator.library.text.PageExtractionException when the page cannot be read.
   * @throws dev.davidv.translator.library.text.TranslationFailedException when no sentence of the
   *   page could be translated, or the translations do not match the page's sentences.
   * @throws OttomanReadingFailedException when the Ottoman reading of the page cannot be made.
   */
  suspend fun page(
    pageIndex: Int,
    priority: Int,
  ): PageScript
}

/** Where narration starts: page [pageIndex], at sentence [segmentId] or at the page's first sentence when null. */
data class NarrationStart(
  val pageIndex: Int,
  val segmentId: String?,
)

private val segmentIdPattern = Regex("""p(\d+):s\d+""")

/**
 * The page a segment id of the form `p{page}:s{index}` starts on, or null when [segmentId] does not
 * have that form (for example a position saved by another version), so the caller falls back to a
 * page start instead of failing.
 */
fun segmentPage(segmentId: String): Int? =
  segmentIdPattern
    .matchEntire(segmentId)
    ?.groupValues
    ?.get(1)
    ?.toIntOrNull()

/** Where the narration engine is in its life cycle. */
enum class NarrationStatus { IDLE, PREPARING, PLAYING, BUFFERING, PAUSED, ENDED, ERROR }

/** Why narration stopped with [NarrationStatus.ERROR]. */
sealed interface NarrationError {
  /** No speech voice is installed for [language]. */
  data class NoVoice(
    val language: String,
  ) : NarrationError

  /** A page needs a model pack that is not installed. */
  data class MissingPack(
    val kind: MissingPackKind,
    val sourceLanguage: String?,
  ) : NarrationError

  /** No sentence of page [pageIndex] could be translated. */
  data class TranslationFailed(
    val pageIndex: Int,
  ) : NarrationError

  /**
   * The Ottoman reading of page [pageIndex] could not be made (no transliteration engine ran), so
   * nothing of it is spoken; nothing is translated in an Ottoman book.
   */
  data class OttomanReadingFailed(
    val pageIndex: Int,
  ) : NarrationError

  /** Page [pageIndex] could not be read. */
  data class PageUnreadable(
    val pageIndex: Int,
    val reason: FailureReason,
  ) : NarrationError

  /** Several sentences in a row could not be synthesized. */
  data object RepeatedSynthesisFailure : NarrationError

  /** The audio output failed again after it was rebuilt, for example after a route change. */
  data object AudioOutputFailed : NarrationError
}

/** Information shown next to narration that does not stop it. */
sealed interface NarrationNote {
  /** Pages [first] to [last] have no text to read and were passed over. */
  data class NoTextPages(
    val first: Int,
    val last: Int,
  ) : NarrationNote

  /** Page [pageIndex] could not be read or translated and was passed over; [reason] says why. */
  data class PageSkipped(
    val pageIndex: Int,
    val reason: NarrationError,
  ) : NarrationNote
}

/** When narration pauses by itself. */
sealed interface SleepTimer {
  /**
   * After the sentence being heard at [deadlineMs] ends. [minutes] is the choice that set it, kept
   * so the timer can be shown as that choice; null when it was set otherwise.
   */
  data class AtTime(
    val deadlineMs: Long,
    val minutes: Int? = null,
  ) : SleepTimer

  /** After the last sentence of the page being read when the timer was set. */
  data object EndOfPage : SleepTimer

  /** After the last sentence that starts on or before [lastPage]. */
  data class EndOfChapter(
    val lastPage: Int,
  ) : SleepTimer
}

/**
 * What narration is doing. [active] is the sentence being heard, derived only from the output's
 * playback head; [activeObservedFrame] is the head frame at the poll that first saw it.
 *
 * [seekTarget] is the sentence narration is preparing after a start, seek or skip; it is null once
 * the head reaches it. While it is set, [active] still names the last sentence heard, so a UI that
 * wants to follow the user's jump at once shows [seekTarget] as being prepared rather than [active].
 *
 * [sleepHeld] is true while [seekTarget] is the sentence a sleep timer held back: narration paused
 * before any of it was heard and resumes there, so a UI keeps showing [active], the last sentence
 * heard. Any move or the head reaching a sentence clears it.
 */
data class NarrationSnapshot(
  val status: NarrationStatus = NarrationStatus.IDLE,
  val active: NarrationItem? = null,
  val activeObservedFrame: Long? = null,
  val seekTarget: NarrationItem? = null,
  val sleepHeld: Boolean = false,
  val skipped: List<SkippedSegment> = emptyList(),
  val notes: List<NarrationNote> = emptyList(),
  val speed: Float = 1f,
  val sleep: SleepTimer? = null,
  val error: NarrationError? = null,
)

/**
 * Timing of [NarrationEngine]: the head is polled every [pollMs] and PCM is written in [sliceMs]
 * slices. Synthesis runs ahead of the writer by at most [maxAheadItems] items and [maxAheadMs] of
 * audio. [prefetchAheadMs] and [prefetchLastItems] decide when the next page is prepared, and
 * [maxConsecutiveFailures] failed sentences in a row stop narration. [maxAheadMs] also bounds the
 * PCM held while the rest of the loaded pages is synthesized before the next page loads: 60 s of
 * 16-bit mono audio is about 2.6 MB at 22.05 kHz.
 */
data class EngineConfig(
  val pollMs: Long = 50,
  val sliceMs: Long = 100,
  val maxAheadItems: Int = 3,
  val maxAheadMs: Long = 60_000,
  val prefetchAheadMs: Long = 30_000,
  val prefetchLastItems: Int = 3,
  val maxConsecutiveFailures: Int = 3,
)
