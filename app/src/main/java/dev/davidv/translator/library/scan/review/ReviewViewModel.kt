package dev.davidv.translator.library.scan.review

import android.graphics.BitmapFactory
import android.util.Log
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.export.ExportFailure
import dev.davidv.translator.library.scan.export.ExportProgress
import dev.davidv.translator.library.scan.export.ScanExportRunner
import dev.davidv.translator.library.scan.lexicon.CerWer
import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.LocalAccuracy
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.SuggestionSource
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.lexicon.WordDictionary
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanFiles
import dev.davidv.translator.library.scan.session.ScanKind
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

/**
 * Line [line] of page [page] was stored; [seq] grows with every stored line edit of the review
 * [review] (one view model; a view model made again after the process ended starts a new one).
 */
data class SavedLine(
  val review: String,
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
 * [totalFlags] those of every page counted so far; [counting] is true while some page is not counted
 * yet, so [totalFlags] may still grow. [accuracy] is the difference between the page's first reading
 * in this review and its current text, null until the text changed. [saveFailed] is true after a
 * change could not be written; the page then still shows what is stored. [stateSaveFailed] is true
 * when the words were stored but the page's review state could not be. [savedLine] names the last
 * line edit that was stored, so the screen closes that line's editor whatever composition is shown.
 * [review] names this view model, so what the screen saved about an earlier one is told apart.
 * [undo] is non-zero while the last change can be taken back with [ReviewViewModel.undo]; it grows
 * with every change, and again when taking a change back failed, so it is offered anew.
 * [flagJump] grows with every finished [ReviewViewModel.nextFlag]; [flagFound] says whether that one
 * selected a marked word.
 * [hasBook] says that the session's PDF is a library book, which [ReviewViewModel.updatePdf] can
 * write again with the corrections; [rewrite] is where that stands. [textModeAvailable] says a
 * Text PDF can be made on this device. [rtl] is true for an Ottoman session, whose lines read right
 * to left. [typable] says that the shown page is an Ottoman handwriting page without recognized text,
 * whose text the reader can type ([ReviewViewModel.typePage]); its image is then shown with no
 * words, [width] x [height] being the image's size once known (0 before).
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
  val counting: Boolean = false,
  val reviewState: ReviewState = ReviewState.NOT_REVIEWED,
  val accuracy: CerWer? = null,
  val saveFailed: Boolean = false,
  val stateSaveFailed: Boolean = false,
  val savedLine: SavedLine? = null,
  val review: String = "",
  val undo: Int = 0,
  val flagJump: Int = 0,
  val flagFound: Boolean = false,
  val hasBook: Boolean = false,
  val rewrite: RewriteState = RewriteState.IDLE,
  val rewriteStoppable: Boolean = false,
  val textModeAvailable: Boolean = false,
  val rtl: Boolean = false,
  val typable: Boolean = false,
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
 * The last change can be taken back ([undo]): the page's words and review state as they were, and
 * the correction memory and dictionary entries it made.
 *
 * Only the shown page's words are held; the other pages are read in the background for their mark
 * counts, so a long session opens on its first page at once. The shown page is kept in
 * [savedState], so a review rebuilt after the process ended opens on it again.
 *
 * Actions run one after another in [scope], which outlives the screen: actions queued before the
 * screen closed still run, then the review's own images are released.
 *
 * An Ottoman session ([ScanSessionEntity.language]) is shown right to left and its suggestions come
 * from [ottomanSuggestions]; without one only the recognized word is offered, since Turkish letter
 * swaps do not apply to Arabic script. Its words are taught to [ottomanWords], the Ottoman user
 * lexicon in the app, and never to the Turkish handwriting dictionary [lexicon] (a review made
 * without [ottomanWords], as in tests, uses [lexicon]). No recognizer reads Ottoman handwriting, so
 * such a page can get the reader's own text instead ([typePage]). [imageSize] reads the size of a
 * page image, which places the typed words.
 */
class ReviewViewModel(
  private val sessionId: String,
  private val repo: ScanRepository,
  private val suggestions: SuggestionEngine,
  private val lexicon: WordDictionary,
  private val memory: CorrectionMemory,
  startPage: Int = 0,
  private val pageImage: ReviewPageImage = ReviewPageImage { _, page -> existingProcessed(repo, page) },
  scope: CoroutineScope? = null,
  private val rewriter: ReviewRewrite? = null,
  private val textModeAvailable: () -> Boolean = { false },
  private val savedState: SavedStateHandle? = null,
  private val ottomanSuggestions: SuggestionEngine? = null,
  private val ottomanWords: WordDictionary? = null,
  private val imageSize: (File) -> Pair<Int, Int>? = ::decodedSize,
) : ViewModel() {
  private val job: CompletableJob = SupervisorJob(scope?.coroutineContext?.get(Job))
  private val work = (scope ?: CoroutineScope(Dispatchers.Main.immediate)) + job
  private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)
  private val mutableState = MutableStateFlow(ReviewUiState())
  val state: StateFlow<ReviewUiState> = mutableState.asStateFlow()

  /**
   * One page of the session. [recognized] is held only while the page is shown ([held]); [flags]
   * is its mark count once known, [firstText] its text when this review first read it, [text] and
   * [accuracy] its current text and the difference between the two, worked out when it changes.
   */
  private class PageData(
    var row: ScanPageEntity,
  ) {
    var recognized: RecognizedPage? = null
    var held = false
    var seen = false
    var flags: Int? = null
    var firstText: String? = null
    var text: String? = null
    var accuracy: CerWer? = null
  }

  /**
   * What one change did, so [undo] can take it back: page [page]'s words and review state before
   * it ([before] null when it wrote no page), and the memory pairs and new dictionary words it added.
   */
  private class Change(
    val page: Int,
    val before: RecognizedPage?,
    val beforeState: String,
  ) {
    val memory = ArrayList<Pair<String, String>>()
    val words = ArrayList<String>()

    /** Takes over what [other], recorded earlier in the same change, learned. */
    fun adopt(other: Change) {
      memory += other.memory
      words += other.words
    }
  }

  private val reviewId = UUID.randomUUID().toString()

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
  private var counting: Job? = null
  private var flagJump = 0
  private var flagFound = false

  // Size of the shown page's image, read for a page whose text can be typed.
  private var imageDims: Pair<Int, Int>? = null

  // The change being made by the running action, and the last finished one that can be undone.
  private var recording: Change? = null
  private var lastChange: Change? = null
  private var changeSeq = 0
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
  fun confirm() = enqueueChange { changeSelected(null) }

  /** Adds the selected word to the user dictionary and removes its mark. */
  fun addToDictionary() =
    enqueueChange {
      val word = selectedWord() ?: return@enqueueChange
      // The dictionary learns the word only once its page is stored without the mark.
      if (!changeSelected(null)) return@enqueueChange
      teach(word, UserLexicon.SOURCE_ADDED)
      select(selected)
    }

  /**
   * "Add to dictionary" with the reader's own [text] written in place of the selected word: the
   * word is replaced by it and the dictionary learns the written word, never the recognized one.
   */
  fun addWordToDictionary(text: String) =
    enqueueChange {
      val written = text.trim().takeIf { it.isNotEmpty() } ?: return@enqueueChange
      // The dictionary learns the words only once the page holding them is stored. The replacement
      // already teaches a changed word as corrected; teaching it again as added stores it as the
      // reader's own addition ([UserLexicon.add] updates the source), and undo still removes it,
      // since the first teach is the one that recorded the word as new. Several written words are
      // all added, as the reader asked for what was written.
      if (!replaceSelected(written)) return@enqueueChange
      ReviewText.tokens(written).forEach { teach(it, UserLexicon.SOURCE_ADDED) }
      select(selected)
    }

  /** Replaces the selected word by [s] (or confirms it when [s] is its own text) and remembers the correction. */
  fun applySuggestion(s: Suggestion) = enqueueChange { replaceSelected(s.text) }

  /**
   * Replaces the selected word by the user's own [text] and remembers the correction. One word
   * keeps the box; several words share it, and the rest of the line stays as it is.
   */
  fun replaceWord(text: String) = enqueueChange { replaceSelected(text) }

  /**
   * Takes back the last change while [seq] ([ReviewUiState.undo]) still names it: its page gets
   * back its words and review state (and is shown), and the correction memory and dictionary
   * entries the change made are removed. A later change, or a failed write, leaves it as it is.
   */
  fun undo(seq: Int) =
    enqueue {
      val change = lastChange?.takeIf { seq == changeSeq } ?: return@enqueue
      val before = change.before
      if (before != null) {
        if (change.page != current) show(change.page)
        val data = pages.getOrNull(change.page) ?: return@enqueue
        val state = ReviewState.entries.firstOrNull { it.name == change.beforeState } ?: ReviewState.NOT_REVIEWED
        if (!store(data, before, state)) {
          // The change stays and is offered again, so the reader can retry once there is space.
          changeSeq++
          publish()
          return@enqueue
        }
      }
      change.memory.forEach { (was, now) -> memory.forget(was, now) }
      change.words.forEach { dictionary().remove(it) }
      lastChange = null
      select(selected)
    }

  /**
   * Stores [text], typed by the reader, as the words of the shown page when it is [typable]: an
   * Ottoman handwriting page that no recognizer read. The page gets one line per typed line, laid
   * over its image in reading order by [ReviewText.typedPage], stored as its recognition of the
   * current image and reviewed, so the next PDF of the scan ("Update PDF" for a library book)
   * carries the text. Nothing is stored before the page image's size is known, for blank text, or
   * when the page got recognized text meanwhile; a failed write sets [ReviewUiState.saveFailed] and
   * leaves the page without text. The words are not added to any dictionary, and the typed page
   * cannot be taken back with undo; its lines are edited like recognized lines.
   */
  fun typePage(text: String) = enqueue { storeTyped(text) }

  /** Hides the "could not be saved" message. */
  fun dismissSaveError() =
    enqueue {
      saveFailed = false
      stateSaveFailed = false
      publish()
    }

  private suspend fun storeTyped(text: String) {
    val owner = session ?: return
    val data = pages.getOrNull(current) ?: return
    if (!typable(data)) return
    val (width, height) = imageDims ?: return
    val page = ReviewText.typedPage(text, width, height, rightToLeft = true) ?: return
    val name = ScanFiles.recognitionName(data.row.id, data.row.processedVersion)
    // Repair at start deletes files no row names yet, as the typed text's file is until stored.
    repo.awaitStartupRepair()
    val stored =
      withContext(NonCancellable) {
        try {
          withContext(Dispatchers.IO) { writeAtomically(repo.files.recognition(owner, name), RecognizedPageJson.encode(page)) }
        } catch (e: IOException) {
          Log.w(TAG, "Typed page not saved: ${e.javaClass.simpleName}")
          return@withContext false
        }
        // Applies only while the row still describes the image the text was typed over.
        repo.setRecognition(data.row, name, RecognitionStatus.DONE)
      }
    if (!stored) {
      saveFailed = true
      publish()
      return
    }
    data.row = repo.page(data.row.id) ?: data.row
    data.recognized = page
    data.held = true
    data.firstText = pageText(page)
    textChanged(data)
    try {
      setReviewState(data, ReviewState.REVIEWED)
    } catch (e: Exception) {
      Log.w(TAG, "Review state not saved: ${e.javaClass.simpleName}")
      stateSaveFailed = true
    }
    // The last change was made on text this page did not have; undo no longer names it.
    lastChange = null
    publish()
  }

  /** Whether page [data]'s text can be typed: an Ottoman handwriting page with no recognized text. */
  private fun typable(data: PageData?): Boolean =
    data != null && data.recognized == null && ottoman() && session?.kind == ScanKind.HANDWRITING.name

  /** False when nothing was replaced: no word is selected or the change could not be written. */
  private suspend fun replaceSelected(text: String): Boolean {
    val tokens = ReviewText.tokens(text)
    val ref = selected
    if (tokens.size <= 1 || ref == null) return changeSelected(text)
    val data = pages.getOrNull(current) ?: return false
    val recognized = data.recognized ?: return false
    val line = recognized.lines.getOrNull(ref.line) ?: return false
    val word = line.words.getOrNull(ref.word) ?: return false
    val edited = ReviewText.splitWord(line, ref.word, tokens)
    if (!store(data, recognized.copy(lines = recognized.lines.replaced(ref.line, edited)))) return false
    remember(word.text, tokens.joinToString(" "))
    learnWords(tokens, line)
    select(ref)
    return true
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
  ) = enqueueChange {
    if (applyLineEdit(line, text)) {
      savedLine = SavedLine(reviewId, current, line, (savedLine?.seq ?: 0) + 1)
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
      // how one word is misread. Several words for as many can also be a merge next to an
      // insertion ("Bu gün" written "Bugün çok"), so those pairs count only when every one reads
      // as the same word.
      val pairs = replaced.zip(written)
      when {
        replaced.size == 1 && written.isNotEmpty() -> remember(replaced[0], written.joinToString(" "))
        written.size == replaced.size && pairs.all { (was, now) -> was == now || ReviewText.looksLikeSameWord(was, now) } ->
          pairs.forEach { (was, now) -> if (was != now) remember(was, now) }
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
      val owner = session
      if (count == 0 || owner == null) return@enqueue
      val start = selected
      flagJump++
      flagFound = false
      for (step in 0..count) {
        val index = (current + step) % count
        val data = pages[index]
        // The shown page's words are held; another page is read only when it may have marks.
        val page =
          when {
            data.held -> data.recognized
            data.flags == 0 -> null
            else -> readRecognition(owner, data.row)
          } ?: continue
        val after = if (step == 0) start else null
        val found = firstFlag(page.lines, after) ?: if (step == count) firstFlag(page.lines, null) else null
        if (found != null) {
          if (index != current) show(index, page)
          flagFound = true
          select(found)
          return@enqueue
        }
        if (step == count) break
      }
      publish()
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

  /**
   * Waits until the pages' marks are counted, the shown page's image arrived and every action
   * queued before this call has run.
   */
  suspend fun awaitIdle() {
    drain()
    // The count and the image started by the load queue their results; they run before the second drain ends.
    counting?.join()
    imageJob?.join()
    drain()
  }

  private suspend fun drain() {
    val done = CompletableDeferred<Unit>()
    actions.send { done.complete(Unit) }
    done.await()
  }

  override fun onCleared() {
    // Queued corrections still run; the loop then ends and the job completes. Only the image of
    // the shown page is no longer needed.
    actions.close()
    imageJob?.cancel()
    counting?.cancel()
    job.complete()
  }

  // ---- internals ---------------------------------------------------------------------------

  private fun enqueue(action: suspend () -> Unit) {
    actions.trySend(action)
  }

  /** Queues a user's change; what it stores and learns is kept as the change [undo] takes back. */
  private fun enqueueChange(action: suspend () -> Unit) =
    enqueue {
      recording = null
      changing = true
      try {
        action()
      } finally {
        changing = false
        val change = recording
        recording = null
        if (change != null) {
          lastChange = change
          changeSeq++
          publish()
        }
      }
    }

  private var changing = false

  /** The record of the running change, made on first use; null outside a change. */
  private fun change(): Change? = if (changing) recording ?: Change(current, null, "").also { recording = it } else null

  /** [CorrectionMemory.record] that the running change can take back. */
  private suspend fun remember(
    recognized: String,
    corrected: String,
  ) {
    if (memory.record(recognized, corrected)) change()?.memory?.add(recognized to corrected)
  }

  /** [UserLexicon.add]; a word new to the dictionary is taken back with the running change. */
  private suspend fun teach(
    word: String,
    source: String,
  ) {
    if (dictionary().add(word, source)) change()?.words?.add(word)
  }

  private suspend fun load(startPage: Int) {
    val found = repo.session(sessionId)
    if (found == null) {
      mutableState.value = ReviewUiState(loaded = true, missing = true, review = reviewId)
      return
    }
    session = found
    textMode = withContext(Dispatchers.IO) { runCatching(textModeAvailable).getOrDefault(false) }
    repo.pages(sessionId).filter { it.pendingDeleteAt == null }.forEach { pages += PageData(it) }
    // The page shown before the process ended wins over the page the review was opened on.
    val first = savedState?.get<Int>(KEY_SHOWN) ?: startPage
    show(first.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
    countMarks(found)
  }

  /**
   * Reads every page not yet read, one after another off the main thread, for its mark count and
   * first text; only those are kept. A page read meanwhile by the review keeps what it read. The
   * screen hears of the counts once, when the last page is counted, so the status does not change
   * (and is not read out) with every page.
   */
  private fun countMarks(owner: ScanSessionEntity) {
    val rows = pages.withIndex().filter { !it.value.seen }.map { it.index to it.value.row }
    if (rows.isEmpty()) return
    counting =
      work.launch {
        for ((index, row) in rows) {
          val recognized = readRecognition(owner, row)
          val flags = flagCount(recognized)
          val text = recognized?.let(::pageText)
          enqueue {
            val data = pages.getOrNull(index)
            if (data != null && data.row.id == row.id && !data.seen) {
              data.seen = true
              data.firstText = text
              data.flags = flags
              if (pages.none { it.flags == null }) publish()
            }
          }
        }
      }
  }

  private suspend fun readRecognition(
    session: ScanSessionEntity,
    row: ScanPageEntity,
  ): RecognizedPage? {
    val name = row.recognitionName?.takeIf { ScanFiles.hasCurrentRecognition(row) } ?: return null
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

  /** Shows page [index]; [read] is its recognition when the caller just read it. */
  private suspend fun show(
    index: Int,
    read: RecognizedPage? = null,
  ) {
    // Only the shown page's words stay in memory.
    pages.getOrNull(current)?.takeIf { current != index }?.let {
      it.recognized = null
      it.held = false
    }
    current = index
    savedState?.set(KEY_SHOWN, index)
    selected = null
    shownSuggestions = emptyList()
    inDictionary = false
    val data = pages.getOrNull(index)
    val owner = session
    if (data != null && owner != null && !data.held) {
      val recognized = read ?: readRecognition(owner, data.row)
      data.recognized = recognized
      data.held = true
      if (!data.seen) {
        data.seen = true
        data.firstText = recognized?.let(::pageText)
      }
      textChanged(data)
    }
    loadImage(data)
    publish()
  }

  /** Works out [data]'s mark count, text and accuracy from its words, off the main thread. */
  private suspend fun textChanged(data: PageData) {
    val recognized = data.recognized
    data.flags = flagCount(recognized)
    val text = recognized?.let(::pageText)
    if (text == data.text && data.accuracy != null) return
    data.text = text
    val first = data.firstText
    data.accuracy =
      if (text != null && first != null && text != first) withContext(Dispatchers.Default) { LocalAccuracy.compute(first, text) } else null
  }

  private fun loadImage(data: PageData?) {
    imageJob?.cancel()
    image = null
    imageDims = null
    val owner = session
    // After the screen closed, a page change still queued needs no image. A page without text shows
    // its image too, so the reader sees which page it is and, when it can be typed, copies from it.
    if (data == null || owner == null || actions.isClosedForSend) {
      imageLoading = false
      return
    }
    imageLoading = true
    val row = data.row
    // Without recognized words the image's own size places it in the pane.
    val wantSize = data.recognized == null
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
        val dims = if (file != null && wantSize) withContext(Dispatchers.IO) { imageSize(file) } else null
        // The image arrives through the action queue, so it never lands on a page shown later.
        enqueue {
          if (pages.getOrNull(current)?.row?.id == row.id) {
            image = file
            imageDims = dims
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
    val engine = if (ottoman()) ottomanSuggestions else suggestions
    shownSuggestions =
      text?.let { word -> engine?.suggest(word) ?: listOf(Suggestion(word.trim(), SuggestionSource.RECOGNIZED)) }.orEmpty()
    inDictionary = text != null && dictionary().contains(text)
    publish()
  }

  private fun ottoman(): Boolean = AppLanguages.isOttoman(session?.language)

  /** The dictionary this session's words go to: the Ottoman user lexicon for an Ottoman session. */
  private fun dictionary(): WordDictionary = if (ottoman()) ottomanWords ?: lexicon else lexicon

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
    remember(recognized, corrected)
    teach(corrected, UserLexicon.SOURCE_CORRECTED)
  }

  /** Adds to the user dictionary the [written] words that [line] did not already hold as they are. */
  private suspend fun learnWords(
    written: List<String>,
    line: RecognizedLine,
  ) {
    val untouched = line.words.mapTo(HashSet()) { it.text }
    written.filter { it !in untouched }.forEach { teach(it, UserLexicon.SOURCE_CORRECTED) }
  }

  /**
   * Writes [page] as [data]'s words to its recognition file and then sets its review state
   * ([reviewState], else by its marks), both to the end even when the screen closes meanwhile.
   * The words shown change only when the file was written; on failure they stay as stored,
   * [ReviewUiState.saveFailed] is set and false is returned. When the words were written but the
   * review state could not be (a full database), the new words are shown,
   * [ReviewUiState.stateSaveFailed] is set and true is returned. Within a change, the first write
   * keeps the page as it was, for [undo].
   */
  private suspend fun store(
    data: PageData,
    page: RecognizedPage,
    reviewState: ReviewState? = null,
  ): Boolean {
    val owner = session ?: return false
    val name = data.row.recognitionName ?: return false
    val before = data.recognized
    val beforeState = data.row.reviewState
    var stateFailed = false
    val written =
      withContext(NonCancellable) {
        try {
          withContext(Dispatchers.IO) { writeAtomically(repo.files.recognition(owner, name), RecognizedPageJson.encode(page)) }
        } catch (e: IOException) {
          Log.w(TAG, "Review change not saved: ${e.javaClass.simpleName}")
          return@withContext false
        }
        if (changing && recording?.before == null && before != null) {
          recording = Change(pages.indexOf(data), before, beforeState).also { new -> recording?.let { new.adopt(it) } }
        }
        data.recognized = page
        textChanged(data)
        try {
          setReviewState(data, reviewState ?: if (flagCount(page) == 0) ReviewState.REVIEWED else ReviewState.PARTIAL)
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
    mutableState.value =
      ReviewUiState(
        loaded = true,
        page = current,
        pageCount = pages.size,
        hasRecognition = recognized != null,
        image = image,
        imageLoading = imageLoading,
        width = recognized?.width?.toInt() ?: imageDims?.first ?: 0,
        height = recognized?.height?.toInt() ?: imageDims?.second ?: 0,
        lines = recognized?.lines.orEmpty(),
        selected = selected,
        suggestions = shownSuggestions,
        inDictionary = inDictionary,
        flags = data?.flags ?: 0,
        totalFlags = pages.sumOf { it.flags ?: 0 },
        counting = pages.any { it.flags == null },
        reviewState = data?.row?.reviewState?.let { s -> ReviewState.entries.firstOrNull { it.name == s } } ?: ReviewState.NOT_REVIEWED,
        accuracy = data?.accuracy,
        saveFailed = saveFailed,
        stateSaveFailed = stateSaveFailed,
        savedLine = savedLine,
        review = reviewId,
        undo = if (lastChange != null) changeSeq else 0,
        flagJump = flagJump,
        flagFound = flagFound,
        hasBook = session?.bookId != null && rewriter != null,
        rewrite = rewrite,
        rewriteStoppable = rewriteStoppable,
        textModeAvailable = textMode,
        rtl = ottoman(),
        typable = typable(data),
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

    /** Saved state: the page shown last (0-based), restored after the process ended. */
    internal const val KEY_SHOWN = "review_shown_page"

    fun isFlag(level: WordLevel): Boolean = level != WordLevel.OK

    private fun flagCount(page: RecognizedPage?): Int = page?.lines?.sumOf { line -> line.words.count { isFlag(it.level) } } ?: 0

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

    /** Width and height in pixels of the image at [file], or null when it cannot be read. */
    private fun decodedSize(file: File): Pair<Int, Int>? {
      val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(file.path, options)
      return (options.outWidth to options.outHeight).takeIf { options.outWidth > 0 && options.outHeight > 0 }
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

    /**
     * Deletes the page images a review left behind when the process ended before it closed. Call
     * at app start, before any review runs; a review's own first image does the same otherwise.
     */
    fun clearStaleImages(cacheDir: File) = clearStaleRebuilt(cacheDir)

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
                // The rewrite reads failed pages again, so it runs under the foreground service.
                override fun start(sessionId: String): Boolean = app.scanExports.startRewrite(sessionId, inService = true)

                override fun progress(sessionId: String): Flow<ExportProgress?> = app.scanExports.progress(sessionId)

                override fun cancel(sessionId: String): Boolean = app.scanExports.cancel(sessionId)
              },
            textModeAvailable = { uniffi.bindings.textModeFont() != null },
            savedState = createSavedStateHandle(),
            ottomanSuggestions = app.ottomanScanSuggestions,
            ottomanWords = app.ottomanScanWords,
          )
        }
      }
  }
}
