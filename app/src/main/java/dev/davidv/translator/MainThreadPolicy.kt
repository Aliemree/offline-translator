package dev.davidv.translator

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.StrictMode
import android.os.strictmode.Violation
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor

/**
 * Debug builds only: reports disk and network access on the main thread, which stalls start-up
 * and scrolling. Each violation is logged, and on Android 9+ a violation raised by the app's own
 * code is also kept in [appViolations], so a test can require a start-up without any.
 */
object MainThreadPolicy {
  private const val TAG = "MainThreadPolicy"
  private const val APP_PACKAGE = "dev.davidv.translator."

  private val lock = Any()
  private val violations = ArrayList<String>()

  /** Installs the policy when the app is debuggable; a release build is left unchanged. */
  fun installIfDebuggable(context: Context) {
    if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
    val builder =
      StrictMode.ThreadPolicy
        .Builder()
        .detectDiskReads()
        .detectDiskWrites()
        .detectNetwork()
        .penaltyLog()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
      builder.penaltyListener(Executor(Runnable::run)) { violation -> record(violation) }
    }
    StrictMode.setThreadPolicy(builder.build())
  }

  /**
   * Runs [read] with disk reads allowed on the calling thread. Only for the small reads start-up
   * needs before its first frame, each wrapped where it is made and listed in DECISIONS: the
   * settings, the storage location, the catalog index, the app's private folder lookups, the small
   * preference files (library sort, narration, Ottoman, open guard; the open guard can also be read
   * first when the first book opens). The policy reports every other read on the main thread, a
   * database query or a model load among them. Folder creation uses [allowFirstStartFolders].
   */
  inline fun <T> allowStartupReads(read: () -> T): T {
    val policy = StrictMode.allowThreadDiskReads()
    try {
      return read()
    } finally {
      StrictMode.setThreadPolicy(policy)
    }
  }

  /**
   * Runs [make] with disk writes and reads allowed on the calling thread. Only for the app's
   * private folders on the first start after an install or after its data was cleared: the
   * platform makes a missing private folder at its first lookup, JNA makes its temporary folder
   * in the cache folder when it loads, and the books folder is made here. Later starts find every
   * folder and write nothing.
   */
  inline fun <T> allowFirstStartFolders(make: () -> T): T {
    val policy = StrictMode.allowThreadDiskWrites()
    try {
      return make()
    } finally {
      StrictMode.setThreadPolicy(policy)
    }
  }

  /**
   * Violations raised by the app's own code since start-up, each with its first stack frames. The
   * platform reports a main-thread violation once the message that raised it has finished, so a
   * caller waits for the main thread to go idle before reading.
   */
  fun appViolations(): List<String> = synchronized(lock) { violations.toList() }

  @RequiresApi(Build.VERSION_CODES.P)
  private fun record(violation: Violation) {
    val frames = violation.stackTrace
    // Violations raised only inside the platform or a library, with no app frame on the stack,
    // are not the app's to fix.
    if (frames.none { it.className.startsWith(APP_PACKAGE) && !it.className.startsWith(MainThreadPolicy::class.java.name) }) return
    val summary =
      buildString {
        append(violation.javaClass.simpleName)
        frames.take(STACK_FRAMES).forEach { append("\n  at ").append(it) }
      }
    synchronized(lock) { violations += summary }
    Log.w(TAG, summary)
  }

  private const val STACK_FRAMES = 40
}
