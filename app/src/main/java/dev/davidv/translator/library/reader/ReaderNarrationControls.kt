package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.segmentPage
import dev.davidv.translator.library.narration.ui.MissingVoiceDialog
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationErrorActions
import dev.davidv.translator.library.narration.ui.VoiceSettingsRoute
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.SegmentSelection

/** Keeps the reader's [ReaderNarrationController] of one book across configuration changes. */
private class ReaderNarrationControllerHolder(
  bookId: String,
  narration: ReaderNarrationPorts,
) : ViewModel() {
  val controller = ReaderNarrationController(bookId, narration, viewModelScope)
}

/** The [ReaderNarrationController] of the reader of [bookId], kept across configuration changes. */
@Composable
internal fun rememberReaderNarrationController(
  bookId: String,
  narration: ReaderNarrationPorts,
): ReaderNarrationController = viewModel(key = "reader-narration-$bookId") { ReaderNarrationControllerHolder(bookId, narration) }.controller

/**
 * The narration bar of the reader of [bookId] with what it opens: the voice settings, the missing
 * voice download (narration starts again at the same place once the voice is installed) and the
 * book language choice ([onChooseLanguage]) when narration cannot tell the language.
 *
 * [state] is the app-wide narration; while it narrates another book (or none) the bar shows this
 * book as stopped: play starts this book at the reader's page, the page buttons turn the reader
 * ([onTurnPage]) without audio and the sentence buttons are disabled. What the bar asks goes to
 * [controller], kept across rotation; its messages appear in [snackbar]. Every
 * request that moves narration makes the reader follow it again ([follow]). A missing pack is
 * offered through [text]'s own download, without changing the panels the user chose; once that
 * download ends, narration stopped for the pack starts again.
 */
@Composable
internal fun ReaderNarrationControls(
  controller: ReaderNarrationController,
  state: NarrationUiState,
  bookId: String,
  follow: FollowController,
  chip: FollowChip?,
  autoPageTurn: Boolean,
  onAutoPageTurn: (Boolean) -> Unit,
  readerPage: Int,
  pageCount: Int,
  selection: SegmentSelection?,
  text: BookTextViewModel?,
  snackbar: SnackbarHostState,
  maxHeight: Dp,
  onChip: () -> Unit,
  onChooseLanguage: () -> Unit,
  onOpenLanguageManager: () -> Unit,
  onTurnPage: (Int) -> Unit,
) {
  val context = LocalContext.current
  val voice by controller.voice.collectAsStateWithLifecycle()
  val chooseLanguage by rememberUpdatedState(onChooseLanguage)
  var showVoice by rememberSaveable(bookId) { mutableStateOf(false) }
  val bound = state.bookId == bookId
  val shown = if (bound) state else NarrationUiState()

  LaunchedEffect(controller) { controller.askLanguage.collect { chooseLanguage() } }
  // A pack download that ends without failing may have installed the pack narration stopped for.
  LaunchedEffect(controller, text) {
    var running = false
    text?.packDownload?.collect { download ->
      if (running && download is PackDownload.Idle) controller.packInstalled()
      running = download is PackDownload.Running
    }
  }
  LaunchedEffect(controller) {
    controller.messages.collect { message ->
      val text =
        when (message) {
          ReaderNarrationMessage.CommandFailed -> context.getString(R.string.narration_command_failed)
          ReaderNarrationMessage.Blocked -> context.getString(R.string.narration_blocked)
          ReaderNarrationMessage.NoFocus -> context.getString(R.string.narration_no_focus)
          is ReaderNarrationMessage.NoVoicePack -> context.getString(R.string.voice_no_pack, message.languageName)
        }
      snackbar.showSnackbar(text)
    }
  }

  val offer = voice?.offer
  if (voice?.dialog == true && offer != null) {
    MissingVoiceDialog(
      languageName = offer.languageName,
      sizeBytes = offer.sizeBytes,
      licenseRes = offer.licenseRes,
      onDownload = controller::downloadVoice,
      onDismiss = controller::dismissVoiceDialog,
    )
  }
  if (showVoice) {
    VoiceSettingsRoute(
      bookId = bookId,
      onDismiss = { showVoice = false },
      onChooseLanguage = {
        showVoice = false
        onChooseLanguage()
      },
    )
  }

  // Each request that moves narration also makes the reader follow it again.
  fun moving(request: () -> Unit) {
    follow.resume()
    request()
  }

  // A page move turns only the reader while this book is not narrated; then nothing is followed.
  fun pageMove(request: () -> Unit) = if (bound) moving(request) else request()
  val readFrom = selection?.segmentId?.let { id -> segmentPage(id)?.let { NarrationStart(it, id) } }
  NarrationBar(
    state = shown,
    chip = chip,
    canReadFromSelection = readFrom != null,
    chaptersAvailable = bound && state.chapters,
    autoPageTurn = autoPageTurn,
    onAutoPageTurn = onAutoPageTurn,
    onPlayPause = { moving { controller.playPause(readerPage) } },
    onPreviousSentence = { moving(controller::previousSentence) },
    onNextSentence = { moving(controller::nextSentence) },
    onPreviousPage = { pageMove { controller.previousPage(readerPage, pageCount, onTurnPage) } },
    onNextPage = { pageMove { controller.nextPage(readerPage, pageCount, onTurnPage) } },
    onSpeed = { showVoice = true },
    onVoiceMenu = { showVoice = true },
    onSleep = controller::sleep,
    onChip = onChip,
    onReadFromSelection = {
      readFrom?.let { at ->
        moving { controller.start(at) }
        // The sentence is now narrated and marked as such; the selection and its offer have done their job.
        text?.clearSelection()
      }
    },
    modifier = Modifier.navigationBarsPadding(),
    voiceDownload = voice?.download,
    maxHeight = maxHeight,
    sentenceControlsEnabled = bound,
    errorActions =
      NarrationErrorActions(
        onRetry = { moving(controller::retry) },
        onReadOriginal = { moving(controller::readOriginal) },
        onDownloadPack = {
          val missing = shown.snapshot.error as? NarrationError.MissingPack
          if (text == null || missing == null) onOpenLanguageManager() else text.downloadPack(missing.kind, missing.sourceLanguage)
        },
        onDownloadVoice = controller::onVoiceAction,
        onChooseLanguage = onChooseLanguage,
      ),
  )
}
