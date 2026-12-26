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

package dev.davidv.translator

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import dev.davidv.translator.browser.BrowserActivity
import dev.davidv.translator.library.home.startScreenForLaunch
import dev.davidv.translator.library.isNonPdfBookUri
import dev.davidv.translator.library.isPdfUri
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.TranslatorViewModelFactory
import dev.davidv.translator.ui.components.NotificationPermissionPrompt
import dev.davidv.translator.ui.screens.TranslatorApp
import dev.davidv.translator.ui.theme.TranslatorTheme

/** The launch-intent input [MainActivity.onCreate] delivers to the view model. */
internal enum class LaunchDelivery { ALL, SHARES, NONE }

class MainActivity : ComponentActivity() {
  companion object {
    const val EXTRA_OPEN_LANGUAGE_MANAGER = "dev.davidv.translator.OPEN_LANGUAGE_MANAGER"

    // Sent by the narration notification: the id of the narrated book, whose reader opens.
    const val EXTRA_OPEN_BOOK = "dev.aliemree.okumahane.OPEN_BOOK"

    /** Data that makes the notification's intent for [bookId] distinct from any other book's. */
    fun bookUri(bookId: String): Uri =
      Uri
        .Builder()
        .scheme("okumahane")
        .authority("book")
        .appendPath(bookId)
        .build()

    /**
     * The book whose reader [intent] asks to open, or null. A launch from recents replays the
     * task's first intent, which must not open the book again.
     */
    fun bookToOpen(intent: Intent?): String? {
      if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
      return intent.getStringExtra(EXTRA_OPEN_BOOK)
    }

    // Sent by the launcher's "Camera" shortcut (res/xml/shortcuts.xml).
    const val ACTION_OPEN_LIVE_CAMERA = "dev.davidv.translator.OPEN_LIVE_CAMERA"

    // Saved state: a share was still waiting for the user when the activity was stopped.
    private const val STATE_SHARE_WAITING = "dev.aliemree.okumahane.SHARE_WAITING"

    /**
     * Which launch-intent input [onCreate] hands to the view model. A first create delivers all of
     * it. A view model that already has it (configuration change) gets nothing. A new view model
     * behind saved state (the process was killed) gets the shares again only if one was still
     * waiting for the user; opening a book or importing a viewed PDF already happened.
     */
    internal fun launchDelivery(
      firstCreate: Boolean,
      shareWaitingWhenSaved: Boolean,
      viewModelHasLaunchInput: Boolean,
    ): LaunchDelivery =
      when {
        firstCreate -> LaunchDelivery.ALL
        !viewModelHasLaunchInput && shareWaitingWhenSaved -> LaunchDelivery.SHARES
        else -> LaunchDelivery.NONE
      }
  }

  // Identity in production; only the UI-export test flips UiExportRecorder.active to record which
  // R.string each rendered label resolved from.
  override fun attachBaseContext(newBase: Context) {
    super.attachBaseContext(UiExportRecorder.wrap(newBase))
  }

  private var textToTranslate: String = ""
  private var launchMode: LaunchMode = LaunchMode.Normal
  private var sharedImageUri: Uri? = null
  private var sharedDocumentUri: Uri? = null
  private var viewedPdfUri: Uri? = null
  private var sharedPdfUri: Uri? = null
  private var sharedNonPdfBookUri: Uri? = null
  private var openLanguageManager: Boolean = false
  private var bookToOpen: String? = null
  private lateinit var viewModel: TranslatorViewModel

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    handleIntent(intent)
    if (isFinishing) return

    val app = application as TranslatorApplication

    viewModel =
      ViewModelProvider(
        this,
        TranslatorViewModelFactory(
          appContext = applicationContext,
          translationCoordinator = app.translationCoordinator,
          settingsManager = app.settingsManager,
          filePathManager = app.filePathManager,
          catalogRepository = app.catalogRepository,
          languageMetadataManager = app.languageMetadataManager,
          initialText = textToTranslate,
          initialLaunchMode = launchMode,
          entry = mainActivityEntry(intent?.action, sharedImage = sharedImageUri != null),
        ),
      )[TranslatorViewModel::class.java]

    // Deliver any shared input now that the ViewModel exists. A recreated activity (rotation, the
    // camera's portrait lock) sees its launch intent again, but the crop, the import or the
    // pending choice already happened in the view model that survived. After the process was
    // killed, a share the user had not acted on yet reaches the new view model again.
    val delivery =
      launchDelivery(
        firstCreate = savedInstanceState == null,
        shareWaitingWhenSaved = savedInstanceState?.getBoolean(STATE_SHARE_WAITING) == true,
        viewModelHasLaunchInput = viewModel.launchInputDelivered,
      )
    if (delivery != LaunchDelivery.NONE) {
      sharedImageUri?.let { viewModel.setSharedImageUri(it) }
      sharedDocumentUri?.let { viewModel.documents.importShared(it) }
      sharedPdfUri?.let { viewModel.offerSharedPdf(it) }
      sharedNonPdfBookUri?.let { viewModel.offerSharedNonPdfBook(it) }
    }
    if (delivery == LaunchDelivery.ALL) {
      viewedPdfUri?.let { viewModel.importAndOpen(it) }
      bookToOpen?.let { viewModel.openBook(it) }
    }
    // Decided before the launch input is cleared: a share to translate opens the translator.
    val translatorInput = textToTranslate.isNotEmpty() || sharedImageUri != null || sharedDocumentUri != null
    viewModel.markLaunchInputDelivered()
    sharedImageUri = null
    sharedDocumentUri = null
    viewedPdfUri = null
    sharedPdfUri = null
    sharedNonPdfBookUri = null
    bookToOpen = null
    if (openLanguageManager) {
      viewModel.requestLanguageManager()
      openLanguageManager = false
    }
    // Launchers start static shortcuts with NEW_TASK | CLEAR_TASK, so the shortcut always arrives
    // here and never through onNewIntent.
    val startScreen = startScreenForLaunch(intent?.action, translatorInput)

