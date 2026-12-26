package dev.davidv.translator.library.ottoman

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.OtaFixEntity
import dev.davidv.translator.library.ottoman.ui.CLOSED_CLASS_SOURCE
import dev.davidv.translator.library.ottoman.ui.MeaningCard
import dev.davidv.translator.library.ottoman.ui.OtaHighlightedText
import dev.davidv.translator.library.ottoman.ui.OttomanSettingsSection
import dev.davidv.translator.library.ottoman.ui.StackedLayersView
import dev.davidv.translator.library.reader.OttomanReadingActions
import dev.davidv.translator.library.reader.PdfRect
import dev.davidv.translator.library.reader.TranslationPane
import dev.davidv.translator.library.reader.splitsSideBySide
import dev.davidv.translator.library.text.PageOrigin
import dev.davidv.translator.library.text.PageText
import dev.davidv.translator.library.text.Segmenter
import dev.davidv.translator.library.text.TextLine
import dev.davidv.translator.library.translate.OtaPageInfo
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.LexEntryView
import uniffi.bindings.Origin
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

/** The narrowest pane the tests lay out: a phone held upright. */
private const val MIN_PANE_WIDTH_DP = 360f

/**
 * The present-day layer, the meaning card, the stacked view and Settings > Ottoman Turkish at the
 * Compose level. The readings and dictionary records are given, as the engine would make them.
 */
