package dev.davidv.translator.library.scan.review

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.reader.splitsSideBySide
import dev.davidv.translator.library.scan.editor.decodePageSmooth
import dev.davidv.translator.library.scan.lexicon.Suggestion
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPack
import dev.davidv.translator.library.scan.session.ReviewState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedWord
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentQuad
import java.util.Locale

/**
 * Underline of a word to check; it comes with a "?" mark, so colour is never the only sign. Dark
 * enough for the white "?" (4.5:1) and for the underline on a white page (3:1).
 */
internal val CHECK_COLOR = Color(0xFF8A6100)

/** Dashed frame of an unreadable word; it comes with a "!" mark. */
internal val UNREADABLE_COLOR = Color(0xFFD32F2F)

private val MIN_TOUCH = 48.dp

/**
 * The handwriting review screen: the page image and its recognized text, side by side on a wide or
 * landscape window and stacked (image 45 %, text 55 %) otherwise, by the reader's own rule.
 *
 * A word tapped in the text is highlighted on the image, and a word tapped on the image is selected
 * in the text. Words to check have an underline and a "?" mark, unreadable words a dashed frame and
 * a "!" mark; TalkBack reads "check" or "unreadable" with them. The selected word offers its
 * suggestions, "Correct" and "Add to dictionary"; a line is edited as plain text in a standard text
 * field (select, copy and paste work as everywhere). The header shows the page, how many words
 * still need checking, the page's review state, the page buttons and "Next mark".
 */
