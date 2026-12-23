package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.narration.NarrationSourceResolver
import dev.davidv.translator.library.narration.NarrationVoice
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.translate.BookLanguage
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE
import dev.davidv.translator.quantizePlaybackSpeed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** An installed voice as the speech catalog lists it. */
data class VoiceOptionSource(
  val packId: String,
  val voiceName: String,
  val displayName: String,
)

data class VoiceOptionUi(
  val packId: String,
  val voiceName: String,
  val displayName: String,
  val gender: VoiceGender?,
  val licenseRes: Int?,
)

/** A book's own narration choices: its read mode, and its voice and speed when it has its own. */
data class BookVoiceSettings(
  val readMode: ReadMode,
  val voice: VoiceOverride?,
  val speed: Float?,
)

/** The voice pack [packId] for [language] that the user can download, [sizeBytes] in size. */
data class VoiceDownloadOffer(
  val language: String,
  val languageName: String,
  val packId: String,
  val sizeBytes: Long,
  val licenseRes: Int?,
)

/**
 * What the voice settings sheet shows. [bookId] is null in the app-wide settings, where every
 * change is global and Turkish voices are listed. [readMode] is null for a Turkish book and in the
 * app-wide settings, where there is no choice of source. [originalAvailable] is true when a voice
 * of the book's own language ([sourceLanguage]) is installed; [translationAvailable] is false for
 * a book the user keeps untranslated. [languageUnknown] means the book's language must be chosen
 * before anything else. [missingVoice] is the voice pack that would make the missing reading
 * possible, when the catalog has one.
 */
data class VoiceSheetState(
  val bookId: String?,
  val voices: List<VoiceOptionUi>,
  val selected: VoiceOptionUi?,
  val speed: Float,
  val bookOnly: Boolean,
  val readMode: ReadMode?,
  val originalAvailable: Boolean,
  val sourceLanguage: String?,
  val previewing: Boolean,
  val translationAvailable: Boolean = true,
  val languageUnknown: Boolean = false,
  val missingVoice: VoiceDownloadOffer? = null,
  val loading: Boolean = false,
)

/** Plays a voice preview; one preview at a time. */
interface VoicePreviewPlayer {
  /** Plays [audio] in order, replacing any preview; [onFinished] runs once when it ends, fails or is stopped. */
  fun play(
    audio: List<PcmAudio>,
    onFinished: () -> Unit,
  )

  fun stop()
}

/**
 * What the voice settings read and change, as functions so the model runs without the native
 * catalog or the speech service. The catalog functions ([installedVoices], [hasVoice],
 * [defaultVoicePack], [voicePackSize], [languageName]) may block; [changes] emits after the
 * installed packs change.
 */
class VoiceSettingsPorts(
  /** The book's language, or null when it is not known or cannot be read. */
  val bookLanguage: suspend (bookId: String) -> BookLanguage?,
  val bookVoice: suspend (bookId: String) -> BookVoiceSettings,
  val installedVoices: (language: String) -> List<VoiceOptionSource>,
  val hasVoice: (language: String) -> Boolean,
  val resolveVoice: suspend (language: String, override: VoiceOverride?, speed: Float?) -> ResolvedVoice,
  /** Stores a voice for [language]: for [bookId] only when bookOnly, else globally. */
  val setVoice: suspend (bookId: String?, language: String, voice: VoiceOverride?, speed: Float, bookOnly: Boolean) -> Unit,
  val setReadMode: suspend (bookId: String, mode: ReadMode) -> Unit,
  /** Pauses narration as a user pause does, and returns once it no longer plays. */
  val pauseNarration: suspend () -> Unit,
  val synthesize: suspend (text: String, language: String, voice: NarrationVoice, speed: Float) -> List<PcmAudio>,
  /** The spoken preview text for a voice of [language]. */
  val previewText: (language: String) -> String,
  val player: VoicePreviewPlayer,
  val defaultVoicePack: (language: String) -> String?,
  val voicePackSize: (language: String) -> Long,
  val languageName: (language: String) -> String,
  val downloadVoice: (language: String, packId: String) -> Unit,
  val changes: Flow<Unit> = emptyFlow(),
)

