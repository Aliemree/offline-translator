/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

enum class SupportKind(
  val wire: String,
) {
  ADBLOCK("adblock"),
}

sealed interface DownloadId {
  data class Core(
    val language: Language,
  ) : DownloadId

  data class Dictionary(
    val language: Language,
  ) : DownloadId

  data class Tts(
    val language: Language,
    val packId: String,
  ) : DownloadId

  data class OcrUpgrade(
    val engine: String,
  ) : DownloadId

  /** The OCR pack of [language] for [engine], with the packs it depends on. */
  data class Ocr(
    val language: Language,
    val engine: String,
  ) : DownloadId

  data object TranslationUpgrade : DownloadId

  data object TtsUpgrade : DownloadId

  /** The Latin v5 OCR recognizer and keys fetched outside the catalog's install plan. */
  data object OcrQuality : DownloadId

  /** The installed OCR files and the quality pack, fetched again over damaged copies. */
  data object OcrRepair : DownloadId

  /** The Turkish handwriting word list, fetched from the project's release outside the catalog. */
  data object WordList : DownloadId

  /** The catalog's Arabic v5 recognizer files that read printed Ottoman, fetched outside its install plan. */
  data object OttomanOcr : DownloadId

  /** The Kraken printed-Ottoman recognizer pack, fetched from the project's release outside the catalog. */
  data object OttomanRecognizer : DownloadId

  /** An extra narration voice pack ([dev.davidv.translator.library.narration.ExtraVoices]), fetched from the project's release. */
  data class ExtraVoice(
    val packId: String,
  ) : DownloadId

  data class Support(
    val kind: SupportKind,
  ) : DownloadId

  data object Repair : DownloadId

  data object Catalog : DownloadId
}

sealed interface DownloadRequest {
  val id: DownloadId

  data class Core(
    val language: Language,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Core(language)
  }

  data class Dictionary(
    val language: Language,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Dictionary(language)
  }

  data class Tts(
    val language: Language,
    val packId: String,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Tts(language, packId)
  }

  data class OcrUpgrade(
    val languages: List<Language>,
    val engine: String,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.OcrUpgrade(engine)
  }

  data class Ocr(
    val language: Language,
    val engine: String,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Ocr(language, engine)
  }

  data class TranslationUpgrade(
    val languages: List<Language>,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.TranslationUpgrade
  }

  data class TtsUpgrade(
    val languages: List<Language>,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.TtsUpgrade
  }

  data object OcrQuality : DownloadRequest {
    override val id: DownloadId get() = DownloadId.OcrQuality
  }

  /**
   * Fetches every OCR file on disk and the quality pack again, whether complete or not
   * ([dev.davidv.translator.library.text.OcrQualityPack.repairFiles]): an install plan lists only
   * missing files, so it cannot replace a damaged model.
   */
  data object OcrRepair : DownloadRequest {
    override val id: DownloadId get() = DownloadId.OcrRepair
  }

  data object WordList : DownloadRequest {
    override val id: DownloadId get() = DownloadId.WordList
  }

  data object OttomanOcr : DownloadRequest {
    override val id: DownloadId get() = DownloadId.OttomanOcr
  }

  data object OttomanRecognizer : DownloadRequest {
    override val id: DownloadId get() = DownloadId.OttomanRecognizer
  }

  data class ExtraVoice(
    val packId: String,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.ExtraVoice(packId)
  }

  data class Support(
    val kind: SupportKind,
  ) : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Support(kind)
  }

  data object Repair : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Repair
  }

  data object Catalog : DownloadRequest {
    override val id: DownloadId get() = DownloadId.Catalog
  }
}

// A finished download has no status: the catalog is what says it is installed.
sealed interface DownloadStatus {
  data object Queued : DownloadStatus

  data class Running(
    val done: Long,
    val total: Long,
  ) : DownloadStatus {
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
  }

  /**
   * A download that ended with an error; [reason] is shown to the user. [secureConnection] is
   * true when the secure connection could not be set up (TLS handshake or server certificate),
   * which a wrong device date or time often causes, so retrying on the same network does not help.
   */
  data class Failed(
    val reason: String,
    val secureConnection: Boolean = false,
  ) : DownloadStatus
}

val DownloadStatus?.inFlightProgress: Float?
  get() =
    when (this) {
      DownloadStatus.Queued -> 0f
      is DownloadStatus.Running -> fraction
      is DownloadStatus.Failed, null -> null
    }
