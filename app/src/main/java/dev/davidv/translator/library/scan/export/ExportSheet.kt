package dev.davidv.translator.library.scan.export

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.davidv.translator.R
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.session.ScanKind
import kotlinx.coroutines.launch
import uniffi.bindings.QualityPreset
import java.io.File

private val MIN_TOUCH = 48.dp

/**
 * "Make PDF" for scan session [sessionId]: PDF type (Automatic, Image or Hybrid, with what it gives
 * for these pages and the recognition pack when it is missing), quality with the estimated size, title, keep
 * originals and add to library, then the export's progress and its result with Save… (the system
 * file picker) and Share. One column, centred and at most 600 dp wide on tablets.
 *
 * The export runs in the application ([ScanExportRunner]); leaving or rotating this screen does
 * not stop it, and the screen shows its progress again when it is opened. [onOpenBook] opens the
 * finished book in the reader. Once an export has finished the session into the library, the
 * editor behind this screen has no pages left: Back then calls [onFinished], which leaves the scan
 * screens altogether. For a session that is still a draft the finished card offers a new PDF, so
 * pages changed afterwards can be exported again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
  sessionId: String,
  onBack: () -> Unit,
  onOpenBook: (String) -> Unit,
  onFinished: () -> Unit = onBack,
  onReview: (() -> Unit)? = null,
  viewModel: ExportViewModel = viewModel(key = "export-$sessionId", factory = ExportViewModel.factory(sessionId)),
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val message by viewModel.message.collectAsStateWithLifecycle()
  // A pack installed in Settings while this screen was in the background is seen on return.
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.recheckRecognition() }
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val snackbar = remember { SnackbarHostState() }
  val messageText = message?.let { stringResource(it) }
  LaunchedEffect(message) {
    val text = messageText ?: return@LaunchedEffect
    snackbar.showSnackbar(text, withDismissAction = true)
    viewModel.messageShown()
  }
  val saveLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_MIME)) { uri ->
      if (uri != null) viewModel.saveTo(uri)
    }
  // The result does not matter: the export runs either way, only its notification needs it.
  val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
  val startExport: () -> Unit = {
    val granted =
      Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    if (asksNotificationPermission(state.pageCount, Build.VERSION.SDK_INT, granted)) {
      notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    viewModel.start()
  }
  val share: () -> Unit = {
    scope.launch {
      val file = viewModel.shareCopy()
      if (file == null) {
        viewModel.showMessage(R.string.scan_export_save_failed)
      } else if (!shareFile(context, file, PDF_MIME)) {
        viewModel.showMessage(R.string.scan_share_unavailable)
      }
    }
  }

  // The session is gone or finished: the editor below has nothing to show.
  val closed = state.loaded && !state.draft && (state.shownResult() != null || state.missing)
  val back = if (closed) onFinished else onBack
  BackHandler(enabled = closed, onBack = onFinished)

  Scaffold(
    snackbarHost = { SnackbarHost(snackbar) },
    // The main action stays in reach below the options, however far they scroll.
    bottomBar = {
      val progress = state.progress
      val options = state.shownResult() == null && (progress == null || progress is ExportProgress.Failed)
      if (state.loaded && !state.missing && options) {
        Surface(tonalElevation = 3.dp) {
          Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
            Button(
              onClick = startExport,
              enabled = state.title.isNotBlank() && state.pageCount > 0,
              modifier =
                Modifier
                  .widthIn(max = 600.dp)
                  .fillMaxWidth()
                  .padding(horizontal = 16.dp, vertical = 12.dp)
                  .heightIn(min = 56.dp)
                  .testTag("export-start"),
            ) {
              Text(stringResource(R.string.scan_make_pdf), style = MaterialTheme.typography.titleMedium)
            }
          }
        }
      }
    },
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.scan_make_pdf), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
          IconButton(onClick = back, modifier = Modifier.testTag("export-back")) {
            Icon(painterResource(R.drawable.arrow_back), contentDescription = stringResource(R.string.a11y_back))
          }
        },
      )
    },
  ) { padding ->
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
      Column(
        Modifier
          .widthIn(max = 600.dp)
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        if (!state.loaded) return@Column
        if (state.missing) {
          FailureNote(ExportFailure.SESSION_GONE)
          return@Column
        }
        val progress = state.progress
        val shown = state.shownResult()
        when {
          progress is ExportProgress.Page -> Running(progress, onCancel = viewModel::cancel)
          shown != null -> {
            // A stopped or failed reading of the book's pages keeps the book's result on screen.
            if (progress is ExportProgress.Failed && progress.reason != ExportFailure.CANCELLED) FailureNote(progress.reason)
            Finished(
              result = shown,
              title = viewModel.finishedTitle(),
              onOpenBook = onOpenBook,
              onSave = { saveLauncher.launch(ExportViewModel.shareFileName(viewModel.finishedTitle())) },
              onShare = share,
              onAgain = if (state.draft) viewModel::reset else null,
              // Handwriting read into text can be checked word by word while the scan is kept; a
              // picture-only PDF has nothing to review.
              // Neither the button nor the "cannot be reviewed" note shows before the session row is known.
              // An Ottoman handwriting page has no recognized text; the review is where it is typed.
              reviewable =
                onReview != null &&
                  state.sessionKept != null &&
                  state.kind == ScanKind.HANDWRITING &&
                  (shown.searchablePages > 0 || state.typesText()),
              onReview = onReview.takeIf { state.sessionKept == true },
              reviewLabel = if (state.typesText()) R.string.scan_type_text else R.string.scan_review_text,
              packState = state,
              onRepairPack = viewModel::repairRecognitionPack,
              onRecognizeAgain = if (state.canRecognizeAgain(shown)) viewModel::recognizeAgain else null,
            )
          }
          else -> {
            if (state.interrupted && state.draft) InterruptedNote()
            if (progress is ExportProgress.Failed && progress.reason != ExportFailure.CANCELLED) {
              FailureNote(progress.reason)
            }
            // A handwriting scan's recognized text stays reviewable from here whenever no finished
            // result is shown, including after the app was closed.
            if (onReview != null && state.kind == ScanKind.HANDWRITING && state.reviewablePages > 0) {
              StoredTextReview(onReview)
            } else if (onReview != null && state.typesText() && state.pageCount > 0) {
              StoredTextReview(onReview, R.string.scan_type_text)
            }
            // Pages whose corners may be wrong are named before the PDF is made, with the way back
            // to the pages to check them.
            if (state.draft && state.uncheckedPages > 0) UncheckedPagesNote(state.uncheckedPages, onBack)
            Options(state, viewModel)
          }
        }
      }
    }
  }
}

/** Says how many pages still wait for a corner check, and goes back to the pages to check them. */
@Composable
private fun UncheckedPagesNote(
  count: Int,
  onCheck: () -> Unit,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
    modifier = Modifier.fillMaxWidth().testTag("export-unchecked-pages"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        pluralStringResource(R.plurals.scan_export_unchecked_pages, count, count),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onTertiaryContainer,
      )
      TextButton(onClick = onCheck, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("export-check-pages")) {
        Text(stringResource(R.string.scan_export_check_pages))
      }
    }
  }
}