@Composable
fun ReviewScreen(
  sessionId: String,
  startPage: Int,
  onBack: () -> Unit,
  onOpenLanguageManager: (() -> Unit)? = null,
  viewModel: ReviewViewModel = viewModel(key = "review-$sessionId", factory = ReviewViewModel.factory(sessionId, startPage)),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val app = LocalContext.current.applicationContext as? TranslatorApplication
  // The Turkish word list is offered while it can be downloaded and is not on the device; the
  // check runs again each time the screen comes back from the language manager.
  val offerWordList by produceState(initialValue = false, app) {
    value = TurkishWordListPack.RELEASED && app != null && withContext(Dispatchers.IO) { !app.turkishWordList.installed() }
  }
  ReviewContent(
    state = state,
    onBack = onBack,
    onSelectWord = viewModel::selectWord,
    onSelectBox = viewModel::selectBox,
    onCorrect = viewModel::confirm,
    onAddToDictionary = viewModel::addToDictionary,
    onAddWordToDictionary = viewModel::addWordToDictionary,
    onPick = viewModel::applySuggestion,
    onEditLine = viewModel::editLine,
    onNextFlag = viewModel::nextFlag,
    onGoToPage = viewModel::goToPage,
    onReplaceWord = viewModel::replaceWord,
    onDismissSaveError = viewModel::dismissSaveError,
    onUpdatePdf = viewModel::updatePdf,
    onRewriteShown = viewModel::rewriteShown,
    onCancelRewrite = viewModel::cancelRewrite,
    onUndo = viewModel::undo,
    onGetWordList = onOpenLanguageManager?.takeIf { offerWordList },
    onTypePage = viewModel::typePage,
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ReviewContent(
  state: ReviewUiState,
  onBack: () -> Unit,
  onSelectWord: (Int, Int) -> Unit,
  onSelectBox: (Float, Float) -> Unit,
  onCorrect: () -> Unit,
  onAddToDictionary: () -> Unit,
  onPick: (Suggestion) -> Unit,
  onEditLine: (Int, String) -> Unit,
  onNextFlag: () -> Unit,
  onGoToPage: (Int) -> Unit,
  onAddWordToDictionary: (String) -> Unit,
  onReplaceWord: (String) -> Unit = {},
  onDismissSaveError: () -> Unit = {},
  onUpdatePdf: () -> Unit = {},
  onRewriteShown: () -> Unit = {},
  onCancelRewrite: () -> Unit = {},
  onGetWordList: (() -> Unit)? = null,
  onUndo: (Int) -> Unit = {},
  onTypePage: (String) -> Unit = {},
  typing: Boolean = WindowInsets.isImeVisible,
) {
  val snackbar = remember { SnackbarHostState() }
  UndoOffer(state, snackbar, onUndo)
  // Each finished "Next mark" tells TalkBack the word it chose, or that no mark is left; the
  // announcement is made once per result, also when it names the same word as before.
  val view = LocalView.current
  val checkMark = stringResource(R.string.review_check_word)
  val unreadableMark = stringResource(R.string.review_unreadable_word)
  val noMarks = stringResource(R.string.review_no_flags)
  var announcedJump by remember { mutableStateOf("${state.review}:${state.flagJump}") }
  LaunchedEffect(state.review, state.flagJump) {
    val key = "${state.review}:${state.flagJump}"
    if (state.flagJump == 0 || key == announcedJump) return@LaunchedEffect
    announcedJump = key
    val word = state.selected?.takeIf { state.flagFound }?.let { state.lines.getOrNull(it.line)?.words?.getOrNull(it.word) }
    val text =
      when (word?.level) {
        null -> noMarks
        WordLevel.CHECK -> "${word.text}, $checkMark"
        WordLevel.UNREADABLE -> "${word.text}, $unreadableMark"
        WordLevel.OK -> word.text
      }
    @Suppress("DEPRECATION")
    view.announceForAccessibility(text)
  }
  val context = LocalContext.current
  val rewriteDone = stringResource(R.string.scan_rewrite_done)
  val rewriteFailed = stringResource(R.string.scan_rewrite_failed)
  val noSpace = stringResource(R.string.scan_rewrite_no_space)
  val stopped = stringResource(R.string.scan_rewrite_stopped)
  val currentBack by rememberUpdatedState(onBack)
  LaunchedEffect(state.rewrite) {
    when (state.rewrite) {
      // The book now has the corrections: back to where the review was opened from, the reader
      // that shows them or the export screen. The confirmation is a toast, so it stays on screen
      // after the review closes.
      RewriteState.DONE -> {
        Toast.makeText(context, rewriteDone, Toast.LENGTH_LONG).show()
        onRewriteShown()
        currentBack()
      }
      RewriteState.FAILED, RewriteState.NO_SPACE, RewriteState.STOPPED -> {
        val message =
          when (state.rewrite) {
            RewriteState.NO_SPACE -> noSpace
            RewriteState.STOPPED -> stopped
            else -> rewriteFailed
          }
        snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
        onRewriteShown()
      }
      else -> Unit
    }
  }
  val saveFailed = stringResource(R.string.review_save_failed)
  val stateSaveFailed = stringResource(R.string.review_state_save_failed)
  LaunchedEffect(state.saveFailed, state.stateSaveFailed) {
    if (state.saveFailed || state.stateSaveFailed) {
      val message = if (state.saveFailed) saveFailed else stateSaveFailed
      snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
      onDismissSaveError()
    }
  }
  // On a short window (a phone held sideways) the keyboard leaves only a strip of the screen; while
  // typing there, the top bar, the review header and the page image give way, and "Close keyboard"
  // sits next to the word field, so the field, its Apply button and that button stay in view above
  // the keyboard also at the largest font size.
  val compactTyping = typing && LocalConfiguration.current.screenHeightDp < SHORT_WINDOW.value
  Scaffold(
    snackbarHost = { SnackbarHost(snackbar, Modifier.testTag("review-snackbar")) },
    topBar = {
      if (!compactTyping) {
        TopAppBar(
          title = { Text(stringResource(R.string.review_title)) },
          navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.testTag("review-back")) {
              Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
            }
          },
        )
      }
    },
  ) { padding ->
    // The keyboard takes its height from the panes, so the line being edited and its Apply button
    // stay above it.
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
      when {
        !state.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        state.missing ->
          Text(
            stringResource(R.string.review_session_gone),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(16.dp).testTag("review-missing"),
          )
        else ->
          BoxWithConstraints(Modifier.fillMaxSize()) {
            // While the keyboard is up the header shrinks to its status line and a "Close keyboard"
            // button, so the line editor and its Apply button keep room above the keyboard at large
            // font sizes. On a short window (a phone held sideways) the header and "Update PDF" share
            // one row, so the page and its text keep most of the height.
            val mode =
              when {
                typing -> HeaderMode.TYPING
                maxHeight + keyboard < SHORT_WINDOW -> HeaderMode.ONE_ROW
                else -> HeaderMode.FULL
              }
            Column(Modifier.fillMaxSize()) {
              if (!compactTyping) ReviewHeader(state, onNextFlag, onGoToPage, mode, onUpdatePdf, onCancelRewrite)
              if (mode == HeaderMode.FULL) RewriteBar(state, onUpdatePdf, onCancelRewrite)
              HorizontalDivider()
              ReviewPanes(
                state,
                typing,
                compactTyping,
                keyboard,
                onSelectBox,
                onSelectWord,
                PaneActions(
                  onCorrect,
                  onAddToDictionary,
                  onAddWordToDictionary,
                  onPick,
                  onEditLine,
                  onReplaceWord,
                  onGetWordList,
                  onTypePage,
                ),
              )
            }
          }
      }
    }
  }
}

/** How much of the review header is shown. */
private enum class HeaderMode {
  /** Status, page state, the note on where corrections go, page buttons and "Next mark". */
  FULL,

  /**
   * Status with the page's review state under it, the page buttons and "Next mark" in a row that
   * scrolls sideways, and "Update PDF" kept at its end, for a short window.
   */
  ONE_ROW,

  /** Status and "Close keyboard" while the keyboard is up. */
  TYPING,
}

/** Below this content height (without the keyboard) the header takes one row. */
private val SHORT_WINDOW = 480.dp

/** Width of the fade that shows the one-row header scrolls on. */
private val SCROLL_FADE = 32.dp

/** What the text pane can do with the selected word and the page's lines. */
private class PaneActions(
  val onCorrect: () -> Unit,
  val onAddToDictionary: () -> Unit,
  val onAddWordToDictionary: (String) -> Unit,
  val onPick: (Suggestion) -> Unit,
  val onEditLine: (Int, String) -> Unit,
  val onReplaceWord: (String) -> Unit,
  val onGetWordList: (() -> Unit)?,
  val onTypePage: (String) -> Unit,
)

/**
 * The page image and its text, side by side or stacked by the reader's rule. With [compactTyping]
 * the text takes the whole pane, the image is laid out with no size, so it keeps its state, and
 * "Close keyboard" sits next to the word field.
 */
