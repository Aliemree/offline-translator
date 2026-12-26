package dev.davidv.translator.library.scan

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.hostLikeTheApp
import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.review.ReviewContent
import dev.davidv.translator.library.scan.review.ReviewScreen
import dev.davidv.translator.library.scan.review.ReviewUiState
import dev.davidv.translator.library.scan.review.ReviewViewModel
import dev.davidv.translator.library.scan.review.RewriteState
import dev.davidv.translator.library.scan.review.SavedLine
import dev.davidv.translator.library.scan.review.WordRef
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.io.FileOutputStream

/**
 * The handwriting review screen on a device, over a synthetic page: a processed image with three
 * drawn words and its recognition file (`rec_<page>_v<version>.json`) with one word to check and
 * one unreadable word.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReviewScreenTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val repo = app.scanRepository
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val lexiconDb = OkumaHaneDatabase.inMemory(context)
  private lateinit var sessionId: String
  private lateinit var recognitionFile: File

  private fun rect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ) = DocumentQuad(DocumentPoint(left, top), DocumentPoint(right, top), DocumentPoint(right, bottom), DocumentPoint(left, bottom))

  private val page =
    RecognizedPage(
      "handwriting-tr",
      "latin-v5:1;t=0.8/0.45",
      1000u,
      1400u,
      listOf(
        RecognizedLine(
          listOf(
            RecognizedWord("Bugün", rect(100f, 200f, 300f, 280f), 0.9f, WordLevel.OK),
            RecognizedWord("okla", rect(340f, 200f, 520f, 280f), 0.6f, WordLevel.CHECK),
            RecognizedWord("gttm", rect(560f, 200f, 800f, 280f), 0.3f, WordLevel.UNREADABLE),
          ),
          TextDirection.LTR,
          "latin",
          0.6f,
          rect(100f, 200f, 800f, 280f),
        ),
      ),
    )

  @Before
  fun setUp() {
    compose.hostLikeTheApp()
    runBlocking {
      repo.awaitStartupRepair()
      val session = repo.createSession(ScanKind.HANDWRITING, "Review test")
      sessionId = session.id
      val photo = File(context.cacheDir, "review-photo.jpg").also { writeJpeg(it, words = emptyList()) }
      val added = repo.addCapturedPage(session.id) { photo.copyTo(it, overwrite = true) } as AddPageResult.Added
      photo.delete()
      val id = added.page.id
      val processed = ScanFiles.processedName(id, 0, "jpg")
      writeJpeg(repo.files.processed(session.id, processed), words = page.lines[0].words)
      val name = ScanFiles.recognitionName(id, 0)
      recognitionFile = File(repo.files.sessionDir(session.id), name)
      recognitionFile.writeText(RecognizedPageJson.encode(page))
      repo.updatePage(id) {
        it.copy(processedName = processed, recognitionName = name, recognitionStatus = RecognitionStatus.DONE.name)
      }
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    runBlocking { repo.deleteDraft(sessionId) }
    lexiconDb.close()
  }

  /** A white 1000 x 1400 page with each word's text drawn in its box. */
  private fun writeJpeg(
    file: File,
    words: List<RecognizedWord>,
  ) {
    val bitmap = Bitmap.createBitmap(1000, 1400, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 64f }
    for (word in words) canvas.drawText(word.text, word.quad.bottomLeft.x, word.quad.bottomLeft.y - 12f, paint)
    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    bitmap.recycle()
  }

  private fun viewModel(): ReviewViewModel {
    val lexicon = UserLexicon(lexiconDb.userWordDao()) { 1L }
    val memory = CorrectionMemory(lexiconDb.correctionDao()) { 1L }
    return ReviewViewModel(sessionId, repo, SuggestionEngine(memory, lexicon) { null }, lexicon, memory, scope = scope)
  }

  private fun string(id: Int): String = context.getString(id)

  @Test
  fun checkAndUnreadableMarksHaveIconsAndLabels() {
    val vm = viewModel()
    compose.setContent { ReviewScreen(sessionId = sessionId, startPage = 0, onBack = {}, viewModel = vm) }
    compose.waitUntil(10_000) { vm.state.value.loaded }
    compose.onNodeWithTag("review-status").assertIsDisplayed()
    // Each mark is told by its label and a "?" or "!" sign, not by colour alone.
    compose.onNodeWithTag(
      "review-word-0-1",
    ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.review_check_word)))
    compose.onNodeWithTag(
      "review-word-0-2",
    ).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, string(R.string.review_unreadable_word)))
    compose.onNodeWithTag("review-word-0-0").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    // TalkBack reads the word once and its mark once (as the state), never the mark twice.
    compose.onNodeWithTag("review-word-0-1").assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("okla")))
    assertEquals(1, compose.onAllNodesWithText("?", useUnmergedTree = true).fetchSemanticsNodes().size)
    assertEquals(1, compose.onAllNodesWithText("!", useUnmergedTree = true).fetchSemanticsNodes().size)
    // Tapping a word selects it (its box is highlighted on the image) and offers its actions.
    compose.onNodeWithTag("review-word-0-1").performClick()
    compose.waitUntil(5_000) { vm.state.value.selected == WordRef(0, 1) }
    compose.onNodeWithTag("review-correct").performScrollTo().assertIsDisplayed().performClick()
    compose.waitUntil(5_000) { vm.state.value.flags == 1 }
    assertTrue(RecognizedPageJson.decode(recognitionFile.readText()).lines[0].words[1].level == WordLevel.OK)
  }

  @Test
  fun copyPasteSelectWorkInTextField() {
    val vm = viewModel()
    compose.setContent { ReviewScreen(sessionId = sessionId, startPage = 0, onBack = {}, viewModel = vm) }
    compose.waitUntil(10_000) { vm.state.value.loaded }
    compose.onNodeWithTag("review-edit-0").performClick()
    val field = compose.onNodeWithTag("review-line-field-0")
    field.assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Bugün okla gttm")))
    // Select "okla gttm", copy it, then paste it over the whole line.
    field.performTextInputSelection(TextRange(6, 15))
    field.performSemanticsAction(SemanticsActions.CopyText)
    compose.waitForIdle()
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    var copied: String? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync { copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString() }
    assertEquals("okla gttm", copied)
    InstrumentationRegistry.getInstrumentation().runOnMainSync { clipboard.setPrimaryClip(ClipData.newPlainText("t", "okula gittim")) }
    field.performTextInputSelection(TextRange(6, 15))
    field.performSemanticsAction(SemanticsActions.PasteText)

    // Compared as plain text: after the paste the soft keyboard can mark the word at the cursor as
    // being composed, which the field's value carries as an underline span.
    fun fieldText() = field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    compose.waitUntil(5_000) { fieldText() == "Bugün okula gittim" }
    compose.onNodeWithTag("review-line-apply-0").performClick()
    compose.waitUntil(5_000) { vm.state.value.flags == 0 }
    val saved = RecognizedPageJson.decode(recognitionFile.readText())
    assertEquals(listOf("Bugün", "okula", "gittim"), saved.lines[0].words.map { it.text })
    assertEquals(page.lines[0].words.map { it.quad }, saved.lines[0].words.map { it.quad })
    compose.waitUntil(5_000) { vm.state.value.reviewState == ReviewState.REVIEWED }
  }

  private fun staticState() =
    ReviewUiState(
      loaded = true,
      page = 1,
      pageCount = 4,
      hasRecognition = true,
      width = 1000,
      height = 1400,
      lines = page.lines,
      selected = WordRef(0, 1),
      flags = 7,
      totalFlags = 9,
      reviewState = ReviewState.PARTIAL,
    )

  @Test
  fun sideBySideOnTabletStackedOnPhonePortrait() {
    var tablet by mutableStateOf(true)
    compose.setContent {
      // Window sizes of a landscape tablet and a portrait phone, laid out whole whatever this device's screen is.
      val modifier = if (tablet) Modifier.requiredSize(1280.dp, 800.dp) else Modifier.requiredSize(411.dp, 891.dp)
      Box(modifier) { ReviewContent(staticState(), {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {}) }
    }
    compose.onNodeWithTag("review-side-by-side").assertIsDisplayed()
    assertTrue(compose.onAllNodesWithTag("review-stacked").fetchSemanticsNodes().isEmpty())
    tablet = false
    compose.onNodeWithTag("review-stacked").assertIsDisplayed()
    assertTrue(compose.onAllNodesWithTag("review-side-by-side").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun textBeingTypedSurvivesRecreation() {
    val restoration = StateRestorationTester(compose)
    var tablet by mutableStateOf(true)
    restoration.setContent {
      val modifier = if (tablet) Modifier.requiredSize(1280.dp, 800.dp) else Modifier.requiredSize(800.dp, 1280.dp)
      Box(modifier) { ReviewContent(staticState(), {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {}) }
    }
    compose.onNodeWithTag("review-edit-0").performClick()
    compose.onNodeWithTag("review-line-field-0").performTextReplacement("Bugün okula gittim dün")
    compose.onNodeWithTag("review-word-field").performScrollTo().performTextReplacement("okula")
    // A rotation turns side by side into stacked, and the activity is rebuilt from its saved state.
    tablet = false
    compose.onNodeWithTag("review-stacked").assertIsDisplayed()
    restoration.emulateSavedInstanceStateRestore()
    compose
      .onNodeWithTag("review-line-field-0")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("Bugün okula gittim dün")))
    compose
      .onNodeWithTag("review-word-field")
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("okula")))
  }

  @Test
  fun lineEditorClosesWhenItsLineIsReportedStoredAfterRecreation() {
    val restoration = StateRestorationTester(compose)
    var state by mutableStateOf(staticState())
    restoration.setContent {
      Box(Modifier.requiredSize(1280.dp, 800.dp)) {
        ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
      }
    }
    compose.onNodeWithTag("review-edit-0").performClick()
    compose.onNodeWithTag("review-line-field-0").performTextReplacement("Bugün okula gittim")
    compose.onNodeWithTag("review-line-apply-0").performClick()
    // The write is still running while the activity is rebuilt; its report reaches the new screen.
    restoration.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("review-line-field-0").assertIsDisplayed()
    state = state.copy(savedLine = SavedLine(review = "r1", page = state.page, line = 0, seq = 1))
    compose.waitForIdle()
    assertTrue(compose.onAllNodesWithTag("review-line-field-0").fetchSemanticsNodes().isEmpty())
    // An editor opened again is not closed by the report already handled, also after recreation.
    compose.onNodeWithTag("review-edit-0").performClick()
    restoration.emulateSavedInstanceStateRestore()
    compose.onNodeWithTag("review-line-field-0").assertIsDisplayed()
  }

  @Test
  fun editorRestoredWhileAnotherPageIsShownStaysClosed() {
    val restoration = StateRestorationTester(compose)
    var state by mutableStateOf(staticState())
    restoration.setContent {
      Box(Modifier.requiredSize(1280.dp, 800.dp)) {
        ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
      }
    }
    compose.onNodeWithTag("review-edit-0").performClick()
    compose.onNodeWithTag("review-line-field-0").performTextReplacement("Bugün okula gittim dün")
    // The process ended; the review was opened again on another page than the one being edited.
    state = state.copy(page = 0, selected = null)
    restoration.emulateSavedInstanceStateRestore()
    // The window is wider than a phone's screen, so the line's row is checked for being there.
    compose.onNodeWithTag("review-edit-0").assertExists()
    assertTrue(compose.onAllNodesWithTag("review-line-field-0").fetchSemanticsNodes().isEmpty())
    // The editor belongs to its own page and opens there again.
    state = state.copy(page = 1)
    compose.onNodeWithTag("review-line-field-0").assertExists()
  }

  @Test
  fun firstReportOfAReviewMadeAgainClosesTheEditor() {
    val restoration = StateRestorationTester(compose)
    var state by mutableStateOf(staticState().copy(savedLine = SavedLine(review = "old", page = 1, line = 2, seq = 4)))
    restoration.setContent {
      Box(Modifier.requiredSize(1280.dp, 800.dp)) {
        ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
      }
    }
    restoration.emulateSavedInstanceStateRestore()
    // A new review counts its saves from 1 again.
    state = state.copy(savedLine = null)
    compose.onNodeWithTag("review-edit-0").performClick()
    compose.onNodeWithTag("review-line-apply-0").performClick()
    state = state.copy(savedLine = SavedLine(review = "new", page = 1, line = 0, seq = 1))
    compose.waitForIdle()
    assertTrue(compose.onAllNodesWithTag("review-line-field-0").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun headerCountsMarksOnOtherPagesAndUndoIsOffered() {
    var state by mutableStateOf(staticState().copy(selected = null, flags = 0, totalFlags = 12))
    var undone = 0
    compose.setContent {
      ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {}, onUndo = { undone = it })
    }
    val other = context.resources.getQuantityString(R.plurals.review_flags_other_pages, 12, 12)
    val status = "${context.getString(R.string.review_page_of, 2, 4)} · $other"
    compose.onNodeWithTag("review-status").assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(status))))
    state = state.copy(review = "r", undo = 3)
    compose.onNodeWithText(string(R.string.review_undo)).performClick()
    compose.waitForIdle()
    assertEquals(3, undone)
  }

  @Test
  fun pageWithoutMarksWhileOthersAreCountedSaysSoAndKeepsNextMarkOn() {
    var state by mutableStateOf(staticState().copy(selected = null, flags = 0, totalFlags = 0, counting = true))
    compose.setContent {
      ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
    }
    val counting = "${context.getString(R.string.review_page_of, 2, 4)} · ${string(R.string.review_counting_flags)}"
    compose.onNodeWithTag("review-status").assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(counting))))
    compose.onNodeWithTag("review-next-flag").assertIsEnabled()
    // Counted, and no marks anywhere: the scan is done and "Next mark" has nothing to find.
    state = state.copy(counting = false)
    val none = "${context.getString(R.string.review_page_of, 2, 4)} · ${string(R.string.review_no_flags)}"
    compose.onNodeWithTag("review-status").assert(SemanticsMatcher.expectValue(SemanticsProperties.Text, listOf(AnnotatedString(none))))
    compose.onNodeWithTag("review-next-flag").assertIsNotEnabled()
  }

  @Test
  fun updateOffersStopOnlyWhileItCanStop() {
    var state by mutableStateOf(staticState().copy(hasBook = true, rewrite = RewriteState.RUNNING, rewriteStoppable = true))
    compose.setContent {
      // The device's own window, so the bar at the top is on screen.
      ReviewContent(state, {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
    }
    compose.onNodeWithTag("review-rewriting").assertIsDisplayed()
    compose.onNodeWithTag("review-rewrite-cancel").assertIsDisplayed()
    // The new PDF is being checked and replaces the book: a stop would no longer be honoured.
    state = state.copy(rewriteStoppable = false)
    compose.waitForIdle()
    compose.onNodeWithTag("review-rewriting").assertIsDisplayed()
    assertTrue(compose.onAllNodesWithTag("review-rewrite-cancel").fetchSemanticsNodes().isEmpty())
    // A stopped update says so, and the book is unchanged.
    state = state.copy(rewrite = RewriteState.STOPPED)
    compose.onNodeWithText(string(R.string.scan_rewrite_stopped)).assertIsDisplayed()
  }

  @Test
  fun wordListHintShowsWhileMarksRemainAndOpensThePacks() {
    // The hint sits at the top of the text pane while no word is selected.
    var state by mutableStateOf(staticState().copy(selected = null))
    var opened = 0
    var offer by mutableStateOf(true)
    compose.setContent {
      ReviewContent(
        state = state,
        onBack = {},
        onSelectWord = { _, _ -> },
        onSelectBox = { _, _ -> },
        onCorrect = {},
        onAddToDictionary = {},
        onPick = {},
        onEditLine = { _, _ -> },
        onNextFlag = {},
        onGoToPage = {},
        onAddWordToDictionary = {},
        onGetWordList = if (offer) ({ opened++ }) else null,
      )
    }
    compose.onNodeWithText(string(R.string.wordlist_review_hint)).assertIsDisplayed()
    compose.onNodeWithTag("review-wordlist-get").performClick()
    assertEquals(1, opened)
    // No marks left in the session: nothing to gain from the dictionary here.
    state = state.copy(flags = 0, totalFlags = 0)
    compose.waitForIdle()
    assertTrue(compose.onAllNodesWithTag("review-wordlist-get").fetchSemanticsNodes().isEmpty())
    // Installed (or not yet published): no hint.
    state = staticState().copy(selected = null)
    offer = false
    compose.waitForIdle()
    assertTrue(compose.onAllNodesWithTag("review-wordlist-get").fetchSemanticsNodes().isEmpty())
  }

  @Test
  fun largeFontNoClipping() {
    compose.setContent {
      val density = LocalDensity.current
      CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
        Box(
          Modifier.size(360.dp, 740.dp),
        ) { ReviewContent(staticState(), {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {}) }
      }
    }
    for (tag in listOf("review-status", "review-next-flag")) {
      compose.onNodeWithTag(tag).assertIsDisplayed()
    }
    // The text pane scrolls: the selected word and its actions can each be brought into view.
    for (tag in listOf("review-word-0-1", "review-correct", "review-add-to-dictionary")) {
      compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
    }
    // The status line wraps instead of being cut: its text lays out without overflow.
    val results = mutableListOf<TextLayoutResult>()
    compose.onNodeWithTag("review-status").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    assertFalse(results.single().hasVisualOverflow)
    val label = compose.onNodeWithTag("review-status").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
    assertTrue(label!!.joinToString().contains("2/4"))
  }
}