    setContent {
      TranslatorTheme {
        MigrationGate(
          catalogRepository = app.catalogRepository,
        ) {
          TranslatorApp(
            viewModel = viewModel,
            startScreen = startScreen,
            onClose = { finish() },
          )
          NotificationPermissionPrompt(app.downloadManager.state, app.settingsManager.settings)
        }
      }
    }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    if (::viewModel.isInitialized) outState.putBoolean(STATE_SHARE_WAITING, viewModel.shareWaiting())
  }

  override fun onDestroy() {
    super.onDestroy()
    Log.i("MainActivity", "cleaning up")
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    handleIntent(intent)
    // Warm start (activity already created): deliver straight to the ViewModel,
    // since onCreate's one-shot delivery has already run.
    if (::viewModel.isInitialized) {
      sharedImageUri?.let {
        viewModel.setSharedImageUri(it)
        viewModel.requestTranslator()
        sharedImageUri = null
      }
      sharedDocumentUri?.let {
        viewModel.documents.importShared(it)
        viewModel.requestTranslator()
        sharedDocumentUri = null
      }
      viewedPdfUri?.let {
        viewModel.importAndOpen(it)
        viewedPdfUri = null
      }
      sharedPdfUri?.let {
        viewModel.offerSharedPdf(it)
        sharedPdfUri = null
      }
      sharedNonPdfBookUri?.let {
        viewModel.offerSharedNonPdfBook(it)
        sharedNonPdfBookUri = null
      }
      bookToOpen?.let {
        viewModel.openBook(it)
        bookToOpen = null
      }
      if (openLanguageManager) {
        viewModel.requestLanguageManager()
        openLanguageManager = false
      }
    }
  }

  private fun handleIntent(intent: Intent?) {
    // Action and type only: the data URI and extras can name the user's files.
    val action = intent?.action
    val mimeType = intent?.type
    Log.d("MainActivity", "Got intent action=$action type=$mimeType")
    openLanguageManager = intent?.getBooleanExtra(EXTRA_OPEN_LANGUAGE_MANAGER, false) == true
    bookToOpen = bookToOpen(intent)
    // Consumed once: a later recreation from this intent does not open the book again.
    intent?.removeExtra(EXTRA_OPEN_BOOK)
    when (intent?.action) {
      Intent.ACTION_SEND -> {
        when (val payload = parseSendIntent(intent)) {
          is SharedText.Plain -> textToTranslate = payload.text
          is SharedText.WebUrl -> openUrl(payload.url)
          SharedText.UnsupportedDocumentUrl ->
            Toast.makeText(this, getString(R.string.doc_url_unsupported), Toast.LENGTH_LONG).show()
          is SharedPayload.Stream -> {
            // EXTRA_STREAM carries both shared images (→ crop) and shared documents
            // (→ the document drawer); route by MIME so a pdf/odt/txt/epub doesn't
            // get sent to the image cropper.
            // A PDF can be read in the library or translated, so the user chooses. An EPUB or
            // ODT cannot be read in the library; a dialog says so and offers translation.
            if (isImageUri(this, payload.uri)) {
              sharedImageUri = payload.uri
            } else if (isPdfUri(this, payload.uri, intent.type)) {
              sharedPdfUri = payload.uri
            } else if (isNonPdfBookUri(this, payload.uri, intent.type)) {
              sharedNonPdfBookUri = payload.uri
            } else {
              sharedDocumentUri = payload.uri
            }
            textToTranslate = ""
          }
          SharedPayload.Empty -> Log.w("MainActivity", "ACTION_SEND carried neither text nor a stream")
        }
      }
      Intent.ACTION_VIEW -> {
        // "Open with" on a local PDF reads it as a book; web URLs keep the browser flow below.
        val data = intent.data
        if (data?.scheme == ContentResolver.SCHEME_CONTENT && isPdfUri(this, data, intent.type)) {
          viewedPdfUri = data
          return
        }
        val url = intent.data?.toString()
        if (!url.isNullOrBlank() && isWebUrl(url)) {
          if (isSupportedDocumentUrl(url)) {
            Toast.makeText(this, getString(R.string.doc_url_unsupported), Toast.LENGTH_LONG).show()
          } else {
            openUrl(url)
            return
          }
        }
      }
    }
  }

  private fun openUrl(url: String) {
    val browserIntent =
      Intent(this, BrowserActivity::class.java).apply {
        putExtra(BrowserActivity.EXTRA_URL, url)
      }
    startActivity(browserIntent)
    finish()
  }
}

internal fun isWebUrl(text: String): Boolean {
  val trimmed = text.trim()
  if (trimmed.contains(Regex("\\s"))) return false
  return trimmed.startsWith("http://") || trimmed.startsWith("https://")
}

private val SUPPORTED_DOCUMENT_URL_EXTENSIONS =
  setOf(
    "pdf", "odt", "epub", "srt",
    "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "tiff", "tif", "avif",
  )

internal fun isSupportedDocumentUrl(url: String): Boolean {
  val path =
    try {
      java.net.URI(url).path ?: return false
    } catch (_: Exception) {
      return false
    }
  val lastSlash = path.lastIndexOf('/')
  val lastSegment = if (lastSlash >= 0) path.substring(lastSlash + 1) else path
  val lastDot = lastSegment.lastIndexOf('.')
  if (lastDot <= 0) return false
  val ext = lastSegment.substring(lastDot + 1).lowercase()
  return ext in SUPPORTED_DOCUMENT_URL_EXTENSIONS
}
