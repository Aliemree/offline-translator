package dev.davidv.translator.errors

import android.content.Context
import androidx.annotation.StringRes
import dev.davidv.translator.PackArchiveException
import dev.davidv.translator.PackDigestMismatchException
import dev.davidv.translator.R
import dev.davidv.translator.isSecureConnectionFailure
import dev.davidv.translator.library.ImportResult
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** What the reader can do about a [UserError]; [label] is the button text. */
enum class ErrorAction(
  @StringRes val label: Int,
) {
  CLOSE(R.string.error_action_close),
  REMOVE_FROM_LIBRARY(R.string.error_action_remove_from_library),
  OPEN_STORAGE(R.string.error_action_open_storage),
  DOWNLOAD(R.string.error_action_download),
  RETRY(R.string.error_action_retry),
  OPEN_SETTINGS(R.string.error_action_open_settings),
  STAY_ON_PAGE(R.string.error_action_stay_on_page),
}

/**
 * The errors the reader sees, each with one short Turkish message that names the fix and at least
 * one action. The OkumaHane screens show these messages instead of exception text, so their
 * messages never repeat a file name, a URI or a library's wording. The first action is the
 * suggested one.
 */
enum class UserError(
  @StringRes val message: Int,
  val actions: List<ErrorAction>,
) {
  BROKEN_PDF(R.string.library_error_unreadable, listOf(ErrorAction.CLOSE, ErrorAction.REMOVE_FROM_LIBRARY)),

  /** A library book whose stored file is gone or no longer opens. */
  BOOK_FILE_MISSING(R.string.error_book_file_missing, listOf(ErrorAction.CLOSE, ErrorAction.REMOVE_FROM_LIBRARY)),

  /** A file that opens only with its password, closed without one. */
  PASSWORD_PDF(R.string.library_error_password, listOf(ErrorAction.CLOSE)),

  /** The password typed for a protected file does not open it. */
  WRONG_PASSWORD(R.string.password_wrong, listOf(ErrorAction.CLOSE)),
  DISK_FULL(R.string.library_error_storage, listOf(ErrorAction.OPEN_STORAGE, ErrorAction.CLOSE)),

  /** Takes the pack size as its one format argument. */
  PACK_MISSING(R.string.error_pack_missing, listOf(ErrorAction.DOWNLOAD, ErrorAction.CLOSE)),
  DOWNLOAD_FAILED(R.string.error_download_failed, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),
  DOWNLOAD_NO_NETWORK(R.string.error_download_no_network, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),
  DOWNLOAD_SECURE_CONNECTION(R.string.error_download_secure_connection, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),
  DOWNLOAD_SERVER(R.string.error_download_server, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),

  /** A download that failed for a reason the network does not explain, such as a local write. */
  DOWNLOAD_NOT_INSTALLED(R.string.error_download_not_installed, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),

  /** A downloaded file that is not a pack, such as the language list, could not be read. */
  DOWNLOAD_NOT_READ(R.string.error_download_not_read, listOf(ErrorAction.RETRY, ErrorAction.CLOSE)),
  CAMERA_DENIED(R.string.error_camera_denied, listOf(ErrorAction.OPEN_SETTINGS, ErrorAction.CLOSE)),
  PAGE_HEAVY(R.string.error_page_heavy, listOf(ErrorAction.STAY_ON_PAGE)),
  OCR_UNREADABLE(R.string.error_ocr_unreadable, listOf(ErrorAction.STAY_ON_PAGE)),
  PACK_DIGEST_MISMATCH(R.string.error_pack_digest_mismatch, listOf(ErrorAction.RETRY)),
  CRASH_LOOP_BOOK(R.string.crash_loop_book, listOf(ErrorAction.CLOSE, ErrorAction.REMOVE_FROM_LIBRARY)),
  NOT_PDF(R.string.library_error_not_pdf, listOf(ErrorAction.CLOSE)),
  BOOK_TOO_LARGE(R.string.library_error_too_large, listOf(ErrorAction.CLOSE)),
  BOOK_MANY_PAGES(R.string.library_warn_many_pages, listOf(ErrorAction.CLOSE)),
  IMPORT_FAILED(R.string.library_error_failed, listOf(ErrorAction.CLOSE)),

  /** Text reading or OCR is held by calls that never returned; only a new process frees them. */
  ENGINE_STUCK(R.string.error_engine_stuck, listOf(ErrorAction.CLOSE)),
}

