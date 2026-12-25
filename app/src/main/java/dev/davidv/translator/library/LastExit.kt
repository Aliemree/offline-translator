package dev.davidv.translator.library

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** How an earlier process of the app ended, as far as the system records it. */
enum class LastExit {
  /** Native or Java crash, ANR, or a kill for memory or resource use while the app was in use. */
  CRASH,

  /** Ended by the system or the user for a reason that is not the app's fault. */
  NOT_A_CRASH,

  /** No record: API 23-29, or the system kept none. Treated as a possible crash. */
  UNKNOWN,
  ;

  companion object {
    /**
     * The exit records of the app's earlier processes (API 30+); below API 30 every process is
     * [UNKNOWN]. A lookup never throws.
     */
    fun records(context: Context): ProcessExits {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ProcessExits.UNKNOWN
      return ProcessExits { pid, startedAt ->
        try {
          fromRecords(context, pid, startedAt)
        } catch (e: RuntimeException) {
          UNKNOWN
        }
      }
    }

    /**
     * Only records of [pid] written at or after [startedAt] belong to that process: an earlier
     * record with the same pid is a process that died before it started. The first of them is the
     * process's own exit. A later one means the pid was reused, so it can only make the verdict
     * stricter: any crash among them counts, so a pid reused by a process that ended normally
     * never hides a crash.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun fromRecords(
      context: Context,
      pid: Int,
      startedAt: Long,
    ): LastExit {
      if (pid <= 0) return UNKNOWN
      val manager = context.getSystemService(ActivityManager::class.java) ?: return UNKNOWN
      val verdicts =
        manager
          .getHistoricalProcessExitReasons(context.packageName, pid, 0)
          .filter { it.pid == pid && it.timestamp >= startedAt }
          .sortedBy { it.timestamp }
          .map { classify(it.reason, it.importance) }
      return if (CRASH in verdicts) CRASH else verdicts.firstOrNull() ?: UNKNOWN
    }

    /**
     * A low-memory kill counts while the user could notice the app: on screen, visible in
     * multi-window, or narrating as a foreground service with the screen off. A page that
     * exhausts memory then ends the app being used. In the background it is ordinary reclaim.
     */
    @RequiresApi(Build.VERSION_CODES.R)
    internal fun classify(
      reason: Int,
      importance: Int,
    ): LastExit =
      when (reason) {
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        -> CRASH
        ApplicationExitInfo.REASON_LOW_MEMORY ->
          if (importance <= RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE) CRASH else NOT_A_CRASH
        ApplicationExitInfo.REASON_UNKNOWN -> UNKNOWN
        else -> NOT_A_CRASH
      }
  }
}

/** How one earlier process of the app ended. */
fun interface ProcessExits {
  /** The exit of the process [pid] that started at [startedAt] (wall-clock milliseconds). */
  fun of(
    pid: Int,
    startedAt: Long,
  ): LastExit

  companion object {
    /** No exit is known: every left-over flag counts as a possible crash. */
    val UNKNOWN = ProcessExits { _, _ -> LastExit.UNKNOWN }
  }
}
