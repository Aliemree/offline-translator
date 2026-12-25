package dev.davidv.translator.library.scan.lexicon

import dev.davidv.translator.library.data.UserWordDao
import dev.davidv.translator.library.data.UserWordEntity

/**
 * The words the user taught the handwriting recognizer: names, places and terms added from the
 * review screen or written as corrections. Words are stored by their [TurkishText.fold] key, so
 * "IŞIK", "Işık" and "ışık" are one entry. The words stay in the app's database on the device and
 * are deleted with "Delete handwriting data" in Settings.
 */
class UserLexicon(
  private val dao: UserWordDao,
  private val clock: () -> Long,
) {
  /** Adds [word]; [source] is [SOURCE_ADDED] or [SOURCE_CORRECTED]. A word with no letters or digits is ignored. */
  suspend fun add(
    word: String,
    source: String,
  ) {
    val key = TurkishText.fold(word)
    if (key.isEmpty()) return
    dao.upsert(UserWordEntity(key, source, clock()))
  }

  suspend fun contains(word: String): Boolean {
    val key = TurkishText.fold(word)
    return key.isNotEmpty() && dao.contains(key)
  }

  /** Every stored word (folded), oldest first. */
  suspend fun all(): List<String> = dao.all().map { it.word }

  suspend fun clear() = dao.clear()

  companion object {
    /** Added with "Add to dictionary". */
    const val SOURCE_ADDED = "ADDED"

    /** Written by the user as the correction of a recognized word. */
    const val SOURCE_CORRECTED = "CORRECTED"
  }
}
