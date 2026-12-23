package dev.davidv.translator.library.reader

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.FailedStep
import dev.davidv.translator.library.translate.LoadingStage
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE
import dev.davidv.translator.library.translate.TranslationStatus
import dev.davidv.translator.localizedName
import java.util.Locale

/**
 * Space between two paragraphs. Sentences of one paragraph touch, so the only gap inside a
 * paragraph is the vertical padding of its sentence rows.
 */
private val PARAGRAPH_GAP = 16.dp

/**
 * Extra space between two translated sentences of one paragraph, so each translation stays
 * visibly paired with the faded source below it.
 */
private val PAIR_GAP = 6.dp

/** Vertical padding of a sentence row, which also frames its selection highlight. */
private val SENTENCE_PADDING = 4.dp

/** Smallest touch target of a pane control. */
private val MIN_TOUCH_TARGET = 48.dp

/**
 * Lays a Material button out at least [MIN_TOUCH_TARGET] in both directions. Material buttons draw
 * a 40 dp body and only widen their touch area, so without this the control itself is 40 dp.
 */
private fun Modifier.touchTarget(): Modifier = sizeIn(minWidth = MIN_TOUCH_TARGET, minHeight = MIN_TOUCH_TARGET)

/**
 * The text pane: the sentences of [panePage] with their Turkish translations, or what stands in
 * their way (loading, a missing pack, an error, an empty page, an unknown language).
 *
 * A translation is drawn left to right; the source below it, small and faded, follows the
 * direction of its own text, so Hebrew or Arabic sources read right to left. A book that is not
 * translated shows its text alone. A tap selects a sentence; a long press offers copy (source,
 * newline, translation) and share. "Sync" appears while the pane shows another page than the
 * reader ([readerPage]). [languageName] names a catalog code for the missing-pack message; pass
 * [catalogLanguageName] of the catalog's languages.
 *
 * [onDownloadPack] gets the missing translation pack. [onDownloadOcrPack] gets OCR: the OCR pack
 * for a scanned page or the once-per-book suggestion ([showOcrPrompt]), see
 * [dev.davidv.translator.library.translate.BookTextViewModel.downloadOcrPack]. Both lead to
 * [packDownload]: a confirmation naming the packs and their size, then the download's progress
 * with a cancel, or its failure with a retry and the language manager; [packActions] answer them.
 */
@Composable
fun TranslationPane(
  state: PaneState,
  panePage: Int,
  readerPage: Int,
  pageCount: Int,
  selectedId: String?,
  onSelect: (String) -> Unit,
  onShowPage: (Int) -> Unit,
  onSync: () -> Unit,
  onRetry: () -> Unit,
  onDownloadPack: () -> Unit,
  onDownloadOcrPack: () -> Unit,
  onDownloadQualityPack: () -> Unit,
  onChooseLanguage: () -> Unit,
  modifier: Modifier = Modifier,
  showOcrPrompt: Boolean = false,
  onDismissOcrPrompt: () -> Unit = {},
  languageName: (String) -> String = ::defaultLanguageName,
  packDownload: PackDownload = PackDownload.Idle,
  packActions: PackDownloadActions = PackDownloadActions(),
) {
  if (packDownload is PackDownload.Confirm) {
    PackDownloadDialog(packDownload.offer, languageName, packActions)
  }
  Column(modifier.fillMaxSize()) {
    // A download started from the OCR suggestion is followed here; a missing-pack page shows it in place.
    if (state !is PaneState.MissingPack && (packDownload is PackDownload.Running || packDownload is PackDownload.Failed)) {
      Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          PackDownloadStatus(packDownload, packActions)
        }
      }
    }
    if (showOcrPrompt) {
      OcrPrompt(
        onDownload = {
          onDownloadOcrPack()
          onDismissOcrPrompt()
        },
        onDismiss = onDismissOcrPrompt,
      )
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
      PaneContent(
        state,
        panePage,
        selectedId,
        onSelect,
        onRetry,
        onDownloadPack,
        onDownloadOcrPack,
        onDownloadQualityPack,
        onChooseLanguage,
        languageName,
        packDownload,
        packActions,
      )
    }
    HorizontalDivider()
    PaneNavigation(panePage, readerPage, pageCount, onShowPage, onSync)
  }
}

