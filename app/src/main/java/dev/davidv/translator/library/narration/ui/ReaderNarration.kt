package dev.davidv.translator.library.narration.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.Feature
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.media.NarrationRemote
import dev.davidv.translator.localizedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** A voice pack the reader can offer for [language]: pack [packId] of [sizeBytes] under [licenseRes]. */
data class ReaderVoiceOffer(
  val language: String,
  val languageName: String,
  val packId: String,
  val sizeBytes: Long,
  val licenseRes: Int?,
)

/**
 * The application's narration as the reader uses it. Starting, pausing, page moves and the sleep
 * timer go through the media session ([NarrationRemote]), so the service starts and its
 * notification shows; every such call returns whether the session accepted it. Sentence moves go
 * to the session directly: they only act on narration that is already bound.
 */
class ReaderNarration(
  context: Context,
) {
  private val app = context.applicationContext as TranslatorApplication
  private val remote = NarrationRemote(app)
  private val prefs = NarrationPreferences(app)

  // The host call initializes the application services the session needs.
  private val session =
    run {
      app.narrationHost()
      app.narration
    }

  val state: StateFlow<NarrationUiState> = session.state

  /** Whether the reader turns pages with narration; stored on the device. */
  var autoPageTurn: Boolean
    get() = prefs.autoPageTurn
    set(value) {
      prefs.autoPageTurn = value
    }

  suspend fun start(
    bookId: String,
    at: NarrationStart?,
  ): Boolean = remote.start(bookId, at)

  suspend fun pause(): Boolean = remote.pause()

  fun nextSentence() = session.nextSentence()

  fun previousSentence() = session.previousSentence()

  suspend fun nextPage(): Boolean = remote.nextPage()

  suspend fun previousPage(): Boolean = remote.previousPage()

  suspend fun sleep(choice: SleepChoice?): Boolean = remote.sleep(choice)

  suspend fun setReadMode(
    bookId: String,
    mode: ReadMode,
  ) = session.setReadMode(bookId, mode)

  /** The default voice pack of [language], or null when the catalog has none. */
  fun voiceOffer(language: String): ReaderVoiceOffer? {
    val catalog = app.catalogRepository.catalog.value
    val packId = catalog.defaultTtsPackIdForLanguage(language) ?: return null
    return ReaderVoiceOffer(
      language = language,
      languageName = voiceLanguageName(language),
      packId = packId,
      sizeBytes = catalog.sizeBytesForFeature(language, Feature.TTS),
      licenseRes = VoiceTraits.licenseRes(packId),
    )
  }

  /** The name of language [code] in the app's language, or the code when the catalog does not know it. */
  fun voiceLanguageName(code: String): String = app.catalogRepository.catalog.value.languageByCode(code)?.localizedName() ?: code

  /** Queues the download of [offer]; false when the catalog does not know its language. */
  fun download(offer: ReaderVoiceOffer): Boolean {
    val language = app.catalogRepository.catalog.value.languageByCode(offer.language) ?: return false
    app.downloadManager.enqueue(DownloadRequest.Tts(language, offer.packId))
    return true
  }

  /** Returns once a voice for [language] is installed. */
  suspend fun awaitVoice(language: String) {
    app.catalogRepository.catalog
      .map { app.narrationHasVoice(language) }
      .flowOn(Dispatchers.IO)
      .first { it }
  }

  fun release() = remote.release()
}

/** The reader's narration for this composition; its session connection is released when it leaves. */
@Composable
fun rememberReaderNarration(): ReaderNarration {
  val context = LocalContext.current
  val narration = remember { ReaderNarration(context) }
  DisposableEffect(narration) { onDispose { narration.release() } }
  return narration
}
