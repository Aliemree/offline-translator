package dev.davidv.translator.library.scan.review

import android.util.Log
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.export.ExportFailure
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ScanExportRunner
import dev.davidv.translator.library.scan.lexicon.CerWer
import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.LocalAccuracy
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.scan.session.processRequest
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/** Line [line] of page [page] was stored; [seq] grows with every stored line edit of the review. */
data class SavedLine(
  val page: Int,
  val line: Int,
  val seq: Int,
)

/** A word on the shown page: its line and its place in that line. */
data class WordRef(
  val line: Int,
  val word: Int,
)

/**
 * What the review screen shows. [page] is 0-based of [pageCount]; [lines] are the shown page's
 * words with boxes in processed-page pixels of [width] x [height], drawn over [image] (null while it
 * is made, or when it cannot be). [flags] counts the page's words still marked Check or Unreadable,
 * [totalFlags] those of every page. [accuracy] is the difference between the page's first reading
 * in this review and its current text, null until the text changed. [saveFailed] is true after a
 * change could not be written; the page then still shows what is stored. [stateSaveFailed] is true
 * when the words were stored but the page's review state could not be. [savedLine] names the last
 * line edit that was stored, so the screen closes that line's editor whatever composition is shown.
 * [hasBook] says that the session's PDF is a library book, which [ReviewViewModel.updatePdf] can
 * write again with the corrections; [rewrite] is where that stands. [textModeAvailable] says a
 * Text PDF can be made on this device.
 */
data class ReviewUiState(
  val loaded: Boolean = false,
  val missing: Boolean = false,
  val page: Int = 0,
  val pageCount: Int = 0,
  val hasRecognition: Boolean = false,
  val image: File? = null,
  val imageLoading: Boolean = false,
  val width: Int = 0,
  val height: Int = 0,
  val lines: List<RecognizedLine> = emptyList(),
  val selected: WordRef? = null,
  val suggestions: List<Suggestion> = emptyList(),
  val inDictionary: Boolean = false,
  val flags: Int = 0,
  val totalFlags: Int = 0,
  val reviewState: ReviewState = ReviewState.NOT_REVIEWED,
  val accuracy: CerWer? = null,
  val saveFailed: Boolean = false,
  val stateSaveFailed: Boolean = false,
  val savedLine: SavedLine? = null,
  val hasBook: Boolean = false,
  val rewrite: RewriteState = RewriteState.IDLE,
  val rewriteStoppable: Boolean = false,
  val textModeAvailable: Boolean = false,
) {
  /** The box of the selected word, for the highlight on the image. */
  val selectedQuad: DocumentQuad?
    get() = selected?.let { lines.getOrNull(it.line)?.words?.getOrNull(it.word)?.quad }
}

/**
 * Where writing the book's PDF again stands; [DONE], [FAILED], [NO_SPACE] (the device's storage
 * is too full for the new PDF) and [STOPPED] (the reader stopped it; the book is unchanged) last
 * until the screen has shown them.
 */
enum class RewriteState { IDLE, RUNNING, DONE, FAILED, NO_SPACE, STOPPED }

/** Writes a finished session's book again ([dev.davidv.translator.library.scan.export.ScanExportRunner.startRewrite]). */
interface ReviewRewrite {
  /** Starts the rewrite of [sessionId]; false when an export or rewrite of it already runs. */
  fun start(sessionId: String): Boolean

  /** Progress of [sessionId]'s export or rewrite, null while none ran. */
  fun progress(sessionId: String): Flow<ExportProgress?>

  /** Stops the rewrite of [sessionId] while it can still be stopped; returns whether it was. */
  fun cancel(sessionId: String): Boolean = false
}

/** Makes or finds the processed image of a page; null when it cannot be had. */
fun interface ReviewPageImage {
  suspend fun image(
    session: ScanSessionEntity,
    page: ScanPageEntity,
  ): File?

  /** Deletes the images made only for this review; called once when the review is closed. */
  fun release() = Unit
}

