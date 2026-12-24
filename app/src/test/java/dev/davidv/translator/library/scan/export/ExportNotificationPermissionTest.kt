package dev.davidv.translator.library.scan.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An export long enough to run under the foreground service asks for the notification permission
 * on Android 13+, where its progress and Cancel are otherwise hidden from the notification shade.
 */
class ExportNotificationPermissionTest {
  private val over = ScanExportRunner.FOREGROUND_MIN_PAGES + 1

  @Test
  fun serviceExportWithoutPermissionAsks() {
    assertTrue(asksNotificationPermission(pageCount = over, sdkInt = 33, granted = false))
  }

  @Test
  fun inAppExportNeverAsks() {
    assertFalse(asksNotificationPermission(pageCount = ScanExportRunner.FOREGROUND_MIN_PAGES, sdkInt = 35, granted = false))
  }

  @Test
  fun grantedOrOlderAndroidNeverAsks() {
    assertFalse(asksNotificationPermission(pageCount = over, sdkInt = 35, granted = true))
    assertFalse(asksNotificationPermission(pageCount = over, sdkInt = 32, granted = false))
  }
}
