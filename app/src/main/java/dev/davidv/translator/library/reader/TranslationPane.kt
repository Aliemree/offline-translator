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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.Language
import dev.davidv.translator.R
import dev.davidv.translator.errors.ErrorAction
import dev.davidv.translator.errors.UserError
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaMeaning
import dev.davidv.translator.library.ottoman.OtaWordMark
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.library.ottoman.ui.LayerSelector
import dev.davidv.translator.library.ottoman.ui.LocalOttomanScale
import dev.davidv.translator.library.ottoman.ui.MeaningCard
import dev.davidv.translator.library.ottoman.ui.OttomanLatinText
import dev.davidv.translator.library.ottoman.ui.OttomanModernText
import dev.davidv.translator.library.ottoman.ui.OttomanPackCard
import dev.davidv.translator.library.ottoman.ui.OttomanPageSummary
import dev.davidv.translator.library.ottoman.ui.OttomanText
import dev.davidv.translator.library.ottoman.ui.ReadingFixSheet
import dev.davidv.translator.library.ottoman.ui.StackedLayersView
import dev.davidv.translator.library.ottoman.ui.layerWord
import dev.davidv.translator.library.ottoman.ui.otaLayerLabel
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.translate.FailedStep
import dev.davidv.translator.library.translate.LoadingStage
import dev.davidv.translator.library.translate.OtaPageInfo
import dev.davidv.translator.library.translate.PackDownload
import dev.davidv.translator.library.translate.PackOffer
import dev.davidv.translator.library.translate.PaneSegment
import dev.davidv.translator.library.translate.PaneState
import dev.davidv.translator.library.translate.TARGET_LANGUAGE_CODE
import dev.davidv.translator.library.translate.TranslationStatus
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.components.FittingAlertDialog
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import uniffi.bindings.OtaToken
import uniffi.bindings.QuoteKind
import uniffi.bindings.WordLevel
import java.util.Locale

/** Space between two paragraphs, added to the vertical padding of the items around it. */
private val PARAGRAPH_GAP = 16.dp

/**
 * Extra space between two translated sentences of one paragraph, so each translation stays
 * visibly paired with the faded source below it.
 */
private val PAIR_GAP = 6.dp

/** Vertical padding of a paragraph or a sentence row; a row's padding frames its selection. */
private val SENTENCE_PADDING = 4.dp

/** Opacity of the narration color behind a sentence narration is still preparing. */
internal const val PENDING_NARRATION_ALPHA = 0.35f

/**
 * A sentence narration was sent to but does not speak yet: a faint narration color with an
 * underline, so it never looks like the sentence being heard.
 */
