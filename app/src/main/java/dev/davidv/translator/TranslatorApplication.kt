/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.os.UserManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.core.os.ConfigurationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.sun.jna.Native
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.LastExit
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.OpenGuard
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.memory.EngineBudget
import dev.davidv.translator.library.memory.EngineMemoryGovernor
import dev.davidv.translator.library.memory.EngineReleaser
import dev.davidv.translator.library.memory.GovernedBookEngine
import dev.davidv.translator.library.memory.GovernedSpeechCatalog
import dev.davidv.translator.library.memory.HeavyEngine
import dev.davidv.translator.library.memory.TranslationWorkers
import dev.davidv.translator.library.narration.CatalogNarrationSynth
import dev.davidv.translator.library.narration.ExtraVoice
import dev.davidv.translator.library.narration.ExtraVoices
import dev.davidv.translator.library.narration.LanguageCatalogSpeech
import dev.davidv.translator.library.narration.NarrationHost
import dev.davidv.translator.library.narration.NarrationHostProvider
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.NarrationSession
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationSynth
import dev.davidv.translator.library.narration.NativeExtraVoiceSpeech
import dev.davidv.translator.library.narration.VoiceRoutingSynth
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.audio.AudioTrackSink
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OttomanDetectNote
import dev.davidv.translator.library.ottoman.OttomanDetector
import dev.davidv.translator.library.ottoman.OttomanFixes
import dev.davidv.translator.library.ottoman.OttomanLayers
import dev.davidv.translator.library.ottoman.OttomanLexicon
import dev.davidv.translator.library.ottoman.OttomanLexiconChanges
import dev.davidv.translator.library.ottoman.OttomanLexiconDownloads
import dev.davidv.translator.library.ottoman.OttomanLocaleRefresh
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanPipelineText
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.ottoman.OttomanPrintedRecognizer
import dev.davidv.translator.library.ottoman.OttomanScan
import dev.davidv.translator.library.ottoman.OttomanUserWords
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.pdf.BookUnlocks
import dev.davidv.translator.library.pdf.NativePdfUnlocker
import dev.davidv.translator.library.pdf.nativeDocumentTitle
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.engine.DelegatingScanEngine
import dev.davidv.translator.library.scan.engine.NativeScanEngine
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.scan.export.ScanExportRunner
import dev.davidv.translator.library.scan.export.ScanExportService
import dev.davidv.translator.library.scan.export.ScanExporter
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.lexicon.CorrectionMemory
import dev.davidv.translator.library.scan.lexicon.SuggestionEngine
import dev.davidv.translator.library.scan.lexicon.TurkishDottedI
import dev.davidv.translator.library.scan.lexicon.TurkishWordListStore
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.RecognitionPacks
import dev.davidv.translator.library.scan.recognize.ScanRecognition
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanRepository
import dev.davidv.translator.library.text.BookEngine
import dev.davidv.translator.library.text.LanguageCodes
import dev.davidv.translator.library.text.NativeBookEngine
import dev.davidv.translator.library.text.OcrModelPaths
import dev.davidv.translator.library.text.OcrQualityPack
import dev.davidv.translator.library.text.RevisionCache
import dev.davidv.translator.library.text.TimeLimitedBookEngine
import dev.davidv.translator.storage.CacheQuota
import dev.davidv.translator.storage.CacheQuotaRunner
import dev.davidv.translator.storage.StorageSizes
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import uniffi.bindings.OtaOcrModels
import uniffi.bindings.WordList
import uniffi.bindings.antaliaReleaseEngine
import uniffi.bindings.classifySentence
import uniffi.bindings.detectOttoman
import uniffi.bindings.emaReleaseEngine
import uniffi.bindings.supertonicReleaseEngine
import java.io.File

