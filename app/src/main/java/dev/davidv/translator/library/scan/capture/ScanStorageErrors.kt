package dev.davidv.translator.library.scan.capture

import android.util.Log
import dev.davidv.translator.library.scan.session.isNoSpace
import kotlinx.coroutines.CancellationException

private const val TAG = "ScanStorage"

/** What the user is told about a failed storage or database write: low space when storage is full. */
internal fun storageFailureMessage(error: Throwable): CaptureMessage =
  if (error.isNoSpace()) CaptureMessage.NO_SPACE else CaptureMessage.WRITE_FAILED

/**
 * Runs a storage or database [block] for the scanner screens and returns null when it succeeds, or
 * the message to show when it fails, so a full disk or a broken database never ends the app. Only
 * the error's class is logged; its message may hold file names. Cancellation passes through.
 */
internal suspend fun storageAction(block: suspend () -> Unit): CaptureMessage? =
  try {
    block()
    null
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w(TAG, "Scan storage failed: ${e.javaClass.simpleName}")
    storageFailureMessage(e)
  }
