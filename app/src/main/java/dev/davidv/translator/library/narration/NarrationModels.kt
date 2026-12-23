package dev.davidv.translator.library.narration

import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.PageSpan
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE

/** What narration reads for a foreign book; the names are the stored `book_settings.readMode` values. */
enum class ReadMode { TRANSLATION, ORIGINAL }

/**
 * How a book is narrated: its text is read in [bookLanguage], translated into Turkish first when
 * [translate] is true, and spoken with a voice for [voiceLanguage]. [normalize] is true only when
 * the spoken text is Turkish, because the speech normalizer knows Turkish numbers and
 * abbreviations only.
 */
data class NarrationSource(
  val bookLanguage: String,
  val voiceLanguage: String,
  val translate: Boolean,
  val normalize: Boolean,
)

object NarrationSourceResolver {
  /**
   * The narration source of a book in [language] read in [readMode]. A Turkish book is always read
   * as written, whatever [readMode] says. A foreign book is read as a Turkish translation only in
   * [ReadMode.TRANSLATION] and only when the user lets the book be translated
   * ([BookLanguage.translate]); otherwise its original text is read with a voice of its own
   * language, so narration never translates a book the reader shows untranslated.
   *
   * Returns null while the book language is not known (for example a scanned book not detected
   * yet); the caller then asks the user for it.
   */
  fun resolve(
    language: BookLanguage,
    readMode: ReadMode,
  ): NarrationSource? {
    val code = language.code ?: return null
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
 * One sentence as narration speaks it. [segmentId], [pageIndex] and [index] are those of the
 * source [dev.davidv.translator.library.text.Segment], so the pane and the saved reading position
 * name the same sentence. [index] is `Segment.index`, not a position in [PageScript.Items.items];
 * use [segmentId] for identity. [spans] holds highlight boxes only on pages whose geometry is
 * trusted.
 */
data class NarrationItem(
  val segmentId: String,
  val pageIndex: Int,
  val index: Int,
  val spokenText: String,
  val language: String,
  val spans: List<PageSpan>,
)

/** Why a sentence was not spoken. */
enum class SkipReason { SYNTHESIS, TRANSLATION }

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
