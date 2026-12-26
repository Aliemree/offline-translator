package dev.davidv.translator.library.narration.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationNote
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.SkipReason
import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.SleepTimer
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.reader.FollowChip
import dev.davidv.translator.library.reader.failureReasonText
import dev.davidv.translator.library.text.MissingPackKind
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ceil

/** Smallest touch target of a bar control. */
private val MIN_TOUCH_TARGET = 48.dp

/**
 * The ring around the play button while narration is getting ready. It is as large as the touch
 * target, so it runs on the bar's surface outside the 40 dp filled button and is never hidden in
 * the button's own color.
 */
private val PROGRESS_SIZE = 48.dp
private val PROGRESS_STROKE = 3.dp

/** Statuses in which play was asked for and no sentence is heard yet. */
private val WAITING = setOf(NarrationStatus.PREPARING, NarrationStatus.BUFFERING)

private const val FULL_PERCENT = 100f

/**
 * At least [MIN_TOUCH_TARGET] wide and tall at any density: the minimum is rounded up to whole
 * pixels, where a plain size minimum rounds to the nearest pixel and can end below 48 dp.
 */
private fun Modifier.touchTarget(): Modifier =
  layout { measurable, constraints ->
    val min = ceil(MIN_TOUCH_TARGET.toPx()).toInt()
    val placeable =
      measurable.measure(
        constraints.copy(
          minWidth = constraints.constrainWidth(maxOf(constraints.minWidth, min)),
          minHeight = constraints.constrainHeight(maxOf(constraints.minHeight, min)),
        ),
      )
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
  }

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
 * The sentence controls are disabled when [sentenceControlsEnabled] is false (the book is not
 * narrated, so there is no sentence to move from).
 *
 * Above them: the [chip] that brings the reader back to the narrated sentence, "Read from this
 * sentence" when [canReadFromSelection], the error that stopped narration with its actions
 * ([errorActions]), a note when the book language is unknown or still being worked out, and a
 * note line for pages and sentences that were passed over. While a missing voice downloads
 * ([voiceDownload]) its progress replaces the download button; a failed download offers to try
 * again.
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
  nowMs: () -> Long = SystemClock::elapsedRealtime,
  sentenceControlsEnabled: Boolean = true,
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
        BarIcon(R.drawable.chevron_left, R.string.narration_previous_page, "narration-prev-page", onClick = onPreviousPage)
        val sentences = sentenceControlsEnabled
        BarIcon(R.drawable.skip_previous, R.string.narration_prev_sentence, "narration-prev-sentence", sentences, onPreviousSentence)
        PlayButton(snapshot, onPlayPause)
        BarIcon(R.drawable.skip_next, R.string.narration_next_sentence, "narration-next-sentence", sentences, onNextSentence)
        BarIcon(R.drawable.chevron_right, R.string.narration_next_page, "narration-next-page", onClick = onNextPage)
        SpeedButton(snapshot.speed, onSpeed)
        VoiceMenu(autoPageTurn, onAutoPageTurn, onVoiceMenu)
        SleepMenu(snapshot.sleep, chaptersAvailable, onSleep, nowMs)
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
  if (state.snapshot.status in WAITING) PreparingLine()
  ErrorLine(state, errorActions, voiceDownload)
  if (state.resolvingLanguage) LanguageLine()
  NoteLine(state.snapshot)
  if ((state.snapshot.seekTarget ?: state.snapshot.active)?.guessedReading == true) GuessedReadingLine()
}

/**
 * Says that the Ottoman readings being spoken were made without the lexicon pack and are
 * estimates. A polite live region, so TalkBack reads it once when it appears.
 */
@Composable
private fun GuessedReadingLine() {
  Text(
    stringResource(R.string.narration_note_guessed_readings),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 2.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }
        .testTag("narration-guessed-note"),
  )
}

/**
 * Says that the voice is getting ready after play, which can take many seconds when the voice was
 * released from memory during a long pause. A polite live region, so TalkBack reads it once.
 */
@Composable
private fun PreparingLine() {
  Text(
    stringResource(R.string.narration_preparing),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurface,
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 2.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }
        .testTag("narration-preparing"),
  )
}

/** Says that narration waits while the book's language is worked out from its pages. */
@Composable
private fun LanguageLine() {
  Text(
    stringResource(R.string.narration_resolving_language),
    style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).testTag("narration-resolving-language"),
  )
}

