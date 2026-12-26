package dev.davidv.translator.storage

import android.database.sqlite.SQLiteFullException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** Free space a pack download leaves on top of the pack and its 10 % unpacking margin. */
const val DOWNLOAD_HEADROOM_BYTES = 100L * 1024 * 1024

/**
 * True when [usableBytes] of free space hold a [packBytes] download: `pack × 1.1 + 100 MB`. The
 * margin covers an archive unpacking next to itself; the headroom keeps the device usable.
 */
fun canDownload(
  usableBytes: Long,
  packBytes: Long,
): Boolean {
  val pack = packBytes.coerceAtLeast(0)
  // pack × 1.1 rounded up, in whole bytes.
  val withMargin = pack + (pack + 9) / 10
  return usableBytes > 0 && usableBytes >= withMargin + DOWNLOAD_HEADROOM_BYTES
}

/** Waits before each new try of a write that failed on a full disk. */
val DISK_FULL_RETRY_DELAYS_MS = listOf(250L, 1_000L, 4_000L)

/**
 * Runs [block] and, when it fails with [SQLiteFullException], tries it again after each of
 * [delaysMs]; the last failure is thrown. Other errors are thrown at once. A full disk often
 * clears within seconds (a download or a cache cleanup ends), and a small write such as a reading
 * position then succeeds.
 */
suspend fun <T> retryOnDiskFull(
  delaysMs: List<Long> = DISK_FULL_RETRY_DELAYS_MS,
  block: suspend () -> T,
): T {
  for (wait in delaysMs) {
    try {
      return block()
    } catch (_: SQLiteFullException) {
      delay(wait)
    }
  }
  return block()
}

/**
 * Tells the reader once per process that translations are shown but no longer cached because the
 * disk is full. [pending] turns true on the first [report]; the screen that shows the message
 * calls [consume], and later reports in the same process stay silent.
 */
class DiskFullNotice {
  private val reported = AtomicBoolean(false)
  private val _pending = MutableStateFlow(false)
  val pending: StateFlow<Boolean> = _pending.asStateFlow()

  fun report() {
    if (reported.compareAndSet(false, true)) _pending.value = true
  }

  fun consume() {
    _pending.value = false
  }

  companion object {
    /** The process-wide notice used by the app; tests make their own. */
    val shared = DiskFullNotice()
  }
}
