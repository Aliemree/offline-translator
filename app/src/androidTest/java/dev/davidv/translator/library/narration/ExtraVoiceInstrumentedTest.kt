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
import uniffi.bindings.emaEngineLoaded
import uniffi.bindings.emaReleaseEngine
import uniffi.bindings.supertonicEngineLoaded
import uniffi.bindings.supertonicReleaseEngine
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The extra voices (Antalia, EMA Lightning, Supertonic male and female) on the device, each with its pack installed in the
 * app's files folder (sideloaded with run-as, or downloaded); a test of a voice whose pack is not
 * installed is skipped, so CI passes over them.
 *
 * The load-speed-memory tests log the load time, the time to the first sentence's audio, the
 * real-time factor and the PSS the voice adds, next to the catalog's Turkish voice when that is
 * installed. The highlight tests read a book with the voice through the app's media session: the
 * audio is the voice's real output with every sample replaced by a tag naming its sentence, on a
 * [VirtualClockAudioSink], and every highlight change must come at the first poll at or after its
 * sentence's first frame. [writesASpokenSample] saves a passage as narration speaks it.
 */
@RunWith(AndroidJUnit4::class)
class ExtraVoiceInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val sinks = CopyOnWriteArrayList<RecordingSink>()

  @Before
  fun startServices() {
    app.narrationHost()
  }

  private fun requirePack(voice: ExtraVoice) {
    assumeTrue("the ${voice.displayName} pack is not installed", ExtraVoices.installed(context.filesDir, voice))
  }

  private fun releaseVoices() {
    app.engineGovernor.releaseIfIdle(HeavyEngine.SPEECH)
    antaliaReleaseEngine()
    emaReleaseEngine()
    supertonicReleaseEngine()
    Runtime.getRuntime().gc()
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
  fun antaliaLoadSpeedAndMemory() = loadSpeedAndMemory(ExtraVoices.ANTALIA) { antaliaEngineLoaded() }

  @Test
  fun emaLoadSpeedAndMemory() = loadSpeedAndMemory(ExtraVoices.EMA) { emaEngineLoaded() }

  @Test
  fun supertonicMaleLoadSpeedAndMemory() = loadSpeedAndMemory(ExtraVoices.SUPERTONIC_MALE) { supertonicEngineLoaded() }

  @Test
  fun supertonicFemaleLoadSpeedAndMemory() = loadSpeedAndMemory(ExtraVoices.SUPERTONIC_FEMALE) { supertonicEngineLoaded() }

  @Test
  fun highlightFollowsAntaliaAudio() = highlightFollowsAudio(ExtraVoices.ANTALIA)

  @Test
  fun highlightFollowsEmaAudio() = highlightFollowsAudio(ExtraVoices.EMA)

  @Test
  fun highlightFollowsSupertonicMaleAudio() = highlightFollowsAudio(ExtraVoices.SUPERTONIC_MALE)

  @Test
  fun highlightFollowsSupertonicFemaleAudio() = highlightFollowsAudio(ExtraVoices.SUPERTONIC_FEMALE)

  /** The sample rate [voice]'s engine speaks at. */
  private fun rateOf(voice: ExtraVoice): Int = if (voice.engine == ExtraVoiceEngine.SUPERTONIC) 44_100 else 48_000

  private fun loadSpeedAndMemory(
    extra: ExtraVoice,
    loaded: () -> Boolean,
  ) {
    requirePack(extra)
    val synth = app.narrationSynth()
    val voice = NarrationVoice(extra.packId, extra.voiceName)
    releaseVoices()
    val pssBefore = pssKb()

    val (first, firstMs) = timed { runBlocking { synth.synthesize(SHORT, "tr", voice, 1f) } }
    assertTrue("the graphs stay loaded", loaded())
    val pssLoaded = pssKb()
    val (again, againMs) = timed { runBlocking { synth.synthesize(SHORT, "tr", voice, 1f) } }
    val (long, longMs) = timed { runBlocking { synth.synthesize(LONG, "tr", voice, 1f) } }
    val pssAfter = pssKb()

    assertEquals(rateOf(extra), first.first().sampleRate)
    assertEquals("the same text gives the same audio", first.map { it.pcmSamples.toList() }, again.map { it.pcmSamples.toList() })
    val longSeconds = seconds(long)
    val rtf = longMs / 1000.0 / longSeconds
    Log.i(
      TAG,
      "${extra.displayName}: first sentence (load + synth) $firstMs ms, same sentence loaded $againMs ms, load ~${firstMs - againMs} ms; " +
        "long sentence ${"%.2f".format(longSeconds)} s audio in $longMs ms, RTF ${"%.3f".format(rtf)}; " +
        "PSS ${pssBefore / 1024} -> ${pssLoaded / 1024} -> ${pssAfter / 1024} MB",
    )
    assertTrue("the voice speaks faster than real time (RTF $rtf)", rtf < 1.0)

    if (app.catalogRepository.catalog.value
        .installedTtsVoices("tr")
        .isNotEmpty()
    ) {
      releaseVoices()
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

  private fun highlightFollowsAudio(extra: ExtraVoice) {
    requirePack(extra)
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
          VoiceOverride(extra.packId, extra.voiceName),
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

      assertTrue("every sentence was read by the ${extra.displayName} voice", rates.isNotEmpty() && rates.all { it == rateOf(extra) })
      assertEquals(NarrationBooks.STARTS.indices.toList(), recorder.changes().map { NarrationBooks.indexOf(it.first.spokenText) })
      val poll = (rateOf(extra) * POLL_MS + 999) / 1000
      var largest = 0L
      for ((change, start) in recorder.changes()) {
        assertNotNull("no audio written for ${change.spokenText}", start)
        val offset = change.observedFrame - start!!
        assertTrue("${change.spokenText}: B=$start observed=${change.observedFrame} poll=$poll", offset in 0 until poll)
        largest = maxOf(largest, offset)
      }
      Log.i(
        TAG,
        "${recorder.changes().size} highlight changes on ${extra.displayName} audio, largest observed - start = $largest frames (poll $poll)",
      )
    } finally {
      session.stop()
      InstrumentationRegistry.getInstrumentation().runOnMainSync { remote.release() }
      scenario.close()
    }
  }

  /**
   * Writes the narration audio of a public-domain passage (Aşk-ı Memnu, page 5) as the app reads
   * it, pauses included, to `<external files>/<voice>-ornek.wav`; run by hand with
   * `-e sample <voice name>` (antalia, ema, M1 or F1 for Supertonic) or `-e sample dfki`.
   */
  @Test
  fun writesASpokenSample() {
    val which = InstrumentationRegistry.getArguments().getString("sample")
    assumeTrue("run with -e sample antalia|ema|M1|F1|dfki", which == "dfki" || ExtraVoices.ALL.any { it.voiceName == which })
    val extra = ExtraVoices.ALL.firstOrNull { it.voiceName == which }
    val voice = extra?.let { NarrationVoice(it.packId, it.voiceName) } ?: NarrationVoice(null, null)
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
    const val TAG = "ExtraVoiceTest"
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