@Composable
private fun PlayButton(
  snapshot: NarrationSnapshot,
  onPlayPause: () -> Unit,
) {
  val running = snapshot.status in RUNNING
  val waiting = snapshot.status in WAITING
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
    if (waiting) {
      CircularProgressIndicator(
        Modifier.size(PROGRESS_SIZE).testTag("narration-play-progress"),
        color = MaterialTheme.colorScheme.primary,
        strokeWidth = PROGRESS_STROKE,
      )
    }
  }
}

@Composable
private fun BarIcon(
  icon: Int,
  label: Int,
  tag: String,
  enabled: Boolean = true,
  onClick: () -> Unit,
) {
  IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.touchTarget().testTag(tag)) {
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

/**
 * The sleep timer control. While a timer runs it shows what it waits for ("Uyku: 12 dk", redrawn
 * each minute from [nowMs], the clock of the timer's deadline) and the menu marks the choice that
 * set it; "Off" is marked while none runs.
 */
@Composable
private fun SleepMenu(
  timer: SleepTimer?,
  chaptersAvailable: Boolean,
  onSleep: (SleepChoice?) -> Unit,
  nowMs: () -> Long,
) {
  var open by remember { mutableStateOf(false) }
  var now by remember { mutableLongStateOf(nowMs()) }
  LaunchedEffect(timer) {
    now = nowMs()
    if (timer !is SleepTimer.AtTime) return@LaunchedEffect
    while (true) {
      delay(untilNextMinuteChange(timer.deadlineMs, now))
      now = nowMs()
    }
  }
  val status =
    when (val shown = sleepStatus(timer, now)) {
      null -> null
      is SleepStatus.MinutesLeft -> stringResource(R.string.narration_sleep_left, shown.minutes)
      SleepStatus.EndOfPage -> stringResource(R.string.narration_sleep_left_page)
      SleepStatus.EndOfChapter -> stringResource(R.string.narration_sleep_left_chapter)
    }
  val selected = sleepSelection(timer)
  val off = stringResource(R.string.narration_sleep_off)
  Box {
    TextButton(
      onClick = { open = true },
      modifier = Modifier.touchTarget().testTag("narration-sleep").semantics { stateDescription = status ?: off },
    ) {
      Icon(
        painterResource(R.drawable.bedtime),
        contentDescription = stringResource(R.string.narration_sleep),
        tint = if (status != null) MaterialTheme.colorScheme.primary else LocalContentColor.current,
      )
      if (status != null) {
        Text(status, modifier = Modifier.padding(start = 4.dp).testTag("narration-sleep-status"))
      }
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      val choose = { choice: SleepChoice? ->
        open = false
        onSleep(choice)
      }
      for (minutes in SleepChoice.Minutes.CHOICES) {
        SleepItem(stringResource(R.string.narration_sleep_minutes, minutes), selected == SleepChoice.Minutes(minutes), "sleep-$minutes") {
          choose(SleepChoice.Minutes(minutes))
        }
      }
      SleepItem(stringResource(R.string.narration_sleep_page), selected == SleepChoice.EndOfPage, "sleep-page") {
        choose(SleepChoice.EndOfPage)
      }
      if (chaptersAvailable) {
        SleepItem(stringResource(R.string.narration_sleep_chapter), selected == SleepChoice.EndOfChapter, "sleep-chapter") {
          choose(SleepChoice.EndOfChapter)
        }
      }
      SleepItem(off, timer == null, "sleep-off") { choose(null) }
    }
  }
}

/** One sleep menu choice; the [selected] one carries a check mark and is announced as selected. */
@Composable
private fun SleepItem(
  label: String,
  selected: Boolean,
  tag: String,
  onClick: () -> Unit,
) {
  DropdownMenuItem(
    text = { Text(label) },
    onClick = onClick,
    trailingIcon = {
      if (selected) Icon(painterResource(R.drawable.check_plain), contentDescription = null, modifier = Modifier.testTag("$tag-check"))
    },
    modifier = Modifier.testTag(tag).semantics { this.selected = selected },
  )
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
      is NarrationError.MissingPack ->
        if (error.isOttomanTranslation()) {
          stringResource(R.string.pane_ottoman_translation_unavailable)
        } else {
          stringResource(R.string.narration_error_missing_pack)
        }
      is NarrationError.TranslationFailed -> stringResource(R.string.narration_error_translation)
      is NarrationError.OttomanReadingFailed -> stringResource(R.string.narration_error_ottoman_reading)
      is NarrationError.PageUnreadable ->
        stringResource(R.string.narration_error_page, error.pageIndex + 1, stringResource(failureReasonText(error.reason)))
      NarrationError.RepeatedSynthesisFailure -> stringResource(R.string.narration_error_repeated)
      NarrationError.AudioOutputFailed -> stringResource(R.string.narration_error_audio)
    }
  // The message and its actions share one line when they fit, so a wide screen in landscape keeps
  // its height for the book; on a narrow screen the actions wrap under the message.
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth().testTag("narration-error-line"),
  ) {
    Text(
      message,
      color = MaterialTheme.colorScheme.error,
      style = MaterialTheme.typography.bodyMedium,
      modifier =
        Modifier
          .align(Alignment.CenterVertically)
          .padding(horizontal = 8.dp)
          .testTag(if (error == null) "narration-language" else "narration-error")
          .semantics { liveRegion = LiveRegionMode.Polite },
    )
    val action = Modifier.align(Alignment.CenterVertically)
    when (error) {
      null -> ActionButton(R.string.reader_source_language, "narration-choose-language", actions.onChooseLanguage, action)
      is NarrationError.NoVoice -> VoiceDownloadAction(voiceDownload, actions.onDownloadVoice, action)
      // The catalog has no translation pack from Ottoman Turkish, so only another language helps.
      is NarrationError.MissingPack ->
        if (error.isOttomanTranslation()) {
          ActionButton(R.string.reader_source_language, "narration-choose-language", actions.onChooseLanguage, action)
        } else {
          ActionButton(R.string.pane_download_pack, "narration-download-pack", actions.onDownloadPack, action)
        }
      is NarrationError.TranslationFailed -> {
        ActionButton(R.string.narration_retry, "narration-retry", actions.onRetry, action)
        ActionButton(R.string.narration_source_original, "narration-read-original", actions.onReadOriginal, action)
      }
      else -> ActionButton(R.string.narration_retry, "narration-retry", actions.onRetry, action)
    }
  }
}

