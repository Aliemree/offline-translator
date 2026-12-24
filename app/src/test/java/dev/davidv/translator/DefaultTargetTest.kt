/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultTargetTest {
  private fun lang(code: String) = Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), code)

  private val en = lang("en")

  private fun installed(vararg codes: String): LanguageAvailabilityState {
    val entries =
      listOf(en).map { LanguageAvailabilityEntry(it, LangAvailability(true, true, false, false)) } +
        codes.map { LanguageAvailabilityEntry(lang(it), LangAvailability(true, true, false, false)) }
    return LanguageAvailabilityState(hasLanguages = codes.isNotEmpty(), availableLanguages = entries)
  }

  // Settings written while Turkish was not installed yet: the automatic default then fell back to
  // English and was stored, and it is not the user's choice.
  private val staleAutomatic = AppSettings(defaultTargetLanguageCode = "en", defaultTargetChosen = false)

  private fun assertEveryEntry(
    expected: String,
    settings: AppSettings,
    availability: LanguageAvailabilityState,
  ) {
    for (entry in TranslationEntry.entries) {
      assertEquals("entry $entry", expected, defaultTargetFor(entry, settings, availability))
    }
  }

  @Test
  fun turkishInstalledGivesTr() {
    assertEveryEntry("tr", AppSettings(), installed("tr", "es"))
    assertEveryEntry("tr", staleAutomatic, installed("tr", "es"))
  }

  @Test
  fun turkishMissingGivesEn() {
    assertEveryEntry("en", AppSettings(), installed("es"))
    assertEveryEntry("en", staleAutomatic, installed("es"))
  }

  @Test
  fun userChoiceKept() {
    assertEveryEntry("es", AppSettings(defaultTargetLanguageCode = "es", defaultTargetChosen = true), installed("tr", "es"))
    // A chosen target that is no longer installed falls back like an automatic one.
    assertEveryEntry("tr", AppSettings(defaultTargetLanguageCode = "de", defaultTargetChosen = true), installed("tr", "es"))
  }

  @Test
  fun aidlCallerTargetWinsOnlyWhenInstalled() {
    val availability = installed("tr", "es")
    assertEquals("es", defaultTargetFor(TranslationEntry.AIDL, AppSettings(), availability, callerTarget = "es"))
    assertEquals("tr", defaultTargetFor(TranslationEntry.AIDL, AppSettings(), availability, callerTarget = "de"))
    for (entry in TranslationEntry.entries - TranslationEntry.AIDL) {
      assertEquals("entry $entry", "tr", defaultTargetFor(entry, AppSettings(), availability, callerTarget = "es"))
    }
  }

  @Test
  fun noTargetInstalledKeepsTheStoredCode() {
    assertEveryEntry("tr", AppSettings(), installed())
  }
}
