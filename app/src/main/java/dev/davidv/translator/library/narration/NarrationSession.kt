package dev.davidv.translator.library.narration

import android.os.SystemClock
import android.util.Log
import dev.davidv.translator.AppSettings
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.encodeVoiceOverride
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsDao
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.displayTitle
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.ui.VoiceTraits
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OttomanNarrationText
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.text.ChapterIndex
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.parseVoiceOverride
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** When narration pauses by itself, as the user picks it. */
sealed interface SleepChoice {
  /** After [minutes] minutes, at the end of the sentence being heard then; one of [CHOICES]. */
  data class Minutes(
    val minutes: Int,
  ) : SleepChoice {
    init {
      require(minutes in CHOICES) { "Sleep timer of $minutes minutes is not offered" }
    }

    companion object {
      val CHOICES = listOf(15, 30, 45, 60)
    }
  }

  /** After the last sentence of the page being read. */
  data object EndOfPage : SleepChoice

  /** After the last sentence of the chapter being read; offered only when the book has chapters. */
  data object EndOfChapter : SleepChoice
}

/**
 * What the app-wide narration shows. [bookId] is null when no book is bound. [voiceLanguage] is
 * null while the book language is unknown; the reader then asks the user for it. [chapters] is
 * true when the book has a usable table of contents, so "end of chapter" can be offered.
 * [resolvingLanguage] is true while a start waits for the language of a book that has none
 * stored, which it works out from the book's pages.
 */
data class NarrationUiState(
  val bookId: String? = null,
  val bookTitle: String? = null,
  val readMode: ReadMode = ReadMode.TRANSLATION,
  val voiceLanguage: String? = null,
  val chapters: Boolean = false,
  val resolvingLanguage: Boolean = false,
  val snapshot: NarrationSnapshot = NarrationSnapshot(),
)

/** The narration controls the media service, the reader and the voice settings use. */
interface NarrationHost {
  val state: StateFlow<NarrationUiState>

  /** True while something keeps narration paused, so play and start requests are ignored. */
  val playbackBlocked: Boolean

  /**
   * Narrates [bookId] from [at], or from its saved position when null, stopping any other book
   * first. Returns false when narration refused the start and will not play: playback is
   * blocked, the book is gone, or it cannot be narrated now (the state says why, or asks for the
   * book language). Returns true when narration plays, a pause arrived during the start, or a
   * newer start or stop replaced this one.
   */
  suspend fun startBook(
    bookId: String,
    at: NarrationStart? = null,
  ): Boolean

  fun play()

  fun pause()

  fun stop()

  fun nextSentence()

  fun previousSentence()

  fun nextPage()

  fun previousPage()

  fun seekTo(at: NarrationStart)

  fun setSpeed(speed: Float)

  fun setSleepTimer(choice: SleepChoice?)

  /**
   * The book narrated last and where it resumes, or null when there is none or it was deleted;
   * reads storage, so it suspends.
   */
  suspend fun lastBook(): Pair<String, NarrationStart>?
}

/**
 * Gives components that run without a screen, such as the media service, the app's narration
 * host. An interface rather than the application class, so tests can provide their own host.
 */
interface NarrationHostProvider {
  /** The app-wide narration host, with application services initialized first when needed. */
  fun narrationHost(): NarrationHost
}