private fun pendingNarrationStyle(colors: ColorScheme): SpanStyle =
  SpanStyle(
    background = colors.tertiaryContainer.copy(alpha = PENDING_NARRATION_ALPHA),
    textDecoration = TextDecoration.Underline,
  )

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
 * With [pairs] ("İkisi") every translated sentence is a row: its translation, drawn left to
 * right, over its source, small and faded, in the direction of its own text, so Hebrew or Arabic
 * sources read right to left. Without [pairs] ("Metin" or "Çeviri"), and for text that has no
 * translations at all, each paragraph flows as one text whose sentences are links: the
 * translation of each sentence, or its source while it is translating (faded) or when it failed
 * (marked). A tap anywhere in a paragraph selects the nearest sentence; a long press offers copy
 * (source, newline, translation), share, and for a failed sentence a retry. [highlightedSegmentId]
 * marks one sentence, a search result, in the primary container color, apart from the selection
 * (secondary container) and from narration, and scrolls it into view.
 * [narratedId] marks the sentence narration is reading in the tertiary container color, or, while
 * [narrationPreparing], in a fainter pending style that does not look spoken; its item carries
 * [NarrationActiveKey]. It is scrolled into view only while [follow] is true, once per sentence
 * and again when following resumes. [onUserScroll] runs when the user drags the sentences.
 * "Sync" appears while the pane shows another page than the reader ([readerPage]).
 * [languageName] names a catalog code for the missing-pack message; pass [catalogLanguageName] of
 * the catalog's languages.
 *
 * [onDownloadPack] gets the missing translation pack. [onDownloadOcrPack] gets OCR: the OCR pack
 * for a scanned page or the once-per-book suggestion ([showOcrPrompt]), see
 * [dev.davidv.translator.library.translate.BookTextViewModel.downloadOcrPack]. Both lead to
 * [packDownload]: a confirmation naming the packs and their size, then the download's progress
 * with a cancel, or its failure with a retry and the language manager; [packActions] answer them.
 * [showOttomanNote] says once that the book was detected as Ottoman Turkish; its "Change" opens
 * the language choice ([onChooseLanguage]). [onReadWithoutTranslation] keeps the book's Ottoman
 * language but stops translating it; the Ottoman notice offers it, since no Ottoman translation
 * exists and the language choice alone would lead back to the same notice. A scanned page whose
 * writing OCR could not read shows the catalog's [UserError.OCR_UNREADABLE] message; its
 * [ErrorAction.STAY_ON_PAGE] runs [onStayOnPage], which leaves the page image alone on screen
 * until the book is closed. OCR that ran out of time or memory asks for another try instead.
 *
 * A page of an Ottoman book shows each sentence in Arabic script right to left with the
 * recognizer's marks ([OttomanText]), a summary of a recognized page ([OttomanPageSummary]), and,
 * where the page's text layer was rejected by the quality gate, a note whose action asks first and
 * then runs [onUseTextLayer], which applies to the whole book. A page that shows a rejected layer
 * because of that choice says so and offers [onReadFromImage], which undoes it; one shown for any
 * other reason is called unreliable. A page the user asked to recognize again while its layer
 * passed the gate offers [onReadFromLayer], which goes back to that layer. An Arabic or Persian
 * quotation is labelled as such. Arabic-script text is drawn [otaFontScale] times body size.
 *
 * The present-day layer marks each sentence as a word-simplification draft and dots the words it
 * changed. Tapping a word of the Latin or present-day layer opens its meaning card, which leads to
 * correcting the reading or changing the present-day word. With [otaStacked] (the "≡" button next
 * to the layer selector) every sentence shows its three layers one under another.
 *
 * The notes of an Ottoman page (the dictionary pack, the text layer, how the page was read) fold
 * into one row while [otaNotesFolded], so a short pane or large text keeps the sentences in view;
 * the row says how many notes there are and opens them ([OttomanReadingActions.onNotesFolded]).
 *
 * While the book's language is unknown, [suggestedLanguage] is what the pane page alone reads as;
 * the notice offers it ([onUseSuggestedLanguage]) beside the language choice.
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
  showOttomanNote: Boolean = false,
  onDismissOttomanNote: () -> Unit = {},
  languageName: (String) -> String = ::defaultLanguageName,
  packDownload: PackDownload = PackDownload.Idle,
  packActions: PackDownloadActions = PackDownloadActions(),
  highlightedSegmentId: String? = null,
  pairs: Boolean = true,
  onPageLabelClick: (() -> Unit)? = null,
  narratedId: String? = null,
  narrationPreparing: Boolean = false,
  follow: Boolean = false,
  onUserScroll: () -> Unit = {},
  onReadWithoutTranslation: (() -> Unit)? = null,
  onStayOnPage: (() -> Unit)? = null,
  onUseTextLayer: () -> Unit = {},
  onReadFromImage: () -> Unit = {},
  onReadFromLayer: () -> Unit = {},
  otaLayer: OtaLayer? = null,
  otaActions: OttomanReadingActions = OttomanReadingActions(),
  otaStacked: Boolean = false,
  otaFontScale: Float = OttomanPreferences.DEFAULT_FONT_SCALE,
  otaNotesFolded: Boolean = false,
  suggestedLanguage: String? = null,
  onUseSuggestedLanguage: () -> Unit = {},
) {
  val userScroll by rememberUpdatedState(onUserScroll)
  val ownScrolls = remember { OwnScrolls() }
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
    if (showOttomanNote) {
      OttomanNote(
        onChange = {
          onDismissOttomanNote()
          onChooseLanguage()
        },
        onDismiss = onDismissOttomanNote,
      )
    }
    Box(Modifier.weight(1f).fillMaxWidth().onUserDrag { userScroll() }) {
      CompositionLocalProvider(LocalOttomanScale provides OttomanPreferences.clampScale(otaFontScale)) {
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
          highlightedSegmentId,
          pairs,
          PaneNarration(narratedId, narrationPreparing, follow),
          PaneScrolls(ownScrolls) { userScroll() },
          onReadWithoutTranslation,
          onStayOnPage,
          OttomanLayerActions(onUseTextLayer, onReadFromImage, onReadFromLayer),
          otaLayer,
          otaActions,
          otaStacked,
          otaNotesFolded,
          LanguageSuggestion(suggestedLanguage, onUseSuggestedLanguage),
        )
      }
    }
    HorizontalDivider()
    PaneNavigation(panePage, readerPage, pageCount, onShowPage, onSync, onPageLabelClick)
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
  highlightedId: String?,
  pairs: Boolean,
  narration: PaneNarration,
  scrolls: PaneScrolls,
  onReadWithoutTranslation: (() -> Unit)?,
  onStayOnPage: (() -> Unit)?,
  layerActions: OttomanLayerActions,
  otaLayer: OtaLayer?,
  otaActions: OttomanReadingActions,
  otaStacked: Boolean,
  otaNotesFolded: Boolean,
  suggestion: LanguageSuggestion,
) {
  // The word whose meaning card is open, and the word and layer being corrected.
  var cardTarget by remember { mutableStateOf<Pair<String, Int>?>(null) }
  var fixTarget by remember { mutableStateOf<OtaFixTarget?>(null) }
  val list =
    SentenceListActions(
      selectedId,
      highlightedId,
      pairs,
      onSelect,
      onRetry,
      narration,
      scrolls,
      otaLayer,
      onOtaWord = { id, token -> cardTarget = id to token },
      onOtaNotQuote = otaActions.onNotQuote,
    )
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
        if (state.textDamaged) {
          Banner(stringResource(R.string.pane_text_damaged), Modifier.testTag("pane-text-damaged"))
        }
        if (state.translating) {
          LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
          Text(
            stringResource(R.string.pane_loading_translation),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).testTag("pane-translating"),
          )
        }
        val ota = state.ota
        // The layer selector and the Ottoman notes scroll with the sentences, so a phone keeps
        // the text on screen.
        val header: (@Composable () -> Unit)? =
          when {
            ota != null && otaLayer != null -> {
              {
                Column(Modifier.fillMaxWidth()) {
                  LayerControls(otaLayer, otaStacked, otaActions)
                  val packShown = (otaStacked || otaLayer != OtaLayer.ORIG) && ota.lexicon != LexiconState.INSTALLED
                  OttomanPageNotes(
                    ota,
                    layerActions,
                    // The present-day layer is made from the readings, so it carries their guesses too.
                    guesses = if (otaStacked || otaLayer != OtaLayer.ORIG) ota.guessWords else 0,
                    folded = otaNotesFolded,
                    onFolded = otaActions.onNotesFolded,
                    packCard =
                      if (packShown) {
                        {
                          OttomanPackCard(
                            state = ota.lexicon,
                            released = ota.lexiconReleased,
                            sizeBytes = OttomanPacks.LEX_SIZE_BYTES,
                            progress = null,
                            onDownload = otaActions.onOpenPacks,
                            onCancel = {},
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                          )
                        }
                      } else {
                        null
                      },
                  )
                }
              }
            }
            ota != null && (ota.gateRejected || ota.recognized || ota.layerKept || ota.layerUntrusted || ota.machineRead) -> {
              { OttomanPageNotes(ota, layerActions, folded = otaNotesFolded, onFolded = otaActions.onNotesFolded) }
            }
            else -> null
          }
        if (otaStacked && ota != null && otaLayer != null) {
          key(panePage) {
            StackedLayersView(
              state.segments,
              onWordTap = { id, token -> cardTarget = id to token },
              modifier = Modifier.weight(1f).testTag("pane-ready"),
              header = header,
              narratedId = narration.id,
              narrationPreparing = narration.preparing,
              followId = highlightedId ?: narration.scrollId,
              onUserScroll = scrolls.onUserScroll,
            )
          }
        } else {
          SegmentList(state.segments, state.translating, panePage, list, Modifier.weight(1f).testTag("pane-ready"), header)
        }
        // A target whose sentence or word left the page (a new page, a re-read) shows no card; it
        // is cleared after composition, not during it.
        val cardWord =
          cardTarget?.let { (id, token) ->
            val segment = state.segments.firstOrNull { it.id == id }
            val sentence = segment?.ota?.layers
            val word = sentence?.tokens?.getOrNull(token)
            if (segment == null || sentence == null || word == null) null else Triple(segment, sentence, word)
          }
        if (cardTarget != null && cardWord == null) SideEffect { cardTarget = null }
        cardTarget?.let { (id, token) ->
          val (segment, sentence, word) = cardWord ?: return@let
          val segmentOta = segment.ota ?: return@let
          var meaning by remember(id, token) { mutableStateOf<OtaMeaning?>(null) }
          LaunchedEffect(id, token) { meaning = otaActions.lookup(id, token) }
          val found = meaning ?: return@let
          MeaningCard(
            form = word.latin.getOrNull(word.chosen.toInt())?.text ?: layerWord(sentence, token, modern = false),
            original = otaOriginalWord(segmentOta.original, word),
            meaning = found,
            onGetPack =
              if (state.ota?.lexiconReleased == true) {
                {
                  cardTarget = null
                  otaActions.onOpenPacks()
                }
              } else {
                null
              },
            onFixReading = {
              cardTarget = null
              fixTarget = OtaFixTarget(id, token, modern = false)
            },
            onChangeModern = {
              cardTarget = null
              fixTarget = OtaFixTarget(id, token, modern = true)
            },
            onDismiss = { cardTarget = null },
          )
        }
        val target = fixTarget
        val fixSegment = target?.let { t -> state.segments.firstOrNull { it.id == t.segmentId } }
        val fixSentence = fixSegment?.ota?.layers
        val fixToken = target?.let { fixSentence?.tokens?.getOrNull(it.token) }
        if (target != null && fixSegment != null && fixSentence != null && fixToken != null) {
          val original = otaOriginalWord(fixSegment.ota.original, fixToken)
          val modern = target.modern
          // The field starts from the word as the engine read it, not as the sentence shows it: the
          // first word of a sentence is shown with a capital, and a reading saved "everywhere"
          // must not carry that capital to the middle of other sentences.
          val chosen = fixToken.latin.getOrNull(fixToken.chosen.toInt())?.text
          val shown =
            fixSentence.let { sentence ->
              val ranges = if (modern) sentence.modernRanges else sentence.latinRanges
              val text = if (modern) sentence.modern else sentence.latin
              ranges.firstOrNull { it.token == fixToken.index }?.let { r -> text.substring(r.start.toInt(), r.end.toInt()) } ?: ""
            }
          val current =
            when {
              !modern && chosen != null -> chosen
              chosen != null && chosen.firstOrNull()?.isLowerCase() == true && shown.firstOrNull()?.isUpperCase() == true ->
                shown.replaceFirstChar { it.lowercase(Locale.forLanguageTag("tr")) }
              else -> shown
            }
          ReadingFixSheet(
            original = original,
            current = current,
            options = if (modern) emptyList() else fixToken.latin.map { it.text }.distinct(),
            title = if (modern) R.string.ota_change_modern else R.string.ota_fix_reading,
            onSave = { fix ->
              fixTarget = null
              if (modern) {
                otaActions.onSaveModern(target.segmentId, target.token, fix.text, fix.everywhere)
              } else {
                otaActions.onSaveReading(target.segmentId, target.token, fix.text, fix.everywhere)
              }
            },
            onDismiss = { fixTarget = null },
            onNotQuote =
              if (fixSentence.quote != QuoteKind.NONE) {
                {
                  fixTarget = null
                  otaActions.onNotQuote(target.segmentId)
                }
              } else {
                null
              },
          )
        }
      }
    is PaneState.MissingPack ->
      if (state.kind == MissingPackKind.TRANSLATION && AppLanguages.isOttoman(state.sourceLanguage)) {
        // The catalog has no translation pack from Ottoman Turkish, so nothing is offered for download.
        Notice(Modifier.testTag("pane-ottoman-translation")) {
          NoticeText(stringResource(R.string.pane_ottoman_translation_unavailable))
          // A download left over from an earlier language choice is still followed here.
          if (packDownload is PackDownload.Running || packDownload is PackDownload.Failed) {
            PackDownloadStatus(packDownload, packActions)
          }
          if (onReadWithoutTranslation != null) {
            Button(onClick = onReadWithoutTranslation, modifier = Modifier.testTag("pane-read-untranslated").touchTarget()) {
              Text(stringResource(R.string.pane_read_without_translation))
            }
          }
          OutlinedButton(onClick = onChooseLanguage, modifier = Modifier.testTag("pane-choose-language").touchTarget()) {
            Text(stringResource(R.string.pane_choose_language))
          }
        }
      } else {
        MissingPackNotice(state, packDownload, packActions, languageName, onDownloadPack, onDownloadOcrPack, onRetry)
      }
    is PaneState.Failed ->
      Column(Modifier.fillMaxSize()) {
        val ocrPage = state.step == FailedStep.PAGE_TEXT && state.reason == FailureReason.OCR_FAILED
        // Only an OCR run that could not read the writing calls the page unreadable; running out
        // of time or memory asks for another try instead.
        val unreadable = ocrPage && !state.retryable
        val message =
          when {
            unreadable -> stringResource(UserError.OCR_UNREADABLE.message)
            ocrPage -> stringResource(R.string.pane_page_text_failed, stringResource(R.string.pane_failure_ocr_retry))
            state.step == FailedStep.LANGUAGE -> stringResource(R.string.pane_language_failed)
            state.step == FailedStep.PAGE_TEXT ->
              stringResource(R.string.pane_page_text_failed, stringResource(failureReasonText(state.reason)))
            else -> stringResource(R.string.pane_translation_failed, stringResource(failureReasonText(state.reason)))
          }
        Banner(message, Modifier.testTag("pane-error")) {
          if (unreadable && onStayOnPage != null) {
            TextButton(onClick = onStayOnPage, modifier = Modifier.testTag("pane-stay-on-page").touchTarget()) {
              Text(stringResource(ErrorAction.STAY_ON_PAGE.label))
            }
          }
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
          SegmentList(state.segments, translating = false, panePage, list, Modifier.weight(1f))
        }
      }
    is PaneState.EmptyPage ->
      Notice(Modifier.testTag("pane-empty")) { NoticeText(stringResource(R.string.pane_empty_page)) }
    PaneState.LanguageUnknown ->
      Notice(Modifier.testTag("pane-language-unknown")) {
        NoticeText(stringResource(R.string.pane_language_unknown))
        suggestion.code?.let { code ->
          val name = languageName(code)
          NoticeText(stringResource(R.string.pane_language_page_suggestion, name), secondary = true)
          Button(onClick = suggestion.onUse, modifier = Modifier.testTag("pane-use-suggested-language").touchTarget()) {
            Text(stringResource(R.string.pane_language_use_suggestion, name))
          }
        }
        OutlinedButton(onClick = onChooseLanguage, modifier = Modifier.testTag("pane-choose-language").touchTarget()) {
          Text(stringResource(R.string.pane_choose_language))
        }
      }
  }
}

