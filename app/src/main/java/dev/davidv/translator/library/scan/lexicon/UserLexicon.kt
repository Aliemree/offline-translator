package dev.davidv.translator.library.scan.lexicon

import dev.davidv.translator.library.data.UserWordDao
import dev.davidv.translator.library.data.UserWordEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The words the user taught the handwriting recognizer: names, places and terms added from the
 * review screen or written as corrections. Words are stored by their [TurkishText.fold] key, so
 * "IŞIK", "Işık" and "ışık" are one entry; lists show the form the user last wrote. The words stay in the app's database on the device; one
 * is removed from Settings, all with "Delete handwriting data".
 *
 * [contains] answers from a copy of the keys held in memory, loaded on first use and kept in step
 * with every change made here, so a suggestion lookup of many letter variants costs no database
 * queries. All changes to the table go through this class.
 */
class UserLexicon(
  private val dao: UserWordDao,
  private val clock: () -> Long,
) : WordDictionary {
  private val lock = Mutex()
  private var keys: HashSet<String>? = null

  /**
   * Adds [word]; [source] is [SOURCE_ADDED] or [SOURCE_CORRECTED]. A word with no letters or digits
   * is ignored. Returns true when the word was not in the dictionary before.
   */
  override suspend fun add(
    word: String,
    source: String,
  ): Boolean {
    val key = TurkishText.fold(word)
    if (key.isEmpty()) return false
    val written = word.trim { !it.isLetterOrDigit() }
    return lock.withLock {
      val new = key !in loaded()
      dao.upsert(UserWordEntity(key, source, clock(), written))
      keys?.add(key)
      new
    }
  }

  override suspend fun contains(word: String): Boolean {
    val key = TurkishText.fold(word)
    if (key.isEmpty()) return false
    return lock.withLock { key in loaded() }
  }

  /** Every stored word (folded), oldest first. */
  suspend fun all(): List<String> = dao.all().map { it.word }

  /** Every stored word as the user last wrote it, oldest first. */
  suspend fun written(): List<String> = dao.all().map { it.display ?: it.word }

  /** Removes [word] (in any case or spelling that folds to the same key). */
  override suspend fun remove(word: String) {
    val key = TurkishText.fold(word)
    if (key.isEmpty()) return
    lock.withLock {
      dao.delete(key)
      keys?.remove(key)
    }
  }

  suspend fun clear() =
    lock.withLock {
      dao.clear()
      keys?.clear()
    }

  /** The keys in memory, read from the database the first time; call with [lock] held. */
  private suspend fun loaded(): Set<String> = keys ?: dao.all().mapTo(HashSet()) { it.word }.also { keys = it }

  companion object {
    /** Added with "Add to dictionary". */
    const val SOURCE_ADDED = "ADDED"

    /** Written by the user as the correction of a recognized word. */
    const val SOURCE_CORRECTED = "CORRECTED"
  }
}