@Composable
private fun ReviewPanes(
  state: ReviewUiState,
  typing: Boolean,
  compactTyping: Boolean,
  keyboard: Dp,
  onSelectBox: (Float, Float) -> Unit,
  onSelectWord: (Int, Int) -> Unit,
  actions: PaneActions,
) {
  // The arrangement follows the window without the keyboard, so typing never turns a
  // portrait screen into side by side.
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val sideBySide = splitsSideBySide(maxWidth.value, maxHeight.value + keyboard.value)
    // Stacked, the page image gives up most of its height while the keyboard is up.
    val imageShare = if (typing && !sideBySide) IMAGE_SHARE_TYPING else IMAGE_SHARE
    // Both arrangements place the same two panes from the same call site, so a rotation that
    // switches between them keeps the panes' saved state (an open line editor, typed text).
    Layout(
      content = {
        PageImagePane(state, onSelectBox, Modifier)
        TextPane(state, onSelectWord, actions, Modifier, closeKeyboardInline = compactTyping)
      },
      modifier = Modifier.fillMaxSize().testTag(if (sideBySide) "review-side-by-side" else "review-stacked"),
    ) { measurables, constraints ->
      val width = constraints.maxWidth
      val height = constraints.maxHeight
      if (compactTyping) {
        val image = measurables[0].measure(Constraints.fixed(0, 0))
        val text = measurables[1].measure(Constraints.fixed(width, height))
        layout(width, height) {
          image.place(0, 0)
          text.place(0, 0)
        }
      } else if (sideBySide) {
        val first = (width * imageShare).toInt()
        val image = measurables[0].measure(Constraints.fixed(first, height))
        val text = measurables[1].measure(Constraints.fixed(width - first, height))
        layout(width, height) {
          image.place(0, 0)
          text.place(first, 0)
        }
      } else {
        val first = (height * imageShare).toInt()
        val image = measurables[0].measure(Constraints.fixed(width, first))
        val text = measurables[1].measure(Constraints.fixed(width, height - first))
        layout(width, height) {
          image.place(0, 0)
          text.place(0, first)
        }
      }
    }
  }
}

/**
 * After each change, a snackbar offers to take it back ("Undo") until it is dismissed or the next
 * change comes. The offer is remembered only for this composition, so after a rotation the same
 * change is offered again; a failed undo publishes a new [ReviewUiState.undo] and is offered anew.
 */
@Composable
private fun UndoOffer(
  state: ReviewUiState,
  snackbar: SnackbarHostState,
  onUndo: (Int) -> Unit,
) {
  // A change that added words to the dictionary names them, so no word enters it unnoticed.
  val changed =
    if (state.addedWords.isEmpty()) {
      stringResource(R.string.review_changed)
    } else {
      stringResource(R.string.review_added_to_dictionary, state.addedWords.joinToString(", "))
    }
  val undo = stringResource(R.string.review_undo)
  var offered by remember { mutableStateOf("") }
  LaunchedEffect(state.review, state.undo) {
    val key = "${state.review}:${state.undo}"
    if (state.undo == 0 || key == offered) return@LaunchedEffect
    offered = key
    val result = snackbar.showSnackbar(changed, actionLabel = undo, withDismissAction = true, duration = SnackbarDuration.Long)
    if (result == SnackbarResult.ActionPerformed) onUndo(state.undo)
  }
}

/**
 * For a session whose PDF is a library book, "Update PDF" (its progress while it runs) writes the
 * book again with the corrections. For a draft, a reviewed page without marks says that a Text PDF
 * can be made of it.
 */
@Composable
private fun RewriteBar(
  state: ReviewUiState,
  onUpdatePdf: () -> Unit,
  onCancel: () -> Unit,
) {
  if (state.hasBook) {
    Row(
      Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      RewriteActions(state, onUpdatePdf, onCancel, Modifier.weight(1f))
    }
  } else if (textModeSuggested(state)) {
    TextModeSuggestion(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
  }
}

private fun textModeSuggested(state: ReviewUiState): Boolean =
  !state.hasBook && state.textModeAvailable && state.reviewState == ReviewState.REVIEWED && state.flags == 0

@Composable
private fun TextModeSuggestion(modifier: Modifier) {
  Text(
    stringResource(R.string.scan_text_mode_suggested),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = modifier.testTag("review-text-suggested"),
  )
}

/**
 * "Update PDF", or the rewrite's progress and (while it can still stop) Cancel; [textModifier] sizes
 * the progress text, which keeps to one line with [oneLine] so a short header does not grow while
 * the PDF is written (the spinner shows the progress).
 */
@Composable
private fun RewriteActions(
  state: ReviewUiState,
  onUpdatePdf: () -> Unit,
  onCancel: () -> Unit,
  textModifier: Modifier,
  oneLine: Boolean = false,
) {
  if (state.rewrite == RewriteState.RUNNING) {
    CircularProgressIndicator(Modifier.size(24.dp))
    Text(
      stringResource(R.string.scan_rewriting),
      style = MaterialTheme.typography.bodyLarge,
      maxLines = if (oneLine) 1 else Int.MAX_VALUE,
      overflow = TextOverflow.Ellipsis,
      modifier = textModifier.testTag("review-rewriting"),
    )
    // Once the new PDF is checked and replaces the book, the update can no longer be stopped,
    // so the button is not offered then.
    if (state.rewriteStoppable) {
      TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("review-rewrite-cancel")) {
        Text(stringResource(R.string.scan_cancel))
      }
    }
  } else {
    Button(onClick = onUpdatePdf, modifier = Modifier.heightIn(min = 48.dp).testTag("review-update-pdf")) {
      Icon(painterResource(R.drawable.refresh), contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_rewrite_pdf))
    }
  }
}