/**
 * The language the pane page alone reads as while the book's language is unknown ([code], null
 * when none), and taking it as the book's language ([onUse]).
 */
private class LanguageSuggestion(
  val code: String?,
  val onUse: () -> Unit,
)

/** A page that needs a pack the catalog offers: what is missing, and its download or the retry. */
@Composable
private fun MissingPackNotice(
  state: PaneState.MissingPack,
  packDownload: PackDownload,
  packActions: PackDownloadActions,
  languageName: (String) -> String,
  onDownloadPack: () -> Unit,
  onDownloadOcrPack: () -> Unit,
  onRetry: () -> Unit,
) {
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
internal fun PackDownloadDialog(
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
  FittingAlertDialog(
    onDismissRequest = actions.onDismiss,
    modifier = Modifier.testTag("pane-pack-dialog"),
    title = title,
    text = {
      // The size has a line of its own, so a wrapped title never leaves it alone on a line.
      Text(stringResource(R.string.pane_pack_confirm_size, size), modifier = Modifier.testTag("pane-pack-size"))
      if (offer.parts.size > 1) {
        val names = offer.parts.joinToString(", ") { languageName(it.language) }
        Text(stringResource(R.string.pane_pack_confirm_parts, names))
      }
      Text(stringResource(R.string.pane_pack_confirm_network))
    },
    buttons = {
      TextButton(onClick = actions.onDismiss, modifier = Modifier.testTag("pane-pack-dismiss").touchTarget()) {
        Text(stringResource(R.string.pane_pack_not_now))
      }
      TextButton(onClick = actions.onConfirm, modifier = Modifier.testTag("pane-pack-confirm").touchTarget()) {
        Text(stringResource(R.string.pane_pack_download))
      }
    },
  )
}

/** A running download's percentage and cancel, or a failed download's retry and the language manager. */
@Composable
internal fun PackDownloadStatus(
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
    FailureReason.ENGINE_STUCK -> R.string.pane_failure_engine_stuck
  }

/** The sentence narration marks in the pane; see [TranslationPane]. */
private data class PaneNarration(
  val id: String?,
  val preparing: Boolean,
  val follow: Boolean,
) {
  /** The narrated sentence when the pane should bring it into view, else null. */
  val scrollId: String? get() = id?.takeIf { follow }
}

/**
 * On the pane item that holds the sentence narration marks: true while the sentence is being
 * heard, false while narration is still preparing it.
 */
val NarrationActiveKey = SemanticsPropertyKey<Boolean>("NarrationActive")

private var SemanticsPropertyReceiver.narrationActive by NarrationActiveKey

/** Background color of a sentence row ("İkisi"), for tests. */
internal val PaneRowBackground = SemanticsPropertyKey<Color>("PaneRowBackground")

private var SemanticsPropertyReceiver.paneRowBackground by PaneRowBackground

/** What the sentences of the pane list show and do; see [TranslationPane]. */
private class SentenceListActions(
  val selectedId: String?,
  val highlightedId: String?,
  val pairs: Boolean,
  val onSelect: (String) -> Unit,
  val onRetry: () -> Unit,
  val narration: PaneNarration,
  val scrolls: PaneScrolls,
  val otaLayer: OtaLayer? = null,
  val onOtaWord: (segmentId: String, token: Int) -> Unit = { _, _ -> },
  val onOtaNotQuote: (segmentId: String) -> Unit = {},
)

/**
 * What the Latin layer of an Ottoman book runs: pick a layer, save the user's reading of a word
 * (only here or everywhere), read a quoted sentence as Ottoman text, and open the language manager
 * for the dictionary pack.
 */
class OttomanReadingActions(
  val onSelectLayer: (OtaLayer) -> Unit = {},
  val onSaveReading: (segmentId: String, token: Int, text: String, everywhere: Boolean) -> Unit = { _, _, _, _ -> },
  val onNotQuote: (segmentId: String) -> Unit = {},
  val onOpenPacks: () -> Unit = {},
  val onSaveModern: (segmentId: String, token: Int, text: String, everywhere: Boolean) -> Unit = { _, _, _, _ -> },
  val onStacked: (Boolean) -> Unit = {},
  val onNotesFolded: (Boolean) -> Unit = {},
  val lookup: suspend (segmentId: String, token: Int) -> OtaMeaning = { _, _ -> OtaMeaning.Failed },
)

/** A word being corrected: in the present-day layer when [modern], else its Latin reading. */
private data class OtaFixTarget(
  val segmentId: String,
  val token: Int,
  val modern: Boolean,
)

/** The written word of [token] in the sentence's Ottoman [original]. */
private fun otaOriginalWord(
  original: String,
  token: OtaToken,
): String {
  val start = token.srcStart.toInt().coerceIn(0, original.length)
  return original.substring(start, token.srcEnd.toInt().coerceIn(start, original.length))
}

/**
 * The layer selector with the "≡" button beside it. In a narrow pane with large text the
 * selector takes the whole width and the button moves to its own row, where its name is written
 * out; narrower still, where the names would break inside a word, both fold into one button that
 * names the shown layer and opens them as a menu ([LayerMenu]), so the sentences keep the pane.
 */
@Composable
private fun LayerControls(
  layer: OtaLayer,
  stacked: Boolean,
  actions: OttomanReadingActions,
) {
  BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
    val fontScale = LocalDensity.current.fontScale
    val width = maxWidth
    if (width >= LAYER_ROW_MIN_WIDTH * fontScale) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LayerSelector(layer, actions.onSelectLayer, Modifier.weight(1f))
        StackedToggle(stacked, actions.onStacked)
      }
    } else if (width < LAYER_SEGMENTS_MIN_WIDTH * fontScale) {
      LayerMenu(layer, stacked, actions)
    } else {
      Column(Modifier.fillMaxWidth()) {
        LayerSelector(layer, actions.onSelectLayer, Modifier.padding(end = 8.dp))
        Row(
          Modifier
            .fillMaxWidth()
            .heightIn(min = MIN_TOUCH_TARGET)
            .toggleable(value = stacked, onValueChange = actions.onStacked, role = Role.Switch)
            .testTag("ota-stacked-row"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Icon(
            Icons.Default.Menu,
            contentDescription = null,
            tint = if (stacked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
          )
          Text(stringResource(R.string.ota_stacked), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
          Switch(checked = stacked, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp))
        }
      }
    }
  }
}

