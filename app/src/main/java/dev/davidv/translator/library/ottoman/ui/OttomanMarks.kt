package dev.davidv.translator.library.ottoman.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import uniffi.bindings.WordLevel

/**
 * Amber on light surfaces and a light amber on dark ones, chosen from the surface itself so the
 * reader's own night mode is followed as well as the system's.
 */
private val CHECK_LIGHT = Color(0xFF8A5A00)
private val CHECK_DARK = Color(0xFFFFCA28)

/** Surfaces darker than this luminance count as dark. */
private const val DARK_SURFACE = 0.5f

/**
 * The color of a `CHECK` (amber) or `UNREADABLE` (the theme's error red) mark; `OK` words carry no
 * mark. Color never carries the meaning alone: each mark also has its symbol next to the word
 * ([markSymbol]) and a spoken label for screen readers.
 */
@Composable
@ReadOnlyComposable
internal fun markColor(level: WordLevel): Color? =
  when (level) {
    WordLevel.CHECK -> if (MaterialTheme.colorScheme.surface.luminance() < DARK_SURFACE) CHECK_DARK else CHECK_LIGHT
    WordLevel.UNREADABLE -> MaterialTheme.colorScheme.error
    WordLevel.OK -> null
  }
