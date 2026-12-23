package dev.davidv.translator.library.narration.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationNote
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.reader.FollowChip
import dev.davidv.translator.library.reader.failureReasonText
import java.util.Locale

/** Smallest touch target of a bar control. */
private val MIN_TOUCH_TARGET = 48.dp

private val PROGRESS_SIZE = 40.dp

private const val FULL_PERCENT = 100f

private fun Modifier.touchTarget(): Modifier = sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET)

/** Statuses in which the play control pauses. */
private val RUNNING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

/**
 * What the bar's error and note actions do. [onRetry] starts narration again where it stopped,
 * [onReadOriginal] switches a foreign book to its original text and starts again, [onDownloadPack]
 * gets the pack a page needs, [onDownloadVoice] offers the missing voice pack again and
 * [onChooseLanguage] opens the book language choice.
 */
class NarrationErrorActions(
  val onRetry: () -> Unit = {},
  val onReadOriginal: () -> Unit = {},
  val onDownloadPack: () -> Unit = {},
  val onDownloadVoice: () -> Unit = {},
  val onChooseLanguage: () -> Unit = {},
)

/**
 * The reader's narration controls, shown under the reader. [state] is narration of this book;
 * the reader passes an empty state while another book is narrated, so play here starts this
 * book.
 *
 * Controls, each at least 48 dp with a spoken label: previous page, previous sentence,
 * play/pause, next sentence, next page, the speed ([onSpeed] opens the voice settings, where it
 * is stored), the voice menu (voice settings and the automatic page turning switch) and the sleep
 * timer menu ("end of chapter" only when [chaptersAvailable]). The controls wrap onto more lines
 * when the screen is narrow or the font large; the five movement controls come first, so play
 * and next sentence stay on the first line of a phone.
 *
 * Above them: the [chip] that brings the reader back to the narrated sentence, "Read from this
 * sentence" when [canReadFromSelection], the error that stopped narration with its actions
 * ([errorActions]), a note when the book language is unknown, and a note line for pages and
 * sentences that were passed over. While a missing voice downloads ([voiceDownload]) its
 * progress replaces the download button; a failed download offers to try again.
 *
 * The bar is at most [maxHeight] tall: the controls always show in full and the lines above them
 * scroll, so a phone at a large font keeps most of its height for the book.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NarrationBar(
  state: NarrationUiState,
  chip: FollowChip?,
  canReadFromSelection: Boolean,
  chaptersAvailable: Boolean,
  autoPageTurn: Boolean,
  onAutoPageTurn: (Boolean) -> Unit,
  onPlayPause: () -> Unit,
  onPreviousSentence: () -> Unit,
  onNextSentence: () -> Unit,
  onPreviousPage: () -> Unit,
  onNextPage: () -> Unit,
  onSpeed: () -> Unit,
  onVoiceMenu: () -> Unit,
  onSleep: (SleepChoice?) -> Unit,
  onChip: () -> Unit,
  onReadFromSelection: () -> Unit,
  modifier: Modifier = Modifier,
  errorActions: NarrationErrorActions = NarrationErrorActions(),
  voiceDownload: VoicePackDownload? = null,
  maxHeight: Dp = Dp.Unspecified,
) {
  val snapshot = state.snapshot
  Surface(tonalElevation = 3.dp, modifier = modifier.fillMaxWidth().testTag("narration-bar")) {
    Column(Modifier.heightIn(max = maxHeight).padding(horizontal = 8.dp, vertical = 4.dp)) {
      Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        BarLines(state, chip, canReadFromSelection, onChip, onReadFromSelection, errorActions, voiceDownload)
      }
      FlowRow(
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxWidth(),
      ) {
        BarIcon(R.drawable.chevron_left, R.string.narration_previous_page, "narration-prev-page", onPreviousPage)
        BarIcon(R.drawable.skip_previous, R.string.narration_prev_sentence, "narration-prev-sentence", onPreviousSentence)
        PlayButton(snapshot, onPlayPause)
        BarIcon(R.drawable.skip_next, R.string.narration_next_sentence, "narration-next-sentence", onNextSentence)
        BarIcon(R.drawable.chevron_right, R.string.narration_next_page, "narration-next-page", onNextPage)
        SpeedButton(snapshot.speed, onSpeed)
        VoiceMenu(autoPageTurn, onAutoPageTurn, onVoiceMenu)
        SleepMenu(snapshot.sleep != null, chaptersAvailable, onSleep)
      }
    }
  }
}

/** The lines above the controls: chip and "read from here", the error and the notes. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarLines(
  state: NarrationUiState,
  chip: FollowChip?,
  canReadFromSelection: Boolean,
  onChip: () -> Unit,
  onReadFromSelection: () -> Unit,
  errorActions: NarrationErrorActions,
  voiceDownload: VoicePackDownload?,
) {
  if (chip != null || canReadFromSelection) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
      if (chip != null) {
        FilledTonalButton(onClick = onChip, modifier = Modifier.touchTarget().testTag("narration-chip")) {
          Text(stringResource(if (chip == FollowChip.FOLLOW) R.string.narration_follow else R.string.narration_go_to_page))
        }
      }
      if (canReadFromSelection) {
        OutlinedButton(onClick = onReadFromSelection, modifier = Modifier.touchTarget().testTag("narration-read-here")) {
          Text(stringResource(R.string.narration_read_here))
        }
      }
    }
  }
  ErrorLine(state, errorActions, voiceDownload)
  NoteLine(state.snapshot)
}

@Composable
private fun PlayButton(
  snapshot: NarrationSnapshot,
  onPlayPause: () -> Unit,
) {
  val running = snapshot.status in RUNNING
  val waiting = snapshot.status == NarrationStatus.PREPARING || snapshot.status == NarrationStatus.BUFFERING
  val preparing = stringResource(R.string.narration_preparing)
  Box(contentAlignment = Alignment.Center) {
    FilledIconButton(
      onClick = onPlayPause,
      modifier =
        Modifier.touchTarget().testTag("narration-play").semantics {
          if (waiting) stateDescription = preparing
        },
    ) {
      Icon(
        painterResource(if (running) R.drawable.pause else R.drawable.play_arrow),
        contentDescription = stringResource(if (running) R.string.narration_pause else R.string.narration_play),
      )
    }
    if (waiting) CircularProgressIndicator(Modifier.size(PROGRESS_SIZE), strokeWidth = 2.dp)
  }
}

@Composable
private fun BarIcon(
  icon: Int,
  label: Int,
  tag: String,
  onClick: () -> Unit,
) {
  IconButton(onClick = onClick, modifier = Modifier.touchTarget().testTag(tag)) {
    Icon(painterResource(icon), contentDescription = stringResource(label))
  }
}

@Composable
private fun SpeedButton(
  speed: Float,
  onSpeed: () -> Unit,
) {
  val value = String.format(Locale.getDefault(), "%.1f", speed)
  TextButton(onClick = onSpeed, modifier = Modifier.touchTarget().testTag("narration-speed")) {
    Text(
      stringResource(R.string.narration_speed_value, value),
      modifier = Modifier.semantics { stateDescription = value },
    )
  }
}

/** Opens the voice settings and holds the automatic page turning switch. */
@Composable
private fun VoiceMenu(
  autoPageTurn: Boolean,
  onAutoPageTurn: (Boolean) -> Unit,
  onVoiceMenu: () -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  Box {
    BarIcon(R.drawable.volume_up, R.string.narration_voice_menu, "narration-voice") { open = true }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.narration_voice_settings)) },
        onClick = {
          open = false
          onVoiceMenu()
        },
        modifier = Modifier.testTag("narration-voice-settings"),
      )
      HorizontalDivider()
      DropdownMenuItem(
        text = { Text(stringResource(R.string.narration_auto_page)) },
        onClick = { onAutoPageTurn(!autoPageTurn) },
        trailingIcon = { Switch(checked = autoPageTurn, onCheckedChange = null) },
        modifier = Modifier.testTag("narration-auto-page").semantics { toggleableState = ToggleableState(autoPageTurn) },
      )
    }
  }
}

