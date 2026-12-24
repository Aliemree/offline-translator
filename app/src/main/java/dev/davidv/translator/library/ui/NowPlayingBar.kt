package dev.davidv.translator.library.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState

private val SHOWN = setOf(NarrationStatus.PREPARING, NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PAUSED)
private val RUNNING = setOf(NarrationStatus.PREPARING, NarrationStatus.PLAYING, NarrationStatus.BUFFERING)

/** Whether the library shows the bar for [state]: a book is bound and is being read or paused. */
internal fun showsNowPlaying(state: NarrationUiState?): Boolean = state?.bookId != null && state.snapshot.status in SHOWN

/** Whether play/pause on the bar pauses (true) or resumes (false) [state]. */
internal fun nowPlayingRunning(state: NarrationUiState): Boolean = state.snapshot.status in RUNNING

/**
 * The book read aloud in the background, shown at the bottom of the library: its title, one
 * play/pause button and an open button that returns to the book. A tap on the title opens the
 * book too. Hidden while no book is being read or paused.
 */
@Composable
internal fun NowPlayingBar(
  state: NarrationUiState?,
  onPlayPause: () -> Unit,
  onOpen: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  if (state == null || !showsNowPlaying(state)) return
  val bookId = state.bookId ?: return
  val running = nowPlayingRunning(state)
  val openLabel = stringResource(R.string.library_now_playing_open)
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    tonalElevation = 3.dp,
    modifier = modifier.fillMaxWidth().testTag("library-now-playing"),
  ) {
    Row(
      modifier = Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      FilledIconButton(
        onClick = onPlayPause,
        modifier = Modifier.size(56.dp).testTag("library-now-playing-toggle"),
      ) {
        Icon(
          painterResource(if (running) R.drawable.pause else R.drawable.play_arrow),
          contentDescription = stringResource(if (running) R.string.narration_pause else R.string.library_now_playing_resume),
        )
      }
      Column(
        modifier =
          Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = openLabel, role = Role.Button) { onOpen(bookId) },
        verticalArrangement = Arrangement.Center,
      ) {
        Text(
          stringResource(if (running) R.string.library_now_playing else R.string.library_now_paused),
          style = MaterialTheme.typography.labelLarge,
        )
        Text(
          state.bookTitle.orEmpty(),
          style = MaterialTheme.typography.titleMedium,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.testTag("library-now-playing-title"),
        )
      }
      TextButton(
        onClick = { onOpen(bookId) },
        modifier = Modifier.heightIn(min = 48.dp).testTag("library-now-playing-open"),
      ) {
        Text(openLabel, maxLines = 1)
      }
    }
  }
}