/** The catalog error that explains this import result, or null when the import went well. */
fun ImportResult.toUserError(): UserError? =
  when (this) {
    is ImportResult.Imported -> if (manyPages) UserError.BOOK_MANY_PAGES else null
    is ImportResult.AlreadyInLibrary -> null
    ImportResult.NotPdf -> UserError.NOT_PDF
    ImportResult.PasswordProtected -> UserError.PASSWORD_PDF
    ImportResult.WrongPassword -> UserError.WRONG_PASSWORD
    ImportResult.Unreadable -> UserError.BROKEN_PDF
    ImportResult.InsufficientStorage -> UserError.DISK_FULL
    ImportResult.TooLarge -> UserError.BOOK_TOO_LARGE
    is ImportResult.Failed -> UserError.IMPORT_FAILED
  }

/**
 * The catalog error for a failed pack or catalog download. The cause chain decides: a damaged
 * file, a secure connection that could not be set up (a wrong device date, a Wi-Fi network that
 * intercepts traffic), a full disk, a missing network, and a server that refused the request each
 * have their own fix. Any other network failure is the general download failure, which asks to
 * check the connection. A failure with no network cause, including a downloaded archive that does
 * not unpack ([PackArchiveException]), gets [localFailure], which gives no network advice.
 */
fun downloadErrorOf(
  error: Throwable,
  localFailure: UserError = UserError.DOWNLOAD_NOT_INSTALLED,
): UserError {
  val chain = generateSequence(error) { it.cause.takeIf { cause -> cause !== it } }.take(MAX_CAUSE_DEPTH).toList()
  return when {
    chain.any { it is PackDigestMismatchException } -> UserError.PACK_DIGEST_MISMATCH
    isSecureConnectionFailure(error) -> UserError.DOWNLOAD_SECURE_CONNECTION
    chain.any(::isOutOfSpace) -> UserError.DISK_FULL
    chain.any { it is PackArchiveException } -> localFailure
    chain.any { it is UnknownHostException || it is ConnectException || it is NoRouteToHostException } ->
      UserError.DOWNLOAD_NO_NETWORK
    chain.any { it is SocketTimeoutException || it is SocketException || it is SSLException } -> UserError.DOWNLOAD_NO_NETWORK
    chain.any(::isServerRefusal) -> UserError.DOWNLOAD_SERVER
    chain.any(::isNetworkFailure) -> UserError.DOWNLOAD_FAILED
    else -> localFailure
  }
}

/**
 * "[what]. <fix>": the failed download named by [what] and the catalog message for [error], with
 * [localFailure] as in [downloadErrorOf]. The exception's own text never reaches the reader; it
 * stays in the log.
 */
fun downloadFailureText(
  context: Context,
  what: String,
  error: Throwable,
  localFailure: UserError = UserError.DOWNLOAD_NOT_INSTALLED,
): String = context.getString(R.string.download_failed_with_reason, what, context.getString(downloadErrorOf(error, localFailure).message))

// The platform reports a full disk as ErrnoException ENOSPC, usually wrapped in an IOException
// whose message repeats it; the message is the one form both carry.
private fun isOutOfSpace(error: Throwable): Boolean = error.message?.let { "ENOSPC" in it || "No space left" in it } == true

// HttpURLConnection reports 404 and 410 as a FileNotFoundException whose message is the URL, and
// every other error status in an IOException that names the response code. A file stream's
// FileNotFoundException names a local path instead and is a local failure.
private fun isServerRefusal(error: Throwable): Boolean =
  when (error) {
    is FileNotFoundException -> error.message?.let { URL_PREFIXES.any(it::startsWith) } == true
    is IOException -> error.message?.startsWith(HTTP_STATUS_PREFIX) == true
    else -> false
  }

// A stream that ended early or stopped, or any failure of the platform's network classes.
private fun isNetworkFailure(error: Throwable): Boolean =
  error is EOFException ||
    error is InterruptedIOException ||
    NETWORK_PACKAGES.any { error.javaClass.name.startsWith(it) }

private val URL_PREFIXES = listOf("http://", "https://")
private val NETWORK_PACKAGES = listOf("java.net.", "javax.net.")

private const val HTTP_STATUS_PREFIX = "Server returned HTTP response code"
private const val MAX_CAUSE_DEPTH = 8
