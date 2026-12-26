package dev.davidv.translator.library.ottoman

import dev.davidv.translator.library.data.OtaUserLexiconDao
import dev.davidv.translator.library.scan.lexicon.WordDictionary

/**
 * The Ottoman words the user taught on the review screen of an Ottoman scan, kept in the Ottoman
 * user lexicon (`ota_user_lexicon`) beside the readings saved in the reader, never in the Turkish
 * handwriting dictionary. A word is stored under its [OttomanToggles.key], the key under which the
 * reader stores a reading given "everywhere", so a word taught here and read there is one row; it
 * has no reading until the user gives one in the reader; the review's suggestions find it as the user's word, and
 * deleting the Ottoman corrections in Settings > Osmanlıca removes it with the rest of the lexicon.
 */
class OttomanUserWords(
  private val dao: OtaUserLexiconDao,
  private val clock: () -> Long,
) : WordDictionary {
  override suspend fun add(
    word: String,
    source: String,
  ): Boolean {
    val form = OttomanToggles.key(word.trim { !it.isLetterOrDigit() })
    if (form.isEmpty()) return false
    val new = !dao.has(form)
    // A form already stored keeps its readings: put only fills readings that are not null.
    dao.put(form, null, null, clock())
    return new
  }

  override suspend fun contains(word: String): Boolean {
    val form = OttomanToggles.key(word.trim { !it.isLetterOrDigit() })
    return form.isNotEmpty() && dao.has(form)
  }

  /** Removes [word] unless the user gave it a reading in the reader meanwhile. */
  override suspend fun remove(word: String) {
    val form = OttomanToggles.key(word.trim { !it.isLetterOrDigit() })
    if (form.isNotEmpty()) dao.deleteWithoutReading(form)
  }
}
