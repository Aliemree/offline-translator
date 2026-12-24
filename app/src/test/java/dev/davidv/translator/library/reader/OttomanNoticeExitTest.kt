package dev.davidv.translator.library.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.PaneState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The "no Ottoman translation" notice always leads forward: it reads the book untranslated, and
 * the language choice it offers picks Ottoman untranslated, so neither path returns to the notice.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OttomanNoticeExitTest {
  @get:Rule
  val rule = createComposeRule()

  @Test
  fun ottomanNoticeOffersReadingWithoutTranslation() {
    var untranslated = 0
    var choices = 0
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
          onChooseLanguage = { choices++ },
          onReadWithoutTranslation = { untranslated++ },
        )
      }
    }

    rule.onNodeWithTag("pane-ottoman-translation").assertIsDisplayed()
    rule.onNodeWithTag("pane-read-untranslated").assertIsDisplayed().performClick()
    assertEquals(1, untranslated)
    assertEquals(0, choices)
  }

  @Test
  fun choosingOttomanReadsTheBookUntranslated() {
    val choices = mutableListOf<Pair<String, Boolean>>()
    rule.setContent {
      MaterialTheme {
        BookLanguageDialog(
          languages = emptyList(),
          onChoose = { code, translate -> choices += code to translate },
          onDismiss = {},
          currentLanguage = AppLanguages.OTTOMAN,
          currentTranslate = true,
        )
      }
    }

    rule.onNodeWithTag("source-language-${AppLanguages.OTTOMAN}").performClick()
    assertEquals(listOf(AppLanguages.OTTOMAN to false), choices)
  }
}
