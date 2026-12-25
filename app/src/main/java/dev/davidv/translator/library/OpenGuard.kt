package dev.davidv.translator.library

import android.content.SharedPreferences
import android.os.Process
import dev.davidv.translator.library.text.NativeCallWatch
import dev.davidv.translator.library.text.around
import java.util.UUID

/**
 * Detects a book whose opening or native text work ended the process, so the app does not open
 * it again by itself.
 *
 * Two stored flags cover the two native stages of reading a book:
 * - [markOpening] writes the book id synchronously before the PDF is touched; the first drawn
 *   page ([markRendered]) or leaving the reader ([markClosed]) removes it;
 * - [duringNativeWork] stores the book id while its text extraction or OCR runs in native code
 *   (MuPDF, the OCR engines), where a crash is not caught; the id is removed when the call ends.
 *
 * Each process stores its flags under its own owner (pid, start time and a random tag), so a
 * later process never overwrites the flags of one that died. A flag of another owner found at
 * construction means a native stage of that book never ended: native code crashed or the process
 * was killed inside it. [exits] tells the two apart for that owner's own process, never from
 * whichever process ran last: after an exit that is not a crash (a low-memory kill in the
 * background, force-stop, an app update) its flags are dropped; after a crash, or when the cause
 * is unknown (API 23-29, no record), they stay stored. The newest such flag is reported by
 * [crashedLastTime], also in later processes, until the reader dismisses it or the same stage of
 * the book succeeds again; either one removes every left-over flag.
 */
