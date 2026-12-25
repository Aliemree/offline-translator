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

/** How the previous process ended, from the exit record the system keeps (API 30+). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LastExitTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private fun lastExitAfter(
    reason: Int,
    importance: Int = RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
  ): LastExit {
    val manager = context.getSystemService(ActivityManager::class.java)
    shadowOf(manager).addApplicationExitInfo(
      ApplicationExitInfoBuilder
        .newBuilder()
        .setProcessName(context.packageName)
        .setReason(reason)
        .setImportance(importance)
        .setTimestamp(1L)
        .build(),
    )
    return LastExit.of(context)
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
  fun aForceStopIsNotACrash() = assertEquals(LastExit.NOT_A_CRASH, lastExitAfter(ApplicationExitInfo.REASON_USER_REQUESTED))

  @Test
  fun anAppUpdateIsNotACrash() = assertEquals(LastExit.NOT_A_CRASH, lastExitAfter(ApplicationExitInfo.REASON_PACKAGE_UPDATED))

  @Test
  fun noRecordIsUnknown() = assertEquals(LastExit.UNKNOWN, LastExit.of(context))

  @Test
  @Config(sdk = [29])
  fun beforeApi30TheExitIsUnknown() = assertEquals(LastExit.UNKNOWN, LastExit.of(context))
}