/**
 * The app's single narration: binds one book at a time to a [NarrationEngine], applies the book's
 * read mode and voice, saves the narrated sentence as the book's reading position and resumes from
 * it.
 *
 * A book is read in its own language or as a Turkish translation ([NarrationSourceResolver]); a
 * language choice stored through [BookTextServices.setBookLanguage] reaches a running narration
 * after the sentence being heard. Its voice is the book's own choice, else the global speech
 * setting, each used only when it is installed for the voice language ([voiceInstalled]) and
 * offered ([VoiceTraits.offered]), else the language's default voice; its speed is the book's
 * own, else the global one ([resolveVoice]). Without an installed voice ([hasVoice]) no engine
 * is built and the state reports [NarrationError.NoVoice].
 *
 * Every sentence change is queued at once to a [NarrationPositionWriter], which stores only the
 * newest sentence and never blocks the engine. While an engine is bound, a [NarrationWorkGate]
 * keeps page work in [BookTextServices.heavyWork] from cutting the audio; it is removed when the
 * engine is stopped. Deleting the narrated book stops its narration and clears the state.
 *
 * A book in Ottoman Turkish is read through [ottomanText] in the layer [ottomanPrefs] names for
 * every Ottoman book ([OttomanPreferences.narrationLayer]): the stored read mode of such a book is
 * not used, and choosing a read mode for one sets that layer.
 *
 * Calls from different threads are safe: book changes run one at a time, and a [stop] or a
 * newer [startBook] cancels a start still in progress.
 */
