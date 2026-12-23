package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize

/**
 * Lays out [content] in a window of [size] on any test device. The density is lowered so that
 * [size] fits the space available, the way the platform scales a larger window down; the content
 * sees exactly [size] in dp. The compose-ui-test version of the Compose BOM in use has no
 * `DeviceConfigurationOverride.ForcedSize`.
 */
@Composable
fun ForcedSize(
  size: DpSize,
  content: @Composable () -> Unit,
) {
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val scale = minOf(constraints.maxWidth / size.width.value, constraints.maxHeight / size.height.value)
    val fontScale = LocalDensity.current.fontScale
    CompositionLocalProvider(LocalDensity provides Density(scale, fontScale)) {
      Box(Modifier.size(size)) { content() }
    }
  }
}
