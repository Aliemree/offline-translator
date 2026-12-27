package dev.davidv.translator.library.narration.ui

import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.Feature
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.PcmAudioPlayer
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.memory.HeavyEngine
import dev.davidv.translator.library.narration.ExtraVoices
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationService
import dev.davidv.translator.library.narration.text.TurkishSpeechNormalizer
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE
import dev.davidv.translator.localizedName
import dev.davidv.translator.parseVoiceOverride
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * The voice settings sheet of book [bookId], or the app-wide one when it is null, with the voice
 * download confirmation. [onChooseLanguage] opens the book's language choice.
 */
@Composable
fun VoiceSettingsRoute(
  bookId: String?,
  onDismiss: () -> Unit,
  onChooseLanguage: () -> Unit = {},
) {
  val context = LocalContext.current
  val settings = remember(bookId) { AppVoiceSettings(context, bookId) }
  DisposableEffect(settings) { onDispose { settings.close() } }
  val model = settings.model
  val state by model.state.collectAsState()
  // The language whose voice download waits for confirmation.
  var confirming by rememberSaveable(bookId) { mutableStateOf<String?>(null) }
  // A first download asks first; a retry after a failure starts at once.
  val request: (VoiceDownloadOffer?) -> Unit = { offer ->
    when {
      offer == null || !offer.startable -> Unit
      offer.download is VoicePackDownload.Failed -> model.download(offer)
      else -> confirming = offer.language
    }
  }
  VoiceSettingsSheet(
    state = state,
    onSelect = model::select,
    onSpeed = model::setSpeed,
    onBookOnly = model::setBookOnly,
    onReadMode = model::setReadMode,
    onPreview = model::preview,
    onDownloadSourceVoice = { request(state.originalVoiceDownload) },
    onDismiss = onDismiss,
    onChooseLanguage = onChooseLanguage,
    onDownloadVoice = { request(state.spokenVoiceDownload) },
    onStopPreview = model::stopPreview,
    onDownloadExtra = model::downloadExtra,
    onRemoveExtra = model::removeExtra,
  )
  val offer = listOfNotNull(state.spokenVoiceDownload, state.originalVoiceDownload).firstOrNull { it.language == confirming }
  if (offer != null) {
    MissingVoiceDialog(
      languageName = offer.languageName,
      sizeBytes = offer.sizeBytes,
      licenseRes = offer.licenseRes,
      onDownload = {
        confirming = null
        model.download(offer)
      },
      onDismiss = { confirming = null },
    )
  }
}

/**
 * A [VoiceSettingsModel] over the application's narration, speech catalog and downloads.
 *
 * Its scope is not cancelled on [close], so a change made just before the sheet closes is still
 * stored; nothing else runs in it after [close].
 */