/**
 * One button telling a reader with marks left that the Turkish handwriting dictionary gives fewer
 * marks; it opens the language manager, where the dictionary is downloaded.
 */
@Composable
private fun WordListHint(onGetWordList: () -> Unit) {
  TextButton(
    onClick = onGetWordList,
    modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("review-wordlist-get"),
  ) {
    Icon(painterResource(R.drawable.download), contentDescription = null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.wordlist_review_hint), modifier = Modifier.weight(1f))
  }
}

/**
 * "Page 2/4 · 7 words need checking", the page's review state, the page buttons and "Next mark".
 * In [HeaderMode.ONE_ROW] the status, the page buttons and "Next mark" share one row that scrolls
 * sideways when it does not fit, with "Update PDF" kept at its end; in [HeaderMode.TYPING] only the
 * status line and "Close keyboard" are shown. While other pages are still being counted, a page
 * without marks says so instead of "no marks", and "Next mark" stays on, since it reads those pages
 * itself.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewHeader(
  state: ReviewUiState,
  onNextFlag: () -> Unit,
  onGoToPage: (Int) -> Unit,
  mode: HeaderMode,
  onUpdatePdf: () -> Unit,
  onCancelRewrite: () -> Unit,
) {
  val page = stringResource(R.string.review_page_of, state.page + 1, state.pageCount)
  val flags =
    when {
      state.flags > 0 -> pluralStringResource(R.plurals.review_flags_waiting, state.flags, state.flags)
      state.counting -> stringResource(R.string.review_counting_flags)
      // Nothing on this page, but the scan is not done: the count elsewhere says so.
      state.totalFlags > 0 -> pluralStringResource(R.plurals.review_flags_other_pages, state.totalFlags, state.totalFlags)
      else -> stringResource(R.string.review_no_flags)
    }
  val status: @Composable (Modifier) -> Unit = { modifier ->
    Text(
      "$page · $flags",
      style = MaterialTheme.typography.titleMedium,
      // Read again by TalkBack when it changes, as after "Correct" or a page change.
      modifier =
        modifier
          .semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
          }.testTag("review-status"),
    )
  }
  when (mode) {
    HeaderMode.TYPING -> {
      val keyboard = LocalSoftwareKeyboardController.current
      val focus = LocalFocusManager.current
      Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        status(Modifier.weight(1f))
        // The keyboard's own close key differs between keyboards and is missing on some; this one
        // brings back "Next mark" and "Update PDF" without leaving the review.
        TextButton(
          onClick = {
            keyboard?.hide()
            focus.clearFocus()
          },
          modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("review-close-keyboard"),
        ) {
          Text(stringResource(R.string.review_close_keyboard))
        }
      }
    }
    HeaderMode.ONE_ROW -> {
      val scroll = rememberScrollState()
      val fade = MaterialTheme.colorScheme.background
      val stateLabel = stringResource(reviewStateLabel(state.reviewState, state.flags))
      val note = stringResource(if (state.hasBook) R.string.scan_review_updates_book else R.string.scan_review_changes_scan_only)
      Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        // The part that scrolls sideways fades out at its end while more of it is hidden there.
        Row(
          Modifier
            .weight(1f)
            .drawWithContent {
              drawContent()
              if (scroll.canScrollForward) {
                val edge = SCROLL_FADE.toPx()
                drawRect(
                  Brush.horizontalGradient(listOf(Color.Transparent, fade), startX = size.width - edge, endX = size.width),
                  topLeft = Offset(size.width - edge, 0f),
                  size = Size(edge, size.height),
                )
              }
            }.horizontalScroll(scroll),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          // Wide enough for the status at large font sizes; it wraps to a second line before the
          // buttons are pushed out of the row.
          Column(Modifier.widthIn(max = 320.dp)) {
            status(Modifier)
            if (state.hasRecognition) {
              // The note on where corrections go has no room here; TalkBack reads it with the state.
              Text(
                stateLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = "$stateLabel. $note" }.testTag("review-page-state"),
              )
            }
          }
          PageButtons(state, onNextFlag, onGoToPage)
          if (!state.hasBook && textModeSuggested(state)) {
            TextModeSuggestion(Modifier.widthIn(max = 320.dp))
          }
        }
        // "Update PDF" never scrolls out of view: it is how the corrections reach the book.
        if (state.hasBook) {
          RewriteActions(state, onUpdatePdf, onCancelRewrite, Modifier.widthIn(max = 200.dp), oneLine = true)
        }
      }
    }
    HeaderMode.FULL ->
      // One row on a wide window; on a narrow one the buttons wrap under the status.
      FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        Column(Modifier.align(Alignment.CenterVertically)) {
          status(Modifier)
          if (state.hasRecognition) {
            Text(
              stringResource(reviewStateLabel(state.reviewState, state.flags)),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("review-page-state"),
            )
            Text(
              // A session whose PDF is a library book can put the corrections into it ("Update PDF").
              stringResource(if (state.hasBook) R.string.scan_review_updates_book else R.string.scan_review_changes_scan_only),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.testTag("review-scan-only-note"),
            )
          }
        }
        PageButtons(state, onNextFlag, onGoToPage, Modifier.align(Alignment.CenterVertically))
      }
  }
}

/** Previous page, next page and "Next mark". */
@Composable
private fun PageButtons(
  state: ReviewUiState,
  onNextFlag: () -> Unit,
  onGoToPage: (Int) -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = { onGoToPage(state.page - 1) }, enabled = state.page > 0, modifier = Modifier.testTag("review-prev")) {
      Icon(painterResource(R.drawable.chevron_left), contentDescription = stringResource(R.string.review_prev_page))
    }
    IconButton(
      onClick = { onGoToPage(state.page + 1) },
      enabled = state.page < state.pageCount - 1,
      modifier = Modifier.testTag("review-next"),
    ) {
      Icon(painterResource(R.drawable.chevron_right), contentDescription = stringResource(R.string.review_next_page))
    }
    Spacer(Modifier.width(8.dp))
    FilledTonalButton(
      onClick = onNextFlag,
      enabled = state.totalFlags > 0 || state.counting,
      modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("review-next-flag"),
    ) {
      Icon(painterResource(R.drawable.skip_next), contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.review_next_flag))
    }
  }
}

