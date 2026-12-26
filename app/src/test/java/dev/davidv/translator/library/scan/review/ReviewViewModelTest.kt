package dev.davidv.translator.library.scan.review

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.ottoman.OttomanToggles
import dev.davidv.translator.library.scan.export.ExportFailure
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ExportStage
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.SuggestionSource
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.lexicon.WordDictionary
import dev.davidv.translator.library.scan.lexicon.WordLookup
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.Collections

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReviewViewModelTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: ScanRepository
  private lateinit var lexicon: UserLexicon
  private lateinit var memory: CorrectionMemory
  private lateinit var session: ScanSessionEntity
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var now = 1_000L

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan"),
        booksDir = tmp.newFolder("books"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        clock = { now },
        ioDispatcher = Dispatchers.IO,
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    // The app runs this repair at start; scan work waits for it.
    runBlocking { repo.repairAtStartup() }
    lexicon = UserLexicon(db.userWordDao()) { now }
    memory = CorrectionMemory(db.correctionDao()) { now }
    session = runBlocking { repo.createSession(ScanKind.HANDWRITING, "Defter") }
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  private fun rect(
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
  ) = DocumentQuad(DocumentPoint(left, top), DocumentPoint(right, top), DocumentPoint(right, bottom), DocumentPoint(left, bottom))

  /** One line per entry of [lines], words 100 px wide with 20 px gaps, lines 60 px apart. */
  private fun recognized(vararg lines: List<Pair<String, WordLevel>>): RecognizedPage =
    RecognizedPage(
      "handwriting-tr",
      "latin-v5:1;t=0.8/0.45",
      1000u,
      1400u,
      lines.mapIndexed { row, words ->
        val top = 100f + row * 60f
        RecognizedLine(
          words.mapIndexed { i, (text, level) ->
            RecognizedWord(text, rect(50f + i * 120f, top, 150f + i * 120f, top + 40f), if (level == WordLevel.OK) 0.9f else 0.5f, level)
          },
          TextDirection.LTR,
          "latin",
          0.8f,
          rect(50f, top, 50f + words.size * 120f, top + 40f),
        )
      },
    )

  private fun addPage(
    position: Int,
    page: RecognizedPage?,
  ): ScanPageEntity {
    val id = "p$position"
    val name = page?.let { ScanFiles.recognitionName(id, 1) }
    if (page != null) File(repo.files.sessionDir(session.id), name!!).writeText(RecognizedPageJson.encode(page))
    val row =
      ScanPageEntity(
        id = id,
        sessionId = session.id,
        position = position,
        originalName = "orig_$id.jpg",
        quadJson = null,
        quadSource = null,
        rotation = 0,
        colorMode = "COLOR",
        filterJson = "{}",
        processedName = "proc_${id}_v1.jpg",
        processedVersion = 1,
        recognitionName = name,
        recognitionStatus = if (page != null) RecognitionStatus.DONE.name else RecognitionStatus.NONE.name,
        reviewState = ReviewState.NOT_REVIEWED.name,
        pdfMode = null,
      )
    runBlocking { db.scanPageDao().insert(row) }
    return row
  }

  private fun viewModel(
    startPage: Int = 0,
    savedState: SavedStateHandle? = null,
  ): ReviewViewModel =
    ReviewViewModel(
      sessionId = session.id,
      repo = repo,
      suggestions = SuggestionEngine(memory, lexicon) { null },
      lexicon = lexicon,
      memory = memory,
      startPage = startPage,
      pageImage = { _, _ -> null },
      scope = scope,
      savedState = savedState,
    ).also { runBlocking { it.awaitIdle() } }

  private fun ReviewViewModel.idle(): ReviewUiState = runBlocking { awaitIdle() }.let { state.value }

  private fun stored(row: ScanPageEntity): RecognizedPage =
    RecognizedPageJson.decode(File(repo.files.sessionDir(session.id), row.recognitionName!!).readText())

  private fun reviewState(row: ScanPageEntity): String = runBlocking { repo.page(row.id)!!.reviewState }

  /** A dictionary in memory, folding words as the Ottoman lexicon key does. */
  private class OttomanWords : WordDictionary {
    val words = LinkedHashSet<String>()

    override suspend fun add(
      word: String,
      source: String,
    ): Boolean = words.add(OttomanToggles.key(word))

    override suspend fun contains(word: String): Boolean = OttomanToggles.key(word) in words

    override suspend fun remove(word: String) {
      words.remove(OttomanToggles.key(word))
    }
  }

  @Test
  fun ottomanSessionIsRightToLeftWithOttomanSuggestions() {
    session = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Mecelle", language = "ota") }
    // ایچون "için" read as ایجون; only ایچون is a known word.
    addPage(0, recognized(listOf("\u0627\u06CC\u062C\u0648\u0646" to WordLevel.CHECK)))
    val ottoman =
      SuggestionEngine(memory, lexicon, toggles = OttomanToggles::variants) {
        WordLookup { it == "\u0627\u06CC\u0686\u0648\u0646" }
      }
    val vm =
      ReviewViewModel(
        sessionId = session.id,
        repo = repo,
        suggestions = SuggestionEngine(memory, lexicon) { WordLookup { true } },
        lexicon = lexicon,
        memory = memory,
        pageImage = { _, _ -> null },
        scope = scope,
        ottomanSuggestions = ottoman,
      ).also { runBlocking { it.awaitIdle() } }
    assertTrue(vm.state.value.rtl)
    vm.selectWord(0, 0)
    assertEquals(
      listOf("\u0627\u06CC\u062C\u0648\u0646", "\u0627\u06CC\u0686\u0648\u0646"),
      vm.idle().suggestions.map { it.text },
    )
  }

  /** A review of the session with its own Ottoman dictionary and a page image of [size]. */
  private fun ottomanReview(
    words: OttomanWords = OttomanWords(),
    size: Pair<Int, Int>? = 1000 to 1400,
  ): ReviewViewModel {
    val image = tmp.newFile()
    return ReviewViewModel(
      sessionId = session.id,
      repo = repo,
      suggestions = SuggestionEngine(memory, lexicon) { null },
      lexicon = lexicon,
      memory = memory,
      pageImage = { _, _ -> image },
      scope = scope,
      ottomanWords = words,
      imageSize = { size },
    ).also { runBlocking { it.awaitIdle() } }
  }

  @Test
  fun ottomanWordsGoToTheOttomanDictionaryNotTheTurkishOne() {
    session = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Mecelle", language = "ota") }
    val word = "\u0639\u062B\u0645\u0627\u0646\u0644\u06CC"
    addPage(0, recognized(listOf(word to WordLevel.CHECK)))
    val words = OttomanWords()
    val vm = ottomanReview(words)
    vm.selectWord(0, 0)
    vm.addToDictionary()
    val state = vm.idle()
    assertTrue(state.inDictionary)
    assertEquals(setOf(OttomanToggles.key(word)), words.words)
    assertEquals(emptyList<String>(), runBlocking { lexicon.all() })
    // Undo takes the word back out of the Ottoman dictionary.
    vm.undo(state.undo)
    vm.idle()
    assertEquals(emptySet<String>(), words.words)
  }

  @Test
  fun ottomanHandwritingPageWithoutTextIsTypedRightToLeftAndStored() {
    session = runBlocking { repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota") }
    val row = addPage(0, null)
    val vm = ottomanReview()
    val before = vm.idle()
    assertTrue(before.typable)
    assertFalse(before.hasRecognition)
    assertEquals(1000, before.width)
    assertEquals(1400, before.height)
    val first = "\u0628\u0631"
    val second = "\u0627\u06CC\u06A9\u06CC"
    val third = "\u0633\u0637\u0631"
    vm.typePage("$first $second\n\n  $third  ")
    val after = vm.idle()
    assertTrue(after.hasRecognition)
    assertFalse(after.typable)
    assertEquals(listOf(listOf(first, second), listOf(third)), after.lines.map { line -> line.words.map { it.text } })
    assertTrue(after.lines.all { it.direction == TextDirection.RTL })
    // Reading order runs from the right: the first word's box lies right of the second's.
    val words = after.lines[0].words
    assertTrue(words[0].quad.topLeft.x > words[1].quad.topRight.x - 1f)
    assertTrue(after.lines[0].quad.bottomLeft.y < after.lines[1].quad.topLeft.y)
    assertTrue(after.lines.flatMap { it.words }.all { it.level == WordLevel.OK && it.confidence == ReviewText.USER_CONFIDENCE })
    // Stored as the page's reviewed recognition of its current image, ready for the next PDF.
    val stored = runBlocking { repo.page(row.id)!! }
    assertEquals(ScanFiles.recognitionName(row.id, row.processedVersion), stored.recognitionName)
    assertEquals(RecognitionStatus.DONE.name, stored.recognitionStatus)
    assertEquals(ReviewState.REVIEWED.name, stored.reviewState)
    assertTrue(ScanFiles.hasCurrentRecognition(stored))
    assertEquals(after.lines, stored(stored).lines)
    assertEquals(ReviewText.TYPED_RECOGNIZER, stored(stored).recognizerId)
    // A review opened again shows the typed text as the page's words.
    assertEquals(after.lines, ottomanReview().idle().lines)
  }

  @Test
  fun typedTextWaitsForTheStartupRepair() {
    // Repair at start deletes files no row names yet, as the typed text's file is until stored.
    repo =
      ScanRepository(
        db = db,
        scanRoot = File(tmp.root, "scan-unrepaired"),
        booksDir = tmp.newFolder("books-unrepaired"),
        stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
        clock = { now },
        ioDispatcher = Dispatchers.IO,
        usableSpace = { Long.MAX_VALUE / 4 },
      )
    session = runBlocking { repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota") }
    val row = addPage(0, null)
    val vm = ottomanReview()
    assertTrue(vm.idle().typable)
    vm.typePage("\u0628\u0631")
    assertNull("nothing is stored before the repair ends", runBlocking { withTimeoutOrNull(300) { vm.awaitIdle() } })
    assertNull(runBlocking { repo.page(row.id)!! }.recognitionName)

    runBlocking { repo.repairAtStartup() }

    assertTrue(vm.idle().hasRecognition)
    assertTrue(ScanFiles.hasCurrentRecognition(runBlocking { repo.page(row.id)!! }))
  }

  @Test
  fun onlyOttomanHandwritingWithoutTextCanBeTyped() {
    // A Turkish handwriting page without text.
    addPage(0, null)
    val turkish = ottomanReview()
    assertFalse(turkish.idle().typable)
    turkish.typePage("ev")
    assertFalse(turkish.idle().hasRecognition)
    // An Ottoman printed page without text.
    session = runBlocking { repo.createSession(ScanKind.DOCUMENT, "Mecelle", language = "ota") }
    addPage(1, null)
    assertFalse(ottomanReview().idle().typable)
    // An Ottoman handwriting page with text.
    session = runBlocking { repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota") }
    addPage(2, recognized(listOf("\u0628\u0631" to WordLevel.OK)))
    assertFalse(ottomanReview().idle().typable)
  }

  @Test
  fun pageWithoutTextStillShowsItsImage() {
    // A Turkish handwriting page the recognizer found no text on.
    addPage(0, null)
    val state = ottomanReview().idle()
    assertFalse(state.hasRecognition)
    assertFalse(state.typable)
    assertTrue("the page image is shown", state.image != null)
    assertEquals(1000, state.width)
    assertEquals(1400, state.height)
  }

  @Test
  fun typedTextWaitsForThePageImageSize() {
    session = runBlocking { repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota") }
    val row = addPage(0, null)
    val vm = ottomanReview(size = null)
    assertTrue(vm.idle().typable)
    vm.typePage("\u0628\u0631")
    vm.typePage("   ")
    assertFalse(vm.idle().hasRecognition)
    assertNull(runBlocking { repo.page(row.id)!! }.recognitionName)
  }

  @Test
  fun turkishSessionIsLeftToRight() {
    addPage(0, recognized(listOf("ev" to WordLevel.OK)))
    assertFalse(viewModel().state.value.rtl)
  }

  @Test
  fun tapWordHighlightsBoxAndTapBoxSelectsWord() {
    addPage(0, recognized(listOf("Bugün" to WordLevel.OK, "okla" to WordLevel.CHECK, "gittim" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 1)
    val selected = vm.idle()
    assertEquals(WordRef(0, 1), selected.selected)
    // The highlighted box is the selected word's own box on the page image.
    assertEquals(rect(170f, 100f, 270f, 140f), selected.selectedQuad)
    // A tap inside the third word's box selects it; a tap on empty paper clears the selection.
    vm.selectBox(350f, 120f)
    assertEquals(WordRef(0, 2), vm.idle().selected)
    vm.selectBox(900f, 1300f)
    assertNull(vm.idle().selected)
  }

  @Test
  fun confirmRemovesFlagAndUpdatesCount() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "xq" to WordLevel.UNREADABLE, "ev" to WordLevel.OK)))
    val vm = viewModel()
    assertEquals(2, vm.state.value.flags)
    assertEquals(2, vm.state.value.totalFlags)
    vm.selectWord(0, 0)
    vm.confirm()
    val after = vm.idle()
    assertEquals(1, after.flags)
    assertEquals(1, after.totalFlags)
    assertEquals(WordLevel.OK, after.lines[0].words[0].level)
    assertEquals("okla", after.lines[0].words[0].text)
    assertEquals(WordLevel.OK, stored(row).lines[0].words[0].level)
  }

  @Test
  fun suggestionNeverAppliedAutomatically() {
    runBlocking { memory.record("okla", "okula") }
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    val state = vm.idle()
    assertEquals(listOf("okla", "okula"), state.suggestions.map { it.text })
    assertEquals("okla", state.lines[0].words[0].text)
    assertEquals(WordLevel.CHECK, state.lines[0].words[0].level)
    assertEquals("okla", stored(row).lines[0].words[0].text)
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(row))
  }

  @Test
  fun applySuggestionRecordsCorrection() {
    val row = addPage(0, recognized(listOf("sis" to WordLevel.CHECK, "var" to WordLevel.OK)))
    runBlocking { lexicon.add("şiş", UserLexicon.SOURCE_ADDED) }
    val vm = viewModel()
    vm.selectWord(0, 0)
    val offered = vm.idle().suggestions
    val pick = offered.single { it.source == SuggestionSource.USER_WORD }
    assertEquals("şiş", pick.text)
    vm.applySuggestion(pick)
    val after = vm.idle()
    assertEquals("şiş", after.lines[0].words[0].text)
    assertEquals(WordLevel.OK, after.lines[0].words[0].level)
    assertEquals(0, after.flags)
    assertEquals("şiş", stored(row).lines[0].words[0].text)
    // The pair is remembered, so the same mistake is offered this correction next time.
    assertEquals(listOf("şiş"), runBlocking { memory.suggestions("Sis") })
  }

  @Test
  fun addToDictionaryRaisesLaterPages() {
    addPage(0, recognized(listOf("Kadıköy" to WordLevel.CHECK)))
    addPage(1, recognized(listOf("KADIKOY" to WordLevel.CHECK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.addToDictionary()
    val first = vm.idle()
    assertEquals(0, first.flags)
    assertTrue(first.inDictionary)
    assertTrue(runBlocking { lexicon.contains("KADIKÖY") })
    // On the next page the recognizer's "KADIKOY" is offered the dictionary form, never applied.
    vm.goToPage(1)
    vm.selectWord(0, 0)
    val second = vm.idle()
    assertTrue(second.suggestions.any { it.text == "KADIKÖY" && it.source == SuggestionSource.USER_WORD })
    assertEquals("KADIKOY", second.lines[0].words[0].text)
  }

  @Test
  fun addToDictionaryWithAWrittenWordStoresAndLearnsOnlyTheWrittenWord() {
    addPage(0, recognized(listOf("kaiem" to WordLevel.CHECK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.addWordToDictionary(" kalem ")
    val changed = vm.idle()
    assertEquals("kalem", changed.lines[0].words[0].text)
    assertEquals(0, changed.flags)
    assertTrue(runBlocking { lexicon.contains("kalem") })
    assertFalse(runBlocking { lexicon.contains("kaiem") })
    // Stored as the reader's own addition, not as a correction.
    assertEquals(listOf(UserLexicon.SOURCE_ADDED), runBlocking { db.userWordDao().all() }.filter { it.word == "kalem" }.map { it.source })
    // Undo takes the written word back out of the dictionary with the page change.
    vm.undo(changed.undo)
    val undone = vm.idle()
    assertEquals("kaiem", undone.lines[0].words[0].text)
    assertFalse(runBlocking { lexicon.contains("kalem") })
  }

  @Test
  fun nextFlagCyclesAcrossPages() {
    addPage(0, recognized(listOf("a" to WordLevel.OK, "b" to WordLevel.CHECK)))
    addPage(1, recognized(listOf("c" to WordLevel.OK), listOf("d" to WordLevel.UNREADABLE)))
    addPage(2, null)
    addPage(3, recognized(listOf("e" to WordLevel.CHECK)))
    val vm = viewModel()
    vm.nextFlag()
    assertEquals(0 to WordRef(0, 1), vm.idle().let { it.page to it.selected })
    vm.nextFlag()
    assertEquals(1 to WordRef(1, 0), vm.idle().let { it.page to it.selected })
    vm.nextFlag()
    assertEquals(3 to WordRef(0, 0), vm.idle().let { it.page to it.selected })
    vm.nextFlag()
    assertEquals(0 to WordRef(0, 1), vm.idle().let { it.page to it.selected })
    assertEquals(4, vm.state.value.pageCount)
    assertEquals(3, vm.state.value.totalFlags)
  }

  @Test
  fun pageStateMovesNotReviewedPartialReviewed() {
    val first = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "xq" to WordLevel.UNREADABLE)))
    val clean = addPage(1, recognized(listOf("ev" to WordLevel.OK)))
    val vm = viewModel()
    assertEquals(ReviewState.NOT_REVIEWED, vm.state.value.reviewState)
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(first))
    vm.selectWord(0, 0)
    vm.confirm()
    assertEquals(ReviewState.PARTIAL, vm.idle().reviewState)
    assertEquals(ReviewState.PARTIAL.name, reviewState(first))
    vm.selectWord(0, 1)
    vm.editLine(0, "okla kalem")
    assertEquals(ReviewState.REVIEWED, vm.idle().reviewState)
    assertEquals(ReviewState.REVIEWED.name, reviewState(first))
    // Seeing a page with nothing marked is not a review: only a user's action reviews a page.
    vm.goToPage(1)
    val shown = vm.idle()
    assertEquals(ReviewState.NOT_REVIEWED, shown.reviewState)
    assertEquals(0, shown.flags)
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(clean))
    vm.selectWord(0, 0)
    vm.confirm()
    vm.idle()
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(clean))
  }

  @Test
  fun editsPersistToRecognitionJson() {
    val row = addPage(0, recognized(listOf("Bugün" to WordLevel.OK, "okla" to WordLevel.CHECK), listOf("gittim" to WordLevel.OK)))
    val vm = viewModel()
    vm.editLine(0, "Bugün okula")
    vm.editLine(1, "eve gittim")
    val state = vm.idle()
    val saved = stored(row)
    assertEquals(state.lines, saved.lines)
    assertEquals(listOf("Bugün", "okula"), saved.lines[0].words.map { it.text })
    assertEquals(rect(170f, 100f, 270f, 140f), saved.lines[0].words[1].quad)
    assertEquals(listOf("eve", "gittim"), saved.lines[1].words.map { it.text })
    assertEquals("handwriting-tr", saved.recognizerId)
    assertEquals("latin-v5:1;t=0.8/0.45", saved.recognizerVersion)
    // The correction is remembered, and the local error rate compares the first reading with the corrected text.
    assertEquals(listOf("okula"), runBlocking { memory.suggestions("okla") })
    val accuracy = state.accuracy!!
    assertTrue(accuracy.cer > 0.0)
    assertEquals(2.0 / 4, accuracy.wer, 1e-9)
    // A new view model reads the saved words, not the first reading.
    val reopened = viewModel()
    assertEquals(saved.lines, reopened.state.value.lines)
    assertFalse(File(repo.files.sessionDir(session.id), row.recognitionName + ".part").exists())
  }

  @Test
  fun replaceWordKeepsItsBoxAndIsRemembered() {
    val row = addPage(0, recognized(listOf("firçalarken" to WordLevel.CHECK, "Gülteri" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.replaceWord("fırçalarken")
    val state = vm.idle()
    assertEquals(listOf("fırçalarken", "Gülteri"), state.lines[0].words.map { it.text })
    assertEquals(rect(50f, 100f, 150f, 140f), state.lines[0].words[0].quad)
    assertEquals(WordLevel.OK, state.lines[0].words[0].level)
    assertEquals("fırçalarken", stored(row).lines[0].words[0].text)
    assertEquals(listOf("fırçalarken"), runBlocking { memory.suggestions("firçalarken") })
    // A correction is offered again but never enters the dictionary by itself.
    assertFalse(runBlocking { lexicon.contains("FIRÇALARKEN") })
    assertEquals(emptyList<String>(), state.addedWords)
  }

  @Test
  fun replaceWordWithTwoWordsSplitsTheLine() {
    addPage(0, recognized(listOf("Gülterikilerde" to WordLevel.CHECK, "reçel" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.replaceWord("Gülteri  kilerde")
    val words = vm.idle().lines[0].words
    assertEquals(listOf("Gülteri", "kilerde", "reçel"), words.map { it.text })
    assertTrue(words.all { it.level == WordLevel.OK })
  }

  @Test
  fun splittingOneWordKeepsFlaggedNeighbourAndAddsNoWordToTheDictionary() {
    val row = addPage(0, recognized(listOf("Gülterikilerde" to WordLevel.CHECK, "xq" to WordLevel.UNREADABLE, "reçel" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.replaceWord("Gülteri kilerde")
    val state = vm.idle()
    val words = state.lines[0].words
    assertEquals(listOf("Gülteri", "kilerde", "xq", "reçel"), words.map { it.text })
    // The two new words share the first word's box; "xq" keeps its box and its Unreadable mark.
    assertEquals(50f, words[0].quad.topLeft.x, 1e-3f)
    assertEquals(150f, words[1].quad.topRight.x, 1e-3f)
    assertEquals(WordLevel.UNREADABLE, words[2].level)
    assertEquals(rect(170f, 100f, 270f, 140f), words[2].quad)
    assertEquals(1, state.flags)
    assertEquals(ReviewState.PARTIAL.name, reviewState(row))
    assertEquals(emptyList<String>(), runBlocking { lexicon.all() })
  }

  @Test
  fun lineEditWithNewWordCountKeepsUntouchedMarksAndAddsNoWordToTheDictionary() {
    val words =
      listOf("Ali" to WordLevel.OK, "kq" to WordLevel.CHECK, "ev" to WordLevel.OK, "xq" to WordLevel.UNREADABLE, "de" to WordLevel.OK)
    addPage(0, recognized(words))
    val vm = viewModel()
    vm.editLine(0, "Ali kq evde xq")
    val state = vm.idle()
    val edited = state.lines[0].words
    assertEquals(listOf("Ali", "kq", "evde", "xq"), edited.map { it.text })
    assertEquals(listOf(WordLevel.OK, WordLevel.CHECK, WordLevel.OK, WordLevel.UNREADABLE), edited.map { it.level })
    assertEquals(2, state.flags)
    // "xq" stays between them, so "evde" takes the box of the word it replaced and "de" goes.
    assertEquals(rect(290f, 100f, 390f, 140f), edited[2].quad)
    assertEquals(rect(410f, 100f, 510f, 140f), edited[3].quad)
    // A word typed with a slip ("evde" for "ev de") is not added to the dictionary unasked.
    assertEquals(emptyList<String>(), runBlocking { lexicon.all() })
  }

  @Test
  fun lineEditWithSameWordCountRemembersNoShiftedWords() {
    addPage(0, recognized(listOf("Bu" to WordLevel.OK, "gün" to WordLevel.CHECK, "hava" to WordLevel.CHECK, "güzel" to WordLevel.OK)))
    val vm = viewModel()
    vm.editLine(0, "Bugün hava çok güzel")
    val edited = vm.idle().lines[0].words
    assertEquals(listOf("Bugün", "hava", "çok", "güzel"), edited.map { it.text })
    assertEquals(rect(290f, 100f, 390f, 140f), edited[1].quad)
    assertEquals(WordLevel.CHECK, edited[1].level)
    assertEquals(rect(410f, 100f, 510f, 140f), edited[3].quad)
    // A merge and an insertion say nothing about how one word is misread.
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("gün") })
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("hava") })
    assertEquals(emptyList<String>(), runBlocking { lexicon.all() })
  }

  @Test
  fun lineEditorIsToldOnlyAboutAStoredLine() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    val vm = viewModel()
    val part = File(repo.files.sessionDir(session.id), row.recognitionName + ScanFiles.PART_SUFFIX)
    File(part, "blocker").apply { parentFile!!.mkdirs() }.writeText("x")
    vm.editLine(0, "okula ev")
    val failed = vm.idle()
    assertTrue(failed.saveFailed)
    assertNull(failed.savedLine)
    part.deleteRecursively()
    vm.editLine(0, "okula ev")
    val stored = vm.idle()
    assertEquals("okula", stored.lines[0].words[0].text)
    assertEquals(SavedLine(review = stored.review, page = 0, line = 0, seq = 1), stored.savedLine)
    // Applying the same text again stores nothing new but still reports the line, so its editor closes.
    vm.editLine(0, "okula ev")
    assertEquals(SavedLine(review = stored.review, page = 0, line = 0, seq = 2), vm.idle().savedLine)
  }

  @Test
  fun lineEditFixingNeighbouringWordsRemembersEachOne() {
    addPage(0, recognized(listOf("Mebmet" to WordLevel.CHECK, "gelđi" to WordLevel.CHECK, "bugün" to WordLevel.OK)))
    val vm = viewModel()
    vm.editLine(0, "Mehmet geldi bugün")
    assertEquals(listOf("Mehmet", "geldi", "bugün"), vm.idle().lines[0].words.map { it.text })
    assertEquals(listOf("Mehmet"), runBlocking { memory.suggestions("Mebmet") })
    assertEquals(listOf("geldi"), runBlocking { memory.suggestions("gelđi") })
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("bugün") })
  }

  @Test
  fun failedWriteAddsNothingToTheDictionary() {
    val row = addPage(0, recognized(listOf("Hasan'ın" to WordLevel.CHECK)))
    val vm = viewModel()
    val part = File(repo.files.sessionDir(session.id), row.recognitionName + ScanFiles.PART_SUFFIX)
    File(part, "blocker").apply { parentFile!!.mkdirs() }.writeText("x")
    vm.selectWord(0, 0)
    vm.addToDictionary()
    assertTrue(vm.idle().saveFailed)
    assertFalse(runBlocking { lexicon.contains("Hasan'ın") })
  }

  @Test
  fun reviewStateFailureIsShownWithTheStoredWords() {
    addPage(0, recognized(listOf("okla" to WordLevel.CHECK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.idle()
    // The words file can still be written; the database refuses the page update, as a full one does.
    db.openHelper.writableDatabase.execSQL(
      "CREATE TRIGGER refuse_page_update BEFORE UPDATE ON scan_pages BEGIN SELECT RAISE(ABORT, 'full'); END",
    )
    vm.confirm()
    val state = vm.idle()
    // The words were stored: the message must not ask the user to do the correction again.
    assertFalse(state.saveFailed)
    assertTrue(state.stateSaveFailed)
    assertEquals(WordLevel.OK, state.lines[0].words[0].level)
    vm.dismissSaveError()
    assertFalse(vm.idle().stateSaveFailed)
  }

  @Test
  fun imagesAreReleasedOnlyAfterTheirWorkEndsAndNoneStartAfterClose() {
    addPage(0, recognized(listOf("a" to WordLevel.OK)))
    addPage(1, recognized(listOf("b" to WordLevel.OK)))
    val started = java.util.concurrent.atomic.AtomicInteger()
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    val finishedAtRelease = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
    val running = java.util.concurrent.CountDownLatch(1)
    val images =
      object : ReviewPageImage {
        override suspend fun image(
          session: ScanSessionEntity,
          page: ScanPageEntity,
        ): File? {
          started.incrementAndGet()
          running.countDown()
          // Like a native step that sees the cancel token only when it ends.
          kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { kotlinx.coroutines.delay(300) }
          finished.set(true)
          return null
        }

        override fun release() {
          finishedAtRelease.set(finished.get())
        }
      }
    // Holds the action queue inside a selection, so the page change is still queued at the close.
    val inSelect = java.util.concurrent.CountDownLatch(1)
    val gate = java.util.concurrent.CountDownLatch(1)
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        viewModelFactory {
          initializer {
            ReviewViewModel(
              sessionId = session.id,
              repo = repo,
              suggestions =
                SuggestionEngine(memory, lexicon) {
                  inSelect.countDown()
                  gate.await(5, java.util.concurrent.TimeUnit.SECONDS)
                  null
                },
              lexicon = lexicon,
              memory = memory,
              pageImage = images,
              scope = scope,
            )
          }
        },
      )[ReviewViewModel::class.java]
    assertTrue(running.await(5, java.util.concurrent.TimeUnit.SECONDS))
    vm.selectWord(0, 0)
    assertTrue(inSelect.await(5, java.util.concurrent.TimeUnit.SECONDS))
    vm.goToPage(1)
    store.clear()
    gate.countDown()
    val deadline = System.currentTimeMillis() + 5_000
    while (finishedAtRelease.get() == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
    assertEquals(true, finishedAtRelease.get())
    // The page change queued before the close made no image.
    assertEquals(1, started.get())
  }

  @Test
  fun failedWriteLeavesPageAndMemoryUnchanged() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    val vm = viewModel()
    // A directory where the temporary file must go makes every write fail, as a full disk does.
    val part = File(repo.files.sessionDir(session.id), row.recognitionName + ScanFiles.PART_SUFFIX)
    File(part, "blocker").apply { parentFile!!.mkdirs() }.writeText("x")
    vm.selectWord(0, 0)
    vm.replaceWord("okula")
    val failed = vm.idle()
    assertTrue(failed.saveFailed)
    assertEquals("okla", failed.lines[0].words[0].text)
    assertEquals(WordLevel.CHECK, failed.lines[0].words[0].level)
    assertEquals(1, failed.flags)
    assertEquals("okla", stored(row).lines[0].words[0].text)
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(row))
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("okla") })
    assertFalse(runBlocking { lexicon.contains("okula") })
    vm.dismissSaveError()
    assertFalse(vm.idle().saveFailed)
    // Once space is back, the same correction is stored.
    part.deleteRecursively()
    vm.replaceWord("okula")
    assertEquals("okula", vm.idle().lines[0].words[0].text)
    assertEquals("okula", stored(row).lines[0].words[0].text)
  }

  @Test
  fun correctionQueuedBeforeCloseIsStillStored() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK)))
    val store = ViewModelStore()
    val vm =
      ViewModelProvider(
        store,
        viewModelFactory {
          initializer {
            ReviewViewModel(
              sessionId = session.id,
              repo = repo,
              suggestions = SuggestionEngine(memory, lexicon) { null },
              lexicon = lexicon,
              memory = memory,
              pageImage = { _, _ -> null },
              scope = scope,
            )
          }
        },
      )[ReviewViewModel::class.java]
    runBlocking { vm.awaitIdle() }
    vm.selectWord(0, 0)
    vm.confirm()
    // The screen closes at once; the queued confirm still reaches the file and the page row.
    store.clear()
    val deadline = System.currentTimeMillis() + 5_000
    while (reviewState(row) != ReviewState.REVIEWED.name && System.currentTimeMillis() < deadline) Thread.sleep(20)
    assertEquals(ReviewState.REVIEWED.name, reviewState(row))
    assertEquals(WordLevel.OK, stored(row).lines[0].words[0].level)
  }

  @Test
  fun pagesWithoutRecognitionShowNoText() {
    addPage(0, null)
    val vm = viewModel()
    val state = vm.state.value
    assertTrue(state.loaded)
    assertFalse(state.hasRecognition)
    assertEquals(emptyList<RecognizedLine>(), state.lines)
    vm.nextFlag()
    assertNull(vm.idle().selected)
  }

  private class FakeRewrite : ReviewRewrite {
    val progress = MutableStateFlow<ExportProgress?>(null)
    val cancelled = mutableListOf<String>()

    override fun start(sessionId: String): Boolean {
      progress.value = ExportProgress.Page(0, 1, ExportStage.WRITING)
      return true
    }

    override fun progress(sessionId: String): Flow<ExportProgress?> = progress

    override fun cancel(sessionId: String): Boolean {
      cancelled += sessionId
      progress.value = ExportProgress.Failed(ExportFailure.CANCELLED)
      return true
    }
  }

  private fun bookViewModel(rewrite: ReviewRewrite): ReviewViewModel {
    addPage(0, recognized(listOf("Sevgili" to WordLevel.OK)))
    runBlocking {
      db.bookDao().insert(BookEntity("book-1", "Defter", "book-1.pdf", "sha", 1, 1, 0L, null, null))
      db.scanSessionDao().update(repo.session(session.id)!!.copy(bookId = "book-1"))
    }
    return ReviewViewModel(
      sessionId = session.id,
      repo = repo,
      suggestions = SuggestionEngine(memory, lexicon) { null },
      lexicon = lexicon,
      memory = memory,
      pageImage = { _, _ -> null },
      scope = scope,
      rewriter = rewrite,
    ).also { runBlocking { it.awaitIdle() } }
  }

  private fun ReviewViewModel.awaitRewrite(wanted: RewriteState): ReviewUiState =
    runBlocking {
      withTimeout(5_000) {
        while (idle().rewrite != wanted) delay(10)
      }
      state.value
    }

  @Test
  fun rewriteOnAFullDiskSaysSoAndAStopIsReportedOnce() {
    val rewrite = FakeRewrite()
    val vm = bookViewModel(rewrite)
    assertTrue(vm.idle().hasBook)

    vm.updatePdf()
    vm.awaitRewrite(RewriteState.RUNNING)
    rewrite.progress.value = ExportProgress.Failed(ExportFailure.NO_SPACE)
    vm.awaitRewrite(RewriteState.NO_SPACE)
    vm.rewriteShown()
    vm.awaitRewrite(RewriteState.IDLE)

    vm.updatePdf()
    vm.awaitRewrite(RewriteState.RUNNING)
    vm.awaitStoppable(true)
    vm.cancelRewrite()
    vm.awaitRewrite(RewriteState.STOPPED)
    assertEquals(listOf(session.id), rewrite.cancelled)
    vm.rewriteShown()
    vm.awaitRewrite(RewriteState.IDLE)

    vm.updatePdf()
    vm.awaitRewrite(RewriteState.RUNNING)
    rewrite.progress.value = ExportProgress.Failed(ExportFailure.WRITE_FAILED)
    vm.awaitRewrite(RewriteState.FAILED)
  }

  private fun ReviewViewModel.awaitStoppable(wanted: Boolean): ReviewUiState =
    runBlocking {
      withTimeout(5_000) {
        while (idle().rewriteStoppable != wanted) delay(10)
      }
      state.value
    }

  @Test
  fun rewriteThatReplacesTheBookOffersNoStop() {
    val rewrite = FakeRewrite()
    val vm = bookViewModel(rewrite)

    vm.updatePdf()
    vm.awaitRewrite(RewriteState.RUNNING)
    vm.awaitStoppable(true)
    // The new PDF is written; it is now checked and replaces the book's file.
    rewrite.progress.value = ExportProgress.Page(1, 1, ExportStage.VERIFYING)
    vm.awaitStoppable(false)
    vm.cancelRewrite()
    runBlocking { vm.awaitIdle() }

    assertTrue(rewrite.cancelled.isEmpty())
    assertEquals(RewriteState.RUNNING, vm.idle().rewrite)
  }

  @Test
  fun reviewRebuiltAfterTheProcessEndedOpensOnTheSavedPage() {
    addPage(0, recognized(listOf("a" to WordLevel.OK)))
    addPage(1, recognized(listOf("b" to WordLevel.CHECK)))
    addPage(2, recognized(listOf("c" to WordLevel.OK)))
    val saved = SavedStateHandle()
    val first = viewModel(startPage = 0, savedState = saved)
    first.goToPage(2)
    assertEquals(2, first.idle().page)
    assertEquals(2, saved.get<Int>(ReviewViewModel.KEY_SHOWN))
    // The route still says page 0; the page shown before wins.
    val rebuilt = viewModel(startPage = 0, savedState = saved)
    assertEquals(2, rebuilt.state.value.page)
    assertEquals("c", rebuilt.state.value.lines[0].words[0].text)
  }

  @Test
  fun savedLineNamesTheReviewItCameFrom() {
    addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    val first = viewModel()
    first.editLine(0, "okula ev")
    val a = first.idle().savedLine!!
    val second = viewModel()
    second.editLine(0, "okul ev")
    val b = second.idle().savedLine!!
    // A review made again starts its count over, so the screen tells it apart by its name.
    assertEquals(1, a.seq)
    assertEquals(1, b.seq)
    assertTrue(a.review != b.review)
  }

  @Test
  fun mergeNextToAnInsertionRemembersNoPairs() {
    addPage(0, recognized(listOf("Bu" to WordLevel.CHECK, "gün" to WordLevel.CHECK, "güzel" to WordLevel.OK)))
    val vm = viewModel()
    vm.editLine(0, "Bugün çok güzel")
    assertEquals(listOf("Bugün", "çok", "güzel"), vm.idle().lines[0].words.map { it.text })
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("gün") })
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("Bu") })
  }

  @Test
  fun undoTakesBackWordsStateMemoryAndNewDictionaryWords() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    runBlocking { lexicon.add("ev", UserLexicon.SOURCE_ADDED) }
    val vm = viewModel()
    assertEquals(0, vm.state.value.undo)
    vm.selectWord(0, 0)
    vm.addWordToDictionary("okula")
    val changed = vm.idle()
    assertTrue(changed.undo > 0)
    assertEquals(listOf("okula"), changed.addedWords)
    assertEquals(ReviewState.REVIEWED.name, reviewState(row))
    assertEquals(listOf("okula"), runBlocking { memory.suggestions("okla") })
    assertTrue(runBlocking { lexicon.contains("okula") })
    vm.undo(changed.undo)
    val undone = vm.idle()
    assertEquals(0, undone.undo)
    assertEquals("okla", undone.lines[0].words[0].text)
    assertEquals(WordLevel.CHECK, undone.lines[0].words[0].level)
    assertEquals(1, undone.flags)
    assertEquals("okla", stored(row).lines[0].words[0].text)
    assertEquals(WordLevel.CHECK, stored(row).lines[0].words[0].level)
    assertEquals(ReviewState.NOT_REVIEWED.name, reviewState(row))
    assertEquals(emptyList<String>(), runBlocking { memory.suggestions("okla") })
    assertFalse(runBlocking { lexicon.contains("okula") })
    // A word the dictionary had before the change stays.
    assertTrue(runBlocking { lexicon.contains("ev") })
  }

  @Test
  fun undoOfAnEarlierChangeDoesNothingAndTheLastOneReturnsToItsPage() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "xq" to WordLevel.UNREADABLE)))
    addPage(1, recognized(listOf("b" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.confirm()
    val first = vm.idle().undo
    vm.selectWord(0, 1)
    vm.confirm()
    val second = vm.idle().undo
    assertTrue(second > first)
    vm.undo(first)
    assertEquals(0, vm.idle().flags)
    // The last change is taken back on the page it was made on, which is shown again.
    vm.goToPage(1)
    vm.undo(second)
    val undone = vm.idle()
    assertEquals(0, undone.page)
    assertEquals(1, undone.flags)
    assertEquals(WordLevel.UNREADABLE, stored(row).lines[0].words[1].level)
    assertEquals(WordLevel.OK, stored(row).lines[0].words[0].level)
    assertEquals(ReviewState.PARTIAL.name, reviewState(row))
  }

  @Test
  fun otherPagesAreCountedButOnlyTheShownPageIsHeld() {
    addPage(0, recognized(listOf("a" to WordLevel.CHECK)))
    addPage(1, recognized(listOf("b" to WordLevel.OK)))
    addPage(2, recognized(listOf("c" to WordLevel.CHECK, "d" to WordLevel.UNREADABLE)))
    val vm = viewModel(startPage = 1)
    val state = vm.state.value
    assertEquals(1, state.page)
    assertEquals(0, state.flags)
    assertEquals(3, state.totalFlags)
    // "Next mark" reads a page that is not held when it has marks.
    vm.nextFlag()
    val next = vm.idle()
    assertEquals(2, next.page)
    assertEquals(WordRef(0, 0), next.selected)
    // A correction on a page shown again keeps the difference to its first reading.
    vm.confirm()
    vm.goToPage(0)
    vm.goToPage(2)
    vm.selectWord(0, 1)
    vm.replaceWord("ev")
    assertTrue(vm.idle().accuracy != null)
    // A page left is read again from storage when shown again, so its words were not held.
    vm.goToPage(0)
    vm.idle()
    File(repo.files.sessionDir(session.id), ScanFiles.recognitionName("p2", 1))
      .writeText(RecognizedPageJson.encode(recognized(listOf("yeni" to WordLevel.OK))))
    vm.goToPage(2)
    assertEquals("yeni", vm.idle().lines[0].words[0].text)
  }

  @Test
  fun markCountReachesTheScreenOnceWhenEveryPageIsCounted() {
    addPage(0, recognized(listOf("a" to WordLevel.OK)))
    for (i in 1..6) addPage(i, recognized(listOf("w$i" to WordLevel.CHECK)))
    val seen = Collections.synchronizedList(ArrayList<ReviewUiState>())
    val vm =
      ReviewViewModel(
        sessionId = session.id,
        repo = repo,
        suggestions = SuggestionEngine(memory, lexicon) { null },
        lexicon = lexicon,
        memory = memory,
        pageImage = { _, _ -> null },
        scope = scope,
      )
    val watcher = scope.launch(Dispatchers.Unconfined) { vm.state.collect { seen += it } }
    val done = vm.idle()
    watcher.cancel()
    assertFalse(done.counting)
    assertEquals(6, done.totalFlags)
    val loaded = synchronized(seen) { seen.filter { it.loaded } }
    // Until every page is counted the state says so, so a partial total is never shown as final.
    assertTrue(loaded.all { it.counting || it.totalFlags == 6 })
  }

  @Test
  fun everyNextMarkResultIsReportedEvenWithoutANewSelection() {
    addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    val vm = viewModel()
    assertEquals(0, vm.state.value.flagJump)
    vm.nextFlag()
    val first = vm.idle()
    assertEquals(WordRef(0, 0), first.selected)
    assertTrue(first.flagFound)
    // The only mark again: the selection stays, but the result is a new one.
    vm.nextFlag()
    val again = vm.idle()
    assertEquals(WordRef(0, 0), again.selected)
    assertTrue(again.flagFound)
    assertTrue(again.flagJump > first.flagJump)
    vm.confirm()
    vm.nextFlag()
    val none = vm.idle()
    assertFalse(none.flagFound)
    assertTrue(none.flagJump > again.flagJump)
  }

  @Test
  fun failedUndoIsOfferedAgainAndWorksOnceThereIsSpace() {
    val row = addPage(0, recognized(listOf("okla" to WordLevel.CHECK, "ev" to WordLevel.OK)))
    val vm = viewModel()
    vm.selectWord(0, 0)
    vm.replaceWord("okula")
    val changed = vm.idle()
    // A directory where the temporary file must go makes every write fail, as a full disk does.
    val part = File(repo.files.sessionDir(session.id), row.recognitionName + ScanFiles.PART_SUFFIX)
    File(part, "blocker").apply { parentFile!!.mkdirs() }.writeText("x")
    vm.undo(changed.undo)
    val failed = vm.idle()
    assertTrue(failed.saveFailed)
    assertTrue(failed.undo > changed.undo)
    assertEquals("okula", stored(row).lines[0].words[0].text)
    vm.dismissSaveError()
    part.deleteRecursively()
    // The earlier offer no longer names the change; the new one does.
    vm.undo(changed.undo)
    assertEquals("okula", vm.idle().lines[0].words[0].text)
    vm.undo(failed.undo)
    val undone = vm.idle()
    assertEquals(0, undone.undo)
    assertEquals("okla", stored(row).lines[0].words[0].text)
  }
}
