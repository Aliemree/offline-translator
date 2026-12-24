package dev.davidv.translator.library.ottoman

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.Script
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationErrorActions
import dev.davidv.translator.library.reader.BookLanguageDialog
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.reader.catalogLanguageName
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PackPart
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.localizedName
import dev.davidv.translator.singleScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Ottoman Turkish in the source-language choice and the once-per-book detection note. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OttomanLanguageChoiceTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val arabic = Language("ar", "Arabic", "AR", Script.ARABIC, singleScript(Script.ARABIC), "ar")
  private val english = Language("en", "English", "EN", Script.LATIN, singleScript(Script.LATIN), "en")

  @Test
  fun ottomanRowSitsRightBelowTurkish() {
    val choices = mutableListOf<Pair<String, Boolean>>()
    rule.setContent {
      MaterialTheme {
        BookLanguageDialog(languages = listOf(arabic, english), onChoose = {
            code,
            translate,
          ->
          choices += code to translate
        }, onDismiss = {})
      }
    }

    val turkish = rule.onNodeWithTag("source-language-no-translate").getUnclippedBoundsInRoot()
    val ottoman = rule.onNodeWithTag("source-language-ota").getUnclippedBoundsInRoot()
    val firstCatalog = rule.onNodeWithTag("source-language-ar").getUnclippedBoundsInRoot()
    assertEquals(turkish.bottom, ottoman.top)
    assertEquals(ottoman.bottom, firstCatalog.top)
    rule.onNodeWithText(context.getString(R.string.language_ottoman)).assertIsDisplayed()

    rule.onNodeWithTag("source-language-ota").performClick()
    assertEquals(listOf("ota" to false), choices)
  }

  @Test
  fun storedOttomanChoiceIsSelected() {
    rule.setContent {
      MaterialTheme {
        BookLanguageDialog(languages = listOf(arabic), onChoose = { _, _ -> }, onDismiss = {}, currentLanguage = "ota")
      }
    }

    rule.onNodeWithTag("source-language-ota").assertIsSelected()
    rule.onNodeWithTag("source-language-ar").assertIsNotSelected()
    rule.onNodeWithTag("source-language-no-translate").assertIsNotSelected()
  }

  @Test
  fun ottomanIsNamedByTheApp() {
    val name = catalogLanguageName(listOf(english), "Osmanlıca (Arap harfli)")
    assertEquals("Osmanlıca (Arap harfli)", name("ota"))
    assertEquals(english.localizedName(), name("en"))
  }

  @Test
  fun detectionNoteChangeOpensTheLanguageChoice() {
    var dismissals = 0
    var choices = 0
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.EmptyPage(0),
          panePage = 0,
          readerPage = 0,
          pageCount = 3,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = { choices++ },
          showOttomanNote = true,
          onDismissOttomanNote = { dismissals++ },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.ota_detected_note)).assertIsDisplayed()
    rule.onNodeWithTag("pane-ota-note-change").performClick()
    assertEquals(1, choices)
    assertEquals(1, dismissals)
    assertTrue(rule.onNodeWithTag("pane-ota-note-dismiss").getUnclippedBoundsInRoot().height.value >= 48f)
  }

  @Test
  fun ottomanMissingTranslationOffersNoDownload() {
    var choices = 0
    var downloads = 0
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.MissingPack(0, MissingPackKind.TRANSLATION, AppLanguages.OTTOMAN),
          panePage = 0,
          readerPage = 0,
          pageCount = 3,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = { downloads++ },
          onDownloadOcrPack = { downloads++ },
          onDownloadQualityPack = {},
          onChooseLanguage = { choices++ },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.pane_ottoman_translation_unavailable)).assertIsDisplayed()
    rule.onNodeWithTag("pane-download-pack").assertDoesNotExist()
    rule.onNodeWithTag("pane-missing-pack").assertDoesNotExist()
    rule.onNodeWithTag("pane-choose-language").performClick()
    assertEquals(1, choices)
    assertEquals(0, downloads)
  }

  @Test
  fun ottomanMissingTranslationStillShowsARunningDownload() {
    val offer = PackOffer(MissingPackKind.TRANSLATION, "fa", listOf(PackPart("fa", 40_000_000)))
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.MissingPack(0, MissingPackKind.TRANSLATION, AppLanguages.OTTOMAN),
          panePage = 0,
          readerPage = 0,
          pageCount = 3,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          packDownload = PackDownload.Running(offer, 40),
        )
      }
    }

    rule.onNodeWithTag("pane-ottoman-translation").assertIsDisplayed()
    rule.onNodeWithTag("pane-pack-progress").assertExists()
    rule.onNodeWithTag("pane-download-pack").assertDoesNotExist()
  }

  @Test
  fun ottomanMissingTranslationInNarrationOffersNoDownload() {
    var choices = 0
    rule.setContent {
      MaterialTheme {
        NarrationBar(
          state =
            NarrationUiState(
              bookId = "b",
              snapshot = NarrationSnapshot(error = NarrationError.MissingPack(MissingPackKind.TRANSLATION, AppLanguages.OTTOMAN)),
            ),
          chip = null,
          canReadFromSelection = false,
          chaptersAvailable = false,
          autoPageTurn = false,
          onAutoPageTurn = {},
          onPlayPause = {},
          onPreviousSentence = {},
          onNextSentence = {},
          onPreviousPage = {},
          onNextPage = {},
          onSpeed = {},
          onVoiceMenu = {},
          onSleep = {},
          onChip = {},
          onReadFromSelection = {},
          errorActions = NarrationErrorActions(onChooseLanguage = { choices++ }),
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.pane_ottoman_translation_unavailable)).assertIsDisplayed()
    rule.onNodeWithTag("narration-download-pack").assertDoesNotExist()
    rule.onNodeWithTag("narration-choose-language").performClick()
    assertEquals(1, choices)
  }
}