private class AppVoiceSettings(
  context: Context,
  bookId: String?,
) {
  private val app = context.applicationContext as TranslatorApplication
  private val remote = NarrationRemote(app)
  private val player = PcmPreviewPlayer(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  val model: VoiceSettingsModel

  init {
    app.narrationHost()
    val session = app.narration
    val catalog = { app.catalogRepository.catalog.value }
    val settingsDao = OkumaHaneDatabase.get(app).bookSettingsDao()
    val sample = app.getString(R.string.voice_preview_sample_tr)
    model =
      VoiceSettingsModel(
        bookId = bookId,
        ports =
          VoiceSettingsPorts(
            bookLanguage = { id ->
              try {
                app.bookText.bookLanguage(id)
              } catch (e: MissingPackException) {
                null
              } catch (e: PageExtractionException) {
                null
              }
            },
            bookVoice = { id ->
              val row = settingsDao.get(id)
              BookVoiceSettings(
                readMode = session.readMode(id),
                voice = parseVoiceOverride(row?.voiceName),
                speed = row?.speechSpeed,
              )
            },
            installedVoices = { language ->
              catalog().installedTtsVoices(language).flatMap { pack ->
                pack.voices.map { VoiceOptionSource(pack.packId, it.name, it.displayName) }
              } +
                ExtraVoices.installedFor(app.filesDir, LanguageCodes.primary(language)).map {
                  VoiceOptionSource(it.packId, it.voiceName, it.displayName)
                }
            },
            hasVoice = app::narrationHasVoice,
            resolveVoice = app.speechService::resolveVoice,
            setVoice = session::setVoice,
            clearBookVoice = session::clearBookVoice,
            setReadMode = session::setReadMode,
            pauseNarration = {
              // With a book bound the pause always goes through the media session, also when
              // narration is paused already: a pause after a transient focus loss still has a
              // resume pending, and only a user pause there cancels it.
              val current = session.state.value
              val throughSession =
                previewPausesThroughSession(
                  bookBound = current.bookId != null,
                  playing = current.snapshot.status in PLAYING,
                  serviceRunning = NarrationService.running,
                )
              if (throughSession && !remote.pause()) session.pause()
              withTimeoutOrNull(PAUSE_WAIT_MS) { session.state.first { it.snapshot.status !in PLAYING } } != null
            },
            synthesize = { text, language, voice, speed -> app.narrationSynth().synthesize(text, language, voice, speed) },
            previewText = { language ->
              if (LanguageCodes.primary(language) == TARGET_LANGUAGE_CODE) {
                TurkishSpeechNormalizer.normalize(sample)
              } else {
                // A voice of another language says its language's name in that language.
                catalog().languageByCode(language)?.localizedName(Locale.forLanguageTag(language)) ?: language
              }
            },
            player = player,
            defaultVoicePack = { catalog().defaultTtsPackIdForLanguage(it) },
            voicePackSize = { catalog().sizeBytesForFeature(it, Feature.TTS) },
            languageName = { code -> catalog().languageByCode(code)?.localizedName() ?: code },
            downloadVoice = { code, packId ->
              val language = catalog().languageByCode(code)
              if (language != null) app.downloadManager.enqueue(DownloadRequest.Tts(language, packId))
              language != null
            },
            changes = app.catalogRepository.catalog.drop(1).map { },
            downloads = app.downloadManager.state.map(::voicePackDownloads),
            extraVoices = { language ->
              ExtraVoices.ALL.filter { it.language == LanguageCodes.primary(language) }.map {
                ExtraVoiceOffer(
                  language = language,
                  packId = it.packId,
                  displayName = it.displayName,
                  sizeBytes = it.sizeBytes,
                  installed = ExtraVoices.installed(app.filesDir, it),
                  released = ExtraVoices.released(it),
                )
              }
            },
            downloadExtraVoice = { packId ->
              app.downloadManager.enqueue(DownloadRequest.ExtraVoice(packId))
              true
            },
            removeExtraVoice = { packId ->
              withContext(Dispatchers.IO) {
                ExtraVoices.byPack(packId)?.let { voice ->
                  // The graphs leave memory first, so no synthesis reads files being removed.
                  app.engineGovernor.releaseIfIdle(HeavyEngine.SPEECH)
                  ExtraVoices.delete(app.filesDir, voice)
                  // The global choice of the removed voice goes back to the default, so installing
                  // the voice again does not make it the voice of every book.
                  app.settingsManager.update { settings ->
                    val language = voice.language
                    val stored = parseVoiceOverride(settings.ttsVoiceOverrides[language])
                    if (stored?.packId == voice.packId) settings.copy(ttsVoiceOverrides = settings.ttsVoiceOverrides - language) else settings
                  }
                }
              }
            },
          ),
        scope = scope,
      )
  }

  fun close() {
    model.close()
    player.release()
    remote.release()
  }

  private companion object {
    val PLAYING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

    // Narration pauses within one engine poll; the preview does not wait longer than this for it.
    const val PAUSE_WAIT_MS = 2_000L
  }
}

/** The voice pack downloads among [all] downloads; a queued download counts as running at 0 %. */
internal fun voicePackDownloads(all: Map<DownloadId, DownloadStatus>): Map<VoicePackKey, VoicePackDownload> {
  val result = HashMap<VoicePackKey, VoicePackDownload>()
  for ((id, status) in all) {
    val key =
      when (id) {
        is DownloadId.Tts -> VoicePackKey(id.language.code, id.packId)
        is DownloadId.ExtraVoice -> ExtraVoices.byPack(id.packId)?.let { VoicePackKey(it.language, it.packId) } ?: continue
        else -> continue
      }
    result[key] =
      when (status) {
        DownloadStatus.Queued -> VoicePackDownload.Running(0)
        is DownloadStatus.Running -> VoicePackDownload.Running((status.fraction * FULL_PERCENT).toInt())
        is DownloadStatus.Failed -> VoicePackDownload.Failed
      }
  }
  return result
}

private const val FULL_PERCENT = 100

/** Plays previews with the app's [PcmAudioPlayer], one player per preview. */
private class PcmPreviewPlayer(
  private val audioManager: AudioManager,
) : VoicePreviewPlayer {
  private var current: PcmAudioPlayer? = null

  override fun play(
    audio: List<PcmAudio>,
    onFinished: () -> Unit,
  ) {
    stop()
    val player = PcmAudioPlayer(audioManager) { playing -> if (!playing) onFinished() }
    current = player
    player.play(audio.asFlow(), onError = { onFinished() })
  }

  override fun stop() {
    current?.release()
    current = null
  }

  fun release() = stop()
}