/** The page's review state; a page nobody changed that has no marks says so instead of "not reviewed". */
internal fun reviewStateLabel(
  state: ReviewState,
  flags: Int,
): Int =
  when (state) {
    ReviewState.NOT_REVIEWED -> if (flags == 0) R.string.review_state_no_marks else R.string.review_state_not_reviewed
    ReviewState.PARTIAL -> R.string.review_state_partial
    ReviewState.REVIEWED -> R.string.review_state_reviewed
  }

/**
 * The processed page with the word marks and the selected word's box, fitted to the pane. Two
 * fingers zoom (up to 5x) and pan; a tap selects the word under it.
 */
@Composable
private fun PageImagePane(
  state: ReviewUiState,
  onSelectBox: (Float, Float) -> Unit,
  modifier: Modifier,
) {
  val file = state.image
  var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }
  var failed by remember(file) { mutableStateOf(false) }
  LaunchedEffect(file) {
    if (file == null) return@LaunchedEffect
    val decoded = withContext(Dispatchers.IO) { decodePageSmooth(file, IMAGE_SHORT_SIDE) }
    bitmap = decoded?.asImageBitmap()
    failed = decoded == null
  }
  var scale by remember(file) { mutableFloatStateOf(1f) }
  var offset by remember(file) { mutableStateOf(Offset.Zero) }
  var size by remember { mutableStateOf(IntSize.Zero) }
  val measurer = rememberTextMeasurer()
  // The badge letter keeps its size at any font scale, so it always fits its fixed circle.
  val markStyle = TextStyle(fontSize = with(LocalDensity.current) { 9.dp.toSp() }, fontWeight = FontWeight.Bold, color = Color.White)
  val selectedColor = MaterialTheme.colorScheme.primary
  val description = stringResource(R.string.review_page_image)
  Box(
    modifier
      .clipToBounds()
      .background(MaterialTheme.colorScheme.surfaceContainerHighest)
      .onSizeChanged { size = it }
      .pointerInput(file) {
        detectTransformGestures { _, pan, zoom, _ ->
          scale = (scale * zoom).coerceIn(1f, MAX_ZOOM)
          val maxX = (scale - 1f) * size.width / 2f
          val maxY = (scale - 1f) * size.height / 2f
          offset = Offset((offset.x + pan.x).coerceIn(-maxX, maxX), (offset.y + pan.y).coerceIn(-maxY, maxY))
        }
      }.pointerInput(file, state.width, state.height) {
        detectTapGestures { tap ->
          val fit = fit(size, state.width, state.height) ?: return@detectTapGestures
          // Undo the zoom (around the pane's centre) and the pan, then the fit.
          val cx = size.width / 2f
          val cy = size.height / 2f
          val x = (tap.x - cx - offset.x) / scale + cx
          val y = (tap.y - cy - offset.y) / scale + cy
          onSelectBox((x - fit.left) / fit.scale, (y - fit.top) / fit.scale)
        }
      }.semantics { contentDescription = description }
      .testTag("review-image"),
    contentAlignment = Alignment.Center,
  ) {
    val image = bitmap
    when {
      image != null ->
        Canvas(
          Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = offset.x
            translationY = offset.y
          },
        ) {
          val fit = fit(IntSize(this.size.width.toInt(), this.size.height.toInt()), state.width, state.height) ?: return@Canvas
          drawImage(
            image,
            dstOffset = androidx.compose.ui.unit.IntOffset(fit.left.toInt(), fit.top.toInt()),
            dstSize = IntSize((state.width * fit.scale).toInt(), (state.height * fit.scale).toInt()),
          )
          for (line in state.lines) {
            for (word in line.words) drawMark(word, fit, measurer, markStyle)
          }
          state.selectedQuad?.let { quad ->
            val path = quadPath(quad, fit)
            drawPath(path, selectedColor.copy(alpha = 0.25f))
            drawPath(path, selectedColor, style = Stroke(width = 3.dp.toPx()))
          }
        }
      failed || (file == null && !state.imageLoading) ->
        Text(
          stringResource(R.string.review_image_unavailable),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(16.dp).testTag("review-image-unavailable"),
        )
      else -> CircularProgressIndicator()
    }
  }
}