@Composable
private fun PaneContent(
  state: PaneState,
  panePage: Int,
  selectedId: String?,
  onSelect: (String) -> Unit,
  onRetry: () -> Unit,
  onDownloadPack: () -> Unit,
  onDownloadOcrPack: () -> Unit,
  onDownloadQualityPack: () -> Unit,
  onChooseLanguage: () -> Unit,
  languageName: (String) -> String,
  packDownload: PackDownload,
  packActions: PackDownloadActions,
) {
  when (state) {
    is PaneState.Loading ->
      Notice(Modifier.testTag("pane-loading")) {
        CircularProgressIndicator()
        val message =
          when (state.stage) {
            LoadingStage.LANGUAGE -> R.string.pane_loading_language
            LoadingStage.PAGE_TEXT -> R.string.pane_loading_text
            LoadingStage.OCR -> R.string.pane_loading_ocr
            LoadingStage.TRANSLATION -> R.string.pane_loading_translation
          }
        NoticeText(stringResource(message))
        if (state.stage == LoadingStage.LANGUAGE) {
          // Detection can take long on a scanned book; the choice is offered while it runs.
          OutlinedButton(onClick = onChooseLanguage, modifier = Modifier.testTag("pane-choose-language").touchTarget()) {
            Text(stringResource(R.string.pane_choose_language))
          }
        }
      }
    is PaneState.Ready ->
      Column(Modifier.fillMaxSize()) {
        if (state.ocrQualityLow) {
          Banner(stringResource(R.string.pane_ocr_low_quality), Modifier.testTag("pane-ocr-quality")) {
            TextButton(onClick = onDownloadQualityPack, modifier = Modifier.testTag("pane-download-quality").touchTarget()) {
              Text(stringResource(R.string.pane_download_quality_pack))
            }
          }
        }
        if (state.translating) {
          LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          Text(
            stringResource(R.string.pane_loading_translation),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("pane-translating"),
          )
        }
        SegmentList(state.segments, panePage, selectedId, onSelect, Modifier.weight(1f).testTag("pane-ready"))
      }
    is PaneState.MissingPack ->
      Notice(Modifier.testTag("pane-missing-pack")) {
        if (state.kind == MissingPackKind.TRANSLATION) {
          val name = state.sourceLanguage?.let(languageName).orEmpty()
          NoticeText(stringResource(R.string.pane_missing_translation_pack, name))
          NoticeText(stringResource(R.string.pane_missing_translation_cached), secondary = true)
        } else {
          NoticeText(stringResource(R.string.pane_missing_ocr_pack))
        }
        if (packDownload is PackDownload.Running || packDownload is PackDownload.Failed) {
          PackDownloadStatus(packDownload, packActions)
        } else {
          val download = if (state.kind == MissingPackKind.OCR) onDownloadOcrPack else onDownloadPack
          OutlinedButton(onClick = download, modifier = Modifier.testTag("pane-download-pack").touchTarget()) {
            Text(stringResource(R.string.pane_download_pack))
          }
          // After a pack is installed elsewhere the page is prepared again from here.
          TextButton(onClick = onRetry, modifier = Modifier.testTag("pane-retry").touchTarget()) {
            Text(stringResource(R.string.pane_retry))
          }
        }
      }
    is PaneState.Failed ->
      Column(Modifier.fillMaxSize()) {
        val message =
          when (state.step) {
            FailedStep.LANGUAGE -> stringResource(R.string.pane_language_failed)
            FailedStep.PAGE_TEXT -> stringResource(R.string.pane_page_text_failed, stringResource(failureReasonText(state.reason)))
            FailedStep.TRANSLATION -> stringResource(R.string.pane_translation_failed, stringResource(failureReasonText(state.reason)))
          }
        Banner(message, Modifier.testTag("pane-error")) {
          if (state.step == FailedStep.LANGUAGE) {
            TextButton(onClick = onChooseLanguage, modifier = Modifier.testTag("pane-choose-language").touchTarget()) {
              Text(stringResource(R.string.pane_choose_language))
            }
          }
          TextButton(onClick = onRetry, modifier = Modifier.testTag("pane-retry").touchTarget()) {
            Text(stringResource(R.string.pane_retry))
          }
        }
        if (state.segments.isNotEmpty()) {
          SegmentList(state.segments, panePage, selectedId, onSelect, Modifier.weight(1f))
        }
      }
    is PaneState.EmptyPage ->
      Notice(Modifier.testTag("pane-empty")) { NoticeText(stringResource(R.string.pane_empty_page)) }
    PaneState.LanguageUnknown ->
      Notice(Modifier.testTag("pane-language-unknown")) {
        NoticeText(stringResource(R.string.pane_language_unknown))
        OutlinedButton(onClick = onChooseLanguage, modifier = Modifier.testTag("pane-choose-language").touchTarget()) {
          Text(stringResource(R.string.pane_choose_language))
        }
      }
  }
}