class NarrationSession(
  private val bookText: BookTextServices,
  private val library: LibraryRepository,
  private val settingsDao: BookSettingsDao,
  private val resolveVoice: suspend (language: String, override: VoiceOverride?, speed: Float?) -> ResolvedVoice,
  private val hasVoice: (language: String) -> Boolean,
  private val voiceInstalled: (language: String, voice: VoiceOverride) -> Boolean,
  private val updateSettings: ((AppSettings) -> AppSettings) -> Unit,
  private val synth: () -> NarrationSynth,
  private val sinkFactory: () -> AudioSinkFactory,
  private val prefs: NarrationPreferences,
  private val scope: CoroutineScope,
  private val nowMs: () -> Long = SystemClock::elapsedRealtime,
  private val engineDispatcher: () -> CoroutineDispatcher = NarrationEngine::confinedDispatcher,
  private val engineConfig: EngineConfig = EngineConfig(),
  private val catalogDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val ottomanText: (bookId: String) -> OttomanNarrationText? = { null },
  private val ottomanPrefs: OttomanPreferences? = null,
) : NarrationHost {
  private class Binding(
    val bookId: String,
    val pageCount: Int,
    val engine: NarrationEngine,
    var source: NarrationSource,
    val chapters: ChapterIndex?,
    val job: Job,
  ) {
    fun release() {
      engine.release()
      job.cancel()
    }
  }

  private sealed interface Resolution {
    val state: NarrationUiState

    /** Narration cannot run; [state] says why, or has no voice language while the language is unknown. */
    data class Blocked(
      override val state: NarrationUiState,
    ) : Resolution

    data class Ready(
      override val state: NarrationUiState,
      val source: NarrationSource,
      val voice: ResolvedVoice,
    ) : Resolution
  }

  private val mutableState = MutableStateFlow(NarrationUiState())
  override val state: StateFlow<NarrationUiState> = mutableState.asStateFlow()

  // Guards bound, generation and state writes, so a stopped or replaced binding never publishes.
  private val lock = Any()
  private var bound: Binding? = null

  // Advanced by every start, stop and deletion; a book change in progress gives up once it moves.
  private var generation = 0

  // Callers that keep narration paused (see setPlaybackBlocked); playback starts only at 0.
  private var blockers = 0

  // The generation of the start in progress, or NO_START. A pause that arrives before that start
  // has an engine playing sets pauseRequested, and the start then binds the book without playing.
  private var startingToken = NO_START
  private var pauseRequested = false

  override val playbackBlocked: Boolean
    get() = synchronized(lock) { blockers > 0 }

  // Book changes (start, read mode, voice) run one at a time.
  private val changeLock = Mutex()

  private val positions =
    NarrationPositionWriter(scope) { bookId, page, segmentId -> library.saveNarrationPosition(bookId, page, segmentId) }

  init {
    library.addDeleteListener(::onBookDeleted)
    bookText.addLanguageListener(::refresh)
  }

  override suspend fun startBook(
    bookId: String,
    at: NarrationStart?,
  ): Boolean {
    val token =
      synchronized(lock) {
        if (blockers > 0) return false
        pauseRequested = false
        startingToken = ++generation
        generation
      }
    return try {
      changeLock.withLock {
        try {
          val current = synchronized(lock) { if (generation == token) bound else return@withLock true }
          // A start at a chosen sentence replaces "heard again from the beginning".
          if (at != null && at != BOOK_START && prefs.finished?.bookId == bookId) prefs.finished = null
          if (current?.bookId == bookId) {
            resume(current, at, token)
            return@withLock true
          }
          detach(token)?.release()
          bind(bookId, at, token)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w(TAG, "Narration of book $bookId could not start", e)
          publish(token) { it.copy(snapshot = errorSnapshot(NarrationError.PageUnreadable(0, FailureReason.INTERNAL))) }
          false
        }
      }
    } finally {
      synchronized(lock) { if (startingToken == token) startingToken = NO_START }
    }
  }

  override fun play() {
    val (binding, bookId) =
      synchronized(lock) {
        if (blockers > 0) return
        // A play after a pause that the start in progress has not applied yet lets it play.
        if (startingToken == generation && pauseRequested) {
          pauseRequested = false
          return
        }
        bound to mutableState.value.bookId
      }
    val status = binding?.engine?.state?.value?.status
    when {
      binding != null && status == NarrationStatus.PAUSED -> binding.engine.play()
      status in ACTIVE -> Unit
      bookId == null -> Unit
      // A finished book is heard again from its beginning.
      status == NarrationStatus.ENDED -> launchStart(bookId, BOOK_START)
      // Stopped or failed: start again from the saved sentence.
      else -> launchStart(bookId, null)
    }
  }

  /** Pauses the bound engine; a start still in progress binds its book without playing. */
  override fun pause() {
    val binding =
      synchronized(lock) {
        if (startingToken == generation) pauseRequested = true
        bound
      }
    binding?.engine?.pause()
  }

  /** Stops narration and releases the engine and its output; the book stays selected. */
  override fun stop() {
    val released =
      synchronized(lock) {
        generation++
        val binding = bound
        bound = null
        val speed = mutableState.value.snapshot.speed
        mutableState.value = mutableState.value.copy(snapshot = NarrationSnapshot(speed = speed))
        binding
      }
    released?.release()
  }

  override fun nextSentence() {
    current()?.engine?.nextSentence()
  }

  override fun previousSentence() {
    current()?.engine?.previousSentence()
  }

  override fun nextPage() {
    current()?.engine?.nextPage()
  }

  override fun previousPage() {
    current()?.engine?.previousPage()
  }

  /**
   * Moves narration to [at]; with no engine bound, starts the selected book there. A paused
   * narration stays paused at the new place.
   */
  override fun seekTo(at: NarrationStart) {
    val (binding, bookId, blocked) = synchronized(lock) { Triple(bound, mutableState.value.bookId, blockers > 0) }
    val status = binding?.engine?.state?.value?.status
    when {
      binding != null && (status == NarrationStatus.PAUSED || status in ACTIVE) -> {
        binding.engine.seekTo(at)
        pauseIfBlocked(binding.engine)
      }
      // A seek from a stopped, ended or failed narration starts playback, which a block forbids.
      blocked -> Unit
      binding == null -> if (bookId != null) launchStart(bookId, at)
      status == NarrationStatus.IDLE -> binding.engine.start(at)
      else -> binding.engine.seekTo(at)
    }
  }

  /**
   * While [blocked], narration is paused and nothing starts it: play, start and seek requests
   * that would start playback are ignored. Used while another feature loads its own models (the
   * live camera), so a headset button cannot start narration next to them. Calls nest: playback
   * is allowed again after as many `false` calls as `true` calls.
   */
  fun setPlaybackBlocked(blocked: Boolean) {
    val binding =
      synchronized(lock) {
        blockers = if (blocked) blockers + 1 else maxOf(0, blockers - 1)
        bound
      }
    if (blocked) binding?.engine?.pause()
  }

  /** Changes the speed of the running narration only; [setVoice] stores a speed. */
  override fun setSpeed(speed: Float) {
    current()?.engine?.setSpeed(speed.coerceIn(MIN_SPEED, MAX_SPEED))
  }

  /**
   * Sets the sleep timer of the running narration. [SleepChoice.EndOfChapter] ends at the last
   * page of the chapter being read and is ignored when the book has no chapters.
   */
  override fun setSleepTimer(choice: SleepChoice?) {
    val binding = current() ?: return
    val timer =
      when (choice) {
        null -> null
        is SleepChoice.Minutes -> SleepTimer.AtTime(nowMs() + choice.minutes * MILLIS_PER_MINUTE, choice.minutes)
        SleepChoice.EndOfPage -> SleepTimer.EndOfPage
        SleepChoice.EndOfChapter -> {
          val snapshot = binding.engine.state.value
          val page = (snapshot.seekTarget ?: snapshot.active)?.pageIndex ?: return
          SleepTimer.EndOfChapter(binding.chapters?.lastPageOfChapter(page) ?: return)
        }
      }
    binding.engine.setSleepTimer(timer)
  }

  /**
   * Stores [mode] for the selected book and applies it: a running narration continues in the new
   * source after the sentence being heard, or stops with [NarrationError.NoVoice] when the new
   * voice language has no voice.
   */
  suspend fun setReadMode(mode: ReadMode) {
    val bookId = mutableState.value.bookId ?: return
    setReadMode(bookId, mode)
  }

  /**
   * Stores [mode] for [bookId]. When [bookId] is the selected book, the change applies as in
   * [setReadMode]; any other book reads it when it is started. For a book in Ottoman Turkish the
   * mode names the narration layer of every Ottoman book and is stored there.
   */
  suspend fun setReadMode(
    bookId: String,
    mode: ReadMode,
  ) {
    if (ottomanPrefs != null && isOttomanBook(bookId)) {
      ottomanPrefs.narrationLayer = OttomanReadMode.layer(mode)
    }
    settingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = null))
    settingsDao.setReadMode(bookId, mode.name)
    refresh(bookId)
  }

  /**
   * Stores [override] (null for the language default) and [speed] for the voice language of the
   * selected book: for that book only when [bookOnly], else in the global speech settings, which
   * the book then follows. A running narration switches to the result after the sentence being
   * written.
   */
  suspend fun setVoice(
    override: VoiceOverride?,
    speed: Float,
    bookOnly: Boolean,
  ) {
    val selected = mutableState.value
    val language = selected.voiceLanguage ?: return
    setVoice(selected.bookId, language, override, speed, bookOnly)
  }

  /**
   * Stores [override] (null for the language default) and [speed] as the [language] voice: for
   * [bookId] only when [bookOnly], else in the global speech settings, which [bookId] then follows
   * again. A global change with no book only changes the settings. The selected book switches to
   * the result after the sentence being heard, when the change reaches it.
   */
  suspend fun setVoice(
    bookId: String?,
    language: String,
    override: VoiceOverride?,
    speed: Float,
    bookOnly: Boolean,
  ) {
    val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
    if (bookOnly) {
      if (bookId == null) return
      settingsDao.insertIfAbsent(BookSettingsEntity(bookId, null, translate = false, viewMode = null))
      settingsDao.setNarrationVoice(bookId, override?.let(::encode), clamped)
    } else {
      updateSettings { it.withNarrationVoice(language, override, clamped) }
      if (bookId != null) settingsDao.setNarrationVoice(bookId, null, null)
    }
    if (bookId != null) refresh(bookId)
    // The selected book follows a global change unless it has its own voice; refresh re-reads it.
    val selected = mutableState.value.bookId
    if (!bookOnly && selected != null && selected != bookId) refresh(selected)
  }

  /**
   * Removes [bookId]'s own voice and speed, so it follows the global speech settings again; the
   * global settings are not changed. Applies like [setVoice] when [bookId] is the selected book.
   */
  suspend fun clearBookVoice(bookId: String) {
    settingsDao.setNarrationVoice(bookId, null, null)
    refresh(bookId)
  }

  /**
   * The book narrated last and where it resumes, or null when there is none or it was deleted. A
   * book whose narration reached its end resumes from its beginning.
   */
  override suspend fun lastBook(): Pair<String, NarrationStart>? {
    val bookId = prefs.lastBookId ?: return null
    if (library.book(bookId) == null) return null
    return bookId to startPoint(bookId)
  }

  /**
   * Where [bookId] resumes: its beginning when narration last ended there and the saved sentence
   * is still the last one heard, else the saved position.
   */
  private suspend fun startPoint(bookId: String): NarrationStart {
    val saved = library.position(bookId)
    val finished = prefs.finished
    if (finished != null && finished.bookId == bookId && finished.segmentId == saved?.segmentId) return BOOK_START
    return resumePoint(saved)
  }

  /**
   * Starts the bound book again: at [at] when given; otherwise a paused narration plays on, an
   * active one is left as it is, and a stopped, ended or failed one starts from [startPoint].
   * Nothing starts when the user paused during the start of [token].
   */
  private suspend fun resume(
    binding: Binding,
    at: NarrationStart?,
    token: Int,
  ) {
    val engine = binding.engine
    // Read before the pause check, so nothing suspends between that check and the start; a pause
    // that arrives after the check is applied by pauseIfHeld.
    val saved = if (at == null && engine.state.value.status !in RESUMABLE) startPoint(binding.bookId) else null
    if (pausedDuringStart(token)) return
    when {
      at != null -> engine.start(at)
      engine.state.value.status == NarrationStatus.PAUSED -> engine.play()
      engine.state.value.status in ACTIVE -> Unit
      saved != null -> engine.start(saved)
    }
    pauseIfHeld(engine, token)
  }

  private fun current(): Binding? = synchronized(lock) { bound }

  private fun launchStart(
    bookId: String,
    at: NarrationStart?,
  ) {
    scope.launch { startBook(bookId, at) }
  }

  /** Binds [bookId] and starts it; returns false when it cannot be narrated, as [startBook]. */
  private suspend fun bind(
    bookId: String,
    at: NarrationStart?,
    token: Int,
  ): Boolean {
    val book = library.book(bookId)
    if (book == null) {
      publish(token) { NarrationUiState() }
      return false
    }
    // A book without a stored language is sampled first, which can take a while on a scanned book.
    val detecting = settingsDao.get(book.id)?.sourceLanguage.isNullOrBlank()
    publish(token) {
      NarrationUiState(
        book.id,
        displayTitle(book.title),
        resolvingLanguage = detecting,
        snapshot = NarrationSnapshot(status = NarrationStatus.PREPARING),
      )
    }
    val resolution = resolve(book)
    if (resolution !is Resolution.Ready) {
      publish(token) { resolution.state }
      return false
    }
    val chapters = chapterIndex(bookId)
    val start = at ?: startPoint(bookId)
    // The book may have been deleted while its language was resolved.
    if (library.book(bookId) == null) {
      publish(token) { NarrationUiState() }
      return false
    }

    val job = SupervisorJob(scope.coroutineContext[Job])
    val bindingScope = CoroutineScope(scope.coroutineContext + job)
    val voice = resolution.voice
    val engine =
      NarrationEngine(
        scope = scope,
        dispatcher = engineDispatcher(),
        synth = synth(),
        sinkFactory = sinkFactory(),
        pages = script(bookId, book.pageCount, resolution.source),
        voice = NarrationVoice(voice.packId, voice.voiceName),
        speed = voice.speed,
        nowMs = nowMs,
        config = engineConfig,
        onPosition = { page, segmentId -> positions.post(bookId, page, segmentId) },
      )
    val binding = Binding(bookId, book.pageCount, engine, resolution.source, chapters, job)
    // Everything that can fail is set up before the binding is published, so a failure leaves no
    // engine, gate or state collector behind.
    try {
      val playing =
        engine.state
          .map { it.status in ACTIVE }
          .stateIn(bindingScope, SharingStarted.Eagerly, engine.state.value.status in ACTIVE)
      NarrationWorkGate(bookText.heavyWork).attach(bindingScope, playing, engine.readyAudioMs, engine.lookaheadFull)
      // Unconfined, so the state follows the engine within the same update and no change is lost.
      bindingScope.launch(Dispatchers.Unconfined) { mirror(binding) }
      prefs.lastBookId = bookId
    } catch (e: Exception) {
      binding.release()
      throw e
    }
    // Null when a newer start, stop or deletion replaced this one; else whether the book plays.
    val plays =
      synchronized(lock) {
        if (generation != token) return@synchronized null
        bound = binding
        // The book stays bound and idle after a pause during the start; the next play starts it.
        // Otherwise it shows as preparing until the engine takes the start, so the state never
        // passes through idle on its way to playing, which would read as a stop and give back the
        // audio focus the play took.
        val plays = !(startingToken == token && pauseRequested)
        val snapshot = engine.state.value.let { if (plays) it.copy(status = NarrationStatus.PREPARING) else it }
        mutableState.value = resolution.state.copy(chapters = chapters?.available == true, snapshot = snapshot)
        plays
      }
    when (plays) {
      null -> binding.release()
      true -> {
        engine.start(start)
        pauseIfHeld(engine, token)
      }
      false -> Unit
    }
    return true
  }

  /** Pauses [engine] again when playback was blocked while a start was already under way. */
  private fun pauseIfBlocked(engine: NarrationEngine) {
    if (synchronized(lock) { blockers > 0 }) engine.pause()
  }

  /** True when the user paused while the start of [token] was in progress. */
  private fun pausedDuringStart(token: Int): Boolean = synchronized(lock) { startingToken == token && pauseRequested }

  /**
   * Pauses [engine] again when playback was blocked, or the user paused, while the start of
   * [token] was handing the book to it.
   */
  private fun pauseIfHeld(
    engine: NarrationEngine,
    token: Int,
  ) {
    if (pausedDuringStart(token)) engine.pause() else pauseIfBlocked(engine)
  }

  /**
   * Copies the engine state of [binding] into the session state while it is bound, and records the
   * last sentence heard when narration reaches the end of the book.
   */
  private suspend fun mirror(binding: Binding) {
    var previous: NarrationStatus? = null
    binding.engine.state.collect { snapshot ->
      synchronized(lock) {
        if (bound === binding) mutableState.value = mutableState.value.copy(snapshot = snapshot)
      }
      if (snapshot.status == NarrationStatus.ENDED && previous != NarrationStatus.ENDED) {
        snapshot.active?.let { prefs.finished = NarrationPreferences.Finished(binding.bookId, it.segmentId) }
      }
      previous = snapshot.status
    }
  }

  /**
   * Re-reads the language, read mode and voice of [bookId] and applies them to the state and a
   * running engine.
   */
  private suspend fun refresh(bookId: String) {
    val token = synchronized(lock) { generation }
    changeLock.withLock {
      val book = library.book(bookId) ?: return
      val resolution = resolve(book)
      val binding = synchronized(lock) { bound?.takeIf { it.bookId == bookId && generation == token } }
      when {
        binding == null -> publish(token) { if (it.bookId == bookId) resolution.state.copy(chapters = it.chapters) else it }
        resolution !is Resolution.Ready -> {
          detach(token)?.release()
          publish(token) { resolution.state.copy(chapters = it.chapters) }
        }
        else -> {
          if (resolution.source != binding.source) {
            binding.source = resolution.source
            binding.engine.setPages(script(bookId, binding.pageCount, resolution.source))
          }
          binding.engine.setVoice(NarrationVoice(resolution.voice.packId, resolution.voice.voiceName))
          binding.engine.setSpeed(resolution.voice.speed)
          publish(token) { it.copy(readMode = resolution.state.readMode, voiceLanguage = resolution.state.voiceLanguage) }
        }
      }
    }
  }

  private fun script(
    bookId: String,
    pageCount: Int,
    source: NarrationSource,
  ) = NarrationScript(
    bookText.access(bookId),
    pageCount,
    source,
    ottoman = if (source.otaLayer != null) ottomanText(bookId) else null,
  )

  /** How [book] is narrated now, or why it cannot be. */
  private suspend fun resolve(book: BookEntity): Resolution {
    val base = NarrationUiState(bookId = book.id, bookTitle = displayTitle(book.title))
    val language =
      try {
        bookText.bookLanguage(book.id)
      } catch (e: MissingPackException) {
        return Resolution.Blocked(base.copy(snapshot = errorSnapshot(NarrationError.MissingPack(MissingPackKind.OCR, null))))
      } catch (e: PageExtractionException) {
        return Resolution.Blocked(base.copy(snapshot = errorSnapshot(NarrationError.PageUnreadable(0, e.reason))))
      }
    val settings = settingsDao.get(book.id)
    val ottomanLayer = ottomanPrefs?.takeIf { AppLanguages.isOttoman(language.code) }?.narrationLayer
    val readMode = ottomanLayer?.let(OttomanReadMode::of) ?: parseReadMode(settings?.readMode)
    val withMode = base.copy(readMode = readMode)
    val source = NarrationSourceResolver.resolve(language, readMode) ?: return Resolution.Blocked(withMode)
    val state = withMode.copy(voiceLanguage = source.voiceLanguage)
    val voiceLanguage = source.voiceLanguage
    if (!withContext(catalogDispatcher) { hasVoice(voiceLanguage) }) {
      return Resolution.Blocked(state.copy(snapshot = errorSnapshot(NarrationError.NoVoice(voiceLanguage))))
    }
    val bookVoice = parseVoiceOverride(settings?.voiceName)?.takeIf { usable(voiceLanguage, it) }
    val resolved = resolveVoice(voiceLanguage, bookVoice, settings?.speechSpeed)
    // The global voice can name a pack deleted since, or a withheld voice; the language's
    // default voice reads then, rather than every sentence failing.
    val named = resolved.voiceName?.let { VoiceOverride(resolved.packId, it) }
    val voice = if (named != null && !usable(voiceLanguage, named)) resolved.copy(packId = null, voiceName = null) else resolved
    return Resolution.Ready(state.copy(snapshot = NarrationSnapshot(speed = voice.speed)), source, voice)
  }

  /**
   * The read mode [bookId] is narrated in: for a book in Ottoman Turkish the one of the narration
   * layer of every Ottoman book, else the book's stored mode.
   */
  suspend fun readMode(bookId: String): ReadMode {
    val ottomanLayer = ottomanPrefs?.takeIf { isOttomanBook(bookId) }?.narrationLayer
    return ottomanLayer?.let(OttomanReadMode::of) ?: parseReadMode(settingsDao.get(bookId)?.readMode)
  }

  /**
   * Whether [bookId] is narrated as Ottoman Turkish. It uses the same language as narration
   * ([BookTextServices.bookLanguage]), which includes a detection too weak to be stored, so the
   * voice sheet and playback never disagree on the layer; a book whose language cannot be read
   * falls back to its stored language.
   */
  private suspend fun isOttomanBook(bookId: String): Boolean {
    val code =
      try {
        bookText.bookLanguage(bookId).code
      } catch (e: MissingPackException) {
        settingsDao.get(bookId)?.sourceLanguage
      } catch (e: PageExtractionException) {
        settingsDao.get(bookId)?.sourceLanguage
      }
    return AppLanguages.isOttoman(code)
  }

  /** Whether [voice] may read [language]: it is installed and offered ([VoiceTraits.offered]). */
  private suspend fun usable(
    language: String,
    voice: VoiceOverride,
  ): Boolean =
    VoiceTraits.offered(voice.packId.orEmpty(), voice.voiceName) &&
      withContext(catalogDispatcher) { voiceInstalled(language, voice) }

  private suspend fun chapterIndex(bookId: String): ChapterIndex? =
    try {
      bookText.chapterIndex(bookId)
    } catch (e: PageExtractionException) {
      null
    }

  /** Takes the binding unless a newer start, stop or deletion came after [token]. */
  private fun detach(token: Int): Binding? =
    synchronized(lock) {
      if (generation != token) return null
      val binding = bound
      bound = null
      binding
    }

  /** Replaces the state unless a newer start, stop or deletion came after [token]. */
  private inline fun publish(
    token: Int,
    update: (NarrationUiState) -> NarrationUiState,
  ) {
    synchronized(lock) {
      if (generation == token) mutableState.value = update(mutableState.value)
    }
  }

  private suspend fun onBookDeleted(bookId: String) {
    positions.forget(bookId)
    var released: Binding? = null
    synchronized(lock) {
      if (mutableState.value.bookId == bookId || bound?.bookId == bookId) {
        generation++
        released = bound
        bound = null
        mutableState.value = NarrationUiState()
      }
    }
    released?.release()
    if (prefs.lastBookId == bookId) prefs.lastBookId = null
    if (prefs.finished?.bookId == bookId) prefs.finished = null
  }

  private companion object {
    const val TAG = "NarrationSession"
    const val MIN_SPEED = 0.5f
    const val MAX_SPEED = 2.0f
    const val MILLIS_PER_MINUTE = 60_000L
    const val NO_START = -1
    val ACTIVE = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

    // Engine states that continue where they are, without a start point.
    val RESUMABLE = ACTIVE + NarrationStatus.PAUSED
    val BOOK_START = NarrationStart(0, null)

    fun errorSnapshot(error: NarrationError) = NarrationSnapshot(status = NarrationStatus.ERROR, error = error)

    fun parseReadMode(stored: String?): ReadMode = runCatching { ReadMode.valueOf(stored.orEmpty()) }.getOrNull() ?: ReadMode.TRANSLATION

    fun encode(voice: VoiceOverride): String = voice.packId?.let { encodeVoiceOverride(it, voice.voiceName) } ?: voice.voiceName
  }
}

/**
 * These settings with [voice] (null for the language default) and [speed] as the global speech
 * choice for [language], in the keys the speech service reads: the voice in
 * [AppSettings.ttsVoiceOverrides] and the speed under `"$language:$voiceName"`. Without a voice
 * the speed becomes the default speed, as in the translator screen.
 */
internal fun AppSettings.withNarrationVoice(
  language: String,
  voice: VoiceOverride?,
  speed: Float,
): AppSettings =
  if (voice == null) {
    copy(ttsVoiceOverrides = ttsVoiceOverrides - language, ttsPlaybackSpeed = speed)
  } else {
    val encoded = voice.packId?.let { encodeVoiceOverride(it, voice.voiceName) } ?: voice.voiceName
    copy(
      ttsVoiceOverrides = ttsVoiceOverrides + (language to encoded),
      ttsPlaybackSpeedOverrides = ttsPlaybackSpeedOverrides + ("$language:${voice.voiceName}" to speed),
    )
  }
