package dev.davidv.translator.library

import android.content.Context
import android.net.Uri
import android.util.Log
import dev.davidv.translator.displayNameForUri
import java.util.Locale

private const val PDF_MIME_TYPE = "application/pdf"
private const val OCTET_STREAM_MIME_TYPE = "application/octet-stream"
private val NON_PDF_BOOK_TYPES = setOf("application/epub+zip", "application/vnd.oasis.opendocument.text")
private val NON_PDF_BOOK_SUFFIXES = listOf(".epub", ".odt")

/**
 * True when an incoming document is a PDF.
 *
 * A PDF type from the intent or from the provider decides. Some file managers send PDFs untyped
 * or as application/octet-stream, so only when every known type is missing or octet-stream does a
 * ".pdf" display name decide; any other declared type is never overridden by the name.
 */
internal fun looksLikePdf(
  declaredType: String?,
  providerType: String?,
  displayName: () -> String?,
): Boolean {
  val types = listOfNotNull(declaredType, providerType).map { it.lowercase(Locale.ROOT) }
  if (PDF_MIME_TYPE in types) return true
  if (types.any { it != OCTET_STREAM_MIME_TYPE }) return false
  return displayName()?.endsWith(".pdf", ignoreCase = true) == true
}

/** Applies [looksLikePdf] to a content [uri]; provider failures count as unknown values. */
internal fun isPdfUri(
  context: Context,
  uri: Uri,
  declaredType: String?,
): Boolean {
  val providerType =
    try {
      context.contentResolver.getType(uri)
    } catch (e: Exception) {
      Log.w("PdfIntents", "Cannot read the type of a shared file: ${e.javaClass.simpleName}")
      null
    }
  return looksLikePdf(declaredType, providerType) {
    try {
      displayNameForUri(context, uri)
    } catch (e: Exception) {
      Log.w("PdfIntents", "Cannot read the name of a shared file: ${e.javaClass.simpleName}")
      null
    }
  }
}

/**
 * True when an incoming document is an EPUB or ODT book. The library opens PDF files only (the
 * app's MuPDF build has no EPUB or ODT reader), so such a document can be translated but not
 * read. The type decides as in [looksLikePdf]; the name decides only when no useful type is known.
 */
internal fun looksLikeNonPdfBook(
  declaredType: String?,
  providerType: String?,
  displayName: () -> String?,
): Boolean {
  val types = listOfNotNull(declaredType, providerType).map { it.lowercase(Locale.ROOT) }
  if (types.any { it in NON_PDF_BOOK_TYPES }) return true
  if (types.any { it != OCTET_STREAM_MIME_TYPE }) return false
  val name = displayName() ?: return false
  return NON_PDF_BOOK_SUFFIXES.any { name.endsWith(it, ignoreCase = true) }
}

/** Applies [looksLikeNonPdfBook] to a content [uri]; provider failures count as unknown values. */
internal fun isNonPdfBookUri(
  context: Context,
  uri: Uri,
  declaredType: String?,
): Boolean {
  val providerType =
    try {
      context.contentResolver.getType(uri)
    } catch (e: Exception) {
      Log.w("PdfIntents", "Cannot read the type of a shared file: ${e.javaClass.simpleName}")
      null
    }
  return looksLikeNonPdfBook(declaredType, providerType) {
    try {
      displayNameForUri(context, uri)
    } catch (e: Exception) {
      Log.w("PdfIntents", "Cannot read the name of a shared file: ${e.javaClass.simpleName}")
      null
    }
  }
}
