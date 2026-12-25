package dev.davidv.translator.library

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi

/** How the previous process of the app ended, as far as the system records it. */
enum class LastExit {
  /** Native or Java crash, ANR, or a kill for memory or resource use while the app was on screen. */
  CRASH,

  /** Ended by the system or the user for a reason that is not the app's fault. */
  NOT_A_CRASH,

  /** No record: API 23-29, or the system kept none. Treated as a possible crash. */
  UNKNOWN,
  ;

  companion object {
    /** Reads the newest exit record of the app's main process (API 30+). Never throws. */
    fun of(context: Context): LastExit {
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return UNKNOWN
      return try {
        fromRecords(context)
      } catch (e: RuntimeException) {
        UNKNOWN
      }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun fromRecords(context: Context): LastExit {
      val manager = context.getSystemService(ActivityManager::class.java) ?: return UNKNOWN
      val info =
        manager
          .getHistoricalProcessExitReasons(context.packageName, 0, MAX_RECORDS)
          .filter { it.processName == null || it.processName == context.packageName }
          .maxByOrNull { it.timestamp } ?: return UNKNOWN
      return classify(info.reason, info.importance)
    }

    /**
     * A low-memory kill counts only while the app was in the foreground: the system then ended
     * the app the user was using, which a page that exhausts memory does. In the background it
     * is ordinary process reclaim.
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
          if (importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND) CRASH else NOT_A_CRASH
        ApplicationExitInfo.REASON_UNKNOWN -> UNKNOWN
        else -> NOT_A_CRASH
      }

    private const val MAX_RECORDS = 4
  }
}
