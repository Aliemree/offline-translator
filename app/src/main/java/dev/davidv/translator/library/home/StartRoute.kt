package dev.davidv.translator.library.home

import android.content.Intent
import androidx.navigation.NavController
import dev.davidv.translator.MainActivity
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.ui.screens.StartScreen

/** The library-first home screen. */
const val HOME_ROUTE = "home"

/** The upstream translator. */
const val MAIN_ROUTE = "main"

/** Language setup, shown in place of the translator while no language pair is installed. */
const val SETUP_ROUTE = "no_languages"

const val LIVE_CAMERA_ROUTE = "live_camera"

/**
 * The first route. Books are read without any language pack, so the home screen never waits for
 * setup; the translator and the camera need a pair and open the setup until one is installed.
 */
fun startRouteFor(
  screen: StartScreen,
  hasPair: Boolean,
): String =
  when (screen) {
    StartScreen.Home -> HOME_ROUTE
    StartScreen.Main -> translateTabRoute(hasPair)
    StartScreen.LiveCamera -> if (hasPair) LIVE_CAMERA_ROUTE else SETUP_ROUTE
  }

/** Where the Translate tab leads: the upstream translator, or the setup while no pair is installed. */
fun translateTabRoute(hasPair: Boolean): String = if (hasPair) MAIN_ROUTE else SETUP_ROUTE

/**
 * The Library tab: returns to the home screen at the root of the back stack. Nothing is pushed,
 * so the back stack holds exactly one home entry and Back from it leaves the app.
 */
fun navigateToLibraryTab(navController: NavController) {
  if (!navController.popBackStack(HOME_ROUTE, inclusive = false)) {
    navController.navigate(HOME_ROUTE) { launchSingleTop = true }
  }
}

/**
 * The Translate tab: the translator, or the setup while no pair is installed, directly above the
 * home screen. Tapping it again keeps the open translator.
 */
fun navigateToTranslateTab(
  navController: NavController,
  hasPair: Boolean,
) {
  navController.navigate(translateTabRoute(hasPair)) {
    popUpTo(HOME_ROUTE) { inclusive = false }
    launchSingleTop = true
  }
}

/**
 * The start screen for a launch of the main activity. A launch that hands the translator text or
 * a file to translate opens the translator, so the shared input is on screen at once; the camera
 * shortcut opens the camera; every other launch opens the home screen.
 */
fun startScreenForLaunch(
  action: String?,
  translatorInput: Boolean,
): StartScreen =
  when {
    action == MainActivity.ACTION_OPEN_LIVE_CAMERA -> StartScreen.LiveCamera
    translatorInput && action == Intent.ACTION_SEND -> StartScreen.Main
    else -> StartScreen.Home
  }

/** The library screen of a launch that did not start on the home screen. */
const val LIBRARY_ROUTE = "library"

/**
 * Where scans, finished books and opened books return to: the home screen, which holds the
 * library, when the launch started there; otherwise the library screen. A home launch thus never
 * shows a second library screen under another layout.
 */
fun libraryAnchorRoute(screen: StartScreen): String = if (screen == StartScreen.Home) HOME_ROUTE else LIBRARY_ROUTE

/**
 * The scanner route. Without [kind] it is the library's "Scan" entry (the unfinished scans when
 * there are any, else a new document scan); with [kind] it starts a new scan of that kind.
 */
fun scanRoute(kind: ScanKind?): String = if (kind == null) "scan" else "scan?kind=${kind.name}"

/**
 * The kind of new scan a home scan action starts, or null while [drafts] unfinished scans wait:
 * then the action opens the unfinished scans, which offer to continue one or start a new scan,
 * so a scan left halfway is never hidden behind an empty new one.
 */
fun homeScanKind(
  kind: ScanKind,
  drafts: Int,
): ScanKind? = if (drafts > 0) null else kind

/**
 * The routes the home screen's scan actions push, in order. The home screen is the library anchor
 * ([libraryAnchorRoute]), so the scanner opens directly above it and Back from the scanner, the
 * export and the finished book returns home. Without [kind] the route is the scanner's entry
 * ([scanRoute]), which lists the unfinished scans.
 */
fun homeScanRoutes(kind: ScanKind?): List<String> = listOf(scanRoute(kind))

/** Opens a new scan of [kind], or the unfinished scans when [kind] is null, along [homeScanRoutes]. */
fun openScanFromHome(
  navController: NavController,
  kind: ScanKind?,
) {
  homeScanRoutes(kind).forEach { navController.navigate(it) }
}
