package dev.davidv.translator.library.narration

import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.media3.session.MediaController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.media.NarrationService
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The narration media session as other apps and the system see it: a [MediaController], media
 * keys and the service's foreground state. Speech is a tagged [FakeNarrationSynth] whose sentences
 * last four seconds, so a command lands while the sentence it acts on is still heard; the output is
 * a [VirtualClockAudioSink] that plays 50 ms per poll.
 *
 * Every test first shows an activity of the app, because Android 12 and later let a service enter
 * the foreground only while its app is visible or after a user action.
 */
@RunWith(AndroidJUnit4::class)
class NarrationServiceInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val device = UiDevice.getInstance(instrumentation)
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val sinks = CopyOnWriteArrayList<RecordingSink>()
  private lateinit var session: NarrationSession
  private lateinit var recorder: HighlightRecorder
  private lateinit var remote: NarrationRemote
  private lateinit var scenario: ActivityScenario<ComponentActivity>

  /** Seconds every sentence lasts at speed 1, or null for the fake's length-based duration. */
  @Volatile private var sentenceSeconds: Double? = LONG_SENTENCE_SECONDS

  private val synth =
    TaggingSynth(
      FakeNarrationSynth(SAMPLE_RATE, framesFor = { text, speed ->
        val seconds = sentenceSeconds ?: (0.4 + 0.02 * text.length)
        (seconds * SAMPLE_RATE / speed).toInt()
      }),
    )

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
    scenario = ActivityScenario.launch(ComponentActivity::class.java)
  }

  @After
  fun tearDown() {
    val shortGrace = NarrationService.foregroundTimeoutOverrideMs != null
    NarrationService.foregroundTimeoutOverrideMs = null
    session.stop()
    // A service created with the short grace is stopped, so the next test gets the default one.
    if (shortGrace) stopService()
    instrumentation.runOnMainSync { remote.release() }
    scenario.close()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    app.narrationHasVoiceOverride = null
    runBlocking { books.forEach { app.library.delete(it) } }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun controllerPlayPauseNextPrevious() {
    val book = importBook()

    start(book)
    waitUntil { onController { it.isPlaying } }

    onController { it.pause() }
    waitUntil { status() == NarrationStatus.PAUSED }
    val sink = sinks.last()
    val pausedHead = sink.headFrames()
    Thread.sleep(PAUSE_HOLD_MS)
    assertEquals("the head holds while paused", pausedHead, sink.headFrames())

    onController { it.play() }
    waitUntil { status() == NarrationStatus.PLAYING }
    val current = heardIndex()!!
    onController { it.seekToNext() }
    waitUntil { heardIndex() == current + 1 }
    onController { it.seekToPrevious() }
    waitUntil { heardIndex() == current && recorder.changes().size >= 3 }

    onController { it.setPlaybackSpeed(FAST) }
    waitUntil { session.state.value.snapshot.speed == FAST }
  }

  @Test
  fun mediaKeysControlPlayback() {
    val book = importBook()
    start(book)

    SilentPlayback().use {
      // The system sends media keys to the session of the app it saw play audio last; an emulator
      // without an audio device may never report the silent track as playing.
      assumeTrue("the system routes media keys to narration", awaitMediaButtonSession())
      device.executeShellCommand("input keyevent KEYCODE_MEDIA_PAUSE")
      waitUntil { status() == NarrationStatus.PAUSED }

      device.executeShellCommand("input keyevent KEYCODE_MEDIA_PLAY")
      waitUntil { status() == NarrationStatus.PLAYING }

      val current = heardIndex()!!
      device.executeShellCommand("input keyevent KEYCODE_MEDIA_NEXT")
      waitUntil { heardIndex() == current + 1 }
    }
  }

  @Test
  fun serviceIsForegroundMediaPlaybackWhilePlaying() {
    // A fresh service with a one-second foreground grace after a pause, so the test sees it end.
    NarrationService.foregroundTimeoutOverrideMs = FOREGROUND_GRACE_MS
    stopService()
    val book = importBook()
    start(book)

    waitUntil { serviceRecord()?.foreground == true }
    assertTrue("foreground type is mediaPlayback: ${serviceRecord()?.text}", serviceRecord()!!.mediaPlayback)

    scenario.onActivity { it.moveTaskToBack(true) }
    waitUntil { scenario.state == Lifecycle.State.CREATED }
    assertEquals(NarrationStatus.PLAYING, status())
    assertEquals("still foreground with the app in the background", true, serviceRecord()?.foreground)

    onController { it.pause() }
    waitUntil { status() == NarrationStatus.PAUSED }
    waitUntil { serviceRecord()?.foreground == false }
    assertTrue("the service keeps running after the grace", serviceRecord() != null)
    assertEquals("the session stays bound to the book", book, session.state.value.bookId)
  }

  /** Stops the narration service so the next start creates it again with the current overrides. */
  private fun stopService() {
    instrumentation.runOnMainSync { remote.release() }
    context.stopService(Intent(context, NarrationService::class.java))
    waitUntil { !NarrationService.running }
    remote = NarrationRemote(context)
  }

  @Test
  fun positionSurvivesNewSession() {
    sentenceSeconds = null
    val book = importBook()
    start(book)
    waitUntil { heardIndex()?.let { it >= 2 } == true }

    // Paused first, so the sentence heard last cannot change before the stop.
    onController { it.pause() }
    waitUntil { status() == NarrationStatus.PAUSED }
    val last = session.state.value.snapshot.active!!.segmentId
    onController { it.stop() }
    waitUntil { status() == NarrationStatus.IDLE }
    waitUntil { runBlocking { app.library.position(book)?.segmentId } == last }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val fresh =
      NarrationSession(
        bookText = app.bookText,
        library = app.library,
        settingsDao = OkumaHaneDatabase.get(context).bookSettingsDao(),
        resolveVoice = { language, _, _ -> ResolvedVoice(language, null, null, 1f) },
        hasVoice = { true },
        voiceInstalled = { _, _ -> false },
        updateSettings = {},
        synth = { synth },
        sinkFactory = { AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS)) } },
        prefs = NarrationPreferences(context),
        scope = scope,
      )
    try {
      runBlocking { fresh.startBook(book) }
      waitUntil { fresh.state.value.snapshot.active != null }
      assertEquals(last, fresh.state.value.snapshot.active?.segmentId)
    } finally {
      fresh.stop()
      scope.cancel()
    }
  }

  private fun start(book: String) {
    assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.start(book, NarrationStart(0, null)) })
    waitUntil { status() == NarrationStatus.PLAYING && heardIndex() != null }
  }

  /** Whether the system names this app's session as the receiver of media keys within a few seconds. */
  private fun awaitMediaButtonSession(): Boolean {
    val deadline = System.currentTimeMillis() + ROUTING_TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
      val line = device.executeShellCommand("dumpsys media_session").lineSequence().firstOrNull { "Media button session is" in it }
      if (line != null && context.packageName in line) return true
      Thread.sleep(WAIT_STEP_MS)
    }
    return false
  }

  /** The narration service as `dumpsys` lists it, or null when it is not running. */
  private fun serviceRecord(): ServiceRecord? {
    val component = "${context.packageName}/${NarrationService::class.java.name}"
    val text = device.executeShellCommand("dumpsys activity services $component")
    if (!text.contains("ServiceRecord{")) return null
    val types = TYPES.find(text)?.groupValues?.get(1)
    val mediaPlayback = types != null && (types == "mediaPlayback" || (types.toLongOrNull(HEX) ?: 0L) and MEDIA_PLAYBACK_TYPE != 0L)
    return ServiceRecord(text.contains("isForeground=true"), mediaPlayback, text)
  }

  /**
   * Loops silence on a media audio track from the app's process. The system sends media keys to
   * the session of the app that last played audio, and the virtual output plays none, so this
   * stands in for the audio narration plays on a device.
   */
  private class SilentPlayback : AutoCloseable {
    private val track =
      AudioTrack
        .Builder()
        .setAudioAttributes(
          AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build(),
        ).setAudioFormat(
          AudioFormat
            .Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build(),
        ).setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(SAMPLE_RATE * 2)
        .build()

    init {
      track.write(ShortArray(SAMPLE_RATE), 0, SAMPLE_RATE)
      track.setLoopPoints(0, SAMPLE_RATE, -1)
      track.play()
    }

    override fun close() {
      track.stop()
      track.release()
    }
  }

  private class ServiceRecord(
    val foreground: Boolean,
    val mediaPlayback: Boolean,
    val text: String,
  )

  private fun heardIndex(): Int? =
    session.state.value.snapshot.active
      ?.spokenText
      ?.let(NarrationBooks::indexOf)

  private fun status() = session.state.value.snapshot.status

  private fun importBook(): String = NarrationBooks.import(context, app, tempFiles).also { books += it }

  private fun <T> onController(block: (MediaController) -> T): T =
    runBlocking {
      val controller = remote.controller()
      withContext(Dispatchers.Main) { block(controller) }
    }

  private fun waitUntil(condition: () -> Boolean) {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) fail("condition not met within $TIMEOUT_MS ms; state ${session.state.value}")
      Thread.sleep(WAIT_STEP_MS)
    }
  }

  private companion object {
    const val SAMPLE_RATE = 22050
    const val POLL_MS = 50L
    const val SINK_SECONDS = 2
    const val TIMEOUT_MS = 20_000L
    const val WAIT_STEP_MS = 10L
    const val PAUSE_HOLD_MS = 1_000L
    const val FOREGROUND_GRACE_MS = 1_000L
    const val ROUTING_TIMEOUT_MS = 5_000L
    const val LONG_SENTENCE_SECONDS = 4.0
    const val FAST = 1.5f
    const val HEX = 16
    const val MEDIA_PLAYBACK_TYPE = 0x2L

    // "types=00000002" or "types=0x00000002" on the foreground line, or a type label on newer releases.
    val TYPES = Regex("""\btypes=(?:0x)?([0-9A-Za-z]+)""")
  }
}
