package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.narration.audio.AudioSink
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.audio.FrameTimeline
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Plays narration items through one [AudioSink] and reports the sentence being heard.
 *
 * Three coroutines share the work. The synthesis worker turns items into PCM in reading order, at
 * most [EngineConfig.maxAheadItems] items and [EngineConfig.maxAheadMs] of audio ahead of the
 * writer. The writer copies PCM into the sink in [EngineConfig.sliceMs] slices and records each
 * item's first frame in [timeline]; an item that has started is written to its end with the same
 * PCM. The poller reads [AudioSink.headFrames] every [EngineConfig.pollMs] while the sink plays and
 * maps it through [timeline] to [NarrationSnapshot.active]. The highlight therefore follows the
 * audio that has been played, never synthesis or writing, and while playing only the poller reads
 * the head.
 *
 * All engine state is confined to [dispatcher], which must run one task at a time (see
 * [confinedDispatcher]); only the synthesis call itself does work elsewhere. Public methods may be
 * called from any thread: they post to that dispatcher and take effect in call order.
 *
 * Navigation (seek, skip, page jump) pauses and flushes the sink, cancels synthesis, starts a new
 * [timeline] epoch at the head read back from the device, and plays again once the target's first
 * PCM is written. Navigation requests that arrive while a target is still being prepared move that
 * target, so only the last one is synthesized and the sink is flushed only when it holds audio.
 * Speed, voice and source changes discard PCM that has not started playing and synthesize it again;
 * the item being written ends as it was synthesized.
 *
 * Reading continues from page to page. The page after the last loaded one is due once the
 * sentence being heard is one of the last [EngineConfig.prefetchLastItems] loaded sentences or the
 * audio left in the loaded pages is at most [EngineConfig.prefetchAheadMs]. The audio left counts
 * the PCM not yet played plus an estimate for the loaded sentences not yet synthesized, so neither
 * a page start nor a short page delays the request. A page load holds the single heavy-work slot
 * for as long as OCR or a translation batch runs, so when the next page is due the worker first
 * synthesizes every loaded sentence, beyond [EngineConfig.maxAheadItems] but within
 * [EngineConfig.maxAheadMs], and only then requests the page at
 * [HeavyWorkQueue.PRIORITY_NARRATED_PAGE]; the audio left then covers the load.
 *
 * A page that cannot be read or translated is passed over with [NarrationNote.PageSkipped];
 * [MAX_FAILED_PAGES] failed pages in a row stop narration with that page's error once the audio
 * before it has played. A missing pack stops narration at the first page that needs it, since
 * every later page would fail the same way. [start] forgets the loaded pages, so a page that
 * failed before (for example before its pack was installed) is read again.
 *
 * A [SleepTimer] pauses between two sentences: the writer does not start a sentence past the
 * timer's limit, and narration pauses when the output has played everything written. Nothing of
 * that sentence is heard, it is not highlighted, and play resumes at its start.
 */
