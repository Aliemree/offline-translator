package dev.davidv.translator.library.translate

import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.Feature
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.text.MissingPackKind
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The pane's pack downloads through the [downloads] manager, planned from the [catalog] published
 * at call time. A translation part is the language pack the language manager installs for that
 * language (its models to and from English and its OCR); an OCR part is the catalog's OCR pack of
 * the book's language for [OCR_ENGINE].
 */
class CatalogPanePacks(
  private val catalog: () -> LanguageCatalog,
  private val downloads: DownloadManager,
) : PanePacks {
  override fun offer(
    kind: MissingPackKind,
    sourceLanguage: String,
  ): PackOffer? {
    val current = catalog()
    val parts =
      when (kind) {
        MissingPackKind.TRANSLATION -> translationParts(current, sourceLanguage)
        // Ottoman Turkish is read by the Ottoman recognizer; the catalog's OCR packs do not install it.
        MissingPackKind.OCR -> if (AppLanguages.isOttoman(sourceLanguage)) null else ocrParts(current, sourceLanguage)
      } ?: return null
    return PackOffer(kind, sourceLanguage, parts)
  }

  override fun start(offer: PackOffer) {
    requests(offer).forEach { (_, request) -> downloads.enqueue(request) }
  }

  override fun cancel(offer: PackOffer) {
    requests(offer).forEach { (_, request) -> downloads.cancel(request.id) }
  }

  /** A part that left the manager's state is installed; with no request at all the offer fails. */
  override fun progress(offer: PackOffer): Flow<PackProgress> {
    val parts = requests(offer).map { (part, request) -> part to request.id }
    return downloads.state
      .map { state -> aggregateProgress(parts.map { (part, id) -> part to partState(state[id]) }) }
      .distinctUntilChanged()
  }

  private fun partState(status: DownloadStatus?): PartState =
    when (status) {
      null -> PartState.Done
      DownloadStatus.Queued -> PartState.Waiting
      is DownloadStatus.Running -> PartState.Running(status.done, status.total)
      is DownloadStatus.Failed -> PartState.Failed
    }

  /**
   * One language pack per language the pair lacks; null when the catalog cannot supply one. A file
   * both packs list is counted only in the first, which downloads it.
   */
  private fun translationParts(
    catalog: LanguageCatalog,
    source: String,
  ): List<PackPart>? {
    val availability = { code: String -> catalog.languageByCode(code)?.let(catalog::availabilityFor) }
    val missing =
      missingTranslationLanguages(
        source,
        hasToEnglish = { availability(it)?.hasToEnglish == true },
        hasFromEnglish = { availability(it)?.hasFromEnglish == true },
      )
    val plans =
      missing.map { code ->
        val plan = catalog.planDownload(code, Feature.CORE)
        if (plan == null || plan.tasks.isEmpty()) return null
        plan.tasks.map { it.installPath to it.sizeBytes.toLong() }
      }
    return missing.zip(distinctPartSizes(plans)) { code, size -> PackPart(code, size) }
  }

  /** The OCR pack of [code], or no part when it is installed; null when the catalog has none. */
  private fun ocrParts(
    catalog: LanguageCatalog,
    code: String,
  ): List<PackPart>? {
    val plan = catalog.planOcrEngineDownload(code, OCR_ENGINE) ?: return null
    return if (plan.tasks.isEmpty()) emptyList() else listOf(PackPart(code, plan.totalSize.toLong()))
  }

  /** Each part of [offer] with the request that downloads it; a language the catalog dropped is skipped. */
  private fun requests(offer: PackOffer): List<Pair<PackPart, DownloadRequest>> {
    val current = catalog()
    return offer.parts.mapNotNull { part ->
      val language = current.languageByCode(part.language) ?: return@mapNotNull null
      val request =
        when (offer.kind) {
          MissingPackKind.TRANSLATION -> DownloadRequest.Core(language)
          MissingPackKind.OCR -> DownloadRequest.Ocr(language, OCR_ENGINE)
        }
      part to request
    }
  }

  private companion object {
    /** The OCR engine the book reader runs. */
    const val OCR_ENGINE = "ppocr"
  }
}