/** What the pane's pack download controls do; see [TranslationPane]. */
class PackDownloadActions(
  val onConfirm: () -> Unit = {},
  val onDismiss: () -> Unit = {},
  val onCancel: () -> Unit = {},
  val onRetry: () -> Unit = {},
  val onOpenLanguageManager: () -> Unit = {},
)

/**
 * Asks before a download: the language pair or the OCR language in the title, the total size
 * below it, and for a pair that needs more than one pack, the packs it downloads. Nothing is
 * downloaded on dismiss.
 */
@Composable
private fun PackDownloadDialog(
  offer: PackOffer,
  languageName: (String) -> String,
  actions: PackDownloadActions,
) {
  val context = LocalContext.current
  val size = Formatter.formatShortFileSize(context, offer.sizeBytes)
  val source = languageName(offer.sourceLanguage)
  val title =
    when (offer.kind) {
      MissingPackKind.TRANSLATION -> stringResource(R.string.pane_pack_confirm_translation, source)
      MissingPackKind.OCR -> stringResource(R.string.pane_pack_confirm_ocr, source)
    }
  AlertDialog(
    onDismissRequest = actions.onDismiss,
    modifier = Modifier.testTag("pane-pack-dialog"),
    title = { Text(title) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The size has a line of its own, so a wrapped title never leaves it alone on a line.
        Text(stringResource(R.string.pane_pack_confirm_size, size), modifier = Modifier.testTag("pane-pack-size"))
        if (offer.parts.size > 1) {
          val names = offer.parts.joinToString(", ") { languageName(it.language) }
          Text(stringResource(R.string.pane_pack_confirm_parts, names))
        }
        Text(stringResource(R.string.pane_pack_confirm_network))
      }
    },
    confirmButton = {
      TextButton(onClick = actions.onConfirm, modifier = Modifier.testTag("pane-pack-confirm").touchTarget()) {
        Text(stringResource(R.string.pane_pack_download))
      }
    },
    dismissButton = {
      TextButton(onClick = actions.onDismiss, modifier = Modifier.testTag("pane-pack-dismiss").touchTarget()) {
        Text(stringResource(R.string.pane_pack_not_now))
      }
    },
  )
}

