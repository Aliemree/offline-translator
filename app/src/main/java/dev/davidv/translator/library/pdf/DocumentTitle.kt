package dev.davidv.translator.library.pdf

import android.util.Log
import java.io.File

private const val TAG = "DocumentTitle"

/**
 * Title from the PDF information dictionary, read by the native PDF library. Returns null when
 * the file has no title or the library cannot read it; a missing title never fails an import.
 */
fun nativeDocumentTitle(file: File): String? =
  try {
    uniffi.bindings.bookMetadata(file.absolutePath).title
  } catch (e: Exception) {
    Log.w(TAG, "No document title for ${file.name}", e)
    null
  } catch (e: UnsatisfiedLinkError) {
    Log.w(TAG, "Native PDF library unavailable", e)
    null
  }
