package dev.davidv.translator.library.narration

import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ui.VoiceGender
import dev.davidv.translator.library.ottoman.OttomanLexiconPack
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanReleaseFile
import java.io.File

/**
 * A voice the app runs itself, outside the speech catalog: its pack lives under
 * `filesDir/okumahane/tts/<packId>/` and holds the graphs in [files], a licence and a manifest
 * that lists every file with its size and SHA-256.
 */
data class ExtraVoice(
  val packId: String,
  val voiceName: String,
  val displayName: String,
  val language: String,
  val gender: VoiceGender,
  val licenseRes: Int,
  val zipName: String,
  val sizeBytes: Long,
  val sha256: String,
  val files: List<String>,
) {
  /** The release file of the pack, a zip of its folder. */
  val url: String get() = ExtraVoices.RELEASE_PREFIX + zipName
}

/**
 * The voices offered in addition to the catalog's: Antalia-2 Mini (Apache-2.0, a synthetic male
 * Turkish voice). An installed extra voice is listed next to the catalog voices and is used only
 * when the reader picks it; the language's default voice stays the catalog's. Until a pack is
 * published ([RELEASED_FILES]) no download is offered and only a copy already on the device is
 * used.
 */
object ExtraVoices {
  const val ANTALIA_PACK_ID = "okumahane-tts-antalia-v1"

  /** The release tag the voice packs are published under. */
  const val RELEASE_PREFIX = OttomanPacks.RELEASES + "voices-tr-v1/"

  private const val ROOT = "okumahane/tts"

  val ANTALIA =
    ExtraVoice(
      packId = ANTALIA_PACK_ID,
      voiceName = "antalia",
      displayName = "Antalia",
      language = "tr",
      gender = VoiceGender.MALE,
      licenseRes = R.string.voice_license_antalia,
      zipName = "antalia_tr_v1.zip",
      sizeBytes = 21_706_691L,
      sha256 = "d70f5b6eaec4b5b59cadc3e6334c31db96283e63b9acdaec9861b62cb22b88e0",
      files = listOf("text.mnn", "cond.mnn", "flow.mnn", "vocoder.mnn"),
    )

  val ALL: List<ExtraVoice> = listOf(ANTALIA)

  /**
   * Published voice pack files. Empty: the packs are built and staged but not uploaded, so no
   * download is offered yet.
   */
  val RELEASED_FILES: List<OttomanReleaseFile> = emptyList()

  fun byPack(packId: String?): ExtraVoice? = ALL.firstOrNull { it.packId == packId }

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