private const val IMAGE_SHORT_SIDE = 1400

/** Share of the window the page image takes, across or down; the text takes the rest. */
private const val IMAGE_SHARE = 0.45f

/** Share of the stacked page image while the keyboard is shown. */
private const val IMAGE_SHARE_TYPING = 0.2f
private const val MAX_ZOOM = 5f

/** Where a page of [width] x [height] pixels sits in a pane of [pane] pixels: scale and top-left corner. */
private class Fit(
  val scale: Float,
  val left: Float,
  val top: Float,
)

private fun fit(
  pane: IntSize,
  width: Int,
  height: Int,
): Fit? {
  if (width <= 0 || height <= 0 || pane.width <= 0 || pane.height <= 0) return null
  val scale = minOf(pane.width.toFloat() / width, pane.height.toFloat() / height)
  return Fit(scale, (pane.width - width * scale) / 2f, (pane.height - height * scale) / 2f)
}

private fun quadPath(
  quad: DocumentQuad,
  fit: Fit,
): Path =
  Path().apply {
    val points = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
    points.forEachIndexed { i, p ->
      val x = fit.left + p.x * fit.scale
      val y = fit.top + p.y * fit.scale
      if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
  }

/** A Check word's underline or an Unreadable word's dashed frame, each with its "?" or "!" badge. */
private fun DrawScope.drawMark(
  word: RecognizedWord,
  fit: Fit,
  measurer: androidx.compose.ui.text.TextMeasurer,
  style: TextStyle,
) {
  if (word.level == WordLevel.OK) return
  val q = word.quad

  fun px(p: uniffi.translator_align.DocumentPoint) = Offset(fit.left + p.x * fit.scale, fit.top + p.y * fit.scale)
  val color: Color
  val mark: String
  if (word.level == WordLevel.CHECK) {
    color = CHECK_COLOR
    mark = "?"
    drawLine(color, px(q.bottomLeft), px(q.bottomRight), strokeWidth = 3.dp.toPx())
  } else {
    color = UNREADABLE_COLOR
    mark = "!"
    drawPath(quadPath(q, fit), color, style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))))
  }
  val radius = 6.dp.toPx()
  val top = px(q.topRight)
  val corner = Offset(top.x - radius, top.y - radius)
  drawCircle(color, radius, corner)
  val layout = measurer.measure(mark, style)
  drawText(layout, topLeft = Offset(corner.x - layout.size.width / 2f, corner.y - layout.size.height / 2f))
}

