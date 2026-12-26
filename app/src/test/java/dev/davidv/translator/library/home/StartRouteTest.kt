package dev.davidv.translator.library.home

import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.MainActivity
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.ui.screens.StartScreen
import dev.davidv.translator.ui.screens.formatMegabytes
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which screen the app opens on and where the Translate tab leads, with and without a language pair. */
class StartRouteTest {
  @Test
  fun homeShownWithoutLanguagePacks() {
    assertEquals(HOME_ROUTE, startRouteFor(StartScreen.Home, hasPair = false))
    assertEquals(HOME_ROUTE, startRouteFor(StartScreen.Home, hasPair = true))
  }

  @Test
  fun cameraShortcutWithoutPairOpensSetup() {
    assertEquals(SETUP_ROUTE, startRouteFor(StartScreen.LiveCamera, hasPair = false))
    assertEquals(LIVE_CAMERA_ROUTE, startRouteFor(StartScreen.LiveCamera, hasPair = true))
  }

  @Test
  fun translateTabKeepsUpstreamMain() {
    assertEquals(MAIN_ROUTE, translateTabRoute(hasPair = true))
    assertEquals(SETUP_ROUTE, translateTabRoute(hasPair = false))
    assertEquals(MAIN_ROUTE, startRouteFor(StartScreen.Main, hasPair = true))
    assertEquals(SETUP_ROUTE, startRouteFor(StartScreen.Main, hasPair = false))
  }

  @Test
  fun launcherOpensHomeButSharedTextOpensTranslator() {
    assertEquals(StartScreen.Home, startScreenForLaunch(action = "android.intent.action.MAIN", translatorInput = false))
    assertEquals(StartScreen.Home, startScreenForLaunch(action = null, translatorInput = false))
    assertEquals(StartScreen.Main, startScreenForLaunch(action = "android.intent.action.SEND", translatorInput = true))
    assertEquals(
      StartScreen.LiveCamera,
      startScreenForLaunch(action = "dev.davidv.translator.OPEN_LIVE_CAMERA", translatorInput = false),
    )
  }

  @Test
  fun cameraShortcutLaunchWithoutPairEndsOnTheSetup() {
    val screen = startScreenForLaunch(action = MainActivity.ACTION_OPEN_LIVE_CAMERA, translatorInput = false)
    assertEquals(StartScreen.LiveCamera, screen)
    assertEquals(SETUP_ROUTE, startRouteFor(screen, hasPair = false))
    assertEquals(LIVE_CAMERA_ROUTE, startRouteFor(screen, hasPair = true))
  }

  @Test
  fun packCardFollowsTheDownloadState() {
    assertEquals(PackDownload(30_000_000L), packDownload(30_000_000L, null))
    assertEquals(PackDownload(30_000_000L, progress = 0f), packDownload(30_000_000L, DownloadStatus.Queued))
    assertEquals(PackDownload(30_000_000L, progress = 0.25f), packDownload(30_000_000L, DownloadStatus.Running(25, 100)))
    assertEquals(PackDownload(30_000_000L, failed = true), packDownload(30_000_000L, DownloadStatus.Failed("x")))
  }

  @Test
  fun scanRouteWithoutArgsUnchanged() {
    assertEquals("scan", scanRoute(null))
    assertEquals("scan?kind=DOCUMENT", scanRoute(ScanKind.DOCUMENT))
  }

  @Test
  fun homeScanActionsOfferUnfinishedScansFirst() {
    // With an unfinished scan, both scan actions open the list that offers to continue it.
    assertEquals(null, homeScanKind(ScanKind.DOCUMENT, drafts = 1))
    assertEquals(null, homeScanKind(ScanKind.HANDWRITING, drafts = 2))
    assertEquals(ScanKind.DOCUMENT, homeScanKind(ScanKind.DOCUMENT, drafts = 0))
    assertEquals(listOf("scan"), homeScanRoutes(null))
  }

  @Test
  fun twoPanesOnTabletLandscapeOneColumnOnPhone() {
    // Tab A9 landscape without system bars and the 80 dp rail; tablet portrait; phone both ways.
    assertEquals(true, homeTwoPane(926f, 528f))
    assertEquals(false, homeTwoPane(600f, 934f))
    assertEquals(false, homeTwoPane(360f, 568f))
    assertEquals(false, homeTwoPane(512f, 336f))
  }

  @Test
  fun packSizeMatchesTheLanguageSetup() {
    // The setup screen shows the Turkish pack of 30 670 000 bytes as "29 MB"; the confirmation must too.
    assertEquals("29 MB", formatMegabytes(30_670_000L))
    assertEquals("<1 MB", formatMegabytes(500_000L))
  }
}
