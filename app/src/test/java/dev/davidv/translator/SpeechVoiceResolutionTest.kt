package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechVoiceResolutionTest {
  private fun resolve(
    voiceOverrides: Map<String, String> = emptyMap(),
    speedOverrides: Map<String, Float> = emptyMap(),
    defaultSpeed: Float = 1.1f,
    firstAvailableVoice: () -> String? = { "first" },
    override: VoiceOverride? = null,
    speedOverride: Float? = null,
  ) = resolveSpeechVoice(voiceOverrides, speedOverrides, defaultSpeed, "tr", firstAvailableVoice, override, speedOverride)

  @Test
  fun defaultsMatchExistingBehaviour() {
    assertEquals(
      ResolvedVoice(language = "tr", packId = "pk", voiceName = "dfki", speed = 1.1f),
      resolve(voiceOverrides = mapOf("tr" to "pk|dfki", "en" to "other|amy")),
    )
    assertEquals(ResolvedVoice("tr", packId = null, voiceName = "dfki", speed = 1.1f), resolve(voiceOverrides = mapOf("tr" to "dfki")))
    assertEquals(ResolvedVoice("tr", packId = null, voiceName = null, speed = 1.1f), resolve())
  }

  @Test
  fun perVoiceSpeedOverrideUsed() {
    assertEquals(
      1.4f,
      resolve(voiceOverrides = mapOf("tr" to "pk|dfki"), speedOverrides = mapOf("tr:dfki" to 1.4f, "tr:first" to 0.7f)).speed,
    )
    // Without a selected voice the speed key names the first available voice, as the speech button does.
    assertEquals(0.7f, resolve(speedOverrides = mapOf("tr:first" to 0.7f)).speed)
  }

  @Test
  fun explicitOverrideWins() {
    val resolved =
      resolve(
        voiceOverrides = mapOf("tr" to "pk|dfki"),
        speedOverrides = mapOf("tr:dfki" to 1.4f, "tr:v" to 1.6f),
        override = VoiceOverride("p", "v"),
        speedOverride = 0.8f,
      )
    assertEquals(ResolvedVoice("tr", packId = "p", voiceName = "v", speed = 0.8f), resolved)
    // The book's voice picks its own per-voice speed when the book sets no speed.
    assertEquals(1.6f, resolve(speedOverrides = mapOf("tr:v" to 1.6f), override = VoiceOverride("p", "v")).speed)
  }

  @Test
  fun speedClamped() {
    assertEquals(2f, resolve(speedOverride = 3f).speed)
    assertEquals(0.5f, resolve(speedOverride = 0.1f).speed)
    assertEquals(2f, resolve(defaultSpeed = 3f).speed)
    assertEquals(0.5f, resolve(speedOverrides = mapOf("tr:first" to 0.1f)).speed)
  }

  @Test
  fun firstAvailableVoiceReadOnlyWithoutSelectedVoice() {
    var reads = 0
    val counting = {
      reads++
      "first"
    }
    resolve(voiceOverrides = mapOf("tr" to "pk|dfki"), firstAvailableVoice = counting)
    resolve(override = VoiceOverride(null, "v"), firstAvailableVoice = counting)
    resolve(speedOverride = 1.2f, firstAvailableVoice = counting)
    assertEquals(0, reads)
    resolve(firstAvailableVoice = counting)
    assertEquals(1, reads)
  }
}
