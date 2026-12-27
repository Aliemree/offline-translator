package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.narration.NarrationSourceResolver
import dev.davidv.translator.library.narration.NarrationVoice
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.ottoman.OtaLayer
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
  /** Language the voice speaks, such as "tr"; blank when unknown. */
  val languageCode: String = "",
)

/** A book's own narration choices: its read mode, and its voice and speed when it has its own. */
data class BookVoiceSettings(
  val readMode: ReadMode,
  val voice: VoiceOverride?,
  val speed: Float?,
)

/** One voice pack download in the download manager. */
data class VoicePackKey(
  val language: String,
  val packId: String,
)

/** Where a voice pack download stands; a finished download has no state. */
sealed interface VoicePackDownload {
  /** Queued or downloading, [percent] from 0 to 100. */
  data class Running(
    val percent: Int,
  ) : VoicePackDownload

  data object Failed : VoicePackDownload
}

/**
 * The voice pack that would give [language] a voice. [packId] is null when the catalog offers no
 * pack for the language, so nothing can be downloaded. [download] is the state of its download.
 */
data class VoiceDownloadOffer(
  val language: String,
  val languageName: String,
  val packId: String?,
  val sizeBytes: Long,
  val licenseRes: Int?,
  val download: VoicePackDownload? = null,
) {
  /** True when a tap can start (or retry) the download. */
  val startable: Boolean get() = packId != null && download !is VoicePackDownload.Running
}

/**
 * An extra voice of the spoken language ([dev.davidv.translator.library.narration.ExtraVoices]):
 * installed, offered for download once [released], or waiting for publication. [download] is the
 * state of its download.
 */
data class ExtraVoiceOffer(
  val language: String,
  val packId: String,
  val displayName: String,
  val sizeBytes: Long,
  val installed: Boolean,
  val released: Boolean,
  val download: VoicePackDownload? = null,
) {
  /** True when a tap can start (or retry) the download. */
  val startable: Boolean get() = released && !installed && download !is VoicePackDownload.Running
}

/** Why a preview ended without being heard. */
enum class PreviewNote {
  /** Narration did not pause in time, so the preview was not played over it. */
  NARRATION_BUSY,

  /** Synthesis or playback failed. */
  FAILED,
}

/**
 * What the voice settings sheet shows. [bookId] is null in the app-wide settings, where every
 * change is global and Turkish voices are listed. [readMode] is null for a Turkish book and in the
 * app-wide settings, where there is no choice of source. [originalAvailable] is true when a voice
 * of the book's own language ([sourceLanguage]) is installed; [translationAvailable] is false for
 * a book the user keeps untranslated. [languageUnknown] means the book's language must be chosen
 * before anything else; [loading] holds until the first load ends.
 *
 * [spokenVoiceDownload] is the voice pack of the language narration speaks in the current read
 * mode, when it has no voice; [originalVoiceDownload] is the voice pack of a foreign book's own
 * language, when it has none. [previewing] covers preparation and playback of a preview;
 * [previewPreparing] only the time before its audio starts.
 *
 * [ottoman] is true for a book in Ottoman Turkish: its two read modes are its present-day layer
 * ([ReadMode.TRANSLATION]) and its Latin-letter layer ([ReadMode.ORIGINAL]), both read by the
 * Turkish voice, so each is available whenever a Turkish voice is installed.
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
  val spokenVoiceDownload: VoiceDownloadOffer? = null,
  val originalVoiceDownload: VoiceDownloadOffer? = null,
  val previewPreparing: Boolean = false,
  val previewNote: PreviewNote? = null,
  val loading: Boolean = false,
  val ottoman: Boolean = false,
  val extraVoices: List<ExtraVoiceOffer> = emptyList(),
)

/**
 * Whether a preview pauses narration through the media session first. That pause cancels a
 * resume left pending by a transient focus loss, which can exist only while narration plays or
 * the narration service runs. Otherwise nothing is paused, so a stopped service is not started
 * and a dismissed notification does not come back.
 */