/** The suggestion strip of the selected word (or a hint), the lines of words and the page's local error rate. */
@Composable
private fun TextPane(
  state: ReviewUiState,
  onSelectWord: (Int, Int) -> Unit,
  actions: PaneActions,
  modifier: Modifier,
  closeKeyboardInline: Boolean,
) {
  val onGetWordList = actions.onGetWordList
  // The open editor is saved with its page, so an editor restored while another page is shown
  // (the process ended and the review opened elsewhere) never opens on that page's line.
  var editPage by rememberSaveable { mutableIntStateOf(-1) }
  var editLine by rememberSaveable { mutableIntStateOf(-1) }
  val editing = editLine.takeIf { editPage == state.page && it >= 0 }

  fun closeEditor() {
    editPage = -1
    editLine = -1
  }
  // The editor closes when the review reports its line stored. The last report already handled is
  // saved with the screen, with the review it came from, so a report that arrives while the layout
  // is rebuilt (rotation, side by side and stacked) still closes the restored editor, an older one
  // never closes a new editor, and the first report of a review made again after the process ended
  // is not taken for an old one.
  var handledReview by rememberSaveable { mutableStateOf(state.savedLine?.review ?: "") }
  var handledSave by rememberSaveable { mutableIntStateOf(state.savedLine?.seq ?: 0) }
  LaunchedEffect(state.savedLine) {
    val saved = state.savedLine ?: return@LaunchedEffect
    if (saved.review == handledReview && saved.seq <= handledSave) return@LaunchedEffect
    handledReview = saved.review
    handledSave = saved.seq
    if (saved.page == state.page && editing == saved.line) closeEditor()
  }
  val listState = rememberLazyListState()
  var editorFocused by remember { mutableStateOf(false) }
  Column(modifier.padding(horizontal = 12.dp)) {
    if (!state.hasRecognition) {
      if (state.typable) {
        TypedPageEditor(state.page, canSave = state.width > 0 && state.height > 0, onSave = actions.onTypePage, Modifier.weight(1f))
      } else {
        Text(
          stringResource(R.string.review_no_text),
          style = MaterialTheme.typography.bodyLarge,
          modifier = Modifier.padding(vertical = 16.dp).testTag("review-no-text"),
        )
      }
      return@Column
    }
    val selected = state.selected
    val word = selected?.let { state.lines.getOrNull(it.line)?.words?.getOrNull(it.word) }
    val showWordListHint = word == null && onGetWordList != null && state.totalFlags > 0
    // Items above the first line: the tap hint and the word list hint, shown with no word selected.
    val leadingItems = if (word == null) 1 + (if (showWordListHint) 1 else 0) else 0
    // Typing in the line editor on a short window leaves room for about one row, so the line being
    // edited moves to the top of the list, where its field and buttons sit wholly above the keyboard.
    LaunchedEffect(editing, closeKeyboardInline, editorFocused) {
      if (closeKeyboardInline && editorFocused && editing != null) listState.scrollToItem(leadingItems + editing)
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("review-lines"), state = listState) {
      if (word == null) {
        item {
          Text(
            stringResource(R.string.review_tap_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
          )
        }
        // Inside the text pane, so the hint never takes height from the page image.
        if (showWordListHint) {
          item { WordListHint(onGetWordList) }
        }
      }
      itemsIndexed(state.lines) { index, line ->
        if (editing == index) {
          LineEditor(
            page = state.page,
            index = index,
            line = line,
            // The editor closes only once the line is stored; after a failed write the typed text
            // stays for another try.
            onApply = { text -> actions.onEditLine(index, text) },
            onCancel = { closeEditor() },
            compact = closeKeyboardInline,
            onFocusChanged = { editorFocused = it },
            rtl = state.rtl,
          )
        } else {
          LineRow(
            index,
            line,
            selected,
            onSelectWord,
            onEdit = {
              editPage = state.page
              editLine = index
            },
            rtl = state.rtl,
          )
        }
        // The selected word's actions sit right under its line, so the word and its choices stay in view together.
        if (word != null && selected?.line == index) {
          SuggestionStrip(
            word = word.text,
            suggestions = state.suggestions,
            inDictionary = state.inDictionary,
            onPick = actions.onPick,
            onCorrect = actions.onCorrect,
            onAddToDictionary = actions.onAddToDictionary,
            onReplace = actions.onReplaceWord,
            onAddWordToDictionary = actions.onAddWordToDictionary,
            modifier = Modifier.padding(vertical = 8.dp),
            closeKeyboardInline = closeKeyboardInline,
            rtl = state.rtl,
          )
        }
      }
      state.accuracy?.let { accuracy ->
        item {
          Text(
            stringResource(R.string.review_local_accuracy, percent(accuracy.cer), percent(accuracy.wer)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp).testTag("review-accuracy"),
          )
        }
      }
    }
  }
  // A word selected on the image (or by "Next mark") scrolls its line into view.
  val selectedLine = state.selected?.line
  LaunchedEffect(selectedLine) {
    if (selectedLine != null) listState.animateScrollToItem(selectedLine)
  }
}

private fun percent(rate: Double): String = String.format(Locale.getDefault(), "%.1f", rate * 100)

/**
 * The text field of an Ottoman handwriting page that no recognizer read: a note on why the page
 * has no text, a field typed right to left in Arabic script, line by line, and "Save text"
 * ([onSave]), offered once the page image's size is known ([canSave]) and something is typed. The
 * typed text is saved with the screen under its page, so a rotation never loses it.
 */
@Composable
private fun TypedPageEditor(
  page: Int,
  canSave: Boolean,
  onSave: (String) -> Unit,
  modifier: Modifier,
) {
  var text by rememberSaveable(page, key = "review-typed-$page") { mutableStateOf("") }
  Column(
    modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Text(
      stringResource(R.string.review_type_page_note),
      style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.testTag("review-type-note"),
    )
    OutlinedTextField(
      value = text,
      onValueChange = { text = it },
      label = { Text(stringResource(R.string.review_type_page_label)) },
      // Arabic script reads right to left and needs a larger size than Latin text to stay legible.
      textStyle = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Rtl),
      minLines = 4,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
      modifier = Modifier.fillMaxWidth().testTag("review-type-field"),
    )
    Button(
      onClick = { onSave(text) },
      enabled = canSave && text.isNotBlank(),
      modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("review-type-save"),
    ) {
      Text(stringResource(R.string.review_type_page_save))
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LineRow(
  index: Int,
  line: RecognizedLine,
  selected: WordRef?,
  onSelectWord: (Int, Int) -> Unit,
  onEdit: () -> Unit,
  rtl: Boolean = false,
) {
  Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    // An Ottoman line's words are stored in reading order and flow from the right edge.
    CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LocalLayoutDirection.current) {
      FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        line.words.forEachIndexed { w, word ->
          WordChip(word, selected == WordRef(index, w), onClick = { onSelectWord(index, w) }, tag = "review-word-$index-$w")
        }
      }
    }
    IconButton(onClick = onEdit, modifier = Modifier.testTag("review-edit-$index")) {
      Icon(painterResource(R.drawable.draw), contentDescription = stringResource(R.string.review_edit_line, index + 1))
    }
  }
}

