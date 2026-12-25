package dev.davidv.translator.library.scan.lexicon

import dev.davidv.translator.library.data.CorrectionDao
import dev.davidv.translator.library.data.CorrectionEntity
import dev.davidv.translator.library.data.UserWordDao
import dev.davidv.translator.library.data.UserWordEntity

/** [UserWordDao] over a map, with the Room query's order (creation time, then word). */
internal class InMemoryUserWords : UserWordDao() {
  private val rows = LinkedHashMap<String, UserWordEntity>()

  override suspend fun insertIfAbsent(word: UserWordEntity): Long {
    if (word.word in rows) return -1L
    rows[word.word] = word
    return rows.size.toLong()
  }

  override suspend fun setSource(
    word: String,
    source: String,
    display: String?,
  ) {
    rows[word]?.let { rows[word] = it.copy(source = source, display = display ?: it.display) }
  }

  override suspend fun all(): List<UserWordEntity> = rows.values.sortedWith(compareBy({ it.createdAt }, { it.word }))

  override suspend fun contains(word: String): Boolean = word in rows

  override suspend fun delete(word: String) {
    rows.remove(word)
  }

  override suspend fun clear() = rows.clear()
}

/** [CorrectionDao] over a map, with the Room query's order (count, then last use, both descending). */
internal class InMemoryCorrections : CorrectionDao() {
  private val rows = LinkedHashMap<Pair<String, String>, CorrectionEntity>()

  override suspend fun insertIfAbsent(correction: CorrectionEntity): Long {
    val key = correction.recognized to correction.corrected
    if (key in rows) return -1L
    rows[key] = correction
    return rows.size.toLong()
  }

  override suspend fun increment(
    recognized: String,
    corrected: String,
    now: Long,
  ) {
    val key = recognized to corrected
    rows[key]?.let { rows[key] = it.copy(count = it.count + 1, lastUsedAt = now) }
  }

  override suspend fun decrement(
    recognized: String,
    corrected: String,
  ) {
    val key = recognized to corrected
    rows[key]?.let { rows[key] = it.copy(count = it.count - 1) }
  }

  override suspend fun deleteUnused(
    recognized: String,
    corrected: String,
  ) {
    val key = recognized to corrected
    if ((rows[key]?.count ?: 1) <= 0) rows.remove(key)
  }

  override suspend fun forRecognized(recognized: String): List<CorrectionEntity> =
    rows.values.filter {
      it.recognized == recognized
    }.sortedWith(compareByDescending<CorrectionEntity> { it.count }.thenByDescending { it.lastUsedAt })

  override suspend fun clear() = rows.clear()
}
