package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.R

enum class VoiceGender { FEMALE, MALE }

/**
 * What the voice settings show about a speech voice beyond its name, and which voices they offer.
 *
 * A gender is listed only when the voice's published model card states it; a voice without such
 * a statement shows none rather than a guess. The Piper `tr_TR-dfki-medium` card names no speaker
 * gender, so it has no entry. A licence is listed for voices whose licence limits their use.
 */
object VoiceTraits {
  // Keyed by pack id, then voice name.
  private val GENDERS: Map<String, Map<String, VoiceGender>> = emptyMap()

  private val LICENSES: Map<String, Int> =
    mapOf("tts-piper-tr-tr-dfki-medium" to R.string.voice_license_dfki)

  // Voices withdrawn at their contributor's request, or recorded from named voice actors without
  // a documented consent; they are never offered, even when a pack is installed.
  private val WITHHELD = listOf("fahrettin", "fettah", "kikiri")

  fun gender(
    packId: String,
    voiceName: String,
  ): VoiceGender? = GENDERS[packId]?.get(voiceName)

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
