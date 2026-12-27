package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.R
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.narration.ExtraVoices
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.translate.BookLanguage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
  private var narrationPauses = true
  private var enqueueAccepted = true
  private val cleared = mutableListOf<String>()
  private val packs = mutableMapOf("tr" to "tts-piper-tr", "en" to "tts-piper-en")
  private val downloadStates = MutableStateFlow<Map<VoicePackKey, VoicePackDownload>>(emptyMap())
  private var extraInstalled = false
  private var extraReleased = false
  private val extraDownloads = mutableListOf<String>()
  private val extraRemovals = mutableListOf<String>()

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
      clearBookVoice = { bookId ->
        cleared += bookId
        bookVoice = bookVoice.copy(voice = null, speed = null)
      },
      setReadMode = { bookId, mode ->
        modeWrites += bookId to mode
        bookVoice = bookVoice.copy(readMode = mode)
      },
      pauseNarration = {
        calls += "pause"
        pauseGate?.await()
        narrationPauses
      },
      synthesize = { text, lang, voice, speed ->
        calls += "synthesize $text $lang ${voice.voiceName} $speed"
        listOf(PcmAudio(22050, ShortArray(10)))
      },
      previewText = { "örnek-$it" },
      player = player,
      defaultVoicePack = { packs[it] },
      voicePackSize = { 63_000_000L },
      languageName = { if (it == "en") "English" else it },
      downloadVoice = { lang, pack ->
        downloads += lang to pack
        enqueueAccepted
      },
      changes = changes,
      downloads = downloadStates,
      extraVoices = { lang ->
        if (lang != "tr") {
          emptyList()
        } else {
          listOf(ExtraVoiceOffer(lang, ANTALIA_PACK, "Antalia", 21_706_691L, installed = extraInstalled, released = extraReleased))
        }
      },
      downloadExtraVoice = { pack ->
        extraDownloads += pack
        enqueueAccepted
      },
      removeExtraVoice = { pack ->
        extraRemovals += pack
        extraInstalled = false
        voices["tr"] = voices["tr"].orEmpty().filterNot { it.packId == pack }
      },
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
  fun ottomanBookOffersItsTwoTurkishLayers() =
    runTest {
      language = BookLanguage("ota", translate = false)
      bookVoice = BookVoiceSettings(ReadMode.TRANSLATION, voice = null, speed = null)
      val model = model()
      val state = model.state.value

      assertTrue(state.ottoman)
      assertEquals(ReadMode.TRANSLATION, state.readMode)
      // Both layers are read by the Turkish voice: no Ottoman voice is asked for or offered.
      assertTrue(state.translationAvailable)
      assertTrue(state.originalAvailable)
      assertNull(state.originalVoiceDownload)
      assertEquals(listOf("dfki"), state.voices.map { it.voiceName })
      assertTrue(state.voices.all { it.languageCode == "tr" })

      model.setReadMode(ReadMode.ORIGINAL)
      runCurrent()
      assertEquals(listOf("b1" to ReadMode.ORIGINAL), modeWrites)
      assertEquals(ReadMode.ORIGINAL, model.state.value.readMode)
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
  fun bookOnlyOffRevertsToGlobalWithoutChangingIt() =
    runTest {
      globalSpeed = 0.9f
      bookVoice = BookVoiceSettings(ReadMode.TRANSLATION, VoiceOverride(DFKI_PACK, "dfki"), 1.4f)
      val model = model()

      model.setBookOnly(false)
      runCurrent()

      assertEquals(listOf("b1"), cleared)
      // The global voice and speed are left as they are.
      assertTrue(writes.toString(), writes.isEmpty())
      assertFalse(model.state.value.bookOnly)
      assertEquals(0.9f, model.state.value.speed)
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
      val offer = VoiceDownloadOffer("en", "English", "tts-piper-en", 63_000_000L, null)
      assertEquals(offer, state.originalVoiceDownload)
      assertNull(state.spokenVoiceDownload)

      model.setReadMode(ReadMode.ORIGINAL)
      runCurrent()
      assertTrue(modeWrites.isEmpty())

      model.download(offer)
      assertEquals(listOf("en" to "tts-piper-en"), downloads)

      // The installed voice reaches the sheet with the next catalog change.
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      changes.emit(Unit)
      runCurrent()
      assertTrue(model.state.value.originalAvailable)
      assertNull(model.state.value.originalVoiceDownload)
    }

  @Test
  fun downloadingTheOriginalVoiceReadsTheOriginalOnceItIsInstalled() =
    runTest {
      language = BookLanguage("en", translate = true)
      val model = model()

      model.download(model.state.value.originalVoiceDownload!!)
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      changes.emit(Unit)
      runCurrent()

      assertEquals(listOf("b1" to ReadMode.ORIGINAL), modeWrites)
      assertEquals(ReadMode.ORIGINAL, model.state.value.readMode)
    }

  @Test
  fun downloadingTheSpokenVoiceKeepsTheReadMode() =
    runTest {
      language = BookLanguage("en", translate = true)
      voices.clear()
      val model = model()

      model.download(model.state.value.spokenVoiceDownload!!)
      voices["tr"] = listOf(VoiceOptionSource(DFKI_PACK, "dfki", "Dfki"))
      changes.emit(Unit)
      runCurrent()

      assertTrue(modeWrites.isEmpty())
      assertEquals(ReadMode.TRANSLATION, model.state.value.readMode)
    }

  @Test
  fun freshInstallOffersEachVoiceForItsOwnControl() =
    runTest {
      language = BookLanguage("en", translate = true)
      voices.clear()
      val model = model()

      val state = model.state.value
      assertEquals("tr", state.spokenVoiceDownload?.language)
      assertEquals("tts-piper-tr", state.spokenVoiceDownload?.packId)
      assertEquals("en", state.originalVoiceDownload?.language)
      assertEquals("tts-piper-en", state.originalVoiceDownload?.packId)

      // "Read original" downloads the English voice, never the Turkish one.
      model.download(state.originalVoiceDownload!!)
      model.download(state.spokenVoiceDownload!!)
      assertEquals(listOf("en" to "tts-piper-en", "tr" to "tts-piper-tr"), downloads)
    }

  @Test
  fun englishVoiceInstalledLeavesOnlyTheTurkishVoiceToDownload() =
    runTest {
      language = BookLanguage("en", translate = true)
      voices.clear()
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      val model = model()

      assertEquals("tr", model.state.value.spokenVoiceDownload?.language)
      assertNull(model.state.value.originalVoiceDownload)
      assertTrue(model.state.value.originalAvailable)
    }

  @Test
  fun refusedEnqueueShowsFailureWithRetry() =
    runTest {
      language = BookLanguage("en", translate = true)
      enqueueAccepted = false
      val model = model()

      model.download(model.state.value.originalVoiceDownload!!)

      val offer = model.state.value.originalVoiceDownload!!
      assertEquals(VoicePackDownload.Failed, offer.download)
      assertTrue(offer.startable)
      enqueueAccepted = true
      model.download(offer)
      assertEquals(VoicePackDownload.Running(0), model.state.value.originalVoiceDownload?.download)
    }

  @Test
  fun previewPausesThroughTheSessionOnlyWhenAResumeCanBePending() {
    assertTrue(previewPausesThroughSession(bookBound = true, playing = true, serviceRunning = false))
    assertTrue(previewPausesThroughSession(bookBound = true, playing = false, serviceRunning = true))
    assertFalse(previewPausesThroughSession(bookBound = true, playing = false, serviceRunning = false))
    assertFalse(previewPausesThroughSession(bookBound = false, playing = false, serviceRunning = true))
  }

  @Test
  fun languageWithoutAPackCannotBeDownloaded() =
    runTest {
      language = BookLanguage("en", translate = true)
      packs.remove("en")
      val model = model()

      val offer = model.state.value.originalVoiceDownload!!
      assertNull(offer.packId)
      assertFalse(offer.startable)
      model.download(offer)
      assertTrue(downloads.isEmpty())
    }

  @Test
  fun downloadProgressFailureRetryAndInstall() =
    runTest {
      language = BookLanguage("en", translate = true)
      val model = model()
      val offer = model.state.value.originalVoiceDownload!!
      val key = VoicePackKey("en", "tts-piper-en")

      model.download(offer)
      assertEquals(VoicePackDownload.Running(0), model.state.value.originalVoiceDownload?.download)
      downloadStates.value = mapOf(key to VoicePackDownload.Running(40))
      runCurrent()
      assertEquals(VoicePackDownload.Running(40), model.state.value.originalVoiceDownload?.download)
      // A running download is not started twice.
      model.download(model.state.value.originalVoiceDownload!!)
      assertEquals(1, downloads.size)

      downloadStates.value = mapOf(key to VoicePackDownload.Failed)
      runCurrent()
      assertEquals(VoicePackDownload.Failed, model.state.value.originalVoiceDownload?.download)
      model.download(model.state.value.originalVoiceDownload!!)
      assertEquals(2, downloads.size)

      downloadStates.value = mapOf(key to VoicePackDownload.Running(90))
      runCurrent()
      voices["en"] = listOf(VoiceOptionSource("tts-piper-en-us-amy-medium", "amy", "Amy"))
      downloadStates.value = emptyMap()
      runCurrent()
      assertTrue(model.state.value.originalAvailable)
      assertNull(model.state.value.originalVoiceDownload)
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
      assertEquals("en", state.spokenVoiceDownload?.language)
      assertNull(state.originalVoiceDownload)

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
      assertTrue(model.state.value.previewPreparing)

      gate.complete(Unit)
      runCurrent()
      assertEquals(listOf("pause", "synthesize örnek-tr tr dfki 1.5"), calls)
      assertNotNull(player.played)
      assertTrue(model.state.value.previewing)
      assertFalse(model.state.value.previewPreparing)

      player.finish()
      assertFalse(model.state.value.previewing)
    }

  @Test
  fun previewIsNotPlayedWhileNarrationKeepsPlaying() =
    runTest {
      narrationPauses = false
      val model = model()

      model.preview()
      runCurrent()

      assertEquals(listOf("pause"), calls)
      assertNull(player.played)
      assertFalse(model.state.value.previewing)
      assertEquals(PreviewNote.NARRATION_BUSY, model.state.value.previewNote)
    }

  @Test
  fun failedSynthesisEndsThePreviewWithANote() =
    runTest {
      val model = VoiceSettingsModel("b1", ports().let { failing(it) }, backgroundScope, StandardTestDispatcher(testScheduler))
      runCurrent()

      model.preview()
      runCurrent()

      assertFalse(model.state.value.previewing)
      assertEquals(PreviewNote.FAILED, model.state.value.previewNote)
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

  @Test
  fun extraVoiceWaitsForPublicationAndIsNotOfferedForDownload() =
    runTest {
      val model = model()
      val extra = model.state.value.extraVoices.single()

      assertEquals("Antalia", extra.displayName)
      assertFalse(extra.installed)
      assertFalse(extra.startable)
      model.downloadExtra(extra)
      assertTrue(extraDownloads.isEmpty())
    }

  @Test
  fun publishedExtraVoiceDownloadsAndShowsProgress() =
    runTest {
      extraReleased = true
      val model = model()

      model.downloadExtra(model.state.value.extraVoices.single())

      assertEquals(listOf(ANTALIA_PACK), extraDownloads)
      assertEquals(VoicePackDownload.Running(0), model.state.value.extraVoices.single().download)
    }

  @Test
  fun installedExtraVoiceIsListedButTheDefaultStaysSelected() =
    runTest {
      extraInstalled = true
      voices["tr"] = voices["tr"].orEmpty() + VoiceOptionSource(ANTALIA_PACK, "antalia", "Antalia")
      val state = model().state.value

      assertEquals(listOf("dfki", "antalia"), state.voices.map { it.voiceName })
      assertEquals("dfki", state.selected?.voiceName)
      val antalia = state.voices.single { it.voiceName == "antalia" }
      assertEquals(VoiceGender.MALE, antalia.gender)
      assertEquals(R.string.voice_license_antalia, antalia.licenseRes)
      // The EMA card states no gender, so none is shown.
      assertNull(VoiceTraits.gender(ExtraVoices.EMA_PACK_ID, "ema"))
      assertEquals(R.string.voice_license_ema, VoiceTraits.licenseRes(ExtraVoices.EMA_PACK_ID))
      // Both Supertonic voices come from one pack and keep their own genders and its notice.
      assertEquals(VoiceGender.MALE, VoiceTraits.gender(ExtraVoices.SUPERTONIC_PACK_ID, "M1"))
      assertEquals(VoiceGender.FEMALE, VoiceTraits.gender(ExtraVoices.SUPERTONIC_PACK_ID, "F1"))
      assertEquals(R.string.voice_license_supertonic, VoiceTraits.licenseRes(ExtraVoices.SUPERTONIC_PACK_ID))
      assertTrue(writes.isEmpty())
    }

  @Test
  fun removingAnExtraVoiceReloadsTheList() =
    runTest {
      extraInstalled = true
      voices["tr"] = voices["tr"].orEmpty() + VoiceOptionSource(ANTALIA_PACK, "antalia", "Antalia")
      val model = model()

      model.removeExtra(model.state.value.extraVoices.single())
      runCurrent()

      assertEquals(listOf(ANTALIA_PACK), extraRemovals)
      assertEquals(listOf("dfki"), model.state.value.voices.map { it.voiceName })
      assertFalse(model.state.value.extraVoices.single().installed)
    }

  private fun failing(ports: VoiceSettingsPorts) =
    VoiceSettingsPorts(
      bookLanguage = ports.bookLanguage,
      bookVoice = ports.bookVoice,
      installedVoices = ports.installedVoices,
      hasVoice = ports.hasVoice,
      resolveVoice = ports.resolveVoice,
      setVoice = ports.setVoice,
      clearBookVoice = ports.clearBookVoice,
      setReadMode = ports.setReadMode,
      pauseNarration = ports.pauseNarration,
      synthesize = { _, _, _, _ -> throw IllegalStateException("no model") },
      previewText = ports.previewText,
      player = ports.player,
      defaultVoicePack = ports.defaultVoicePack,
      voicePackSize = ports.voicePackSize,
      languageName = ports.languageName,
      downloadVoice = ports.downloadVoice,
    )

  private companion object {
    const val DFKI_PACK = "tts-piper-tr-tr-dfki-medium"
    const val BLOCKED_PACK = "tts-piper-tr-tr-fahrettin-medium"
    const val ANTALIA_PACK = ExtraVoices.ANTALIA_PACK_ID
  }
}
