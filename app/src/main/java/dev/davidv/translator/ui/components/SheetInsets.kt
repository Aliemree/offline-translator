package dev.davidv.translator.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The top insets a full-height modal bottom sheet pads itself with, so its drag handle and title
 * stay below the status bar and any top cutout. The sheet is its own edge-to-edge window, and
 * before Android 15 that window can report no status bar inset although the bar covers it, so the
 * host window's status bar height is a lower bound. Read it in the composition that opens the
 * sheet, where [LocalView] is the host window's view.
 */
@Composable
fun sheetTopInsets(): WindowInsets {
  val view = LocalView.current
  val hostTop =
    ViewCompat
      .getRootWindowInsets(view)
      ?.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
      ?.top ?: 0
  return WindowInsets.statusBars
    .union(WindowInsets.displayCutout)
    .only(WindowInsetsSides.Top)
    .union(WindowInsets(top = hostTop))
}