@Composable
private fun SleepMenu(
  active: Boolean,
  chaptersAvailable: Boolean,
  onSleep: (SleepChoice?) -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  val on = stringResource(R.string.narration_sleep_on)
  val off = stringResource(R.string.narration_sleep_off)
  Box {
    IconButton(
      onClick = { open = true },
      modifier = Modifier.touchTarget().testTag("narration-sleep").semantics { stateDescription = if (active) on else off },
    ) {
      Icon(
        painterResource(R.drawable.bedtime),
        contentDescription = stringResource(R.string.narration_sleep),
        tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current,
      )
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      val choose = { choice: SleepChoice? ->
        open = false
        onSleep(choice)
      }
      for (minutes in SleepChoice.Minutes.CHOICES) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.narration_sleep_minutes, minutes)) },
          onClick = { choose(SleepChoice.Minutes(minutes)) },
          modifier = Modifier.testTag("sleep-$minutes"),
        )
      }
      DropdownMenuItem(
        text = { Text(stringResource(R.string.narration_sleep_page)) },
        onClick = { choose(SleepChoice.EndOfPage) },
        modifier = Modifier.testTag("sleep-page"),
      )
      if (chaptersAvailable) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.narration_sleep_chapter)) },
          onClick = { choose(SleepChoice.EndOfChapter) },
          modifier = Modifier.testTag("sleep-chapter"),
        )
      }
      DropdownMenuItem(
        text = { Text(off) },
        onClick = { choose(null) },
        modifier = Modifier.testTag("sleep-off"),
      )
    }
  }
}

