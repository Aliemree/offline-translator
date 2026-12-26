package dev.davidv.translator.library.home

import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.ui.screens.StartScreen
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryAnchorTest {
  @Test
  fun homeLaunchReturnsToTheHomeLibrary() {
    assertEquals(HOME_ROUTE, libraryAnchorRoute(StartScreen.Home))
    assertEquals(LIBRARY_ROUTE, libraryAnchorRoute(StartScreen.Main))
    assertEquals(LIBRARY_ROUTE, libraryAnchorRoute(StartScreen.LiveCamera))
  }

  @Test
  fun homeScanOpensTheScannerDirectlyAboveHome() {
    assertEquals(listOf("scan?kind=DOCUMENT"), homeScanRoutes(ScanKind.DOCUMENT))
    assertEquals(listOf("scan?kind=HANDWRITING"), homeScanRoutes(ScanKind.HANDWRITING))
  }
}