/**
 * One full-width button, "Layer: Latin script", that opens the three layers as radio rows and the
 * "one under another" switch, each row at least 48 dp high. A screen reader hears the button's
 * text and that it opens a menu.
 */
@Composable
private fun LayerMenu(
  layer: OtaLayer,
  stacked: Boolean,
  actions: OttomanReadingActions,
) {
  var open by remember { mutableStateOf(false) }
  Box(Modifier.fillMaxWidth()) {
    OutlinedButton(
      onClick = { open = true },
      modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH_TARGET).testTag("ota-layer-menu"),
    ) {
      Text(
        stringResource(R.string.ota_layer_menu, otaLayerLabel(layer)),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.weight(1f),
      )
      Icon(Icons.Default.ArrowDropDown, contentDescription = null)
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.selectableGroup()) {
      OtaLayer.entries.forEachIndexed { index, item ->
        val spoken = stringResource(R.string.ota_layer_a11y, otaLayerLabel(item), index + 1)
        DropdownMenuItem(
          text = { Text(otaLayerLabel(item), style = MaterialTheme.typography.bodyLarge) },
          leadingIcon = { RadioButton(selected = item == layer, onClick = null) },
          onClick = {
            open = false
            actions.onSelectLayer(item)
          },
          modifier =
            Modifier
              .heightIn(min = MIN_TOUCH_TARGET)
              .semantics {
                contentDescription = spoken
                selected = item == layer
              }.testTag("ota-layer-${item.name}"),
        )
      }
      HorizontalDivider()
      DropdownMenuItem(
        text = { Text(stringResource(R.string.ota_stacked), style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = { Icon(Icons.Default.Menu, contentDescription = null) },
        trailingIcon = { Switch(checked = stacked, onCheckedChange = null) },
        onClick = {
          open = false
          actions.onStacked(!stacked)
        },
        modifier =
          Modifier
            .heightIn(min = MIN_TOUCH_TARGET)
            .semantics { toggleableState = ToggleableState(stacked) }
            .testTag("ota-stacked-row"),
      )
    }
  }
}

/** Width per unit of font scale below which the "≡" button leaves the selector's row. */
private val LAYER_ROW_MIN_WIDTH = 320.dp

/** Width per unit of font scale below which the layer names no longer fit three side by side. */
private val LAYER_SEGMENTS_MIN_WIDTH = 220.dp

/**
 * The "≡" button beside the layer selector: shows every sentence in its three layers one under
 * another, or one layer again. A screen reader hears "Show layers one under another" and whether
 * it is on.
 */
@Composable
private fun StackedToggle(
  stacked: Boolean,
  onStacked: (Boolean) -> Unit,
) {
  IconToggleButton(
    checked = stacked,
    onCheckedChange = onStacked,
    modifier = Modifier.padding(start = 4.dp).size(48.dp).testTag("ota-stacked-toggle"),
  ) {
    Icon(
      Icons.Default.Menu,
      contentDescription = stringResource(R.string.ota_stacked),
      tint = if (stacked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/**
 * The scrolls of the sentence list: the pane's own ([own]) and the report of any other one
 * ([onUserScroll]), from a finger, a screen reader's scroll action, a mouse wheel or a keyboard.
 */
private class PaneScrolls(
  val own: OwnScrolls,
  val onUserScroll: () -> Unit,
)

/** List key of the notes above the sentences; sentence ids never take this form. */
private const val PANE_HEADER_KEY = "pane-header"

/**
 * What the notes of an Ottoman page run: keep the book's text layers, read such pages from their
 * image again, or read a page recognized at the user's request from its layer again.
 */
private class OttomanLayerActions(
  val onUseTextLayer: () -> Unit,
  val onReadFromImage: () -> Unit,
  val onReadFromLayer: () -> Unit,
)

/**
 * The notes of a page of an Ottoman book: the dictionary [packCard] when given, the gate note with
 * "Metin katmanını kullan" when the
 * page's text layer was rejected (without the action when the layer has no letter to show), the
 * note with "Görüntüden oku" when a rejected layer is shown by the book's choice, a note that a
 * rejected layer shown for any other reason is unreliable, the note with "Metin katmanından oku"
 * on a page recognized again at the user's request, and the summary of a recognized page. The
 * text layer choice covers the whole book, so it is confirmed in a dialog that says how to undo it.
 * A page read without the Ottoman printed-page recognizer says its reading quality is low, and a
 * machine-read page or the text layer of a scanned book asks the reader to check it.
 *
 * While [folded], the notes are one row naming how many there are; the summary line stays in view.
 */
@Composable
private fun OttomanPageNotes(
  ota: OtaPageInfo,
  actions: OttomanLayerActions,
  guesses: Int = 0,
  folded: Boolean = false,
  onFolded: (Boolean) -> Unit = {},
  packCard: (@Composable () -> Unit)? = null,
) {
  var confirm by rememberSaveable { mutableStateOf(false) }
  val count =
    listOf(
      packCard != null,
      ota.gateRejected,
      ota.layerKept,
      ota.layerUntrusted,
      ota.readOnRequest,
      ota.unmatchedFixes > 0,
      ota.machineRead,
      ota.fallbackRecognizer,
    ).count { it }
  Column(Modifier.fillMaxWidth()) {
    if (count > 0) NotesFold(count, folded, onFolded)
    if (count > 0 && !folded) PageNoteList(ota, actions, packCard) { confirm = true }
    if (ota.recognized) {
      // A page without a Latin layer has no reading guesses; only the marked words are counted.
      OttomanPageSummary(
        checks = ota.checkWords,
        guesses = guesses,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("pane-ota-summary"),
      )
    }
  }
  if (confirm) {
    AlertDialog(
      onDismissRequest = { confirm = false },
      title = { Text(stringResource(R.string.ota_use_text_layer_title)) },
      text = { Text(stringResource(R.string.ota_use_text_layer_message)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirm = false
            actions.onUseTextLayer()
          },
          modifier = Modifier.testTag("pane-use-text-layer-confirm").touchTarget(),
        ) { Text(stringResource(R.string.ota_use_text_layer)) }
      },
      dismissButton = {
        TextButton(onClick = { confirm = false }, modifier = Modifier.testTag("pane-use-text-layer-cancel").touchTarget()) {
          Text(stringResource(R.string.common_cancel))
        }
      },
      modifier = Modifier.testTag("pane-use-text-layer-dialog"),
    )
  }
}

/** The notes of [OttomanPageNotes] one under another; [onAskUseTextLayer] opens its confirmation. */
@Composable
private fun PageNoteList(
  ota: OtaPageInfo,
  actions: OttomanLayerActions,
  packCard: (@Composable () -> Unit)?,
  onAskUseTextLayer: () -> Unit,
) {
  Column(Modifier.fillMaxWidth()) {
    packCard?.invoke()
    if (ota.fallbackRecognizer) {
      Banner(stringResource(R.string.ota_fallback_recognizer_note), Modifier.testTag("pane-ota-fallback-recognizer"))
    }
    if (ota.gateRejected) {
      if (ota.layerUsable) {
        Banner(stringResource(R.string.ota_gate_note), Modifier.testTag("pane-ota-gate")) {
          TextButton(onClick = onAskUseTextLayer, modifier = Modifier.testTag("pane-use-text-layer").touchTarget()) {
            Text(stringResource(R.string.ota_use_text_layer))
          }
        }
      } else {
        // A layer without a single letter has nothing to show, so it is not offered.
        Banner(stringResource(R.string.ota_gate_note), Modifier.testTag("pane-ota-gate"))
      }
    }
    if (ota.layerKept) {
      Banner(stringResource(R.string.ota_layer_kept_note), Modifier.testTag("pane-ota-layer-kept")) {
        TextButton(onClick = actions.onReadFromImage, modifier = Modifier.testTag("pane-read-from-image").touchTarget()) {
          Text(stringResource(R.string.ota_read_from_image))
        }
      }
    }
    if (ota.layerUntrusted) {
      Banner(stringResource(R.string.ota_layer_untrusted_note), Modifier.testTag("pane-ota-layer-untrusted"))
    }
    if (ota.readOnRequest) {
      Banner(stringResource(R.string.ota_read_on_request_note), Modifier.testTag("pane-ota-read-on-request")) {
        TextButton(onClick = actions.onReadFromLayer, modifier = Modifier.testTag("pane-read-from-layer").touchTarget()) {
          Text(stringResource(R.string.ota_read_from_layer))
        }
      }
    }
    if (ota.unmatchedFixes > 0) {
      Banner(
        stringResource(R.string.ota_fixes_unmatched, ota.unmatchedFixes),
        Modifier.testTag("pane-ota-fixes-unmatched"),
      )
    }
    if (ota.machineRead) {
      Banner(stringResource(R.string.ota_machine_read_note), Modifier.testTag("pane-ota-machine-read"))
    }
  }
}

/**
 * The row that folds or opens the notes of an Ottoman page: an info mark, how many notes the page
 * has and "Show" or "Hide". The whole row is one 48 dp button; a screen reader hears the count and
 * whether the notes are shown.
 */
@Composable
private fun NotesFold(
  count: Int,
  folded: Boolean,
  onFolded: (Boolean) -> Unit,
) {
  val label = pluralStringResource(R.plurals.ota_notes_count, count, count)
  val state = stringResource(if (folded) R.string.ota_notes_folded_state else R.string.ota_notes_open_state)
  Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
    Row(
      Modifier
        .fillMaxWidth()
        .heightIn(min = MIN_TOUCH_TARGET)
        .clickable(role = Role.Button, onClickLabel = stringResource(if (folded) R.string.ota_notes_show else R.string.ota_notes_hide)) {
          onFolded(!folded)
        }.semantics { stateDescription = state }
        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp)
        .testTag("pane-ota-notes-toggle"),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(Icons.Default.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
      Text(
        label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
      )
      Text(
        stringResource(if (folded) R.string.ota_notes_show else R.string.ota_notes_hide),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
      )
      Icon(
        if (folded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
      )
    }
  }
}

/**
 * The sentences of one page; the list starts at the top whenever the page changes. Paragraphs
 * flow or split into rows as [paneItems] decides. When the highlighted sentence is in an item that
 * is not on screen, the list scrolls to that item; the item then brings the sentence's own lines
 * into view. [header], when given, is the first item and scrolls with the sentences.
 */
@Composable
private fun SegmentList(
  segments: List<PaneSegment>,
  translating: Boolean,
  page: Int,
  actions: SentenceListActions,
  modifier: Modifier = Modifier,
  header: (@Composable () -> Unit)? = null,
) {
  key(page) {
    val listState = rememberLazyListState()
    val items = remember(segments, translating, actions.pairs) { paneItems(segments, translating, actions.pairs) }
    val highlightedId = actions.highlightedId
    // The narrated sentence is followed only while the reader follows narration.
    val scrollId = highlightedId ?: actions.narration.scrollId
    val headerItems = if (header != null) 1 else 0
    LaunchedEffect(scrollId, items) {
      val index = scrollId?.let { items.indexOfSegment(it) }?.takeIf { it >= 0 }?.plus(headerItems) ?: -1
      if (index >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
        actions.scrolls.own.run { listState.animateScrollToItem(index) }
      }
    }
    LaunchedEffect(listState) {
      snapshotFlow { listState.isScrollInProgress && actions.scrolls.own.idle }
        .distinctUntilChanged()
        .collect { if (it) actions.scrolls.onUserScroll() }
    }
    LazyColumn(modifier.fillMaxWidth(), state = listState) {
      if (header != null) item(key = PANE_HEADER_KEY) { header() }
      itemsIndexed(items, key = { _, item -> item.key }) { index, item ->
        val gap =
          when {
            index == 0 -> 0.dp
            item.startsParagraph -> PARAGRAPH_GAP
            else -> PAIR_GAP
          }
        if (item.flowing) {
          FlowingParagraph(item.segments, translating, actions, Modifier.padding(top = gap))
        } else {
          val segment = item.segments.single()
          SegmentRow(
            segment,
            isSelected = segment.id == actions.selectedId,
            isHighlighted = segment.id == highlightedId,
            isPending = translating && segment.translation == null && segment.status == null,
            actions = actions,
            modifier = Modifier.padding(top = gap),
          )
        }
      }
    }
  }
}

/** Character ranges of the sentences of a flowing paragraph, by segment id, for tests. */
internal val PaneSentenceRanges = SemanticsPropertyKey<List<Pair<String, IntRange>>>("PaneSentenceRanges")

private var SemanticsPropertyReceiver.paneSentenceRanges by PaneSentenceRanges

/**
 * One paragraph as a single text, so its sentences run on like the lines of a book (see
 * [flowText] for what each sentence shows). The whole paragraph is the touch target: a tap selects
 * the sentence at that point, and a tap between sentences or past the end of a line selects the
 * sentence that character belongs to. Every sentence is also a link, so screen readers can move
 * from sentence to sentence and activate one. A long press opens the sentence menu for the
 * sentence under the finger; screen readers reach it through a custom action of the paragraph, for
 * its selected sentence or else its first one. A sentence still translating is faded and a failed
 * one is underlined in the error color, with one note under the paragraph. When the highlighted
 * sentence is here, its lines are brought into view.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FlowingParagraph(
  segments: List<PaneSegment>,
  translating: Boolean,
  actions: SentenceListActions,
  modifier: Modifier = Modifier,
) {
  var menuFor by remember { mutableStateOf<PaneSegment?>(null) }
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val flow = remember(segments) { flowText(segments) }
  val colors = MaterialTheme.colorScheme
  val pendingStyle = SpanStyle(color = colors.onSurfaceVariant)
  val failedStyle = SpanStyle(color = colors.error, textDecoration = TextDecoration.Underline)
  val selectedStyle = SpanStyle(color = colors.onSecondaryContainer, background = colors.secondaryContainer)
  val highlightedStyle = SpanStyle(color = colors.onPrimaryContainer, background = colors.primaryContainer)
  val heardStyle = SpanStyle(color = colors.onTertiaryContainer, background = colors.tertiaryContainer)
  val narration = actions.narration
  val narratedStyle = if (narration.preparing) pendingNarrationStyle(colors) else heardStyle
  val onSelect by rememberUpdatedState(actions.onSelect)
  val text =
    buildAnnotatedString {
      append(flow.text)
      segments.forEachIndexed { index, segment ->
        var style: SpanStyle? =
          when {
            segment.status == TranslationStatus.FAILED -> failedStyle
            translating && segment.translation == null -> pendingStyle
            else -> null
          }
        if (segment.id == actions.selectedId) style = style?.merge(selectedStyle) ?: selectedStyle
        if (segment.id == narration.id) style = style?.merge(narratedStyle) ?: narratedStyle
        if (segment.id == actions.highlightedId) style = style?.merge(highlightedStyle) ?: highlightedStyle
        val link =
          LinkAnnotation.Clickable(
            tag = segment.id,
            styles = style?.let { TextLinkStyles(style = it) },
            linkInteractionListener = { onSelect(segment.id) },
          )
        addLink(link, flow.ranges[index].first, flow.ranges[index].last + 1)
      }
    }
  val requester = remember { BringIntoViewRequester() }

  // Runs once per highlighted sentence, not on every relayout: a tap restyles the paragraph, and
  // the view must then stay where the reader has scrolled it.
  suspend fun bringSentenceIntoView(id: String?) {
    val index = segments.indexOfFirst { it.id == id }
    if (index < 0) return
    val result = snapshotFlow { layout }.filterNotNull().first()
    val range = flow.ranges[index]
    val top = result.getLineTop(result.getLineForOffset(range.first))
    val bottom = result.getLineBottom(result.getLineForOffset(range.last))
    actions.scrolls.own.run { requester.bringIntoView(Rect(0f, top, result.size.width.toFloat(), bottom)) }
  }
  LaunchedEffect(actions.highlightedId) { bringSentenceIntoView(actions.highlightedId) }
  // Once per narrated sentence while following, and again when following resumes.
  LaunchedEffect(narration.scrollId) { bringSentenceIntoView(narration.scrollId) }
  val actionsLabel = stringResource(R.string.pane_segment_actions)
  val sentenceAt = { position: Offset -> layout?.let { segments[flow.segmentAt(it.getOffsetForPosition(position))] } }
  Box(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = SENTENCE_PADDING)) {
    Column {
      Text(
        text,
        color = colors.onSurface,
        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
        onTextLayout = { layout = it },
        modifier =
          Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester)
            .testTag("pane-paragraph-${segments.first().id}")
            .semantics {
              paneSentenceRanges = segments.mapIndexed { index, segment -> segment.id to flow.ranges[index] }
              selected = segments.any { it.id == actions.selectedId }
              if (segments.any { it.id == narration.id }) narrationActive = !narration.preparing
              customActions =
                listOf(
                  CustomAccessibilityAction(actionsLabel) {
                    menuFor = segments.firstOrNull { it.id == actions.selectedId } ?: segments.first()
                    true
                  },
                )
            }.pointerInput(flow) {
              detectLongPressBeforeLinks { position -> sentenceAt(position)?.let { menuFor = it } }
            }.pointerInput(flow) {
              // Taps on a sentence's characters reach its link first, which consumes them; this
              // takes the rest, such as the space between two sentences or the end of a line.
              detectTapGestures { position -> sentenceAt(position)?.let { onSelect(it.id) } }
            },
      )
      if (segments.any { it.status == TranslationStatus.FAILED }) {
        Note(stringResource(R.string.pane_segment_failed), colors.error)
      }
    }
    menuFor?.let { segment -> SegmentMenu(segment, actions.onRetry, onDismiss = { menuFor = null }) }
  }
}

/**
 * Calls [onLongPress] when a finger rests without moving past the touch slop for the long-press
 * timeout. It watches the initial pass, so it sees the press before the sentence links do, and it
 * consumes the rest of a long press so neither a link nor the paragraph also takes it as a tap.
 */
private suspend fun PointerInputScope.detectLongPressBeforeLinks(onLongPress: (Offset) -> Unit) {
  awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitReleaseOrSlop(down, viewConfiguration.touchSlop) }
    if (ended == null) {
      onLongPress(down.position)
      do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
      } while (event.changes.any { it.pressed })
    }
  }
}

/** Returns once the pointer of [down] is lifted, cancelled or moved farther than [slop]. */
private suspend fun AwaitPointerEventScope.awaitReleaseOrSlop(
  down: PointerInputChange,
  slop: Float,
): Boolean {
  while (true) {
    val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: return true
    if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > slop) return true
  }
}

