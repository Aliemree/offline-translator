package dev.davidv.translator

import kotlin.math.roundToInt

data class TtsVoiceOption(
  val name: String,
  val speakerId: Int,
  val displayName: String,
)

data class SpeechChunkPlan(
  val content: String,
  val isPhonemes: Boolean,
  val pauseAfterMs: Int?,
)

/**
 * [speed] clamped to the speech speed range 0.5–2.0 and rounded to the nearest tenth, the steps
 * every speech speed control offers.
 */
fun quantizePlaybackSpeed(speed: Float): Float = ((speed.coerceIn(0.5f, 2.0f) * 10.0f).roundToInt() / 10.0f)
