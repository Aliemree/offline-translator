package dev.davidv.translator.library.scan.lexicon

import dev.davidv.translator.library.data.CorrectionDao

/**
 * Which corrections the user made to which recognized words, and how often. When the recognizer
 * makes the same mistake again, the earlier corrections come back as suggestions. The recognized
 * side is stored by its [TurkishText.fold] key, so a correction made to "annemle" is offered for
 * "ANNEMLE"; the corrected side is kept exactly as written. The data stays on the device.
 */
class CorrectionMemory(
  private val dao: CorrectionDao,
  private val clock: () -> Long,
) {
  /** Records that [recognized] was replaced by [corrected]; a blank or unchanged pair is ignored. */
  suspend fun record(
    recognized: String,
    corrected: String,
  ) {
    val key = TurkishText.fold(recognized)
    val replacement = corrected.trim()
    if (key.isEmpty() || replacement.isEmpty() || replacement == recognized.trim()) return
    dao.bump(key, replacement, clock())
  }

  /** Earlier corrections of [recognized], most frequent first, then most recent. */
  suspend fun suggestions(recognized: String): List<String> {
    val key = TurkishText.fold(recognized)
    if (key.isEmpty()) return emptyList()
    return dao.forRecognized(key).map { it.corrected }
  }

  suspend fun clear() = dao.clear()
}
