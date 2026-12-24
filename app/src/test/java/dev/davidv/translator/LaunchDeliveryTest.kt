package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchDeliveryTest {
  @Test
  fun firstCreateDeliversEverything() {
    assertEquals(LaunchDelivery.ALL, MainActivity.launchDelivery(true, shareWaitingWhenSaved = false, viewModelHasLaunchInput = false))
  }

  @Test
  fun configurationChangeDeliversNothingAgain() {
    assertEquals(LaunchDelivery.NONE, MainActivity.launchDelivery(false, shareWaitingWhenSaved = true, viewModelHasLaunchInput = true))
  }

  @Test
  fun processDeathWithAWaitingShareDeliversTheShareAgain() {
    assertEquals(LaunchDelivery.SHARES, MainActivity.launchDelivery(false, shareWaitingWhenSaved = true, viewModelHasLaunchInput = false))
  }

  @Test
  fun processDeathAfterTheShareWasHandledDeliversNothing() {
    assertEquals(LaunchDelivery.NONE, MainActivity.launchDelivery(false, shareWaitingWhenSaved = false, viewModelHasLaunchInput = false))
  }
}