class TranslatorApplication :
  Application(),
  NarrationHostProvider {
  lateinit var settingsManager: SettingsManager

  /** The settings once [onCreate] has made them; null in a test host that never ran it. */
  val settingsOrNull: StateFlow<AppSettings>?
    get() = if (::settingsManager.isInitialized) settingsManager.settings else null
  lateinit var languageMetadataManager: LanguageMetadataManager
  lateinit var filePathManager: FilePathManager
  lateinit var catalogRepository: CatalogRepository
  lateinit var downloadManager: DownloadManager
  lateinit var imageProcessor: ImageProcessor
  lateinit var translationService: TranslationService
  lateinit var speechService: SpeechService
  lateinit var languageDetector: LanguageDetector
  lateinit var translationCoordinator: TranslationCoordinator
  lateinit var adblockManager: AdblockManager
  lateinit var library: LibraryRepository
  lateinit var bookText: BookTextServices
  lateinit var narration: NarrationSession
  lateinit var scanRepository: ScanRepository

  /**
   * The one Ottoman text pipeline the pane and narration share, so both read the same cache and the
   * user's corrections.
   */
  lateinit var ottomanPipeline: OttomanPipelineText
    private set

  /** Replaces the native scan engine for calls made after it is set; for instrumented tests. */
  @VisibleForTesting
  var scanEngineOverride: ScanEngine? = null

  private val nativeScanEngine: ScanEngine by lazy { NativeScanEngine { catalogRepository.catalog.value } }

  /** Page detection, processing and PDF writing of the scanner; reads the catalog published at call time. */
  val scanEngine: ScanEngine
    get() = scanEngineOverride ?: nativeScanEngine

  /** Replaces the recognizer of scan pages for exports started after it is set; for instrumented tests. */
  @VisibleForTesting
  var scanRecognizerOverride: ((ScanKind) -> PageRecognizer?)? = null

  /** Replaces the recognizer of Ottoman scan pages for exports started after it is set; for instrumented tests. */
  @VisibleForTesting
  var ottomanScanRecognizerOverride: ((ScanKind) -> PageRecognizer?)? = null

  /** Printed text recognition of scan pages and the packs it needs. */
  val scanRecognition: ScanRecognition by lazy {
    ScanRecognition(
      catalog = { catalogRepository.catalog.value },
      models = ::ocrQualityModels,
      indexJson = { catalogRepository.currentIndexJson() },
      downloads = downloadManager,
      governor = engineGovernor,
      userWords = { handwritingWords.all() },
      wordList = { turkishWordList.acquire() as WordList? },
      wordListDone = turkishWordList::done,
      wordListBytes = turkishWordList::usableBytes,
      removeRules = { ScanCaptureViewModel.ignoreRuling(getSharedPreferences(ScanCaptureViewModel.PREFS, MODE_PRIVATE)) },
    )
  }

  /**
   * [text] with the dots of i and ı that recognition misread put back ([TurkishDottedI]) when the
   * Turkish word list is installed; as read otherwise.
   */
  fun fixTurkishDots(text: String): String =
    turkishWordList.withList { list -> if (list == null) text else TurkishDottedI.fixText(text) { list.contains(it) } }

  /** The optional Turkish word list of the handwriting recognizer, installed from the language manager. */
  val turkishWordList: TurkishWordListStore by lazy {
    TurkishWordListStore(baseDir = { File(catalogRepository.catalog.value.baseDir) }, open = { path -> WordList.open(path) })
  }

  /** Words the user taught the handwriting recognizer; kept in the app database on the device. */
  val handwritingWords: UserLexicon by lazy { UserLexicon(OkumaHaneDatabase.get(this).userWordDao(), System::currentTimeMillis) }

  /** The user's corrections of recognized handwriting; kept in the app database on the device. */
  val handwritingCorrections: CorrectionMemory by lazy {
    CorrectionMemory(OkumaHaneDatabase.get(this).correctionDao(), System::currentTimeMillis)
  }

  /** Suggestions on the handwriting review screen, with listed forms once the Turkish word list is installed. */
  val handwritingSuggestions: SuggestionEngine by lazy {
    SuggestionEngine.withWordList(handwritingCorrections, handwritingWords, turkishWordList)
  }

  /**
   * The words the user teaches on the review screen of an Ottoman scan, kept in the Ottoman user
   * lexicon and never in the Turkish handwriting dictionary [handwritingWords].
   */
  val ottomanScanWords: OttomanUserWords by lazy {
    OttomanUserWords(OkumaHaneDatabase.get(this).otaUserLexiconDao(), System::currentTimeMillis)
  }

  /**
   * Suggestions on the review screen of an Ottoman scan: Ottoman letter swaps found in the user's
   * Ottoman words or read by the transliteration engine, with the same correction memory as the
   * Turkish review.
   */
  val ottomanScanSuggestions: SuggestionEngine by lazy {
    OttomanScan.suggestions(handwritingCorrections, ottomanScanWords) { ottomanLexicon.engine() }
  }

  /** Deletes the user's handwriting dictionary and correction memory ("Delete handwriting data"). */
  suspend fun clearHandwritingData() {
    handwritingWords.clear()
    handwritingCorrections.clear()
  }

  /**
   * Text recognition as the export screen sees it: availability of the recognizer exports use
   * ([scanRecognizer], so a test's recognizer too) and the download of its pack.
   */
  val scanRecognitionPacks: RecognitionPacks by lazy {
    object : RecognitionPacks by scanRecognition {
      override fun availability(kind: ScanKind): Availability = scanRecognizer(kind)?.availability() ?: Availability.Unsupported

      // The export screen's download fetches the Turkish packs only, so an Ottoman recognizer
      // that still needs its pack counts as none there; the Arabic pack is installed from
      // Settings > Osmanlıca.
      override fun availability(
        kind: ScanKind,
        language: String,
      ): Availability {
        if (!AppLanguages.isOttoman(language)) return availability(kind)
        return ottomanScanRecognizer(kind)?.availability()?.takeIf { it == Availability.Ready } ?: Availability.Unsupported
      }
    }
  }

  /** The recognizer of Ottoman scan pages of [kind], or null when none reads them; see [OttomanScan.recognizer]. */
  fun ottomanScanRecognizer(kind: ScanKind): PageRecognizer? {
    val override = ottomanScanRecognizerOverride
    return if (override != null) override(kind) else OttomanScan.recognizer(kind, ottomanRecognizer)
  }

  /** The recognizer of scan pages of [kind], or null when none reads them. */
  fun scanRecognizer(kind: ScanKind): PageRecognizer? =
    scanRecognizerOverride.let { override -> if (override != null) override(kind) else scanRecognition.recognizer(kind) }

  /** Scan exports, run in [appScope] so they outlast the export screen. */
  val scanExports: ScanExportRunner by lazy {
    val exporter =
      ScanExporter(
        repo = scanRepository,
        library = library,
        // Resolved per call, so an engine replaced by a test is used by later exports.
        engine = DelegatingScanEngine { scanEngine },
        heavy = bookText.heavyWork,
        files = scanRepository.files,
        clock = System::currentTimeMillis,
        subject = getString(R.string.scan_pdf_subject),
        recognizers = ::scanRecognizer,
        ottomanRecognizers = ::ottomanScanRecognizer,
        // The user chose Ottoman in the scanner; the reader does not say it detected it.
        ottomanBookChosen = { bookId -> OttomanDetectNote(this).markShown(bookId) },
        unverifiedSubject = getString(R.string.scan_pdf_subject_unverified),
        textFont = { uniffi.bindings.textModeFont() },
        // Scratch space swept at startup; the finished file is copied beside the book.
        rewriteDir = File(cacheDir, "okumahane-tmp/rewrite"),
      )
    // The recognition models an export loaded are its largest native memory; they are freed as
    // soon as no export runs, unless reader work still uses them.
    ScanExportRunner(exporter, appScope, ScanExportService.foreground(this), onIdle = ::releaseBookOcrWhenIdle)
  }

  /** Replaces the speech synthesizer of narration started after it is set; for instrumented tests. */
  @VisibleForTesting
  var narrationSynthOverride: NarrationSynth? = null

  /** Replaces the audio output of narration started after it is set; for instrumented tests. */
  @VisibleForTesting
  var narrationSinkOverride: AudioSinkFactory? = null

  /** Replaces the check for an installed narration voice; for instrumented tests. */
  @VisibleForTesting
  var narrationHasVoiceOverride: ((language: String) -> Boolean)? = null

  /**
   * Whether a speech voice for [language] is installed, so narration can read in it. The catalog's
   * `hasTtsVoices` only says that a voice pack is offered for the language.
   */
  fun narrationHasVoice(language: String): Boolean =
    narrationHasVoiceOverride?.invoke(language) ?: (
      catalogRepository.catalog.value
        .installedTtsVoices(language)
        .isNotEmpty() || ExtraVoices.installedFor(filesDir, LanguageCodes.primary(language)).isNotEmpty()
    )

  /**
   * The extra voice narration reads [language] with for the voice [voiceName] of pack [packId]:
   * that extra voice when it is installed for the language, or, without a pack choice, the first
   * installed extra voice when the catalog has no voice for the language. Null means the catalog
   * reads.
   */
  fun extraVoiceFor(
    packId: String?,
    voiceName: String?,
    language: String,
  ): ExtraVoice? {
    val primary = LanguageCodes.primary(language)
    ExtraVoices.byPack(packId)?.let {
      val voice = ExtraVoices.byVoice(packId, voiceName) ?: return null
      return voice.takeIf { it.language == primary && ExtraVoices.installed(filesDir, it) }
    }
    if (packId != null || catalogRepository.catalog.value.installedTtsVoices(language).isNotEmpty()) return null
    return ExtraVoices.installedFor(filesDir, primary).firstOrNull()
  }

  private val nativeBookEngine: NativeBookEngine by lazy {
    NativeBookEngine({ catalogRepository.catalog.value }, { catalogRepository.currentIndexJson() }, { catalogRepository.revision })
  }

  /**
   * Keeps the native OCR, translation and speech engines within a native memory budget of a
   * quarter of the device RAM; see [EngineMemoryGovernor].
   */
  val engineGovernor: EngineMemoryGovernor by lazy {
    EngineMemoryGovernor(
      releaser =
        object : EngineReleaser {
          override fun releaseOcr() = nativeBookEngine.releaseOcr()

          override fun releaseSpeech() {
            catalogRepository.catalog.value.releaseSpeechModel()
            antaliaReleaseEngine()
            emaReleaseEngine()
            supertonicReleaseEngine()
          }

          override fun releaseTranslationLanguage(languageCode: String) =
            catalogRepository.catalog.value.releaseTranslationModels(languageCode)

          override fun releaseAllTranslationModels() = catalogRepository.catalog.value.releaseAllTranslationModels()
        },
      scope = appScope,
      budgetBytes = EngineBudget.budgetBytes(totalMemBytes()),
      nativeBytes = Debug::getNativeHeapAllocatedSize,
    )
  }

  /**
   * Book text engine shared by every reader; it reads the catalog published at call time. Each
   * page's extraction and OCR is time-limited, so one hostile page cannot hold a book open.
   */
  val bookEngine: BookEngine by lazy { TimeLimitedBookEngine(GovernedBookEngine(nativeBookEngine, engineGovernor)) }

  /**
   * Remembers the book being opened or read by native code; see [OpenGuard]. The exit record of
   * the process that stored a left-over book decides whether it is reported as a crash.
   */
  val openGuard: OpenGuard by lazy {
    // A small preference file, read when the first book opens or at start-up (see allowStartupReads).
    MainThreadPolicy.allowStartupReads { OpenGuard(getSharedPreferences("open_guard", MODE_PRIVATE), LastExit.records(this)) }
  }

  // Looked up again only after a catalog publish or a pack file change.
  private val qualityModels by lazy { RevisionCache<Unit, OcrModelPaths?> { catalogRepository.revision } }

  /** Files of the installed OCR quality pack, or null when it is not installed; see [OcrQualityPack.models]. */
  fun ocrQualityModels(): OcrModelPaths? =
    qualityModels.get(Unit) {
      OcrQualityPack.models(catalogRepository.currentIndexJson(), File(catalogRepository.catalog.value.baseDir), packDigests)
    }

  // The bundled table of pack file digests; the quality pack's files are checked against it.
  private val packDigests by lazy { PackDigests.load(assets) }

  // The catalog's Arabic recognizer is looked up again only after a catalog publish or a pack file change.
  private val catalogArabicModels by lazy { RevisionCache<Unit, OtaOcrModels?> { catalogRepository.revision } }

  /**
   * Printed Ottoman recognition for the reader: the fine-tuned pack under the app's files when
   * installed, otherwise the catalog's Arabic recognizer; see [OttomanPacks.recognizer].
   */
  val ottomanRecognizer: OttomanPrintedRecognizer by lazy {
    OttomanPrintedRecognizer(
      choice = {
        OttomanPacks.recognizer(
          filesDir,
          catalogArabic = {
            catalogArabicModels.get(Unit) {
              OttomanPacks.catalogArabic(catalogRepository.currentIndexJson(), File(catalogRepository.catalog.value.baseDir))
            }
          },
          catalogDetector = {
            OttomanPacks.catalogDetector(catalogRepository.currentIndexJson(), File(catalogRepository.catalog.value.baseDir))
          },
        )
      },
      arabicPackBytes = {
        OttomanPacks.catalogArabicBytes(catalogRepository.currentIndexJson(), File(catalogRepository.catalog.value.baseDir))
      },
      governed = { call -> engineGovernor.use(HeavyEngine.OCR) { call() } },
    )
  }

  // The placeholder is read on every open, so a reload after a locale change shows it in the new language.
  // The engine opens its pack on first use; making it only looks up the private files folder, which
  // the platform checks on disk at every lookup and which start-up already made.
  private val ottomanLexiconLazy =
    lazy {
      val files = MainThreadPolicy.allowStartupReads { filesDir }
      OttomanLexicon(files) { getString(R.string.ota_unreadable_placeholder) }
    }

  /**
   * The Ottoman transliteration engine: the lexicon pack under the app's files when installed,
   * otherwise the spelling rules alone; see [OttomanLexicon].
   */
  val ottomanLexicon: OttomanLexicon by ottomanLexiconLazy

  /** Signals that the lexicon pack was installed or removed; open panes read their pages again. */
  val ottomanLexiconChanges: OttomanLexiconChanges by lazy { OttomanLexiconChanges(ottomanLexicon) }

  /** Downloads of the Ottoman lexicon pack, run in [appScope] so leaving the language manager keeps them going. */
  val ottomanLexiconDownloads: OttomanLexiconDownloads by lazy {
    val downloader = PackDownloader { PackDigests.load(assets) }
    OttomanLexiconDownloads(appScope, filesDir, downloader::downloadFile, ottomanLexiconChanges)
  }

  /** The user's corrections of Ottoman readings. */
  val ottomanFixes: OttomanFixes by lazy {
    val database = OkumaHaneDatabase.get(this)
    OttomanFixes(database.otaFixDao(), database.otaUserLexiconDao(), System::currentTimeMillis)
  }

  private val ottomanLayersLazy = lazy { OttomanLayers({ ottomanLexicon.engine() }, ottomanFixes) }

  /** The Latin and present-day layers of Ottoman pages, kept in memory for recent pages. */
  val ottomanLayers: OttomanLayers by ottomanLayersLazy

  // Only objects already made are refreshed; one made later reads the new locale itself.
  private val ottomanLocaleRefresh =
    OttomanLocaleRefresh(
      lexicon = { if (ottomanLexiconLazy.isInitialized()) ottomanLexicon else null },
      layers = { if (ottomanLayersLazy.isInitialized()) ottomanLayers else null },
    )

  /** Sizes and translation clearing for the Storage screen. */
  val storageSizes: StorageSizes by lazy {
    StorageSizes(
      db = OkumaHaneDatabase.get(this),
      booksDir = File(filesDir, "books"),
      packDir = { filePathManager.currentBaseDir() },
      scanRoot = File(noBackupFilesDir, "scan"),
      usableBytes = { filesDir.usableSpace },
    )
  }

  /** Schedules the database cache cleanup; set once services start. */
  lateinit var cacheQuotaRunner: CacheQuotaRunner
    private set

  /** App-private scratch files under `cacheDir/okumahane-tmp`; leftovers are swept at startup. */
  val tempFiles: TempFileJanitor by lazy {
    // The platform checks the cache folder on every lookup; see allowStartupReads.
    TempFileJanitor(File(MainThreadPolicy.allowStartupReads { cacheDir }, "okumahane-tmp"))
  }

  /** Lives as long as the process; work that must outlast a screen, such as a scan export, runs here. */
  internal val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  private var servicesInitialized = false

  override fun onCreate() {
    super.onCreate()
    ottomanLocaleRefresh.onLocale(ConfigurationCompat.getLocales(resources.configuration)[0])
    MainThreadPolicy.installIfDebuggable(this)
    installIsrgRootOnLegacyAndroid(this)

    // The assistant VoiceInteractionService is directBootAware, so the system starts
    // this process before the user unlocks. Service init below touches credential-encrypted
    // SharedPreferences, which throw until unlock — so defer it until the user is unlocked.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isUserUnlocked()) {
      Log.d("TranslatorApplication", "User locked (direct boot); deferring service init until unlock")
      registerUnlockReceiver()
      return
    }

    initializeServices()
  }

  // Ottoman text that holds words in the app's language is made again in the new language.
  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    ottomanLocaleRefresh.onLocale(ConfigurationCompat.getLocales(newConfig)[0])
  }

  // Engines that are not running are freed off the main thread, since a release waits for any
  // native call of that engine in progress; they load again on next use. The Turkish word list
  // (about 16 MB of native memory once opened) is dropped while the app runs short of memory or
  // once the process sits in the background list, and opens again on its next lookup. It is kept
  // when the app's screen is only hidden (UI_HIDDEN), so coming back does not read the file again.
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    if (servicesInitialized) engineGovernor.onTrimMemory(level)
    val runningShort = level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL
    // The Latin layer is made again from the page text when a page is shown next; like the word
    // list it is kept while the screen is only hidden.
    if (servicesInitialized && (runningShort || level >= TRIM_MEMORY_BACKGROUND)) ottomanLayers.trim()
    if (runningShort || level >= TRIM_MEMORY_BACKGROUND) turkishWordList.release()
  }

  /**
   * Frees the book OCR models off the main thread when the reader stops, unless book text work is
   * queued or running: that work may need OCR again at once, and reloading the models costs more
   * than keeping them. The governor's idle timeout frees them otherwise.
   */
  fun releaseBookOcrWhenIdle() {
    if (servicesInitialized && bookText.heavyWork.isIdle()) appScope.launch { bookEngine.releaseOcr() }
  }

  private fun totalMemBytes(): Long =
    ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }.totalMem

  override fun narrationHost(): NarrationHost {
    ensureServicesInitialized()
    return narration
  }

  /**
   * The speech synthesizer of book narration and of voice previews. Synthesis runs as a
   * narration job in [BookTextServices.heavyWork], so a preview never loads a speech model next to
   * a running OCR or translation model.
   */
  fun narrationSynth(): NarrationSynth =
    narrationSynthOverride ?: VoiceRoutingSynth(
      catalog =
        CatalogNarrationSynth(
          catalog = { GovernedSpeechCatalog(LanguageCatalogSpeech(catalogRepository.catalog.value), engineGovernor) },
          queue = bookText.heavyWork,
          readUrlsAndHashtags = { settingsManager.settings.value.ttsReadUrlsAndHashtags },
          memoryLow = ::memoryLow,
          releaseOcr = { bookEngine.releaseOcr() },
        ),
      extraVoice = ::extraVoiceFor,
      defaultPack = { language -> catalogRepository.catalog.value.defaultTtsPackIdForLanguage(language) },
      speech = NativeExtraVoiceSpeech({ filesDir }, engineGovernor),
      queue = bookText.heavyWork,
      memoryLow = ::memoryLow,
      releaseOcr = { bookEngine.releaseOcr() },
    )

  /**
   * Pauses book narration before other speech or camera OCR starts. They load their own speech
   * or OCR models next to narration's, and on 4 GB devices the two would compete for memory and
   * for the single speech model the catalog keeps loaded. Does nothing before services start.
   */
  fun pauseNarration() {
    if (::narration.isInitialized) narration.pause()
  }

  /** True while book narration plays or prepares to play; false before narration exists. */
  fun narrationPlaying(): Boolean =
    ::narration.isInitialized &&
      narration.state.value.snapshot.status.let {
        it == NarrationStatus.PLAYING || it == NarrationStatus.PREPARING || it == NarrationStatus.BUFFERING
      }

  // Blocks requested before narration exists; applied when it is created.
  private var pendingNarrationBlocks = 0

  /** Keeps book narration paused while [blocked]; see [NarrationSession.setPlaybackBlocked]. */
  fun setNarrationBlocked(blocked: Boolean) {
    synchronized(this) {
      if (!::narration.isInitialized) {
        pendingNarrationBlocks = if (blocked) pendingNarrationBlocks + 1 else maxOf(0, pendingNarrationBlocks - 1)
        return
      }
    }
    narration.setPlaybackBlocked(blocked)
  }

  /**
   * Keeps the database under its soft quota: at start-up and after each new book, once the app is
   * in the foreground and no reading or narration work runs. Books open in the reader or narrated
   * keep their caches. A pair's installed model version is known only once the catalog has
   * loaded; before that no translation counts as stale.
   */
  private fun startCacheQuota(database: OkumaHaneDatabase) {
    val appIdle = {
      ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
        bookText.heavyWork.isIdle() &&
        !narrationPlaying()
    }
    val quota =
      CacheQuota(
        db = database,
        protectedBooks = { bookText.documents.openBookIds() + listOfNotNull(narration.state.value.bookId) },
        clock = System::currentTimeMillis,
        modelVersionOf = { pair ->
          val parts = pair.split('>', limit = 2)
          if (parts.size != 2 || catalogRepository.catalog.value.languageList.isEmpty()) {
            null
          } else {
            bookEngine.modelVersion(parts[0], parts[1])
          }
        },
        canVacuum = appIdle,
      )
    cacheQuotaRunner =
      CacheQuotaRunner(
        scope = appScope,
        canRun = appIdle,
        enforce = { quota.enforce() },
      )
    library.addImportListener { cacheQuotaRunner.request() }
    cacheQuotaRunner.request()
  }

  private fun memoryLow(): Boolean {
    val info = ActivityManager.MemoryInfo()
    getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return info.lowMemory
  }

  @RequiresApi(Build.VERSION_CODES.N)
  private fun isUserUnlocked(): Boolean = getSystemService(UserManager::class.java).isUserUnlocked

  private fun registerUnlockReceiver() {
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(
          context: Context,
          intent: Intent,
        ) {
          Log.d("TranslatorApplication", "User unlocked; running deferred service init")
          ensureServicesInitialized()
          unregisterReceiver(this)
        }
      }
    registerReceiver(receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
  }

  /** Services started in a process that came up during direct boot can be created after
   *  unlock but before ACTION_USER_UNLOCKED reaches [registerUnlockReceiver], so they call
   *  this before touching the shared instances instead of racing the broadcast. */
  fun ensureServicesInitialized() {
    check(Build.VERSION.SDK_INT < Build.VERSION_CODES.N || isUserUnlocked()) { "Application services require an unlocked user" }
    initializeServices()
  }

  /**
   * Builds every service. The private folders are looked up first and, on the first start, made
   * ([MainThreadPolicy.allowFirstStartFolders]); the only disk reads are the ones listed at
   * [MainThreadPolicy.allowStartupReads]. Every other read, every write and network access on the
   * main thread is still reported.
   */
  private fun initializeServices() {
    if (servicesInitialized) {
      return
    }
    servicesInitialized = true
    Log.d("TranslatorApplication", "Initializing application services")

    // The platform makes a missing private folder at its first lookup and checks it on every
    // lookup, so each is looked up once here, before any service opens a file in it.
    val (booksDir, noBackupDir, cache) =
      MainThreadPolicy.allowFirstStartFolders {
        // Opening the settings file makes the preference folder; SettingsManager gets the same instance.
        getSharedPreferences("app_settings", MODE_PRIVATE)
        val folders = Triple(File(filesDir, "books").apply { mkdirs() }, noBackupFilesDir, cacheDir)
        // JNA, which carries every native call, makes its temporary folder in the cache folder
        // when it loads, so it is loaded here rather than at the catalog's first native call.
        check(Native.POINTER_SIZE > 0)
        folders
      }

    // Superseded catalog files are removed in the background, so opening the catalog only reads.
    val started = SystemClock.elapsedRealtime()
    MainThreadPolicy.allowStartupReads {
      settingsManager = SettingsManager(this)
      filePathManager = FilePathManager(this, settingsManager.settings)
      catalogRepository = CatalogRepository.open(this, filePathManager)
    }
    TranslationWorkers.limitFor(totalMemBytes())
    Log.d("TranslatorApplication", "Settings and catalog ready in ${SystemClock.elapsedRealtime() - started} ms")
    appScope.launch(Dispatchers.IO) { catalogRepository.deleteSupersededFiles() }
    launchAppEffects(appScope, this, settingsManager, catalogRepository)
    // The language manager shows the word list row at once when it opens. Only the file is checked
    // here: the list is read when a lookup or the language manager needs it, not on every start.
    appScope.launch(Dispatchers.IO) { turkishWordList.checkAtStartUp() }

    val languagesFlow =
      catalogRepository.catalog
        .map { it.languageList }
        .stateIn(appScope, SharingStarted.Eagerly, catalogRepository.catalog.value.languageList)
    languageMetadataManager = LanguageMetadataManager(this, languagesFlow)
    imageProcessor = ImageProcessor(this, catalogRepository)
    translationService = TranslationService(settingsManager, filePathManager, catalogRepository, engineGovernor)
    speechService = SpeechService(settingsManager, catalogRepository, engineGovernor)
    languageDetector = LanguageDetector { code -> catalogRepository.catalog.value.languageByCode(code) }
    translationCoordinator =
      TranslationCoordinator(translationService, speechService, languageDetector, imageProcessor, settingsManager, engineGovernor)
    adblockManager = AdblockManager(filePathManager)
    downloadManager = DownloadManager(this, appScope, catalogRepository, filePathManager, settingsManager, adblockManager)
    val database = OkumaHaneDatabase.get(this)
    // Password-protected books are read from a decrypted copy without a file name while open; a narrated book
    // stays open after its reader closes.
    val unlocks = BookUnlocks(appScope, inUse = { id -> ::narration.isInitialized && narration.state.value.bookId == id })
    library =
      LibraryRepository(
        booksDir,
        database,
        AndroidPdfOpener(),
        documentTitle = ::nativeDocumentTitle,
        unlocker = NativePdfUnlocker(File(noBackupDir, "unlock")),
        unlocks = unlocks,
      )
    // Scan sessions are working copies; they stay out of backups like other device-local caches.
    scanRepository = ScanRepository(database, File(noBackupDir, "scan"), booksDir, MetadataStripper(tempFiles))
    // One Ottoman text pipeline for the pane and narration, so both share its cache and the user's
    // corrections. [OttomanPipelineText.layerOf] is the pane's layer of a book; narration passes the
    // layer it reads (Settings > Osmanlıca) itself and never reads layerOf.
    ottomanPipeline =
      OttomanPipelineText(
        layers = ottomanLayers,
        fixes = ottomanFixes,
        layerOf = { bookId -> OtaLayer.of(database.bookSettingsDao().get(bookId)?.otaLayer) },
        quoteKind = { text -> classifySentence(text) },
      )
    // The quality pack can be installed while the app runs; its lookup follows the catalog revision.
    bookText =
      BookTextServices(
        library = library,
        engine = bookEngine,
        pageTextDao = database.pageTextDao(),
        bookSettingsDao = database.bookSettingsDao(),
        segmentTranslationDao = database.segmentTranslationDao(),
        ocrModels = ::ocrQualityModels,
        // App languages join the catalog's only once it has loaded: an empty set tells the
        // services the catalog is still loading.
        catalogLanguages = {
          val codes = catalogRepository.catalog.value.languageList.mapTo(HashSet()) { it.code }
          if (codes.isEmpty()) codes else codes + AppLanguages.ALL
        },
        scope = appScope,
        ottomanDetector = OttomanDetector { text -> detectOttoman(text).label },
        openGuard = openGuard,
        ottomanRecognizer = ottomanRecognizer,
        // Page images for the Ottoman recognizer live with the other scratch files, so a leftover is swept.
        ottomanImageDir = File(cache, "okumahane-tmp"),
        ottomanText = ottomanPipeline,
        unlocks = unlocks,
        ottomanLexicon = ottomanLexicon,
        fixTurkishText = ::fixTurkishDots,
      )
    val session =
      NarrationSession(
        bookText = bookText,
        library = library,
        settingsDao = database.bookSettingsDao(),
        resolveVoice = speechService::resolveVoice,
        hasVoice = ::narrationHasVoice,
        voiceInstalled = { language, voice ->
          catalogRepository.catalog.value.installedTtsVoices(language).any { pack ->
            (voice.packId == null || pack.packId == voice.packId) && pack.voices.any { it.name == voice.voiceName }
          } || extraVoiceFor(voice.packId, voice.voiceName, language)?.voiceName == voice.voiceName
        },
        updateSettings = settingsManager::update,
        synth = ::narrationSynth,
        sinkFactory = { narrationSinkOverride ?: AudioSinkFactory { AudioTrackSink(it) } },
        prefs = MainThreadPolicy.allowStartupReads { NarrationPreferences(this) },
        scope = appScope,
        // Narration reads an Ottoman book's layers with the pane's engine, corrections and cache,
        // in the narration layer of Settings, whatever layer the pane shows.
        ottomanText = ottomanPipeline::narration,
        ottomanPrefs = MainThreadPolicy.allowStartupReads { OttomanPreferences.of(this) },
      )
    // The voice stays loaded while narration plays or is about to; once it pauses or stops, the
    // voice is freed after its idle time.
    engineGovernor.holdWhile(
      HeavyEngine.SPEECH,
      session.state.map { it.snapshot.status in NARRATION_KEEPS_VOICE }.distinctUntilChanged(),
    )
    // Published together with the blocks requested before it existed, so none is lost or doubled.
    synchronized(this) {
      repeat(pendingNarrationBlocks) { session.setPlaybackBlocked(true) }
      pendingNarrationBlocks = 0
      narration = session
    }
    startCacheQuota(database)
    appScope.launch {
      // Cleanup is best effort; a storage or database error at startup must not crash the app.
      try {
        library.cleanupOrphans()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("TranslatorApplication", "Orphan book cleanup failed", e)
      }
    }
    // Scan work waits for this repair (ScanRepository.awaitStartupRepair); errors are logged there.
    appScope.launch { scanRepository.repairAtStartup() }
    appScope.launch(Dispatchers.IO) {
      // Best effort: a storage error must not crash startup; only the count is logged.
      try {
        val swept = tempFiles.sweep()
        if (swept > 0) Log.i("TranslatorApplication", "Removed $swept stale temp files")
        // Page images of a handwriting review that the ended process could not delete.
        dev.davidv.translator.library.scan.review.ReviewViewModel.clearStaleImages(cacheDir)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("TranslatorApplication", "Temp file sweep failed: ${e.javaClass.simpleName}")
      }
    }
    appScope.launch {
      downloadManager.state
        .map { foregroundDownloads(it) != null }
        .distinctUntilChanged()
        .filter { it }
        .collect { DownloadService.start(this@TranslatorApplication) }
    }
  }
}

// Narration states in which the next sentence is about to be synthesized.
private val NARRATION_KEEPS_VOICE = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)
