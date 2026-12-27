package dev.davidv.translator.library.ottoman

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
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
import dev.davidv.translator.library.translate.OtaPageInfo
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.ui.screens.formatMegabytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.OtaCandidate
import uniffi.bindings.OtaEngine
import uniffi.bindings.OtaLevel
import uniffi.bindings.OtaSentence
import uniffi.bindings.OtaSource
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.TextRange
import uniffi.bindings.WordLevel
import java.util.Locale

/**
 * The Latin layer of the pane at the Compose level: the layer selector, the guess and check marks
 * with their spoken labels, the reading correction sheet, the dictionary pack card and the
 * "not a quotation" choice. The readings are given, as the engine would make them.
 */
@RunWith(AndroidJUnit4::class)
class OttomanLatinLayerTest {
  @get:Rule
  val rule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  private fun line(text: String): TextLine {
    val x0 = text.indices.map { 500f - (it + 1) * 6f }
    return TextLine(text, PdfRect(500f - text.length * 6f, 72f, 500f, 84f), 10f, 82f, 0, x0, x0.map { it + 6f })
  }

  private fun token(
    index: Int,
    start: Int,
    end: Int,
    form: String,
    level: OtaLevel,
    options: List<String>,
  ) = OtaToken(
    index.toUInt(),
    start.toUInt(),
    end.toUInt(),
    form,
    options.map { OtaCandidate(it, 0.5f, null, emptyList(), null) },
    0u,
    OtaSource.RULE,
    level,
    WordLevel.OK,
  )

  // "بو کتاب گوزلدر." read as "Bu kitâb güzeldir." — bu OK, kitâb CHECK, güzeldir GUESS.
  private fun sentence(quote: QuoteKind): OtaSentence =
    OtaSentence(
      tokens =
        listOf(
          token(0, 0, 2, "بو", OtaLevel.OK, listOf("bu")),
          token(1, 3, 7, "کتاب", OtaLevel.CHECK, listOf("kitâb", "kütüb")),
          token(2, 8, 14, "گوزلدر", OtaLevel.GUESS, listOf("güzeldir", "gözledir")),
        ),
      latin = "Bu kitâb güzeldir.",
      latinRanges = listOf(TextRange(0u, 0u, 2u), TextRange(1u, 3u, 8u), TextRange(2u, 9u, 17u)),
      modern = "Bu kitap güzeldir.",
      modernRanges = emptyList(),
      modernReplaced = emptyList(),
      quote = quote,
    )

