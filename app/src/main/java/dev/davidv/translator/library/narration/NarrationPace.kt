package dev.davidv.translator.library.narration

/**
 * The reading pace of each Turkish voice at the speed setting 1.0: a factor on the speed the
 * engine is given, so every voice reads about [TARGET_WPM] words a minute with narration's pauses
 * ([NarrationPauses]), the pace of a human narrator of the books' kind. The engines apply it to
 * their durations (Piper's length scale, the extra voices' frame counts); the audio is not
 * stretched. The speed setting multiplies it, so 1.0 means this pace for every voice.
 *
 * Factors measured on ten sentences (six test sentences and four of Aşk-ı Memnu) at speeds 1.0,
 * 0.9 and 0.8 and interpolated: dfki 125, 119 and 109 words a minute, Antalia 133, 120 and 108,
 * EMA Lightning 146, 133 and 119. Supertonic (both voices) reads the same ten sentences at about
 * 114 words a minute at 1.0, its own trailing silence of about 0.7 s counted as the sentence
 * pause; its factor shortens the predicted utterance length only, so its intonation is kept, and a
 * passage of Aşk-ı Memnu read on the device at 1.07 came to 121 words a minute.
 */
object NarrationPace {
  const val TARGET_WPM = 122

  private val FACTORS: Map<String, Float> =
    mapOf(
      "tts-piper-tr-tr-dfki-medium" to 0.95f,
      ExtraVoices.ANTALIA_PACK_ID to 0.92f,
      ExtraVoices.EMA_PACK_ID to 0.82f,
      ExtraVoices.SUPERTONIC_PACK_ID to SUPERTONIC_FACTOR,
    )

  /** The factor of voice pack [packId]; 1 for a voice that was not measured. */
  fun factor(packId: String?): Float = FACTORS[packId] ?: 1f

  /** [speed] as the engine of [packId] is given it, within the engines' range 0.5–2.0. */
  fun engineSpeed(
    packId: String?,
    speed: Float,
  ): Float = (speed * factor(packId)).coerceIn(MIN_SPEED, MAX_SPEED)

  private const val SUPERTONIC_FACTOR = 1.07f
  private const val MIN_SPEED = 0.5f
  private const val MAX_SPEED = 2.0f
}