fun previewPausesThroughSession(
  bookBound: Boolean,
  playing: Boolean,
  serviceRunning: Boolean,
): Boolean = bookBound && (playing || serviceRunning)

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
 * installed packs change, and [downloads] holds the voice pack downloads in progress or failed.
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
  /** Removes the book's own voice and speed, so it follows the global choice again. */
  val clearBookVoice: suspend (bookId: String) -> Unit,
  val setReadMode: suspend (bookId: String, mode: ReadMode) -> Unit,
  /**
   * Pauses narration the way a user pause does, so no resume stays pending, and returns true
   * once it no longer plays; false when it still plays after a while.
   */
  val pauseNarration: suspend () -> Boolean,
  val synthesize: suspend (text: String, language: String, voice: NarrationVoice, speed: Float) -> List<PcmAudio>,
  /** The spoken preview text for a voice of [language]. */
  val previewText: (language: String) -> String,
  val player: VoicePreviewPlayer,
  val defaultVoicePack: (language: String) -> String?,
  val voicePackSize: (language: String) -> Long,
  val languageName: (language: String) -> String,
  /** Enqueues the download of [packId]; false when it could not be enqueued. */
  val downloadVoice: (language: String, packId: String) -> Boolean,
  val changes: Flow<Unit> = emptyFlow(),
  val downloads: Flow<Map<VoicePackKey, VoicePackDownload>> = emptyFlow(),
  /** The extra voices of [language], installed or not; they are not in the speech catalog. */
  val extraVoices: (language: String) -> List<ExtraVoiceOffer> = { emptyList() },
  /** Enqueues the download of extra voice [packId]; false when it could not be enqueued. */
  val downloadExtraVoice: (packId: String) -> Boolean = { false },
  /** Removes the installed pack of extra voice [packId]. */
  val removeExtraVoice: suspend (packId: String) -> Unit = {},
)

