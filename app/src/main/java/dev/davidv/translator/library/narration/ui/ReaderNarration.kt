package dev.davidv.translator.library.narration.ui

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.Feature
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.library.narration.media.NarrationRequestResult
import dev.davidv.translator.library.narration.resumePoint
import dev.davidv.translator.library.reader.ReaderNarrationPorts
import dev.davidv.translator.library.reader.ReaderVoiceOffer
import dev.davidv.translator.localizedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The application's narration as the reader uses it. Every request that moves or starts
 * narration goes through the media session ([NarrationRemote]), so the service starts, audio
 * focus is taken and the notification shows. Voice packs come from the catalog and download
 * through the app's download manager.
 */
class ReaderNarration(
  private val app: TranslatorApplication,
) : ReaderNarrationPorts {
  private val remote = NarrationRemote(app)
  private val prefs = NarrationPreferences(app)

  // The host call initializes the application services the session needs.
  private val session =
    run {
      app.narrationHost()
      app.narration
    }

  override val state: StateFlow<NarrationUiState> = session.state

  override var autoPageTurn: Boolean
    get() = prefs.autoPageTurn
    set(value) {
      prefs.autoPageTurn = value
    }

  override var exitChoice: NarrationExitChoice
    get() = prefs.exitChoice
    set(value) {
      prefs.exitChoice = value
    }

  override suspend fun start(
    bookId: String,
    at: NarrationStart?,
  ): NarrationRequestResult = remote.start(bookId, at)

  override suspend fun pause(): Boolean = remote.pause()

  override suspend fun savedStart(bookId: String): NarrationStart = resumePoint(app.library.position(bookId))

  override suspend fun previousSentence(): Boolean = remote.previousSentence()

  override suspend fun nextSentence(): Boolean = remote.nextSentence()

  override suspend fun previousPage(): Boolean = remote.previousPage()

  override suspend fun nextPage(): Boolean = remote.nextPage()

  override suspend fun sleep(choice: SleepChoice?): Boolean = remote.sleep(choice)

  override suspend fun setReadMode(
    bookId: String,
    mode: ReadMode,
  ) = session.setReadMode(bookId, mode)

  // The catalog lookups call into native code, so they run off the main thread.
  override suspend fun voiceOffer(language: String): ReaderVoiceOffer? =
    withContext(Dispatchers.IO) {
      val catalog = app.catalogRepository.catalog.value
      val packId = catalog.defaultTtsPackIdForLanguage(language) ?: return@withContext null
      ReaderVoiceOffer(
        language = language,
        languageName = catalog.languageByCode(language)?.localizedName() ?: language,
        packId = packId,
        sizeBytes = catalog.sizeBytesForFeature(language, Feature.TTS),
        licenseRes = VoiceTraits.licenseRes(packId),
      )
    }

  override suspend fun voiceLanguageName(language: String): String =
    app.catalogRepository.catalog.value
      .languageByCode(language)
      ?.localizedName() ?: language

  override fun download(offer: ReaderVoiceOffer): Boolean {
    val language = app.catalogRepository.catalog.value.languageByCode(offer.language) ?: return false
    app.downloadManager.enqueue(DownloadRequest.Tts(language, offer.packId))
    return true
  }

  override fun downloads(offer: ReaderVoiceOffer): Flow<VoicePackDownload?> =
    app.downloadManager.state
      .map { voicePackDownloads(it)[VoicePackKey(offer.language, offer.packId)] }
      .distinctUntilChanged()

  override suspend fun hasVoice(language: String): Boolean = withContext(Dispatchers.IO) { app.narrationHasVoice(language) }

  override val voiceChanges: Flow<Unit> = app.catalogRepository.catalog.drop(1).map { }

  fun release() = remote.release()
}

/** Keeps one [ReaderNarration] across configuration changes and disconnects it when the screen goes. */
private class ReaderNarrationHolder(
  application: Application,
) : ViewModel() {
  val narration = ReaderNarration(application as TranslatorApplication)

  override fun onCleared() {
    narration.release()
  }
}

/** The reader's narration, kept across rotation by the screen's view model store. */
@Composable
fun rememberReaderNarration(): ReaderNarrationPorts {
  val application = LocalContext.current.applicationContext as Application
  return viewModel(key = "reader-narration") { ReaderNarrationHolder(application) }.narration
}