@RunWith(AndroidJUnit4::class)
class OttomanModernLayerTest {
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
    reading: String,
  ) = OtaToken(
    index.toUInt(),
    start.toUInt(),
    end.toUInt(),
    form,
    listOf(OtaCandidate(reading, 0.9f, null, emptyList(), null)),
    0u,
    OtaSource.LEXICON,
    OtaLevel.OK,
    WordLevel.OK,
  )

  // "بو کتاب گوزلدر." read as "Bu kitâb güzeldir." and simplified to "Bu kitap güzeldir.": only
  // kitâb → kitap is a replacement.
  private val sentence =
    OtaSentence(
      tokens =
        listOf(
          token(0, 0, 2, "بو", "bu"),
          token(1, 3, 7, "کتاب", "kitâb"),
          token(2, 8, 14, "گوزلدر", "güzeldir"),
        ),
      latin = "Bu kitâb güzeldir.",
      latinRanges = listOf(TextRange(0u, 0u, 2u), TextRange(1u, 3u, 8u), TextRange(2u, 9u, 17u)),
      modern = "Bu kitap güzeldir.",
      modernRanges = listOf(TextRange(0u, 0u, 2u), TextRange(1u, 3u, 8u), TextRange(2u, 9u, 17u)),
      modernReplaced = listOf(1u),
      quote = QuoteKind.NONE,
    )

  private fun segments(): List<PaneSegment> {
    val page = PageText(0, PageOrigin.OCR, listOf(line("بو کتاب گوزلدر.")), emptyList())
    val window = listOf(page)
    return Segmenter.paneSegments(window, 0, Locale.forLanguageTag("ota"), keepSources = true).map { segment ->
      val view = OttomanSegmentView.of(segment, window, QuoteKind.NONE).copy(layers = sentence)
      PaneSegment(segment.id, segment.text, null, segment.paragraphIndex, segment.pageSpans, ota = view)
    }
  }

  private fun id() = segments().single().id

  private fun ready() =
    PaneState.Ready(
      0,
      segments(),
      translating = false,
      ocrQualityLow = false,
      ota = OtaPageInfo(recognized = false, checkWords = 0, gateRejected = false, lexicon = LexiconState.INSTALLED),
    )

  private val kitab =
    LexEntryView(listOf("kitâb"), listOf("kitap"), Origin.AR, "Yazılı kâğıtların ciltlenmiş bütünü.", listOf("Vikisözlük"), false)
  private val kitabFa = LexEntryView(listOf("kitâb"), listOf("kitap"), Origin.FA, "", listOf("Redhouse (1890)"), true)

  private var layer by mutableStateOf(OtaLayer.MODERN)
  private var stacked by mutableStateOf(false)

  private fun showPane(
    actions: OttomanReadingActions,
    fontScale: Float = 1f,
    widthDp: Int? = null,
  ) {
    rule.setContent {
      // The pane is laid out at least phone-wide ([MIN_PANE_WIDTH_DP]) and at [widthDp] when given,
      // also on a display narrower than that: the density is lowered until that width fits, so the
      // layout under test does not depend on the test device's width.
      BoxWithConstraints {
        val device = LocalDensity.current.density
        val pane = widthDp?.toFloat() ?: maxOf(MIN_PANE_WIDTH_DP, constraints.maxWidth / device)
        val density = minOf(device, constraints.maxWidth / pane)
        CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
          MaterialTheme {
            Box(if (widthDp != null) Modifier.width(widthDp.dp) else Modifier) {
              TranslationPane(
                state = ready(),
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
                pairs = false,
                otaLayer = layer,
                otaActions = actions,
                otaStacked = stacked,
              )
            }
          }
        }
      }
    }
  }

  private fun textLayout(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results.single()
  }

  /** Taps the middle of character [char] of the text tagged [tag]. */
  private fun tapChar(
    tag: String,
    char: Int,
  ) {
    val box = textLayout(tag).getBoundingBox(char)
    rule.onNodeWithTag(tag, useUnmergedTree = true).performTouchInput { click(Offset(box.center.x, box.center.y)) }
  }

  private fun SemanticsNodeInteraction.text(): String? =
    fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }

  private fun highlighted(tag: String): String =
    rule
      .onNodeWithTag(tag, useUnmergedTree = true)
      .fetchSemanticsNode()
      .config
      .getOrNull(OtaHighlightedText) ?: ""

  @Test
  fun modernLayerShowsDraftLabelAndDottedReplacements() {
    showPane(OttomanReadingActions())
    assertEquals(context.getString(R.string.ota_draft_label), rule.onNodeWithTag("ota-draft-label", useUnmergedTree = true).text())
    rule.onNodeWithTag("ota-draft-label", useUnmergedTree = true).assertIsDisplayed()
    val node = rule.onNodeWithTag("pane-modern-${id()}", useUnmergedTree = true).fetchSemanticsNode().config
    // The screen reader reads the text itself with its Turkish locale span, not a plain description
    // that would be read with the app's voice; the number of simplified words follows as the state.
    assertEquals(null, node.getOrNull(SemanticsProperties.ContentDescription))
    val spoken = node.getOrNull(SemanticsProperties.Text)!!.single()
    assertEquals("Bu kitap güzeldir.", spoken.text)
    assertTrue(spoken.spanStyles.any { it.item.localeList == LocaleList("tr") && it.start == 0 && it.end == spoken.length })
    assertEquals(
      context.resources.getQuantityString(R.plurals.ota_mark_simplified_count, 1, 1),
      node.getOrNull(SemanticsProperties.StateDescription),
    )
  }

  @Test
  fun closedClassSourceNameIsTheEnginesName() {
    // The card names the built-in list by comparing against this constant; the engine must give
    // the same name, or the card shows the raw English source name.
    val got = OtaEngine.rulesOnly().lookup("و")
    assertEquals(CLOSED_CLASS_SOURCE, got.first().sources.first())
  }

  @Test
  fun meaningCardShowsSourceAndMissing() {
    var meaning by mutableStateOf<OtaMeaning>(OtaMeaning.Found(listOf(kitab, kitabFa), readAs = null))
    var getPack = 0
    rule.setContent {
      MaterialTheme {
        MeaningCard(
          "kitâb",
          "کتاب",
          meaning,
          onFixReading = {},
          onChangeModern = {},
          onDismiss = {},
          onGetPack = { getPack++ },
        )
      }
    }
    val origin = context.getString(R.string.ota_origin_ar) + " + " + context.getString(R.string.ota_origin_fa)
    assertEquals(
      context.getString(R.string.ota_card_origin) + ": " + origin,
      rule.onNodeWithTag("ota-card-origin", useUnmergedTree = true).text(),
    )
    assertEquals(
      context.getString(R.string.ota_card_source) + ": Vikisözlük, Redhouse (1890)",
      rule.onNodeWithTag("ota-card-source", useUnmergedTree = true).text(),
    )
    assertEquals(
      context.getString(R.string.ota_card_modern) + ": kitap",
      rule.onNodeWithTag("ota-card-modern", useUnmergedTree = true).text(),
    )
    rule.onNodeWithTag("ota-card-unverified", useUnmergedTree = true).assertExists()
    rule.onAllNodesWithTag("ota-card-missing", useUnmergedTree = true).assertCountEquals(0)
    rule.onAllNodesWithTag("ota-card-read-as", useUnmergedTree = true).assertCountEquals(0)

    // A suffixed word shows the record its reading used and the stem it was read by; the
    // closed-class list is named for the reader, not by its file.
    meaning = OtaMeaning.Found(listOf(kitab.copy(sources = listOf(CLOSED_CLASS_SOURCE))), readAs = "kitâb")
    rule.waitForIdle()
    assertEquals(
      context.getString(R.string.ota_card_read_as) + ": kitâb",
      rule.onNodeWithTag("ota-card-read-as", useUnmergedTree = true).text(),
    )
    assertEquals(
      context.getString(R.string.ota_card_source) + ": " + context.getString(R.string.ota_source_closed_class),
      rule.onNodeWithTag("ota-card-source", useUnmergedTree = true).text(),
    )

    // A word of a fixed phrase names the phrase it was read in.
    meaning = OtaMeaning.Found(listOf(kitab), readAs = "binâ'en aleyh", phrase = true)
    rule.waitForIdle()
    assertEquals(
      context.getString(R.string.ota_card_read_in_phrase) + ": binâ'en aleyh",
      rule.onNodeWithTag("ota-card-read-as", useUnmergedTree = true).text(),
    )

    meaning = OtaMeaning.NotFound(packMissing = false)
    rule.waitForIdle()
    assertEquals(context.getString(R.string.ota_card_missing), rule.onNodeWithTag("ota-card-missing", useUnmergedTree = true).text())
    // No meaning, origin or source is shown for a word the dictionary does not have.
    rule.onAllNodesWithTag("ota-card-meaning-0", useUnmergedTree = true).assertCountEquals(0)
    rule.onAllNodesWithTag("ota-card-source", useUnmergedTree = true).assertCountEquals(0)
    rule.onAllNodesWithTag("ota-card-origin", useUnmergedTree = true).assertCountEquals(0)
    rule.onAllNodesWithTag("ota-card-get-pack", useUnmergedTree = true).assertCountEquals(0)
    assertEquals(
      context.getString(R.string.ota_card_latin) + ": kitâb",
      rule.onNodeWithTag("ota-card-latin", useUnmergedTree = true).text(),
    )

    // Without the pack the card says the dictionary is missing, not that the word is.
    meaning = OtaMeaning.NotFound(packMissing = true)
    rule.waitForIdle()
    rule.onAllNodesWithTag("ota-card-missing", useUnmergedTree = true).assertCountEquals(0)
    assertEquals(context.getString(R.string.ota_card_no_pack), rule.onNodeWithTag("ota-card-no-pack", useUnmergedTree = true).text())
    rule.onNodeWithTag("ota-card-get-pack").assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, getPack)

    meaning = OtaMeaning.Failed
    rule.waitForIdle()
    rule.onAllNodesWithTag("ota-card-missing", useUnmergedTree = true).assertCountEquals(0)
    assertEquals(context.getString(R.string.ota_card_failed), rule.onNodeWithTag("ota-card-failed", useUnmergedTree = true).text())
  }

  @Test
  fun stackedViewHighlightsSameTokenInThreeRows() {
    val taps = ArrayList<Pair<String, Int>>()
    val segs = segments()
    val sid = segs.single().id
    rule.setContent { MaterialTheme { StackedLayersView(segs, onWordTap = { s, t -> taps += s to t }) } }
    assertEquals("", highlighted("ota-stacked-latin-$sid"))

    // "kitâb" starts at character 3 of the Latin row.
    tapChar("ota-stacked-latin-$sid", 4)
    rule.waitForIdle()
    assertEquals(listOf(sid to 1), taps)
    assertEquals("کتاب", highlighted("ota-stacked-original-$sid"))
    assertEquals("kitâb", highlighted("ota-stacked-latin-$sid"))
    assertEquals("kitap", highlighted("ota-stacked-modern-$sid"))

    // A tap in the present-day row moves the highlight to that word in all three rows.
    tapChar("ota-stacked-modern-$sid", 11)
    rule.waitForIdle()
    assertEquals(sid to 2, taps.last())
    assertEquals("گوزلدر", highlighted("ota-stacked-original-$sid"))
    assertEquals("güzeldir", highlighted("ota-stacked-latin-$sid"))
    assertEquals("güzeldir", highlighted("ota-stacked-modern-$sid"))
  }

  @Test
  fun stackedToggleSwitchesThePaneToThreeRows() {
    val choices = ArrayList<Boolean>()
    showPane(
      OttomanReadingActions(onStacked = {
        choices += it
        stacked = it
      }),
    )
    rule.onAllNodesWithTag("ota-stacked").assertCountEquals(0)
    rule.onNodeWithTag("ota-stacked-toggle").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
    rule.waitForIdle()
    assertEquals(listOf(true), choices)
    rule.onNodeWithTag("ota-stacked-original-${id()}", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithTag("ota-stacked-latin-${id()}", useUnmergedTree = true).assertIsDisplayed()
    rule.onNodeWithTag("ota-stacked-modern-${id()}", useUnmergedTree = true).assertIsDisplayed()
  }

  @Test
  fun changeModernSavesFix() {
    val saved = ArrayList<List<Any>>()
    val looked = ArrayList<Pair<String, Int>>()
    showPane(
      OttomanReadingActions(
        onSaveModern = { s, t, text, everywhere -> saved += listOf(s, t, text, everywhere) },
        lookup = { s, t ->
          looked += s to t
          OtaMeaning.Found(listOf(kitab), readAs = null)
        },
      ),
    )
    tapChar("pane-modern-${id()}", 4)
    rule.onNodeWithTag("ota-meaning-card").assertIsDisplayed()
    assertEquals(listOf(id() to 1), looked)
    rule.onNodeWithTag("ota-card-change-modern").performClick()
    assertEquals(context.getString(R.string.ota_change_modern), rule.onNodeWithTag("ota-fix-title", useUnmergedTree = true).text())
    // The field starts from the present-day word, and no Latin options are offered for it.
    val field = rule.onNodeWithTag("ota-fix-field").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
    assertEquals("kitap", field)
    rule.onAllNodesWithTag("ota-fix-option-0").assertCountEquals(0)
    rule.onNodeWithTag("ota-fix-field").performTextReplacement("kitaplık")
    // The sheet scrolls; with the keyboard open on a short landscape window its buttons sit below
    // the visible part, where a tap would land on something else.
    rule.onNodeWithTag("ota-fix-everywhere").performScrollTo().performClick()
    rule.onNodeWithTag("ota-fix-save").performScrollTo().performClick()
    rule.waitForIdle()
    assertEquals(listOf(listOf<Any>(id(), 1, "kitaplık", true)), saved)
  }

  @Test
  fun settingsClearDeletesFixes() {
    val db = Room.inMemoryDatabaseBuilder(context, OkumaHaneDatabase::class.java).allowMainThreadQueries().build()
    try {
      val fixes = OttomanFixes(db.otaFixDao(), db.otaUserLexiconDao(), System::currentTimeMillis)
      runBlocking {
        db.bookDao().insert(BookEntity("b", "Kitap", "b.pdf", "sha", 1, 1, 0, null, null))
        db.otaFixDao().insert(
          OtaFixEntity(bookId = "b", pageIndex = 0, charStart = 3, layer = "LATN", source = "کتاب", corrected = "kitab", updatedAt = 1),
        )
        db.otaUserLexiconDao().put("کتاب", "kitab", null, 1)
      }
      val prefs =
        OttomanPreferences(context.getSharedPreferences("ota-settings-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
      val cleared = java.util.concurrent.CountDownLatch(1)
      rule.setContent {
        MaterialTheme {
          // Settings shows the section in a scrolling list; a window held sideways is shorter than it.
          Column(Modifier.verticalScroll(rememberScrollState())) {
            OttomanSettingsSection(prefs, onClearFixes = {
              fixes.clearAll()
              cleared.countDown()
            })
          }
        }
      }

      // The default layer is saved at once; the section says when it applies. The narration layer
      // is saved at once too.
      rule.onNodeWithTag("settings-ota-default-MODERN").performClick()
      assertEquals(OtaLayer.MODERN, prefs.defaultLayer)
      rule.onNodeWithTag("settings-ota-next-open", useUnmergedTree = true).assertExists()
      rule.onNodeWithTag("settings-ota-narration-LATN").performClick()
      assertEquals(OtaLayer.LATN, prefs.narrationLayer)

      // Nothing is deleted before the confirmation.
      rule.onNodeWithTag("settings-ota-clear").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
      assertEquals(1, runBlocking { db.otaFixDao().forBook("b").size })
      rule.onNodeWithTag("settings-ota-clear-confirm").performClick()
      assertTrue(cleared.await(5, java.util.concurrent.TimeUnit.SECONDS))
      assertTrue(runBlocking { db.otaFixDao().forBook("b").isEmpty() })
      assertTrue(runBlocking { fixes.userEntries().isEmpty() })
      rule.waitForIdle()
    } finally {
      db.close()
    }
  }

  @Test
  fun tabletLandscapeSideBySidePhonePortraitStacked() {
    // Tab A9 landscape (≈ 1006 × 600 dp), tablet portrait, phone portrait and phone landscape.
    assertTrue(splitsSideBySide(1006f, 600f))
    assertFalse(splitsSideBySide(600f, 1006f))
    assertFalse(splitsSideBySide(392f, 872f))
    assertTrue(splitsSideBySide(872f, 392f))
    // In a phone-wide pane the selector and the "≡" button share one row, each a full touch target.
    showPane(OttomanReadingActions(), widthDp = 360)
    rule.onNodeWithTag("ota-stacked-toggle").assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    OtaLayer.entries.forEach { rule.onNodeWithTag("ota-layer-${it.name}").assertIsDisplayed().assertHeightIsAtLeast(48.dp) }
  }

  @Test
  fun largeFontNoClipping() {
    stacked = true
    showPane(OttomanReadingActions(lookup = { _, _ -> OtaMeaning.Found(listOf(kitab), readAs = null) }), fontScale = 2f, widthDp = 360)
    val sid = id()
    for (tag in listOf("ota-stacked-original-$sid", "ota-stacked-latin-$sid", "ota-stacked-modern-$sid")) {
      assertFalse(tag, textLayout(tag).hasVisualOverflow)
    }
    // At twice the text size in a phone-wide pane the layers and the written-out "≡" switch fold
    // into one button naming the shown layer, so the sentences keep the pane; its menu lists them
    // as full touch targets, and no layer name breaks inside a word.
    rule.onAllNodesWithTag("ota-stacked-toggle").assertCountEquals(0)
    rule.onNodeWithTag("ota-layer-menu").assertHeightIsAtLeast(48.dp).performClick()
    rule.onNodeWithTag("ota-stacked-row").assertHeightIsAtLeast(48.dp)
    for (layer in OtaLayer.entries) {
      rule.onNodeWithTag("ota-layer-${layer.name}").assertHeightIsAtLeast(48.dp)
    }
    rule.onNodeWithTag("ota-layer-LATN").performClick()
    tapChar("ota-stacked-latin-$sid", 4)
    rule.onNodeWithTag("ota-meaning-card").assertIsDisplayed()
    for (tag in listOf("ota-card-latin", "ota-card-modern", "ota-card-origin", "ota-card-source")) {
      assertFalse(tag, textLayout(tag).hasVisualOverflow)
    }
    rule.onNodeWithTag("ota-card-change-modern").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    rule.onNodeWithTag("ota-card-fix").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
  }
}