/** A running download's percentage and cancel, or a failed download's retry and the language manager. */
@Composable
private fun PackDownloadStatus(
  download: PackDownload,
  actions: PackDownloadActions,
) {
  when (download) {
    is PackDownload.Running -> {
      NoticeText(stringResource(R.string.pane_pack_downloading, download.percent))
      LinearProgressIndicator(
        progress = { download.percent / FULL_PERCENT },
        modifier = Modifier.fillMaxWidth().testTag("pane-pack-progress"),
      )
      OutlinedButton(onClick = actions.onCancel, modifier = Modifier.testTag("pane-pack-cancel").touchTarget()) {
        Text(stringResource(R.string.pane_pack_cancel))
      }
    }
    is PackDownload.Failed -> {
      NoticeText(stringResource(R.string.pane_pack_failed))
      Button(onClick = actions.onRetry, modifier = Modifier.testTag("pane-pack-retry").touchTarget()) {
        Text(stringResource(R.string.pane_retry))
      }
      TextButton(onClick = actions.onOpenLanguageManager, modifier = Modifier.testTag("pane-open-language-manager").touchTarget()) {
        Text(stringResource(R.string.pane_open_language_manager))
      }
    }
    else -> Unit
  }
}

private const val FULL_PERCENT = 100f

/** The localized text of a failure reason, shown after the failed step. */
@StringRes
internal fun failureReasonText(reason: FailureReason): Int =
  when (reason) {
    FailureReason.FILE_UNREADABLE -> R.string.pane_failure_file_unreadable
    FailureReason.PASSWORD -> R.string.pane_failure_password
    FailureReason.OCR_FAILED -> R.string.pane_failure_ocr
    FailureReason.TRANSLATION_FAILED -> R.string.pane_failure_translation
    FailureReason.INTERNAL -> R.string.pane_failure_internal
  }

/** The sentences of one page; the list starts at the top whenever the page changes. */
@Composable
private fun SegmentList(
  segments: List<PaneSegment>,
  page: Int,
  selectedId: String?,
  onSelect: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  key(page) {
    val listState = rememberLazyListState()
    LazyColumn(modifier.fillMaxWidth(), state = listState) {
      itemsIndexed(segments, key = { _, segment -> segment.id }) { index, segment ->
        val previous = segments.getOrNull(index - 1)
        // A new paragraph within this page result gets a gap; the index is only compared with its
        // neighbour here, never used as a key.
        val gap =
          when {
            previous == null -> 0.dp
            previous.paragraphIndex != segment.paragraphIndex -> PARAGRAPH_GAP
            previous.translation != null || segment.translation != null -> PAIR_GAP
            else -> 0.dp
          }
        SegmentItem(segment, isSelected = segment.id == selectedId, onSelect = onSelect, modifier = Modifier.padding(top = gap))
      }
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SegmentItem(
  segment: PaneSegment,
  isSelected: Boolean,
  onSelect: (String) -> Unit,
  modifier: Modifier = Modifier,
) {
  var menu by remember { mutableStateOf(false) }
  val context = LocalContext.current
  val clipboard = LocalClipboardManager.current
  val background = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
  val content = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
  val faded = if (isSelected) content else MaterialTheme.colorScheme.onSurfaceVariant
  Box(modifier) {
    Column(
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp)
        .background(background, RoundedCornerShape(8.dp))
        .combinedClickable(
          onClickLabel = stringResource(R.string.pane_show_on_page),
          onLongClickLabel = stringResource(R.string.pane_segment_actions),
          onLongClick = { menu = true },
          onClick = { onSelect(segment.id) },
        ).semantics { selected = isSelected }
        // No minimum height: a one-line sentence padded to 48 dp would open a gap wider than a
        // paragraph break. The rows of a paragraph touch and span the pane, so every tap there
        // lands on one of them; where no other row lies, Compose extends the hit area of a row
        // to the 48 dp minimum touch target.
        .padding(horizontal = 8.dp, vertical = SENTENCE_PADDING)
        .testTag("pane-segment-${segment.id}"),
    ) {
      val translation = segment.translation
      if (translation != null) {
        Text(
          translation,
          color = content,
          style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
          modifier = Modifier.testTag("pane-translation-${segment.id}"),
        )
        if (segment.status == TranslationStatus.SUSPECT) {
          Note(stringResource(R.string.pane_segment_suspect), MaterialTheme.colorScheme.tertiary)
        }
        Text(
          segment.source,
          color = faded,
          style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
          modifier = Modifier.padding(top = 2.dp).testTag("pane-source-${segment.id}"),
        )
      } else {
        Text(
          segment.source,
          color = content,
          style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
          modifier = Modifier.testTag("pane-source-${segment.id}"),
        )
        if (segment.status == TranslationStatus.FAILED) {
          Note(stringResource(R.string.pane_segment_failed), MaterialTheme.colorScheme.error)
        }
      }
    }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.pane_copy)) },
        onClick = {
          menu = false
          clipboard.setText(AnnotatedString(segment.shareText()))
          // Android 13 and later confirm a copy themselves.
          if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, R.string.pane_copied, Toast.LENGTH_SHORT).show()
          }
        },
        modifier = Modifier.testTag("pane-copy"),
      )
      DropdownMenuItem(
        text = { Text(stringResource(R.string.pane_share)) },
        onClick = {
          menu = false
          share(context, segment.shareText())
        },
        modifier = Modifier.testTag("pane-share"),
      )
    }
  }
}

