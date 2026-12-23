package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.R
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.translate.BookLanguage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceSettingsModelTest {
  private data class VoiceWrite(
    val bookId: String?,
    val language: String,
    val voice: VoiceOverride?,
    val speed: Float,
    val bookOnly: Boolean,
  )

  private class FakePlayer : VoicePreviewPlayer {
    var played: List<PcmAudio>? = null
    var stops = 0
    private var onFinished: (() -> Unit)? = null

    override fun play(
      audio: List<PcmAudio>,
      onFinished: () -> Unit,
    ) {
      played = audio
      this.onFinished = onFinished
    }

    override fun stop() {
      stops++
      onFinished?.invoke()
      onFinished = null
    }

    fun finish() {
      onFinished?.invoke()
      onFinished = null
    }
  }

  private val calls = mutableListOf<String>()
  private var language: BookLanguage? = BookLanguage("tr", translate = false)
  private var bookVoice = BookVoiceSettings(ReadMode.TRANSLATION, voice = null, speed = null)
  private var globalVoice: VoiceOverride? = null
  private var globalSpeed = 1f
  private val voices =
    mutableMapOf(
      "tr" to listOf(VoiceOptionSource(DFKI_PACK, "dfki", "Dfki"), VoiceOptionSource(BLOCKED_PACK, "fahrettin", "Fahrettin")),
    )
  private val writes = mutableListOf<VoiceWrite>()
  private val modeWrites = mutableListOf<Pair<String, ReadMode>>()
  private val downloads = mutableListOf<Pair<String, String>>()
  private val changes = MutableSharedFlow<Unit>()
  private val player = FakePlayer()
  private var pauseGate: CompletableDeferred<Unit>? = null

  private fun ports() =
    VoiceSettingsPorts(
      bookLanguage = { language },
      bookVoice = { bookVoice },
      installedVoices = { voices[it].orEmpty() },
      hasVoice = { voices[it].orEmpty().isNotEmpty() },
      resolveVoice = { lang, override, speed ->
        val voice = override ?: globalVoice
        ResolvedVoice(lang, voice?.packId, voice?.voiceName, speed ?: globalSpeed)
      },
      setVoice = { bookId, lang, voice, speed, bookOnly -> writes += VoiceWrite(bookId, lang, voice, speed, bookOnly) },
      setReadMode = { bookId, mode ->
        modeWrites += bookId to mode
        bookVoice = bookVoice.copy(readMode = mode)
      },
      pauseNarration = {
        calls += "pause"
        pauseGate?.await()
      },
      synthesize = { text, lang, voice, speed ->
        calls += "synthesize $text $lang ${voice.voiceName} $speed"
        listOf(PcmAudio(22050, ShortArray(10)))
      },
      previewText = { "örnek-$it" },
      player = player,
      defaultVoicePack = { "tts-piper-$it" },
      voicePackSize = { 63_000_000L },
      languageName = { if (it == "en") "English" else it },
      downloadVoice = { lang, pack -> downloads += lang to pack },
      changes = changes,
    )

  private fun TestScope.model(bookId: String? = "b1"): VoiceSettingsModel {
    val model = VoiceSettingsModel(bookId, ports(), backgroundScope, StandardTestDispatcher(testScheduler))
    runCurrent()
    return model
  }

  @Test
  fun listsInstalledVoicesWithLicenseAndOnlyKnownGender() =
    runTest {
      val state = model().state.value

      assertEquals(listOf("dfki"), state.voices.map { it.voiceName })
      val dfki = state.voices.single()
      assertEquals(R.string.voice_license_dfki, dfki.licenseRes)
      // The dfki model card states no speaker gender, so none is shown.
      assertNull(dfki.gender)
      assertNull(VoiceTraits.gender(DFKI_PACK, "dfki"))
      assertNull(VoiceTraits.licenseRes("tts-piper-en-us-amy-medium"))
      assertEquals(dfki, state.selected)
      assertFalse(VoiceTraits.offered(BLOCKED_PACK, "fahrettin"))
      assertFalse(VoiceTraits.offered("tts-piper-tr-tr-fettah-medium", "fettah"))
      assertFalse(VoiceTraits.offered("tts-kikiri-tr", "speaker"))
      assertTrue(VoiceTraits.offered(DFKI_PACK, "dfki"))
    }

  @Test
  fun speedRoundedToTenthAndClamped() =
    runTest {
      val model = model()

      model.setSpeed(1.234f)
      assertEquals(1.2f, model.state.value.speed)
      model.setSpeed(2.6f)
      assertEquals(2.0f, model.state.value.speed)
      model.setSpeed(0.1f)
      assertEquals(0.5f, model.state.value.speed)
      runCurrent()
      assertEquals(0.5f, writes.last().speed)
    }

  @Test
  fun bookOnlyWritesBookSettings() =
    runTest {
      val model = model()
      assertFalse(model.state.value.bookOnly)

      model.setBookOnly(true)
      model.setSpeed(1.3f)
      runCurrent()

      assertEquals(VoiceWrite("b1", "tr", VoiceOverride(DFKI_PACK, "dfki"), 1.3f, bookOnly = true), writes.last())
      assertTrue(model.state.value.bookOnly)
    }

  @Test
  fun bookWithItsOwnVoiceStartsAsBookOnly() =
    runTest {
      bookVoice = BookVoiceSettings(ReadMode.TRANSLATION, VoiceOverride(DFKI_PACK, "dfki"), 1.4f)

      val state = model().state.value

      assertTrue(state.bookOnly)
      assertEquals(1.4f, state.speed)
    }

  @Test
  fun globalWritesSettingsManager() =
    runTest {
      globalSpeed = 0.9f
      val model = model(bookId = null)
      assertEquals(0.9f, model.state.value.speed)

      model.select(model.state.value.voices.single())
      model.setBookOnly(true)
      model.setSpeed(1.5f)
      runCurrent()

      // Without a book every change is global, whatever the switch says.
      assertTrue(writes.isNotEmpty())
      assertTrue(writes.all { it.bookId == null && !it.bookOnly && it.language == "tr" })
      assertEquals(VoiceWrite(null, "tr", VoiceOverride(DFKI_PACK, "dfki"), 1.5f, bookOnly = false), writes.last())
      assertNull(model.state.value.readMode)
    }

  @Test
  fun readModeHiddenForTurkishBook() =
    runTest {
      val model = model()

      assertNull(model.state.value.readMode)
      model.setReadMode(ReadMode.ORIGINAL)
      runCurrent()
      assertTrue(modeWrites.isEmpty())
    }

  @Test
  fun foreignBookOffersBothSources() =
    runTest {
      language = BookLanguage("en", translate = true)
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      val model = model()
      assertEquals(ReadMode.TRANSLATION, model.state.value.readMode)
      assertTrue(model.state.value.originalAvailable)
      assertEquals("en", model.state.value.sourceLanguage)
      assertEquals(listOf("dfki"), model.state.value.voices.map { it.voiceName })

      model.setReadMode(ReadMode.ORIGINAL)
      runCurrent()

      assertEquals(listOf("b1" to ReadMode.ORIGINAL), modeWrites)
      assertEquals(ReadMode.ORIGINAL, model.state.value.readMode)
      assertEquals(listOf("amy"), model.state.value.voices.map { it.voiceName })
    }

  @Test
  fun originalDisabledWithoutSourceVoice() =
    runTest {
      language = BookLanguage("en", translate = true)
      val model = model()

      val state = model.state.value
      assertEquals(ReadMode.TRANSLATION, state.readMode)
      assertFalse(state.originalAvailable)
      assertEquals(VoiceDownloadOffer("en", "English", "tts-piper-en", 63_000_000L, null), state.missingVoice)

      model.setReadMode(ReadMode.ORIGINAL)
      runCurrent()
      assertTrue(modeWrites.isEmpty())

      model.downloadMissingVoice()
      assertEquals(listOf("en" to "tts-piper-en"), downloads)

      // The installed voice reaches the sheet with the next catalog change.
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      changes.emit(Unit)
      runCurrent()
      assertTrue(model.state.value.originalAvailable)
      assertNull(model.state.value.missingVoice)
    }

  @Test
  fun untranslatedForeignBookCannotChooseTranslation() =
    runTest {
      language = BookLanguage("en", translate = false)
      val model = model()

      val state = model.state.value
      assertEquals(ReadMode.ORIGINAL, state.readMode)
      assertFalse(state.translationAvailable)
      assertTrue(state.voices.isEmpty())
      assertEquals("en", state.missingVoice?.language)

      model.setReadMode(ReadMode.TRANSLATION)
      runCurrent()
      assertTrue(modeWrites.isEmpty())
    }

  @Test
  fun unknownLanguageAsksForTheLanguage() =
    runTest {
      language = null
      val model = model()

      val state = model.state.value
      assertTrue(state.languageUnknown)
      assertTrue(state.voices.isEmpty())
      assertNull(state.selected)
      model.preview()
      model.setSpeed(1.5f)
      runCurrent()
      assertTrue(calls.isEmpty())
      assertTrue(writes.isEmpty())
    }

  @Test
  fun previewPausesNarrationFirst() =
    runTest {
      val gate = CompletableDeferred<Unit>()
      pauseGate = gate
      val model = model()
      model.setSpeed(1.5f)

      model.preview()
      runCurrent()
      // Synthesis waits until narration has paused.
      assertEquals(listOf("pause"), calls)
      assertTrue(model.state.value.previewing)

      gate.complete(Unit)
      runCurrent()
      assertEquals(listOf("pause", "synthesize örnek-tr tr dfki 1.5"), calls)
      assertNotNull(player.played)
      assertTrue(model.state.value.previewing)

      player.finish()
      assertFalse(model.state.value.previewing)
    }

  @Test
  fun stopPreviewStopsPlayback() =
    runTest {
      val model = model()
      model.preview()
      runCurrent()

      model.stopPreview()

      assertEquals(1, player.stops)
      assertFalse(model.state.value.previewing)
    }

  @Test
  fun closeStopsPreviewAndKeepsTheLastChange() =
    runTest {
      val model = model()
      model.preview()
      runCurrent()

      model.setSpeed(1.7f)
      model.close()
      runCurrent()

      assertEquals(1.7f, writes.last().speed)
      assertFalse(model.state.value.previewing)
      assertEquals(1, player.stops)
      voices["tr"] = emptyList()
      changes.emit(Unit)
      runCurrent()
      assertEquals(listOf("dfki"), model.state.value.voices.map { it.voiceName })
    }

  @Test
  fun previewUsesTheChosenVoice() =
    runTest {
      language = BookLanguage("en", translate = true)
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      bookVoice = BookVoiceSettings(ReadMode.ORIGINAL, voice = null, speed = null)
      val model = model()

      model.preview()
      runCurrent()

      assertEquals(listOf("pause", "synthesize örnek-en en amy 1.0"), calls)
    }

  private companion object {
    const val DFKI_PACK = "tts-piper-tr-tr-dfki-medium"
    const val BLOCKED_PACK = "tts-piper-tr-tr-fahrettin-medium"
  }
}
