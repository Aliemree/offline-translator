package dev.davidv.translator.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.reader.PageBitmapCache

/** What the live camera needs from the rest of the app while it is open. */
interface CameraSessionPorts {
  /** True while book narration plays or is getting ready to play. */
  fun narrationPlaying(): Boolean

  /** Keeps book narration paused while blocked; releasing the block never starts it again. */
  fun setNarrationBlocked(blocked: Boolean)

  /** Frees the book OCR models through the memory governor unless book work still needs them. */
  fun releaseBookOcr()
}

/** [CameraSessionPorts] backed by the application's narration and memory governor. */
internal class AppCameraSessionPorts(
  private val app: TranslatorApplication,
) : CameraSessionPorts {
  override fun narrationPlaying(): Boolean = app.narrationPlaying()

  override fun setNarrationBlocked(blocked: Boolean) = app.setNarrationBlocked(blocked)

  override fun releaseBookOcr() = app.releaseBookOcrWhenIdle()
}

/**
 * Holds the camera's claim on memory and speech for as long as the caller is composed: book
 * narration is paused and blocked, every page bitmap cache runs at half its budget and idle book
 * OCR models are freed, since live OCR loads its own models next to them. Leaving gives back the
 * cache budget and lifts the block without resuming narration.
 *
 * Returns whether to show that narration was paused; it is true only when narration was playing
 * on entry and survives recreation, so a rotation does not hide or repeat it.
 */
@Composable
fun rememberCameraSession(ports: CameraSessionPorts?): MutableState<Boolean> {
  val noteVisible = rememberSaveable { mutableStateOf(false) }
  DisposableEffect(ports) {
    if (ports?.narrationPlaying() == true) noteVisible.value = true
    ports?.setNarrationBlocked(true)
    PageBitmapCache.halve()
    ports?.releaseBookOcr()
    onDispose {
      PageBitmapCache.restore()
      ports?.setNarrationBlocked(false)
    }
  }
  return noteVisible
}

/** Tells the reader that book narration paused because the camera opened, with a close button. */
@Composable
fun CameraNarrationNote(
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = Color.Black.copy(alpha = 0.8f),
    contentColor = Color.White,
    shape = RoundedCornerShape(12.dp),
    modifier = modifier.widthIn(max = 600.dp).semantics { liveRegion = LiveRegionMode.Polite },
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      modifier = Modifier.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
    ) {
      Text(
        text = stringResource(R.string.camera_narration_paused),
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White,
        modifier = Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
      )
      IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
        Icon(
          painter = painterResource(R.drawable.cancel),
          contentDescription = stringResource(R.string.common_close),
          tint = Color.White,
        )
      }
    }
  }
}
