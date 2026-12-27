package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRoutingSynthTest {
  private class CatalogCalls : NarrationSynth {
    val calls = mutableListOf<Pair<String, NarrationVoice>>()
    val speeds = mutableListOf<Float>()

    override suspend fun synthesize(
      text: String,
      language: String,
      voice: NarrationVoice,
      speed: Float,
    ): List<PcmAudio> {
      calls += text to voice
      speeds += speed
      return listOf(PcmAudio(22050, ShortArray(10) { 1000 }))
    }
  }

  private class Speech(
    var pcm: PcmAudio = PcmAudio(48000, ShortArray(480) { 8000 }),
    var error: Exception? = null,
  ) : ExtraVoiceSpeech {
    val calls = mutableListOf<Triple<ExtraVoice, String, Float>>()

    override fun speak(
      voice: ExtraVoice,
      text: String,
      speed: Float,
    ): PcmAudio {
      calls += Triple(voice, text, speed)
      error?.let { throw it }
      return pcm
    }
  }

  private fun TestScope.synth(
    catalog: NarrationSynth,
    speech: ExtraVoiceSpeech,
    installed: Boolean = true,
  ) = VoiceRoutingSynth(
    catalog = catalog,
    extraVoice = { packId, voiceName, language ->
      ExtraVoices.byVoice(packId, voiceName)?.takeIf { installed && it.language == language }
    },
    defaultPack = { if (it == "tr") DFKI else null },
    speech = speech,
    queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler)),
    memoryLow = { false },
    releaseOcr = {},
    dispatcher = StandardTestDispatcher(testScheduler),
  )

  private val antalia = NarrationVoice(ExtraVoices.ANTALIA_PACK_ID, "antalia")

  private companion object {
    const val DFKI = "tts-piper-tr-tr-dfki-medium"
  }

  @Test
  fun catalogVoiceIsReadByTheCatalog() =
    runTest {
      val catalog = CatalogCalls()
      val speech = Speech()

      synth(catalog, speech).synthesize("Merhaba.", "tr", NarrationVoice(null, null), 1f)
      synth(catalog, speech).synthesize("Merhaba.", "tr", NarrationVoice("tts-piper-tr-tr-dfki-medium", "dfki"), 1f)

      assertEquals(2, catalog.calls.size)
      assertTrue(speech.calls.isEmpty())
      // The default voice is paced as the pack it stands for.
      assertEquals(listOf(NarrationPace.factor(DFKI), NarrationPace.factor(DFKI)), catalog.speeds)
    }

  @Test
  fun speedSettingMultipliesEachVoicesPace() =
    runTest {
      val catalog = CatalogCalls()
      val speech = Speech()

      synth(catalog, speech).synthesize("Merhaba.", "en", NarrationVoice(null, null), 1.5f)
      synth(catalog, speech).synthesize("Merhaba.", "tr", antalia, 2f)

      // A voice that was not measured keeps the setting as it is; the engines stop at 2.0.
      assertEquals(listOf(1.5f), catalog.speeds)
      assertEquals(2f * NarrationPace.factor(ExtraVoices.ANTALIA_PACK_ID), speech.calls.single().third)
      assertEquals(2f, NarrationPace.engineSpeed(ExtraVoices.EMA_PACK_ID, 4f))
      assertEquals(0.5f, NarrationPace.engineSpeed(ExtraVoices.EMA_PACK_ID, 0.1f))
      assertTrue(NarrationPace.factor(ExtraVoices.EMA_PACK_ID) < NarrationPace.factor(DFKI))
    }

  @Test
  fun extraVoiceReadsTheWholeItemAndEndsWithTheSentencePause() =
    runTest {
      val catalog = CatalogCalls()
      val speech = Speech()

      val audio = synth(catalog, speech).synthesize("Doktor Ahmet Bey, on beş yıl çalıştı.", "tr", antalia, 1.2f)

      assertTrue(catalog.calls.isEmpty())
      val paced = 1.2f * NarrationPace.factor(ExtraVoices.ANTALIA_PACK_ID)
      assertEquals(listOf(Triple(ExtraVoices.ANTALIA, "Doktor Ahmet Bey, on beş yıl çalıştı.", paced)), speech.calls)
      assertEquals(listOf(480, NarrationPauses.SENTENCE_MS * 48), audio.map { it.pcmSamples.size })
      assertTrue(audio.all { it.sampleRate == 48000 })
    }

  @Test
  fun supertonicReadsWithTheChosenVoiceOfItsPack() =
    runTest {
      val catalog = CatalogCalls()
      val speech = Speech()

      synth(catalog, speech).synthesize("Merhaba.", "tr", NarrationVoice(ExtraVoices.SUPERTONIC_PACK_ID, "F1"), 1f)
      synth(catalog, speech).synthesize("Merhaba.", "tr", NarrationVoice(ExtraVoices.SUPERTONIC_PACK_ID, "M1"), 1f)

      assertTrue(catalog.calls.isEmpty())
      assertEquals(listOf(ExtraVoices.SUPERTONIC_FEMALE, ExtraVoices.SUPERTONIC_MALE), speech.calls.map { it.first })
      // Supertonic reads slower than the target pace at 1.0, so its factor speeds it up.
      assertEquals(NarrationPace.factor(ExtraVoices.SUPERTONIC_PACK_ID), speech.calls.first().third)
      assertTrue(NarrationPace.factor(ExtraVoices.SUPERTONIC_PACK_ID) > 1f)
    }

  @Test
  fun extraVoiceThatIsNotInstalledFallsBackToTheCatalog() =
    runTest {
      val catalog = CatalogCalls()
      val speech = Speech()

      synth(catalog, speech, installed = false).synthesize("Merhaba.", "tr", antalia, 1f)

      assertEquals(1, catalog.calls.size)
      assertTrue(speech.calls.isEmpty())
    }

  @Test
  fun nothingToSpeakGivesNoAudio() =
    runTest {
      val audio = synth(CatalogCalls(), Speech(pcm = PcmAudio(48000, ShortArray(0)))).synthesize("…", "tr", antalia, 1f)
      assertTrue(audio.isEmpty())
    }

  @Test
  fun engineErrorIsFailed() =
    runTest {
      val native = IllegalStateException("native")
      try {
        synth(CatalogCalls(), Speech(error = native)).synthesize("Merhaba.", "tr", antalia, 1f)
        fail("expected FAILED")
      } catch (e: NarrationSynthException) {
        assertEquals(NarrationSynthException.Kind.FAILED, e.kind)
        assertTrue(e.cause === native)
      }
    }
}
