package dev.davidv.translator.library.narration

import android.util.Log
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.audio.AudioTrackSink
import dev.davidv.translator.library.narration.bench.NarrationBenchActivity
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.ui.ReaderNarration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Narration on the device's real audio output, run by hand on a device or an emulator with audio:
 *
 * `am instrument -w -e class dev.davidv.translator.library.narration.NarrationRealAudioTest -e localAudio true …`
 *
 * Without the argument every test is skipped, so CI, whose emulator has no audio route to rely on,
 * passes over it. Speech is still [FakeNarrationSynth] tones, so no voice pack is needed for the
 * sync test; the head is the real [AudioTrackSink] clock and polls run on real time, so a change
 * may be seen up to two polls after its first frame. [benchmarkWithInstalledTurkishVoice] (argument
 * `bench=true`) runs [NarrationBenchActivity] with the installed Turkish voice; its results are in
 * logcat under the bench's tag and this class's tag. With `downloadVoice=true` a missing Turkish
 * voice is first downloaded through the app's own downloader.
 */
@RunWith(AndroidJUnit4::class)
class NarrationRealAudioTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val arguments = InstrumentationRegistry.getArguments()
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val sinks = CopyOnWriteArrayList<RecordingSink>()
  private var remote: NarrationRemote? = null
  private var scenario: ActivityScenario<ComponentActivity>? = null
  private lateinit var session: NarrationSession

  @After
  fun tearDown() {
    if (::session.isInitialized) session.stop()
    remote?.let { instrumentation.runOnMainSync { it.release() } }
    scenario?.close()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    runBlocking { books.forEach { app.library.delete(it) } }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun highlightFollowsTheRealAudioClock() {
    assumeTrue("run with -e localAudio true", arguments.getString("localAudio") == "true")
    app.narrationHost()
    session = app.narration
    session.stop()
    val recorder = HighlightRecorder(session)
    val synth = TaggingSynth(FakeNarrationSynth(SAMPLE_RATE))
    app.narrationSynthOverride = synth
    app.narrationSinkOverride =
      AudioSinkFactory { rate ->
        RecordingSink(AudioTrackSink(rate)) { recorder.observe(synth) }.also {
          sinks += it
          recorder.sink = it
        }
      }
    app.narrationHasVoiceOverride = { true }
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
    val narration = NarrationRemote(context).also { remote = it }
    val book = NarrationBooks.import(context, app, tempFiles).also { books += it }

    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { narration.start(book, NarrationStart(0, null)) })
    waitUntil(TIMEOUT_MS) { session.state.value.snapshot.status == NarrationStatus.PLAYING && sinks.isNotEmpty() }
    val sink = sinks.last()
    val headBefore = sink.lastHead()
    Thread.sleep(ADVANCE_WINDOW_MS)
    val advanced = sink.lastHead() - headBefore
    assertTrue("head advanced $advanced frames in $ADVANCE_WINDOW_MS ms", advanced >= MIN_ADVANCE_SECONDS * SAMPLE_RATE)

    waitUntil(END_TIMEOUT_MS) { session.state.value.snapshot.status == NarrationStatus.ENDED }
    val pollFrames = SAMPLE_RATE * POLL_MS / MILLIS_PER_SECOND
    val offsets =
      recorder.changes().map { (change, start) ->
        Triple(change.spokenText, start, start?.let { change.observedFrame - it })
      }
    val report = offsets.joinToString("\n") { (text, start, offset) -> "B=$start offset=$offset ${text.take(TEXT_PREVIEW)}" }
    Log.i(TAG, "pollFrames=$pollFrames\n$report")
    val maxOffset = offsets.mapNotNull { it.third }.maxOrNull()
    Log.i(TAG, "maxOffsetFrames=$maxOffset")
    assertEquals(NarrationBooks.STARTS.indices.toList(), offsets.map { NarrationBooks.indexOf(it.first) })
    for ((_, start, offset) in offsets) {
      assertTrue("a change before its audio or more than two polls late:\n$report", start != null && offset!! in 0 until 2 * pollFrames)
    }
  }

  @Test
  fun benchmarkWithInstalledTurkishVoice() {
    assumeTrue("run with -e bench true", arguments.getString("bench") == "true")
    app.narrationHost()
    if (!app.narrationHasVoice(LANGUAGE) && arguments.getString("downloadVoice") == "true") downloadVoice()
    assumeTrue("a Turkish voice must be installed", app.narrationHasVoice(LANGUAGE))
    val bench = ActivityScenario.launch(NarrationBenchActivity::class.java)
    try {
      var report: NarrationBenchActivity.BenchReport? = null
      waitUntil(BENCH_TIMEOUT_MS) {
        bench.onActivity { report = it.report }
        report != null
      }
      val result = report!!
      Log.i(TAG, "bench $result")
      assertNull(result.error)
    } finally {
      bench.close()
    }
  }

  /** Downloads the default Turkish voice pack with the app's own downloader, as the reader's download button does. */
  private fun downloadVoice() {
    val narration = ReaderNarration(app)
    try {
      val offer = runBlocking { narration.voiceOffer(LANGUAGE) } ?: return
      if (!narration.download(offer)) return
      waitUntil(DOWNLOAD_TIMEOUT_MS) { app.narrationHasVoice(LANGUAGE) }
    } finally {
      instrumentation.runOnMainSync { narration.release() }
    }
  }

  private fun waitUntil(
    timeoutMs: Long,
    condition: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) fail("condition not met within $timeoutMs ms")
      Thread.sleep(WAIT_STEP_MS)
    }
  }

  private companion object {
    const val TAG = "NarrationRealAudioTest"
    const val SAMPLE_RATE = 22050
    const val POLL_MS = 50
    const val MILLIS_PER_SECOND = 1_000
    const val ADVANCE_WINDOW_MS = 2_000L
    const val MIN_ADVANCE_SECONDS = 1.5
    const val TIMEOUT_MS = 20_000L
    const val END_TIMEOUT_MS = 60_000L
    const val BENCH_TIMEOUT_MS = 600_000L
    const val DOWNLOAD_TIMEOUT_MS = 900_000L
    const val LANGUAGE = "tr"
    const val WAIT_STEP_MS = 20L
    const val TEXT_PREVIEW = 24
  }
}
