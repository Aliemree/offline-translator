package dev.davidv.translator.storage

import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import dev.davidv.translator.library.data.OkumaHaneDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Soft limit of the OkumaHane database; above it [CacheQuota.enforce] deletes rebuildable caches. */
const val DB_SOFT_QUOTA_BYTES = 300L * 1024 * 1024

/** A cleanup that frees less than this does not rewrite the database file with `VACUUM`. */
const val VACUUM_MIN_FREED_BYTES = 50L * 1024 * 1024

/** A book opened within this many days keeps its caches. */
const val RECENT_BOOK_DAYS = 7

/** What one [CacheQuota.enforce] run did: the bytes it freed and whether it compacted the file. */
data class QuotaReport(
  val freedBytes: Long,
  val vacuumed: Boolean,
)

/**
 * Keeps the database under [quotaBytes] by deleting only caches that can be made again: cached page
 * texts and translations. Nothing is deleted while the database is under the quota. Above it the
 * rows go in this order, stopping as soon as the database is under the quota again:
 *
 * 1. rows of books that are no longer in the library;
 * 2. translations cached under a model version that is no longer installed ([modelVersionOf]
 *    gives the installed version of a pair, or null when that is not known yet, which keeps the
 *    pair's rows);
 * 3. translations of the books opened longest ago, one book at a time;
 * 4. page texts of those books, in the same order.
 *
 * A book in [protectedBooks] (open in the reader or narrated) or opened within [RECENT_BOOK_DAYS]
 * keeps its rows. [protectedBooks] is read again before each book, and each delete checks the
 * book's last opening in the same statement, so a book opened while the run goes keeps its rows.
 * Reading positions, bookmarks, book settings, scan drafts, the user's words and corrections and
 * the Ottoman fixes and lexicon are never deleted.
 *
 * The size is the database's used pages: deleted rows leave free pages that later writes reuse.
 * `VACUUM` gives them back to the file system only when a run freed [vacuumMinFreedBytes], since
 * it rewrites the whole file. Because that rewrite holds the write connection until it ends,
 * [canVacuum] is asked just before it; when the app has become busy the rewrite is skipped and the
 * free pages are reused by later writes.
 */
class CacheQuota(
  private val db: OkumaHaneDatabase,
  private val protectedBooks: () -> Set<String>,
  private val clock: () -> Long,
  private val quotaBytes: Long = DB_SOFT_QUOTA_BYTES,
  private val modelVersionOf: suspend (pair: String) -> String? = { null },
  private val vacuumMinFreedBytes: Long = VACUUM_MIN_FREED_BYTES,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val canVacuum: () -> Boolean = { true },
) {
  private val running = Mutex()

  /** Runs one cleanup; a second call waits for a running one. */
  suspend fun enforce(): QuotaReport =
    running.withLock {
      withContext(ioDispatcher) { enforceLocked() }
    }

  /** Bytes the database's pages in use take, free pages left by deletes excluded. */
  fun usedBytes(): Long = usedBytes(db.openHelper.writableDatabase)

  /** Bytes of the whole database file, free pages included. */
  fun fileBytes(): Long = databaseFileBytes(db)

  private suspend fun enforceLocked(): QuotaReport {
    val before = usedBytes()
    if (before <= quotaBytes) return QuotaReport(0, false)
    val dao = db.storageDao()
    val over = { usedBytes() > quotaBytes }

    dao.deleteOrphanTranslations()
    dao.deleteOrphanPageTexts()

    if (over()) {
      for (cached in dao.cachedPairVersions()) {
        val installed = modelVersionOf(cached.pair) ?: continue
        if (installed != cached.modelVersion) dao.deleteTranslations(cached.pair, cached.modelVersion)
      }
    }

    if (over()) {
      val openedBefore = clock() - RECENT_BOOK_DAYS * DAY_MS
      val candidates = dao.cleanupCandidates(openedBefore)
      clearBooks(candidates, over) { id -> dao.deleteTranslationsIfUnopened(id, openedBefore) }
      if (over()) clearBooks(candidates, over) { id -> dao.deletePageTextsIfUnopened(id, openedBefore) }
    }

    val freed = (before - usedBytes()).coerceAtLeast(0)
    val vacuumed = freed >= vacuumMinFreedBytes && canVacuum() && vacuum()
    Log.i(TAG, "Cache quota freed $freed bytes${if (vacuumed) " and compacted the database" else ""}")
    return QuotaReport(freed, vacuumed)
  }

  private suspend fun clearBooks(
    bookIds: List<String>,
    over: () -> Boolean,
    delete: suspend (bookId: String) -> Int,
  ) {
    for (id in bookIds) {
      if (id in protectedBooks()) continue
      delete(id)
      if (!over()) return
    }
  }

  private fun vacuum(): Boolean =
    try {
      db.openHelper.writableDatabase.execSQL("VACUUM")
      true
    } catch (e: CancellationException) {
      throw e
    } catch (e: SQLiteException) {
      // A reader holding the database open makes VACUUM busy; the free pages are reused anyway.
      Log.w(TAG, "VACUUM did not run", e)
      false
    }

  private companion object {
    const val TAG = "CacheQuota"
    const val DAY_MS = 24L * 60 * 60 * 1000
  }
}

private fun pragma(
  sqlite: SupportSQLiteDatabase,
  name: String,
): Long =
  sqlite.query("PRAGMA $name").use { cursor ->
    if (cursor.moveToFirst()) cursor.getLong(0) else 0L
  }

private fun usedBytes(sqlite: SupportSQLiteDatabase): Long =
  (pragma(sqlite, "page_count") - pragma(sqlite, "freelist_count")) * pragma(sqlite, "page_size")

/** Bytes of the database file [db] reads, free pages included; must run off the main thread. */
internal fun databaseFileBytes(db: OkumaHaneDatabase): Long {
  val sqlite = db.openHelper.writableDatabase
  return pragma(sqlite, "page_count") * pragma(sqlite, "page_size")
}
