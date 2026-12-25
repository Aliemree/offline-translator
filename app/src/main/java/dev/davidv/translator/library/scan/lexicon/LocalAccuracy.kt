package dev.davidv.translator.library.scan.lexicon

/** Character and word error rates of a recognized text against its correction (0 = no errors). */
data class CerWer(
  val cer: Double,
  val wer: Double,
)

/**
 * How far the recognizer's text was from what the user corrected it to, measured on the device for
 * the user only; nothing is sent anywhere.
 *
 * Both texts are compared with runs of whitespace (spaces, tabs, line breaks) read as one space.
 * CER is the letter edit distance divided by the corrected text's length, WER the word edit
 * distance divided by its word count; extra recognized text can take either above 1. Letters are
 * compared exactly, so ı and i, or s and ş, are different letters.
 */
object LocalAccuracy {
  fun compute(
    recognized: String,
    corrected: String,
  ): CerWer {
    val recognizedWords = words(recognized)
    val correctedWords = words(corrected)
    val recognizedText = recognizedWords.joinToString(" ")
    val correctedText = correctedWords.joinToString(" ")
    val cer = rate(distance(recognizedText, correctedText), correctedText.length, recognizedText.isEmpty())
    val wer = rate(editDistance(recognizedWords, correctedWords), correctedWords.size, recognizedWords.isEmpty())
    return CerWer(cer, wer)
  }

  private fun words(text: String): List<String> = text.split(WHITESPACE).filter { it.isNotEmpty() }

  /** [distance] over [length]; an empty reference scores 0 when the other side is empty too, else 1. */
  private fun rate(
    distance: Int,
    length: Int,
    otherEmpty: Boolean,
  ): Double =
    when {
      length > 0 -> distance.toDouble() / length
      otherEmpty -> 0.0
      else -> 1.0
    }

  /** Letter edit distance (Levenshtein) between [a] and [b], on the characters without boxing them. */
  fun distance(
    a: String,
    b: String,
  ): Int {
    if (a.length < b.length) return distance(b, a)
    var previous = IntArray(b.length + 1) { it }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
      current[0] = i
      val c = a[i - 1]
      for (j in 1..b.length) {
        val substitution = previous[j - 1] + if (c == b[j - 1]) 0 else 1
        current[j] = minOf(substitution, previous[j] + 1, current[j - 1] + 1)
      }
      val swap = previous
      previous = current
      current = swap
    }
    return previous[b.length]
  }

  /** Levenshtein distance with two rows, so memory grows with the shorter side only. */
  private fun <T> editDistance(
    a: List<T>,
    b: List<T>,
  ): Int {
    if (a.size < b.size) return editDistance(b, a)
    var previous = IntArray(b.size + 1) { it }
    var current = IntArray(b.size + 1)
    for (i in 1..a.size) {
      current[0] = i
      for (j in 1..b.size) {
        val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
        current[j] = minOf(substitution, previous[j] + 1, current[j - 1] + 1)
      }
      val swap = previous
      previous = current
      current = swap
    }
    return previous[b.size]
  }

  private val WHITESPACE = Regex("\\s+")
}
