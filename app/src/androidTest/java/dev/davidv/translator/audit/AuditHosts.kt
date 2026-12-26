package dev.davidv.translator.audit

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.home.ContinueBook
import dev.davidv.translator.library.home.HomeContent
import dev.davidv.translator.library.home.PackDownload
import dev.davidv.translator.library.home.TopLevelNavigation
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.ui.MissingVoiceDialog
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationExitDialog
import dev.davidv.translator.library.narration.ui.VoiceDownloadOffer
import dev.davidv.translator.library.narration.ui.VoiceGender
import dev.davidv.translator.library.narration.ui.VoiceOptionUi
import dev.davidv.translator.library.narration.ui.VoiceSettingsSheet
import dev.davidv.translator.library.narration.ui.VoiceSheetState
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.reader.BookLanguageDialog
import dev.davidv.translator.library.reader.PackDownloadActions
import dev.davidv.translator.library.reader.PackDownloadDialog
import dev.davidv.translator.library.reader.ReaderPreferences
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderUiState
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.scan.capture.CameraGate
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.capture.ScanDraftsScreen
import dev.davidv.translator.library.scan.editor.PageEditorScreen
import dev.davidv.translator.library.scan.editor.PageEditorViewModel
import dev.davidv.translator.library.scan.export.ExportSheet
import dev.davidv.translator.library.scan.review.ReviewContent
import dev.davidv.translator.library.scan.review.ReviewUiState
import dev.davidv.translator.library.scan.review.WordRef
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.testing.FakeScanEngine
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PackPart
import dev.davidv.translator.library.ui.LibraryDialogs
import dev.davidv.translator.library.ui.LibraryItem
import dev.davidv.translator.library.ui.LibraryScreen
import dev.davidv.translator.library.ui.LibraryUiState
import dev.davidv.translator.library.ui.LibraryViewModel
import dev.davidv.translator.licenses.LicensesScreen
import dev.davidv.translator.storage.BookStorage
import dev.davidv.translator.storage.StorageContent
import dev.davidv.translator.storage.StorageSnapshot
import dev.davidv.translator.storage.StorageUiState
import dev.davidv.translator.ui.components.CameraPermissionGateContent
import dev.davidv.translator.ui.components.CameraPermissionUi
import dev.davidv.translator.ui.screens.HowToUseScreen
import dev.davidv.translator.ui.screens.LanguageAssetManagerScreen
import dev.davidv.translator.ui.screens.MainScreenPreview
import dev.davidv.translator.ui.screens.NoLanguagesScreen
import dev.davidv.translator.ui.screens.SettingsScreen
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The books, scans and view models the screen matrix shows, made once per test process and
 * removed by [close]. Every book and photo is generated in the test.
 */
