package dev.davidv.translator.library.narration

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NarrationPreferencesTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val raw = context.getSharedPreferences("exit-choice-test", Context.MODE_PRIVATE)

  @Test
  fun exitChoiceAsksByDefault() {
    raw.edit().clear().commit()
    assertEquals(NarrationExitChoice.ASK, NarrationPreferences(raw).exitChoice)
  }

  @Test
  fun exitChoiceIsKeptAcrossInstances() {
    raw.edit().clear().commit()
    for (choice in NarrationExitChoice.entries) {
      NarrationPreferences(raw).exitChoice = choice
      assertEquals(choice, NarrationPreferences(raw).exitChoice)
    }
  }

  @Test
  fun unknownStoredExitChoiceAsks() {
    raw.edit().putString("exit_choice", "SOMETHING_ELSE").commit()
    assertEquals(NarrationExitChoice.ASK, NarrationPreferences(raw).exitChoice)
  }
}
