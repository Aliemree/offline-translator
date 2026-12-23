package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.davidv.translator.R
import dev.davidv.translator.library.narration.NarrationError
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.narration.ReadMode
import dev.davidv.translator.library.narration.segmentPage
import dev.davidv.translator.library.narration.ui.MissingVoiceDialog
import dev.davidv.translator.library.narration.ui.NarrationBar
import dev.davidv.translator.library.narration.ui.NarrationErrorActions
import dev.davidv.translator.library.narration.ui.ReaderNarration
import dev.davidv.translator.library.narration.ui.ReaderVoiceOffer
import dev.davidv.translator.library.narration.ui.VoiceSettingsRoute
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.BookTextViewModel
import dev.davidv.translator.library.translate.SegmentSelection
import dev.davidv.translator.library.translate.ViewMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long a start waits for the session to name the book before it checks the book language. */
private const val START_STATE_WAIT_MS = 2_000L

/** Statuses in which the play control pauses. */
private val RUNNING = setOf(NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PREPARING)

/**
 * The narration bar of the reader of [bookId] with what it opens: the voice settings, the missing
 * voice download (narration starts again at the same place once the voice is installed) and the
 * book language choice ([onChooseLanguage]) when narration cannot tell the language.
 *
 * [state] is the app-wide narration; while it narrates another book the bar shows this book as
 * stopped, and play starts this book. Starts, pauses, page moves and the sleep timer go through
 * [narration]; a request the session did not accept is reported in [snackbar]. Every request that
 * moves narration makes the reader follow it again ([follow]).
 */
@Composable
internal fun ReaderNarrationControls(
  narration: ReaderNarration,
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
  mode: ViewMode,
  snackbar: SnackbarHostState,
  onChip: () -> Unit,
  onChooseLanguage: () -> Unit,
  onOpenLanguageManager: () -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val bound = state.bookId == bookId
  val shown = if (bound) state else NarrationUiState()
  var showVoice by rememberSaveable(bookId) { mutableStateOf(false) }
  // The language whose missing voice dialog the user closed; play asks again.
  var dismissedVoice by rememberSaveable(bookId) { mutableStateOf<String?>(null) }
  // The language whose voice is downloading; narration starts again once it is installed.
  var waitingVoice by rememberSaveable(bookId) { mutableStateOf<String?>(null) }
  var lastStart by remember(bookId) { mutableStateOf<NarrationStart?>(null) }

  fun report(accepted: Boolean) {
    if (!accepted) scope.launch { snackbar.showSnackbar(context.getString(R.string.narration_command_failed)) }
  }

  fun start(at: NarrationStart?) {
    lastStart = at
    dismissedVoice = null
    follow.resume()
    scope.launch {
      val accepted = narration.start(bookId, at)
      report(accepted)
      if (!accepted) return@launch
      // A book whose language is unknown cannot be narrated; the user is asked for it.
      val current = withTimeoutOrNull(START_STATE_WAIT_MS) { narration.state.first { it.bookId == bookId } } ?: return@launch
      if (current.voiceLanguage == null && current.snapshot.error == null && current.snapshot.status == NarrationStatus.IDLE) {
        onChooseLanguage()
      }
    }
  }

  fun send(request: suspend () -> Boolean) {
    scope.launch { report(request()) }
  }

  val error = shown.snapshot.error
  val missingVoice = (error as? NarrationError.NoVoice)?.language
  // The catalog lookups call into native code, so they run off the main thread.
  val offer by produceState<ReaderVoiceOffer?>(null, missingVoice) {
    value = missingVoice?.let { language -> withContext(Dispatchers.IO) { narration.voiceOffer(language) } }
  }
  LaunchedEffect(waitingVoice) {
    val language = waitingVoice ?: return@LaunchedEffect
    narration.awaitVoice(language)
    waitingVoice = null
    start(lastStart)
  }
  val shownOffer = offer?.takeIf { it.language == missingVoice }
  if (shownOffer != null && dismissedVoice != missingVoice && waitingVoice != missingVoice) {
    MissingVoiceDialog(
      languageName = shownOffer.languageName,
      sizeBytes = shownOffer.sizeBytes,
      licenseRes = shownOffer.licenseRes,
      onDownload = {
        if (narration.download(shownOffer)) waitingVoice = missingVoice else report(false)
        dismissedVoice = missingVoice
      },
      onDismiss = { dismissedVoice = missingVoice },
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

  val failedPage =
    when (error) {
      is NarrationError.TranslationFailed -> error.pageIndex
      is NarrationError.PageUnreadable -> error.pageIndex
      else -> null
    }
  val readFrom = selection?.segmentId?.let { id -> segmentPage(id)?.let { NarrationStart(it, id) } }
  NarrationBar(
    state = shown,
    chip = chip,
    canReadFromSelection = readFrom != null,
    chaptersAvailable = bound && state.chapters,
    autoPageTurn = autoPageTurn,
    onAutoPageTurn = onAutoPageTurn,
    onPlayPause = {
      if (shown.snapshot.status in RUNNING) send { narration.pause() } else start(null)
    },
    onPreviousSentence = {
      follow.resume()
      if (bound) narration.previousSentence()
    },
    onNextSentence = {
      follow.resume()
      if (bound) narration.nextSentence()
    },
    onPreviousPage = {
      if (bound) {
        follow.resume()
        send { narration.previousPage() }
      } else {
        start(NarrationStart((readerPage - 1).coerceAtLeast(0), null))
      }
    },
    onNextPage = {
      if (bound) {
        follow.resume()
        send { narration.nextPage() }
      } else {
        start(NarrationStart((readerPage + 1).coerceAtMost(pageCount - 1), null))
      }
    },
    onSpeed = { showVoice = true },
    onVoiceMenu = { showVoice = true },
    onSleep = { choice -> send { narration.sleep(choice) } },
    onChip = onChip,
    onReadFromSelection = { readFrom?.let(::start) },
    modifier = Modifier.navigationBarsPadding(),
    errorActions =
      NarrationErrorActions(
        onRetry = { start(failedPage?.let { NarrationStart(it, null) } ?: lastStart) },
        onReadOriginal = {
          scope.launch {
            narration.setReadMode(bookId, ReadMode.ORIGINAL)
            start(failedPage?.let { NarrationStart(it, null) } ?: lastStart)
          }
        },
        onDownloadPack = {
          val kind = (error as? NarrationError.MissingPack)?.kind
          if (text == null) {
            onOpenLanguageManager()
          } else {
            // The pack confirmation is shown by the text pane, so the pane is brought on screen.
            if (mode == ViewMode.ORIGINAL) text.setViewMode(ViewMode.BOTH)
            if (kind == MissingPackKind.OCR) text.downloadOcrPack() else text.downloadTranslationPack()
          }
        },
        onDownloadVoice = {
          if (shownOffer == null) {
            scope.launch {
              val name = missingVoice?.let { narration.voiceLanguageName(it) } ?: ""
              snackbar.showSnackbar(context.getString(R.string.voice_no_pack, name))
            }
          } else {
            dismissedVoice = null
          }
        },
        onChooseLanguage = onChooseLanguage,
      ),
  )
}