/** Source, a newline and the translation; the source alone when there is no translation. */
internal fun PaneSegment.shareText(): String = translation?.let { "$source\n$it" } ?: source

private fun share(
  context: Context,
  text: String,
) {
  val send =
    Intent(Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(Intent.EXTRA_TEXT, text)
    }
  try {
    context.startActivity(Intent.createChooser(send, null))
  } catch (e: ActivityNotFoundException) {
    // No app can receive text; sharing is simply unavailable.
  }
}

/** Previous and next page of the pane, its page label and, while it differs from the reader, "Sync". */
@Composable
private fun PaneNavigation(
  panePage: Int,
  readerPage: Int,
  pageCount: Int,
  onShowPage: (Int) -> Unit,
  onSync: () -> Unit,
) {
  // The chevron points to the right in left-to-right layouts; "previous" is its mirror image.
  val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
  Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = { onShowPage(panePage - 1) }, enabled = panePage > 0, modifier = Modifier.testTag("pane-prev").touchTarget()) {
      Icon(
        painterResource(R.drawable.chevron_right),
        contentDescription = stringResource(R.string.pane_previous_page),
        modifier = Modifier.scale(scaleX = if (rtl) 1f else -1f, scaleY = 1f),
      )
    }
    Text(
      stringResource(R.string.pane_page_label, panePage + 1),
      modifier = Modifier.weight(1f),
      textAlign = TextAlign.Center,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
    )
    if (panePage != readerPage) {
      TextButton(onClick = onSync, modifier = Modifier.testTag("pane-sync").touchTarget()) {
        Text(stringResource(R.string.pane_sync), maxLines = 1)
      }
    }
    IconButton(
      onClick = { onShowPage(panePage + 1) },
      enabled = panePage < pageCount - 1,
      modifier = Modifier.testTag("pane-next").touchTarget(),
    ) {
      Icon(
        painterResource(R.drawable.chevron_right),
        contentDescription = stringResource(R.string.pane_next_page),
        modifier = Modifier.scale(scaleX = if (rtl) -1f else 1f, scaleY = 1f),
      )
    }
  }
}

/** Suggests the OCR pack once per book when a page was read from a short text layer only. */
@Composable
private fun OcrPrompt(
  onDownload: () -> Unit,
  onDismiss: () -> Unit,
) {
  Banner(stringResource(R.string.pane_ocr_recommended), Modifier.testTag("pane-ocr-prompt")) {
    TextButton(onClick = onDismiss, modifier = Modifier.testTag("pane-ocr-prompt-dismiss").touchTarget()) {
      Text(stringResource(R.string.common_close))
    }
    TextButton(onClick = onDownload, modifier = Modifier.testTag("pane-ocr-prompt-download").touchTarget()) {
      Text(stringResource(R.string.pane_download_pack))
    }
  }
}

