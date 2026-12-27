package dev.davidv.translator.library.narration

import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.memory.HeavyEngine
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.narration.text.TurkishSpeechNormalizer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.antaliaEngineLoaded
import uniffi.bindings.antaliaReleaseEngine
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The Antalia voice on the device, with its pack installed in the app's files folder (sideloaded
 * with run-as, or downloaded); without the pack every test is skipped, so CI passes over it.
 *
 * [loadSpeedAndMemory] logs the load time, the time to the first sentence's audio, the real-time
 * factor and the PSS the voice adds, next to the catalog's Turkish voice when that is installed.
 * [highlightFollowsAntaliaAudio] reads a book with the Antalia voice through the app's media
 * session: the audio is the voice's real output with every sample replaced by a tag naming its
 * sentence, on a [VirtualClockAudioSink], and every highlight change must come at the first poll
 * at or after its sentence's first frame. [writesASpokenSample] saves a passage as narration speaks it.
 */
@RunWith(AndroidJUnit4::class)
class AntaliaVoiceInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val sinks = CopyOnWriteArrayList<RecordingSink>()

  @Before
  fun requirePack() {
    assumeTrue("the Antalia pack is not installed", ExtraVoices.installed(context.filesDir, ExtraVoices.ANTALIA))
    app.narrationHost()
  }

  @After
  fun tearDown() {
    app.narration.stop()
    app.narrationSynthOverride = null
    app.narrationSinkOverride = null
    runBlocking { books.forEach { app.library.delete(it) } }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun loadSpeedAndMemory() {
    val synth = app.narrationSynth()
    val antalia = NarrationVoice(ExtraVoices.ANTALIA_PACK_ID, ExtraVoices.ANTALIA.voiceName)
    app.engineGovernor.releaseIfIdle(HeavyEngine.SPEECH)
    antaliaReleaseEngine()
    Runtime.getRuntime().gc()
    val pssBefore = pssKb()

    val (first, firstMs) = timed { runBlocking { synth.synthesize(SHORT, "tr", antalia, 1f) } }
    assertTrue("the graphs stay loaded", antaliaEngineLoaded())
    val pssLoaded = pssKb()
    val (again, againMs) = timed { runBlocking { synth.synthesize(SHORT, "tr", antalia, 1f) } }
    val (long, longMs) = timed { runBlocking { synth.synthesize(LONG, "tr", antalia, 1f) } }
    val pssAfter = pssKb()

    assertEquals(48_000, first.first().sampleRate)
    assertEquals("the same text gives the same audio", first.map { it.pcmSamples.toList() }, again.map { it.pcmSamples.toList() })
    val longSeconds = seconds(long)
    val rtf = longMs / 1000.0 / longSeconds
    Log.i(
      TAG,
      "antalia: first sentence (load + synth) $firstMs ms, same sentence loaded $againMs ms, load ~${firstMs - againMs} ms; " +
        "long sentence ${"%.2f".format(longSeconds)} s audio in $longMs ms, RTF ${"%.3f".format(rtf)}; " +
        "PSS ${pssBefore / 1024} -> ${pssLoaded / 1024} -> ${pssAfter / 1024} MB",
    )
    assertTrue("the voice speaks faster than real time (RTF $rtf)", rtf < 1.0)

    if (app.catalogRepository.catalog.value
        .installedTtsVoices("tr")
        .isNotEmpty()
    ) {
      app.engineGovernor.releaseIfIdle(HeavyEngine.SPEECH)
      antaliaReleaseEngine()
      Runtime.getRuntime().gc()
      val dfkiBefore = pssKb()
      val (dfkiFirst, dfkiFirstMs) = timed { runBlocking { synth.synthesize(SHORT, "tr", NarrationVoice(null, null), 1f) } }
      val dfkiLoaded = pssKb()
      val (dfkiLong, dfkiLongMs) = timed { runBlocking { synth.synthesize(LONG, "tr", NarrationVoice(null, null), 1f) } }
      Log.i(
        TAG,
        "catalog voice: first sentence (load + synth) $dfkiFirstMs ms (${"%.2f".format(seconds(dfkiFirst))} s audio); " +
          "long sentence ${"%.2f".format(seconds(dfkiLong))} s audio in $dfkiLongMs ms, RTF ${"%.3f".format(dfkiLongMs / 1000.0 / seconds(dfkiLong))}; " +
          "PSS ${dfkiBefore / 1024} -> ${dfkiLoaded / 1024} MB",
      )
    }
  }

  @Test
  fun highlightFollowsAntaliaAudio() {
    val session = app.narration
    session.stop()
    val recorder = HighlightRecorder(session)
    val real = app.narrationSynth()
    val rates = CopyOnWriteArrayList<Int>()
    val synth =
      TaggingSynth(
        object : NarrationSynth {
          override suspend fun synthesize(
            text: String,
            language: String,
            voice: NarrationVoice,
            speed: Float,
          ): List<PcmAudio> = real.synthesize(text, language, voice, speed).also { audio -> audio.forEach { rates += it.sampleRate } }
        },
      )
    app.narrationSynthOverride = synth
    app.narrationSinkOverride =
      AudioSinkFactory { rate ->
        RecordingSink(VirtualClockAudioSink(rate, rate * SINK_SECONDS, PollSteppedClock(POLL_MS))) { recorder.observe(synth) }
          .also {
            sinks += it
            recorder.sink = it
          }
      }
    val remote = NarrationRemote(context)
    val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    try {
      val book = NarrationBooks.import(context, app, tempFiles).also { books += it }
      runBlocking {
        session.setVoice(
          book,
          "tr",
          VoiceOverride(ExtraVoices.ANTALIA_PACK_ID, ExtraVoices.ANTALIA.voiceName),
          1f,
          bookOnly = true,
        )
      }

      assertEquals(NarrationRequestResult.ACCEPTED, runBlocking { remote.start(book, NarrationStart(0, null)) })
      val deadline = SystemClock.elapsedRealtime() + END_TIMEOUT_MS
      while (session.state.value.snapshot.status != NarrationStatus.ENDED) {
        if (SystemClock.elapsedRealtime() > deadline) fail("narration did not end; state ${session.state.value}")
        Thread.sleep(WAIT_STEP_MS)
      }

      assertTrue("every sentence was read by the Antalia voice", rates.isNotEmpty() && rates.all { it == 48_000 })
      assertEquals(NarrationBooks.STARTS.indices.toList(), recorder.changes().map { NarrationBooks.indexOf(it.first.spokenText) })
      val poll = (48_000 * POLL_MS + 999) / 1000
      var largest = 0L
      for ((change, start) in recorder.changes()) {
        assertNotNull("no audio written for ${change.spokenText}", start)
        val offset = change.observedFrame - start!!
        assertTrue("${change.spokenText}: B=$start observed=${change.observedFrame} poll=$poll", offset in 0 until poll)
        largest = maxOf(largest, offset)
      }
      Log.i(TAG, "${recorder.changes().size} highlight changes on Antalia audio, largest observed - start = $largest frames (poll $poll)")
    } finally {
      session.stop()
      InstrumentationRegistry.getInstrumentation().runOnMainSync { remote.release() }
      scenario.close()
    }
  }

  /**
   * Writes the narration audio of a public-domain passage (Aşk-ı Memnu, page 5) as the app reads
   * it, pauses included, to `<external files>/<voice>-ornek.wav`; run by hand with
   * `-e sample antalia` or `-e sample dfki`.
   */
  @Test
  fun writesASpokenSample() {
    val which = InstrumentationRegistry.getArguments().getString("sample")
    assumeTrue("run with -e sample antalia|dfki", which == "antalia" || which == "dfki")
    val voice =
      if (which == "antalia") NarrationVoice(ExtraVoices.ANTALIA_PACK_ID, ExtraVoices.ANTALIA.voiceName) else NarrationVoice(null, null)
    val synth = app.narrationSynth()
    val audio = ArrayList<PcmAudio>()
    for (sentence in PASSAGE) {
      val spoken = TurkishSpeechNormalizer.normalize(TurkishSpeechNormalizer.foldCircumflex(sentence))
      audio += runBlocking { synth.synthesize(spoken, "tr", voice, 1f) }
    }
    val rate = audio.first().sampleRate
    val samples = audio.flatMap { it.pcmSamples.asList() }
    val out = File(context.getExternalFilesDir(null), "$which-ornek.wav")
    out.outputStream().buffered().use { stream ->
      val data = samples.size * 2
      val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      header.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16)
      header.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
      header.put("data".toByteArray()).putInt(data)
      stream.write(header.array())
      val body = java.nio.ByteBuffer.allocate(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
      samples.forEach(body::putShort)
      stream.write(body.array())
    }
    Log.i(TAG, "$which sample: ${"%.1f".format(samples.size.toDouble() / rate)} s at $rate Hz in ${out.absolutePath}")
  }

  private fun pssKb(): Long = Debug.MemoryInfo().also(Debug::getMemoryInfo).totalPss.toLong()

  private fun seconds(audio: List<PcmAudio>): Double = audio.sumOf { it.pcmSamples.size.toDouble() / it.sampleRate }

  private inline fun <T> timed(block: () -> T): Pair<T, Long> {
    val start = SystemClock.elapsedRealtime()
    val result = block()
    return result to SystemClock.elapsedRealtime() - start
  }

  private companion object {
    const val TAG = "AntaliaVoiceTest"
    const val SHORT = "Merhaba, bugün hava çok güzel."
    const val LONG =
      "Bu yalı şehrin tarihinde mümtaz bir nevi çiçek yetiştiren bir camekân hükmüne hizmet etmiş ve " +
        "İstanbul'un kibar hayatına bu mümtaz mahsulden numuneler serpmiştir."
    val PASSAGE =
      listOf(
        "Bu yalı şehrin tarihinde mümtaz bir nevi çiçek yetiştiren bir camekân hükmüne hizmet etmiş ve İstanbul'un kibar hayatına bu mümtaz mahsulden numuneler serpmiştir.",
        "Bunlar yarım asırdan beri bu küçük şehrin muhtelif noktalarına dağılmışlardır; fakat onları dağılmakla beraber birbirinden ayırmayan, bütün muhtelif çiçekleri bir rabıta ile toplu bir demet şeklinde bağlayan bir şey vardır ki, ailenin unvanıdır.",
        "Bu, aileyi cereyanının dalgaları içinde sürükleyip götüren inkılâp nehrinin üstünde, batmaz bir tahta parçası şeklinde yüzmekte devam etmiştir.",
        "Melih Bey takımında garip bir isticnas hassası vardır: hangi aile ile nisbet peyda eylerse o aile için Melih Bey takımından olmak muhakkaktır.",
      )
    const val POLL_MS = 50L
    const val SINK_SECONDS = 2
    const val END_TIMEOUT_MS = 180_000L
    const val WAIT_STEP_MS = 5L
  }
}
