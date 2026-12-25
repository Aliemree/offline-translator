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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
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

/** A word on the shown page: its line and its place in that line. */
data class WordRef(
  val line: Int,
  val word: Int,
)

/**
 * What the review screen shows. [page] is 0-based of [pageCount]; [lines] are the shown page's
 * words with boxes in processed-page pixels of [width] x [height], drawn over [image] (null while it
 * is made, or when it cannot be). [flags] counts the page's words still marked Check or Unreadable,
 * [totalFlags] those of every page. [accuracy] compares the page's first reading in this review with
 * its current text, null until the text changed.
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
) {
  /** The box of the selected word, for the highlight on the image. */
  val selectedQuad: DocumentQuad?
    get() = selected?.let { lines.getOrNull(it.line)?.words?.getOrNull(it.word)?.quad }
}

/** Makes or finds the processed image of a page; null when it cannot be had. */
fun interface ReviewPageImage {
  suspend fun image(
    session: ScanSessionEntity,
    page: ScanPageEntity,
  ): File?
}

/**
 * The handwriting review of one scan session: page by page, the recognized words with their marks,
 * suggestions for the selected word, and the user's corrections.
 *
 * Every change is written at once to the page's recognition file (`rec_<page>_v<version>.json`,
 * through a `.part` file and a rename) and to the page's review state: `PARTIAL` after a change
 * while marks remain, `REVIEWED` once no mark is left on a page the user has opened here (a page
 * with no marks becomes `REVIEWED` when it is shown). Suggestions are only listed; a word changes
 * only by [confirm], [addToDictionary], [applySuggestion], [replaceWord] or [editLine]. Corrections go to the
 * correction memory and the corrected words to the user dictionary, both on the device only.
 *
 * Actions run one after another in [scope]; the screen's state follows in [state].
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
) : ViewModel() {
  private val job = SupervisorJob(scope?.coroutineContext?.get(Job))
  private val work = (scope ?: CoroutineScope(Dispatchers.Main.immediate)) + job
  private val actions = Channel<suspend () -> Unit>(Channel.UNLIMITED)
  private val mutableState = MutableStateFlow(ReviewUiState())
  val state: StateFlow<ReviewUiState> = mutableState.asStateFlow()

  private class PageData(
    var row: ScanPageEntity,
    var recognized: RecognizedPage?,
    val firstText: String?,
    var opened: Boolean = false,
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
      lexicon.add(word, UserLexicon.SOURCE_ADDED)
      changeSelected(null)
    }

  /** Replaces the selected word by [s] (or confirms it when [s] is its own text) and remembers the correction. */
  fun applySuggestion(s: Suggestion) = enqueue { changeSelected(s.text) }

  /** Replaces the selected word by the user's own [text]; its box stays and the correction is remembered. */
  fun replaceWord(text: String) =
    enqueue {
      val words = text.trim().split(WHITESPACE)
      val ref = selected
      if (words.size <= 1 || ref == null) {
        changeSelected(text)
        return@enqueue
      }
      // Several words written for one: the line is edited as text, so each word gets a box of its own.
      val line = pages.getOrNull(current)?.recognized?.lines?.getOrNull(ref.line) ?: return@enqueue
      val tokens = line.words.map { it.text }.toMutableList()
      tokens[ref.word] = words.joinToString(" ")
      applyLineEdit(ref.line, tokens.joinToString(" "))
    }

  /** Replaces line [line] of the shown page by [text] ([ReviewText.applyLineEdit]). */
  fun editLine(
    line: Int,
    text: String,
  ) = enqueue { applyLineEdit(line, text) }

  private suspend fun applyLineEdit(
    line: Int,
    text: String,
  ) {
    val data = pages.getOrNull(current) ?: return
    val recognized = data.recognized ?: return
    val old = recognized.lines.getOrNull(line) ?: return
    val edited = ReviewText.applyLineEdit(old, text)
    if (edited == old) return
    if (edited.words.size == old.words.size) {
      old.words.zip(edited.words).filter { (a, b) -> a.text != b.text }.forEach { (a, b) -> learn(a.text, b.text) }
    } else {
      edited.words.forEach { lexicon.add(it.text, UserLexicon.SOURCE_CORRECTED) }
    }
    data.recognized = recognized.copy(lines = recognized.lines.toMutableList().also { it[line] = edited })
    val keep = selected?.takeIf { it.line != line || it.word < edited.words.size }
    save(current)
    select(keep)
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

  /** Waits until every action queued before this call has run. */
  suspend fun awaitIdle() {
    val done = CompletableDeferred<Unit>()
    actions.send { done.complete(Unit) }
    done.await()
  }

  override fun onCleared() {
    actions.close()
    job.cancel()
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
    if (data != null) {
      data.opened = true
      if (data.recognized != null && flagCount(data) == 0) setReviewState(data, ReviewState.REVIEWED)
    }
    loadImage(data)
    publish()
  }

  private fun loadImage(data: PageData?) {
    imageJob?.cancel()
    image = null
    val owner = session
    if (data == null || data.recognized == null || owner == null) {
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

  /** Marks the selected word as checked and, when [replacement] differs, gives it that text. */
  private suspend fun changeSelected(replacement: String?) {
    val ref = selected ?: return
    val data = pages.getOrNull(current) ?: return
    val recognized = data.recognized ?: return
    val line = recognized.lines.getOrNull(ref.line) ?: return
    val word = line.words.getOrNull(ref.word) ?: return
    val text = replacement?.trim()?.takeIf { it.isNotEmpty() } ?: word.text
    val changed = text != word.text
    if (changed) learn(word.text, text)
    val updated =
      if (changed) {
        word.copy(text = text, confidence = ReviewText.USER_CONFIDENCE, level = WordLevel.OK)
      } else {
        word.copy(level = WordLevel.OK)
      }
    if (updated == word) {
      select(ref)
      return
    }
    val words = line.words.toMutableList().also { it[ref.word] = updated }
    data.recognized = recognized.copy(lines = recognized.lines.toMutableList().also { it[ref.line] = line.copy(words = words) })
    save(current)
    select(ref)
  }

  /** Remembers that [recognized] was corrected to [corrected]. */
  private suspend fun learn(
    recognized: String,
    corrected: String,
  ) {
    memory.record(recognized, corrected)
    lexicon.add(corrected, UserLexicon.SOURCE_CORRECTED)
  }

  /** Writes page [index]'s words to its recognition file and updates its review state. */
  private suspend fun save(index: Int) {
    val data = pages[index]
    val owner = session ?: return
    val recognized = data.recognized ?: return
    val name = data.row.recognitionName ?: return
    withContext(NonCancellable + Dispatchers.IO) {
      writeAtomically(repo.files.recognition(owner, name), RecognizedPageJson.encode(recognized))
    }
    val state = if (flagCount(data) == 0 && data.opened) ReviewState.REVIEWED else ReviewState.PARTIAL
    setReviewState(data, state)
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
      )
  }

  companion object {
    private const val TAG = "ReviewViewModel"
    private val WHITESPACE = Regex("\\s+")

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
     * one the words were read from and their boxes still fit.
     */
    internal fun processedOrRebuilt(
      repo: ScanRepository,
      engine: ScanEngine,
      heavy: HeavyWorkQueue,
    ): ReviewPageImage =
      ReviewPageImage { session, page ->
        existingProcessed(repo, page) ?: run {
          val (request, name) = processRequest(repo.files, session, page) ?: return@run null
          if (name != page.processedName) return@run null
          val target = repo.files.processed(session.id, name)
          withContext(Dispatchers.IO) { target.parentFile?.mkdirs() }
          val cancel = engine.newCancelToken()
          heavy.run(WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)) { engine.processPage(request, cancel) }
          target.takeIf { it.isFile }
        }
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
            pageImage = processedOrRebuilt(app.scanRepository, app.scanEngine, app.bookText.heavyWork),
            // A correction being written finishes after the screen is closed.
            scope = ProcessLifecycleOwner.get().lifecycleScope,
          )
        }
      }
  }
}