/** The missing voice's download: its progress while it runs, else a button to start or retry it. */
@Composable
private fun VoiceDownloadAction(
  download: VoicePackDownload?,
  onDownload: () -> Unit,
  modifier: Modifier = Modifier,
) {
  when (download) {
    is VoicePackDownload.Running ->
      Column(modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("narration-voice-progress")) {
        Text(stringResource(R.string.voice_downloading, download.percent), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(progress = { download.percent / FULL_PERCENT }, modifier = Modifier.fillMaxWidth())
      }
    VoicePackDownload.Failed -> ActionButton(R.string.voice_download_failed, "narration-download-voice-retry", onDownload, modifier)
    null -> ActionButton(R.string.missing_voice_download, "narration-download-voice", onDownload, modifier)
  }
}

@Composable
private fun ActionButton(
  label: Int,
  tag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  TextButton(onClick = onClick, modifier = modifier.touchTarget().testTag(tag)) { Text(stringResource(label)) }
}

/**
 * The pages passed over, the count of sentences that could not be read and the count of quotations
 * passed over in silence (Arabic script no voice reads), on one line.
 */
@Composable
private fun NoteLine(snapshot: NarrationSnapshot) {
  val parts = ArrayList<String>()
  snapshot.notes.lastOrNull()?.let { parts += noteText(it) }
  val quotes = snapshot.skipped.count { it.reason == SkipReason.QUOTE }
  val unread = snapshot.skipped.size - quotes
  if (unread > 0) parts += stringResource(R.string.narration_note_skipped, unread)
  if (quotes > 0) parts += pluralStringResource(R.plurals.narration_note_quotes, quotes, quotes)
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
    is NarrationError.OttomanReadingFailed -> stringResource(R.string.narration_reason_ottoman_reading)
    is NarrationError.PageUnreadable -> stringResource(failureReasonText(reason.reason))
    else -> stringResource(R.string.pane_failure_internal)
  }

/** True when the missing pack is a translation from Ottoman Turkish, which the catalog never has. */
private fun NarrationError.MissingPack.isOttomanTranslation(): Boolean =
  kind == MissingPackKind.TRANSLATION && AppLanguages.isOttoman(sourceLanguage)