/** "Review text" for the text already recognized on the scan's pages, with where corrections go. */
@Composable
private fun StoredTextReview(
  onReview: () -> Unit,
  label: Int = R.string.scan_review_text,
) {
  OutlinedButton(onClick = onReview, modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("export-review-stored")) {
    Icon(painterResource(R.drawable.draw), contentDescription = null)
    Spacer(Modifier.width(8.dp))
    Text(stringResource(label))
  }
  Text(
    stringResource(R.string.scan_review_changes_scan_only),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Options(
  state: ExportUiState,
  viewModel: ExportViewModel,
) {
  val context = LocalContext.current
  OutlinedTextField(
    value = state.title,
    onValueChange = viewModel::setTitle,
    label = { Text(stringResource(R.string.scan_export_title_label)) },
    singleLine = true,
    keyboardOptions =
      KeyboardOptions(
        capitalization = KeyboardCapitalization.Sentences,
        keyboardType = KeyboardType.Text,
        imeAction = ImeAction.Done,
      ),
    modifier = Modifier.fillMaxWidth().testTag("export-title"),
  )

  SectionTitle(R.string.scan_pdf_type)
  PdfTypeChoice(state, viewModel)

  SectionTitle(R.string.scan_quality)
  Column(Modifier.selectableGroup()) {
    for ((preset, label) in listOf(
      QualityPreset.SMALL to R.string.scan_preset_small,
      QualityPreset.BALANCED to R.string.scan_preset_balanced,
      QualityPreset.HIGH to R.string.scan_preset_high,
    )) {
      val size = state.estimate(preset)
      Row(
        Modifier
          .fillMaxWidth()
          .heightIn(min = 56.dp)
          .selectable(selected = state.preset == preset, role = Role.RadioButton, onClick = { viewModel.setPreset(preset) })
          .testTag("export-preset-${preset.name}"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RadioButton(selected = state.preset == preset, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (size != null) {
          Text(
            stringResource(R.string.scan_estimated_size, Formatter.formatShortFileSize(context, size)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
  if (state.estimates.isEmpty()) {
    Text(
      stringResource(R.string.scan_estimate_pending),
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }

  SwitchRow(
    text = stringResource(R.string.scan_keep_originals, Formatter.formatShortFileSize(context, state.originalsBytes)),
    checked = state.keepOriginals,
    onChange = viewModel::setKeepOriginals,
    tag = "export-keep-originals",
  )
  SwitchRow(
    text = stringResource(R.string.scan_add_to_library),
    checked = state.addToLibrary,
    onChange = viewModel::setAddToLibrary,
    tag = "export-add-to-library",
  )
}

/**
 * PDF type of the whole document (Automatic, Image, Hybrid), what it gives for these pages
 * ("12 Hybrid · 3 Image") and, when text recognition needs a pack, the offer to download it.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PdfTypeChoice(
  state: ExportUiState,
  viewModel: ExportViewModel,
) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.selectableGroup(),
  ) {
    // Without a recognizer for these pages no page can get text, so Hybrid cannot be asked for.
    val unsupported = state.recognition == Availability.Unsupported
    // Text pages hold reviewed handwriting only, so the choice is offered for handwriting scans.
    val types =
      listOfNotNull(
        PdfType.AUTO to R.string.scan_pdf_auto,
        PdfType.IMAGE to R.string.scan_pdf_image,
        PdfType.HYBRID to R.string.scan_pdf_hybrid,
        (PdfType.TEXT to R.string.scan_pdf_text).takeIf { state.kind == ScanKind.HANDWRITING },
      )
    for ((type, label) in types) {
      val selected = state.pdfType == type
      val textOff = type == PdfType.TEXT && (!state.textModeAvailable || unsupported)
      FilterChip(
        selected = selected,
        enabled = !(unsupported && type == PdfType.HYBRID && !selected) && !(textOff && !selected),
        onClick = { viewModel.setPdfType(type) },
        label = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge) },
        leadingIcon =
          if (selected) {
            { Icon(painterResource(R.drawable.check), contentDescription = null, modifier = Modifier.size(18.dp)) }
          } else {
            null
          },
        modifier =
          Modifier
            .heightIn(min = MIN_TOUCH)
            .semantics { role = Role.RadioButton }
            .testTag("export-type-${type.name}"),
      )
    }
  }
  if (state.recognition == Availability.Unsupported) {
    // An Ottoman scan says why nothing reads it and where its pack, or its typed text, comes from.
    val note =
      when {
        !AppLanguages.isOttoman(state.language) -> R.string.scan_handwriting_no_recognition
        state.kind == ScanKind.HANDWRITING -> R.string.scan_ota_handwriting_no_recognition
        else -> R.string.scan_ota_print_pack_missing
      }
    Text(
      stringResource(note),
      style = MaterialTheme.typography.bodyMedium,
      modifier = Modifier.testTag("export-no-recognition"),
    )
  } else {
    Text(
      stringResource(R.string.scan_pdf_type_hint),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
  if (state.kind == ScanKind.HANDWRITING && !state.textModeAvailable) {
    Text(
      stringResource(R.string.scan_text_mode_unavailable),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("export-text-unavailable"),
    )
  }
  if (state.pdfType == PdfType.TEXT) {
    Text(stringResource(R.string.scan_text_mode_hint), style = MaterialTheme.typography.bodyMedium)
    SwitchRow(
      text = stringResource(R.string.scan_append_originals),
      checked = state.appendOriginals,
      onChange = viewModel::setAppendOriginals,
      tag = "export-append-originals",
    )
    if (!state.appendOriginals) {
      Text(
        stringResource(R.string.scan_append_originals_off_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("export-append-originals-warning"),
      )
    }
  }
  if (state.pageCount > 0 && (state.pdfType == PdfType.IMAGE || state.recognition != null)) {
    Text(
      modeSummary(state.textPages, state.unreadPages, state.imagePages),
      style = MaterialTheme.typography.titleSmall,
      modifier = Modifier.testTag("export-mode-summary"),
    )
  }
  if (state.pdfType == PdfType.IMAGE) return
  val needs = state.recognition as? Availability.NeedsPack
  val upgrade = state.upgradeBytes
  when {
    needs != null ->
      PackOffer(
        note = R.string.scan_need_ocr_pack_note,
        action = R.string.scan_need_ocr_pack,
        bytes = needs.bytes,
        state = state,
        onDownload = viewModel::downloadRecognitionPack,
      )
    upgrade != null ->
      PackOffer(
        note = R.string.scan_quality_pack_note,
        action = R.string.scan_quality_pack_download,
        bytes = upgrade,
        state = state,
        onDownload = viewModel::downloadRecognitionPack,
      )
  }
}

/**
 * A recognition pack offer: [note], then the download's progress or a button ([action], or "Try
 * again" after a failed download) with the size [bytes] (0 when unknown). A failed download and a
 * pack missing from the download list each stay on screen with what to do, until a new download
 * starts. [done], when set, replaces the button once the download ended: the pack is in place.
 */
@Composable
private fun PackOffer(
  note: Int,
  action: Int,
  bytes: Long,
  state: ExportUiState,
  onDownload: () -> Unit,
  done: Int? = null,
) {
  val context = LocalContext.current
  val progress = state.packProgress
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    modifier = Modifier.fillMaxWidth().testTag("export-pack-offer"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(stringResource(note), style = MaterialTheme.typography.bodyMedium)
      if (progress != null) {
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().testTag("export-pack-progress"))
        return@Column
      }
      if (done != null && !state.packFailed) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("export-pack-done"),
        ) {
          Icon(painterResource(R.drawable.check), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
          Spacer(Modifier.width(8.dp))
          Text(stringResource(done), style = MaterialTheme.typography.bodyMedium)
        }
        return@Column
      }
      val problem =
        when {
          state.packNotListed -> R.string.scan_pack_not_listed
          state.packFailed && state.packSecureConnection -> R.string.scan_pack_failed_secure
          state.packFailed -> R.string.scan_pack_failed
          else -> null
        }
      if (problem != null) {
        Row(
          verticalAlignment = Alignment.Top,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("export-pack-problem"),
        ) {
          Icon(painterResource(R.drawable.warning), contentDescription = null, tint = MaterialTheme.colorScheme.error)
          Spacer(Modifier.width(8.dp))
          Text(stringResource(problem), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
      }
      OutlinedButton(
        onClick = onDownload,
        modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("export-pack-download"),
      ) {
        Icon(painterResource(if (problem != null) R.drawable.refresh else R.drawable.download), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(if (problem != null) R.string.scan_pack_retry else action))
      }
      if (bytes > 0) {
        Text(
          stringResource(R.string.scan_estimated_size, Formatter.formatShortFileSize(context, bytes)),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
  }
}

@Composable
private fun SectionTitle(res: Int) {
  Text(
    stringResource(res),
    style = MaterialTheme.typography.titleMedium,
    modifier = Modifier.semantics { heading() },
  )
}

@Composable
private fun SwitchRow(
  text: String,
  checked: Boolean,
  onChange: (Boolean) -> Unit,
  tag: String,
) {
  Row(
    Modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp)
      .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
      .testTag(tag),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 12.dp))
    Switch(checked = checked, onCheckedChange = null)
  }
}

@Composable
private fun Running(
  progress: ExportProgress.Page,
  onCancel: () -> Unit,
) {
  val stage =
    stringResource(
      when (progress.stage) {
        ExportStage.PROCESSING -> R.string.scan_stage_processing
        ExportStage.RECOGNIZING -> R.string.scan_stage_recognizing
        ExportStage.WRITING -> R.string.scan_stage_writing
        ExportStage.VERIFYING -> R.string.scan_stage_verifying
      },
    )
  Column(Modifier.fillMaxWidth().testTag("export-progress"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    if (progress.cancelling) {
      Stopping()
      return@Column
    }
    if (progress.total > 0) {
      val shown = (progress.index + 1).coerceAtMost(progress.total)
      Text(stringResource(R.string.scan_progress, shown, progress.total, stage), style = MaterialTheme.typography.titleMedium)
      LinearProgressIndicator(
        progress = { (progress.index.toFloat() / progress.total).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth(),
      )
    } else {
      Text(stage, style = MaterialTheme.typography.titleMedium)
      LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    // Only an export under the foreground service is kept alive when the user leaves the app.
    if (progress.inService) {
      Text(
        stringResource(R.string.scan_export_leave_hint),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("export-leave-hint"),
      )
    }
    // Once the PDF is written and being checked or added to the library it can no longer be stopped.
    if (ScanExportRunner.stoppable(progress)) {
      OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("export-cancel")) {
        Text(stringResource(R.string.scan_export_cancel))
      }
    }
  }
}

/** The export was stopped and ends once the native step in progress returns. */
@Composable
private fun Stopping() {
  Text(
    stringResource(R.string.scan_export_cancelling),
    style = MaterialTheme.typography.titleMedium,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("export-cancelling"),
  )
  LinearProgressIndicator(Modifier.fillMaxWidth())
  Text(stringResource(R.string.scan_export_cancelling_hint), style = MaterialTheme.typography.bodyMedium)
  OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.heightIn(min = MIN_TOUCH).testTag("export-cancel")) {
    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    Spacer(Modifier.width(8.dp))
    Text(stringResource(R.string.scan_export_cancelling))
  }
}

@Composable
private fun Finished(
  result: ExportResult,
  title: String,
  onOpenBook: (String) -> Unit,
  onSave: () -> Unit,
  onShare: () -> Unit,
  onAgain: (() -> Unit)?,
  reviewable: Boolean = false,
  onReview: (() -> Unit)? = null,
  reviewLabel: Int = R.string.scan_review_text,
  packState: ExportUiState? = null,
  onRepairPack: () -> Unit = {},
  onRecognizeAgain: (() -> Unit)? = null,
) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    modifier = Modifier.fillMaxWidth().testTag("export-done"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.check), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(
          stringResource(R.string.scan_export_ready),
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.semantics { heading() },
        )
      }
      val note =
        when {
          result.alreadyInLibrary -> stringResource(R.string.scan_already_in_library)
          result.bookId != null -> stringResource(R.string.scan_export_in_library, title)
          else -> stringResource(R.string.scan_export_file_only)
        }
      Text(note, style = MaterialTheme.typography.bodyLarge)
      if (result.searchablePages > 0 || result.unsearchablePages > 0) {
        Text(
          modeSummary(result.searchablePages, 0, result.pageCount - result.searchablePages),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag("export-result-summary"),
        )
      }
      // Pages where recognition failed, and pages not read because the pack is missing, are told
      // apart from pages that hold no text.
      val noText = result.unsearchablePages - result.failedPages - result.noPackPages
      if (result.noPackPages > 0) {
        Text(
          pluralStringResource(R.plurals.scan_no_pack_pages, result.noPackPages, result.noPackPages),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag("export-no-pack"),
        )
      }
      if (noText > 0) {
        Text(stringResource(R.string.scan_unsearchable_pages, noText), style = MaterialTheme.typography.bodyMedium)
      }
      if (result.failedPages > 0) {
        Text(
          stringResource(R.string.scan_recognition_failed_pages, result.failedPages),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.testTag("export-recognition-failed"),
        )
      }
    }
  }
  if (result.failedPages > 0) {
    // What to do next is what this screen offers: a new PDF of a draft, or a new reading of the
    // failed pages into the library book while its scan is kept.
    val retry =
      when {
        onAgain != null -> FailureRetry.NEW_PDF
        onRecognizeAgain != null -> FailureRetry.RECOGNIZE
        else -> null
      }
    // Only a model error makes a new download of the pack worth its data.
    if (result.failure == RecognitionFailure.PACK && packState != null) {
      PackOffer(
        note =
          when (retry) {
            FailureRetry.NEW_PDF -> R.string.scan_pack_damaged_note
            FailureRetry.RECOGNIZE -> R.string.scan_pack_damaged_note_book
            null -> R.string.scan_pack_damaged_note_only
          },
        action = R.string.scan_pack_redownload,
        bytes = 0,
        state = packState,
        onDownload = onRepairPack,
        done = R.string.scan_pack_repaired.takeIf { packState.packRepair == PackRepair.DONE },
      )
    } else if (retry != null) {
      val image = result.failure == RecognitionFailure.IMAGE
      val note =
        when (retry) {
          FailureRetry.NEW_PDF -> if (image) R.string.scan_page_image_unreadable_note else R.string.scan_recognition_failed_retry_note
          FailureRetry.RECOGNIZE -> if (image) R.string.scan_page_image_unreadable_note_book else R.string.scan_recognition_failed_retry_note_book
        }
      Text(stringResource(note), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("export-recognition-retry-note"))
    }
    if (retry == null && result.bookId != null && packState?.sessionKept == false) {
      Text(
        stringResource(R.string.scan_recognition_cannot_retry),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.testTag("export-recognition-cannot-retry"),
      )
    }
    onRecognizeAgain?.let { recognize ->
      OutlinedButton(onClick = recognize, modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("export-recognize-again")) {
        Icon(painterResource(R.drawable.refresh), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.scan_recognize_again))
      }
    }
  }
  result.bookId?.let { bookId ->
    Button(onClick = { onOpenBook(bookId) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("export-open-book")) {
      Icon(painterResource(R.drawable.chrome_reader_mode), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_export_open_book), style = MaterialTheme.typography.titleMedium)
    }
  }
  if (reviewable) {
    val review = onReview
    if (review != null) {
      OutlinedButton(onClick = review, modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("export-review")) {
        Icon(painterResource(R.drawable.draw), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(reviewLabel))
      }
      // Corrections go to the scan's recognition files; a PDF or book made already keeps its text.
      Text(
        stringResource(if (result.bookId != null) R.string.scan_review_updates_book else R.string.scan_review_changes_scan_only),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("export-review-note"),
      )
    } else {
      Text(
        stringResource(R.string.scan_review_unavailable),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("export-review-unavailable"),
      )
    }
  }
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    OutlinedButton(onClick = onSave, modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH).testTag("export-save")) {
      Icon(painterResource(R.drawable.save), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_save_as), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    OutlinedButton(onClick = onShare, modifier = Modifier.weight(1f).heightIn(min = MIN_TOUCH).testTag("export-share")) {
      Icon(painterResource(R.drawable.share), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_share), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
  }
  onAgain?.let { again ->
    TextButton(onClick = again, modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH).testTag("export-again")) {
      Icon(painterResource(R.drawable.refresh), contentDescription = null)
      Spacer(Modifier.width(8.dp))
      Text(stringResource(R.string.scan_export_again))
    }
  }
}

/** The retry the finished card offers for pages whose recognition failed. */
private enum class FailureRetry { NEW_PDF, RECOGNIZE }

/** This draft's last export was cut off when the app's process ended; its pages are unchanged. */
@Composable
private fun InterruptedNote() {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }.testTag("export-interrupted"),
  ) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.warning), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
      Spacer(Modifier.width(12.dp))
      Text(stringResource(R.string.scan_export_interrupted), color = MaterialTheme.colorScheme.onErrorContainer)
    }
  }
}

