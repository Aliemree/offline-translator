package dev.davidv.translator.library.narration

import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ui.VoiceGender
import dev.davidv.translator.library.ottoman.OttomanLexiconPack
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanReleaseFile
import java.io.File

/** The native engine that runs an [ExtraVoice]'s graphs. */
enum class ExtraVoiceEngine { ANTALIA, EMA, SUPERTONIC }

/**
 * A voice the app runs itself, outside the speech catalog: its pack lives under
 * `filesDir/okumahane/tts/<packId>/` and holds the graphs in [files], a licence and a manifest
 * that lists every file with its size and SHA-256. [gender] is set only when the model card states
 * it. Voices that share a pack share its [packId], [packName], [releaseTag], [zipName],
 * [sizeBytes], [sha256] and [files], and differ in [voiceName], the name the engine reads them by.
 */
data class ExtraVoice(
  val packId: String,
  val voiceName: String,
  val displayName: String,
  val language: String,
  val engine: ExtraVoiceEngine,
  val gender: VoiceGender?,
  val licenseRes: Int,
  val zipName: String,
  val sizeBytes: Long,
  val sha256: String,
  val files: List<String>,
  val packName: String = displayName,
  val releaseTag: String = ExtraVoices.FIRST_RELEASE,
) {
  /** The release file of the pack, a zip of its folder. */
  val url: String get() = OttomanPacks.RELEASES + releaseTag + "/" + zipName
}

/**
 * The voices offered in addition to the catalog's: Antalia-2 Mini (Apache-2.0, a synthetic male
 * Turkish voice), EMA Lightning (Apache-2.0, a synthetic Turkish voice whose card states no
 * gender) and the male (M1) and female (F1) presets of Supertonic 3 (BigScience OpenRAIL-M, one
 * pack for both). An installed extra voice is listed next to the catalog voices and is used only
 * when the reader picks it; the language's default voice stays the catalog's. A pack is
 * offered for download only when it is listed in [RELEASED_FILES].
 */
object ExtraVoices {
  const val ANTALIA_PACK_ID = "okumahane-tts-antalia-v1"
  const val EMA_PACK_ID = "okumahane-tts-ema-v1"
  const val SUPERTONIC_PACK_ID = "okumahane-tts-supertonic-v1"

  /** The release tag of the first voice packs (Antalia, EMA). */
  const val FIRST_RELEASE = "voices-tr-v1"

  /** The release tag of the Supertonic pack. */
  const val SECOND_RELEASE = "voices-tr-v2"

  private const val ROOT = "okumahane/tts"

  val ANTALIA =
    ExtraVoice(
      packId = ANTALIA_PACK_ID,
      voiceName = "antalia",
      displayName = "Antalia",
      language = "tr",
      engine = ExtraVoiceEngine.ANTALIA,
      gender = VoiceGender.MALE,
      licenseRes = R.string.voice_license_antalia,
      zipName = "antalia_tr_v1.zip",
      sizeBytes = 21_706_691L,
      sha256 = "d70f5b6eaec4b5b59cadc3e6334c31db96283e63b9acdaec9861b62cb22b88e0",
      files = listOf("text.mnn", "cond.mnn", "flow.mnn", "vocoder.mnn"),
    )

  val EMA =
    ExtraVoice(
      packId = EMA_PACK_ID,
      voiceName = "ema",
      displayName = "EMA",
      language = "tr",
      engine = ExtraVoiceEngine.EMA,
      gender = null,
      licenseRes = R.string.voice_license_ema,
      zipName = "ema_tr_v1.zip",
      sizeBytes = 31_908_405L,
      sha256 = "72bab1e28668ffdf6c0e4ce07c46db0cc51afa1a2449b00a295295c12970ae90",
      files = listOf("text.mnn", "align.mnn", "step.mnn", "decoder.mnn"),
    )

  private const val SUPERTONIC_ZIP = "supertonic_tr_v1.zip"
  private const val SUPERTONIC_SIZE = 136_991_133L
  private const val SUPERTONIC_SHA256 = "85f58b542dfaad494758a441045638908e9056a441bfc7d261fda703f26a6298"
  private const val SUPERTONIC_PACK_NAME = "Supertonic (erkek ve kadın)"
  private val SUPERTONIC_FILES =
    listOf(
      "duration_predictor.mnn",
      "text_encoder.mnn",
      "vector_estimator.mnn",
      "vocoder.mnn",
      "tts.json",
      "unicode_indexer.json",
      "M1.json",
      "F1.json",
    )

