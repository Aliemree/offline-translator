package dev.davidv.translator.library.text

/**
 * Values computed from installed files and the catalog, kept while [revision] stays the same.
 * [revision] changes whenever the catalog is published or pack files are installed or removed,
 * so a value is never served for an older install state. A value computed while the revision
 * changes is stored under the revision read before the computation, so it is computed again on
 * the next call.
 */
class RevisionCache<K, V>(
  private val revision: () -> Long,
) {
  private val lock = Any()
  private var storedRevision = Long.MIN_VALUE
  private val values = HashMap<K, V>()

  fun get(
    key: K,
    compute: () -> V,
  ): V {
    val current = revision()
    synchronized(lock) {
      if (storedRevision == current && values.containsKey(key)) {
        @Suppress("UNCHECKED_CAST")
        return values[key] as V
      }
    }
    val value = compute()
    synchronized(lock) {
      if (storedRevision != current) {
        values.clear()
        storedRevision = current
      }
      values[key] = value
    }
    return value
  }
}