/** A message with its actions below it, so long text and large fonts never push a button away. */
@Composable
private fun Banner(
  message: String,
  modifier: Modifier = Modifier,
  actions: @Composable () -> Unit,
) {
  Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier.fillMaxWidth()) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp)) {
      Text(message, style = MaterialTheme.typography.bodyMedium)
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
    }
  }
}

/** Centered message and actions; it scrolls when large fonts make it taller than the pane. */
@Composable
private fun Notice(
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit,
) {
  BoxWithConstraints(modifier.fillMaxSize()) {
    Column(
      Modifier
        .verticalScroll(rememberScrollState())
        .fillMaxWidth()
        .heightIn(min = maxHeight)
        .padding(24.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      content()
    }
  }
}

@Composable
private fun NoticeText(
  text: String,
  secondary: Boolean = false,
) {
  Text(
    text,
    style = if (secondary) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
    color = if (secondary) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
    textAlign = TextAlign.Center,
  )
}

@Composable
private fun Note(
  text: String,
  color: Color,
) {
  Text(text, color = color, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp))
}

/**
 * Lets the user name the book's language: "Turkish, don't translate" first, then the catalog
 * languages sorted by their localized names. [onChoose] receives a catalog code and whether to
 * translate. The book's current choice ([currentLanguage], [currentTranslate]) is shown selected.
 */
@Composable
fun BookLanguageDialog(
  languages: List<Language>,
  onChoose: (code: String, translate: Boolean) -> Unit,
  onDismiss: () -> Unit,
  currentLanguage: String? = null,
  currentTranslate: Boolean = true,
) {
  val locale = Locale.getDefault()
  val sorted =
    remember(languages, locale) {
      languages.filter { it.code != TARGET_LANGUAGE_CODE }.sortedBy { it.localizedName(locale).lowercase(locale) }
    }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.pane_choose_language)) },
    text = {
      LazyColumn(Modifier.testTag("source-language-list")) {
        item {
          LanguageRow(
            stringResource(R.string.reader_source_turkish_no_translate),
            selected = currentLanguage == TARGET_LANGUAGE_CODE && !currentTranslate,
            Modifier.testTag("source-language-no-translate"),
          ) { onChoose(TARGET_LANGUAGE_CODE, false) }
        }
        itemsIndexed(sorted, key = { _, language -> language.code }) { _, language ->
          LanguageRow(
            language.localizedName(locale),
            selected = language.code == currentLanguage,
            Modifier.testTag("source-language-${language.code}"),
          ) {
            onChoose(language.code, true)
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.touchTarget()) { Text(stringResource(R.string.common_cancel)) } },
  )
}

/** One choice of [BookLanguageDialog]; a radio mark shows the [selected] one. */
@Composable
private fun LanguageRow(
  name: String,
  selected: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
        .heightIn(min = 48.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    RadioButton(selected = selected, onClick = null)
    Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 12.dp))
  }
}

/**
 * Names a catalog code with the catalog's localized language name ([localizedName]); a code the
 * catalog does not list falls back to the platform's display name.
 */
fun catalogLanguageName(languages: List<Language>): (String) -> String {
  val byCode = languages.associateBy { it.code }
  return { code -> byCode[code]?.localizedName() ?: defaultLanguageName(code) }
}

/** Display name of a catalog code from the platform locale data; the fallback of [catalogLanguageName]. */
private fun defaultLanguageName(code: String): String {
  val tag = code.replace('_', '-')
  val locale = Locale.getDefault()
  val name = Locale.forLanguageTag(tag).getDisplayName(locale)
  return if (name.isBlank()) code else name.replaceFirstChar { it.titlecase(locale) }
}
