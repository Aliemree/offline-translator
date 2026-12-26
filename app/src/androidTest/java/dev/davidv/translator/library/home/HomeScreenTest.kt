package dev.davidv.translator.library.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.assertTouchTargetAtLeast
import dev.davidv.translator.library.data.BookOrigin
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.ui.LibraryItem
import dev.davidv.translator.library.ui.LibraryUiState
import dev.davidv.translator.ui.screens.StartScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The home screen's content, actions and navigation. The navigation tests run the app's own route
 * helpers ([startRouteFor], [navigateToLibraryTab], [navigateToTranslateTab], [openScanFromHome],
 * [scanRoute]) in a NavHost with the app's route patterns and stand-in screens.
 */
@RunWith(AndroidJUnit4::class)
class HomeScreenTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val clicks = mutableListOf<String>()
  private val appName = context.getString(R.string.app_name)
  private val fontResolver = createFontFamilyResolver(context)

  private val book = ContinueBook("b1", "Dr. Jekyll ve Mr. Hyde", null, 42, 118, 280)
  private val items =
    listOf(
      LibraryItem("b1", "Dr. Jekyll ve Mr. Hyde", 280, 117, 42, null),
      LibraryItem("b2", "Robinson Crusoe", 342, 11, 4, null, BookOrigin.SCAN),
    )
  private val fullLibrary = LibraryUiState(items = items, isEmpty = false, scanDrafts = 2)

  @Composable
  private fun Home(
    continueBook: ContinueBook? = book,
    library: LibraryUiState = fullLibrary,
    packOffer: PackOffer? = null,
  ) {
    HomeContent(
      continueBook = continueBook,
      library = library,
      queryText = "",
      onQueryChange = {},
      packOffer = packOffer,
      nowPlaying = null,
      onPlayPause = {},
      onContinue = { clicks += "continue:$it" },
      onOpenBook = { clicks += "open:$it" },
      onDeleteBook = { clicks += "delete:$it" },
      onAddBook = { clicks += "add" },
      onScanDocument = { clicks += "scan:${ScanKind.DOCUMENT}" },
      onHandwriting = { clicks += "scan:${ScanKind.HANDWRITING}" },
      onOpenScanDrafts = { clicks += "drafts" },
      onSettings = { clicks += "settings" },
      onDownloadPair = { clicks += "download" },
      onCancelPair = { clicks += "cancel-pair" },
      onRetryPair = { clicks += "retry-pair" },
      onDownloadVoice = { clicks += "voice" },
      onCancelVoice = { clicks += "cancel-voice" },
      onRetryVoice = { clicks += "retry-voice" },
      onChooseLanguage = { clicks += "other" },
      onCloseInstalled = { clicks += "close-installed" },
    )
  }

  /** Lays [content] out at exactly [size] dp and [fontScale], whatever the test device. */
  @Composable
  private fun Sized(
    size: DpSize,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
  ) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
      val scale = minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value)
      forcedDensity = scale
      CompositionLocalProvider(LocalDensity provides Density(scale, fontScale)) {
        // The forced size is the app area: the test device's own system bars are not taken off it.
        Box(Modifier.size(size).consumeWindowInsets(WindowInsets.safeDrawing)) { content() }
      }
    }
  }

  private var forcedDensity = 1f

  private fun heightDp(tag: String): Float =
    composeRule
      .onNodeWithTag(tag)
      .fetchSemanticsNode()
      .boundsInRoot.height / forcedDensity

  private fun scrollTo(tag: String) {
    composeRule.onNodeWithTag("home-list").performScrollToNode(hasTestTag(tag))
  }

  @Test
  fun homeShownWithoutLanguagePacks() {
    composeRule.setContent {
      Sized(PHONE) { Home(continueBook = null, library = LibraryUiState(isEmpty = true), packOffer = OFFER) }
    }
    // First run: the pack card comes first, reading stays possible.
    composeRule.onNodeWithTag("home-pack-card").assertIsDisplayed()
    composeRule.onNodeWithTag("home-pack-download").performClick()
    scrollTo("home-welcome")
    composeRule.onNodeWithTag("home-welcome").assertIsDisplayed()
    scrollTo("home-add-book")
    composeRule.onNodeWithTag("home-add-book").performClick()
    scrollTo("library-empty")
    composeRule.onNodeWithTag("library-empty").assertIsDisplayed()
    assertEquals(listOf("download", "add"), clicks)
  }

  @Test
  fun packCardGoesBelowContinueWhenBooksExist() {
    composeRule.setContent { Sized(PHONE) { Home(packOffer = OFFER) } }
    val continueTop = composeRule.onNodeWithTag("home-continue-card").fetchSemanticsNode().boundsInRoot.top
    scrollTo("home-pack-card")
    val packTop = composeRule.onNodeWithTag("home-pack-card").fetchSemanticsNode().boundsInRoot.top
    assertTrue("pack card $packTop must sit below the continue card $continueTop", packTop > continueTop)
  }

  @Test
  fun cameraShortcutWithoutPairOpensSetup() {
    lateinit var nav: NavHostController
    composeRule.setContent {
      nav = rememberNavController()
      AppGraph(nav, startRouteFor(StartScreen.LiveCamera, hasPair = false))
    }
    composeRule.onNodeWithTag("route-$SETUP_ROUTE").assertIsDisplayed()
  }

  @Test
  fun continueOpensReaderAtSavedPage() {
    composeRule.setContent { Sized(TABLET) { Home() } }
    val progress = context.getString(R.string.library_pages_progress, 118, 280, 42)
    composeRule.onNode(hasText(progress) and hasAnyAncestor(hasTestTag("home-continue-card"))).assertIsDisplayed()
    val continueButton = composeRule.onNodeWithTag("home-continue").fetchSemanticsNode()
    val name = continueButton.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    assertEquals(listOf(context.getString(R.string.home_continue_reading_named, book.title)), name)
    composeRule.onNodeWithTag("home-continue").performClick()
    assertEquals(listOf("continue:b1"), clicks)
  }

  @Test
  fun quickActionsOpenImportAndScanner() {
    composeRule.setContent { Sized(TABLET) { Home() } }
    composeRule.onNodeWithTag("home-add-book").performClick()
    composeRule.onNodeWithTag("home-scan-document").performClick()
    composeRule.onNodeWithTag("home-scan-handwriting").performClick()
    assertEquals(listOf("add", "scan:DOCUMENT", "scan:HANDWRITING"), clicks)
  }

  @Test
  fun scanRouteWithoutArgsUnchanged() {
    lateinit var nav: NavHostController
    composeRule.setContent {
      nav = rememberNavController()
      AppGraph(nav, HOME_ROUTE)
    }
    // The library's "Scan" entry navigates to the bare route: no kind, the scanner's default.
    composeRule.runOnIdle { nav.navigate(scanRoute(null)) }
    composeRule.onNodeWithTag("scan-kind-default").assertIsDisplayed()
    composeRule.runOnIdle { nav.popBackStack() }
    composeRule.runOnIdle { openScanFromHome(nav, ScanKind.HANDWRITING) }
    composeRule.onNodeWithTag("scan-kind-HANDWRITING").assertIsDisplayed()
    // Back from a scan started on the home screen returns home; there is no second library.
    composeRule.runOnIdle { nav.popBackStack() }
    composeRule.onNodeWithTag("route-$HOME_ROUTE").assertIsDisplayed()
  }

  @Test
  fun exportedBookBackNeverLeavesAnEmptyStack() {
    lateinit var nav: NavHostController
    composeRule.setContent {
      nav = rememberNavController()
      AppGraph(nav, HOME_ROUTE)
    }
    composeRule.runOnIdle {
      openScanFromHome(nav, ScanKind.DOCUMENT)
      nav.navigate("scan/s1/export")
      // The export's own call for a finished book, above the library anchor of a home launch.
      nav.navigate("reader/b1") { popUpTo(libraryAnchorRoute(StartScreen.Home)) }
    }
    composeRule.onNodeWithTag("route-reader").assertIsDisplayed()
    composeRule.runOnIdle { assertTrue(nav.popBackStack()) }
    composeRule.onNodeWithTag("route-$HOME_ROUTE").assertIsDisplayed()
    // A reader opened from home returns to home.
    composeRule.runOnIdle { nav.navigate("reader/b1") }
    composeRule.runOnIdle { assertTrue(nav.popBackStack()) }
    composeRule.onNodeWithTag("route-$HOME_ROUTE").assertIsDisplayed()
  }

  @Test
  fun translateTabKeepsUpstreamMain() {
    lateinit var nav: NavHostController
    composeRule.setContent {
      nav = rememberNavController()
      AppGraph(nav, HOME_ROUTE, hasPair = true)
    }
    composeRule.onNodeWithTag("nav-translate").performClick()
    composeRule.onNodeWithTag("route-$MAIN_ROUTE").assertIsDisplayed()
    composeRule.onNodeWithTag("nav-library").performClick()
    composeRule.onNodeWithTag("route-$HOME_ROUTE").assertIsDisplayed()
    // One home entry and nothing below it: a single Back leaves the app.
    composeRule.runOnIdle {
      assertEquals(HOME_ROUTE, nav.currentDestination?.route)
      assertNull(nav.previousBackStackEntry)
    }
    // Tapping the selected Library tab again pushes nothing.
    composeRule.onNodeWithTag("nav-library").performClick()
    composeRule.runOnIdle { assertNull(nav.previousBackStackEntry) }
    // Translate twice keeps one translator above home.
    composeRule.onNodeWithTag("nav-translate").performClick()
    composeRule.onNodeWithTag("nav-translate").performClick()
    composeRule.runOnIdle {
      assertEquals(MAIN_ROUTE, nav.currentDestination?.route)
      assertEquals(HOME_ROUTE, nav.previousBackStackEntry?.destination?.route)
      assertTrue(nav.popBackStack())
      assertNull(nav.previousBackStackEntry)
    }
  }

  @Test
  fun emptyLibraryNeverShownBeforeTheBooksLoad() {
    val library = mutableStateOf(LibraryUiState(loaded = false))
    val continueBook = mutableStateOf<ContinueBook?>(null)
    composeRule.setContent { Sized(PHONE) { Home(continueBook = continueBook.value, library = library.value, packOffer = OFFER) } }
    // Room has not answered yet: nothing that depends on the book list is on screen.
    for (tag in listOf("home-welcome", "library-empty", "home-pack-card", "library-search")) {
      assertEquals(tag, 0, composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size)
    }
    composeRule.onNodeWithTag("home-add-book").assertIsDisplayed()
    composeRule.runOnIdle {
      library.value = fullLibrary
      continueBook.value = book
    }
    composeRule.onNodeWithTag("home-continue-card").assertIsDisplayed()
    assertEquals(0, composeRule.onAllNodesWithTag("home-welcome").fetchSemanticsNodes().size)
    assertEquals(0, composeRule.onAllNodesWithTag("library-empty").fetchSemanticsNodes().size)
    // With books, the pack card comes after the continue card, never first.
    val continueTop = composeRule.onNodeWithTag("home-continue-card").fetchSemanticsNode().boundsInRoot.top
    scrollTo("home-pack-card")
    assertTrue(composeRule.onNodeWithTag("home-pack-card").fetchSemanticsNode().boundsInRoot.top > continueTop)
  }

  @Test
  fun packCardShowsProgressAndAFailureThatStays() {
    val offer =
      PackOffer(
        pair = PackDownload(30_670_000L, progress = 0.42f),
        voice = PackDownload(60_000_000L, failed = true),
      )
    composeRule.setContent { Sized(TABLET) { Home(continueBook = null, library = LibraryUiState(isEmpty = true), packOffer = offer) } }
    val percent = context.getString(R.string.home_pack_downloading_percent, 42)
    composeRule.onNode(hasText(percent)).assertIsDisplayed()
    composeRule.onNodeWithTag("home-pack-download-cancel").performClick()
    composeRule.onNodeWithTag("home-pack-voice-failed").assertIsDisplayed()
    composeRule.onNodeWithTag("home-pack-voice-retry").performClick()
    assertEquals(0, composeRule.onAllNodesWithTag("home-pack-download").fetchSemanticsNodes().size)
    assertEquals(listOf("cancel-pair", "retry-voice"), clicks)
    composeRule.onNodeWithTag("home-pack-download-cancel").assertTouchTargetAtLeast(48.dp)
    composeRule.onNodeWithTag("home-pack-voice-retry").assertTouchTargetAtLeast(48.dp)
  }

  @Test
  fun welcomeShowsTheThreeFirstSteps() {
    composeRule.setContent { Sized(TABLET) { Home(continueBook = null, library = LibraryUiState(isEmpty = true)) } }
    for (step in 1..3) composeRule.onNodeWithTag("home-welcome-step-$step").assertExists()
  }

  @Test
  fun installedPairIsConfirmedAndTheVoiceOfferStays() {
    val offer = PackOffer(pair = null, voice = PackDownload(63_000_000L), installed = true)
    composeRule.setContent { Sized(PHONE) { Home(continueBook = null, library = LibraryUiState(isEmpty = true), packOffer = offer) } }
    composeRule.onNodeWithTag("home-pack-installed").assertIsDisplayed()
    composeRule.onNodeWithTag("home-pack-voice").performClick()
    composeRule.onNodeWithTag("home-pack-close").performClick()
    assertEquals(listOf("voice", "close-installed"), clicks)
    composeRule.onNodeWithTag("home-pack-close").assertTouchTargetAtLeast(48.dp)
  }

  @Test
  fun voiceDownloadStaysOnTheCardAfterThePairIsInstalled() {
    val voice = mutableStateOf(PackDownload(17_000_000L, progress = 0.3f))
    composeRule.setContent {
      Sized(PHONE) { Home(continueBook = null, library = LibraryUiState(isEmpty = true), packOffer = PackOffer(null, voice.value)) }
    }
    composeRule.onNode(hasText(context.getString(R.string.home_voice_title))).assertIsDisplayed()
    composeRule.onNode(hasText(context.getString(R.string.home_voice_downloading_percent, 30))).assertIsDisplayed()
    // The pair is installed: no translation explanation and no language list on this card.
    assertEquals(0, composeRule.onAllNodes(hasText(context.getString(R.string.home_pack_title))).fetchSemanticsNodes().size)
    assertEquals(0, composeRule.onAllNodes(hasText(context.getString(R.string.home_pack_body))).fetchSemanticsNodes().size)
    assertEquals(0, composeRule.onAllNodesWithTag("home-pack-other").fetchSemanticsNodes().size)
    composeRule.onNodeWithTag("home-pack-voice-cancel").performClick()
    composeRule.runOnIdle { voice.value = PackDownload(17_000_000L, failed = true) }
    composeRule.onNodeWithTag("home-pack-voice-failed").assertIsDisplayed()
    composeRule.onNodeWithTag("home-pack-voice-retry").performClick()
    assertEquals(listOf("cancel-voice", "retry-voice"), clicks)
  }

  @Test
  fun arrowTextsHaveSpokenNames() {
    val offer = mutableStateOf(OFFER)
    composeRule.setContent {
      Sized(TABLET) { Home(continueBook = null, library = LibraryUiState(isEmpty = true), packOffer = offer.value) }
    }
    // A screen reader hears words, not the arrow the screen shows.
    composeRule.onNode(hasContentDescription(context.getString(R.string.home_pack_body_spoken))).assertIsDisplayed()
    composeRule
      .onNode(hasTestTag("home-pack-download") and hasContentDescription(context.getString(R.string.home_pack_download_pair_spoken)))
      .assertIsDisplayed()
    composeRule.runOnIdle { offer.value = OFFER.copy(pair = PackDownload(30_670_000L, progress = 0.42f)) }
    composeRule.onNode(hasContentDescription(context.getString(R.string.home_pack_downloading_percent_spoken, 42))).assertIsDisplayed()
    composeRule.runOnIdle { offer.value = OFFER.copy(pair = PackDownload(30_670_000L, failed = true)) }
    composeRule.onNode(hasContentDescription(context.getString(R.string.home_pack_failed_spoken))).assertIsDisplayed()
    for (spoken in listOf(R.string.home_pack_body_spoken, R.string.home_pack_failed_spoken, R.string.home_download_confirm_title_spoken)) {
      assertTrue(context.getString(spoken), '\u2192' !in context.getString(spoken))
    }
  }

  @Test
  fun searchMovesToTheTopWhenFocusedOnAPhone() {
    val many = (1..12).map { LibraryItem("b$it", "Kitap $it", 100, 0, 0, null) }
    composeRule.setContent {
      Sized(PHONE) { Home(library = LibraryUiState(items = many, isEmpty = false, scanDrafts = 2)) }
    }
    scrollTo("library-search")
    composeRule.onNodeWithTag("library-search").performClick()
    composeRule.waitForIdle()
    val listTop = composeRule.onNodeWithTag("home-list").fetchSemanticsNode().boundsInRoot.top
    val searchTop = composeRule.onNodeWithTag("library-search").fetchSemanticsNode().boundsInRoot.top
    // The heading sits above the field; the field stays within the first 120 dp of the list.
    assertTrue("search at ${(searchTop - listTop) / forcedDensity} dp", (searchTop - listTop) / forcedDensity < 120f)
    composeRule.onNodeWithTag("library-item-b1").assertIsDisplayed()
  }

  @Test
  fun navigationLabelsFitAtFontScale2() {
    val size = mutableStateOf(TABLET)
    composeRule.setContent {
      Sized(size.value, fontScale = 2f) {
        TopLevelNavigation(libraryTabSelected = true, onLibrary = {}, onTranslate = {}) { Text("x") }
      }
    }
    for (case in listOf(TABLET, PHONE)) {
      composeRule.runOnIdle { size.value = case }
      composeRule.waitForIdle()
      for (label in listOf(R.string.nav_library, R.string.nav_translate)) {
        val node = composeRule.onNode(hasText(context.getString(label))).fetchSemanticsNode()
        assertFalse("$case ${context.getString(label)} cut", node.didOverflowWidth())
      }
    }
  }

  @Test
  fun translateTabWithoutPairOpensSetup() {
    lateinit var nav: NavHostController
    composeRule.setContent {
      nav = rememberNavController()
      AppGraph(nav, HOME_ROUTE, hasPair = false)
    }
    composeRule.onNodeWithTag("nav-translate").performClick()
    composeRule.onNodeWithTag("route-$SETUP_ROUTE").assertIsDisplayed()
  }

  @Test
  fun layoutMatchesMockupOnPhoneAndTablet() {
    val size = mutableStateOf(PHONE)
    composeRule.setContent { Sized(size.value) { Home(packOffer = null) } }
    // Phone portrait: one column, the main button and the three tiles on the first screen.
    composeRule.onNodeWithTag("home-list").assertIsDisplayed()
    for (tag in listOf("home-continue", "home-add-book", "home-scan-document", "home-scan-handwriting", "home-settings")) {
      composeRule.onNodeWithTag(tag).assertIsDisplayed()
      assertTrue("$tag ${heightDp(tag)} dp", heightDp(tag) >= 48f)
    }
    composeRule.runOnIdle { size.value = TABLET }
    composeRule.waitForIdle()
    // Tablet landscape: two panes, actions strip and library list beside the continue card.
    assertEquals(0, composeRule.onAllNodesWithTag("home-list").fetchSemanticsNodes().size)
    for (tag in listOf(
      "home-continue",
      "home-add-book",
      "home-scan-document",
      "home-scan-handwriting",
      "library-scan-drafts",
      "library-item-b2",
    )) {
      composeRule.onNodeWithTag(tag).assertIsDisplayed()
      assertTrue("$tag ${heightDp(tag)} dp", heightDp(tag) >= 48f)
    }
  }

  @Test
  fun fontScale2NoClipping() {
    val setup = mutableStateOf(PHONE to (null as PackOffer?))
    composeRule.setContent { Sized(setup.value.first, fontScale = 2f) { Home(packOffer = setup.value.second) } }
    for (case in listOf(PHONE to null, TABLET to null, PHONE to OFFER)) {
      composeRule.runOnIdle { setup.value = case }
      composeRule.waitForIdle()
      // Large type: the main button stays on the first screen, also with the pack card present.
      composeRule.onNodeWithTag("home-continue").assertIsDisplayed()
      assertTrue(heightDp("home-continue") >= 56f)
      val overflowing =
        composeRule
          .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult))
          .fetchSemanticsNodes()
          // The app name may end with an ellipsis at large type; it names nothing to tap.
          .filter { it.didOverflowWidth() && it.config.getOrNull(SemanticsProperties.Text)?.joinToString() != appName }
          .map { node ->
            val layout = node.layoutResults().first()
            "${node.config.getOrNull(SemanticsProperties.Text)?.joinToString()} " +
              "(box ${node.size.width} px, ${layout.lineCount} lines)"
          }
      assertEquals("${case.first}: text cut at the side", emptyList<String?>(), overflowing)
    }
  }

  @Test
  fun clippingCheckSeesACutLine() {
    composeRule.setContent {
      Box(Modifier.size(300.dp)) {
        Column {
          Text("Kitap ekle", softWrap = false, modifier = Modifier.width(40.dp).testTag("cut"))
          Text("okunuyor", modifier = Modifier.width(30.dp).testTag("broken"))
          Text("Kitap ekle", modifier = Modifier.width(100.dp).testTag("wrapped"))
        }
      }
    }
    assertTrue(composeRule.onNodeWithTag("cut").fetchSemanticsNode().didOverflowWidth())
    assertTrue(composeRule.onNodeWithTag("broken").fetchSemanticsNode().didOverflowWidth())
    assertFalse(composeRule.onNodeWithTag("wrapped").fetchSemanticsNode().didOverflowWidth())
  }

  private fun SemanticsNode.layoutResults(): List<TextLayoutResult> {
    val results = mutableListOf<TextLayoutResult>()
    config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
    return results
  }

  /**
   * Whether a reader sees this text cut: a one-line text whose full width does not fit its node
   * (clipped or ended with an ellipsis), a text that must not wrap shown on more than one line, or a
   * wrapped text broken inside a word ("okunuy/or").
   * The full width is measured again without a width limit: the node's own layout result reports
   * widths clamped to the width it was given.
   */
  private fun SemanticsNode.didOverflowWidth(): Boolean =
    layoutResults().any { layout ->
      val text = layout.layoutInput.text.text
      if (layout.lineCount == 1) {
        val input = layout.layoutInput
        val full = TextMeasurer(fontResolver, input.density, input.layoutDirection).measure(input.text, input.style, softWrap = false)
        full.size.width > size.width + 1
      } else if (!layout.layoutInput.softWrap) {
        // A text that must not wrap and does not fit its width can still be broken at a space (seen
        // at 160 dpi); its node keeps one line's height, so only the first line shows.
        true
      } else {
        (0 until layout.lineCount - 1).any { line ->
          val end = layout.getLineEnd(line)
          end in 1 until text.length && text[end - 1].isLetter() && text[end].isLetter()
        }
      }
    }

  /** The app's top-level and scan routes with stand-in screens, navigated by the app's helpers. */
  @Composable
  private fun AppGraph(
    nav: NavHostController,
    start: String,
    hasPair: Boolean = true,
  ) {
    NavHost(nav, startDestination = start) {
      val topLevel: @Composable (String, Boolean) -> Unit = { name, libraryTab ->
        TopLevelNavigation(
          libraryTabSelected = libraryTab,
          onLibrary = { navigateToLibraryTab(nav) },
          onTranslate = { navigateToTranslateTab(nav, hasPair) },
        ) { Text(name, Modifier.testTag("route-$name")) }
      }
      composable(HOME_ROUTE) { topLevel(HOME_ROUTE, true) }
      composable(MAIN_ROUTE) { topLevel(MAIN_ROUTE, false) }
      composable(SETUP_ROUTE) { topLevel(SETUP_ROUTE, false) }
      composable(LIVE_CAMERA_ROUTE) { Text("camera", Modifier.testTag("route-camera")) }
      composable(LIBRARY_ROUTE) { Text("library", Modifier.testTag("route-library")) }
      composable(
        "scan?kind={kind}",
        arguments =
          listOf(
            navArgument("kind") {
              type = NavType.StringType
              nullable = true
              defaultValue = null
            },
          ),
      ) { entry ->
        val kind = entry.arguments?.getString("kind") ?: "default"
        Text(kind, Modifier.testTag("scan-kind-$kind"))
      }
      composable("scan/{sessionId}/export") { Text("export", Modifier.testTag("route-export")) }
      composable("reader/{bookId}") { Text("reader", Modifier.testTag("route-reader")) }
    }
  }

  private companion object {
    val PHONE = DpSize(360.dp, 640.dp)
    val TABLET = DpSize(1006.dp, 600.dp)
    val OFFER = PackOffer(pair = PackDownload(48_000_000L), voice = PackDownload(60_000_000L))
  }
}