/**
 * One sentence of "İkisi": its translation over its faded source. A sentence still waiting for
 * its translation ([isPending]) shows its source faded. The source spans the row, so a
 * right-to-left source starts at the row's right edge even when it fits on one line; the Turkish
 * translation stays left to right. The row has a 48 dp minimum height; a pair
 * is taller than that anyway, so the floor adds no space between pairs. A highlighted row is
 * brought into view.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SegmentRow(
  segment: PaneSegment,
  isSelected: Boolean,
  isHighlighted: Boolean,
  isPending: Boolean,
  actions: SentenceListActions,
  modifier: Modifier = Modifier,
) {
  var menu by remember { mutableStateOf(false) }
  val requester = remember { BringIntoViewRequester() }
  val narration = actions.narration
  val isNarrated = segment.id == narration.id
  val isHeard = isNarrated && !narration.preparing
  LaunchedEffect(isHighlighted) { if (isHighlighted) actions.scrolls.own.run { requester.bringIntoView() } }
  // Once per narrated sentence while following, and again when following resumes.
  LaunchedEffect(isNarrated && narration.follow) {
    if (isNarrated && narration.follow) actions.scrolls.own.run { requester.bringIntoView() }
  }
  val colors = MaterialTheme.colorScheme
  val background =
    when {
      isHighlighted -> colors.primaryContainer
      isHeard -> colors.tertiaryContainer
      isNarrated -> colors.tertiaryContainer.copy(alpha = PENDING_NARRATION_ALPHA)
      isSelected -> colors.secondaryContainer
      else -> Color.Transparent
    }
  val content =
    when {
      isHighlighted -> colors.onPrimaryContainer
      isHeard -> colors.onTertiaryContainer
      isSelected -> colors.onSecondaryContainer
      else -> colors.onSurface
    }
  val faded = if (isSelected || isHighlighted || isHeard) content else colors.onSurfaceVariant
  Box(modifier.bringIntoViewRequester(requester)) {
    Column(
      Modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp)
        .background(background, RoundedCornerShape(8.dp))
        .combinedClickable(
          onClickLabel = stringResource(R.string.pane_show_on_page),
          onLongClickLabel = stringResource(R.string.pane_segment_actions),
          onLongClick = { menu = true },
          onClick = { actions.onSelect(segment.id) },
        ).semantics {
          selected = isSelected
          if (isNarrated) narrationActive = !narration.preparing
          paneRowBackground = background
        }.heightIn(min = MIN_TOUCH_TARGET)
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
          Note(stringResource(R.string.pane_segment_suspect), colors.tertiary)
        }
        Text(
          segment.source,
          color = faded,
          style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
          modifier = Modifier.fillMaxWidth().padding(top = 2.dp).testTag("pane-source-${segment.id}"),
        )
      } else if (segment.ota != null) {
        val layers = segment.ota.layers
        val layer = actions.otaLayer
        if (layers != null && layer == OtaLayer.LATN) {
          OttomanLatinText(
            layers,
            onWord = { token -> actions.onOtaWord(segment.id, token) },
            modifier = Modifier.fillMaxWidth().testTag("pane-latin-${segment.id}"),
            color = content,
          )
        } else if (layers != null && layer == OtaLayer.MODERN) {
          OttomanModernText(
            layers,
            onWord = { token -> actions.onOtaWord(segment.id, token) },
            modifier = Modifier.fillMaxWidth(),
            color = content,
            textModifier = Modifier.testTag("pane-modern-${segment.id}"),
          )
        }
        val shownBelow = layers != null && (layer == OtaLayer.LATN || layer == OtaLayer.MODERN)
        if (!shownBelow || actions.pairs) {
          // Under a Latin or present-day reading the original stays visible, faded, as in a pair.
          // A text line read without letters is named as such, marked as an unreadable word.
          val unreadableLine = if (segment.ota.unreadableLine) stringResource(R.string.ota_line_unreadable) else null
          OttomanText(
            unreadableLine ?: segment.ota.original,
            unreadableLine?.let { listOf(OtaWordMark(0, it.length, WordLevel.UNREADABLE)) } ?: segment.ota.originalMarks,
            modifier = Modifier.fillMaxWidth().padding(top = if (shownBelow) 2.dp else 0.dp).testTag("pane-source-${segment.id}"),
            color = if (shownBelow) faded else content,
          )
        }
        when (segment.ota.readQuote) {
          // Without a Latin layer nothing is transcribed, so the note names only the quotation.
          QuoteKind.ARABIC -> Note(stringResource(R.string.ota_quote_arabic_plain), colors.onSurfaceVariant)
          QuoteKind.PERSIAN -> Note(stringResource(R.string.ota_quote_persian_plain), colors.onSurfaceVariant)
          QuoteKind.NONE -> Unit
        }
      } else {
        Text(
          segment.source,
          color = if (isPending) faded else content,
          style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
          modifier = Modifier.fillMaxWidth().testTag("pane-source-${segment.id}"),
        )
        if (segment.status == TranslationStatus.FAILED) {
          Note(stringResource(R.string.pane_segment_failed), colors.error)
        }
      }
    }
    if (menu) SegmentMenu(segment, actions.onRetry, onDismiss = { menu = false }, onNotQuote = actions.onOtaNotQuote)
  }
}

/**
 * Copy (source, newline, translation) and share of one sentence, and for a failed sentence a
 * retry, which prepares the page again.
 */
