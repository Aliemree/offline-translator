package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.SpeechChunkPlan
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogNarrationSynthTest {
  private class Synthesis(
    val languageCode: String,
    val text: String,
    val speechSpeed: Float,
    val voiceName: String?,
    val isPhonemes: Boolean,
    val packId: String?,
  )

  private class FakeSpeechCatalog(
    var hasVoice: Boolean = true,
    var chunks: List<SpeechChunkPlan> = listOf(SpeechChunkPlan("a", isPhonemes = false, pauseAfterMs = null)),
    var planError: Exception? = null,
    var synthError: Exception? = null,
    var pcm: (String) -> PcmAudio = { PcmAudio(22050, ShortArray(100) { 1000 }) },
    val onSynthesize: (String) -> Unit = {},
  ) : SpeechCatalog {
    val plans = mutableListOf<Triple<String, String?, Boolean>>()
    val syntheses = mutableListOf<Synthesis>()

    override fun hasTtsVoices(languageCode: String): Boolean = hasVoice

    override fun planSpeechChunks(
      languageCode: String,
      text: String,
      packId: String?,
      readUrlsAndHashtags: Boolean,
    ): List<SpeechChunkPlan> {
      plans += Triple(text, packId, readUrlsAndHashtags)
      planError?.let { throw it }
      return chunks
    }

    override fun synthesizeSpeechPcm(
      languageCode: String,
      text: String,
      speechSpeed: Float,
      voiceName: String?,
      isPhonemes: Boolean,
      packId: String?,
    ): PcmAudio {
      syntheses += Synthesis(languageCode, text, speechSpeed, voiceName, isPhonemes, packId)
      onSynthesize(text)
      synthError?.let { throw it }
      return pcm(text)
    }
  }

  private fun TestScope.synthFor(
    catalog: SpeechCatalog,
    queue: HeavyWorkQueue = HeavyWorkQueue(StandardTestDispatcher(testScheduler)),
    readUrls: Boolean = false,
    memoryLow: () -> Boolean = { false },
    releaseOcr: suspend () -> Unit = {},
  ) = CatalogNarrationSynth({ catalog }, queue, { readUrls }, memoryLow, releaseOcr, StandardTestDispatcher(testScheduler))

  private fun chunk(
    text: String,
    pauseAfterMs: Int? = null,
  ) = SpeechChunkPlan(text, isPhonemes = false, pauseAfterMs = pauseAfterMs)

  private suspend fun expectFailure(
    kind: NarrationSynthException.Kind,
    block: suspend () -> Unit,
  ): NarrationSynthException {
    try {
      block()
    } catch (e: NarrationSynthException) {
      assertEquals(kind, e.kind)
      return e
    }
    fail("expected $kind")
    throw AssertionError()
  }

  @Test
  fun eachChunkIsOneQueueJobAtNarrationPriority() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val events = mutableListOf<String>()
      val catalog =
        FakeSpeechCatalog(chunks = listOf(chunk("a"), chunk("b"), chunk("c"))) {
          assertFalse(queue.isIdle())
          events += "synth:$it"
        }
      val synth = synthFor(catalog, queue)
      val gate = CompletableDeferred<Unit>()
      launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { gate.await() } }
      runCurrent()
      // Queued before narration with the next priority: narration still goes first, and the
      // other job runs between two chunks because each chunk is a job of its own.
      launch { queue.run(HeavyWorkQueue.PRIORITY_NARRATED_PAGE) { events += "other" } }
      val result = async { synth.synthesize("abc", "tr", NarrationVoice(null, null), 1f) }
      runCurrent()
      assertEquals(2, queue.waitingCount())
      gate.complete(Unit)

      // Three chunks and the pause after the sentence.
      assertEquals(4, result.await().size)
      assertEquals(listOf("synth:a", "other", "synth:b", "synth:c"), events)
      assertEquals(1, catalog.plans.size)
      assertTrue(queue.isIdle())
    }

  @Test
  fun pauseAfterAddsSilenceChunk() =
    runTest {
      val catalog = FakeSpeechCatalog(chunks = listOf(chunk("a", pauseAfterMs = 200), chunk("b")))

      val audio = synthFor(catalog).synthesize("a b", "tr", NarrationVoice(null, null), 1f)

      val sentence = 22050 * NarrationPauses.SENTENCE_MS / 1000
      assertEquals(listOf(100, 4410, 100, sentence), audio.map { it.pcmSamples.size })
      assertTrue(audio.all { it.sampleRate == 22050 })
      assertArrayEquals(ShortArray(4410), audio[1].pcmSamples)
      assertArrayEquals(ShortArray(sentence), audio[3].pcmSamples)
    }

  @Test
  fun clausesArePlannedApartAndEndWithTheirPauses() =
    runTest {
      val catalog = FakeSpeechCatalog()
      catalog.chunks = emptyList()
      val planned = mutableListOf<String>()
      val speech =
        object : SpeechCatalog by catalog {
          override fun planSpeechChunks(
            languageCode: String,
            text: String,
            packId: String?,
            readUrlsAndHashtags: Boolean,
          ): List<SpeechChunkPlan> {
            planned += text
            return listOf(chunk(text))
          }
        }

      val audio = synthFor(speech).synthesize("Doktor Ahmet Bey, on beş yıl çalıştı.", "tr", NarrationVoice(null, null), 1f)

      assertEquals(listOf("Doktor Ahmet Bey,", "on beş yıl çalıştı."), planned)
      assertEquals(listOf("Doktor Ahmet Bey,", "on beş yıl çalıştı."), catalog.syntheses.map { it.text })
      val ms = { pcm: PcmAudio -> Math.round(pcm.pcmSamples.size * 1000.0 / pcm.sampleRate).toInt() }
      assertEquals(listOf(5, NarrationPauses.CLAUSE_MS, 5, NarrationPauses.SENTENCE_MS), audio.map(ms))
    }

  @Test
  fun pausesCountTheSilenceTheVoiceEndsWith() =
    runTest {
      // 20 ms of speech, then 100 ms of the voice's own silence.
      val catalog = FakeSpeechCatalog(pcm = { PcmAudio(22050, ShortArray(441) { 8000 } + ShortArray(2205)) })

      val audio = synthFor(catalog).synthesize("a", "tr", NarrationVoice(null, null), 1f)

      assertEquals(listOf(2646, (NarrationPauses.SENTENCE_MS - 100) * 22050 / 1000), audio.map { it.pcmSamples.size })
    }

  @Test
  fun noVoiceIsNoVoiceError() =
    runTest {
      val catalog = FakeSpeechCatalog(hasVoice = false)
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))

      expectFailure(NarrationSynthException.Kind.NO_VOICE) {
        synthFor(catalog, queue).synthesize("a", "tr", NarrationVoice(null, null), 1f)
      }
      assertTrue(catalog.plans.isEmpty())
      assertTrue(catalog.syntheses.isEmpty())
    }

  @Test
  fun catalogErrorIsFailed() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val native = IllegalStateException("native")
      val synthFails = FakeSpeechCatalog(synthError = native)
      val failure =
        expectFailure(NarrationSynthException.Kind.FAILED) {
          synthFor(synthFails, queue).synthesize("a", "tr", NarrationVoice(null, null), 1f)
        }
      assertTrue(failure.cause === native)
      assertTrue(queue.isIdle())

      val adapterFailure = NarrationSynthException(NarrationSynthException.Kind.FAILED, "mapped")
      val planFails = FakeSpeechCatalog(planError = adapterFailure)
      val passed =
        expectFailure(NarrationSynthException.Kind.FAILED) {
          synthFor(planFails, queue).synthesize("a", "tr", NarrationVoice(null, null), 1f)
        }
      assertTrue(passed === adapterFailure)
      assertTrue(planFails.syntheses.isEmpty())
    }

  @Test
  fun emptyPlanIsNothingToSpeak() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val catalog = FakeSpeechCatalog(chunks = emptyList())

      val audio = synthFor(catalog, queue).synthesize("https://example.org", "tr", NarrationVoice(null, null), 1f)

      assertTrue(audio.isEmpty())
      assertTrue(catalog.syntheses.isEmpty())
      assertTrue(queue.isIdle())
    }

  @Test
  fun hostCallbackErrorIsFailed() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val catalog = FakeSpeechCatalog()
      val broken = IllegalStateException("host")

      val releaseFails =
        expectFailure(NarrationSynthException.Kind.FAILED) {
          synthFor(catalog, queue, memoryLow = { true }, releaseOcr = { throw broken })
            .synthesize("a", "tr", NarrationVoice(null, null), 1f)
        }
      assertTrue(releaseFails.cause === broken)
      assertTrue(queue.isIdle())

      val memoryFails =
        expectFailure(NarrationSynthException.Kind.FAILED) {
          synthFor(catalog, queue, memoryLow = { throw broken }).synthesize("a", "tr", NarrationVoice(null, null), 1f)
        }
      assertTrue(memoryFails.cause === broken)

      val readUrlsFails =
        expectFailure(NarrationSynthException.Kind.FAILED) {
          CatalogNarrationSynth({ catalog }, queue, { throw broken }, { false }, {}, StandardTestDispatcher(testScheduler))
            .synthesize("a", "tr", NarrationVoice(null, null), 1f)
        }
      assertTrue(readUrlsFails.cause === broken)
      assertTrue(catalog.syntheses.isEmpty())
      assertTrue(queue.isIdle())
    }

  @Test
  fun lowMemoryReleasesOcrBeforeSynthesis() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val events = mutableListOf<String>()
      val catalog = FakeSpeechCatalog(chunks = listOf(chunk("a"), chunk("b"))) { events += "synth:$it" }
      var low = true
      val release: suspend () -> Unit = {
        // Released inside the narration job, so no OCR job can be running at the same time.
        assertFalse(queue.isIdle())
        events += "release"
      }

      synthFor(catalog, queue, memoryLow = { low }, releaseOcr = release)
        .synthesize("a b", "tr", NarrationVoice(null, null), 1f)
      assertEquals(listOf("release", "synth:a", "release", "synth:b"), events)

      events.clear()
      low = false
      synthFor(catalog, queue, memoryLow = { low }, releaseOcr = release)
        .synthesize("a b", "tr", NarrationVoice(null, null), 1f)
      assertEquals(listOf("synth:a", "synth:b"), events)
    }

  @Test
  fun explicitVoiceAndSpeedPassedThrough() =
    runTest {
      val catalog = FakeSpeechCatalog(chunks = listOf(SpeechChunkPlan("ph", isPhonemes = true, pauseAfterMs = null)))

      synthFor(catalog, readUrls = true).synthesize("metin", "tr", NarrationVoice("pack", "voice"), 1.3f)

      assertEquals(listOf(Triple("metin", "pack", true)), catalog.plans)
      val call = catalog.syntheses.single()
      assertEquals("tr", call.languageCode)
      assertEquals("ph", call.text)
      assertEquals(1.3f, call.speechSpeed)
      assertEquals("voice", call.voiceName)
      assertTrue(call.isPhonemes)
      assertEquals("pack", call.packId)
    }

  @Test
  fun cancellationPropagates() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val catalog = FakeSpeechCatalog()
      val gate = CompletableDeferred<Unit>()
      launch { queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) { gate.await() } }
      runCurrent()
      var failure: Throwable? = null
      val job =
        launch {
          try {
            synthFor(catalog, queue).synthesize("a", "tr", NarrationVoice(null, null), 1f)
          } catch (e: Throwable) {
            failure = e
            throw e
          }
        }
      runCurrent()
      job.cancel()
      runCurrent()
      gate.complete(Unit)
      runCurrent()

      assertTrue(job.isCancelled)
      assertTrue(failure is kotlinx.coroutines.CancellationException)
      assertTrue(catalog.syntheses.isEmpty())
      assertTrue(queue.isIdle())
    }

  @Test
  fun cancellationDuringSynthesisPropagates() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      lateinit var job: kotlinx.coroutines.Job
      val catalog = FakeSpeechCatalog(chunks = listOf(chunk("a"), chunk("b"))) { job.cancel() }
      var failure: Throwable? = null
      job =
        launch {
          try {
            synthFor(catalog, queue).synthesize("a b", "tr", NarrationVoice(null, null), 1f)
          } catch (e: Throwable) {
            failure = e
            throw e
          }
        }
      runCurrent()

      assertTrue(job.isCancelled)
      assertTrue(failure is kotlinx.coroutines.CancellationException)
      assertFalse(failure is NarrationSynthException)
      assertEquals(listOf("a"), catalog.syntheses.map { it.text })
      assertTrue(queue.isIdle())
    }
}
