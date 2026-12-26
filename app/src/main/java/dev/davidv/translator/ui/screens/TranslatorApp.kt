/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat.startActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.davidv.translator.AppSettings
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.Feature
import dev.davidv.translator.Language
import dev.davidv.translator.LaunchMode
import dev.davidv.translator.MainSelection
import dev.davidv.translator.R
import dev.davidv.translator.ReadonlyPopupSize
import dev.davidv.translator.SupportKind
import dev.davidv.translator.encodeVoiceOverride
import dev.davidv.translator.library.SharedDocumentNotABookDialog
import dev.davidv.translator.library.SharedPdfChoiceDialog
import dev.davidv.translator.library.home.HOME_ROUTE
import dev.davidv.translator.library.home.HomeScreen
import dev.davidv.translator.library.home.SETUP_ROUTE
import dev.davidv.translator.library.home.TopLevelNavigation
import dev.davidv.translator.library.home.homePackOffer
import dev.davidv.translator.library.home.libraryAnchorRoute
import dev.davidv.translator.library.home.navigateToLibraryTab
import dev.davidv.translator.library.home.navigateToTranslateTab
import dev.davidv.translator.library.home.openScanFromHome
import dev.davidv.translator.library.home.packDownload
import dev.davidv.translator.library.home.startRouteFor
import dev.davidv.translator.library.home.translateTabRoute
import dev.davidv.translator.library.narration.ui.rememberReaderNarration
import dev.davidv.translator.library.ottoman.ui.OttomanLexiconPackSection
import dev.davidv.translator.library.reader.ReaderScreen
import dev.davidv.translator.library.reader.ReaderViewModel
import dev.davidv.translator.library.scan.capture.ScanCaptureScreen
import dev.davidv.translator.library.scan.capture.ScanCaptureViewModel
import dev.davidv.translator.library.scan.capture.ScanDraftsScreen
import dev.davidv.translator.library.scan.editor.PageEditorScreen
import dev.davidv.translator.library.scan.editor.PagePreviewScreen
import dev.davidv.translator.library.scan.export.ExportSheet
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPackSection
import dev.davidv.translator.library.scan.review.ReviewScreen
import dev.davidv.translator.library.scan.review.ReviewViewModel
import dev.davidv.translator.library.scan.session.ScanKind
import dev.davidv.translator.library.scan.session.ScanState
import dev.davidv.translator.library.ui.LibraryScreen
import dev.davidv.translator.library.ui.LibraryViewModel
import dev.davidv.translator.library.ui.PasswordDialog
import dev.davidv.translator.library.ui.nowPlayingRunning
import dev.davidv.translator.parseVoiceOverride
import dev.davidv.translator.quantizePlaybackSpeed
import dev.davidv.translator.storage.DiskFullNotice
import dev.davidv.translator.storage.SHARED_IMAGE_PREFIX
import dev.davidv.translator.storage.STORAGE_ROUTE
import dev.davidv.translator.storage.StorageScreen
import dev.davidv.translator.storage.StorageViewModel
import dev.davidv.translator.storage.deleteTranslatorScratch
import dev.davidv.translator.storage.scratchFiles
import dev.davidv.translator.storage.scratchUri
import dev.davidv.translator.ui.DocumentTranslationUiState
import dev.davidv.translator.ui.MainInput
import dev.davidv.translator.ui.SpeechTarget
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.UiEvent
import dev.davidv.translator.ui.components.AttachmentSide
import dev.davidv.translator.ui.components.DetectedLanguageSection
import dev.davidv.translator.ui.components.DocumentConfigureSheet
import dev.davidv.translator.ui.components.LanguageEvent
import dev.davidv.translator.ui.components.PopupWithAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

private fun defaultVoiceNameForLanguage(packs: List<uniffi.translator_core.InstalledTtsPack>): String? =
  packs.firstOrNull()?.voices?.firstOrNull()?.name

private fun packsContainVoice(
  packs: List<uniffi.translator_core.InstalledTtsPack>,
  voiceName: String,
): Boolean = packs.any { pack -> pack.voices.any { it.name == voiceName } }

private data class PendingDocumentSave(
  val path: String,
  val mimeType: String,
)

private fun ttsPlaybackSpeedFor(
  settings: AppSettings,
  language: Language,
  voiceName: String?,
): Float =
  voiceName
    ?.let { settings.ttsPlaybackSpeedOverrides[ttsPlaybackSpeedOverrideKey(language, it)] }
    ?: settings.ttsPlaybackSpeed

private fun ttsPlaybackSpeedOverrideKey(
  language: Language,
  voiceName: String,
): String = "${language.code}:$voiceName"

fun shareImageUri(
  uri: Uri,
  context: Context,
) {
  val intent = Intent(Intent.ACTION_SEND)
  intent.putExtra(Intent.EXTRA_STREAM, uri)
  intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  intent.setType("image/jpeg")

  startActivity(context, intent, null)
}