@Composable
private fun FailureNote(reason: ExportFailure) {
  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    modifier = Modifier.fillMaxWidth().testTag("export-failed"),
  ) {
    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(painterResource(R.drawable.warning), contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
      Spacer(Modifier.width(12.dp))
      Column {
        val text = if (reason == ExportFailure.SESSION_GONE) R.string.scan_export_session_gone else R.string.scan_export_failed
        Text(stringResource(text), color = MaterialTheme.colorScheme.onErrorContainer)
        if (reason == ExportFailure.NO_SPACE) {
          Text(stringResource(R.string.scan_no_space), color = MaterialTheme.colorScheme.onErrorContainer)
        }
      }
    }
  }
}

/**
 * Offers [file] to other apps through the app's file provider with read access for the receiver
 * only. Returns false when no app can receive it.
 */
internal fun shareFile(
  context: Context,
  file: File,
  mime: String,
): Boolean {
  val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
  val send =
    Intent(Intent.ACTION_SEND)
      .setType(mime)
      .putExtra(Intent.EXTRA_STREAM, uri)
      .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  send.clipData = ClipData.newRawUri(file.name, uri)
  return try {
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    true
  } catch (_: ActivityNotFoundException) {
    false
  }
}

internal const val PDF_MIME = "application/pdf"

/**
 * Whether starting an export of [pageCount] pages asks for the notification permission. On
 * Android 13+ ([sdkInt] 33) the service's progress, Cancel and "PDF ready" notifications stay
 * hidden until the permission is [granted]. Only an export of more than
 * [ScanExportRunner.IN_APP_MAX_PAGES] pages asks: the user usually leaves such an export, while a
 * shorter one is watched on screen and a system dialog there adds little.
 */
internal fun asksNotificationPermission(
  pageCount: Int,
  sdkInt: Int,
  granted: Boolean,
): Boolean = pageCount > ScanExportRunner.IN_APP_MAX_PAGES && sdkInt >= 33 && !granted

/**
 * The line that tells how many pages hold text, are read when the PDF is made and stay pictures.
 * The form and the finished result build it from the same parts; a part with no page is left out.
 */
@Composable
private fun modeSummary(
  text: Int,
  unread: Int,
  image: Int,
): String =
  listOfNotNull(
    stringResource(R.string.scan_count_text, text).takeIf { text > 0 },
    stringResource(R.string.scan_count_unread, unread).takeIf { unread > 0 },
    stringResource(R.string.scan_count_image, image).takeIf { image > 0 },
  ).joinToString(" · ")
