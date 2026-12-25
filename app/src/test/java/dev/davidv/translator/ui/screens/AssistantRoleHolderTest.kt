package dev.davidv.translator.ui.screens

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantRoleHolderTest {
  private val pkg = "dev.aliemree.okumahane"
  private val ours = "$pkg/dev.davidv.translator.TranslatorVoiceInteractionService"

  @Test
  fun roleManagerAnswerWinsOverTheStoredSetting() {
    assertTrue(assistantHeldBy(pkg, roleHeld = true, configuredAssistant = null))
    assertFalse(assistantHeldBy(pkg, roleHeld = false, configuredAssistant = ours))
  }

  @Test
  fun withoutRoleManagerTheStoredComponentPackageDecides() {
    assertTrue(assistantHeldBy(pkg, roleHeld = null, configuredAssistant = ours))
    assertFalse(assistantHeldBy(pkg, roleHeld = null, configuredAssistant = "com.google.android.googlequicksearchbox/.Assist"))
    assertFalse(assistantHeldBy(pkg, roleHeld = null, configuredAssistant = null))
  }

  @Test
  fun aPackageThatOnlySharesThePrefixDoesNotCount() {
    assertFalse(assistantHeldBy(pkg, roleHeld = null, configuredAssistant = "$pkg.debug/x.Assist"))
  }
}