fun openDocumentPath(
  path: String,
  mimeType: String,
  context: Context,
) {
  val uri = scratchUri(context, File(path))
  val intent =
    Intent(Intent.ACTION_VIEW).apply {
      setDataAndType(uri, mimeType)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
  startActivity(context, Intent.createChooser(intent, "Open translated document"), null)
}

suspend fun saveDocumentPathToUri(
  path: String,
  uri: Uri,
  context: Context,
) {
  withContext(Dispatchers.IO) {
    File(path).inputStream().use { input ->
      val output = requireNotNull(context.contentResolver.openOutputStream(uri)) { "Unable to open output file" }
      output.use {
        input.copyTo(it)
      }
    }
  }
}

suspend fun saveImage(
  image: Bitmap,
  context: Context,
): Uri? =
  withContext(Dispatchers.IO) {
    var uri: Uri? = null
    try {
      val file = scratchFiles(context).newFile(SHARED_IMAGE_PREFIX, ".jpg")
      FileOutputStream(file).use { stream -> image.compress(Bitmap.CompressFormat.JPEG, 90, stream) }
      uri = scratchUri(context, file)
    } catch (e: IOException) {
      Log.e("Share", "IOException while trying to write file for sharing: " + e.message)
    }
    uri
  }

@Composable
private fun DocumentTranslationDialog(
  document: DocumentTranslationUiState,
  onDismiss: () -> Unit,
  onSave: (String, String, String) -> Unit,
  onOpen: (String, String) -> Unit,
) {
  val outputPath = document.outputPath
  val outputMimeType = document.outputMimeType
  val outputFileName = document.outputFileName ?: document.fileName

  AlertDialog(
    onDismissRequest = onDismiss,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text =
            if (document.isTranslating) {
              stringResource(R.string.doc_notif_translating)
            } else {
              stringResource(R.string.doc_notif_translated)
            },
          modifier = Modifier.weight(1f),
        )
        if (document.isTranslating) {
          IconButton(onClick = onDismiss) {
            Icon(
              painter = painterResource(R.drawable.cancel),
              contentDescription = stringResource(R.string.a11y_close),
            )
          }
        }
      }
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = document.fileName,
            modifier = Modifier.weight(1f),
          )
        }
        if (document.isTranslating) {
          val phases = document.pdfPhases
          if (phases != null) {
            PdfPhaseFractionRow("Text", phases.textFraction)
            PdfPhaseRow("Images", phases.imageCurrent, phases.imageTotal)
            PdfPhaseRow("Bitmap pages", phases.rasterCurrent, phases.rasterTotal)
          } else {
            val progressFraction = document.progressFraction
            if (progressFraction != null) {
              LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier.fillMaxWidth(),
              )
              Text(stringResource(R.string.translator_percent, (progressFraction * 100).toInt()))
            } else {
              Text(stringResource(document.progressLabelRes))
            }
          }
        }
        if (document.errorMessage != null) {
          Text(document.errorMessage)
        } else if (outputPath != null) {
          Text(stringResource(R.string.translator_translated_file, outputFileName ?: ""))
        }
      }
    },
    confirmButton = {
      if (outputPath != null && outputMimeType != null) {
        TextButton(onClick = { onOpen(outputPath, outputMimeType) }) {
          Text(stringResource(R.string.common_open))
        }
      } else if (document.errorMessage != null) {
        TextButton(onClick = onDismiss) {
          Text(stringResource(R.string.common_close))
        }
      }
    },
    dismissButton = {
      if (outputPath != null && outputMimeType != null) {
        TextButton(onClick = { onSave(outputPath, outputMimeType, outputFileName) }) {
          Text(stringResource(R.string.common_save))
        }
      }
    },
  )
}