class NarrationEngine(
  scope: CoroutineScope,
  dispatcher: CoroutineDispatcher,
  private val synth: NarrationSynth,
  private val sinkFactory: AudioSinkFactory,
  pages: NarrationPages,
  voice: NarrationVoice,
  speed: Float,
  private val nowMs: () -> Long,
  private val config: EngineConfig = EngineConfig(),
  private val onPosition: (pageIndex: Int, segmentId: String) -> Unit = { _, _ -> },
) {
  private val engineJob = SupervisorJob(scope.coroutineContext[Job])
  private val engineScope = CoroutineScope(scope.coroutineContext + engineJob + dispatcher)

  private val mutableState = MutableStateFlow(NarrationSnapshot(speed = speed))
  val state: StateFlow<NarrationSnapshot> = mutableState.asStateFlow()

  private val mutableReadyAudioMs = MutableStateFlow(0L)

  /** Synthesized audio not yet played: queued for the writer, being written, or in the sink. */
  val readyAudioMs: StateFlow<Long> = mutableReadyAudioMs.asStateFlow()

  private val mutableLookaheadFull = MutableStateFlow(false)

  /**
   * True while the synthesis worker is idle because nothing more needs preparing now: its lookahead
   * limits are reached, it waits for the next page, or the book has no further items.
   */
  val lookaheadFull: StateFlow<Boolean> = mutableLookaheadFull.asStateFlow()

  /** Start frames of the items written to the current sink epoch. */
  internal val timeline = FrameTimeline()

  private var pages = pages
  private var voice = voice
  private var speed = speed

  private val script = ArrayList<NarrationItem>()
  private val scriptIndex = HashMap<String, Int>()
  private var firstLoadedPage = 0
  private var lastLoadedPage = -1
  private val pageLock = Mutex()

  private var generation = 0
  private var synthJob: Job? = null
  private var nextToSynth = 0
  private var synthDone = false
  private var pendingError: NarrationError? = null
  private var consecutiveFailures = 0
  private val ready = ArrayDeque<Prepared>()
  private val synthWake = Channel<Unit>(Channel.CONFLATED)

  private var sink: AudioSink? = null
  private var sinkPlaying = false
  private var wantPlay = false
  private var epochBase = 0L
  private var writtenFrame = 0L
  private var lastHead = 0L
  private var writing: Writing? = null
  private var lastWritten: NarrationItem? = null
  private val marked = HashMap<String, NarrationItem>()
  private var activeEpoch = -1
  private val writerWake = Channel<Unit>(Channel.CONFLATED)
  private var pollerJob: Job? = null

  private val navigations = ArrayDeque<Navigation>()
  private var navigationJob: Job? = null
  private var seekTarget: NarrationItem?
    get() = mutableState.value.seekTarget
    set(value) {
      val state = mutableState.value
      // Any new target, even the held sentence itself, is the user's or the head's, not the timer's.
      if (state.seekTarget != value || state.sleepHeld) mutableState.value = state.copy(seekTarget = value, sleepHeld = false)
    }
  private var outputRebuilt = false
  private val rebuildTimes = ArrayDeque<Long>()
  private var resynthesisPending = false

  private var prefetchJob: Job? = null
  private var prefetchError: NarrationError? = null
  private var measuredMs = 0L
  private var measuredChars = 0L
  private var sleepPage: Int? = null
  private var consecutivePageFailures = 0

  init {
    engineScope.launch { writerLoop() }
    // When the parent scope is cancelled before release(), no engine coroutine runs any more, so
    // the output is released here; AudioSink.release is idempotent.
    engineJob.invokeOnCompletion { sink?.let(::releaseQuietly) }
  }

  /** Starts narration at [at], replacing whatever was playing, and plays once audio is ready. */
  fun start(at: NarrationStart) =
    post {
      clearAll()
      mutableState.value = NarrationSnapshot(status = NarrationStatus.PREPARING, speed = speed, sleep = mutableState.value.sleep)
      wantPlay = true
      navigate(Navigation.To(at))
    }

  fun play() =
    post {
      if (status() != NarrationStatus.PAUSED) return@post
      wantPlay = true
      setStatus(NarrationStatus.PREPARING)
      guardOutput { startPlaybackIfWanted() }
      finishIfIdle()
      wake(writerWake)
    }

  /** Pauses the output; the head, the buffered audio and the highlight are kept. */
  fun pause() =
    post {
      val status = status()
      if (status != NarrationStatus.PLAYING && status != NarrationStatus.BUFFERING && status != NarrationStatus.PREPARING) return@post
      wantPlay = false
      val paused = pauseSink()
      setStatus(NarrationStatus.PAUSED)
      mutableState.value.active?.let { onPosition(it.pageIndex, it.segmentId) }
      // A dead output is rebuilt while paused; play() then resumes at the start of the sentence.
      if (!paused) onOutputFailure()
    }

  /** Stops narration and releases the output. */
  fun stop() =
    post {
      clearAll()
      releaseSink()
      mutableState.value = NarrationSnapshot(speed = speed, sleep = mutableState.value.sleep)
    }

  /** Stops narration for good; later calls have no effect. */
  fun release() =
    post {
      clearAll()
      releaseSink()
      mutableState.value = NarrationSnapshot(speed = speed)
      engineScope.cancel()
    }

  fun nextSentence() = postNavigation(Navigation.NextSentence)

  /** The item before the current one, the last item of an earlier page at a page start, or the first item again. */
  fun previousSentence() = postNavigation(Navigation.PreviousSentence)

  fun nextPage() = postNavigation(Navigation.NextPage)

  fun previousPage() = postNavigation(Navigation.PreviousPage)

  fun seekTo(at: NarrationStart) = postNavigation(Navigation.To(at))

  fun setSpeed(speed: Float) =
    post {
      if (speed == this.speed) return@post
      this.speed = speed
      resetSpeechRate()
      mutableState.value = mutableState.value.copy(speed = speed)
      resynthesizeAhead()
    }

  fun setVoice(voice: NarrationVoice) =
    post {
      if (voice == this.voice) return@post
      this.voice = voice
      resetSpeechRate()
      resynthesizeAhead()
    }

  /**
   * Reads from [pages] from now on. The audio already written plays out; narration continues with
   * the first item of the new source after the last item written, on that item's page.
   */
  fun setPages(pages: NarrationPages) =
    post {
      this.pages = pages
      if (status() == NarrationStatus.IDLE) {
        clearScript()
        return@post
      }
      navigate(Navigation.Source)
    }

  /**
   * Pauses narration between two sentences as [timer] says, or never when null.
   * [SleepTimer.EndOfPage] takes the page being read now, and later the target page of a start or
   * jump. [SleepTimer.EndOfChapter] is dropped when a start or jump lands past its last page.
   */
  fun setSleepTimer(timer: SleepTimer?) =
    post {
      mutableState.value = mutableState.value.copy(sleep = timer)
      sleepPage = if (timer == SleepTimer.EndOfPage) (seekTarget ?: mutableState.value.active)?.pageIndex else null
      wake(writerWake)
    }

  private fun post(block: () -> Unit) {
    engineScope.launch { block() }
  }

  private fun postNavigation(navigation: Navigation) =
    post {
      if (status() == NarrationStatus.IDLE) return@post
      navigate(navigation)
    }

  private fun status() = mutableState.value.status

  private fun setStatus(status: NarrationStatus) {
    if (mutableState.value.status != status) mutableState.value = mutableState.value.copy(status = status)
  }

  // Navigation

  private sealed interface Navigation {
    data class To(
      val at: NarrationStart,
    ) : Navigation

    data object NextSentence : Navigation

    data object PreviousSentence : Navigation

    data object NextPage : Navigation

    data object PreviousPage : Navigation

    data object Source : Navigation
  }

  /**
   * Where a batch of navigation requests leads. Targets name items rather than script positions,
   * because a later request in the batch may reload the script.
   */
  private sealed interface Target {
    /** Play from [item] after a flush. */
    data class Seek(
      val item: NarrationItem,
    ) : Target

    /** Keep the written audio and continue synthesis at [item], or end when null. */
    data class Continue(
      val item: NarrationItem?,
    ) : Target

    /** Nothing to read at or after the requested position. */
    data object End : Target
  }

  private fun navigate(navigation: Navigation) {
    navigations.addLast(navigation)
    if (navigationJob?.isActive != true) navigationJob = engineScope.launch { runNavigations() }
  }

  /**
   * Resolves every queued request, each relative to the target of the one before, and applies
   * only the final target. Requests that arrive while a page loads join the same batch.
   */
  private suspend fun runNavigations() {
    stopSynth()
    cancelPrefetch()
    consecutivePageFailures = 0
    var target: Target? = null
    var index: Int? = null
    try {
      while (true) {
        val navigation = navigations.removeFirstOrNull() ?: break
        val base = (target as? Target.Seek)?.item ?: seekTarget ?: mutableState.value.active
        target = resolve(navigation, base) ?: target
      }
      val item =
        when (val final = target) {
          is Target.Seek -> final.item
          is Target.Continue -> final.item
          else -> null
        }
      if (item != null) index = pageLock.withLock { locate(item) }
    } catch (e: CancellationException) {
      throw e
    } catch (e: PageFailure) {
      fail(pageError(e))
      return
    }
    navigationJob = null
    val resynthesize = resynthesisPending
    resynthesisPending = false
    when (target) {
      is Target.Seek -> {
        followSleepTimer(target.item)
        if (index == null) endNow() else seek(index)
      }
      is Target.Continue -> continueAt(index)
      Target.End -> endNow()
      null -> if (resynthesize) resynthesizeAhead() else startSynth()
    }
    // Requests that arrived after the batch was resolved start the next batch from this target.
    if (navigations.isNotEmpty()) navigationJob = engineScope.launch { runNavigations() }
  }

  /** The target of [navigation] from [base], or null when it leads nowhere and the current target stays. */
  private suspend fun resolve(
    navigation: Navigation,
    base: NarrationItem?,
  ): Target? =
    pageLock.withLock {
      when (navigation) {
        is Navigation.To -> resolveStart(navigation.at)
        Navigation.NextSentence -> {
          val index = base?.let { locate(it) } ?: return@withLock null
          if (appendUntil { index + 1 < script.size }) Target.Seek(script[index + 1]) else null
        }
        Navigation.PreviousSentence -> {
          val index = base?.let { locate(it) } ?: return@withLock null
          val current = script[index]
          if (index > 0) Target.Seek(script[index - 1]) else Target.Seek(lastItemBefore(current.pageIndex)?.let { script[it] } ?: current)
        }
        Navigation.NextPage -> {
          val page = (base?.pageIndex ?: firstLoadedPage) + 1
          if (page >= pages.pageCount) null else firstItemFrom(page)?.let { Target.Seek(script[it]) }
        }
        Navigation.PreviousPage -> {
          // Without a readable earlier page the current page starts again, as in a media player.
          val page = base?.pageIndex ?: firstLoadedPage
          val index = lastItemBefore(page) ?: firstItemFrom(page)
          index?.let { Target.Seek(script[firstIndexOfPage(script[it].pageIndex)]) }
        }
        Navigation.Source -> resolveSource(base)
      }
    }

  private suspend fun resolveStart(at: NarrationStart): Target {
    if (pages.pageCount == 0) return Target.End
    val page = at.pageIndex.coerceIn(0, pages.pageCount - 1)
    if (page < firstLoadedPage || page > lastLoadedPage) rebuildAt(page, loadPage(page))
    val saved = at.segmentId?.let { scriptIndex[it] }?.takeIf { script[it].pageIndex == page }
    val index = saved ?: firstItemFrom(page)
    return if (index == null) Target.End else Target.Seek(script[index])
  }

  /**
   * After a source change the written audio plays out and reading continues after the last item
   * written. Before anything is written the start position is read again from the new source.
   */
  private suspend fun resolveSource(base: NarrationItem?): Target? {
    val anchor = writing?.takeIf { it.written > 0 }?.prepared?.item ?: lastWritten
    if (anchor == null) {
      val restart = base ?: return null
      return resolveStart(NarrationStart(restart.pageIndex, restart.segmentId))
    }
    rebuildAt(anchor.pageIndex, loadPage(anchor.pageIndex))
    var index = script.indexOfFirst { it.pageIndex == anchor.pageIndex && it.index > anchor.index }
    if (index < 0) {
      val size = script.size
      if (appendUntil { script.size > size }) index = size
    }
    return Target.Continue(if (index >= 0) script[index] else null)
  }

  /** Script index of [item], loading its page when the script does not hold it. */
  private suspend fun locate(item: NarrationItem): Int? {
    scriptIndex[item.segmentId]?.let { return it }
    rebuildAt(item.pageIndex, loadPage(item.pageIndex))
    return scriptIndex[item.segmentId] ?: firstItemFrom(item.pageIndex)
  }

  /** Index of the first item on [page] or a later page, loading pages as needed. */
  private suspend fun firstItemFrom(page: Int): Int? {
    if (page < firstLoadedPage || page > lastLoadedPage + 1) rebuildAt(page, loadPage(page))
    while (true) {
      val index = script.indexOfFirst { it.pageIndex >= page }
      if (index >= 0) return index
      if (!appendNextPage()) return null
    }
  }

  /**
   * Index of the last item on the nearest earlier page that has items, or null when none has.
   * Earlier pages that fail are passed over and never stop narration.
   */
  private suspend fun lastItemBefore(page: Int): Int? {
    for (earlier in page - 1 downTo 0) {
      if (earlier in firstLoadedPage..lastLoadedPage) {
        val index = script.indexOfLast { it.pageIndex == earlier }
        if (index >= 0) return index
        continue
      }
      val loaded = loadPage(earlier, backward = true)
      if (loaded is PageScript.Items && loaded.items.isNotEmpty()) {
        rebuildAt(earlier, loaded)
        return script.size - 1
      }
    }
    return null
  }

  private fun firstIndexOfPage(page: Int): Int = script.indexOfFirst { it.pageIndex == page }

  private suspend fun appendUntil(done: () -> Boolean): Boolean {
    while (!done()) {
      if (!appendNextPage()) return false
    }
    return true
  }

  // Script

  private class PageFailure(
    val pageIndex: Int,
    override val cause: Exception,
  ) : Exception(cause)

  /**
   * The narration of [pageIndex]. A page that fails is passed over as a page without items and
   * noted; the [MAX_FAILED_PAGES]th failure in a row in reading order is thrown as a [PageFailure].
   * A [backward] lookup (previous sentence or page) never counts toward that limit, so moving back
   * over unreadable pages does not stop narration.
   */
  private suspend fun loadPage(
    pageIndex: Int,
    backward: Boolean = false,
  ): PageScript {
    try {
      val loaded = pages.page(pageIndex, HeavyWorkQueue.PRIORITY_NARRATED_PAGE)
      if (!backward) consecutivePageFailures = 0
      return loaded
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      val failure = PageFailure(pageIndex, e)
      // A missing pack fails every later page the same way, so reading stops at the first one.
      if (!backward && e is MissingPackException) throw failure
      if (!backward && ++consecutivePageFailures >= MAX_FAILED_PAGES) throw failure
      addNote(NarrationNote.PageSkipped(pageIndex, pageError(failure)))
      return PageScript.Items(pageIndex, emptyList(), emptyList())
    }
  }

  private fun addNote(note: NarrationNote) {
    val notes = mutableState.value.notes
    if (note !in notes) mutableState.value = mutableState.value.copy(notes = notes + note)
  }

  /** Appends the page after the loaded ones; false at the end of the book. */
  private suspend fun appendNextPage(): Boolean {
    val page = lastLoadedPage + 1
    if (page >= pages.pageCount) return false
    val loaded = loadPage(page)
    if (lastLoadedPage + 1 != page) return true
    append(loaded)
    return true
  }

  private fun rebuildAt(
    page: Int,
    loaded: PageScript,
  ) {
    clearScript()
    firstLoadedPage = page
    lastLoadedPage = page - 1
    append(loaded)
  }

  private fun clearScript() {
    script.clear()
    scriptIndex.clear()
    firstLoadedPage = 0
    lastLoadedPage = -1
  }

  private fun append(loaded: PageScript) {
    lastLoadedPage = loaded.pageIndex
    when (loaded) {
      is PageScript.NoText -> noteNoText(loaded.pageIndex)
      is PageScript.Items -> {
        for (item in loaded.items) {
          scriptIndex[item.segmentId] = script.size
          script += item
        }
        loaded.skipped.forEach(::addSkipped)
      }
    }
  }

  private fun noteNoText(page: Int) {
    val notes = mutableState.value.notes
    val last = notes.lastOrNull()
    val updated =
      when {
        last is NarrationNote.NoTextPages && last.last == page - 1 -> notes.dropLast(1) + last.copy(last = page)
        last is NarrationNote.NoTextPages && page in last.first..last.last -> notes
        else -> notes + NarrationNote.NoTextPages(page, page)
      }
    mutableState.value = mutableState.value.copy(notes = updated)
  }

  private fun addSkipped(skipped: SkippedSegment) {
    val current = mutableState.value.skipped
    if (current.none { it.segmentId == skipped.segmentId }) {
      mutableState.value = mutableState.value.copy(skipped = current + skipped)
    }
  }

  // Synthesis

  private class Prepared(
    val item: NarrationItem,
    val scriptIndex: Int,
    val chunks: List<ShortArray>,
    val sampleRate: Int,
  ) {
    val frames: Long = chunks.sumOf { it.size.toLong() }
  }

  private sealed interface Outcome {
    class Audio(
      val chunks: List<ShortArray>,
      val sampleRate: Int,
    ) : Outcome

    data object Silent : Outcome

    data object Failed : Outcome

    data object NoVoice : Outcome
  }

  private fun startSynth() {
    stopSynth()
    val gen = generation
    synthJob = engineScope.launch { synthLoop(gen) }
  }

  private fun stopSynth() {
    generation++
    synthJob?.cancel()
    synthJob = null
    mutableLookaheadFull.value = false
  }

  /**
   * The lookahead limits. While the next page is due the item limit does not apply, so every loaded
   * sentence is synthesized before the page load takes the heavy-work slot.
   */
  private fun aheadFull(): Boolean =
    mutableReadyAudioMs.value >= config.maxAheadMs || (ready.size >= config.maxAheadItems && !prefetchDue())

  private suspend fun synthLoop(gen: Int) {
    while (true) {
      if (aheadFull()) {
        mutableLookaheadFull.value = true
        synthWake.receive()
        continue
      }
      if (nextToSynth >= script.size) {
        if (prefetchJob?.isActive != true) {
          prefetchError?.let { error ->
            // The page after the script could not be read: what was synthesized plays, then narration stops.
            pendingError = error
            synthDone = true
            mutableLookaheadFull.value = true
            finishIfIdle()
            return
          }
          if (lastLoadedPage + 1 >= pages.pageCount) {
            synthDone = true
            mutableLookaheadFull.value = true
            finishIfIdle()
            return
          }
          // With nothing left to play the next page is needed now, whatever the prefetch rule says.
          checkPrefetch(force = drained())
        }
        // Idle until the next page is appended or the prefetch rule fires on a later poll.
        mutableLookaheadFull.value = true
        synthWake.receive()
        continue
      }
      mutableLookaheadFull.value = false
      val index = nextToSynth
      val item = script[index]
      val outcome = synthesize(item)
      if (gen != generation) return
      nextToSynth = index + 1
      when (outcome) {
        is Outcome.Audio -> {
          consecutiveFailures = 0
          measuredMs += outcome.chunks.sumOf { it.size.toLong() } * MILLIS_PER_SECOND / outcome.sampleRate
          measuredChars += item.spokenText.length
          ready.addLast(Prepared(item, index, outcome.chunks, outcome.sampleRate))
          refreshReadyAudio()
          wake(writerWake)
        }
        Outcome.Silent -> Unit
        Outcome.Failed -> {
          addSkipped(SkippedSegment(item.segmentId, item.pageIndex, SkipReason.SYNTHESIS))
          consecutiveFailures++
          if (consecutiveFailures >= config.maxConsecutiveFailures) {
            // Audio synthesized before the failures still plays; the poller stops when it ends.
            pendingError = NarrationError.RepeatedSynthesisFailure
            synthDone = true
            finishIfIdle()
            return
          }
        }
        Outcome.NoVoice -> {
          fail(NarrationError.NoVoice(item.language))
          return
        }
      }
    }
  }

  private suspend fun synthesize(item: NarrationItem): Outcome {
    val audio: List<PcmAudio> =
      try {
        synth.synthesize(item.spokenText, item.language, voice, speed)
      } catch (e: CancellationException) {
        throw e
      } catch (e: NarrationSynthException) {
        return if (e.kind == NarrationSynthException.Kind.NO_VOICE) Outcome.NoVoice else Outcome.Failed
      } catch (e: Exception) {
        return Outcome.Failed
      }
    val chunks = audio.filter { it.pcmSamples.isNotEmpty() }
    if (chunks.isEmpty()) return Outcome.Silent
    val sampleRate = chunks.first().sampleRate
    if (sampleRate <= 0 || chunks.any { it.sampleRate != sampleRate }) return Outcome.Failed
    // The synth ends every item with the sentence pause; a paragraph's last sentence gets the
    // rest of the paragraph pause, as part of its own audio so its highlight lasts through it.
    val paragraphPause =
      if (item.endsParagraph) {
        listOf(ShortArray((sampleRate.toLong() * (NarrationPauses.PARAGRAPH_MS - NarrationPauses.SENTENCE_MS) / 1000).toInt()))
      } else {
        emptyList()
      }
    return Outcome.Audio(chunks.map { it.pcmSamples } + paragraphPause, sampleRate)
  }

  /** Drops PCM that has not started playing and synthesizes it again with the current voice and speed. */
  private fun resynthesizeAhead() {
    val status = status()
    if (status == NarrationStatus.IDLE || status == NarrationStatus.ENDED || status == NarrationStatus.ERROR) return
    if (navigationJob?.isActive == true) {
      resynthesisPending = true
      return
    }
    stopSynth()
    var restart: Int? = null
    writing?.takeIf { it.written == 0L }?.let {
      restart = it.prepared.scriptIndex
      writing = null
    }
    ready.firstOrNull()?.let { first -> restart = minOf(restart ?: first.scriptIndex, first.scriptIndex) }
    ready.clear()
    restart?.let { nextToSynth = it }
    synthDone = false
    pendingError = null
    refreshReadyAudio()
    startSynth()
  }

  // Output

  private class Writing(
    val prepared: Prepared,
  ) {
    var chunk = 0
    var offset = 0
    var written = 0L
  }

  private enum class WriteResult { IDLE, BLOCKED }

  private suspend fun writerLoop() {
    while (true) {
      when (writeAvailable()) {
        WriteResult.IDLE -> writerWake.receive()
        WriteResult.BLOCKED -> if (sinkPlaying) delay(config.pollMs) else writerWake.receive()
      }
    }
  }

  /** Writes queued PCM until the sink is full or nothing is left. */
  private fun writeAvailable(): WriteResult {
    try {
      return writeQueued()
    } catch (e: Exception) {
      onOutputFailure()
      return WriteResult.IDLE
    } finally {
      refreshReadyAudio()
    }
  }

  /** @throws Exception from the sink or its factory, which [writeAvailable] turns into a rebuild. */
  private fun writeQueued(): WriteResult {
    while (true) {
      val current = writing ?: takeNext() ?: return if (ready.isEmpty()) WriteResult.IDLE else WriteResult.BLOCKED
      val output = sink ?: return WriteResult.BLOCKED
      val chunk = current.prepared.chunks[current.chunk]
      val length = minOf(sliceFrames(output.sampleRate), chunk.size - current.offset)
      val accepted = output.write(chunk, current.offset, length)
      if (accepted <= 0) return WriteResult.BLOCKED
      if (current.written == 0L) {
        // The mark is the frame index of the item's first sample, recorded before any later write.
        val item = current.prepared.item
        timeline.mark(item.segmentId, writtenFrame)
        marked[item.segmentId] = item
      }
      current.offset += accepted
      current.written += accepted
      writtenFrame += accepted
      if (current.offset == chunk.size) {
        current.chunk++
        current.offset = 0
        if (current.chunk == current.prepared.chunks.size) {
          writing = null
          lastWritten = current.prepared.item
        }
      }
      startPlaybackIfWanted()
    }
  }

  /**
   * Moves the next prepared item to the writer. An item at another sample rate waits until the
   * sink has played everything written, then opens a new sink and timeline epoch.
   */
  private fun takeNext(): Writing? {
    val next = ready.firstOrNull() ?: return null
    if (sleepHolds(next.item)) return null
    val output = sink
    if (output == null || output.sampleRate != next.sampleRate) {
      if (output != null && lastHead < writtenFrame) return null
      openSink(next.sampleRate)
    }
    ready.removeFirst()
    wake(synthWake)
    return Writing(next).also { writing = it }
  }

  private fun sliceFrames(sampleRate: Int): Int = (sampleRate * config.sliceMs / MILLIS_PER_SECOND).toInt().coerceAtLeast(1)

  private fun openSink(sampleRate: Int) {
    releaseSink()
    val output = sinkFactory.create(sampleRate)
    sink = output
    startEpoch(output.headFrames())
  }

  private fun startEpoch(base: Long) {
    epochBase = base
    writtenFrame = base
    lastHead = base
    timeline.reset(base)
    marked.clear()
  }

  private fun startPlaybackIfWanted() {
    val output = sink ?: return
    if (!wantPlay || sinkPlaying || writtenFrame <= epochBase) return
    output.play()
    sinkPlaying = true
    setStatus(NarrationStatus.PLAYING)
    pollerJob?.cancel()
    pollerJob =
      engineScope.launch {
        while (true) {
          poll()
          delay(config.pollMs)
        }
      }
  }

  /**
   * Stops the poller and pauses the sink. A sink that fails to pause is dropped and false is
   * returned; callers that keep reading rebuild it through [onOutputFailure].
   */
  private fun pauseSink(): Boolean {
    pollerJob?.cancel()
    pollerJob = null
    if (sinkPlaying) {
      sinkPlaying = false
      try {
        sink?.pause()
      } catch (e: Exception) {
        discardSink()
        return false
      }
    }
    return true
  }

  private fun releaseSink() {
    pauseSink()
    discardSink()
  }

  /** Forgets the sink after releasing it; the writer opens a new one for the next item. */
  private fun discardSink() {
    pollerJob?.cancel()
    pollerJob = null
    sinkPlaying = false
    sink?.let(::releaseQuietly)
    sink = null
  }

  /** Release of an output that may already be dead; its failure leaves nothing to clean up. */
  private fun releaseQuietly(output: AudioSink) {
    try {
      output.release()
    } catch (e: Exception) {
      return
    }
  }

  /** Runs [block], which uses the sink, and rebuilds the sink when it throws. */
  private inline fun guardOutput(block: () -> Unit) {
    try {
      block()
    } catch (e: Exception) {
      onOutputFailure()
    }
  }

  /**
   * The sink threw, as a dead track does after a route change. The sink is dropped and reading
   * restarts at the start of the sentence being prepared or heard, on a new sink opened by the
   * writer. Narration stops when the new sink fails before it has played any audio, or when
   * [MAX_OUTPUT_REBUILDS] rebuilds happened within [OUTPUT_REBUILD_WINDOW_MS], so an output that
   * keeps dying does not loop.
   */
  private fun onOutputFailure() {
    discardSink()
    val now = nowMs()
    while (rebuildTimes.isNotEmpty() && now - rebuildTimes.first() >= OUTPUT_REBUILD_WINDOW_MS) rebuildTimes.removeFirst()
    if (outputRebuilt || rebuildTimes.size >= MAX_OUTPUT_REBUILDS) {
      fail(NarrationError.AudioOutputFailed)
      return
    }
    rebuildTimes.addLast(now)
    outputRebuilt = true
    val restart = seekTarget ?: mutableState.value.active ?: writing?.prepared?.item ?: ready.firstOrNull()?.item ?: lastWritten
    val index = restart?.let { scriptIndex[it.segmentId] }
    if (index == null) {
      fail(NarrationError.AudioOutputFailed)
      return
    }
    seek(index)
  }

  /** Empties the sink for a new start position; the head is read back while the sink is paused. */
  private fun flushOutput() {
    pauseSink()
    val output = sink ?: return
    if (writtenFrame > epochBase) {
      try {
        output.flush()
        startEpoch(output.headFrames())
      } catch (e: Exception) {
        discardSink()
      }
    }
  }

  private fun poll() {
    val output = sink ?: return
    val head =
      try {
        output.headFrames()
      } catch (e: Exception) {
        onOutputFailure()
        return
      }
    lastHead = head
    if (head > epochBase) outputRebuilt = false
    val id = timeline.segmentAt(head)
    if (id != null && (id != mutableState.value.active?.segmentId || activeEpoch != timeline.epoch)) {
      marked[id]?.let { item ->
        activeEpoch = timeline.epoch
        seekTarget = null
        mutableState.value = mutableState.value.copy(active = item, activeObservedFrame = head)
        onPosition(item.pageIndex, item.segmentId)
      }
    }
    if (sleepIfDrained(head)) return
    val drained = head >= writtenFrame && writing == null && ready.isEmpty()
    if (drained && synthDone) {
      finish()
      return
    }
    if (drained) {
      setStatus(NarrationStatus.BUFFERING)
    } else if (status() == NarrationStatus.BUFFERING) {
      setStatus(NarrationStatus.PLAYING)
    }
    refreshReadyAudio()
    checkPrefetch(force = false)
    wake(synthWake)
  }

  private fun refreshReadyAudio() {
    val output = sink
    val buffered = if (output == null) 0L else (writtenFrame - lastHead).coerceAtLeast(0) * MILLIS_PER_SECOND / output.sampleRate
    val current = writing?.let { (it.prepared.frames - it.written) * MILLIS_PER_SECOND / it.prepared.sampleRate } ?: 0L
    var queued = 0L
    for (prepared in ready) queued += prepared.frames * MILLIS_PER_SECOND / prepared.sampleRate
    mutableReadyAudioMs.value = buffered + current + queued
  }

  // State changes

  private fun seek(index: Int) {
    val status = status()
    if (status == NarrationStatus.ENDED || status == NarrationStatus.ERROR) {
      wantPlay = true
      mutableState.value = mutableState.value.copy(error = null)
    }
    flushOutput()
    ready.clear()
    writing = null
    lastWritten = null
    nextToSynth = index
    synthDone = false
    pendingError = null
    seekTarget = script[index]
    if (wantPlay) setStatus(NarrationStatus.PREPARING)
    refreshReadyAudio()
    startSynth()
    wake(writerWake)
  }

  private fun continueAt(index: Int?) {
    writing?.takeIf { it.written == 0L }?.let { writing = null }
    ready.clear()
    pendingError = null
    if (index == null) {
      synthDone = true
      mutableLookaheadFull.value = true
      refreshReadyAudio()
      finishIfIdle()
      return
    }
    nextToSynth = index
    synthDone = false
    refreshReadyAudio()
    startSynth()
  }

  /** Ends at once when nothing is left to play and the sink is not playing. */
  private fun finishIfIdle() {
    if (synthDone && !sinkPlaying && writing == null && ready.isEmpty() && lastHead >= writtenFrame && wantPlay) finish()
  }

  /** Everything has played: end, or stop with the error that ended reading. */
  private fun finish() {
    pauseSink()
    wantPlay = false
    stopSynth()
    cancelPrefetch()
    mutableLookaheadFull.value = true
    val error = pendingError
    mutableState.value =
      if (error != null) {
        mutableState.value.copy(status = NarrationStatus.ERROR, error = error)
      } else {
        mutableState.value.copy(status = NarrationStatus.ENDED)
      }
  }

  private fun endNow() {
    flushOutput()
    ready.clear()
    writing = null
    synthDone = true
    pendingError = null
    finish()
  }

  private fun fail(error: NarrationError) {
    navigations.clear()
    navigationJob?.cancel()
    navigationJob = null
    stopSynth()
    cancelPrefetch()
    pauseSink()
    wantPlay = false
    mutableState.value = mutableState.value.copy(status = NarrationStatus.ERROR, error = error)
  }

  private fun clearAll() {
    navigations.clear()
    navigationJob?.cancel()
    navigationJob = null
    stopSynth()
    cancelPrefetch()
    consecutivePageFailures = 0
    clearScript()
    flushOutput()
    ready.clear()
    writing = null
    lastWritten = null
    seekTarget = null
    synthDone = false
    pendingError = null
    consecutiveFailures = 0
    outputRebuilt = false
    rebuildTimes.clear()
    wantPlay = false
    refreshReadyAudio()
  }

  // Prefetch

  /** Nothing is left to play: no prepared PCM and the head has reached the written frames. */
  private fun drained(): Boolean = ready.isEmpty() && writing == null && lastHead >= writtenFrame

  /** Requests the page after the loaded ones when [force] is true or the prefetch rule fires. */
  private fun checkPrefetch(force: Boolean) {
    if (prefetchJob?.isActive == true || prefetchError != null || navigationJob?.isActive == true) return
    val status = status()
    if (status == NarrationStatus.IDLE || status == NarrationStatus.ENDED || status == NarrationStatus.ERROR) return
    if (lastLoadedPage + 1 >= pages.pageCount) return
    if (!force) {
      if (!prefetchDue()) return
      // The load holds the heavy-work slot, so the loaded sentences are synthesized first.
      if (nextToSynth < script.size && mutableReadyAudioMs.value < config.maxAheadMs) return
    }
    prefetchJob = engineScope.launch { prefetch() }
  }

  /**
   * True when a later page exists and the loaded pages are nearly done, counted from the sentence
   * being heard (or prepared after a jump) to the end of the loaded script: at most
   * [EngineConfig.prefetchLastItems] sentences or [EngineConfig.prefetchAheadMs] of audio are left.
   */
  private fun prefetchDue(): Boolean {
    if (lastLoadedPage + 1 >= pages.pageCount) return false
    val reference = seekTarget ?: mutableState.value.active ?: return false
    val start = scriptIndex[reference.segmentId] ?: return false
    if (script.size - start <= config.prefetchLastItems) return true
    var unsynthesizedMs = 0L
    for (index in maxOf(start, nextToSynth) until script.size) unsynthesizedMs += estimatedMs(script[index])
    return mutableReadyAudioMs.value + unsynthesizedMs <= config.prefetchAheadMs
  }

  /** Spoken length of [item] from the rate measured for the current voice and speed. */
  private fun estimatedMs(item: NarrationItem): Long {
    val perChar = if (measuredChars > 0) measuredMs.toDouble() / measuredChars else DEFAULT_MS_PER_CHAR / speed
    return (item.spokenText.length * perChar).toLong()
  }

  private fun resetSpeechRate() {
    measuredMs = 0
    measuredChars = 0
  }

  /**
   * Appends pages until one has items or the book ends. A failure that stops narration is kept and
   * reported by the synthesis worker once everything before it is synthesized.
   */
  private suspend fun prefetch() {
    try {
      pageLock.withLock {
        val size = script.size
        appendUntil { script.size > size }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: PageFailure) {
      prefetchError = pageError(e)
    }
    wake(synthWake)
  }

  private fun cancelPrefetch() {
    prefetchJob?.cancel()
    prefetchJob = null
    prefetchError = null
  }

  // Sleep timer

  /**
   * True when [item] must not start because the sleep timer pauses before it. The first item of an
   * output epoch always starts, so a start or jump plays at least one sentence.
   */
  private fun sleepHolds(item: NarrationItem): Boolean {
    if (writtenFrame <= epochBase) return false
    return when (val timer = mutableState.value.sleep) {
      null -> false
      is SleepTimer.AtTime -> {
        // The item would start when the output has played what is written; past the deadline the
        // sentence heard at the deadline is the last one.
        val output = sink ?: return false
        nowMs() + (writtenFrame - lastHead).coerceAtLeast(0) * MILLIS_PER_SECOND / output.sampleRate >= timer.deadlineMs
      }
      SleepTimer.EndOfPage -> item.pageIndex > (sleepPage ?: (lastWritten?.pageIndex ?: item.pageIndex).also { sleepPage = it })
      is SleepTimer.EndOfChapter -> item.pageIndex > timer.lastPage
    }
  }

  /** Pauses when the output has played everything written and the next item is held by the sleep timer. */
  private fun sleepIfDrained(head: Long): Boolean {
    if (mutableState.value.sleep == null || head < writtenFrame || writing != null) return false
    val next = ready.firstOrNull()?.item ?: return false
    if (!sleepHolds(next)) return false
    pauseSink()
    wantPlay = false
    sleepPage = null
    // The highlight stays on the last sentence heard; play resumes with the held one.
    mutableState.value = mutableState.value.copy(status = NarrationStatus.PAUSED, sleep = null, seekTarget = next, sleepHeld = true)
    onPosition(next.pageIndex, next.segmentId)
    return true
  }

  /** A start or jump to [target] moves an end-of-page timer there and drops a chapter timer it passed. */
  private fun followSleepTimer(target: NarrationItem) {
    when (val timer = mutableState.value.sleep) {
      SleepTimer.EndOfPage -> sleepPage = target.pageIndex
      is SleepTimer.EndOfChapter -> if (target.pageIndex > timer.lastPage) mutableState.value = mutableState.value.copy(sleep = null)
      is SleepTimer.AtTime, null -> Unit
    }
  }

  private fun pageError(failure: PageFailure): NarrationError =
    when (val cause = failure.cause) {
      is MissingPackException -> NarrationError.MissingPack(cause.kind, cause.sourceLanguage)
      is TranslationFailedException -> NarrationError.TranslationFailed(failure.pageIndex)
      is OttomanReadingFailedException -> NarrationError.OttomanReadingFailed(failure.pageIndex)
      is PageExtractionException -> NarrationError.PageUnreadable(failure.pageIndex, cause.reason)
      else -> NarrationError.PageUnreadable(failure.pageIndex, FailureReason.INTERNAL)
    }

  private fun wake(channel: Channel<Unit>) {
    channel.trySend(Unit)
  }

  companion object {
    private const val MILLIS_PER_SECOND = 1_000L
    private const val MAX_OUTPUT_REBUILDS = 3
    private const val OUTPUT_REBUILD_WINDOW_MS = 30_000L

    /** Failed pages in a row that stop narration; fewer are passed over with a note. */
    private const val MAX_FAILED_PAGES = 3

    /** Spoken milliseconds per character at speed 1 before the current voice has been measured. */
    private const val DEFAULT_MS_PER_CHAR = 60.0

    /** A dispatcher that runs one engine task at a time on the default pool. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun confinedDispatcher(): CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
  }
}
