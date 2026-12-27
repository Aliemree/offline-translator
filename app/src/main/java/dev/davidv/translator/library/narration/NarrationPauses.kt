package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import kotlin.math.sqrt

/**
 * The pauses narration speaks with: [CLAUSE_MS] after a comma, semicolon or colon, [SENTENCE_MS]
 * after every narration item (a sentence or a heading) and [PARAGRAPH_MS] after the last sentence
 * of a paragraph. They follow a human narrator of the books' kind (about 120 words a minute,
 * longer pauses after sentences).
 *
 * A voice already ends most phrases with some silence of its own, so a pause is not added on
 * top of it: [topUpMs] adds only what the audio's own trailing silence leaves short of the
 * target. The pauses are part of the item's audio, so the highlight, which follows the played
 * frames, stays on the item until its pause has played.
 *
 * [CLAUSE_MS] is not shorter than the clause silence Piper voices declare in their own config
 * (`phoneme_silence`, 100 ms for `tr_TR-dfki-medium`); splitting at the clause marks as Piper
 * does for those voices is what lets that silence be heard at all.
 */
object NarrationPauses {
  const val CLAUSE_MS = 200
  const val SENTENCE_MS = 500
  const val PARAGRAPH_MS = 800

  /** A 10 ms window whose RMS is below 1 % of full scale counts as silence. */
  private const val QUIET_LEVEL = 328.0
  private const val WINDOW_MS = 10

  private val CLAUSE_MARKS = charArrayOf(',', ';', ':', '،', '؛', '，', '；', '：', '、')

  /**
   * [text] cut after every clause mark that a space follows, each piece trimmed, the mark kept
   * with the piece before it so the voice still hears it. A mark inside a number or a time
   * ("3,5", "15:30") has no space after it and does not cut. A piece without a letter or digit
   * stays with the piece before it, since it would be spoken as nothing.
   */
  fun clauses(text: String): List<String> {
    val out = ArrayList<String>()
    val current = StringBuilder()
    var i = 0
    while (i < text.length) {
      val ch = text[i]
      current.append(ch)
      i++
      if (ch in CLAUSE_MARKS && i < text.length && text[i].isWhitespace()) {
        val rest = text.substring(i)
        if (current.any(Char::isLetterOrDigit) && rest.any(Char::isLetterOrDigit)) {
          out += current.toString().trim()
          current.clear()
        }
      }
    }
    val tail = current.toString().trim()
    if (tail.isNotEmpty()) out += tail
    return out
  }

  /**
   * Milliseconds of silence at the end of [audio], in whole [WINDOW_MS] windows whose RMS is below
   * [QUIET_LEVEL]. RMS rather than peaks, since a voice's trailing breath noise has single samples
   * above the level while it is heard as silence.
   */
  fun trailingSilenceMs(audio: PcmAudio): Int {
    val samples = audio.pcmSamples
    val window = (audio.sampleRate / (1000 / WINDOW_MS)).coerceAtLeast(1)
    var end = samples.size
    var quietWindows = 0
    while (end >= window) {
      var sum = 0.0
      for (i in end - window until end) sum += samples[i].toDouble() * samples[i]
      if (sqrt(sum / window) >= QUIET_LEVEL) break
      quietWindows++
      end -= window
    }
    return quietWindows * WINDOW_MS
  }

  /** Silence to add after [audio] so the pause it ends with lasts [targetMs]. */
  fun topUpMs(
    targetMs: Int,
    audio: PcmAudio,
  ): Int = (targetMs - trailingSilenceMs(audio)).coerceAtLeast(0)
}
