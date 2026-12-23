package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.MissingPackKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The pack of catalog language [language] that a download fetches, [sizeBytes] still to download. */
data class PackPart(
  val language: String,
  val sizeBytes: Long,
)

/**
 * The packs the pane can download for [kind] of a book in [sourceLanguage]. [parts] is empty when
 * every pack is installed already. A translation names one part per language of the pair that
 * still lacks its model: the source (its model into English) and Turkish (its model from English).
 */
data class PackOffer(
  val kind: MissingPackKind,
  val sourceLanguage: String,
  val parts: List<PackPart>,
) {
  val sizeBytes: Long get() = parts.sumOf { it.sizeBytes }
}

/** Where a started [PackOffer] stands. */
sealed interface PackProgress {
  /** [fraction] of the offer's bytes is downloaded, from 0 to 1. */
  data class Running(
    val fraction: Float,
  ) : PackProgress

  /** Every pack of the offer is installed. */
  data object Finished : PackProgress

  /** A pack could not be downloaded, for example without a network. */
  data object Failed : PackProgress
}

/** The pane's own pack downloads; nothing is downloaded before [start]. */
interface PanePacks {
  /**
   * The packs [kind] still needs for a book in [sourceLanguage], read from the catalog (blocking),
   * or null when the catalog lists no pack that would serve it.
   */
  fun offer(
    kind: MissingPackKind,
    sourceLanguage: String,
  ): PackOffer?

  fun start(offer: PackOffer)

  fun cancel(offer: PackOffer)

  /** Progress of [offer] once [start] was called; it begins with the current state. */
  fun progress(offer: PackOffer): Flow<PackProgress>

  /** Offers nothing, so every download goes through the language manager. */
  object None : PanePacks {
    override fun offer(
      kind: MissingPackKind,
      sourceLanguage: String,
    ): PackOffer? = null

    override fun start(offer: PackOffer) = Unit

    override fun cancel(offer: PackOffer) = Unit

    override fun progress(offer: PackOffer): Flow<PackProgress> = flowOf(PackProgress.Failed)
  }
}

/**
 * The languages whose packs a [source] → Turkish translation still needs. Every pair pivots
 * through English: the source needs its model into English unless it is English, and Turkish
 * needs its model from English.
 */
internal fun missingTranslationLanguages(
  source: String,
  hasToEnglish: (String) -> Boolean,
  hasFromEnglish: (String) -> Boolean,
): List<String> =
  buildList {
    if (source != ENGLISH_CODE && !hasToEnglish(source)) add(source)
    if (!hasFromEnglish(TARGET_LANGUAGE_CODE)) add(TARGET_LANGUAGE_CODE)
  }

internal const val ENGLISH_CODE = "en"