/**
 * The handwriting review of one scan session: page by page, the recognized words with their marks,
 * suggestions for the selected word, and the user's corrections.
 *
 * Every change is written at once to the page's recognition file (`rec_<page>_v<version>.json`,
 * through a `.part` file and a rename) and to the page's review state: `PARTIAL` after a change
 * while marks remain, `REVIEWED` after a change that leaves no mark. Only a user's action reviews a
 * page; a page shown with no marks keeps its state. The shown words change only after the file is
 * written; when the write fails the page stays as stored and [ReviewUiState.saveFailed] is set.
 * Suggestions are only listed; a word changes only by [confirm], [addToDictionary],
 * [applySuggestion], [replaceWord] or [editLine]. After a change is stored, the correction goes to
 * the correction memory and the words the user wrote to the user dictionary, both on the device
 * only; words the user did not touch are never added.
 *
 * Actions run one after another in [scope], which outlives the screen: actions queued before the
 * screen closed still run, then the review's own images are released.
 */
class ReviewViewModel(
  private val sessionId: String,
  private val repo: ScanRepository,
  private val suggestions: SuggestionEngine,
  private val lexicon: UserLexicon,
  private val memory: CorrectionMemory,
  startPage: Int = 0,
  private val pageImage: ReviewPageImage = ReviewPageImage { _, page -> existingProcessed(repo, page) },
  scope: CoroutineScope? = null,
  private val rewriter: ReviewRewrite? = null,
  private val textModeAvailable: () -> Boolean = { false },
) : ViewModel() {
  private val job: CompletableJob = SupervisorJob(scope?.coroutineContext?.get(Job))
  private val work = (scope ?: CoroutineScope(Dispatchers.Main.immediate)) + job
  private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)
  private val mutableState = MutableStateFlow(ReviewUiState())
  val state: StateFlow<ReviewUiState> = mutableState.asStateFlow()

  private class PageData(
    var row: ScanPageEntity,
    var recognized: RecognizedPage?,
    val firstText: String?,
  )

  private var session: ScanSessionEntity? = null
  private val pages = ArrayList<PageData>()
  private var current = 0
  private var selected: WordRef? = null
  private var shownSuggestions: List<Suggestion> = emptyList()
  private var inDictionary = false
  private var image: File? = null
  private var imageLoading = false
  private var imageJob: Job? = null
  private var saveFailed = false
  private var stateSaveFailed = false
  private var savedLine: SavedLine? = null
  private var rewrite = RewriteState.IDLE

  // Whether the running rewrite can still be stopped: not once the new PDF is checked and replaces
  // the book's file, and not while a stop is under way.
  private var rewriteStoppable = false
  private var rewriteJob: Job? = null
  private var textMode = false

  init {
    work.launch {
      for (action in actions) {
        try {
          action()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // Words and file names never reach the log; only what failed.
          Log.w(TAG, "Review action failed: ${e.javaClass.simpleName}")
        }
      }
      // The queue is closed and drained: the screen is gone. A page image still being made
      // (cancelled, finishing its native step) ends first, so release removes everything it wrote.
      withContext(NonCancellable) {
        imageJob?.join()
        pageImage.release()
      }
    }
    enqueue { load(startPage) }
  }

  fun selectWord(
    line: Int,
    word: Int,
  ) = enqueue { select(WordRef(line, word)) }

  /** Selects the word whose box holds ([x], [y]) in processed-page pixels, or clears the selection. */
  fun selectBox(
    x: Float,
    y: Float,
  ) = enqueue {
    val lines = pages.getOrNull(current)?.recognized?.lines.orEmpty()
    var best: Pair<WordRef, Float>? = null
    lines.forEachIndexed { l, line ->
      line.words.forEachIndexed { w, word ->
        if (contains(word.quad, x, y)) {
          val area = area(word.quad)
          if (best == null || area < best!!.second) best = WordRef(l, w) to area
        }
      }
    }
    select(best?.first)
  }

  /** "Correct": the selected word keeps its text and loses its mark. */
  fun confirm() = enqueue { changeSelected(null) }

  /** Adds the selected word to the user dictionary and removes its mark. */
  fun addToDictionary() =
    enqueue {
      val word = selectedWord() ?: return@enqueue
      // The dictionary learns the word only once its page is stored without the mark.
      if (!changeSelected(null)) return@enqueue
      lexicon.add(word, UserLexicon.SOURCE_ADDED)
      select(selected)
    }

  /** Replaces the selected word by [s] (or confirms it when [s] is its own text) and remembers the correction. */
  fun applySuggestion(s: Suggestion) = enqueue { replaceSelected(s.text) }

  /**
   * Replaces the selected word by the user's own [text] and remembers the correction. One word
   * keeps the box; several words share it, and the rest of the line stays as it is.
   */
  fun replaceWord(text: String) = enqueue { replaceSelected(text) }

  /** Hides the "could not be saved" message. */
  fun dismissSaveError() =
    enqueue {
      saveFailed = false
      stateSaveFailed = false
      publish()
    }

  private suspend fun replaceSelected(text: String) {
    val tokens = ReviewText.tokens(text)
    val ref = selected
    if (tokens.size <= 1 || ref == null) {
      changeSelected(text)
      return
    }
    val data = pages.getOrNull(current) ?: return
    val recognized = data.recognized ?: return
    val line = recognized.lines.getOrNull(ref.line) ?: return
    val word = line.words.getOrNull(ref.word) ?: return
    val edited = ReviewText.splitWord(line, ref.word, tokens)
    if (!store(data, recognized.copy(lines = recognized.lines.replaced(ref.line, edited)))) return
    memory.record(word.text, tokens.joinToString(" "))
    learnWords(tokens, line)
    select(ref)
  }

  /**
   * Replaces line [line] of the shown page by [text] ([ReviewText.applyLineEdit]). Once the line is
   * stored (or nothing needed storing), [ReviewUiState.savedLine] names it with a new sequence
   * number; after a failed write it does not change, so the screen keeps the typed text for
   * another try.
   */
  fun editLine(
    line: Int,
    text: String,
  ) = enqueue {
    if (applyLineEdit(line, text)) {
      savedLine = SavedLine(current, line, (savedLine?.seq ?: 0) + 1)
      publish()
    }
  }

  /** False only when the change could not be written. */
  private suspend fun applyLineEdit(
    line: Int,
    text: String,
  ): Boolean {
    val data = pages.getOrNull(current) ?: return true
    val recognized = data.recognized ?: return true
    val old = recognized.lines.getOrNull(line) ?: return true
    val edited = ReviewText.applyLineEdit(old, text)
    if (edited == old) return true
    if (!store(data, recognized.copy(lines = recognized.lines.replaced(line, edited)))) return false
    val before = old.words.map { it.text }
    val after = edited.words.map { it.text }
    for (gap in ReviewText.gaps(before, after)) {
      val written = after.subList(gap.newStart, gap.newEnd)
      val replaced = before.subList(gap.oldStart, gap.oldEnd)
      // Recognized words written as other words one for one, or one word written as several, are
      // corrections worth offering again; a merge, an insertion or a removal says nothing about
      // how one word is misread.
      when {
        written.size == replaced.size -> replaced.zip(written).forEach { (was, now) -> if (was != now) memory.record(was, now) }
        replaced.size == 1 && written.isNotEmpty() -> memory.record(replaced[0], written.joinToString(" "))
      }
      learnWords(written, old)
    }
    val keep = selected?.takeIf { it.line != line || it.word < edited.words.size }
    select(keep)
    return true
  }

  /** Selects the next marked word after the selection, on this page and then on the following pages, wrapping around. */
  fun nextFlag() =
    enqueue {
      val count = pages.size
      if (count == 0) return@enqueue
      val start = selected
      for (step in 0..count) {
        val index = (current + step) % count
        val lines = pages[index].recognized?.lines ?: continue
        val after = if (step == 0) start else null
        val found = firstFlag(lines, after) ?: if (step == count) firstFlag(lines, null) else null
        if (found != null) {
          if (index != current) show(index)
          select(found)
          return@enqueue
        }
        if (step == count) break
      }
    }

  fun goToPage(n: Int) = enqueue { if (n in pages.indices && n != current) show(n) else publish() }

  /**
   * Writes the session's library book again with every correction stored so far and replaces its
   * file; the reader then shows the corrected text. Runs after the actions queued before it, in the
   * app's export runner, so leaving the screen does not stop it.
   */
  fun updatePdf() =
    enqueue {
      val owner = session ?: return@enqueue
      val runner = rewriter ?: return@enqueue
      if (owner.bookId == null || rewrite == RewriteState.RUNNING) return@enqueue
      if (!runner.start(owner.id)) return@enqueue
      rewrite = RewriteState.RUNNING
      rewriteStoppable = false
      publish()
      rewriteJob?.cancel()
      rewriteJob =
        work.launch {
          runner.progress(owner.id).collect { progress ->
            val next =
              when (progress) {
                is ExportProgress.Done -> RewriteState.DONE
                is ExportProgress.Failed ->
                  when (progress.reason) {
                    ExportFailure.NO_SPACE -> RewriteState.NO_SPACE
                    ExportFailure.CANCELLED -> RewriteState.STOPPED
                    else -> RewriteState.FAILED
                  }
                else -> {
                  val stoppable = ScanExportRunner.stoppable(progress)
                  enqueue {
                    if (rewrite == RewriteState.RUNNING && rewriteStoppable != stoppable) {
                      rewriteStoppable = stoppable
                      publish()
                    }
                  }
                  return@collect
                }
              }
            enqueue {
              rewrite = next
              rewriteStoppable = false
              publish()
            }
            rewriteJob?.cancel()
          }
        }
    }

  /** Stops the running rewrite; the book keeps its file. */
  fun cancelRewrite() =
    enqueue {
      val owner = session ?: return@enqueue
      if (rewrite == RewriteState.RUNNING && rewriteStoppable && rewriter?.cancel(owner.id) == true) {
        rewriteStoppable = false
        publish()
      }
    }

  /** Clears a finished rewrite's result after the screen showed it. */
  fun rewriteShown() =
    enqueue {
      if (rewrite != RewriteState.IDLE && rewrite != RewriteState.RUNNING) {
        rewrite = RewriteState.IDLE
        publish()
      }
    }

  /** Waits until every action queued before this call has run. */
  suspend fun awaitIdle() {
    val done = CompletableDeferred<Unit>()
    actions.send { done.complete(Unit) }
    done.await()
  }

  override fun onCleared() {
    // Queued corrections still run; the loop then ends and the job completes. Only the image of
    // the shown page is no longer needed.
    actions.close()
    imageJob?.cancel()
    job.complete()
  }

  // ---- internals ---------------------------------------------------------------------------

  private fun enqueue(action: suspend () -> Unit) {
    actions.trySend(action)
  }

  private suspend fun load(startPage: Int) {
    val found = repo.session(sessionId)
    if (found == null) {
      mutableState.value = ReviewUiState(loaded = true, missing = true)
      return
    }
    session = found
    textMode = withContext(Dispatchers.IO) { runCatching(textModeAvailable).getOrDefault(false) }
    for (row in repo.pages(sessionId).filter { it.pendingDeleteAt == null }) {
      val recognized = readRecognition(found, row)
      pages += PageData(row, recognized, recognized?.let(::pageText))
    }
    show(startPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
  }

  private suspend fun readRecognition(
    session: ScanSessionEntity,
    row: ScanPageEntity,
  ): RecognizedPage? {
    val name = row.recognitionName ?: return null
    if (row.recognitionStatus != RecognitionStatus.DONE.name || name != ScanFiles.recognitionName(row.id, row.processedVersion)) return null
    return withContext(Dispatchers.IO) {
      try {
        RecognizedPageJson.decode(repo.files.recognition(session, name).readText())
      } catch (e: IOException) {
        null
      } catch (e: IllegalArgumentException) {
        Log.w(TAG, "Stored recognition is unreadable")
        null
      }
    }
  }

  private suspend fun show(index: Int) {
    current = index
    selected = null
    shownSuggestions = emptyList()
    inDictionary = false
    val data = pages.getOrNull(index)
    loadImage(data)
    publish()
  }

  private fun loadImage(data: PageData?) {
    imageJob?.cancel()
    image = null
    val owner = session
    // After the screen closed, a page change still queued needs no image.
    if (data == null || data.recognized == null || owner == null || actions.isClosedForSend) {
      imageLoading = false
      return
    }
    imageLoading = true
    val row = data.row
    imageJob =
      work.launch {
        val file =
          try {
            pageImage.image(owner, row)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Review page image failed: ${e.javaClass.simpleName}")
            null
          }
        // The image arrives through the action queue, so it never lands on a page shown later.
        enqueue {
          if (pages.getOrNull(current)?.row?.id == row.id) {
            image = file
            imageLoading = false
            publish()
          }
        }
      }
  }

  private suspend fun select(ref: WordRef?) {
    val lines = pages.getOrNull(current)?.recognized?.lines.orEmpty()
    val valid = ref?.takeIf { lines.getOrNull(it.line)?.words?.getOrNull(it.word) != null }
    selected = valid
    val text = valid?.let { lines[it.line].words[it.word].text }
    shownSuggestions = text?.let { suggestions.suggest(it) }.orEmpty()
    inDictionary = text != null && lexicon.contains(text)
    publish()
  }

  private fun selectedWord(): String? {
    val ref = selected ?: return null
    return pages.getOrNull(current)?.recognized?.lines?.getOrNull(ref.line)?.words?.getOrNull(ref.word)?.text
  }

  /**
   * Marks the selected word as checked and, when [replacement] differs, gives it that text. True
   * when the word is stored that way (or already was), false when nothing is selected or the write
   * failed.
   */
  private suspend fun changeSelected(replacement: String?): Boolean {
    val ref = selected ?: return false
    val data = pages.getOrNull(current) ?: return false
    val recognized = data.recognized ?: return false
    val line = recognized.lines.getOrNull(ref.line) ?: return false
    val word = line.words.getOrNull(ref.word) ?: return false
    val text = replacement?.trim()?.takeIf { it.isNotEmpty() } ?: word.text
    val changed = text != word.text
    val updated =
      if (changed) {
        word.copy(text = text, confidence = ReviewText.USER_CONFIDENCE, level = WordLevel.OK)
      } else {
        word.copy(level = WordLevel.OK)
      }
    if (updated == word) {
      select(ref)
      return true
    }
    val edited = line.copy(words = line.words.replaced(ref.word, updated))
    if (!store(data, recognized.copy(lines = recognized.lines.replaced(ref.line, edited)))) return false
    if (changed) learn(word.text, text)
    select(ref)
    return true
  }

  /** Remembers that [recognized] was corrected to [corrected]. */
  private suspend fun learn(
    recognized: String,
    corrected: String,
  ) {
    memory.record(recognized, corrected)
    lexicon.add(corrected, UserLexicon.SOURCE_CORRECTED)
  }

  /** Adds to the user dictionary the [written] words that [line] did not already hold as they are. */
  private suspend fun learnWords(
    written: List<String>,
    line: RecognizedLine,
  ) {
    val untouched = line.words.mapTo(HashSet()) { it.text }
    written.filter { it !in untouched }.forEach { lexicon.add(it, UserLexicon.SOURCE_CORRECTED) }
  }

  /**
   * Writes [page] as [data]'s words to its recognition file and then sets its review state, both
   * to the end even when the screen closes meanwhile. The words shown change only when the file
   * was written; on failure they stay as stored, [ReviewUiState.saveFailed] is set and false is
   * returned. When the words were written but the review state could not be (a full database),
   * the new words are shown, [ReviewUiState.stateSaveFailed] is set and true is returned.
   */
  private suspend fun store(
    data: PageData,
    page: RecognizedPage,
  ): Boolean {
    val owner = session ?: return false
    val name = data.row.recognitionName ?: return false
    var stateFailed = false
    val written =
      withContext(NonCancellable) {
        try {
          withContext(Dispatchers.IO) { writeAtomically(repo.files.recognition(owner, name), RecognizedPageJson.encode(page)) }
        } catch (e: IOException) {
          Log.w(TAG, "Review change not saved: ${e.javaClass.simpleName}")
          return@withContext false
        }
        data.recognized = page
        try {
          setReviewState(data, if (flagCount(data) == 0) ReviewState.REVIEWED else ReviewState.PARTIAL)
        } catch (e: Exception) {
          Log.w(TAG, "Review state not saved: ${e.javaClass.simpleName}")
          stateFailed = true
        }
        true
      }
    saveFailed = !written
    stateSaveFailed = written && stateFailed
    if (saveFailed || stateSaveFailed) publish()
    return written
  }

  private suspend fun setReviewState(
    data: PageData,
    state: ReviewState,
  ) {
    if (data.row.reviewState == state.name) return
    val name = data.row.recognitionName
    // Only while the row still names the recognition shown here: a page edited meanwhile starts over.
    val stored = repo.updatePage(data.row.id) { row -> row.takeIf { it.recognitionName == name }?.copy(reviewState = state.name) }
    if (stored != null) data.row = stored
  }

  private fun publish() {
    val data = pages.getOrNull(current)
    val recognized = data?.recognized
    val text = recognized?.let(::pageText)
    val first = data?.firstText
    mutableState.value =
      ReviewUiState(
        loaded = true,
        page = current,
        pageCount = pages.size,
        hasRecognition = recognized != null,
        image = image,
        imageLoading = imageLoading,
        width = recognized?.width?.toInt() ?: 0,
        height = recognized?.height?.toInt() ?: 0,
        lines = recognized?.lines.orEmpty(),
        selected = selected,
        suggestions = shownSuggestions,
        inDictionary = inDictionary,
        flags = data?.let(::flagCount) ?: 0,
        totalFlags = pages.sumOf(::flagCount),
        reviewState = data?.row?.reviewState?.let { s -> ReviewState.entries.firstOrNull { it.name == s } } ?: ReviewState.NOT_REVIEWED,
        accuracy = if (text != null && first != null && text != first) LocalAccuracy.compute(first, text) else null,
        saveFailed = saveFailed,
        stateSaveFailed = stateSaveFailed,
        savedLine = savedLine,
        hasBook = session?.bookId != null && rewriter != null,
        rewrite = rewrite,
        rewriteStoppable = rewriteStoppable,
        textModeAvailable = textMode,
      )
  }

  companion object {
    private const val TAG = "ReviewViewModel"

    private fun <T> List<T>.replaced(
      index: Int,
      value: T,
    ): List<T> = toMutableList().also { it[index] = value }

    /** Route argument with the page to open first (0-based). */
    const val KEY_PAGE = "page"

    fun isFlag(level: WordLevel): Boolean = level != WordLevel.OK

    private fun flagCount(data: PageData): Int = data.recognized?.lines?.sumOf { line -> line.words.count { isFlag(it.level) } } ?: 0

    private fun pageText(page: RecognizedPage): String = page.lines.joinToString("\n") { ReviewText.lineText(it) }

    /** The first marked word of [lines] after [after] (from the start when null). */
    private fun firstFlag(
      lines: List<RecognizedLine>,
      after: WordRef?,
    ): WordRef? {
      lines.forEachIndexed { l, line ->
        line.words.forEachIndexed { w, word ->
          val later = after == null || l > after.line || (l == after.line && w > after.word)
          if (later && isFlag(word.level)) return WordRef(l, w)
        }
      }
      return null
    }

    /** Whether ([x], [y]) lies inside [quad] (a convex box, corners clockwise on screen). */
    internal fun contains(
      quad: DocumentQuad,
      x: Float,
      y: Float,
    ): Boolean {
      val points = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
      var sign = 0
      for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
        val s =
          if (cross > 0) {
            1
          } else if (cross < 0) {
            -1
          } else {
            0
          }
        if (s != 0) {
          if (sign != 0 && s != sign) return false
          sign = s
        }
      }
      return true
    }

    private fun area(quad: DocumentQuad): Float {
      val p = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
      var sum = 0f
      for (i in p.indices) {
        val a = p[i]
        val b = p[(i + 1) % p.size]
        sum += a.x * b.y - b.x * a.y
      }
      return kotlin.math.abs(sum) / 2f
    }

    private fun writeAtomically(
      file: File,
      text: String,
    ) {
      val part = File(file.path + ScanFiles.PART_SUFFIX)
      try {
        FileOutputStream(part).use { out ->
          out.write(text.toByteArray(Charsets.UTF_8))
          out.fd.sync()
        }
        if (!part.renameTo(file)) throw IOException("cannot move recognition into place")
      } finally {
        if (part.exists()) part.delete()
      }
    }

    /** The page's processed image when its file exists. */
    private fun existingProcessed(
      repo: ScanRepository,
      page: ScanPageEntity,
    ): File? = page.processedName?.let { repo.files.processed(page.sessionId, it) }?.takeIf { it.isFile }

    /**
     * The processed image of a page, made again from its original when the file is gone (a
     * finished session keeps only originals). The settings are the stored ones, so the image is the
     * one the words were read from and their boxes still fit. A made image goes to a directory of
     * its own under [cacheDir], never into the session, and is deleted when the review closes; a
     * run whose page is no longer wanted is cancelled in the native code too.
     */
    internal fun processedOrRebuilt(
      repo: ScanRepository,
      engine: ScanEngine,
      heavy: HeavyWorkQueue,
      cacheDir: File,
    ): ReviewPageImage =
      object : ReviewPageImage {
        private val dir = File(cacheDir, "$REBUILT_DIR/${UUID.randomUUID()}")

        override suspend fun image(
          session: ScanSessionEntity,
          page: ScanPageEntity,
        ): File? {
          existingProcessed(repo, page)?.let { return it }
          val (stored, name) = processRequest(repo.files, session, page) ?: return null
          if (name != page.processedName) return null
          val target = File(dir, name)
          if (target.isFile) return target
          withContext(Dispatchers.IO) {
            clearStaleRebuilt(cacheDir)
            dir.mkdirs()
          }
          val cancel = engine.newCancelToken()
          coroutineScope {
            val run =
              async {
                heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) {
                  engine.processPage(stored.copy(outputPath = target.path), cancel)
                }
              }
            try {
              run.await()
            } catch (e: CancellationException) {
              // The native run polls the token; without it, a page left behind would hold the queue to its end.
              cancel.cancel()
              throw e
            }
          }
          return target.takeIf { it.isFile }
        }

        override fun release() {
          dir.deleteRecursively()
        }
      }

    /** Directory under the app's cache for page images made only for a review. */
    private const val REBUILT_DIR = "review-pages"

    private var staleCleared = false

    /**
     * Deletes every review's page images once per process, before this process makes its first
     * one. What is there then was left by a process that ended before its review could release
     * them (killed for memory), and no review of this process can own any of it yet.
     */
    @Synchronized
    private fun clearStaleRebuilt(cacheDir: File) {
      if (staleCleared) return
      File(cacheDir, REBUILT_DIR).deleteRecursively()
      staleCleared = true
    }

    fun factory(
      sessionId: String,
      startPage: Int,
    ): ViewModelProvider.Factory =
      viewModelFactory {
        initializer {
          val app = this[APPLICATION_KEY] as TranslatorApplication
          ReviewViewModel(
            sessionId = sessionId,
            repo = app.scanRepository,
            suggestions = app.handwritingSuggestions,
            lexicon = app.handwritingWords,
            memory = app.handwritingCorrections,
            startPage = startPage,
            pageImage = processedOrRebuilt(app.scanRepository, app.scanEngine, app.bookText.heavyWork, app.cacheDir),
            // Corrections queued before the screen closes are still written.
            scope = ProcessLifecycleOwner.get().lifecycleScope,
            rewriter =
              object : ReviewRewrite {
                override fun start(sessionId: String): Boolean = app.scanExports.startRewrite(sessionId)

                override fun progress(sessionId: String): Flow<ExportProgress?> = app.scanExports.progress(sessionId)

                override fun cancel(sessionId: String): Boolean = app.scanExports.cancel(sessionId)
              },
            textModeAvailable = { uniffi.bindings.textModeFont() != null },
          )
        }
      }
  }
}
