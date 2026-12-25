package dev.davidv.translator.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AboutLinksTest {
  private fun settingsSource(): String =
    listOf("src/main/java", "app/src/main/java")
      .map { File(it, "dev/davidv/translator/ui/screens/SettingsScreen.kt") }
      .first(File::exists)
      .readText()

  @Test
  fun helpAndSourceGoToThisAppsProject() {
    assertEquals("https://github.com/Aliemree/offline-translator/issues", AboutLinks.ISSUES)
    assertTrue(AboutLinks.SOURCE.startsWith("https://github.com/Aliemree/"))
  }

  @Test
  fun theOriginalAppAndItsAuthorStayCredited() {
    assertEquals("https://github.com/DavidVentura/offline-translator", AboutLinks.UPSTREAM)
    assertTrue(AboutLinks.UPSTREAM_SUPPORT.contains("DavidV"))
  }

  @Test
  fun settingsOpensNoHardCodedAddress() {
    val source = settingsSource()
    assertFalse(source.contains("\"https://github.com/DavidVentura"))
    assertFalse(source.contains("\"https://liberapay.com"))
    assertTrue(source.contains("AboutLinks.ISSUES"))
    assertTrue(source.contains("AboutLinks.UPSTREAM"))
  }
}
