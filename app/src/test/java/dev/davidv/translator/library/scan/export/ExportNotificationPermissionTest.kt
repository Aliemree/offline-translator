package dev.davidv.translator.library.scan.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An export long enough to run under the foreground service asks for the notification permission
 * on Android 13+, where its progress and Cancel are otherwise hidden from the notification shade.
 */
class ExportNotificationPermissionTest {
  @Test
  fun serviceExportWithoutPermissionAsks() {
    assertTrue(asksNotificationPermission(inService = true, sdkInt = 33, granted = false))
  }

  @Test
  fun inAppExportNeverAsks() {
    assertFalse(asksNotificationPermission(inService = false, sdkInt = 35, granted = false))
  }

  @Test
  fun shortExportWithRecognitionRunsInService() {
    assertTrue(ScanExportRunner.runsInService(pageCount = 1, recognizes = true))
    assertTrue(ScanExportRunner.runsInService(pageCount = ScanExportRunner.IN_APP_MAX_PAGES + 1, recognizes = false))
    assertFalse(ScanExportRunner.runsInService(pageCount = ScanExportRunner.IN_APP_MAX_PAGES, recognizes = false))
  }

  @Test
  fun grantedOrOlderAndroidNeverAsks() {
    assertFalse(asksNotificationPermission(inService = true, sdkInt = 35, granted = true))
    assertFalse(asksNotificationPermission(inService = true, sdkInt = 32, granted = false))
  }
}