  val SUPERTONIC_MALE =
    ExtraVoice(
      packId = SUPERTONIC_PACK_ID,
      voiceName = "M1",
      displayName = "Supertonic erkek",
      language = "tr",
      engine = ExtraVoiceEngine.SUPERTONIC,
      gender = VoiceGender.MALE,
      licenseRes = R.string.voice_license_supertonic,
      zipName = SUPERTONIC_ZIP,
      sizeBytes = SUPERTONIC_SIZE,
      sha256 = SUPERTONIC_SHA256,
      files = SUPERTONIC_FILES,
      packName = SUPERTONIC_PACK_NAME,
      releaseTag = SECOND_RELEASE,
    )

  val SUPERTONIC_FEMALE =
    SUPERTONIC_MALE.copy(voiceName = "F1", displayName = "Supertonic kadın", gender = VoiceGender.FEMALE)

  val ALL: List<ExtraVoice> = listOf(ANTALIA, EMA, SUPERTONIC_MALE, SUPERTONIC_FEMALE)

  /** One voice of every pack, in [ALL]'s order: what is downloaded, installed and removed. */
  val PACKS: List<ExtraVoice> = ALL.distinctBy { it.packId }

  /**
   * Published voice pack files: Antalia and EMA are on the `voices-tr-v1` release at their digest
   * sizes. The Supertonic pack is staged for `voices-tr-v2` and not published yet.
   */
  val RELEASED_FILES: List<OttomanReleaseFile> = listOf(ANTALIA, EMA).map { OttomanReleaseFile(it.url, it.sizeBytes) }

  /** The first voice of pack [packId]; for what concerns the pack as a whole. */
  fun byPack(packId: String?): ExtraVoice? = ALL.firstOrNull { it.packId == packId }

  /** The voice [voiceName] of pack [packId]; with no [voiceName], the pack's first voice. */
  fun byVoice(
    packId: String?,
    voiceName: String?,
  ): ExtraVoice? = if (voiceName == null) byPack(packId) else ALL.firstOrNull { it.packId == packId && it.voiceName == voiceName }

  /** The folder of [voice]'s pack under [baseDir] (the app's files folder). */
  fun packDir(
    baseDir: File,
    voice: ExtraVoice,
  ): File = File(baseDir, "$ROOT/${voice.packId}")

  /**
   * Whether [voice] is installed under [baseDir]: its manifest and graphs are on disk. The files
   * are checked against the manifest when the pack is installed ([install]), not on every call.
   */
  fun installed(
    baseDir: File,
    voice: ExtraVoice,
  ): Boolean {
    val dir = packDir(baseDir, voice)
    return File(dir, OttomanLexiconPack.MANIFEST).hasContent() && voice.files.all { File(dir, it).hasContent() }
  }

  /** The extra voices of [language] installed under [baseDir]. */
  fun installedFor(
    baseDir: File,
    language: String,
  ): List<ExtraVoice> = ALL.filter { it.language == language && installed(baseDir, it) }

  /** Whether [voice]'s pack is published: listed in [releasedFiles] at its URL and size. */
  fun released(
    voice: ExtraVoice,
    releasedFiles: List<OttomanReleaseFile> = RELEASED_FILES,
  ): Boolean = releasedFiles.any { it.url == voice.url && it.sizeBytes == voice.sizeBytes }

  /**
   * Installs the pack [zip] of [voice] under [baseDir] once every file matches the manifest's size
   * and SHA-256; a pack that does not leaves the installed one as it was. Used for a downloaded zip
   * and for a sideloaded one.
   *
   * @throws dev.davidv.translator.library.ottoman.LexiconPackException when the manifest does not
   *   match its files.
   */
  suspend fun install(
    zip: File,
    baseDir: File,
    voice: ExtraVoice,
  ) = OttomanLexiconPack.install(zip, packDir(baseDir, voice))

  /**
   * Downloads [voice]'s pack with [download], which checks the zip against the digest table, and
   * installs it under [baseDir]. The zip is removed afterwards, also on failure.
   *
   * @throws IllegalStateException when the pack is not published ([released] is false); nothing is
   *   downloaded then.
   */
  suspend fun download(
    voice: ExtraVoice,
    download: suspend (url: String, target: File, expectedBytes: Long, onProgress: (Long) -> Unit) -> Unit,
    baseDir: File,
    onProgress: (Long) -> Unit,
    released: Boolean = released(voice),
  ) {
    check(released) { "the ${voice.displayName} voice pack is not published" }
    val target = packDir(baseDir, voice)
    target.parentFile?.mkdirs()
    val zip = File(target.parentFile, "${voice.packId}.zip")
    try {
      download(voice.url, zip, voice.sizeBytes, onProgress)
      install(zip, baseDir, voice)
    } finally {
      zip.delete()
    }
  }

  /** Removes [voice]'s pack under [baseDir]; true when nothing of it is left. */
  fun delete(
    baseDir: File,
    voice: ExtraVoice,
  ): Boolean {
    val dir = packDir(baseDir, voice)
    return dir.deleteRecursively() || !dir.exists()
  }

  private fun File.hasContent(): Boolean = isFile && length() > 0
}