internal class AuditFixtures private constructor(
  private val context: Context,
) {
  val app = context.applicationContext as TranslatorApplication
  private val store = ViewModelStore()
  private val persistJob = SupervisorJob()
  private val persistScope = CoroutineScope(persistJob + Dispatchers.IO)
  private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val tempFiles = mutableListOf<File>()
  private val books = mutableListOf<String>()
  private val booksDir = File(context.cacheDir, "audit-books-${UUID.randomUUID()}")
  private val libraryDb = OkumaHaneDatabase.inMemory(context)
  private val libraryRepo = LibraryRepository(booksDir, libraryDb, AndroidPdfOpener())
  private val scanEngine = FakeScanEngine()

  val outlinedBook: String
  val libraryViewModel: LibraryViewModel
  val libraryFirstBook: String
  val readerViewModel: ReaderViewModel
  val scanSession: String
  val editorViewModel: PageEditorViewModel
  val reviewImage: File

  init {
    val outlined = SyntheticBooks.outlined(context).also { tempFiles += it }
    outlinedBook =
      runBlocking {
        (app.library.import({ outlined.inputStream() }, "Kitap.pdf", outlined.length(), TITLE) as ImportResult.Imported).bookId
      }.also { books += it }

    // The library screen reads its own in-memory library, so its rows do not depend on what the
    // device holds.
    libraryFirstBook =
      runBlocking {
        val first = libraryImport(SyntheticBooks.outlined(context), TITLE)
        libraryImport(SyntheticBooks.scanned(context), "Eski Kütüphane")
        libraryImport(SyntheticBooks.heavyVector(context), "Şehir Haritaları")
        first
      }
    libraryViewModel = LibraryViewModel(libraryRepo, context.getString(R.string.app_name))

    readerViewModel =
      ViewModelProvider(store, factory { readerViewModel(outlinedBook) })[outlinedBook, ReaderViewModel::class.java]
    runBlocking { readerViewModel.state.first { it is ReaderUiState.Ready } }
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      readerViewModel.toggleBookmark(2)
      readerViewModel.toggleBookmark(14)
    }

    reviewImage = photo("review")
    scanSession =
      runBlocking {
        app.scanRepository.awaitStartupRepair()
        val session = app.scanRepository.createSession(ScanKind.DOCUMENT, "Tarama")
        repeat(SCAN_PAGES) { index ->
          val photo = photo("page-$index")
          app.scanRepository.addCapturedPage(session.id) { photo.copyTo(it, overwrite = true) } as AddPageResult.Added
        }
        session.id
      }
    editorViewModel = PageEditorViewModel(scanSession, app.scanRepository, scanEngine, HeavyWorkQueue(Dispatchers.IO), mainScope)
  }

  private suspend fun libraryImport(
    file: File,
    title: String,
  ): String {
    tempFiles += file
    return (libraryRepo.import({ file.inputStream() }, "$title.pdf", file.length(), title) as ImportResult.Imported).bookId
  }

  private fun readerViewModel(bookId: String) =
    ReaderViewModel(
      bookId,
      app.library,
      app.bookText.documents,
      ReaderPreferences(context),
      SavedStateHandle(),
      persistScope,
      loadToc = { id, pages -> app.bookText.tableOfContents(id, pages) },
    )

  private fun factory(create: () -> ViewModel) =
    object : ViewModelProvider.Factory {
      @Suppress("UNCHECKED_CAST")
      override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
    }

  private fun photo(name: String): File {
    val bitmap = Bitmap.createBitmap(PHOTO_W, PHOTO_H, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.DKGRAY)
    for (y in 60 until PHOTO_H - 60) for (x in 40 until PHOTO_W - 40) bitmap.setPixel(x, y, Color.rgb(250, 248, 240))
    return File(context.cacheDir, "audit-$name-${UUID.randomUUID()}.jpg").apply {
      outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
      bitmap.recycle()
    }.also { tempFiles += it }
  }

  fun close() {
    InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
    runBlocking {
      persistJob.children.forEach { it.join() }
      books.forEach { app.library.delete(it) }
      app.scanRepository.deleteDraft(scanSession)
    }
    mainScope.cancel()
    libraryDb.close()
    booksDir.deleteRecursively()
    tempFiles.forEach { it.delete() }
  }

  /** The content of [screen], in the app's theme and in Turkish. */
  @Composable
  fun Host(screen: AuditScreen) {
    Turkish {
      when (screen) {
        AuditScreen.HOME -> TopLevel { Home(firstRun = false) }
        AuditScreen.HOME_FIRST_RUN -> TopLevel { Home(firstRun = true) }
        AuditScreen.LIBRARY -> TopLevel { Library() }
        AuditScreen.LIBRARY_DELETE_CONFIRM ->
          TopLevel {
            Library()
            val state by libraryViewModel.state.collectAsState()
            LibraryDialogs(libraryViewModel, state.items, pendingDelete = libraryFirstBook, onPendingDeleteChange = {})
          }
        AuditScreen.READER_PAGE, AuditScreen.READER_TOC, AuditScreen.READER_GO_TO_PAGE, AuditScreen.READER_BOOKMARKS -> Reader()
        AuditScreen.READER_EXIT_PROMPT -> {
          Reader()
          NarrationExitDialog(remember = false, onRememberChange = {}, onContinue = {}, onStop = {}, onStay = {})
        }
        AuditScreen.NARRATION_BAR -> NarrationBarInReader()
        AuditScreen.VOICE_SETTINGS -> {
          Reader()
          VoiceSettingsSheet(
            state = voiceState(),
            onSelect = {},
            onSpeed = {},
            onBookOnly = {},
            onReadMode = {},
            onPreview = {},
            onDownloadSourceVoice = {},
            onDismiss = {},
          )
        }
        AuditScreen.MISSING_VOICE -> {
          Reader()
          MissingVoiceDialog("Türkçe", 63_000_000L, R.string.voice_license_dfki, onDownload = {}, onDismiss = {})
        }
        AuditScreen.BOOK_LANGUAGE -> {
          Reader()
          val languages = app.catalogRepository.catalog.value.languageList
          BookLanguageDialog(languages, onChoose = { _, _ -> }, onDismiss = {}, currentLanguage = "en")
        }
        AuditScreen.PACK_DOWNLOAD -> {
          Reader()
          PackDownloadDialog(
            PackOffer(MissingPackKind.TRANSLATION, "en", listOf(PackPart("en", 31_000_000L), PackPart("tr", 29_000_000L))),
            languageName = { code -> Locale.forLanguageTag(code).getDisplayLanguage(TURKISH) },
            actions = PackDownloadActions(),
          )
        }
        AuditScreen.SETTINGS, AuditScreen.SETTINGS_ADVANCED -> Settings()
        AuditScreen.LANGUAGE_MANAGER -> {
          val scope = rememberCoroutineScope()
          val languages = remember { LanguageStateManager(scope, app.catalogRepository) }
          Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
              LanguageAssetManagerScreen(
                context = LocalContext.current,
                languageStateManager = languages,
                languageMetadataManager = app.languageMetadataManager,
                settingsManager = app.settingsManager,
                downloadManager = app.downloadManager,
              )
            }
          }
        }
        AuditScreen.LANGUAGE_SETUP -> {
          val scope = rememberCoroutineScope()
          val languages = remember { LanguageStateManager(scope, app.catalogRepository) }
          NoLanguagesScreen(
            settingsManager = app.settingsManager,
            onDone = {},
            onSettings = {},
            onLibrary = {},
            languageStateManager = languages,
            languageMetadataManager = app.languageMetadataManager,
            downloadManager = app.downloadManager,
          )
        }
        AuditScreen.TRANSLATOR -> TopLevel(libraryTab = false) { MainScreenPreview() }
        AuditScreen.HOW_TO_USE -> HowToUseScreen(onBack = {})
        AuditScreen.LICENSES -> LicensesScreen(onBack = {})
        AuditScreen.STORAGE ->
          StorageContent(
            state = StorageUiState(snapshot = storageSample()),
            onBack = {},
            onManagePacks = {},
            onRequestClear = {},
            onConfirmClear = {},
            onDismissClear = {},
          )
        AuditScreen.CAMERA_PERMISSION -> Scanner(deniedGate)
        AuditScreen.SCAN_CAPTURE -> Scanner(grantedGate)
        AuditScreen.SCAN_DRAFTS -> ScanDraftsScreen(onResume = {}, onNew = {}, onBack = {})
        AuditScreen.SCAN_EDITOR ->
          PageEditorScreen(
            viewModel = editorViewModel,
            onAddCapture = {},
            onAddGallery = {},
            onExport = {},
            onRecapture = {},
            onPreview = {},
            onBack = {},
          )
        AuditScreen.SCAN_EXPORT -> ExportSheet(sessionId = scanSession, onBack = {}, onOpenBook = {})
        AuditScreen.SCAN_REVIEW -> ReviewContent(reviewState(), {}, { _, _ -> }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {}, {}, {})
        else -> Text("${screen.pending}")
      }
    }
  }

  /** Storage sizes with a long title, an empty cache and large numbers, as a full library shows them. */
  private fun storageSample() =
    StorageSnapshot(
      books =
        listOf(
          BookStorage(
            "a",
            "Osmanlı Devleti'nin Kuruluşundan Yıkılışına Kadar Geçen Altı Yüzyılın Kısa Tarihi",
            48_200_000,
            3_100_000,
            9_800_000,
          ),
          BookStorage("b", "Kısa", 1_200_000, 0, 0),
        ),
      packBytes = 1_850_000_000,
      draftCount = 2,
      draftBytes = 36_000_000,
      freeBytes = 7_400_000_000,
      databaseBytes = 214_000_000,
    )

  @Composable
  private fun TopLevel(
    libraryTab: Boolean = true,
    content: @Composable () -> Unit,
  ) {
    TopLevelNavigation(libraryTabSelected = libraryTab, onLibrary = {}, onTranslate = {}, content = content)
  }

  @Composable
  private fun Home(firstRun: Boolean) {
    val items =
      listOf(
        LibraryItem("b1", TITLE, 40, 17, 42, null),
        LibraryItem("b2", "Eski Kütüphane", 1, 0, 0, null, BookOrigin.SCAN),
        LibraryItem("b3", "Şehir Haritaları", 2, 1, 50, null),
      )
    HomeContent(
      continueBook = if (firstRun) null else ContinueBook("b1", TITLE, null, 42, 18, 40),
      library = if (firstRun) LibraryUiState(isEmpty = true) else LibraryUiState(items = items, isEmpty = false, scanDrafts = 1),
      queryText = "",
      onQueryChange = {},
      packOffer =
        if (firstRun) {
          dev.davidv.translator.library.home.PackOffer(
            PackDownload(48_000_000L),
            PackDownload(60_000_000L),
          )
        } else {
          null
        },
      nowPlaying = null,
      onPlayPause = {},
      onContinue = {},
      onOpenBook = {},
      onDeleteBook = {},
      onAddBook = {},
      onScanDocument = {},
      onHandwriting = {},
      onOpenScanDrafts = {},
      onSettings = {},
      onDownloadPair = {},
      onCancelPair = {},
      onRetryPair = {},
      onDownloadVoice = {},
      onCancelVoice = {},
      onRetryVoice = {},
      onChooseLanguage = {},
    )
  }

  @Composable
  private fun Library() {
    LibraryScreen(libraryViewModel, onOpenBook = {}, onBack = {}, onScan = {}, onOpenScanDrafts = {})
  }

  @Composable
  private fun Reader() {
    ReaderScreen(readerViewModel, onBack = {}, onRemoveFromLibrary = {}, onOpenLanguageManager = {}, textViewModel = { _, _, _, _ -> null })
  }

  /** The narration bar where the reader puts it: the bottom bar, at most 35 % of the height. */
  @Composable
  private fun NarrationBarInReader() {
    BoxWithConstraints {
      val barMaxHeight = maxHeight * NARRATION_BAR_SHARE
      Scaffold(
        bottomBar = {
          NarrationBar(
            state =
              NarrationUiState(
                bookId = outlinedBook,
                bookTitle = TITLE,
                voiceLanguage = "tr",
                readMode = ReadMode.TRANSLATION,
                chapters = true,
                snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING),
              ),
            chip = null,
            canReadFromSelection = false,
            chaptersAvailable = true,
            autoPageTurn = true,
            onAutoPageTurn = {},
            onPlayPause = {},
            onPreviousSentence = {},
            onNextSentence = {},
            onPreviousPage = {},
            onNextPage = {},
            onSpeed = {},
            onVoiceMenu = {},
            onSleep = {},
            onChip = {},
            onReadFromSelection = {},
            maxHeight = barMaxHeight,
            modifier = Modifier.navigationBarsPadding(),
          )
        },
      ) { padding -> Box(Modifier.fillMaxSize().padding(padding)) }
    }
  }

  @Composable
  private fun Settings() {
    val settings by app.settingsManager.settings.collectAsState()
    SettingsScreen(
      settings = settings,
      sourceLanguages = emptyList(),
      targetLanguages = emptyList(),
      catalog = app.catalogRepository.catalog.value,
      adblockDownload = null,
      adblockInstalled = false,
      onSettingsChange = {},
      onDefaultTargetLanguageSelected = {},
      onManageLanguages = {},
      onDownloadAdblockSupport = {},
      onCancelAdblockDownload = {},
      onDeleteAdblockSupport = {},
      onHowToUse = {},
    )
  }

  private val grantedGate: CameraGate = { modifier, _, content -> Box(modifier) { content() } }

  private val deniedGate: CameraGate = { modifier, onGallery, content ->
    CameraPermissionGateContent(
      CameraPermissionUi.SETTINGS_ONLY,
      LocalContext.current.getString(R.string.scan_camera_permission_rationale),
      onAllow = {},
      onOpenSettings = {},
      onGallery = onGallery,
      modifier = modifier,
      content = content,
    )
  }

  @Composable
  private fun Scanner(gate: CameraGate) {
    ScanCaptureScreen(
      sessionId = scanSession,
      onOpenEditor = null,
      onBack = {},
      initialKind = ScanKind.DOCUMENT,
      viewModel = viewModel(key = "audit-scan", factory = ScanCaptureViewModel.factory()),
      cameraGate = gate,
    )
  }

  private fun voiceState(): VoiceSheetState {
    val voices =
      listOf(
        VoiceOptionUi("tr-pack", "tr-1", "Türkçe kadın sesi", VoiceGender.FEMALE, R.string.voice_license_dfki, "tr"),
        VoiceOptionUi("tr-pack", "tr-2", "Türkçe erkek sesi", VoiceGender.MALE, R.string.voice_license_dfki, "tr"),
      )
    return VoiceSheetState(
      bookId = outlinedBook,
      voices = voices,
      selected = voices.first(),
      speed = 1.0f,
      bookOnly = false,
      readMode = ReadMode.TRANSLATION,
      originalAvailable = true,
      sourceLanguage = "en",
      previewing = false,
      originalVoiceDownload = VoiceDownloadOffer("en", "İngilizce", "en-pack", 17_000_000L, null),
    )
  }

  private fun reviewState(): ReviewUiState {
    fun quad(
      l: Float,
      t: Float,
      r: Float,
      b: Float,
    ) = DocumentQuad(DocumentPoint(l, t), DocumentPoint(r, t), DocumentPoint(r, b), DocumentPoint(l, b))
    val line =
      RecognizedLine(
        listOf(
          RecognizedWord("Bugün", quad(60f, 120f, 200f, 170f), 0.9f, WordLevel.OK),
          RecognizedWord("kütüphaneye", quad(220f, 120f, 450f, 170f), 0.6f, WordLevel.CHECK),
          RecognizedWord("gttm", quad(470f, 120f, 560f, 170f), 0.3f, WordLevel.UNREADABLE),
        ),
        TextDirection.LTR,
        "latin",
        0.6f,
        quad(60f, 120f, 560f, 170f),
      )
    return ReviewUiState(
      loaded = true,
      page = 1,
      pageCount = SCAN_PAGES,
      hasRecognition = true,
      image = reviewImage,
      width = PHOTO_W,
      height = PHOTO_H,
      lines = listOf(line, line),
      selected = WordRef(0, 1),
      flags = 2,
      totalFlags = 4,
      reviewState = ReviewState.PARTIAL,
    )
  }

  companion object {
    const val TITLE = "Yolculuk ve Dönüş"
    private const val SCAN_PAGES = 2
    private const val PHOTO_W = 600
    private const val PHOTO_H = 800
    private const val NARRATION_BAR_SHARE = 0.35f
    private val TURKISH = Locale.forLanguageTag("tr-TR")

    @Volatile private var instance: AuditFixtures? = null

    fun get(context: Context): AuditFixtures = instance ?: synchronized(this) { instance ?: AuditFixtures(context).also { instance = it } }

    fun closeIfOpen() {
      synchronized(this) {
        instance?.close()
        instance = null
      }
    }
  }
}

/** Shows [content] with Turkish resources, as the app's main language. */
@Composable
internal fun Turkish(content: @Composable () -> Unit) {
  val base = LocalContext.current
  val turkish = remember(base) { turkishContext(base) }
  CompositionLocalProvider(LocalContext provides turkish, LocalConfiguration provides turkish.resources.configuration) {
    TranslatorTheme { content() }
  }
}

private fun turkishContext(base: Context): Context {
  val config = Configuration(base.resources.configuration).apply { setLocale(Locale.forLanguageTag("tr-TR")) }
  val resources = base.createConfigurationContext(config).resources
  return object : ContextWrapper(base) {
    override fun getResources(): Resources = resources
  }
}