/**
 * The error that stopped narration, with what can be done about it, or the note that the book
 * language is unknown. Read out by screen readers when it appears.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ErrorLine(
  state: NarrationUiState,
  actions: NarrationErrorActions,
  voiceDownload: VoicePackDownload?,
) {
  val snapshot = state.snapshot
  val error = snapshot.error
  val languageUnknown = error == null && state.bookId != null && state.voiceLanguage == null && snapshot.status == NarrationStatus.IDLE
  if (error == null && !languageUnknown) return
  val message =
    when (error) {
      null -> stringResource(R.string.narration_language_unknown)
      is NarrationError.NoVoice -> stringResource(R.string.missing_voice_title)
      is NarrationError.MissingPack -> stringResource(R.string.narration_error_missing_pack)
      is NarrationError.TranslationFailed -> stringResource(R.string.narration_error_translation)
      is NarrationError.PageUnreadable ->
        stringResource(R.string.narration_error_page, error.pageIndex + 1, stringResource(failureReasonText(error.reason)))
      NarrationError.RepeatedSynthesisFailure -> stringResource(R.string.narration_error_repeated)
      NarrationError.AudioOutputFailed -> stringResource(R.string.narration_error_audio)
    }
  Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
    Text(
      message,
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier =
        Modifier
          .padding(horizontal = 8.dp)
          .testTag(if (error == null) "narration-language" else "narration-error")
          .semantics { liveRegion = LiveRegionMode.Polite },
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      when (error) {
        null -> ActionButton(R.string.reader_source_language, "narration-choose-language", actions.onChooseLanguage)
        is NarrationError.NoVoice -> VoiceDownloadAction(voiceDownload, actions.onDownloadVoice)
        is NarrationError.MissingPack -> ActionButton(R.string.pane_download_pack, "narration-download-pack", actions.onDownloadPack)
        is NarrationError.TranslationFailed -> {
          ActionButton(R.string.narration_retry, "narration-retry", actions.onRetry)
          ActionButton(R.string.narration_source_original, "narration-read-original", actions.onReadOriginal)
        }
        else -> ActionButton(R.string.narration_retry, "narration-retry", actions.onRetry)
      }
    }
  }
}

/** The missing voice's download: its progress while it runs, else a button to start or retry it. */
@Composable
private fun VoiceDownloadAction(
  download: VoicePackDownload?,
  onDownload: () -> Unit,
) {
  when (download) {
    is VoicePackDownload.Running ->
      Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("narration-voice-progress")) {
        Text(stringResource(R.string.voice_downloading, download.percent), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { download.percent / FULL_PERCENT }, modifier = Modifier.fillMaxWidth())
      }
    VoicePackDownload.Failed -> ActionButton(R.string.voice_download_failed, "narration-download-voice-retry", onDownload)
    null -> ActionButton(R.string.missing_voice_download, "narration-download-voice", onDownload)
  }
}

@Composable
private fun ActionButton(
  label: Int,
  tag: String,
  onClick: () -> Unit,
) {
  TextButton(onClick = onClick, modifier = Modifier.touchTarget().testTag(tag)) { Text(stringResource(label)) }
}

/** The pages passed over and the count of sentences that could not be read, on one line. */
@Composable
private fun NoteLine(snapshot: NarrationSnapshot) {
  val parts = ArrayList<String>()
  snapshot.notes.lastOrNull()?.let { parts += noteText(it) }
  if (snapshot.skipped.isNotEmpty()) parts += stringResource(R.string.narration_note_skipped, snapshot.skipped.size)
  if (parts.isEmpty()) return
  Text(
    parts.joinToString(" · "),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).testTag("narration-note"),
  )
}

@Composable
private fun noteText(note: NarrationNote): String =
  when (note) {
    is NarrationNote.NoTextPages ->
      if (note.first == note.last) {
        stringResource(R.string.narration_note_no_text_one, note.first + 1)
      } else {
        stringResource(R.string.narration_note_no_text, note.first + 1, note.last + 1)
      }
    is NarrationNote.PageSkipped -> stringResource(R.string.narration_note_page_skipped, note.pageIndex + 1, skipReasonText(note.reason))
  }

@Composable
private fun skipReasonText(reason: NarrationError): String =
  when (reason) {
    is NarrationError.MissingPack -> stringResource(R.string.narration_reason_missing_pack)
    is NarrationError.TranslationFailed -> stringResource(R.string.narration_reason_translation)
    is NarrationError.PageUnreadable -> stringResource(failureReasonText(reason.reason))
    else -> stringResource(R.string.pane_failure_internal)
  }
