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

package dev.davidv.translator.ui

import android.content.Context
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.FileEvent
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.LaunchMode
import dev.davidv.translator.R
import dev.davidv.translator.SettingsManager
import dev.davidv.translator.TranslationCoordinator
import dev.davidv.translator.TranslationEntry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.TranslatorMessage
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.ui.ImportPasswordRequest
import dev.davidv.translator.library.ui.messageFor
import dev.davidv.translator.ui.components.IncomingImage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

class TranslatorViewModel(
  appContext: Context,
  translationCoordinator: TranslationCoordinator,
  val settingsManager: SettingsManager,
  filePathManager: FilePathManager,
  catalogRepository: CatalogRepository,
  val languageMetadataManager: LanguageMetadataManager,
  initialText: String,
  initialLaunchMode: LaunchMode,
  entry: TranslationEntry = TranslationEntry.MAIN,
) : ViewModel() {
  private val applicationContext = appContext.applicationContext
  val languageStateManager = LanguageStateManager(viewModelScope, catalogRepository)

  private val eventSink = UiEvents(viewModelScope)
  val uiEvents: SharedFlow<UiEvent> = eventSink.flow

  val translation =
    TranslationSession(
      scope = viewModelScope,
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      settingsManager = settingsManager,
      languageStateManager = languageStateManager,
      languageMetadataManager = languageMetadataManager,
      uiEvents = eventSink,
      initialText = initialText,
      entry = entry,
    )

  val dictionary = DictionarySession(languageStateManager.catalog, eventSink, appContext)

  val documents =
    DocumentSession(
      scope = viewModelScope,
      appContext = appContext,
      filePathManager = filePathManager,
      onStarted = translation::showDocument,
      onCancelled = translation::leaveDocument,
    )

  val speech =
    SpeechController(
      scope = viewModelScope,
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      uiEvents = eventSink,
      selection = translation.selection,
      catalog = languageStateManager.catalog,
    )

  private val _currentLaunchMode = MutableStateFlow(initialLaunchMode)
  val currentLaunchMode: StateFlow<LaunchMode> = _currentLaunchMode.asStateFlow()

  private val _modalVisible = MutableStateFlow(true)
  val modalVisible: StateFlow<Boolean> = _modalVisible.asStateFlow()

  // Each image reaches the crop once, also when it arrives before the translator screen listens;
  // returning to the screen later must not crop the same, possibly deleted, image again.
  private val _pendingSharedImage = Channel<IncomingImage>(Channel.BUFFERED)

  // Shared images sent but not yet taken by a crop. A process killed in between loses the channel,
  // so the activity hands the launch share in again while this is above zero.
  private val sharedImagesWaiting = AtomicInteger(0)
  val pendingSharedImage: Flow<IncomingImage> =
    _pendingSharedImage.receiveAsFlow().onEach { if (!it.cameraCapture) sharedImagesWaiting.decrementAndGet() }

  /** True once the activity has handed this view model its launch input; false in a new one. */
  var launchInputDelivered: Boolean = false
    private set

  fun markLaunchInputDelivered() {
    launchInputDelivered = true
  }

  /**
   * True while a share still waits for the user: an image no crop has taken, a document whose
   * translation sheet is open or still being copied, or a PDF whose read-or-translate choice is open.
   */
  fun shareWaiting(): Boolean =
    sharedImagesWaiting.get() > 0 ||
      documents.shareWaiting() ||
      _pendingSharedPdf.value != null ||
      _pendingSharedNonPdfBook.value != null ||
      _passwordImport.value != null

  // Deep link from the system TTS settings ("install voice data"). Conflated so a
  // request raised before the UI is listening is still delivered, exactly once.
  private val _languageManagerRequests = Channel<Unit>(Channel.CONFLATED)
  val languageManagerRequests: Flow<Unit> = _languageManagerRequests.receiveAsFlow()

  // Shares that arrive while another screen is shown ask for the translator, so the shared image
  // or file is not left waiting behind the home screen, the library or the reader.
  private val _translatorRequests = Channel<Unit>(Channel.CONFLATED)
  val translatorRequests: Flow<Unit> = _translatorRequests.receiveAsFlow()

  fun requestTranslator() {
    _translatorRequests.trySend(Unit)
  }

  // Book ids to open in the reader. Buffered so an import that finishes before the UI is
  // listening still opens its book, exactly once.
  private val _openBookRequests = Channel<String>(Channel.BUFFERED)
  val openBookRequests: Flow<String> = _openBookRequests.receiveAsFlow()

  // A shared PDF waiting for the read-or-translate choice. It lives only as long as this
  // activity's view model, which is also as long as the sender's read grant on the URI lasts.
  private val _pendingSharedPdf = MutableStateFlow<Uri?>(null)
  val pendingSharedPdf: StateFlow<Uri?> = _pendingSharedPdf.asStateFlow()

  // A PDF opened from another app that waits for its password; the password itself is not kept.
  private val _passwordImport = MutableStateFlow<ImportPasswordRequest?>(null)
  val passwordImport: StateFlow<ImportPasswordRequest?> = _passwordImport.asStateFlow()

  // A shared EPUB or ODT waiting for the reader to choose translation or nothing.
  private val _pendingSharedNonPdfBook = MutableStateFlow<Uri?>(null)
  val pendingSharedNonPdfBook: StateFlow<Uri?> = _pendingSharedNonPdfBook.asStateFlow()

  init {
    viewModelScope.launch {
      languageStateManager.fileEvents.collect { event ->
        when (event) {
          is FileEvent.Error -> {
            eventSink.send(UiEvent.ShowToast(event.message))
            Log.w("TranslatorViewModel", "Error event: ${event.message}")
          }
        }
      }
    }
  }

  fun handleMessage(message: TranslatorMessage) {
    if (message !is TranslatorMessage.TextInput) {
      // Type name only: the message fields carry paths, file names, URIs and reading text.
      Log.d("HandleMessage", "Handle: ${message::class.simpleName}")
    }

    when (message) {
      is TranslatorMessage.PairMessage -> translation.handle(message)
      TranslatorMessage.ClearInput -> translation.clearInput()
      TranslatorMessage.ShareTranslatedImage -> translation.shareImage()
      is TranslatorMessage.SetDocumentPath ->
        documents.offer(message.path, message.displayName, message.sizeBytes, message.deleteAfterLoad)
      is TranslatorMessage.DictionaryLookup -> dictionary.lookup(message.str, message.language)
      TranslatorMessage.PopDictionary -> dictionary.pop()
      TranslatorMessage.ClearDictionaryStack -> dictionary.clear()
      is TranslatorMessage.ChangeLaunchMode -> {
        _currentLaunchMode.value = message.newLaunchMode
        _modalVisible.value = message.newLaunchMode == LaunchMode.Normal
        Log.d("ChangeLaunchMode", "Changed launch mode to: ${message.newLaunchMode}")
      }
    }
  }

  /** An image from another app or the gallery; it belongs to its sender and is never deleted. */
  fun setSharedImageUri(uri: Uri) {
    if (_pendingSharedImage.trySend(IncomingImage(uri, cameraCapture = false)).isSuccess) sharedImagesWaiting.incrementAndGet()
  }

  /** A photo the live camera just saved in the scratch directory; it is deleted once its crop ends. */
  fun setCapturedImage(uri: Uri) {
    _pendingSharedImage.trySend(IncomingImage(uri, cameraCapture = true))
  }

  fun requestLanguageManager() {
    _languageManagerRequests.trySend(Unit)
  }

  /**
   * Copies the PDF at [uri] into the library and opens it. A book already in the library opens
   * at its saved position; a file that needs a password asks for it ([passwordImport]); every
   * other failure is explained in a toast and opens nothing.
   */
  fun importAndOpen(uri: Uri) {
    viewModelScope.launch { importAndOpen(uri, password = null) }
  }

  /** Adds the file of [passwordImport] with [password]; a wrong password asks again. A blank one is not tried. */
  fun submitImportPassword(password: String) {
    val request = _passwordImport.value ?: return
    if (request.checking || password.isEmpty()) return
    _passwordImport.value = request.copy(wrongPassword = false, checking = true)
    viewModelScope.launch { importAndOpen(request.uri, password) }
  }

  /** Ends the password request; the file is not added. */
  fun cancelImportPassword() {
    if (_passwordImport.value?.checking != true) _passwordImport.value = null
  }

  private suspend fun importAndOpen(
    uri: Uri,
    password: String?,
  ) {
    val library = (applicationContext as TranslatorApplication).library
    val result = library.importUri(applicationContext, uri, applicationContext.getString(R.string.library_untitled), password)
    when (result) {
      ImportResult.PasswordProtected -> {
        _passwordImport.value = ImportPasswordRequest(uri)
        return
      }
      ImportResult.WrongPassword -> {
        _passwordImport.value = ImportPasswordRequest(uri, wrongPassword = true)
        return
      }
      else -> _passwordImport.value = null
    }
    // The URI names the user's folder and file, and an exception message may repeat it; only the cause type is logged.
    if (result is ImportResult.Failed) Log.w("TranslatorViewModel", "PDF import failed: ${result.cause.javaClass.simpleName}")
    messageFor(result)?.let { Toast.makeText(applicationContext, applicationContext.getString(it), Toast.LENGTH_LONG).show() }
    when (result) {
      is ImportResult.Imported -> _openBookRequests.send(result.bookId)
      is ImportResult.AlreadyInLibrary -> _openBookRequests.send(result.bookId)
      else -> Unit
    }
  }

  /** Opens the reader of [bookId], a book already in the library. */
  fun openBook(bookId: String) {
    _openBookRequests.trySend(bookId)
  }

  fun offerSharedPdf(uri: Uri) {
    _pendingSharedPdf.value = uri
  }

  /** Reads the pending shared PDF from the library or hands it to the document translation flow. */
  fun chooseSharedPdfAction(addToLibrary: Boolean) {
    val uri = _pendingSharedPdf.getAndUpdate { null } ?: return
    if (addToLibrary) importAndOpen(uri) else documents.importShared(uri)
  }

  fun dismissSharedPdf() {
    _pendingSharedPdf.value = null
  }

  fun offerSharedNonPdfBook(uri: Uri) {
    _pendingSharedNonPdfBook.value = uri
  }

  /** Hands the pending EPUB or ODT to the document translation flow, on the translator screen. */
  fun translateSharedNonPdfBook() {
    val uri = _pendingSharedNonPdfBook.getAndUpdate { null } ?: return
    documents.importShared(uri)
    requestTranslator()
  }

  fun dismissSharedNonPdfBook() {
    _pendingSharedNonPdfBook.value = null
  }

  fun setModalVisible(visible: Boolean) {
    _modalVisible.value = visible
  }

  override fun onCleared() {
    super.onCleared()
    speech.release()
    translation.release()
  }
}

class TranslatorViewModelFactory(
  private val appContext: Context,
  private val translationCoordinator: TranslationCoordinator,
  private val settingsManager: SettingsManager,
  private val filePathManager: FilePathManager,
  private val catalogRepository: CatalogRepository,
  private val languageMetadataManager: LanguageMetadataManager,
  private val initialText: String,
  private val initialLaunchMode: LaunchMode,
  private val entry: TranslationEntry = TranslationEntry.MAIN,
) : ViewModelProvider.Factory {
  @Suppress("UNCHECKED_CAST")
  override fun <T : ViewModel> create(modelClass: Class<T>): T =
    TranslatorViewModel(
      appContext = appContext,
      translationCoordinator = translationCoordinator,
      settingsManager = settingsManager,
      filePathManager = filePathManager,
      catalogRepository = catalogRepository,
      languageMetadataManager = languageMetadataManager,
      initialText = initialText,
      initialLaunchMode = initialLaunchMode,
      entry = entry,
    ) as T
}