  private fun segments(quote: QuoteKind = QuoteKind.NONE): List<PaneSegment> {
    val page = PageText(0, PageOrigin.OCR, listOf(line("بو کتاب گوزلدر.")), emptyList())
    val window = listOf(page)
    return Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true).map { segment ->
      val view = OttomanSegmentView.of(segment, window, quote).copy(layers = sentence(quote))
      PaneSegment(segment.id, segment.text, null, segment.paragraphIndex, segment.pageSpans, ota = view)
    }
  }

  private fun ready(
    quote: QuoteKind = QuoteKind.NONE,
    lexicon: LexiconState = LexiconState.INSTALLED,
    released: Boolean = false,
  ) = PaneState.Ready(
    0,
    segments(quote),
    translating = false,
    ocrQualityLow = false,
    ota =
      OtaPageInfo(
        recognized = false,
        checkWords = 0,
        gateRejected = false,
        lexicon = lexicon,
        lexiconReleased = released,
        guessWords = 1,
      ),
  )

  private var layer by mutableStateOf(OtaLayer.LATN)

  private fun show(
    state: PaneState,
    actions: OttomanReadingActions = OttomanReadingActions(onSelectLayer = { layer = it }),
  ) {
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = state,
          panePage = 0,
          readerPage = 0,
          pageCount = 1,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          pairs = true,
          otaLayer = layer,
          otaActions = actions,
        )
      }
    }
  }

  private fun id() = segments().single().id

  private fun textLayout(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results.single()
  }

  /** Taps the middle of character [char] of the Latin text. */
  private fun tapLatin(char: Int) {
    val tag = "pane-latin-${id()}"
    val box = textLayout(tag).getBoundingBox(char)
    rule.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { click(Offset(box.center.x, box.center.y)) }
  }

  /** Taps word [char] of the Latin text, then "Correct the reading" on its meaning card. */
  private fun correctLatin(char: Int) {
    tapLatin(char)
    rule.onNodeWithTag("ota-card-fix").performClick()
  }

  /** The pane text of the shown layer: the Latin and modern layers have their own tags. */
  private fun shownText(target: OtaLayer): String? {
    val tag = if (target == OtaLayer.MODERN) "pane-modern-${id()}" else "pane-latin-${id()}"
    return rule
      .onNodeWithTag(tag, useUnmergedTree = true)
      .fetchSemanticsNode()
      .config
      .getOrNull(SemanticsProperties.Text)
      ?.joinToString("") { it.text }
  }

  @Test
  fun layerSelectorSwitchesBetweenTheGivenLayers() {
    show(ready())
    rule.onNodeWithTag("pane-latin-${id()}", useUnmergedTree = true).assertIsDisplayed()
    for (name in OtaLayer.entries) rule.onNodeWithTag("ota-layer-${name.name}").assertHeightIsAtLeast(48.dp)
    val spoken =
      rule.onNodeWithTag("ota-layer-LATN").fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
    assertEquals(context.getString(R.string.ota_layer_a11y, context.getString(R.string.ota_layer_latin), 2), spoken)

    // The tap reaches the selector's action ...
    rule.onNodeWithTag("ota-layer-MODERN").performClick()
    assertEquals(OtaLayer.MODERN, layer)
    // ... and every switch draws the layer the page already carries: the pane state is the same
    // object throughout, so nothing is read again (the view model side counts engine calls in
    // BookTextViewModelTest).
    for (target in listOf(OtaLayer.LATN, OtaLayer.MODERN, OtaLayer.LATN)) {
      rule.runOnUiThread { layer = target }
      rule.waitForIdle()
      val want = if (target == OtaLayer.MODERN) "Bu kitap güzeldir." else "Bu kitâb güzeldir?."
      assertEquals(want, shownText(target))
    }

    rule.onNodeWithTag("ota-layer-ORIG").performClick()
    rule.onAllNodesWithTag("pane-latin-${id()}", useUnmergedTree = true).assertCountEquals(0)
    rule.onNodeWithTag("pane-source-${id()}", useUnmergedTree = true).assertIsDisplayed()
  }

  /**
   * A page already read shows another layer within 100 ms on a phone or tablet. Each switch is
   * timed from the state change to the drawn frame on the test clock; the median of five switches
   * is the switch time, so one delayed frame does not stand for the pane's own work. An emulator
   * shares its host's CPU, so its frame times say nothing about a device and the bound is not
   * checked there.
   */
  @Test
  fun layerSwitchTakesAtMost100msOnADevice() {
    assumeFalse("timing bound holds for physical devices only", onEmulator())
    show(ready())
    rule.onNodeWithTag("pane-latin-${id()}", useUnmergedTree = true).assertIsDisplayed()
    val times = ArrayList<Long>()
    rule.mainClock.autoAdvance = false
    for (target in listOf(OtaLayer.MODERN, OtaLayer.LATN, OtaLayer.MODERN, OtaLayer.LATN, OtaLayer.MODERN)) {
      val start = SystemClock.elapsedRealtime()
      rule.runOnUiThread { layer = target }
      rule.mainClock.advanceTimeByFrame()
      times += SystemClock.elapsedRealtime() - start
    }
    rule.mainClock.autoAdvance = true
    rule.onNodeWithTag("pane-modern-${id()}", useUnmergedTree = true).assertIsDisplayed()
    val median = times.sorted()[times.size / 2]
    Log.i("OttomanLatinLayerTest", "layer switch times $times ms, median $median ms")
    assertTrue("layer switch median $median ms ($times)", median <= SWITCH_LIMIT_MS)
  }

  @Test
  fun guessAndCheckMarksHaveIconsAndLabels() {
    show(ready())
    val tag = "pane-latin-${id()}"
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val text = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
    // The guessed word carries a raised "?"; the word to check carries no symbol in its text.
    assertEquals("Bu kitâb güzeldir?.", text)
    val spoken = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ").orEmpty()
    val check = context.getString(R.string.ota_mark_check)
    val guess = context.getString(R.string.ota_mark_guess)
    assertEquals("Bu kitâb ($check) güzeldir ($guess).", spoken)
  }

  @Test
  fun tapOpensMeaningCardWhoseReadingSheetSavesEverywhereOrHere() {
    val saved = ArrayList<List<Any>>()
    show(ready(), OttomanReadingActions(onSaveReading = { id, token, text, everywhere -> saved += listOf(id, token, text, everywhere) }))
    // "kitâb" starts at character 3.
    tapLatin(4)
    rule.onNodeWithTag("ota-meaning-card").assertIsDisplayed()
    rule.onNodeWithTag("ota-card-fix").performClick()
    rule.onNodeWithTag("ota-fix-sheet").assertIsDisplayed()
    rule.onNodeWithTag("ota-fix-option-1").performClick()
    rule.onNodeWithTag("ota-fix-everywhere").performClick()
    rule.onNodeWithTag("ota-fix-save").performScrollTo().performClick()

    rule.waitForIdle()
    assertEquals(listOf(listOf<Any>(id(), 1, "kütüb", true)), saved)
    // The second tap lands on the text only once the first sheet has closed.
    rule.waitUntil(SHEET_TIMEOUT_MS) { rule.onAllNodesWithTag("ota-fix-sheet").fetchSemanticsNodes().isEmpty() }

    correctLatin(10)
    rule.onNodeWithTag("ota-fix-sheet").assertIsDisplayed()
    rule.onNodeWithTag("ota-fix-field").performTextReplacement("güzeldir")
    rule.onNodeWithTag("ota-fix-save").performScrollTo().performClick()
    rule.waitUntil(SHEET_TIMEOUT_MS) { saved.size == 2 }
    assertEquals(listOf<Any>(id(), 2, "güzeldir", false), saved.last())
  }

  @Test
  fun sheetStartsFromTheReadingNotTheSentenceCapital() {
    show(ready())
    // "Bu" opens the sentence; the field holds the word as read, "bu", so "Everywhere" does not
    // carry the capital into other sentences.
    correctLatin(0)
    val field =
      rule.onNodeWithTag("ota-fix-field").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
    assertEquals("bu", field)
  }

  @Test
  fun packCardShowsSizeBeforeDownload() {
    show(ready(lexicon = LexiconState.MISSING, released = true))
    val size = formatMegabytes(OttomanPacks.LEX_SIZE_BYTES)
    val text =
      rule
        .onNodeWithTag("ota-pack-card-text", useUnmergedTree = true)
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }
    assertEquals(context.getString(R.string.ota_need_lexicon, size), text)
    rule.onNodeWithTag("ota-pack-download").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun pendingPackOffersNoDownloadAndSaysTheQualityIsLow() {
    show(ready(lexicon = LexiconState.MISSING, released = false))
    rule.onNodeWithTag("ota-pack-pending", useUnmergedTree = true).assertIsDisplayed()
    rule.onAllNodesWithTag("ota-pack-download").assertCountEquals(0)
    // The Latin text is still there, read by the spelling rules.
    rule.onNodeWithTag("pane-latin-${id()}", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun quoteLongPressTranscribes() {
    val notQuote = ArrayList<String>()
    show(ready(quote = QuoteKind.ARABIC), OttomanReadingActions(onNotQuote = { notQuote += it }))
    rule.onNodeWithTag("pane-segment-${id()}").performTouchInput { longClick() }
    rule.onNodeWithTag("pane-not-quote").performClick()
    rule.waitForIdle()
    assertEquals(listOf(id()), notQuote)
  }

  @Test
  fun packDeletedWhileOpenFallsBackToPackCard() {
    var state by mutableStateOf<PaneState>(ready(lexicon = LexiconState.INSTALLED))
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = state,
          panePage = 0,
          readerPage = 0,
          pageCount = 1,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          pairs = true,
          otaLayer = layer,
          otaActions = OttomanReadingActions(onSelectLayer = { layer = it }),
        )
      }
    }
    rule.onAllNodesWithTag("ota-pack-card-text", useUnmergedTree = true).assertCountEquals(0)

    // The pack is deleted while the book is open: the page is read again by the rules.
    rule.runOnIdle { state = ready(lexicon = LexiconState.MISSING, released = false) }

    rule.onNodeWithTag("ota-pack-pending", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithTag("pane-latin-${id()}", useUnmergedTree = true).assertIsDisplayed()
    // The original layer goes on working without the pack.
    rule.onNodeWithTag("ota-layer-ORIG").performClick()
    rule.onNodeWithTag("pane-source-${id()}", useUnmergedTree = true).assertIsDisplayed()
    rule.onAllNodesWithTag("ota-pack-pending", useUnmergedTree = true).assertCountEquals(0)
  }

  @Test
  fun rulesOnlyEngineReadsThePageWithoutAPack() {
    // The native engine of the APK, without a lexicon pack: the built-in list reads the common
    // words ("bu", "ve", "olmak"), the sentence starts with a capital and no word comes back empty.
    val engine = OtaEngine.rulesOnly()
    val sentence = engine.sentence("بو کتاب و اولمق", emptyList(), emptyList(), false)
    val words = sentence.tokens.filter { it.source != OtaSource.PUNCT }
    assertEquals(listOf("bu", "ve", "olmak"), listOf(words[0], words[2], words[3]).map { it.latin[it.chosen.toInt()].text })
    assertTrue(words.all { it.latin.isNotEmpty() })
    assertTrue(sentence.latin, sentence.latin.startsWith("Bu "))
    assertEquals("", engine.lexiconVersion())

    val page = PageText(0, PageOrigin.OCR, listOf(line("بو کتاب و اولمق.")), emptyList())
    val window = listOf(page)
    val segments =
      Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true).map { segment ->
        val view = OttomanSegmentView.of(segment, window, QuoteKind.NONE)
        val read = engine.sentence(segment.text, emptyList(), emptyList(), false)
        PaneSegment(segment.id, segment.text, null, segment.paragraphIndex, segment.pageSpans, ota = view.copy(layers = read))
      }
    show(
      PaneState.Ready(
        0,
        segments,
        translating = false,
        ocrQualityLow = false,
        ota = OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, lexicon = LexiconState.MISSING),
      ),
    )
    val tag = "pane-latin-${segments.single().id}"
    val text =
      rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString("") {
        it.text
      }
    assertTrue(text, text.orEmpty().startsWith("Bu "))
  }

  private companion object {
    const val SWITCH_LIMIT_MS = 100L
    const val SHEET_TIMEOUT_MS = 5_000L

    /** The Android emulator (ranchu/goldfish kernels, generic SDK builds). */
    fun onEmulator(): Boolean =
      Build.HARDWARE in setOf("ranchu", "goldfish") ||
        Build.FINGERPRINT.startsWith("generic") ||
        Build.FINGERPRINT.contains("emulator") ||
        Build.PRODUCT.startsWith("sdk")
  }
}
