package dev.davidv.translator.storage

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.R
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.ErrorView
import dev.davidv.translator.errors.UserError
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.SegmentTranslationEntity
import dev.davidv.translator.ui.screens.SETTINGS_STORAGE_ROW_TAG
import dev.davidv.translator.ui.screens.SettingsScreen
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File

/**
 * The Storage screen is reached from Settings and from the full-disk error, shows each book's
 * sizes, asks before it clears translations, and a pack download that would fill the disk never
 * starts.
 */
@RunWith(AndroidJUnit4::class)
class StorageScreenTest {
  @get:Rule
  val compose = createComposeRule()

  @get:Rule
  val tmp = TemporaryFolder()

  private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TranslatorApplication
  private lateinit var db: OkumaHaneDatabase

  @Before
  fun setUp() {
    app.ensureServicesInitialized()
    db = OkumaHaneDatabase.inMemory(app)
    runBlocking {
      db.bookDao().insert(BookEntity("a", "Saklı Bahçe", "a.pdf", "sha-a", 0, 1, 0, null, null))
      db.segmentTranslationDao().upsertAll(listOf(SegmentTranslationEntity("a", 0, 0, "h", "en>tr", "v1", "bir çeviri")))
    }
  }

  @After
  fun tearDown() {
    db.close()
  }

  private fun sizes(): StorageSizes {
    val files = tmp.newFolder("files")
    return StorageSizes(db, File(files, "books"), { files }, tmp.newFolder("scan"), usableBytes = { 5_000_000_000 })
  }

  @Test
  fun storageOpensFromSettingsAndDiskFullError() {
    val sizes = sizes()
    compose.setContent {
      TranslatorTheme {
        val nav = rememberNavController()
        NavHost(navController = nav, startDestination = "settings") {
          composable("settings") {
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
              onStorage = { nav.navigate(STORAGE_ROUTE) },
            )
          }
          composable("disk-full") {
            ErrorView(UserError.DISK_FULL, emptyList(), onAction = { if (it == ErrorAction.OPEN_STORAGE) nav.navigate(STORAGE_ROUTE) })
          }
          composable(STORAGE_ROUTE) {
            val viewModel = remember { StorageViewModel(sizes) }
            StorageScreen(viewModel = viewModel, onBack = { nav.popBackStack() }, onManagePacks = {})
          }
        }
        // The test switches to the error host after the Settings path is checked.
        diskFullHost = { nav.navigate("disk-full") }
      }
    }

    compose.onNodeWithTag(SETTINGS_STORAGE_ROW_TAG).performScrollTo().performClick()
    compose.waitUntil(5_000) { compose.onAllNodesWithTag("storage-book:a").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithText("Saklı Bahçe").assertIsDisplayed()

    // Clearing asks first; nothing is deleted until the reader says yes.
    compose.onNodeWithTag("storage-clear-book:a").performClick()
    compose.onNodeWithTag(STORAGE_CONFIRM_TAG).assertIsDisplayed()
    assertEquals(1, runBlocking { db.segmentTranslationDao().find("a", 0, "en>tr", "v1").size })
    compose.onNodeWithTag("storage-confirm-delete").performClick()
    compose.waitUntil(5_000) { runBlocking { db.segmentTranslationDao().find("a", 0, "en>tr", "v1").isEmpty() } }
    compose.waitForIdle()
    compose.onNodeWithTag("storage-clear-book:a").assertIsNotEnabled()

    // The full-disk error's first action opens the same screen.
    compose.runOnIdle { diskFullHost() }
    compose.onNodeWithText(app.getString(R.string.error_action_open_storage)).performClick()
    compose.waitUntil(5_000) { compose.onAllNodesWithTag(STORAGE_SCREEN_TAG).fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun downloadDoesNotStartWithoutSpace() {
    val paths = FilePathManager(app, MutableStateFlow(AppSettings()))
    val catalog = CatalogRepository.open(app, paths)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // The source does not exist: a download that started would fail as "not installed", not as a full disk.
    val missing = File(tmp.root, "missing.fst").toURI().toString()
    val manager =
      DownloadManager(
        app,
        scope,
        catalog,
        paths,
        SettingsManager(app),
        AdblockManager(paths),
        wordListUrl = missing,
        wordListBytes = 1_000_000,
        usableSpace = { 50L * 1024 * 1024 },
      )
    try {
      manager.enqueue(DownloadRequest.WordList)
      compose.waitUntil(5_000) { manager.state.value[DownloadId.WordList] is DownloadStatus.Failed }
      val failed = manager.state.value[DownloadId.WordList] as DownloadStatus.Failed
      assertTrue(failed.reason, failed.reason.contains(app.getString(R.string.library_error_storage)))
    } finally {
      scope.cancel()
    }
  }

  private var diskFullHost: () -> Unit = {}
}
