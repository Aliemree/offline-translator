package dev.davidv.translator.library.scan.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An export of many pages asks for the notification permission on Android 13+, where its
 * progress, Cancel and finish notice are otherwise hidden; a short export never asks.
 */
class ExportNotificationPermissionTest {
  @Test
  fun longExportWithoutPermissionAsks() {
    assertTrue(asksNotificationPermission(pageCount = ScanExportRunner.IN_APP_MAX_PAGES + 1, sdkInt = 33, granted = false))
  }

  @Test
  fun shortExportNeverAsks() {
    assertFalse(asksNotificationPermission(pageCount = 1, sdkInt = 35, granted = false))
    assertFalse(asksNotificationPermission(pageCount = ScanExportRunner.IN_APP_MAX_PAGES, sdkInt = 35, granted = false))
  }

  @Test
  fun shortExportWithRecognitionRunsInService() {
    assertTrue(ScanExportRunner.runsInService(pageCount = 1, recognizes = true))
    assertTrue(ScanExportRunner.runsInService(pageCount = ScanExportRunner.IN_APP_MAX_PAGES + 1, recognizes = false))
    assertFalse(ScanExportRunner.runsInService(pageCount = ScanExportRunner.IN_APP_MAX_PAGES, recognizes = false))
  }

  @Test
  fun grantedOrOlderAndroidNeverAsks() {
    assertFalse(asksNotificationPermission(pageCount = 20, sdkInt = 35, granted = true))
    assertFalse(asksNotificationPermission(pageCount = 20, sdkInt = 32, granted = false))
  }
}
