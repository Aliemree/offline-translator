package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.Script
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.FailedStep
import dev.davidv.translator.library.translate.LoadingStage
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PackPart
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.TranslationStatus
import dev.davidv.translator.localizedName
import dev.davidv.translator.singleScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationPaneTest {
  @get:Rule
  val rule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  // The color scheme the pane was drawn with, read inside the theme by [show].
  private lateinit var scheme: ColorScheme

  private class Calls {
    val selected = mutableListOf<String>()
    val shownPages = mutableListOf<Int>()
    var syncs = 0
    var labelClicks = 0
    var retries = 0
    var packDownloads = 0
    var ocrDownloads = 0
    var qualityDownloads = 0
    var languageChoices = 0
    var promptDismissals = 0
    var packConfirms = 0
    var packDismissals = 0
    var packCancels = 0
    var packRetries = 0
    var languageManagerOpens = 0
    var stayOnPage = 0
  }

  private class FakeClipboard : ClipboardManager {
    private var clip: AnnotatedString? = null

    /** The last text put on the clipboard. */
    val copied: AnnotatedString? get() = clip

    override fun getText(): AnnotatedString? = clip

    override fun setText(annotatedString: AnnotatedString) {
      clip = annotatedString
    }
  }

  private fun segment(
    index: Int,
    source: String,
    translation: String? = "tr: $source",
    paragraph: Int = 0,
    status: TranslationStatus? = TranslationStatus.TRANSLATED,
  ) = PaneSegment("p0:s$index", source, translation, paragraph, emptyList(), status)

  private fun ready(vararg segments: PaneSegment) = PaneState.Ready(0, segments.toList(), translating = false, ocrQualityLow = false)

  private fun show(
    state: PaneState,
    panePage: Int = 0,
    readerPage: Int = panePage,
    pageCount: Int = 10,
    selectedId: String? = null,
    showOcrPrompt: Boolean = false,
    clipboard: ClipboardManager = FakeClipboard(),
    packDownload: PackDownload = PackDownload.Idle,
    highlightedSegmentId: String? = null,
    pairs: Boolean = true,
    narratedId: String? = null,
  ): Calls {
    val calls = Calls()
    rule.setContent {
      MaterialTheme {
        scheme = MaterialTheme.colorScheme
        CompositionLocalProvider(LocalClipboardManager provides clipboard) {
          TranslationPane(
            state = state,
            panePage = panePage,
            readerPage = readerPage,
            pageCount = pageCount,
            selectedId = selectedId,
            onSelect = { calls.selected += it },
            onShowPage = { calls.shownPages += it },
            onSync = { calls.syncs++ },
            onRetry = { calls.retries++ },
            onDownloadPack = { calls.packDownloads++ },
            onDownloadOcrPack = { calls.ocrDownloads++ },
            onDownloadQualityPack = { calls.qualityDownloads++ },
            onChooseLanguage = { calls.languageChoices++ },
            showOcrPrompt = showOcrPrompt,
            onDismissOcrPrompt = { calls.promptDismissals++ },
            languageName = { if (it == "en") "English" else it },
            packDownload = packDownload,
            packActions =
              PackDownloadActions(
                onConfirm = { calls.packConfirms++ },
                onDismiss = { calls.packDismissals++ },
                onCancel = { calls.packCancels++ },
                onRetry = { calls.packRetries++ },
                onOpenLanguageManager = { calls.languageManagerOpens++ },
              ),
            highlightedSegmentId = highlightedSegmentId,
            narratedId = narratedId,
            pairs = pairs,
            onPageLabelClick = { calls.labelClicks++ },
            onStayOnPage = { calls.stayOnPage++ },
          )
        }
      }
    }
    return calls
  }

  private fun textLayout(tag: String): TextLayoutResult {
    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode()
    val results = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results.single()
  }

  @Test
  fun readyShowsSegmentsInOrder() {
    show(ready(segment(0, "First."), segment(1, "Second."), segment(2, "Third.", paragraph = 1)))

    rule.onNodeWithTag("pane-ready").assertIsDisplayed()
    val tops =
      (0..2).map { rule.onNodeWithTag("pane-segment-p0:s$it").fetchSemanticsNode().boundsInRoot.top }
    assertEquals(tops.sorted(), tops)
    assertTrue(tops.distinct().size == 3)
    rule.onNodeWithText("tr: Second.").assertIsDisplayed()
    rule.onNodeWithText("Second.").assertIsDisplayed()
  }

  private fun untranslated(
    index: Int,
    source: String,
    paragraph: Int = 0,
    status: TranslationStatus? = null,
  ) = segment(index, source, translation = null, paragraph = paragraph, status = status)

  @Test
  fun untranslatedParagraphFlowsAsOneText() {
    show(ready(untranslated(0, "Bir."), untranslated(1, "İki."), untranslated(2, "Yeni paragraf.", paragraph = 1)))

    val sentences = rule.flowSentences()
    assertEquals(listOf("p0:s0", "p0:s1", "p0:s2"), sentences.map { it.id })
    assertEquals(listOf("Bir.", "İki.", "Yeni paragraf."), sentences.map { it.text })
    // The two sentences of the first paragraph are one text and share its first line.
    assertEquals(sentences[0].node.id, sentences[1].node.id)
    assertEquals(0, sentences[1].layout().getLineForOffset(sentences[1].range.first))
    rule.onNodeWithTag("pane-segment-p0:s0").assertDoesNotExist()

    val gap = sentences[2].node.boundsInRoot.top - sentences[0].node.boundsInRoot.bottom
    val paragraphGap = with(rule.density) { 16.dp.toPx() }
    assertTrue("paragraph gap $gap must be at least $paragraphGap px", gap >= paragraphGap - 1f)
  }

  @Test
  fun tapOnAFlowingSentenceSelectsIt() {
    val calls = show(ready(untranslated(0, "Birinci cümle burada."), untranslated(1, "İkinci cümle de burada.")))

    rule.clickFlowSentence("p0:s1")
    assertEquals(listOf("p0:s1"), calls.selected)
    rule.clickFlowSentence("p0:s0")
    assertEquals(listOf("p0:s1", "p0:s0"), calls.selected)
  }

  @Test
  fun selectedAndFailedFlowingSentencesAreStyled() {
    show(
      ready(untranslated(0, "Seçili cümle."), untranslated(1, "Çevrilemeyen cümle.", status = TranslationStatus.FAILED)),
      selectedId = "p0:s0",
    )

    rule.onNodeWithText(context.getString(R.string.pane_segment_failed)).assertIsDisplayed()
    val styles = linkStyles(rule.flowSentence("p0:s0"))
    assertEquals(TextDecoration.Underline, styles["p0:s1"]?.textDecoration)
    assertTrue("selected sentence has a background", styles["p0:s0"]?.background?.let { it != Color.Unspecified } == true)
  }

  @Test
  fun highlightedSentenceIsStyledAndScrolledIntoView() {
    val paragraphs = (0 until 40).map { untranslated(it, "Paragraf $it burada başlar ve biter.", paragraph = it) }
    show(PaneState.Ready(0, paragraphs, translating = false, ocrQualityLow = false), highlightedSegmentId = "p0:s39")

    rule.waitUntil(SCROLL_TIMEOUT_MS) { rule.flowSentences().any { it.id == "p0:s39" } }
    val sentence = rule.flowSentence("p0:s39")
    assertTrue("highlighted sentence has a background", linkStyles(sentence)["p0:s39"]?.background?.let { it != Color.Unspecified } == true)
  }

  @Test
  fun searchResultRowUsesThePrimaryContainerAndNarrationKeepsTheTertiary() {
    show(
      ready(segment(0, "Aranan cümle."), segment(1, "Okunan cümle."), segment(2, "Seçili cümle.")),
      selectedId = "p0:s2",
      highlightedSegmentId = "p0:s0",
      narratedId = "p0:s1",
    )

    fun background(id: String) = rule.onNodeWithTag("pane-segment-$id").fetchSemanticsNode().config[PaneRowBackground]
    assertEquals(scheme.primaryContainer, background("p0:s0"))
    assertEquals(scheme.tertiaryContainer, background("p0:s1"))
    assertEquals(scheme.secondaryContainer, background("p0:s2"))
    assertNotEquals(background("p0:s0"), background("p0:s1"))
  }

  @Test
  fun searchResultInAFlowingParagraphUsesThePrimaryContainerAndNarrationKeepsTheTertiary() {
    show(
      ready(untranslated(0, "Aranan cümle burada."), untranslated(1, "Okunan cümle burada.")),
      highlightedSegmentId = "p0:s0",
      narratedId = "p0:s1",
    )

    val styles = linkStyles(rule.flowSentence("p0:s0"))
    assertEquals(scheme.primaryContainer, styles["p0:s0"]?.background)
    assertEquals(scheme.onPrimaryContainer, styles["p0:s0"]?.color)
    assertEquals(scheme.tertiaryContainer, styles["p0:s1"]?.background)
  }

  @Test
  fun longPressOnAFlowingSentenceCopiesIt() {
    val clipboard = FakeClipboard()
    val calls = show(ready(untranslated(0, "Birinci cümle burada."), untranslated(1, "İkinci cümle de burada.")), clipboard = clipboard)

    rule.longClickFlowSentence("p0:s1")
    rule.onNodeWithTag("pane-copy").assertIsDisplayed().performClick()
    assertEquals("İkinci cümle de burada.", clipboard.copied?.text)
    assertTrue("a long press does not also select: ${calls.selected}", calls.selected.isEmpty())
  }

  @Test
  fun translationViewFlowsTranslationsAndTapSelects() {
    val calls = show(ready(segment(0, "Hello there."), segment(1, "Good night.")), pairs = false)

    assertEquals(listOf("tr: Hello there.", "tr: Good night."), rule.flowSentences().map { it.text })
    rule.onNodeWithTag("pane-segment-p0:s0").assertDoesNotExist()
    rule.clickFlowSentence("p0:s1")
    assertEquals(listOf("p0:s1"), calls.selected)
  }

  @Test
  fun sentencesStillTranslatingFlowInlineAndFaded() {
    val segments = listOf(segment(0, "Hello there."), untranslated(1, "Good night."))
    show(PaneState.Ready(0, segments, translating = true, ocrQualityLow = false), pairs = false)

    assertEquals(listOf("tr: Hello there.", "Good night."), rule.flowSentences().map { it.text })
    rule.onNodeWithTag("pane-segment-p0:s1").assertDoesNotExist()
    val styles = linkStyles(rule.flowSentence("p0:s1"))
    assertEquals(null, styles["p0:s0"])
    assertTrue("pending sentence is faded", styles["p0:s1"]?.color?.let { it != Color.Unspecified } == true)
  }

  @Test
  fun failedSentenceOffersRetryFromItsMenu() {
    val calls =
      show(
        ready(segment(0, "Hello there."), untranslated(1, "Untranslatable.", status = TranslationStatus.FAILED)),
        pairs = false,
      )

    rule.onNodeWithText(context.getString(R.string.pane_segment_failed)).assertIsDisplayed()
    rule.longClickFlowSentence("p0:s1")
    rule.onNodeWithTag("pane-sentence-retry").assertIsDisplayed().performClick()
    assertEquals(1, calls.retries)
    rule.onNodeWithTag("pane-sentence-retry").assertDoesNotExist()
  }

  @Test
  fun tapPastTheEndOfALineSelectsTheSentenceThere() {
    val calls = show(ready(untranslated(0, "Bir."), untranslated(1, "İki.")))

    val sentence = rule.flowSentence("p0:s1")
    val layout = sentence.layout()
    val line = layout.getLineForOffset(sentence.range.first)
    val position = Offset(layout.size.width - 4f, (layout.getLineTop(line) + layout.getLineBottom(line)) / 2)
    rule.onNodeWithTag("pane-paragraph-p0:s0", useUnmergedTree = true).performTouchInput { click(position) }
    assertEquals(listOf("p0:s1"), calls.selected)
  }

  @Test
  fun highlightInALongParagraphScrollsItsLineIntoView() {
    val sentences = (0 until 80).map { untranslated(it, "Uzun paragrafın $it. cümlesi burada sürer ve biter.") }
    show(PaneState.Ready(0, sentences, translating = false, ocrQualityLow = false), highlightedSegmentId = "p0:s79")

    rule.waitForIdle()
    val sentence = rule.flowSentence("p0:s79")
    val layout = sentence.layout()
    val lineTop = sentence.node.positionInRoot.y + layout.getLineTop(layout.getLineForOffset(sentence.range.first))
    val pane = rule.onNodeWithTag("pane-ready").fetchSemanticsNode().boundsInRoot
    assertTrue("line top $lineTop must lie in the pane $pane", lineTop >= pane.top - 1f && lineTop < pane.bottom)
  }

  @Test
  fun tapAfterScrollingAwayDoesNotPullTheViewBackToTheHighlight() {
    val sentences = (0 until 80).map { untranslated(it, "Uzun paragrafın $it. cümlesi burada sürer ve biter.") }
    var selected by mutableStateOf<String?>(null)
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.Ready(0, sentences, translating = false, ocrQualityLow = false),
          panePage = 0,
          readerPage = 0,
          pageCount = 1,
          selectedId = selected,
          onSelect = { selected = it },
          onShowPage = {},
          onSync = {},
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
          highlightedSegmentId = "p0:s79",
        )
      }
    }
    rule.waitForIdle()
    val pane = rule.onNodeWithTag("pane-ready").fetchSemanticsNode().boundsInRoot
    assertTrue("the highlight is first brought into view", lineTopInRoot("p0:s79") in pane.top - 1f..pane.bottom)

    repeat(4) { rule.onNodeWithTag("pane-ready").performTouchInput { swipeDown() } }
    rule.waitForIdle()
    assertTrue("the reader scrolled away from the highlight", lineTopInRoot("p0:s79") > pane.bottom)

    val visible = rule.flowSentences().first { lineTopInRoot(it.id) in pane.top + 8f..pane.bottom - 80f }
    rule.clickFlowSentence(visible.id)
    rule.waitForIdle()
    assertEquals(visible.id, selected)
    assertTrue("a tap must not scroll back to the highlight", lineTopInRoot("p0:s79") > pane.bottom)
  }

  /** Top of the first line of the flowing sentence [id], in root coordinates, even off screen. */
  private fun lineTopInRoot(id: String): Float {
    val sentence = rule.flowSentence(id)
    val layout = sentence.layout()
    return sentence.node.positionInRoot.y + layout.getLineTop(layout.getLineForOffset(sentence.range.first))
  }

  /** Span style of every sentence link of the paragraph that holds [sentence], by segment id. */
  private fun linkStyles(sentence: FlowSentence): Map<String, SpanStyle?> {
    val text = sentence.node.config[SemanticsProperties.Text].single()
    return text.getLinkAnnotations(0, text.length).associate { range ->
      val link = range.item as LinkAnnotation.Clickable
      link.tag to link.styles?.style
    }
  }

  @Test
  fun tapSelectsSegment() {
    val calls = show(ready(segment(0, "First."), segment(1, "Second.")))

    rule.onNodeWithTag("pane-segment-p0:s1").performClick()
    assertEquals(listOf("p0:s1"), calls.selected)
  }

  @Test
  fun missingPackButtonInvokesCallback() {
    val calls = show(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"))

    rule.onNodeWithTag("pane-missing-pack").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_missing_translation_pack, "English")).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_missing_translation_cached)).assertIsDisplayed()
    rule.onNodeWithTag("pane-download-pack").performClick()
    assertEquals(1, calls.packDownloads)
    rule.onNodeWithTag("pane-retry").performClick()
    assertEquals(1, calls.retries)
  }

  @Test
  fun packDialogNamesThePairAndSizeAndConfirmsOrDismisses() {
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 50L * 1000 * 1000)))
    val calls = show(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"), packDownload = PackDownload.Confirm(offer))

    val size = android.text.format.Formatter.formatShortFileSize(context, offer.sizeBytes)
    rule.onNodeWithText(context.getString(R.string.pane_pack_confirm_translation, "English")).assertIsDisplayed()
    rule.onNodeWithTag("pane-pack-size").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_pack_confirm_size, size)).assertIsDisplayed()
    rule
      .onNodeWithTag("pane-pack-confirm")
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    assertEquals(1, calls.packConfirms)
    rule.onNodeWithTag("pane-pack-dismiss").performClick()
    assertEquals(1, calls.packDismissals)
  }

  @Test
  fun packDialogListsBothPacksOfAPivotPair() {
    val offer = PackOffer(MissingPackKind.TRANSLATION, "de", listOf(PackPart("de", 1_000_000), PackPart("tr", 1_000_000)))
    show(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "de"), packDownload = PackDownload.Confirm(offer))

    rule.onNodeWithText(context.getString(R.string.pane_pack_confirm_parts, "de, tr")).assertIsDisplayed()
  }

  @Test
  fun runningPackDownloadShowsPercentAndCancels() {
    val offer = PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("tr", 1_000_000)))
    val calls = show(PaneState.MissingPack(0, MissingPackKind.TRANSLATION, "en"), packDownload = PackDownload.Running(offer, 42))

    rule.onNodeWithText(context.getString(R.string.pane_pack_downloading, 42)).assertIsDisplayed()
    rule.onNodeWithTag("pane-pack-progress").assertIsDisplayed()
    rule.onNodeWithTag("pane-download-pack").assertDoesNotExist()
    rule
      .onNodeWithTag("pane-pack-cancel")
      .assertHeightIsAtLeast(48.dp)
      .performClick()
    assertEquals(1, calls.packCancels)
  }

  @Test
  fun failedPackDownloadOffersRetryAndTheLanguageManager() {
    val offer = PackOffer(MissingPackKind.OCR, "en", listOf(PackPart("en", 1_000_000)))
    val calls = show(PaneState.MissingPack(0, MissingPackKind.OCR, "en"), packDownload = PackDownload.Failed(offer))

    rule.onNodeWithText(context.getString(R.string.pane_pack_failed)).assertIsDisplayed()
    rule.onNodeWithTag("pane-pack-retry").performClick()
    assertEquals(1, calls.packRetries)
    rule.onNodeWithTag("pane-open-language-manager").performClick()
    assertEquals(1, calls.languageManagerOpens)
  }

  @Test
  fun missingOcrPackExplainsScannedPageAndAsksForOcr() {
    val calls = show(PaneState.MissingPack(0, MissingPackKind.OCR, null))

    rule.onNodeWithText(context.getString(R.string.pane_missing_ocr_pack)).assertIsDisplayed()
    rule.onNodeWithTag("pane-download-pack").performClick()
    assertEquals(1, calls.ocrDownloads)
    assertEquals(0, calls.packDownloads)
  }

  @Test
  fun scannedPageShowsOcrStage() {
    show(PaneState.Loading(0, LoadingStage.OCR))

    rule.onNodeWithText(context.getString(R.string.pane_loading_ocr)).assertIsDisplayed()
  }

  @Test
  fun languageFailureIsLocalizedAndOffersChoice() {
    val calls = show(PaneState.Failed(0, FailureReason.INTERNAL, emptyList(), FailedStep.LANGUAGE))

    rule.onNodeWithText(context.getString(R.string.pane_language_failed)).assertIsDisplayed()
    rule.onNodeWithTag("pane-choose-language").performClick()
    rule.onNodeWithTag("pane-retry").performClick()
    assertEquals(1, calls.languageChoices)
    assertEquals(1, calls.retries)
  }

  @Test
  fun languageDialogMarksTheBooksCurrentChoice() {
    val english = Language("en", "English", "EN", Script.LATIN, singleScript(Script.LATIN), "en")
    val german = Language("de", "German", "DE", Script.LATIN, singleScript(Script.LATIN), "de")
    var current by mutableStateOf<Pair<String, Boolean>>("en" to true)
    rule.setContent {
      MaterialTheme {
        BookLanguageDialog(
          languages = listOf(english, german),
          onChoose = { _, _ -> },
          onDismiss = {},
          currentLanguage = current.first,
          currentTranslate = current.second,
        )
      }
    }

    rule.onNodeWithTag("source-language-en").assertIsSelected()
    rule.onNodeWithTag("source-language-de").assertIsNotSelected()
    rule.onNodeWithTag("source-language-no-translate").assertIsNotSelected()

    current = "tr" to false
    rule.onNodeWithTag("source-language-no-translate").assertIsSelected()
    rule.onNodeWithTag("source-language-en").assertIsNotSelected()
  }

  @Test
  fun catalogNamesComeFromTheCatalog() {
    val english = Language("en", "English", "EN", Script.LATIN, singleScript(Script.LATIN), "en")
    val name = catalogLanguageName(listOf(english))
    assertEquals(english.localizedName(), name("en"))
    assertTrue(name("xx_unknown").isNotBlank())
  }

  @Test
  fun errorShowsLocalizedReasonAndRetry() {
    val calls =
      show(PaneState.Failed(0, FailureReason.TRANSLATION_FAILED, listOf(segment(0, "Original.", translation = null, status = null))))

    rule.onNodeWithTag("pane-error").assertIsDisplayed()
    val reason = context.getString(R.string.pane_failure_translation)
    rule.onNodeWithText(context.getString(R.string.pane_translation_failed, reason)).assertIsDisplayed()
    rule.onNodeWithText("Original.").assertIsDisplayed()
    rule.onNodeWithTag("pane-retry").performClick()
    assertEquals(1, calls.retries)
  }

  @Test
  fun unreadableScanShowsTheCatalogMessageAndStaysOnThePage() {
    val calls = show(PaneState.Failed(0, FailureReason.OCR_FAILED, emptyList()))

    rule.onNodeWithText(context.getString(R.string.error_ocr_unreadable)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.error_action_stay_on_page)).assertIsDisplayed()
    rule.onNodeWithTag("pane-stay-on-page").assertHeightIsAtLeast(48.dp).performClick()
    assertEquals(1, calls.stayOnPage)
    rule.onNodeWithTag("pane-retry").performClick()
    assertEquals(1, calls.retries)
  }

  @Test
  fun ocrOutOfTimeOrMemoryAsksForAnotherTryInsteadOfUnreadable() {
    show(PaneState.Failed(0, FailureReason.OCR_FAILED, emptyList(), retryable = true))

    val reason = context.getString(R.string.pane_failure_ocr_retry)
    rule.onNodeWithText(context.getString(R.string.pane_page_text_failed, reason)).assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.error_ocr_unreadable)).assertDoesNotExist()
    rule.onNodeWithTag("pane-stay-on-page").assertDoesNotExist()
    rule.onNodeWithTag("pane-retry").assertHeightIsAtLeast(48.dp)
  }

  @Test
  fun pageTextErrorNamesItsReason() {
    show(PaneState.Failed(0, FailureReason.PASSWORD, emptyList()))

    val reason = context.getString(R.string.pane_failure_password)
    rule.onNodeWithText(context.getString(R.string.pane_page_text_failed, reason)).assertIsDisplayed()
  }

  @Test
  fun failedAndSuspectSegmentsAreMarked() {
    show(
      ready(
        segment(0, "Born in 1975.", translation = "Doğdu.", status = TranslationStatus.SUSPECT),
        segment(1, "Untranslatable.", translation = null, status = TranslationStatus.FAILED),
      ),
    )

    rule.onNodeWithText(context.getString(R.string.pane_segment_suspect)).assertIsDisplayed()
    rule.onNodeWithText("Born in 1975.").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_segment_failed)).assertIsDisplayed()
    rule.onNodeWithText("Untranslatable.").assertIsDisplayed()
  }

  @Test
  fun loadingLanguageOffersChoice() {
    val calls = show(PaneState.Loading(0, LoadingStage.LANGUAGE))
    rule.onNodeWithTag("pane-loading").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_loading_language)).assertIsDisplayed()
    rule.onNodeWithTag("pane-choose-language").performClick()
    assertEquals(1, calls.languageChoices)
  }

  @Test
  fun unknownLanguageAsksForIt() {
    val calls = show(PaneState.LanguageUnknown)

    rule.onNodeWithTag("pane-language-unknown").assertIsDisplayed()
    rule.onNodeWithTag("pane-choose-language").performClick()
    assertEquals(1, calls.languageChoices)
  }

  @Test
  fun emptyPageIsExplained() {
    show(PaneState.EmptyPage(0))
    rule.onNodeWithTag("pane-empty").assertIsDisplayed()
  }

  @Test
  fun ocrQualityBannerDownloadsQualityPack() {
    val calls = show(PaneState.Ready(0, listOf(segment(0, "Metin.", null, status = null)), translating = false, ocrQualityLow = true))

    rule.onNodeWithTag("pane-ocr-quality").assertIsDisplayed()
    rule.onNodeWithTag("pane-download-quality").performClick()
    assertEquals(1, calls.qualityDownloads)
  }

  @Test
  fun ocrPromptDownloadsAndIsDismissed() {
    val calls = show(ready(segment(0, "Text.")), showOcrPrompt = true)

    rule.onNodeWithText(context.getString(R.string.pane_ocr_recommended)).assertIsDisplayed()
    rule.onNodeWithTag("pane-ocr-prompt-download").performClick()
    assertEquals(1, calls.ocrDownloads)
    assertEquals(0, calls.packDownloads)
    assertEquals(1, calls.promptDismissals)
  }

  @Test
  fun syncVisibleOnlyWhenPagesDiffer() {
    var readerPage by mutableIntStateOf(2)
    var syncs = 0
    var labelClicks = 0
    rule.setContent {
      MaterialTheme {
        TranslationPane(
          state = PaneState.EmptyPage(2),
          panePage = 2,
          readerPage = readerPage,
          pageCount = 10,
          selectedId = null,
          onSelect = {},
          onShowPage = {},
          onSync = { syncs++ },
          onRetry = {},
          onDownloadPack = {},
          onDownloadOcrPack = {},
          onDownloadQualityPack = {},
          onChooseLanguage = {},
        )
      }
    }
    rule.onNodeWithTag("pane-sync").assertDoesNotExist()

    readerPage = 5
    rule.onNodeWithTag("pane-sync").assertIsDisplayed().performClick()
    assertEquals(1, syncs)
  }

  @Test
  fun previousAndNextMoveThePaneWithinTheBook() {
    val calls = show(PaneState.EmptyPage(0), panePage = 0, pageCount = 2)

    rule.onNodeWithTag("pane-prev").assertIsNotEnabled()
    rule.onNodeWithTag("pane-next").assertIsEnabled().performClick()
    assertEquals(listOf(1), calls.shownPages)
    rule.onNodeWithText(context.getString(R.string.pane_page_label, 1)).assertIsDisplayed()
  }

  @Test
  fun pageLabelOpensGoToPageAndKeepsTouchTarget() {
    val calls = show(PaneState.EmptyPage(0), panePage = 2, pageCount = 10)

    rule.onNodeWithTag("pane-page-label").assertHeightIsAtLeast(48.dp).assertHasClickAction().performClick()
    assertEquals(1, calls.labelClicks)
    val label =
      rule
        .onNodeWithTag("pane-page-label")
        .fetchSemanticsNode()
        .config
        .getOrNull(SemanticsActions.OnClick)
        ?.label
    assertEquals(context.getString(R.string.reader_go_to_page), label)
  }

  @Test
  fun longPressCopiesSourceAndTranslation() {
    val clipboard = FakeClipboard()
    show(ready(segment(0, "Hello world.", translation = "Merhaba dünya.")), clipboard = clipboard)

    rule.onNodeWithTag("pane-segment-p0:s0").performTouchInput { longClick() }
    rule.onNodeWithTag("pane-copy").assertIsDisplayed().performClick()
    assertEquals("Hello world.\nMerhaba dünya.", clipboard.copied?.text)
    rule.onNodeWithTag("pane-copy").assertDoesNotExist()
  }

  @Test
  fun rtlSourceUsesContentDirection() {
    show(ready(segment(0, "שלום עולם.", translation = "Merhaba dünya.")))

    assertEquals(ResolvedTextDirection.Rtl, textLayout("pane-source-p0:s0").getParagraphDirection(0))
    assertEquals(ResolvedTextDirection.Ltr, textLayout("pane-translation-p0:s0").getParagraphDirection(0))
  }

  /** Distance from the start or end edge of a row at which a line counts as aligned to it. */
  private val alignSlack = 4.dp

  @Test
  fun oneLineRtlSourceSitsAtTheRightEdgeAndTurkishAtTheLeft() {
    show(
      ready(
        segment(0, "שלום עולם.", translation = "Merhaba dünya."),
        segment(1, "مرحبا.", translation = null, status = null),
      ),
    )
    val slack = with(rule.density) { alignSlack.toPx() }
    // The Turkish translation starts at the row's inner left edge; the row's padding is the same on both sides.
    val firstRow = rule.onNodeWithTag("pane-segment-p0:s0").fetchSemanticsNode().boundsInRoot
    val translation = rule.onNodeWithTag("pane-translation-p0:s0", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
    val padding = translation.left - firstRow.left
    assertTrue(textLayout("pane-translation-p0:s0").getLineLeft(0) <= slack)
    for (id in listOf("p0:s0", "p0:s1")) {
      val row = rule.onNodeWithTag("pane-segment-$id").fetchSemanticsNode().boundsInRoot
      val source = rule.onNodeWithTag("pane-source-$id", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
      val layout = textLayout("pane-source-$id")
      // The source box spans the row to its inner right edge, and the line ends at the box's right edge.
      assertTrue("source box of $id ends at ${source.right}, row at ${row.right}", row.right - source.right <= padding + 1f)
      val lineEnd = layout.getLineRight(0)
      assertTrue("line of $id ends at $lineEnd of ${layout.size.width}", layout.size.width - lineEnd <= slack)
    }
  }

  @Test
  fun oneLineRtlParagraphFlowsFromTheRightEdge() {
    show(ready(segment(0, "שלום עולם.", translation = null, status = null)), pairs = false)
    val tag = "pane-paragraph-p0:s0"
    val layout = textLayout(tag)
    assertTrue(layout.size.width - layout.getLineRight(0) <= with(rule.density) { alignSlack.toPx() })
  }

  @Test
  fun damagedPageTextShowsItsNote() {
    show(PaneState.Ready(0, listOf(segment(0, "skończoneuroczystości.")), translating = false, ocrQualityLow = false, textDamaged = true))
    rule.onNodeWithTag("pane-text-damaged").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.pane_text_damaged)).assertIsDisplayed()
    rule.onNodeWithTag("pane-segment-p0:s0").assertIsDisplayed()
  }

  @Test
  fun soundPageTextHasNoDamageNote() {
    show(ready(segment(0, "First.")))
    rule.onNodeWithTag("pane-text-damaged").assertDoesNotExist()
  }

  @Test
  fun largeFontKeepsButtonsReachable() {
    var syncs = 0
    var labelClicks = 0
    val shown = mutableListOf<Int>()
    rule.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        MaterialTheme {
          Box(Modifier.size(width = 320.dp, height = 480.dp)) {
            TranslationPane(
              state = PaneState.MissingPack(3, MissingPackKind.TRANSLATION, "en"),
              panePage = 3,
              readerPage = 7,
              pageCount = 10,
              selectedId = null,
              onSelect = {},
              onShowPage = { shown += it },
              onSync = { syncs++ },
              onRetry = {},
              onDownloadPack = {},
              onDownloadOcrPack = {},
              onDownloadQualityPack = {},
              onChooseLanguage = {},
            )
          }
        }
      }
    }
    // The notice scrolls when the large text does not fit.
    rule.onNodeWithTag("pane-download-pack").performScrollTo()
    for (tag in listOf("pane-prev", "pane-next", "pane-sync", "pane-download-pack")) {
      rule
        .onNodeWithTag(tag)
        .assertIsDisplayed()
        .assertHeightIsAtLeast(48.dp)
        .assertWidthIsAtLeast(48.dp)
    }
    rule.onNodeWithTag("pane-sync").performClick()
    rule.onNodeWithTag("pane-prev").performClick()
    rule.onNodeWithTag("pane-next").performClick()
    assertEquals(1, syncs)
    assertEquals(listOf(2, 4), shown)
  }

  private companion object {
    const val SCROLL_TIMEOUT_MS = 5_000L
  }
}
