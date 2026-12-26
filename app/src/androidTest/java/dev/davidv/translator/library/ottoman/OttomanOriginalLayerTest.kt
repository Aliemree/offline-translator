package dev.davidv.translator.library.ottoman

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.reader.OttomanReadingActions
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.text.WordLevelSpan
import dev.davidv.translator.library.translate.OtaPageInfo
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.QuoteKind
import java.util.Locale

/**
 * The Ottoman original layer of the pane at the Compose level: sentences cut from synthetic page
 * text through the same segmenter and word-mark mapping the reader uses, drawn right to left with
 * marks and notes. [OttomanReadingEndToEndTest] covers the path from PDF to pane.
 */
@RunWith(AndroidJUnit4::class)
class OttomanOriginalLayerTest {
  @get:Rule
  val rule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun line(
    text: String,
    row: Int,
  ): TextLine {
    val width = text.length * 6f
    val x0 = text.indices.map { 500f - (it + 1) * 6f }
    val top = 72f + row * 20f
    return TextLine(text, PdfRect(500f - width, top, 500f, top + 12f), 10f, top + 10f, 0, x0, x0.map { it + 6f })
  }

  /** Pane sentences of a one-paragraph Ottoman page, built as the view model builds them. */
  private fun sentences(
    lines: List<String>,
    origin: PageOrigin,
    levels: List<WordLevelSpan>? = null,
    quote: (String) -> QuoteKind = { QuoteKind.NONE },
  ): List<PaneSegment> {
    val page = PageText(0, origin, lines.mapIndexed { row, text -> line(text, row) }, emptyList(), wordLevels = levels)
    val window = listOf(page)
    return Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true).map { segment ->
      PaneSegment(
        segment.id,
        segment.text,
        null,
        segment.paragraphIndex,
        segment.pageSpans,
        ota = OttomanSegmentView.of(segment, window, quote(segment.text)),
      )
    }
  }

  private fun show(
    state: PaneState,
    showOttomanNote: Boolean = false,
    onDismissNote: () -> Unit = {},
    onUseTextLayer: () -> Unit = {},
    notesFolded: Boolean = false,
    onNotesFolded: (Boolean) -> Unit = {},
  ) {
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = state,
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
          showOttomanNote = showOttomanNote,
          onDismissOttomanNote = onDismissNote,
          pairs = false,
          onUseTextLayer = onUseTextLayer,
          otaActions = OttomanReadingActions(onNotesFolded = onNotesFolded),
          otaNotesFolded = notesFolded,
        )
      }
    }
  }

  private fun textLayout(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results.single()
  }

  private fun spoken(tag: String): String =
    rule
      .onNodeWithTag(tag, useUnmergedTree = true)
      .fetchSemanticsNode()
      .config
      .getOrNull(SemanticsProperties.ContentDescription)
      ?.joinToString(" ")
      .orEmpty()

  private fun ready(
    segments: List<PaneSegment>,
    ota: OtaPageInfo,
  ) = PaneState.Ready(0, segments, translating = false, ocrQualityLow = false, ota = ota)

  @Test
  fun typesetSentenceIsDrawnRightToLeft() {
    val segments = sentences(listOf("بو کتاب غایت گوزلدر. هر کس اوقویه بیلیر."), PageOrigin.TEXT)
    show(ready(segments, OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false)))

    val first = "pane-source-${segments.first().id}"
    rule.onNodeWithTag(first, useUnmergedTree = true).assertIsDisplayed()
    val layout = textLayout(first)
    assertEquals("بو کتاب غایت گوزلدر.", layout.layoutInput.text.text)
    assertEquals(ResolvedTextDirection.Rtl, layout.getParagraphDirection(0))
    // Right aligned: the line ends at the right edge of the text box.
    assertTrue(layout.size.width - layout.getLineRight(0) <= 1f)
    rule.onNodeWithTag("pane-ota-summary").assertDoesNotExist()
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()
  }

  @Test
  fun gateNoteAsksBeforeUsingTheLayer() {
    var used = 0
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.OCR)
    show(ready(segments, OtaPageInfo(recognized = true, checkWords = 0, gateRejected = true)), onUseTextLayer = { used++ })

    rule.onNodeWithTag("pane-ota-gate").assertIsDisplayed()
    rule
      .onNodeWithTag("pane-use-text-layer")
      .assertIsDisplayed()
      .assertHeightIsAtLeast(48.dp)
      .assertWidthIsAtLeast(48.dp)
      .performClick()
    // The choice covers the whole book, so it waits for the dialog.
    assertEquals(0, used)
    rule.onNodeWithTag("pane-use-text-layer-cancel").performClick()
    rule.onNodeWithTag("pane-use-text-layer-dialog").assertDoesNotExist()
    assertEquals(0, used)
    rule.onNodeWithTag("pane-use-text-layer").performClick()
    rule.onNodeWithText(context.getString(R.string.ota_use_text_layer_message)).assertIsDisplayed()
    rule.onNodeWithTag("pane-use-text-layer-confirm").assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, used)
    // A recognized page without marked words says it was read automatically.
    rule.onNodeWithTag("pane-ota-summary").assertTextEquals(context.getString(R.string.ota_auto_note))
  }

  @Test
  fun markedWordsCarrySymbolsAndLabels() {
    val levels =
      listOf(
        WordLevelSpan(0, 0, 2, "OK"),
        WordLevelSpan(0, 3, 7, "CHECK"),
        WordLevelSpan(0, 8, 12, "UNREADABLE"),
        WordLevelSpan(0, 13, 20, "OK"),
      )
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.OCR, levels)
    show(ready(segments, OtaPageInfo(recognized = true, checkWords = 2, gateRejected = false)))

    val tag = "pane-source-${segments.single().id}"
    // Each marked word is followed by its symbol, so color is not the only sign.
    assertEquals("بو کتاب? غایت! گوزلدر.", textLayout(tag).layoutInput.text.text)
    val check = context.getString(R.string.ota_mark_check)
    val unreadable = context.getString(R.string.ota_mark_unreadable)
    assertEquals("بو کتاب ($check) غایت ($unreadable) گوزلدر.", spoken(tag))
    rule.onNodeWithTag("pane-ota-summary").assertTextEquals(context.resources.getQuantityString(R.plurals.ota_summary_checks, 2, 2))
    // A page the strip path read carries no machine-reading note.
    rule.onNodeWithTag("pane-ota-machine-read").assertDoesNotExist()
  }

  @Test
  fun aKrakenPageTellsTheReaderToCheckEvenUnmarkedWords() {
    val levels = listOf(WordLevelSpan(0, 0, 2, "OK"), WordLevelSpan(0, 3, 7, "OK"), WordLevelSpan(0, 8, 15, "OK"))
    val segments = sentences(listOf("بو کتاب گوزلدر."), PageOrigin.OCR, levels)
    show(ready(segments, OtaPageInfo(recognized = true, checkWords = 0, gateRejected = false, machineRead = true)))

    rule.onNodeWithTag("pane-ota-machine-read").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.ota_machine_read_note)).assertIsDisplayed()
    // The page summary still counts the marked words beside the note.
    rule.onNodeWithTag("pane-ota-summary").assertTextEquals(context.getString(R.string.ota_auto_note))
  }

  @Test
  fun aPageReadWithoutTheOttomanRecognizerSaysItsQualityIsLow() {
    val segments = sentences(listOf("بو کتاب گوزلدر."), PageOrigin.OCR)
    show(ready(segments, OtaPageInfo(recognized = true, checkWords = 0, gateRejected = false, fallbackRecognizer = true)))

    rule.onNodeWithTag("pane-ota-fallback-recognizer").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.ota_fallback_recognizer_note)).assertIsDisplayed()
    rule.onAllNodesWithTag("pane-ota-machine-read").assertCountEquals(0)
  }

  @Test
  fun foldedNotesTakeOneRowThatOpensThem() {
    val segments = sentences(listOf("بو کتاب گوزلدر."), PageOrigin.OCR)
    val info = OtaPageInfo(recognized = true, checkWords = 0, gateRejected = true, machineRead = true)
    val folds = mutableListOf<Boolean>()
    show(ready(segments, info), notesFolded = true, onNotesFolded = { folds += it })

    val count = context.resources.getQuantityString(R.plurals.ota_notes_count, 2, 2)
    rule.onNodeWithTag("pane-ota-notes-toggle").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    rule.onNodeWithText(count).assertIsDisplayed()
    rule.onAllNodesWithTag("pane-ota-gate").assertCountEquals(0)
    rule.onAllNodesWithTag("pane-ota-machine-read").assertCountEquals(0)
    // The summary line stays in view, so the page still says it was read automatically.
    rule.onNodeWithTag("pane-ota-summary").assertIsDisplayed()
    rule.onNodeWithTag("pane-segment-${segments[0].id}").assertIsDisplayed()

    rule.onNodeWithTag("pane-ota-notes-toggle").performClick()
    assertEquals(listOf(false), folds)
  }

  @Test
  fun quotationIsLabelled() {
    val segments =
      sentences(listOf("الحمد لله رب العالمین. بو کتاب گوزلدر."), PageOrigin.TEXT) { text ->
        if (text.startsWith("الحمد")) QuoteKind.ARABIC else QuoteKind.NONE
      }
    show(ready(segments, OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false)))

    rule.onNodeWithTag("pane-segment-${segments[0].id}").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.ota_quote_arabic_plain)).assertIsDisplayed()
    // Only the quotation carries the note.
    rule.onAllNodesWithText(context.getString(R.string.ota_quote_arabic_plain)).assertCountEquals(1)
  }

  @Test
  fun keptLayerSaysSoAndOffersReadingFromTheImage() {
    var undone = 0
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.TEXT)
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = ready(segments, OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, layerKept = true)),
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
          pairs = false,
          onReadFromImage = { undone++ },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.ota_layer_kept_note)).assertIsDisplayed()
    rule.onNodeWithTag("pane-ota-gate").assertDoesNotExist()
    rule.onNodeWithTag("pane-read-from-image").assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, undone)
  }

  @Test
  fun rejectedLayerShownWithoutTheBooksChoiceIsCalledUnreliable() {
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.TEXT)
    show(ready(segments, OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, layerUntrusted = true)))

    rule.onNodeWithText(context.getString(R.string.ota_layer_untrusted_note)).assertIsDisplayed()
    rule.onNodeWithTag("pane-read-from-image").assertDoesNotExist()
    rule.onNodeWithTag("pane-use-text-layer").assertDoesNotExist()
  }

  @Test
  fun pageRecognizedOnRequestOffersItsLayerBack() {
    var back = 0
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.OCR)
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = ready(segments, OtaPageInfo(recognized = true, checkWords = 0, gateRejected = false, readOnRequest = true)),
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
          pairs = false,
          onReadFromLayer = { back++ },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.ota_read_on_request_note)).assertIsDisplayed()
    rule.onNodeWithTag("pane-read-from-layer").assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, back)
  }

  @Test
  fun detectedNoteShownOnce() {
    var noteShown by mutableStateOf(true)
    val segments = sentences(listOf("بو کتاب غایت گوزلدر."), PageOrigin.TEXT)
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = ready(segments, OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false)),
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
          showOttomanNote = noteShown,
          onDismissOttomanNote = { noteShown = false },
          pairs = false,
        )
      }
    }

    rule.onNodeWithTag("pane-ota-note").assertIsDisplayed()
    rule.onNodeWithTag("pane-ota-note-dismiss").performClick()
    rule.onNodeWithTag("pane-ota-note").assertDoesNotExist()
    rule.onNodeWithTag("pane-source-${segments.single().id}", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun largeFontNoClipping() {
    val long = "بو کتاب غایت گوزلدر و هر کس اونی اوقویه بیلیر و اوقودقجه داها چوق سور و آکلار."
    val levels = listOf(WordLevelSpan(0, 3, 7, "CHECK"))
    val segments = sentences(listOf(long), PageOrigin.OCR, levels)
    rule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        MaterialTheme {
          Box(Modifier.size(width = 320.dp, height = 640.dp)) {
            TranslationPane(
              state = ready(segments, OtaPageInfo(recognized = true, checkWords = 1, gateRejected = true)),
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
              pairs = false,
            )
          }
        }
      }
    }

    rule
      .onNodeWithTag("pane-use-text-layer")
      .assertIsDisplayed()
      .assertHeightIsAtLeast(48.dp)
    val tag = "pane-source-${segments.single().id}"
    rule.onNodeWithTag(tag, useUnmergedTree = true).performScrollTo()
    val layout = textLayout(tag)
    assertFalse(layout.didOverflowHeight)
    assertFalse(layout.didOverflowWidth)
    assertTrue(layout.lineCount > 1)
    // Every line fits the width of the text box.
    for (i in 0 until layout.lineCount) {
      assertTrue(layout.getLineLeft(i) >= -1f && layout.getLineRight(i) <= layout.size.width + 1f)
    }
  }
}
