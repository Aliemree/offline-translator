package dev.davidv.translator.library.narration

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.media3.session.MediaController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The spoken sentence and the highlight never drift apart when narration runs through the app's
 * media session. Speech is [FakeNarrationSynth] with every sample replaced by a tag naming its
 * sentence, and the output is a [VirtualClockAudioSink] whose clock moves 50 ms per head read, so
 * each poll plays exactly one poll of audio and the checks need no real-time window.
 *
 * At every poll the highlighted sentence is the one whose frame is at the head, and every
 * highlight change is observed at the first poll at or after its sentence's first frame
 * (`B_k ≤ activeObservedFrame < B_k + pollFrames`).
 */
@RunWith(AndroidJUnit4::class)
class NarrationSyncInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val sinks = CopyOnWriteArrayList<RecordingSink>()
  private lateinit var session: NarrationSession
  private lateinit var recorder: HighlightRecorder
  private lateinit var remote: NarrationRemote
  private lateinit var scenario: ActivityScenario<ComponentActivity>

  /** Seconds every sentence lasts at speed 1, or null for the fake's length-based duration. */
  @Volatile private var sentenceSeconds: Double? = null

  private val fake =
    FakeNarrationSynth(SAMPLE_RATE, framesFor = { text, speed ->
      val seconds = sentenceSeconds ?: (0.4 + 0.02 * text.length)
      (seconds * SAMPLE_RATE / speed).toInt()
    }).apply { chunksPerItem = { if (it.trim().startsWith(NarrationBooks.CHUNKED_START)) 4 else 1 } }
  private val synth = TaggingSynth(fake)

  @Before
  fun setUp() {
    app.narrationHost()
    session = app.narration
    session.stop()
    recorder = HighlightRecorder(session)
    app.narrationSynthOverride = synth
    app.narrationSinkOverride =
      AudioSinkFactory { rate ->
        RecordingSink(VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS))) { recorder.observe(synth) }
          .also {
            sinks += it
            recorder.sink = it
          }
      }
    app.narrationHasVoiceOverride = { true }
    remote = NarrationRemote(context)
    // A visible activity lets the media session bring its service to the foreground.
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
  }

  @After
  fun tearDown() {
    session.stop()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { remote.release() }
    scenario.close()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    runBlocking { books.forEach { app.library.delete(it) } }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun highlightChangesAtFrameBoundariesThroughService() {
    val book = importBook()

    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.start(book, NarrationStart(0, null)) })
    waitUntil(END_TIMEOUT_MS) { status() == NarrationStatus.ENDED }

    assertEquals(NarrationBooks.STARTS.indices.toList(), heardOrder())
    assertBoundaries()
    assertHighlightFollowsHead()
    val gapMs = pageTransitionGapMs()
    Log.i(TAG, "page transition gap $gapMs ms")
    assertTrue("page transition left $gapMs ms without audio", gapMs < MAX_PAGE_GAP_MS)
  }

  @Test
  fun boundariesHoldAfterSpeedChangeAndPauseResume() {
    val book = importBook()

    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.start(book, NarrationStart(0, null)) })
    waitUntil { heardIndex() == 3 }
    onController { it.setPlaybackSpeed(FAST) }
    waitUntil { session.state.value.snapshot.speed == FAST }

    waitUntil { heardIndex() == 5 }
    onController { it.pause() }
    waitUntil { status() == NarrationStatus.PAUSED }
    val sink = sinks.last()
    val pausedHead = sink.lastHead()
    val readsBeforeResume = sink.reads().size
    // The pause may land after the next sentence started; the test follows whichever is held.
    val held = heardIndex()!!
    assertTrue("paused before the last sentence", held < NarrationBooks.STARTS.size - 1)
    assertEquals("no head read while paused", readsBeforeResume, sink.reads().size)
    assertEquals("the highlight stays on the paused sentence", held, heardIndex())

    onController { it.play() }
    waitUntil { lastRecordedIndex() == held + 1 }
    assertEquals("playback resumes where it paused", pausedHead, sink.reads()[readsBeforeResume].head)

    waitUntil(END_TIMEOUT_MS) { status() == NarrationStatus.ENDED }
    assertTrue("sentences after the change are synthesized at the new speed", fake.calls.any { it.second == FAST })
    assertEquals(NarrationBooks.STARTS.indices.toList(), heardOrder())
    assertBoundaries()
    assertHighlightFollowsHead()
  }

  @Test
  fun skipAndSeekLandOnTargetWithoutOverlappingAudio() {
    sentenceSeconds = LONG_SENTENCE_SECONDS
    val book = importBook()

    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.start(book, NarrationStart(0, null)) })
    waitUntil { heardIndex() == 1 }

    assertLandsOn(2) { onController { it.seekToNext() } }
    assertLandsOn(NarrationBooks.FIRST_PAGE_SENTENCES) {
      assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.seek(NarrationStart(1, null)) })
    }
    assertLandsOn(NarrationBooks.FIRST_PAGE_SENTENCES - 1) { onController { it.seekToPrevious() } }

    assertEquals(listOf(0, 1, 2, NarrationBooks.FIRST_PAGE_SENTENCES, NarrationBooks.FIRST_PAGE_SENTENCES - 1), heardOrder())
    assertBoundaries()
    assertHighlightFollowsHead()
  }

  /**
   * After [move] narration is at sentence [index]: it is highlighted from the first poll of a new
   * output epoch, and that epoch holds no frame of the sentence that was playing before the move.
   */
  private fun assertLandsOn(
    index: Int,
    move: () -> Unit,
  ) {
    val epochBefore = sinks.last().epoch()
    move()
    waitUntil { lastRecordedIndex() == index }
    val sink = sinks.last()
    assertTrue("a move flushes the output", sink.epoch() > epochBefore)
    val text = session.state.value.snapshot.active!!.spokenText
    val first = sink.ranges().first()
    assertEquals("the first audio after the move is the target", synth.tagOf(text), first.tag)
    val change = recorder.changes().last().first
    assertEquals(sink.epoch(), change.epoch)
    assertTrue("target highlighted at ${change.observedFrame}, starts at ${first.start}", change.observedFrame - first.start < pollFrames())
  }

  /** Every highlight change came at the first poll at or after its sentence's first frame. */
  private fun assertBoundaries() {
    val poll = pollFrames()
    var largest = 0L
    for ((change, start) in recorder.changes()) {
      assertNotNull("no audio written for ${change.spokenText}", start)
      val offset = change.observedFrame - start!!
      assertTrue("${change.spokenText}: B=$start observed=${change.observedFrame} poll=$poll", offset in 0 until poll)
      largest = maxOf(largest, offset)
    }
    Log.i(TAG, "${recorder.changes().size} highlight changes, largest activeObservedFrame - B_k = $largest frames (poll $poll)")
  }

  /**
   * At every poll the highlighted sentence is the one whose frame the poll before found at the
   * head. The highlight is read from the session state, which mirrors the engine's; a poll that
   * still sees the sentence expected one poll earlier counts as pending, and the next poll must
   * then show the sentence it expects. A highlight that leads the head, or lags it by more than one
   * poll, fails.
   */
  private fun assertHighlightFollowsHead() {
    var checked = 0
    var pending = 0
    for (sink in sinks) {
      val reads = sink.reads()
      // Expected and seen highlight of each poll that follows a playing poll in the same epoch; null breaks a run.
      val polls =
        (1 until reads.size).map { i ->
          val previous = reads[i - 1]
          val read = reads[i]
          val tag = previous.tag
          if (tag == null || previous.epoch != read.epoch || !previous.playing || !read.playing) {
            null
          } else {
            Triple(i, synth.textOf(tag), read.activeBefore)
          }
        }
      for ((k, poll) in polls.withIndex()) {
        val (i, expected, seen) = poll ?: continue
        checked++
        if (seen == expected) continue
        val earlier = polls.getOrNull(k - 1)?.second
        val next = polls.getOrNull(k + 1)
        val caughtUp = next != null && next.third == next.second
        assertTrue("poll $i at head ${reads[i - 1].head}: expected $expected, saw $seen", seen == earlier && caughtUp)
        pending++
      }
    }
    Log.i(TAG, "$checked polls checked, $pending pending one poll")
    assertTrue("no poll was checked", checked > 0)
  }

  /**
   * Milliseconds of output lost while the last sentence of the first page was the last audio
   * written: polls at which the head could not move a full poll because nothing followed it.
   */
  private fun pageTransitionGapMs(): Long {
    val lastOfPage = synth.tagOf(sentenceText(NarrationBooks.FIRST_PAGE_SENTENCES - 1))
    val pollStep = SAMPLE_RATE * POLL_MS / MILLIS_PER_SECOND
    var lostFrames = 0L
    for (sink in sinks) {
      val reads = sink.reads()
      for (i in 1 until reads.size) {
        val previous = reads[i - 1]
        val read = reads[i]
        if (previous.epoch != read.epoch || !previous.playing || !read.playing) continue
        if (read.head < read.written || read.tag != lastOfPage) continue
        lostFrames += (pollStep - (read.head - previous.head)).coerceAtLeast(0)
      }
    }
    return lostFrames * MILLIS_PER_SECOND / SAMPLE_RATE
  }

  /** The spoken text of sentence [index], as the narration state reported it. */
  private fun sentenceText(index: Int): String =
    recorder
      .changes()
      .map { it.first.spokenText }
      .first { NarrationBooks.indexOf(it) == index }

  /** Indices of the highlighted sentences in the order they were highlighted. */
  private fun heardOrder(): List<Int> = recorder.changes().map { NarrationBooks.indexOf(it.first.spokenText) }

  private fun lastRecordedIndex(): Int? =
    recorder
      .changes()
      .lastOrNull()
      ?.first
      ?.spokenText
      ?.let(NarrationBooks::indexOf)

  private fun heardIndex(): Int? =
    session.state.value.snapshot.active
      ?.spokenText
      ?.let(NarrationBooks::indexOf)

  private fun status() = session.state.value.snapshot.status

  private fun pollFrames(): Long = (SAMPLE_RATE * POLL_MS + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND

  private fun importBook(): String = NarrationBooks.import(context, app, tempFiles).also { books += it }

  private fun onController(block: (MediaController) -> Unit) =
    runBlocking {
      val controller = remote.controller()
      withContext(Dispatchers.Main) { block(controller) }
    }

  private fun waitUntil(
    timeoutMs: Long = TIMEOUT_MS,
    condition: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) fail("condition not met within $timeoutMs ms; state ${session.state.value}")
      Thread.sleep(WAIT_STEP_MS)
    }
  }

  private companion object {
    const val TAG = "NarrationSyncTest"
    const val SAMPLE_RATE = 22050
    const val POLL_MS = 50L
    const val SINK_SECONDS = 2
    const val MILLIS_PER_SECOND = 1_000L
    const val TIMEOUT_MS = 20_000L
    const val END_TIMEOUT_MS = 60_000L
    const val WAIT_STEP_MS = 5L
    const val MAX_PAGE_GAP_MS = 300L
    const val LONG_SENTENCE_SECONDS = 4.0
    const val FAST = 1.5f
  }
}