@Composable
private fun PdfPhaseRow(
  label: String,
  current: Int,
  total: Int,
) {
  val fraction = if (total > 0) (current.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(label, modifier = Modifier.weight(1f))
      Text("$current/$total")
    }
    LinearProgressIndicator(
      progress = { fraction },
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

@Composable
private fun PdfPhaseFractionRow(
  label: String,
  fraction: Float,
) {
  val f = fraction.coerceIn(0f, 1f)
  Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Text(label, modifier = Modifier.weight(1f))
      Text("${(f * 100).toInt()}%")
    }
    LinearProgressIndicator(
      progress = { f },
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

@Composable
fun TranslatorApp(
  viewModel: TranslatorViewModel,
  startScreen: StartScreen = StartScreen.Main,
  onClose: () -> Unit = {},
) {
  val navController = rememberNavController()
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var pendingDocumentSave by remember { mutableStateOf<PendingDocumentSave?>(null) }
  val saveTranslatedDocument =
    rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val pending = pendingDocumentSave
      pendingDocumentSave = null
      val uri = result.data?.data
      if (result.resultCode == Activity.RESULT_OK && pending != null && uri != null) {
        scope.launch {
          try {
            saveDocumentPathToUri(pending.path, uri, context)
            Toast.makeText(context, context.getString(R.string.translator_document_saved), Toast.LENGTH_SHORT).show()
          } catch (e: Exception) {
            Log.e("DocumentSave", "Failed to save translated document", e)
            Toast.makeText(context, context.getString(R.string.translator_document_save_failed), Toast.LENGTH_SHORT).show()
          }
        }
      }
    }

  // Collect ViewModel state
  val translation = viewModel.translation
  val input by translation.input.collectAsState()
  val inputTransliterated by translation.inputTransliterated.collectAsState()
  val output by translation.output.collectAsState()
  val selection by translation.selection.collectAsState()
  val detectedRegions by translation.detectedRegions.collectAsState()
  val ocrReadingOrder by translation.ocrReadingOrder.collectAsState()
  val currentDetectedLanguage by translation.currentDetectedLanguage.collectAsState()
  val isAutoSource by translation.isAutoSource.collectAsState()
  val currentLaunchMode by viewModel.currentLaunchMode.collectAsState()
  val modalVisible by viewModel.modalVisible.collectAsState()
  val dictionary by viewModel.dictionary.state.collectAsState()
  val documentTranslation by viewModel.documents.documentTranslation.collectAsState()

  val settings by viewModel.settingsManager.settings.collectAsState()
  val languageMetadata by viewModel.languageMetadataManager.metadata.collectAsState()
  val languageState by viewModel.languageStateManager.languageState.collectAsState()
  val downloadManager = (context.applicationContext as dev.davidv.translator.TranslatorApplication).downloadManager
  val openGuard = (context.applicationContext as dev.davidv.translator.TranslatorApplication).openGuard
  val downloads by downloadManager.state.collectAsState()
  val isImageProcessing by translation.isImageProcessing.collectAsState()
  val ttsVoicesByLanguage by viewModel.speech.ttsVoices.collectAsState()
  val speech by viewModel.speech.speech.collectAsState()
  val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route

  LaunchedEffect(downloadManager) {
    viewModel.languageStateManager.connectToDownloadErrors(downloadManager.errors)
  }

  // A translation that could not be cached because the disk is full: said once per process.
  val diskFull by DiskFullNotice.shared.pending.collectAsState()
  LaunchedEffect(diskFull) {
    if (diskFull) {
      Toast.makeText(context, context.getString(R.string.storage_db_full_once), Toast.LENGTH_LONG).show()
      DiskFullNotice.shared.consume()
    }
  }

  // Collect UI events (toasts, share intents)
  LaunchedEffect(Unit) {
    viewModel.uiEvents.collect { event ->
      when (event) {
        is UiEvent.ShowToast -> {
          Toast.makeText(context, event.message, Toast.LENGTH_SHORT).show()
        }
        is UiEvent.ShareImage -> {
          val imageUri = saveImage(event.bitmap, context)
          if (imageUri != null) {
            shareImageUri(imageUri, context)
          }
        }
      }
    }
  }

  val pendingDocument by viewModel.documents.pendingDocument.collectAsState()
  pendingDocument?.let { pending ->
    val docSelection = selection
    if (docSelection is MainSelection.Ready) {
      DocumentConfigureSheet(
        fileName = pending.displayName,
        fileSizeBytes = pending.sizeBytes,
        extension = pending.extension,
        initialFrom = docSelection.source,
        initialTo = docSelection.target,
        sourceLanguages = languageState.sourceLanguages(),
        targetLanguages = languageState.targetLanguages(),
        languageMetadata = languageMetadata,
        defaultTranslatePdfImages = settings.translatePdfImages,
        onDismiss = viewModel.documents::dismissPending,
        onTranslate = viewModel.documents::start,
      )
    }
  }

  documentTranslation?.let { document ->
    DocumentTranslationDialog(
      document = document,
      onDismiss = {
        if (document.isTranslating) {
          viewModel.documents.cancel()
        } else {
          viewModel.documents.dismissResult()
        }
      },
      onSave = { path, mimeType, fileName ->
        pendingDocumentSave = PendingDocumentSave(path = path, mimeType = mimeType)
        saveTranslatedDocument.launch(
          Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
          },
        )
      },
      onOpen = { path, mimeType ->
        viewModel.documents.dismissResult()
        try {
          openDocumentPath(path, mimeType, context)
        } catch (e: Exception) {
          Toast.makeText(context, context.getString(R.string.translator_no_app_to_open), Toast.LENGTH_SHORT).show()
        }
      },
    )
  }

  val pendingSharedPdf by viewModel.pendingSharedPdf.collectAsState()
  if (pendingSharedPdf != null) {
    SharedPdfChoiceDialog(
      onRead = { viewModel.chooseSharedPdfAction(addToLibrary = true) },
      onTranslate = { viewModel.chooseSharedPdfAction(addToLibrary = false) },
      onDismiss = viewModel::dismissSharedPdf,
    )
  }
  val passwordImport by viewModel.passwordImport.collectAsState()
  passwordImport?.let { request ->
    PasswordDialog(
      wrongPassword = request.wrongPassword,
      checking = request.checking,
      onSubmit = viewModel::submitImportPassword,
      onCancel = viewModel::cancelImportPassword,
    )
  }
  val pendingSharedNonPdfBook by viewModel.pendingSharedNonPdfBook.collectAsState()
  if (pendingSharedNonPdfBook != null) {
    SharedDocumentNotABookDialog(
      onTranslate = viewModel::translateSharedNonPdfBook,
      onDismiss = viewModel::dismissSharedNonPdfBook,
    )
  }

  // Reading needs no language pack, so the home screen opens without one; the translator and the
  // camera shortcut open the language setup until a pair is installed.
  val startDestination = remember { startRouteFor(startScreen, hasPair = selection is MainSelection.Ready) }
  // The Library | Translate navigation belongs to a full-screen app started on the home screen;
  // the popup, the bubble and the camera shortcut keep their own screens.
  val showTopLevelNav = startScreen == StartScreen.Home && currentLaunchMode == LaunchMode.Normal
  // Scans and books return to the home screen when the launch started there, so there is one library.
  val libraryAnchor = libraryAnchorRoute(startScreen)
  val withTopLevelNav: @Composable (Boolean, @Composable () -> Unit) -> Unit = { libraryTab, content ->
    if (showTopLevelNav) {
      TopLevelNavigation(
        libraryTabSelected = libraryTab,
        onLibrary = { navigateToLibraryTab(navController) },
        onTranslate = { navigateToTranslateTab(navController, hasPair = selection is MainSelection.Ready) },
        content = content,
      )
    } else {
      content()
    }
  }
  // With the Library | Translate navigation, the translator's library button is the Library tab,
  // so the reader never meets a second library screen; otherwise it opens the library route.
  val openLibraryFromTranslator: () -> Unit = {
    if (showTopLevelNav) navigateToLibraryTab(navController) else navController.navigate("library")
  }

  LaunchedEffect(Unit) {
    viewModel.languageManagerRequests.collect {
      // The NavHost lives inside an AnimatedVisibility that only composes its content on a
      // later frame, so the graph may not be set yet when the request arrives.
      val entry = navController.currentBackStackEntryFlow.first()
      if (entry.destination.route != "language_manager") {
        navController.navigate("language_manager")
      }
    }
  }

  LaunchedEffect(Unit) {
    viewModel.translatorRequests.collect {
      // As with the requests above, navigation waits until the graph is set.
      navController.currentBackStackEntryFlow.first()
      navController.navigate(translateTabRoute(hasPair = viewModel.translation.selection.value is MainSelection.Ready)) {
        launchSingleTop = true
      }
    }
  }

  LaunchedEffect(Unit) {
    viewModel.openBookRequests.collect { bookId ->
      // The NavHost may compose after the request arrives, so navigation waits for its graph.
      // The book opens above the library, which sits directly on the start screen, so Back from
      // the reader leads to the library from any screen the request arrived on.
      val current = navController.currentBackStackEntryFlow.first()
      // The reader of this book is already open (for example the narration notification was
      // tapped while reading it); opening it again would only lose its state.
      if (current.destination.route == "reader/{bookId}" && current.arguments?.getString("bookId") == bookId) return@collect
      navController.navigate(libraryAnchor) {
        popUpTo(navController.graph.findStartDestination().id)
        launchSingleTop = true
      }
      // A book whose last opening ended the app is not opened by an intent or an import; the
      // library asks the reader to close the notice or remove the book instead.
      if (openGuard.mayAutoOpen(bookId)) {
        navController.navigate("reader/$bookId")
      }
    }
  }

  val isReadonlyPopup = currentLaunchMode == LaunchMode.ReadonlyModal

  // Popup sizes are fractions of the screen's long side so a popup keeps its portrait height
  // in landscape, where a fraction of the short side is too small to fit both cards (#378).
  val configuration = LocalConfiguration.current
  val longSideOverHeight =
    maxOf(configuration.screenWidthDp, configuration.screenHeightDp).toFloat() / configuration.screenHeightDp
  val heightFactor by animateFloatAsState(
    targetValue =
      when {
        currentLaunchMode == LaunchMode.Normal -> 1f
        isReadonlyPopup ->
          when (val size = settings.readonlyPopupSize) {
            is ReadonlyPopupSize.Fraction -> (size.heightFactor * longSideOverHeight).coerceAtMost(1f)
            ReadonlyPopupSize.Expanded -> 1f
          }
        else -> (0.6f * longSideOverHeight).coerceAtMost(1f)
      },
    animationSpec = tween(300),
    label = "heightFactor",
  )
  val widthFactor by animateFloatAsState(
    targetValue = if (currentLaunchMode == LaunchMode.Normal) 1f else 0.9f,
    animationSpec = tween(300),
    label = "widthFactor",
  )
  val popupAlignment =
    when (settings.readonlyModalOutputAlignment) {
      dev.davidv.translator.ReadonlyModalOutputAlignment.TOP -> Alignment.TopCenter
      dev.davidv.translator.ReadonlyModalOutputAlignment.MIDDLE -> Alignment.Center
      dev.davidv.translator.ReadonlyModalOutputAlignment.BOTTOM -> Alignment.BottomCenter
    }

  SideEffect {
    val activity = context as? Activity ?: return@SideEffect
    val window = activity.window ?: return@SideEffect
    window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    window.setDimAmount(0f)
    window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    window.setGravity(Gravity.CENTER)
  }

  Box(
    modifier = Modifier.fillMaxSize(),
    contentAlignment = Alignment.Center,
  ) {
    // Click-outside-to-dismiss (invisible)
    if (currentLaunchMode != LaunchMode.Normal) {
      Box(
        modifier =
          Modifier
            .fillMaxSize()
            .clickable(
              interactionSource = remember { MutableInteractionSource() },
              indication = null,
            ) {
              viewModel.setModalVisible(false)
              scope.launch {
                delay(400)
                onClose()
              }
            },
      )
    }

    val slideFromTop = popupAlignment != Alignment.BottomCenter
    val slideMultiplier = if (popupAlignment == Alignment.Center) 2.5f else 1.5f
    val modalTransitionState =
      remember { androidx.compose.animation.core.MutableTransitionState(false) }
    LaunchedEffect(modalVisible) { modalTransitionState.targetState = modalVisible }
    AnimatedVisibility(
      visibleState = modalTransitionState,
      modifier =
        Modifier
          .align(popupAlignment)
          .then(
            if (currentLaunchMode != LaunchMode.Normal) {
              Modifier
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(vertical = 8.dp)
            } else {
              Modifier
            },
          ),
      enter = androidx.compose.animation.EnterTransition.None,
      exit =
        slideOutVertically(
          animationSpec = tween(300),
          targetOffsetY = { fullHeight ->
            val sign = if (slideFromTop) -1 else 1
            (fullHeight * slideMultiplier).toInt() * sign
          },
        ),
    ) {
      PopupWithAttachment(
        side = if (popupAlignment == Alignment.BottomCenter) AttachmentSide.Above else AttachmentSide.Below,
        attachment = {
          val popupSelection = selection
          val popupInputHidden =
            currentLaunchMode == LaunchMode.ReadonlyModal && settings.onlyShowOutputOnReadonlyModal && input !is MainInput.Image
          if (currentLaunchMode != LaunchMode.Normal && !popupInputHidden && currentRoute == "main" && popupSelection is MainSelection.Ready) {
            DetectedLanguageSection(
              detectedLanguage = currentDetectedLanguage,
              from = popupSelection.source,
              languageState = languageState,
              onMessage = viewModel::handleMessage,
              downloads = downloads,
              isAutoSource = isAutoSource,
              onEvent = { event ->
                when (event) {
                  is LanguageEvent.Download -> downloadManager.enqueue(DownloadRequest.Core(event.language))
                  is LanguageEvent.Cancel -> downloadManager.cancel(DownloadId.Core(event.language))
                  else -> error("Unexpected detected-language event: $event")
                }
              },
            )
          }
        },
      ) {
        Box(
          modifier =
            Modifier
              .fillMaxHeight(heightFactor)
              .fillMaxWidth(widthFactor)
              .then(
                if (currentLaunchMode == LaunchMode.Normal) {
                  Modifier
                } else {
                  Modifier.clip(RoundedCornerShape(10.dp))
                },
              ),
        ) {
          NavHost(
            navController = navController,
            startDestination = startDestination,
          ) {
            composable(HOME_ROUTE) {
              val narration = rememberReaderNarration()
              val nowPlaying by narration.state.collectAsStateWithLifecycle()
              val narrationScope = rememberCoroutineScope()
              val homeCatalog by viewModel.languageStateManager.catalog.collectAsState()
              val turkish = homeCatalog.languageByCode(TURKISH_CODE)
              // The default Turkish voice and its size, or null once a Turkish voice is installed.
              // The catalog calls go into native code, so they run off the main thread.
              // The pack card waits for the first lookup, so its voice row never appears after it.
              var turkishVoiceLooked by remember { mutableStateOf(false) }
              val turkishVoice by produceState<Pair<String, Long>?>(null, homeCatalog) {
                value =
                  withContext(Dispatchers.IO) {
                    val packId = homeCatalog.defaultTtsPackIdForLanguage(TURKISH_CODE)
                    if (packId == null || homeCatalog.installedTtsVoices(TURKISH_CODE).isNotEmpty()) {
                      null
                    } else {
                      packId to homeCatalog.sizeBytesForFeature(TURKISH_CODE, Feature.TTS)
                    }
                  }
                turkishVoiceLooked = true
              }
              val voiceDownload =
                turkish?.let { language ->
                  turkishVoice?.let { (packId, size) -> packDownload(size, downloads[DownloadId.Tts(language, packId)]) }
                }
              // Set when the pair is downloaded from the card, so the card confirms the install and
              // keeps the voice offer until it is closed.
              var pairRequestedHere by rememberSaveable { mutableStateOf(false) }
              withTopLevelNav(true) {
                HomeScreen(
                  onOpenBook = { bookId -> navController.navigate("reader/$bookId") },
                  onScan = { kind -> openScanFromHome(navController, kind) },
                  onOpenScanDrafts = { navController.navigate("scan") },
                  onSettings = { navController.navigate("settings") },
                  // A voice download started from the card keeps its progress, stop button and failure
                  // message after the pair is installed, until the voice is installed.
                  packOffer =
                    homePackOffer(
                      pairReady = selection is MainSelection.Ready,
                      pair =
                        turkish?.let {
                          packDownload(homeCatalog.sizeBytesForFeature(it.code, Feature.CORE), downloads[DownloadId.Core(it)])
                        },
                      voice = voiceDownload,
                      pairInstalledHere = pairRequestedHere,
                    ),
                  onCloseInstalled = { pairRequestedHere = false },
                  packOfferLoaded = turkishVoiceLooked,
                  onOpenStorage = { navController.navigate(STORAGE_ROUTE) },
                  onDownloadPair = {
                    turkish?.let {
                      pairRequestedHere = true
                      downloadManager.enqueue(DownloadRequest.Core(it))
                    }
                  },
                  onCancelPair = { turkish?.let { downloadManager.cancel(DownloadId.Core(it)) } },
                  onDownloadVoice = {
                    val packId = turkishVoice?.first
                    if (turkish != null && packId != null) downloadManager.enqueue(DownloadRequest.Tts(turkish, packId))
                  },
                  onCancelVoice = {
                    val packId = turkishVoice?.first
                    if (turkish != null && packId != null) downloadManager.cancel(DownloadId.Tts(turkish, packId))
                  },
                  onChooseLanguage = { navController.navigate(SETUP_ROUTE) },
                  nowPlaying = nowPlaying,
                  // Both go through the media session, as the notification's buttons do.
                  onPlayPause = {
                    val current = narration.state.value
                    narrationScope.launch {
                      if (nowPlayingRunning(current)) {
                        narration.pause()
                      } else {
                        current.bookId?.let { narration.start(it, null) }
                      }
                    }
                  },
                )
              }
            }

            composable("no_languages") {
              withTopLevelNav(false) {
                NoLanguagesScreen(
                  settingsManager = viewModel.settingsManager,
                  onDone = {
                    if (selection is MainSelection.Ready) {
                      navController.navigate("main") {
                        popUpTo("no_languages") { inclusive = true }
                      }
                    }
                  },
                  onSettings = {
                    navController.navigate("settings")
                  },
                  onLibrary = openLibraryFromTranslator,
                  languageStateManager = viewModel.languageStateManager,
                  languageMetadataManager = viewModel.languageMetadataManager,
                  downloadManager = downloadManager,
                )
              }
            }

            composable("main") {
              // Leaving the translator deletes its camera photos and the share copies older than
              // an hour; a rotation recreates the screen and keeps them.
              DisposableEffect(Unit) {
                onDispose {
                  if ((context as? Activity)?.isChangingConfigurations != true) deleteTranslatorScratch(context)
                }
              }
              when (val mainSelection = selection) {
                // Deleting the last language from the manager leaves main below it on the stack.
                MainSelection.NoLanguages ->
                  LaunchedEffect(Unit) {
                    navController.navigate("no_languages") {
                      popUpTo("main") { inclusive = true }
                    }
                  }
                is MainSelection.Ready -> {
                  val currentFrom = mainSelection.source
                  val currentTo = mainSelection.target
                  val availableSourceTtsVoices = ttsVoicesByLanguage[currentFrom.code].orEmpty()
                  val selectedSourceTtsVoiceName =
                    parseVoiceOverride(settings.ttsVoiceOverrides[currentFrom.code])
                      ?.voiceName
                      ?.takeIf { voiceName -> packsContainVoice(availableSourceTtsVoices, voiceName) }
                      ?: defaultVoiceNameForLanguage(availableSourceTtsVoices)
                  val sourceTtsPlaybackSpeed = ttsPlaybackSpeedFor(settings, currentFrom, selectedSourceTtsVoiceName)
                  val availableTtsVoices = ttsVoicesByLanguage[currentTo.code].orEmpty()
                  val selectedTtsVoiceName =
                    parseVoiceOverride(settings.ttsVoiceOverrides[currentTo.code])
                      ?.voiceName
                      ?.takeIf { voiceName -> packsContainVoice(availableTtsVoices, voiceName) }
                      ?: defaultVoiceNameForLanguage(availableTtsVoices)
                  val targetTtsPlaybackSpeed = ttsPlaybackSpeedFor(settings, currentTo, selectedTtsVoiceName)
                  val image = input as? MainInput.Image
                  withTopLevelNav(false) {
                    MainScreen(
                      onSettings = { navController.navigate("settings") },
                      onLibrary = openLibraryFromTranslator,
                      onLiveCamera = { navController.navigate("live_camera") },
                      input = input.text,
                      inputTransliteration = inputTransliterated,
                      output = output,
                      from = currentFrom,
                      to = currentTo,
                      targetTabs = mainSelection.targets.tabs,
                      detectedLanguage = currentDetectedLanguage,
                      displayImage = image?.display,
                      originalImage = image?.original,
                      imageWordSelection = image?.words,
                      detectedRegions = detectedRegions,
                      ocrReadingOrder = ocrReadingOrder,
                      isImageProcessing = isImageProcessing,
                      dictionary = dictionary,
                      speech = speech,
                      onMessage = viewModel::handleMessage,
                      onSteerPreview = translation::steerPreview,
                      canSwapLanguages = viewModel.languageStateManager.canSwapLanguages(currentFrom, currentTo),
                      onStopAudio = viewModel.speech::stop,
                      languageState = languageState,
                      languageMetadata = languageMetadata,
                      downloads = downloads,
                      onDownload = downloadManager::enqueue,
                      onCancelDownload = downloadManager::cancel,
                      settings = settings,
                      availableSourceTtsVoices = availableSourceTtsVoices,
                      selectedSourceTtsVoiceName = selectedSourceTtsVoiceName,
                      sourceTtsPlaybackSpeed = sourceTtsPlaybackSpeed,
                      availableTtsVoices = availableTtsVoices,
                      selectedTtsVoiceName = selectedTtsVoiceName,
                      targetTtsPlaybackSpeed = targetTtsPlaybackSpeed,
                      onInputSplitChange = { split ->
                        viewModel.settingsManager.update { it.copy(mainInputSplit = split) }
                      },
                      onTtsPlaybackSpeedChange = { newSpeed ->
                        val voiceName = selectedTtsVoiceName
                        val quantizedSpeed = quantizePlaybackSpeed(newSpeed)
                        viewModel.settingsManager.update { current ->
                          if (voiceName != null) {
                            current.copy(
                              ttsPlaybackSpeedOverrides =
                                current.ttsPlaybackSpeedOverrides +
                                  (ttsPlaybackSpeedOverrideKey(currentTo, voiceName) to quantizedSpeed),
                            )
                          } else {
                            current.copy(ttsPlaybackSpeed = quantizedSpeed)
                          }
                        }
                      },
                      onSourceTtsPlaybackSpeedChange = { newSpeed ->
                        val voiceName = selectedSourceTtsVoiceName
                        val quantizedSpeed = quantizePlaybackSpeed(newSpeed)
                        viewModel.settingsManager.update { current ->
                          if (voiceName != null) {
                            current.copy(
                              ttsPlaybackSpeedOverrides =
                                current.ttsPlaybackSpeedOverrides +
                                  (ttsPlaybackSpeedOverrideKey(currentFrom, voiceName) to quantizedSpeed),
                            )
                          } else {
                            current.copy(ttsPlaybackSpeed = quantizedSpeed)
                          }
                        }
                      },
                      onSourceTtsVoiceSelected = { packId, voiceName ->
                        viewModel.settingsManager.update { current ->
                          current.copy(
                            ttsVoiceOverrides =
                              current.ttsVoiceOverrides +
                                (currentFrom.code to encodeVoiceOverride(packId, voiceName)),
                          )
                        }
                      },
                      onTtsVoiceSelected = { packId, voiceName ->
                        viewModel.settingsManager.update { current ->
                          current.copy(
                            ttsVoiceOverrides =
                              current.ttsVoiceOverrides +
                                (currentTo.code to encodeVoiceOverride(packId, voiceName)),
                          )
                        }
                      },
                      onSpeakInput = { text, language -> viewModel.speech.speak(text, language, SpeechTarget.INPUT) },
                      onSpeakOutput = { text, language -> viewModel.speech.speak(text, language, SpeechTarget.OUTPUT) },
                      launchMode = currentLaunchMode,
                      pendingSharedImage = viewModel.pendingSharedImage,
                      isAutoSource = isAutoSource,
                    )
                  }
                }
              }
            }
            composable("language_manager") {
              Scaffold(
                modifier =
                  Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .imePadding(),
                topBar = { LanguageManagerTopBar(onBack = { navController.popBackStack() }) },
              ) { padding ->
                Box(modifier = Modifier.padding(padding)) {
                  LanguageAssetManagerScreen(
                    context = context,
                    languageStateManager = viewModel.languageStateManager,
                    languageMetadataManager = viewModel.languageMetadataManager,
                    settingsManager = viewModel.settingsManager,
                    downloadManager = downloadManager,
                    appPacks = {
                      Column {
                        TurkishWordListPackSection(
                          downloadManager = downloadManager,
                          store = (context.applicationContext as dev.davidv.translator.TranslatorApplication).turkishWordList,
                        )
                        OttomanLexiconPackSection()
                      }
                    },
                  )
                }
              }
            }
            composable("settings") {
              val catalog = viewModel.languageStateManager.catalog.collectAsState().value
              val app = context.applicationContext as dev.davidv.translator.TranslatorApplication
              val adblockReady by app.adblockManager.ready.collectAsState()
              SettingsScreen(
                settings = settings,
                sourceLanguages = languageState.sourceLanguages(),
                targetLanguages = languageState.targetLanguages(),
                catalog = catalog,
                adblockDownload = downloads[DownloadId.Support(SupportKind.ADBLOCK)],
                onDownloadAdblockSupport = { downloadManager.enqueue(DownloadRequest.Support(SupportKind.ADBLOCK)) },
                onCancelAdblockDownload = { downloadManager.cancel(DownloadId.Support(SupportKind.ADBLOCK)) },
                adblockInstalled = adblockReady || catalog.supportInstalledByKind("adblock"),
                onSettingsChange = viewModel.settingsManager::update,
                onDefaultTargetLanguageSelected = translation::setDefaultTarget,
                onManageLanguages = {
                  navController.navigate("language_manager")
                },
                onDeleteAdblockSupport = {
                  viewModel.languageStateManager.deleteSupportByKind("adblock")
                  app.adblockManager.reload()
                },
                onHowToUse = {
                  navController.navigate("how_to_use")
                },
                onLicenses = { navController.navigate("licenses") },
                onStorage = { navController.navigate(STORAGE_ROUTE) },
                onBack = { navController.popBackStack() },
              )
            }
            composable(STORAGE_ROUTE) {
              StorageScreen(
                viewModel = androidx.lifecycle.viewmodel.compose.viewModel<StorageViewModel>(factory = StorageViewModel.factory()),
                onBack = { navController.popBackStack() },
                onManagePacks = { navController.navigate("language_manager") },
              )
            }
            composable("licenses") {
              dev.davidv.translator.licenses.LicensesScreen(onBack = { navController.popBackStack() })
            }
            composable("how_to_use") {
              HowToUseScreen(onBack = { navController.popBackStack() })
            }
            composable("library") {
              val narration = rememberReaderNarration()
              val nowPlaying by narration.state.collectAsStateWithLifecycle()
              val narrationScope = rememberCoroutineScope()
              LibraryScreen(
                // The fully qualified call avoids the viewModel parameter of this function.
                viewModel = androidx.lifecycle.viewmodel.compose.viewModel<LibraryViewModel>(factory = LibraryViewModel.factory()),
                onOpenBook = { bookId -> navController.navigate("reader/$bookId") },
                onBack = { navController.popBackStack() },
                onScan = { navController.navigate("scan") },
                onOpenScanDrafts = { navController.navigate("scan") },
                onOpenStorage = { navController.navigate(STORAGE_ROUTE) },
                nowPlaying = nowPlaying,
                // Both go through the media session, as the notification's buttons do.
                onPlayPause = {
                  val current = narration.state.value
                  narrationScope.launch {
                    if (nowPlayingRunning(current)) {
                      narration.pause()
                    } else {
                      current.bookId?.let { narration.start(it, null) }
                    }
                  }
                },
              )
            }
            // The page editor sits above the scanner that opened it, so the scanner's pages button
            // returns to it instead of stacking another editor. A page tapped in the scanner is
            // handed to the editor (SCAN_FOCUS_KEY), which selects it.
            val openEditor: (String, String?) -> Unit = { id, pageId ->
              if (navController.previousBackStackEntry?.destination?.route == SCAN_PAGES_ROUTE) {
                navController.previousBackStackEntry?.savedStateHandle?.set(SCAN_FOCUS_KEY, pageId)
                navController.popBackStack()
              } else {
                navController.navigate("scan/$id/pages")
                navController.currentBackStackEntry?.savedStateHandle?.set(SCAN_FOCUS_KEY, pageId)
              }
            }
            // "scan" opens the unfinished scans when there are any, else the camera for a new
            // document scan; "scan?kind=" starts a new scan of that kind.
            composable(
              "scan?kind={kind}",
              arguments =
                listOf(
                  navArgument("kind") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                  },
                ),
            ) { entry ->
              val newKind = entry.arguments?.getString("kind")?.let { name -> ScanKind.entries.firstOrNull { it.name == name } }
              if (newKind != null) {
                ScanCaptureScreen(
                  sessionId = null,
                  onOpenEditor = openEditor,
                  onBack = { navController.popBackStack() },
                  initialKind = newKind,
                )
              } else {
                val app = context.applicationContext as dev.davidv.translator.TranslatorApplication
                // Decided once per visit, so the first photo of a new scan does not switch to the list.
                var showDrafts by rememberSaveable { mutableStateOf<Boolean?>(null) }
                LaunchedEffect(Unit) {
                  if (showDrafts == null) showDrafts = app.scanRepository.observeDrafts().first().any { it.state == ScanState.DRAFT.name }
                }
                when (showDrafts) {
                  true ->
                    ScanDraftsScreen(
                      onResume = { id -> navController.navigate("scan/$id") },
                      onNew = { kind -> navController.navigate("scan?kind=${kind.name}") },
                      onBack = { navController.popBackStack() },
                    )
                  false -> ScanCaptureScreen(sessionId = null, onOpenEditor = openEditor, onBack = { navController.popBackStack() })
                  null -> Box(Modifier.fillMaxSize())
                }
              }
            }
            // "pick=true" opens the gallery at once and "replace=<page id>" takes that page again;
            // both return to the page editor when done, handing it what the user must still be
            // told (SCAN_NOTICE_KEY). "fromEditor=true" marks a scanner opened from the page
            // editor, which already flags unchecked outlines.
            composable(
              "scan/{sessionId}?pick={pick}&${ScanCaptureViewModel.KEY_REPLACE}={${ScanCaptureViewModel.KEY_REPLACE}}" +
                "&${ScanCaptureViewModel.KEY_FROM_EDITOR}={${ScanCaptureViewModel.KEY_FROM_EDITOR}}",
              arguments =
                listOf(
                  navArgument("pick") {
                    type = NavType.BoolType
                    defaultValue = false
                  },
                  navArgument(ScanCaptureViewModel.KEY_FROM_EDITOR) {
                    type = NavType.BoolType
                    defaultValue = false
                  },
                  navArgument(ScanCaptureViewModel.KEY_REPLACE) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                  },
                ),
            ) { entry ->
              val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
              ScanCaptureScreen(
                sessionId = sessionId,
                onOpenEditor = openEditor,
                onBack = { navController.popBackStack() },
                autoPick = entry.arguments?.getBoolean("pick") == true,
                onTaskDone = { notice ->
                  if (notice != null) navController.previousBackStackEntry?.savedStateHandle?.set(SCAN_NOTICE_KEY, notice)
                  navController.popBackStack()
                },
              )
            }
            composable(SCAN_PAGES_ROUTE) { entry ->
              val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
              val scanNotice by entry.savedStateHandle.getStateFlow<String?>(SCAN_NOTICE_KEY, null).collectAsState()
              val focusPage by entry.savedStateHandle.getStateFlow<String?>(SCAN_FOCUS_KEY, null).collectAsState()
              PageEditorScreen(
                sessionId = sessionId,
                onAddCapture = { navController.navigate("scan/$sessionId?${ScanCaptureViewModel.KEY_FROM_EDITOR}=true") },
                onAddGallery = { navController.navigate("scan/$sessionId?pick=true") },
                onExport = { navController.navigate("scan/$sessionId/export") },
                onRecapture = { pageId -> navController.navigate("scan/$sessionId?${ScanCaptureViewModel.KEY_REPLACE}=$pageId") },
                onPreview = { pageId -> navController.navigate("scan/$sessionId/pages/$pageId") },
                onBack = { navController.popBackStack() },
                notice = scanNotice,
                onNoticeShown = { entry.savedStateHandle[SCAN_NOTICE_KEY] = null },
                focusPageId = focusPage,
                onFocusShown = { entry.savedStateHandle[SCAN_FOCUS_KEY] = null },
                onClosed = { navController.toLibraryLeavingScan(libraryAnchor) },
                // The finished export's result replaces the editor, whose pages went into the book.
                onExported = {
                  navController.navigate("scan/$sessionId/export") {
                    popUpTo(entry.destination.id) { inclusive = true }
                  }
                },
              )
            }
            // The export keeps running in the app when this screen is left or rotated. The
            // finished book opens above the library, however the scan was reached (library, home
            // or the unfinished scans), so Back from the reader returns there and never to the
            // finished scan.
            composable("scan/{sessionId}/export") { entry ->
              val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
              ExportSheet(
                sessionId = sessionId,
                onBack = { navController.popBackStack() },
                onReview = { navController.navigate("scan/$sessionId/review") },
                onOpenBook = { bookId ->
                  navController.toLibraryLeavingScan(libraryAnchor)
                  navController.navigate("reader/$bookId")
                },
                // The session went into the library: its editor has no pages left to go back to.
                onFinished = { navController.toLibraryLeavingScan(libraryAnchor) },
              )
            }
            // Handwriting review of a session's recognized pages, from "page" (0-based).
            composable(
              "scan/{sessionId}/review?${ReviewViewModel.KEY_PAGE}={${ReviewViewModel.KEY_PAGE}}",
              arguments =
                listOf(
                  navArgument(ReviewViewModel.KEY_PAGE) {
                    type = NavType.IntType
                    defaultValue = 0
                  },
                ),
            ) { entry ->
              val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
              ReviewScreen(
                sessionId = sessionId,
                startPage = entry.arguments?.getInt(ReviewViewModel.KEY_PAGE) ?: 0,
                onBack = { navController.popBackStack() },
                onOpenLanguageManager = { navController.navigate("language_manager") },
              )
            }
            composable("scan/{sessionId}/pages/{pageId}") { entry ->
              val sessionId = entry.arguments?.getString("sessionId") ?: return@composable
              val pageId = entry.arguments?.getString("pageId") ?: return@composable
              PagePreviewScreen(sessionId = sessionId, pageId = pageId, onBack = { navController.popBackStack() })
            }
            composable("reader/{bookId}") { entry ->
              val bookId = entry.arguments?.getString("bookId") ?: return@composable
              val readerCatalog by viewModel.languageStateManager.catalog.collectAsState()
              val app = context.applicationContext as dev.davidv.translator.TranslatorApplication
              ReaderScreen(
                viewModel = androidx.lifecycle.viewmodel.compose.viewModel<ReaderViewModel>(factory = ReaderViewModel.factory(bookId)),
                onBack = { navController.popBackStack() },
                onOpenLanguageManager = { navController.navigate("language_manager") },
                pageLines = app.bookText::pageLines,
                languages = readerCatalog.languageList,
                onStopReading = app::releaseBookOcrWhenIdle,
                narration = rememberReaderNarration(),
                onReview = { sessionId, page -> navController.navigate("scan/$sessionId/review?${ReviewViewModel.KEY_PAGE}=$page") },
                onRemoveFromLibrary = {
                  scope.launch {
                    app.library.delete(bookId)
                    // Back may already have left the reader while the delete ran.
                    if (navController.currentBackStackEntry?.id == entry.id &&
                      !navController.popBackStack(libraryAnchor, inclusive = false)
                    ) {
                      navController.popBackStack()
                    }
                  }
                },
              )
            }
            composable("live_camera") {
              val liveSelection = selection
              val liveCatalog by viewModel.languageStateManager.catalog.collectAsState()
              if (liveSelection is MainSelection.Ready) {
                val currentFrom = liveSelection.source
                val currentTo = liveSelection.target
                LiveCameraScreen(
                  from = currentFrom,
                  to = currentTo,
                  isAutoSource = isAutoSource,
                  canSwap = viewModel.languageStateManager.canSwapLanguages(currentFrom, currentTo),
                  languageState = languageState,
                  languageMetadata = languageMetadata,
                  onMessage = viewModel::handleMessage,
                  showAutoOption = !settings.disableCLD,
                  liveOverlayDefaultEnabled = settings.liveCameraOverlayEnabled,
                  catalog = liveCatalog,
                  // Opened from the launcher shortcut the camera is the root, so leaving it exits the
                  // app and a capture has to bring main up in its place.
                  onClose = {
                    if (!navController.popBackStack("main", inclusive = false)) onClose()
                  },
                  onImageReady = { uri, cameraCapture ->
                    if (cameraCapture) viewModel.setCapturedImage(uri) else viewModel.setSharedImageUri(uri)
                    if (!navController.popBackStack("main", inclusive = false)) {
                      navController.navigate("main") {
                        popUpTo("live_camera") { inclusive = true }
                      }
                    }
                  },
                )
              }
            }
          }
        }
      }
    }
  }
}

/** The first screen of [TranslatorApp]: the library-first home, the translator or the live camera. */
enum class StartScreen {
  Home,
  Main,
  LiveCamera,
}

/** Catalog code of the Turkish pack the home screen offers while no pair is installed. */
private const val TURKISH_CODE = "tr"

/** Route of the page editor; the scanner returns to it when it is the screen below. */
private const val SCAN_PAGES_ROUTE = "scan/{sessionId}/pages"

/** Key under which a scanner opened for one task leaves a message for the page editor. */
private const val SCAN_NOTICE_KEY = "scanNotice"

/** Key under which the scanner names the page the page editor selects when it opens or comes back. */
private const val SCAN_FOCUS_KEY = "scanFocusPage"

/**
 * Leaves the scan screens for the library [anchor] (see libraryAnchorRoute): back to its entry
 * when the scan was opened from it, else the anchor placed directly on the start screen, so Back
 * from it never returns to a finished scan.
 */
private fun NavHostController.toLibraryLeavingScan(anchor: String) {
  if (popBackStack(anchor, inclusive = false)) return
  navigate(anchor) {
    popUpTo(graph.findStartDestination().id)
    launchSingleTop = true
  }
}
