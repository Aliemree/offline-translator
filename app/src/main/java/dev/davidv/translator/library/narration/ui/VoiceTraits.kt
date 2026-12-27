package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.R
import dev.davidv.translator.library.narration.ExtraVoices
import java.util.Locale

enum class VoiceGender { FEMALE, MALE }

/** Piper model quality, read from the last part of a pack id such as `...-dfki-medium`. */
enum class VoiceQuality { LOW, MEDIUM, HIGH }

/**
 * What the voice settings show about a speech voice beyond its name, and which voices they offer.
 *
 * A gender is listed only when the voice's published model card states it; a voice without such
 * a statement shows none rather than a guess. The Piper `tr_TR-dfki-medium` card names no speaker
 * gender, so it has no entry. A licence is listed for voices whose licence limits their use and for
 * the extra voices, whose notice names the voice as synthetic.
 */
object VoiceTraits {
  // Keyed by pack id, then voice name. The extra voices' model cards state theirs.
  private val GENDERS: Map<String, Map<String, VoiceGender>> =
    ExtraVoices.ALL
      .groupBy { it.packId }
      .mapValues { (_, voices) -> voices.mapNotNull { voice -> voice.gender?.let { voice.voiceName to it } }.toMap() }
      .filterValues { it.isNotEmpty() }

  private val LICENSES: Map<String, Int> =
    mapOf("tts-piper-tr-tr-dfki-medium" to R.string.voice_license_dfki) + ExtraVoices.PACKS.associate { it.packId to it.licenseRes }

  // Voices withdrawn at their contributor's request, or recorded from named voice actors without
  // a documented consent; they are never offered, even when a pack is installed.
  private val WITHHELD = listOf("fahrettin", "fettah", "kikiri")

  private const val MAX_ACRONYM_LETTERS = 4

  fun gender(
    packId: String,
    voiceName: String,
  ): VoiceGender? = GENDERS[packId]?.get(voiceName)

  /** Quality of [packId] from its id suffix, or null when the id names none. */
  fun quality(packId: String): VoiceQuality? {
    val id = packId.lowercase(Locale.ROOT)
    return when {
      id.endsWith("-x_low") || id.endsWith("-low") -> VoiceQuality.LOW
      id.endsWith("-medium") -> VoiceQuality.MEDIUM
      id.endsWith("-high") -> VoiceQuality.HIGH
      else -> null
    }
  }

  /**
   * Speaker name as shown in brackets after the language: a short catalog name such as "Dfki"
   * is an acronym of the recording institute and is shown in capitals ("DFKI").
   */
  fun speakerName(displayName: String): String {
    val name = displayName.trim()
    return if (name.length in 2..MAX_ACRONYM_LETTERS && name.all(Char::isLetter)) name.uppercase(Locale.ROOT) else name
  }

  /** Language of a voice as a capitalized name in [uiLocale], such as "Türkçe" for "tr". */
  fun languageName(
    languageCode: String,
    uiLocale: Locale = Locale.getDefault(),
  ): String {
    val language = Locale.forLanguageTag(languageCode)
    val name = language.getDisplayLanguage(uiLocale).ifBlank { languageCode }
    return name.replaceFirstChar { it.titlecase(uiLocale) }
  }

  /** The string resource of the licence note of [packId], or null when its licence needs none. */
  fun licenseRes(packId: String): Int? = LICENSES[packId]

  /** False for voices that must never be offered for narration. */
  fun offered(
    packId: String,
    voiceName: String,
  ): Boolean {
    val pack = packId.lowercase()
    val voice = voiceName.lowercase()
    return WITHHELD.none { it in pack || it in voice }
  }
}
