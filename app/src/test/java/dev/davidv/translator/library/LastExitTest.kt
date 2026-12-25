package dev.davidv.translator.library

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder

/** How one earlier process ended, from the exit records the system keeps (API 30+). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LastExitTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun exitRecord(
    pid: Int,
    reason: Int,
    timestamp: Long,
    importance: Int = RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
  ) {
    val manager = context.getSystemService(ActivityManager::class.java)
    shadowOf(manager).addApplicationExitInfo(
      ApplicationExitInfoBuilder
        .newBuilder()
        .setProcessName(context.packageName)
        .setPid(pid)
        .setReason(reason)
        .setImportance(importance)
        .setTimestamp(timestamp)
        .build(),
    )
  }

  private fun exitOf(
    pid: Int = FLAGGED,
    startedAt: Long = STARTED,
  ): LastExit = LastExit.records(context).of(pid, startedAt)

  private fun lastExitAfter(
    reason: Int,
    importance: Int = RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
  ): LastExit {
    exitRecord(FLAGGED, reason, STARTED + 10, importance)
    return exitOf()
  }

  @Test
  fun aNativeCrashIsACrash() = assertEquals(LastExit.CRASH, lastExitAfter(ApplicationExitInfo.REASON_CRASH_NATIVE))

  @Test
  fun aJavaCrashIsACrash() = assertEquals(LastExit.CRASH, lastExitAfter(ApplicationExitInfo.REASON_CRASH))

  @Test
  fun anAnrIsACrash() = assertEquals(LastExit.CRASH, lastExitAfter(ApplicationExitInfo.REASON_ANR))

  @Test
  fun aLowMemoryKillInTheBackgroundIsNotACrash() =
    assertEquals(
      LastExit.NOT_A_CRASH,
      lastExitAfter(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_CACHED),
    )

  @Test
  fun aLowMemoryKillOnScreenIsACrash() =
    assertEquals(LastExit.CRASH, lastExitAfter(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_FOREGROUND))

  @Test
  fun aLowMemoryKillDuringNarrationWithTheScreenOffIsACrash() =
    assertEquals(
      LastExit.CRASH,
      lastExitAfter(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE),
    )

  @Test
  fun aLowMemoryKillWhileVisibleInMultiWindowIsACrash() =
    assertEquals(LastExit.CRASH, lastExitAfter(ApplicationExitInfo.REASON_LOW_MEMORY, RunningAppProcessInfo.IMPORTANCE_VISIBLE))

  @Test
  fun aForceStopIsNotACrash() = assertEquals(LastExit.NOT_A_CRASH, lastExitAfter(ApplicationExitInfo.REASON_USER_REQUESTED))

  @Test
  fun anAppUpdateIsNotACrash() = assertEquals(LastExit.NOT_A_CRASH, lastExitAfter(ApplicationExitInfo.REASON_PACKAGE_UPDATED))

  @Test
  fun noRecordIsUnknown() = assertEquals(LastExit.UNKNOWN, exitOf())

  @Test
  fun aLaterProcessThatEndedNormallyDoesNotHideTheCrash() {
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_CRASH_NATIVE, STARTED + 10)
    // A background start (boot receiver, a bound TTS service) that the system later reclaimed.
    exitRecord(OTHER, ApplicationExitInfo.REASON_LOW_MEMORY, STARTED + 500, RunningAppProcessInfo.IMPORTANCE_CACHED)
    exitRecord(OTHER + 1, ApplicationExitInfo.REASON_OTHER, STARTED + 900)

    assertEquals(LastExit.CRASH, exitOf())
  }

  @Test
  fun onlyTheFlaggedProcessDecides() {
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_USER_REQUESTED, STARTED + 10)
    exitRecord(OTHER, ApplicationExitInfo.REASON_CRASH_NATIVE, STARTED + 500)

    assertEquals(LastExit.NOT_A_CRASH, exitOf())
  }

  @Test
  fun anOtherProcessWithARecordButNoneForTheFlaggedOneIsUnknown() {
    exitRecord(OTHER, ApplicationExitInfo.REASON_USER_REQUESTED, STARTED + 500)

    assertEquals(LastExit.UNKNOWN, exitOf())
  }

  @Test
  fun anEarlierProcessWithTheSamePidIsIgnored() {
    // The pid was used before the flagged process started, by a process that crashed.
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_CRASH, STARTED - 5_000)
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_USER_REQUESTED, STARTED + 10)

    assertEquals(LastExit.NOT_A_CRASH, exitOf())
  }

  @Test
  fun aLaterProcessReusingThePidDoesNotHideTheCrash() {
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_CRASH_NATIVE, STARTED + 10)
    exitRecord(FLAGGED, ApplicationExitInfo.REASON_OTHER, STARTED + 60_000)

    assertEquals(LastExit.CRASH, exitOf())
  }

  @Test
  fun anUnknownReasonStaysUnknown() = assertEquals(LastExit.UNKNOWN, lastExitAfter(ApplicationExitInfo.REASON_UNKNOWN))

  @Test
  @Config(sdk = [29])
  fun beforeApi30TheExitIsUnknown() = assertEquals(LastExit.UNKNOWN, exitOf())

  private companion object {
    const val FLAGGED = 4_101
    const val OTHER = 4_202
    const val STARTED = 1_000_000L
  }
}