/**
 * The narration voice settings of book [bookId], or the app-wide ones when it is null.
 *
 * The voice list holds the installed voices of the language narration speaks for the book (the
 * book's own language, or Turkish when it is translated), leaving out voices that are never
 * offered ([VoiceTraits.offered]). Every voice or speed change is stored at once: for the book
 * when "only for this book" is on, else globally, which every book without its own choice
 * follows. Speeds are clamped to 0.5–2.0 and rounded to a tenth.
 *
 * A preview first pauses narration and waits until it has paused, so narration is not resumed
 * when the preview gives the audio back; it then synthesizes [VoiceSettingsPorts.previewText]
 * with the selected voice and speed.
 */
class VoiceSettingsModel(
  private val bookId: String?,
  private val ports: VoiceSettingsPorts,
  private val scope: CoroutineScope,
  private val catalogDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  private val mutableState =
    MutableStateFlow(
      VoiceSheetState(
        bookId = bookId,
        voices = emptyList(),
        selected = null,
        speed = 1f,
        bookOnly = false,
        readMode = null,
        originalAvailable = false,
        sourceLanguage = null,
        previewing = false,
        loading = true,
      ),
    )
  val state: StateFlow<VoiceSheetState> = mutableState.asStateFlow()

  // Loads and writes run one at a time, so a write never interleaves with a reload.
  private val lock = Mutex()

  // The language the listed voices speak; null until loaded or while the book language is unknown.
  @Volatile private var voiceLanguage: String? = null

  private var previewJob: Job? = null

  // Identifies the current preview, so a late end of an earlier one leaves the state alone.
  private var previewToken = 0

  // Loads the settings, then reloads them after every catalog change until [close].
  private val watcher =
    scope.launch {
      lock.withLock { load() }
      ports.changes.collect { lock.withLock { load() } }
    }

  fun select(option: VoiceOptionUi) {
    if (option == mutableState.value.selected || option !in mutableState.value.voices) return
    mutableState.value = mutableState.value.copy(selected = option)
    store()
  }

  fun setSpeed(speed: Float) {
    val rounded = quantizePlaybackSpeed(speed)
    val current = mutableState.value
    if (current.selected == null || rounded == current.speed) return
    mutableState.value = current.copy(speed = rounded)
    store()
  }

  /** Makes the shown voice and speed the book's own, or, when [value] is false, the global choice. */
  fun setBookOnly(value: Boolean) {
    val current = mutableState.value
    if (bookId == null || current.selected == null || value == current.bookOnly) return
    mutableState.value = current.copy(bookOnly = value)
    store()
  }

  /** Reads the book in [mode]; a source without a voice or not allowed for the book is ignored. */
  fun setReadMode(mode: ReadMode) {
    val id = bookId ?: return
    val current = mutableState.value
    val allowed =
      when (mode) {
        ReadMode.TRANSLATION -> current.translationAvailable
        ReadMode.ORIGINAL -> current.originalAvailable
      }
    if (current.readMode == null || current.readMode == mode || !allowed) return
    scope.launch {
      lock.withLock {
        ports.setReadMode(id, mode)
        load()
      }
    }
  }

  /** Starts the download of [VoiceSheetState.missingVoice]; nothing is downloaded without this call. */
  fun downloadMissingVoice() {
    val offer = mutableState.value.missingVoice ?: return
    ports.downloadVoice(offer.language, offer.packId)
  }

  fun preview() {
    val current = mutableState.value
    val option = current.selected ?: return
    val language = voiceLanguage ?: return
    if (current.previewing) stopPreview()
    val token = ++previewToken
    mutableState.value = current.copy(previewing = true)
    previewJob =
      scope.launch {
        try {
          ports.pauseNarration()
          val audio =
            ports.synthesize(ports.previewText(language), language, NarrationVoice(option.packId, option.voiceName), current.speed)
          if (audio.isEmpty()) {
            endPreview(token)
          } else {
            ports.player.play(audio) { endPreview(token) }
          }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // A failed preview only ends; the voice stays selectable and narration is unaffected.
          endPreview(token)
        }
      }
  }

  fun stopPreview() {
    previewJob?.cancel()
    previewJob = null
    ports.player.stop()
    previewToken++
    mutableState.value = mutableState.value.copy(previewing = false)
  }

  /**
   * Stops the preview and stops following catalog changes. Changes already made are still stored,
   * so closing the sheet right after a change keeps it.
   */
  fun close() {
    watcher.cancel()
    stopPreview()
  }

  private fun endPreview(token: Int) {
    if (token == previewToken) mutableState.value = mutableState.value.copy(previewing = false)
  }

  /** Stores the shown voice and speed; the newest state is written when several changes queue up. */
  private fun store() {
    scope.launch {
      lock.withLock {
        val language = voiceLanguage ?: return@withLock
        val current = mutableState.value
        val option = current.selected ?: return@withLock
        ports.setVoice(bookId, language, VoiceOverride(option.packId, option.voiceName), current.speed, bookId != null && current.bookOnly)
      }
    }
  }

  private suspend fun load() {
    val book = bookId?.let { ports.bookVoice(it) }
    val language = if (bookId == null) BookLanguage(TARGET_LANGUAGE_CODE, translate = false) else ports.bookLanguage(bookId)
    val source = language?.let { NarrationSourceResolver.resolve(it, book?.readMode ?: ReadMode.TRANSLATION) }
    if (language == null || source == null) {
      voiceLanguage = null
      mutableState.value =
        mutableState.value.copy(
          voices = emptyList(),
          selected = null,
          readMode = null,
          originalAvailable = false,
          sourceLanguage = null,
          languageUnknown = true,
          missingVoice = null,
          loading = false,
        )
      return
    }
    val spoken = source.voiceLanguage
    val foreign = LanguageCodes.primary(source.bookLanguage) != TARGET_LANGUAGE_CODE
    val voices =
      withContext(catalogDispatcher) { ports.installedVoices(spoken) }
        .filter { VoiceTraits.offered(it.packId, it.voiceName) }
        .map {
          VoiceOptionUi(
            it.packId,
            it.voiceName,
            it.displayName,
            VoiceTraits.gender(it.packId, it.voiceName),
            VoiceTraits.licenseRes(it.packId),
          )
        }
    val originalAvailable = foreign && withContext(catalogDispatcher) { ports.hasVoice(source.bookLanguage) }
    val ownVoice = book?.voice?.takeIf { own -> voices.any { it.matches(own.packId, own.voiceName) } }
    val resolved = ports.resolveVoice(spoken, ownVoice, book?.speed)
    val selected = voices.firstOrNull { it.matches(resolved.packId, resolved.voiceName) } ?: voices.firstOrNull()
    val missing =
      when {
        voices.isEmpty() -> spoken
        foreign && !originalAvailable -> source.bookLanguage
        else -> null
      }
    voiceLanguage = spoken
    mutableState.value =
      mutableState.value.copy(
        voices = voices,
        selected = selected,
        speed = quantizePlaybackSpeed(resolved.speed),
        bookOnly = bookId != null && (ownVoice != null || book?.speed != null),
        readMode = if (foreign) (if (source.translate) ReadMode.TRANSLATION else ReadMode.ORIGINAL) else null,
        originalAvailable = originalAvailable,
        sourceLanguage = if (foreign) source.bookLanguage else null,
        translationAvailable = !foreign || language.translate,
        languageUnknown = false,
        missingVoice = missing?.let { offer(it) },
        loading = false,
      )
  }

  private suspend fun offer(language: String): VoiceDownloadOffer? =
    withContext(catalogDispatcher) {
      val packId = ports.defaultVoicePack(language) ?: return@withContext null
      VoiceDownloadOffer(language, ports.languageName(language), packId, ports.voicePackSize(language), VoiceTraits.licenseRes(packId))
    }

  private fun VoiceOptionUi.matches(
    packId: String?,
    voiceName: String?,
  ): Boolean = voiceName == this.voiceName && (packId == null || packId == this.packId)
}