/**
 * The narration voice settings of book [bookId], or the app-wide ones when it is null.
 *
 * The voice list holds the installed voices of the language narration speaks for the book (the
 * book's own language, or Turkish when it is translated), leaving out voices that are never
 * offered ([VoiceTraits.offered]). Every voice or speed change is stored at once: for the book
 * when "only for this book" is on, else globally, which every book without its own choice
 * follows. Turning "only for this book" off removes the book's own choice and leaves the global
 * one as it is. Speeds are clamped to 0.5–2.0 and rounded to a tenth.
 *
 * A preview first pauses narration and plays only once narration has paused, so the two are
 * never heard together and narration is not resumed when the preview gives the audio back.
 *
 * Methods are called on the main thread, and [scope] runs there too; the preview fields are
 * read and written only there.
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

  // The voice pack downloads last reported; read and written on the main thread.
  private var downloads: Map<VoicePackKey, VoicePackDownload> = emptyMap()

  // The original's voice was downloaded from "Read original"; once it is installed the original is read.
  @Volatile private var originalWanted = false

  // Main thread only. Identifies the current preview, so a late end of an earlier one, which the
  // player reports on the main thread, leaves the state alone.
  private var previewJob: Job? = null
  private var previewToken = 0

  // Loads the settings, then follows catalog changes and downloads until [close].
  private val watcher =
    scope.launch {
      lock.withLock { load() }
      launch { ports.changes.collect { lock.withLock { load() } } }
      launch { ports.downloads.collect(::onDownloads) }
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

  /**
   * On: the shown voice and speed become the book's own. Off: the book's own choice is removed
   * and the book follows the global voice and speed again; the global choice is not changed.
   */
  fun setBookOnly(value: Boolean) {
    val id = bookId ?: return
    val current = mutableState.value
    if (current.selected == null || value == current.bookOnly) return
    mutableState.value = current.copy(bookOnly = value)
    if (value) {
      store()
    } else {
      scope.launch {
        lock.withLock {
          ports.clearBookVoice(id)
          load()
        }
      }
    }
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

  /**
   * Starts (or retries) the download of [offer], one of the two offers in the state; an offer
   * without a pack or already downloading is ignored. Nothing is downloaded without this call.
   */
  fun download(offer: VoiceDownloadOffer) {
    val current = mutableState.value
    if (offer.language != current.spokenVoiceDownload?.language && offer.language != current.originalVoiceDownload?.language) return
    val live = listOfNotNull(current.spokenVoiceDownload, current.originalVoiceDownload).first { it.language == offer.language }
    val packId = live.packId ?: return
    if (!live.startable) return
    if (offer.language == current.originalVoiceDownload?.language) originalWanted = true
    // Shown as running only once the download manager took it; otherwise as failed, with a retry.
    val started = ports.downloadVoice(live.language, packId)
    val shown = if (started) VoicePackDownload.Running(0) else VoicePackDownload.Failed
    downloads = downloads + (VoicePackKey(live.language, packId) to shown)
    mutableState.value = withDownloads(mutableState.value)
  }

  /** Starts (or retries) the download of the extra voice [offer]; an offer that cannot start is ignored. */
  fun downloadExtra(offer: ExtraVoiceOffer) {
    val live = mutableState.value.extraVoices.firstOrNull { it.packId == offer.packId } ?: return
    if (!live.startable) return
    val started = ports.downloadExtraVoice(live.packId)
    val shown = if (started) VoicePackDownload.Running(0) else VoicePackDownload.Failed
    downloads = downloads + (VoicePackKey(live.language, live.packId) to shown)
    mutableState.value = withDownloads(mutableState.value)
  }

  /**
   * Removes the installed extra voice [offer]. When it was the chosen voice, narration falls back to
   * the language's default voice, since only installed voices are used.
   */
  fun removeExtra(offer: ExtraVoiceOffer) {
    if (mutableState.value.extraVoices.none { it.packId == offer.packId && it.installed }) return
    scope.launch {
      lock.withLock {
        ports.removeExtraVoice(offer.packId)
        load()
      }
    }
  }

  fun preview() {
    val current = mutableState.value
    val option = current.selected ?: return
    val language = voiceLanguage ?: return
    if (current.previewing) stopPreview()
    val token = ++previewToken
    mutableState.value = mutableState.value.copy(previewing = true, previewPreparing = true, previewNote = null)
    previewJob =
      scope.launch {
        try {
          if (!ports.pauseNarration()) {
            endPreview(token, PreviewNote.NARRATION_BUSY)
            return@launch
          }
          val audio =
            ports.synthesize(ports.previewText(language), language, NarrationVoice(option.packId, option.voiceName), current.speed)
          if (audio.isEmpty()) {
            endPreview(token, PreviewNote.FAILED)
            return@launch
          }
          if (token != previewToken) return@launch
          mutableState.value = mutableState.value.copy(previewPreparing = false)
          ports.player.play(audio) { endPreview(token, null) }
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          // A failed preview only ends with a note; narration and the voice choice are unaffected.
          endPreview(token, PreviewNote.FAILED)
        }
      }
  }

  fun stopPreview() {
    previewJob?.cancel()
    previewJob = null
    ports.player.stop()
    previewToken++
    mutableState.value = mutableState.value.copy(previewing = false, previewPreparing = false)
  }

  /**
   * Stops the preview and stops following catalog changes and downloads. Changes already made
   * are still stored, so closing the sheet right after a change keeps it.
   */
  fun close() {
    watcher.cancel()
    stopPreview()
  }

  private fun endPreview(
    token: Int,
    note: PreviewNote?,
  ) {
    if (token == previewToken) {
      mutableState.value = mutableState.value.copy(previewing = false, previewPreparing = false, previewNote = note)
    }
  }

  /** Shows download progress; a download that left the manager without failing was installed, so the settings reload. */
  private suspend fun onDownloads(next: Map<VoicePackKey, VoicePackDownload>) {
    val finished = downloads.any { (key, state) -> state !is VoicePackDownload.Failed && key !in next }
    downloads = next
    mutableState.value = withDownloads(mutableState.value)
    if (finished) lock.withLock { load() }
  }

  private fun withDownloads(state: VoiceSheetState): VoiceSheetState =
    state.copy(
      spokenVoiceDownload = state.spokenVoiceDownload?.let(::withDownload),
      originalVoiceDownload = state.originalVoiceDownload?.let(::withDownload),
      extraVoices = state.extraVoices.map { it.copy(download = downloads[VoicePackKey(it.language, it.packId)]) },
    )

  private fun withDownload(offer: VoiceDownloadOffer): VoiceDownloadOffer =
    offer.copy(download = offer.packId?.let { downloads[VoicePackKey(offer.language, it)] })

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
          spokenVoiceDownload = null,
          originalVoiceDownload = null,
          extraVoices = emptyList(),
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
            spoken,
          )
        }
    val ottoman = source.otaLayer != null
    val originalAvailable =
      when {
        ottoman -> voices.isNotEmpty()
        else -> foreign && withContext(catalogDispatcher) { ports.hasVoice(source.bookLanguage) }
      }
    if (originalWanted && originalAvailable && bookId != null && foreign && !ottoman && source.translate) {
      // The voice asked for with "Read original" has arrived: the choice it was for takes effect.
      originalWanted = false
      ports.setReadMode(bookId, ReadMode.ORIGINAL)
      load()
      return
    }
    val ownVoice = book?.voice?.takeIf { own -> voices.any { it.matches(own.packId, own.voiceName) } }
    val resolved = ports.resolveVoice(spoken, ownVoice, book?.speed)
    val selected = voices.firstOrNull { it.matches(resolved.packId, resolved.voiceName) } ?: voices.firstOrNull()
    val spokenOffer = if (voices.isEmpty()) offer(spoken) else null
    val extras = withContext(catalogDispatcher) { ports.extraVoices(spoken) }
    // While the original is read, its missing voice is the spoken voice, offered once.
    val originalOffer = if (foreign && !ottoman && !originalAvailable && spoken != source.bookLanguage) offer(source.bookLanguage) else null
    voiceLanguage = spoken
    mutableState.value =
      withDownloads(
        mutableState.value.copy(
          voices = voices,
          selected = selected,
          speed = quantizePlaybackSpeed(resolved.speed),
          bookOnly = bookId != null && (ownVoice != null || book?.speed != null),
          readMode =
            when {
              ottoman -> if (source.otaLayer == OtaLayer.LATN) ReadMode.ORIGINAL else ReadMode.TRANSLATION
              foreign -> if (source.translate) ReadMode.TRANSLATION else ReadMode.ORIGINAL
              else -> null
            },
          originalAvailable = originalAvailable,
          sourceLanguage = if (foreign) source.bookLanguage else null,
          translationAvailable = !foreign || ottoman || language.translate,
          ottoman = ottoman,
          languageUnknown = false,
          spokenVoiceDownload = spokenOffer,
          originalVoiceDownload = originalOffer,
          extraVoices = extras,
          loading = false,
        ),
      )
  }

  private suspend fun offer(language: String): VoiceDownloadOffer =
    withContext(catalogDispatcher) {
      val packId = ports.defaultVoicePack(language)
      VoiceDownloadOffer(
        language = language,
        languageName = ports.languageName(language),
        packId = packId,
        sizeBytes = if (packId != null) ports.voicePackSize(language) else 0L,
        licenseRes = packId?.let(VoiceTraits::licenseRes),
      )
    }

  private fun VoiceOptionUi.matches(
    packId: String?,
    voiceName: String?,
  ): Boolean = voiceName == this.voiceName && (packId == null || packId == this.packId)
}