class OpenGuard(
  private val prefs: SharedPreferences,
  exits: ProcessExits = ProcessExits.UNKNOWN,
  pid: Int = Process.myPid(),
  startedAt: Long = System.currentTimeMillis(),
) {
  private val owner = "$pid:$startedAt:${UUID.randomUUID().toString().take(8)}"
  private val openingKey = "$KEY_OPENING@$owner"
  private val workingKey = "$KEY_WORKING@$owner"

  // Flags of processes that ended, kept because their exit may have been a crash.
  private val leftOverKeys: List<String>

  private val leftOver: String?
  private val leftOverIsOpening: Boolean

  init {
    val entries = prefs.all.mapNotNull { (key, value) -> Flag.parse(key, value) }
    val verdicts = entries.map { it.owner }.distinct().associateWith { it?.let { o -> exits.of(o.pid, o.startedAt) } ?: LastExit.UNKNOWN }
    val (ended, kept) = entries.partition { verdicts[it.owner] == LastExit.NOT_A_CRASH }
    if (ended.isNotEmpty()) prefs.edit().apply { ended.forEach { remove(it.key) } }.apply()
    leftOverKeys = kept.map { it.key }
    // The newest owner's flag is reported; an interrupted opening is the more direct cause.
    val newest = kept.maxWithOrNull(compareBy<Flag> { it.owner?.startedAt ?: Long.MIN_VALUE }.thenBy { it.opening })
    leftOver = newest?.books?.minOrNull()
    leftOverIsOpening = newest?.opening == true
  }

  @Volatile private var dismissed = false

  // The id this process wrote; lets the per-page render callback skip storage reads.
  @Volatile private var opening: String? = null

  // Books with native work running now, with the number of calls each.
  private val workLock = Any()
  private val working = HashMap<String, Int>()

  /** Records that [bookId] is being opened. Written with commit so a crash right after keeps it. */
  fun markOpening(bookId: String) {
    opening = bookId
    prefs.edit().putString(openingKey, bookId).commit()
  }

  /** A page of [bookId] was drawn: its opening succeeded. Cheap to call for every page. */
  fun markRendered(bookId: String) {
    if (bookId == leftOver && leftOverIsOpening) forgetLeftOvers()
    clear(bookId)
  }

  /** The reader of [bookId] closed; leaving before a page was drawn is not a crash. */
  fun markClosed(bookId: String) = clear(bookId)

  /**
   * Runs [block], a native text call (extraction, outline, OCR) for [bookId], on this thread with
   * the book's id stored for its duration; see [nativeCall].
   */
  fun <T> duringNativeWork(
    bookId: String,
    block: () -> T,
  ): T = nativeCall(bookId).around(block)

  /**
   * A watch for one native text call of [bookId], reported by the thread that makes the call. The
   * id is stored from [NativeCallWatch.started] to [NativeCallWatch.ended]; the first running call
   * of a book writes it with commit, so a native crash inside it keeps the id, and the last one to
   * end removes it. A call that completes clears a notice left by the same stage of this book.
   */
  fun nativeCall(bookId: String): NativeCallWatch =
    object : NativeCallWatch {
      override fun started() {
        synchronized(workLock) {
          val calls = working[bookId] ?: 0
          working[bookId] = calls + 1
          if (calls == 0) prefs.edit().putStringSet(workingKey, HashSet(working.keys)).commit()
        }
      }

      override fun ended(completed: Boolean) {
        synchronized(workLock) {
          val calls = (working[bookId] ?: 1) - 1
          if (calls > 0) {
            working[bookId] = calls
          } else {
            working.remove(bookId)
            storeWorking()
          }
        }
        // The same native stage that ended the last process completed: the book reads again.
        if (completed && bookId == leftOver && !leftOverIsOpening) forgetLeftOvers()
      }
    }

  /** The book whose opening or native text work ended the previous process, or null. */
  fun crashedLastTime(): String? = if (dismissed) null else leftOver

  /** False for the book of [crashedLastTime]: it opens only when the reader asks for it. */
  fun mayAutoOpen(bookId: String): Boolean = bookId != crashedLastTime()

  /** The reader saw the notice; [crashedLastTime] is null from now on, also in later processes. */
  fun dismiss() = forgetLeftOvers()

  // Flags of this process are separate, so a book opening or being read now keeps its own.
  private fun forgetLeftOvers() {
    dismissed = true
    if (leftOverKeys.isNotEmpty()) prefs.edit().apply { leftOverKeys.forEach { remove(it) } }.apply()
  }

  private fun storeWorking() {
    if (working.isEmpty()) {
      prefs.edit().remove(workingKey).apply()
    } else {
      prefs.edit().putStringSet(workingKey, HashSet(working.keys)).apply()
    }
  }

  private fun clear(bookId: String) {
    if (opening != bookId) return
    opening = null
    if (prefs.getString(openingKey, null) == bookId) prefs.edit().remove(openingKey).apply()
  }

  /** The process that stored a flag; parsed from the key suffix written by [OpenGuard]. */
  private data class Owner(
    val pid: Int,
    val startedAt: Long,
  )

  /** One stored flag; [owner] is null for a key without one, which counts as an unknown exit. */
  private class Flag(
    val key: String,
    val owner: Owner?,
    val opening: Boolean,
    val books: Set<String>,
  ) {
    companion object {
      fun parse(
        key: String,
        value: Any?,
      ): Flag? {
        val stage = key.substringBefore('@')
        val owner = if ('@' in key) parseOwner(key.substringAfter('@')) else null
        return when (stage) {
          KEY_OPENING -> (value as? String)?.let { Flag(key, owner, opening = true, books = setOf(it)) }
          KEY_WORKING ->
            (value as? Set<*>)
              ?.filterIsInstance<String>()
              ?.toSet()
              ?.takeIf { it.isNotEmpty() }
              ?.let { Flag(key, owner, opening = false, books = it) }
          else -> null
        }
      }

      private fun parseOwner(token: String): Owner? {
        val parts = token.split(':')
        val pid = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val startedAt = parts.getOrNull(1)?.toLongOrNull() ?: return null
        return Owner(pid, startedAt)
      }
    }
  }

  private companion object {
    const val KEY_OPENING = "opening_book"
    const val KEY_WORKING = "native_work_books"
  }
}
