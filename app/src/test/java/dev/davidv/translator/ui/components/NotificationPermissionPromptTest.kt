package dev.davidv.translator.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app asks for the notification permission once, with an explanation, at the first moment a
 * notification matters: a pack download or the API server. It never asks before Android 13, once
 * granted, or a second time.
 */
class NotificationPermissionPromptTest {
  @Test
  fun asksAtTheFirstDownloadOrServerStart() {
    assertTrue(shouldAskNotificationPermission(sdk = 33, granted = false, asked = false, downloading = true, serverOn = false))
    assertTrue(shouldAskNotificationPermission(sdk = 35, granted = false, asked = false, downloading = false, serverOn = true))
  }

  @Test
  fun neverAsksWithoutAReasonAgainOrWhenNotNeeded() {
    assertFalse(shouldAskNotificationPermission(sdk = 35, granted = false, asked = false, downloading = false, serverOn = false))
    assertFalse(shouldAskNotificationPermission(sdk = 35, granted = false, asked = true, downloading = true, serverOn = true))
    assertFalse(shouldAskNotificationPermission(sdk = 35, granted = true, asked = false, downloading = true, serverOn = false))
    assertFalse(shouldAskNotificationPermission(sdk = 32, granted = false, asked = false, downloading = true, serverOn = false))
  }
}
