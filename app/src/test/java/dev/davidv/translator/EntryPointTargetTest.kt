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

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Each text-and-image entry builds its first pair through [MainSelectionRules] with the entry its
 * launch intent stands for. The stored settings are the ones left behind before Turkish was
 * installed (an automatic English default), so every entry has to resolve the target itself.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class EntryPointTargetTest {
  private fun lang(code: String) = Language(code, code, code, Script.LATIN, singleScript(Script.LATIN), code)

  private val en = lang("en")
  private val tr = lang("tr")
  private val es = lang("es")

  private val availability =
    LanguageAvailabilityState(
      hasLanguages = true,
      availableLanguages =
        listOf(en, es, tr).map {
          LanguageAvailabilityEntry(
            it,
            LangAvailability(hasFromEnglish = true, hasToEnglish = true, ocrFiles = true, dictionaryFiles = false),
          )
        },
    )

  private val staleAutomatic = AppSettings(defaultTargetLanguageCode = "en", defaultTargetChosen = false)

  private fun firstTarget(
    entry: TranslationEntry,
    settings: AppSettings = staleAutomatic,
  ): String {
    val selection = MainSelectionRules(availability, settings, emptyMap(), { _, _ -> true }, entry).initial()
    return (selection as MainSelection.Ready).target.code
  }

  @Test
  fun processTextOpensWithTr() {
    val intent = Intent(Intent.ACTION_PROCESS_TEXT).putExtra(Intent.EXTRA_PROCESS_TEXT, "Hello")
    val entry = processTextEntry(intent.action)

    assertEquals(TranslationEntry.PROCESS_TEXT, entry)
    assertEquals("tr", firstTarget(entry))
  }

  @Test
  fun sharedTextOpensWithTr() {
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Hello")

    assertEquals("tr", firstTarget(processTextEntry(intent.action)))
  }

  @Test
  fun tileUsesTr() {
    val entry = processTextEntry(TapToTranslateNotification.ACTION_OPEN_POPUP)

    assertEquals(TranslationEntry.TILE, entry)
    assertEquals("tr", firstTarget(entry))
  }

  @Test
  fun bubbleUsesTr() {
    assertEquals("tr", firstTarget(TranslationEntry.BUBBLE))
  }

  @Test
  fun sharedImageUsesTr() {
    val intent =
      Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, Uri.parse("content://media/external/images/1"))
    val entry = mainActivityEntry(intent.action, sharedImage = true)

    assertEquals(TranslationEntry.SHARE_IMAGE, entry)
    assertEquals("tr", firstTarget(entry))
  }

  @Test
  fun cameraShortcutUsesTr() {
    val entry = mainActivityEntry(MainActivity.ACTION_OPEN_LIVE_CAMERA, sharedImage = false)

    assertEquals(TranslationEntry.CAMERA, entry)
    assertEquals("tr", firstTarget(entry))
  }

  @Test
  fun rememberedAutomaticEnglishPairOpensWithTrOnEveryEntry() {
    // A source picked while Turkish was missing stored the automatic English target with it.
    val remembered = staleAutomatic.copy(lastMainPair = LanguagePairMemory("es", "en", targetChosen = false))
    for (entry in TranslationEntry.entries) {
      assertEquals("entry $entry", "tr", firstTarget(entry, remembered))
    }
  }

  @Test
  fun userChosenTargetKeptOnEveryEntry() {
    val chosen = AppSettings(defaultTargetLanguageCode = "es", defaultTargetChosen = true)
    for (entry in listOf(TranslationEntry.MAIN, TranslationEntry.PROCESS_TEXT, TranslationEntry.TILE, TranslationEntry.BUBBLE)) {
      assertEquals("entry $entry", "es", firstTarget(entry, chosen))
    }
  }
}