@Composable
private fun SegmentMenu(
  segment: PaneSegment,
  onRetry: () -> Unit,
  onDismiss: () -> Unit,
  onNotQuote: (String) -> Unit = {},
) {
  val context = LocalContext.current
  val clipboard = LocalClipboardManager.current
  DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
    DropdownMenuItem(
      text = { Text(stringResource(R.string.pane_copy)) },
      onClick = {
        onDismiss()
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
        onDismiss()
        share(context, segment.shareText())
      },
      modifier = Modifier.testTag("pane-share"),
    )
    if (segment.status == TranslationStatus.FAILED) {
      DropdownMenuItem(
        text = { Text(stringResource(R.string.pane_retry)) },
        onClick = {
          onDismiss()
          onRetry()
        },
        modifier = Modifier.testTag("pane-sentence-retry"),
      )
    }
    if (segment.ota?.layers != null && segment.ota.readQuote != QuoteKind.NONE) {
      // The sentence was taken for an Arabic or Persian quotation; the user reads it as Ottoman.
      DropdownMenuItem(
        text = { Text(stringResource(R.string.ota_not_quote)) },
        onClick = {
          onDismiss()
          onNotQuote(segment.id)
        },
        modifier = Modifier.testTag("pane-not-quote"),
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
  onPageLabelClick: (() -> Unit)?,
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
    val label = stringResource(R.string.pane_page_label, panePage + 1)
    val goToPage = stringResource(R.string.reader_go_to_page)
    Box(
      modifier =
        Modifier
          .weight(1f)
          .touchTarget()
          .then(
            if (onPageLabelClick == null) {
              Modifier
            } else {
              Modifier.clickable(onClickLabel = goToPage, role = Role.Button, onClick = onPageLabelClick).testTag("pane-page-label")
            },
          ),
      contentAlignment = Alignment.Center,
    ) {
      Text(label, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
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

/** Says once per book that detection named it Ottoman Turkish, with the language choice at hand. */
@Composable
private fun OttomanNote(
  onChange: () -> Unit,
  onDismiss: () -> Unit,
) {
  Banner(stringResource(R.string.ota_detected_note), Modifier.testTag("pane-ota-note")) {
    TextButton(onClick = onDismiss, modifier = Modifier.testTag("pane-ota-note-dismiss").touchTarget()) {
      Text(stringResource(R.string.common_close))
    }
    TextButton(onClick = onChange, modifier = Modifier.testTag("pane-ota-note-change").touchTarget()) {
      Text(stringResource(R.string.ota_detected_change))
    }
  }
}

/**
 * A message with its actions below it, so long text and large fonts never push a button away. A
 * banner without [actions] is a note only.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Banner(
  message: String,
  modifier: Modifier = Modifier,
  actions: (@Composable () -> Unit)? = null,
) {
  Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier.fillMaxWidth()) {
    Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = if (actions == null) 8.dp else 0.dp)) {
      Text(message, style = MaterialTheme.typography.bodyMedium)
      // The actions wrap to a new line when a narrow pane or a large font leaves no room beside each other.
      if (actions != null) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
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
 * Lets the user name the book's language: "Turkish, don't translate" first, Ottoman Turkish in
 * Arabic script right below it, then the catalog languages sorted by their localized names.
 * [onChoose] receives a catalog code or an app language code ([AppLanguages]) and whether to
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
      languages.filter {
        it.code != TARGET_LANGUAGE_CODE && !AppLanguages.isOttoman(it.code)
      }.sortedBy { it.localizedName(locale).lowercase(locale) }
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
        item {
          // No Ottoman translation exists, so the book is read as it is instead of opening on the
          // "no translation" notice.
          LanguageRow(
            stringResource(R.string.language_ottoman),
            selected = AppLanguages.isOttoman(currentLanguage),
            Modifier.testTag("source-language-${AppLanguages.OTTOMAN}"),
          ) { onChoose(AppLanguages.OTTOMAN, false) }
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
 * Names a catalog code with the catalog's localized language name ([localizedName]); Ottoman
 * Turkish is named [ottomanName], and another code the catalog does not list falls back to the
 * platform's display name.
 */
fun catalogLanguageName(
  languages: List<Language>,
  ottomanName: String? = null,
): (String) -> String {
  val byCode = languages.associateBy { it.code }
  return { code ->
    byCode[code]?.localizedName()
      ?: ottomanName?.takeIf { AppLanguages.isOttoman(code) }
      ?: defaultLanguageName(code)
  }
}

/** Display name of a catalog code from the platform locale data; the fallback of [catalogLanguageName]. */
private fun defaultLanguageName(code: String): String {
  val tag = code.replace('_', '-')
  val locale = Locale.getDefault()
  val name = Locale.forLanguageTag(tag).getDisplayName(locale)
  return if (name.isBlank()) code else name.replaceFirstChar { it.titlecase(locale) }
}