@Composable
private fun WordChip(
  word: RecognizedWord,
  isSelected: Boolean,
  onClick: () -> Unit,
  tag: String,
) {
  val check = stringResource(R.string.review_check_word)
  val unreadable = stringResource(R.string.review_unreadable_word)
  val mark =
    when (word.level) {
      WordLevel.CHECK -> check
      WordLevel.UNREADABLE -> unreadable
      WordLevel.OK -> null
    }
  val background = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
  Row(
    Modifier
      .heightIn(min = MIN_TOUCH)
      .clip(RoundedCornerShape(8.dp))
      .background(background)
      .drawBehind {
        if (word.level == WordLevel.UNREADABLE) {
          drawRoundRect(
            UNREADABLE_COLOR,
            topLeft = Offset(2f, 6.dp.toPx()),
            size = Size(size.width - 4f, size.height - 12.dp.toPx()),
            cornerRadius = CornerRadius(6.dp.toPx()),
            style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f))),
          )
        }
      }.clickable(role = Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) {
        // The word is read once and its mark once, as the state.
        contentDescription = word.text
        if (mark != null) stateDescription = mark
        selected = isSelected
      }.padding(horizontal = 8.dp)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      word.text,
      style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp),
      modifier =
        if (word.level == WordLevel.CHECK) {
          Modifier.drawBehind {
            val y = size.height + 1.dp.toPx()
            drawLine(CHECK_COLOR, Offset(0f, y), Offset(size.width, y), strokeWidth = 3.dp.toPx())
          }
        } else {
          Modifier
        },
    )
    if (word.level != WordLevel.OK) {
      Spacer(Modifier.width(2.dp))
      Surface(
        shape = RoundedCornerShape(50),
        color = if (word.level == WordLevel.CHECK) CHECK_COLOR else UNREADABLE_COLOR,
        modifier = Modifier.size(20.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Text(
            if (word.level == WordLevel.CHECK) "?" else "!",
            color = Color.White,
            fontSize = with(LocalDensity.current) { 13.dp.toSp() },
            fontWeight = FontWeight.Bold,
            lineHeight = with(LocalDensity.current) { 18.dp.toSp() },
          )
        }
      }
    }
  }
}

/**
 * One line as plain text in a standard text field; Apply replaces the line's words. With [compact]
 * (typing on a short window, where the header and its "Close keyboard" give way) Cancel, Apply and
 * "Close keyboard" sit on the field's row, so the editor needs only the field's height above the
 * keyboard.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LineEditor(
  page: Int,
  index: Int,
  line: RecognizedLine,
  onApply: (String) -> Unit,
  onCancel: () -> Unit,
  compact: Boolean,
  onFocusChanged: (Boolean) -> Unit,
  rtl: Boolean = false,
) {
  val initial = ReviewText.lineText(line)
  // Kept across a rotation or a recreated activity, so text being written is never lost; saved
  // under the page and line it belongs to.
  var value by rememberSaveable(page, line, key = "review-line-$page-$index", stateSaver = TextFieldValue.Saver) {
    mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
  }
  // With the keyboard up, the whole editor (the field and its Apply button) is brought into view,
  // not only the field.
  val requester = remember { BringIntoViewRequester() }
  var focused by remember { mutableStateOf(false) }
  // Followed as the keyboard slides in, so the last request comes when its height is final.
  val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
  LaunchedEffect(focused, keyboard) {
    if (focused && keyboard > 0) requester.bringIntoView()
  }
  val softKeyboard = LocalSoftwareKeyboardController.current
  val focus = LocalFocusManager.current
  val field: @Composable (Modifier) -> Unit = { modifier ->
    OutlinedTextField(
      value = value,
      onValueChange = { value = it },
      label = { Text(stringResource(R.string.review_line_field, index + 1)) },
      // An Ottoman line is typed right to left in Arabic script.
      textStyle = if (rtl) LocalTextStyle.current.copy(textDirection = TextDirection.Rtl) else LocalTextStyle.current,
      // On a short window a long line scrolls sideways in one row instead of wrapping, so the field
      // keeps one row's height above the keyboard also at the largest font size.
      singleLine = compact,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
      modifier =
        modifier
          .onFocusChanged {
            focused = it.isFocused
            onFocusChanged(it.isFocused)
          }.testTag("review-line-field-$index"),
    )
  }
  val cancel: @Composable () -> Unit = {
    TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("review-line-cancel-$index")) {
      Text(stringResource(R.string.common_cancel))
    }
  }
  val apply: @Composable () -> Unit = {
    Button(onClick = { onApply(value.text) }, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("review-line-apply-$index")) {
      Text(stringResource(R.string.review_edit_apply))
    }
  }
  // One tree for both arrangements: the field keeps its place, so switching to the compact row
  // as the keyboard comes up keeps its focus and the keyboard open.
  Column(
    Modifier.fillMaxWidth().bringIntoViewRequester(requester).padding(vertical = if (compact) 0.dp else 4.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    Row(
      Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      field(Modifier.weight(1f))
      if (compact) {
        cancel()
        apply()
        // The keyboard's own close key differs between keyboards and is missing on some; the editor
        // and its typed text stay open.
        TextButton(
          onClick = {
            softKeyboard?.hide()
            focus.clearFocus()
          },
          modifier = Modifier.heightIn(min = MIN_TOUCH).widthIn(min = MIN_TOUCH).testTag("review-line-close-keyboard-$index"),
        ) {
          Text(stringResource(R.string.review_close_keyboard))
        }
      }
    }
    if (!compact) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        cancel()
        Spacer(Modifier.width(8.dp))
        apply()
      }
    }
  }
}
