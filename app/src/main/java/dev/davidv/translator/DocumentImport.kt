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

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import dev.davidv.translator.library.MAX_IMPORT_BYTES
import dev.davidv.translator.storage.scratchFiles
import java.io.File
import java.io.IOException
import java.io.InputStream

// Shared content-URI import helpers used by both the file picker
// (ImageCaptureComponent) and shared-document intents (MainActivity →
// TranslatorViewModel), so a picked file and a shared file reach the document
// drawer through the same code.

internal fun displayNameForUri(
  context: Context,
  uri: Uri,
): String? =
  context.contentResolver
    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
    ?.use { cursor ->
      if (cursor.moveToFirst()) {
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0) cursor.getString(index) else null
      } else {
        null
      }
    }

internal fun sizeBytesForUri(
  context: Context,
  uri: Uri,
): Long? =
  context.contentResolver
    .query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
    ?.use { cursor ->
      if (cursor.moveToFirst()) {
        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (index >= 0 && !cursor.isNull(index)) cursor.getLong(index) else null
      } else {
        null
      }
    }

internal fun documentFileExtension(
  context: Context,
  uri: Uri,
): String {
  val displayName = displayNameForUri(context, uri)
  val displayExtension =
    displayName
      ?.substringAfterLast('.', missingDelimiterValue = "")
      ?.takeIf { it.isNotBlank() && it.length <= 8 }
  if (displayExtension != null) return ".$displayExtension"

  return when (context.contentResolver.getType(uri)) {
    "application/pdf" -> ".pdf"
    "text/plain" -> ".txt"
    "application/vnd.oasis.opendocument.text" -> ".odt"
    "application/epub+zip" -> ".epub"
    "application/x-subrip", "text/x-subrip" -> ".srt"
    else -> ".bin"
  }
}

/** The document is larger than the import limit; nothing of it is kept. */
class DocumentTooLargeException : IOException("document is larger than the import limit")

/**
 * Copies the document at [uri] into a scratch file. A document over [limitBytes], declared or
 * streamed, fails with [DocumentTooLargeException]; any failure removes the partial copy.
 */
internal fun copyDocumentUriToCache(
  context: Context,
  uri: Uri,
  limitBytes: Long = MAX_IMPORT_BYTES,
): File {
  val declared = runCatching { sizeBytesForUri(context, uri) }.getOrNull()
  if (declared != null && declared > limitBytes) throw DocumentTooLargeException()
  val outputFile = scratchFiles(context).newFile("input_document_", documentFileExtension(context, uri))
  copyToFileLimited({ context.contentResolver.openInputStream(uri) }, outputFile, limitBytes)
  return outputFile
}

/**
 * Writes the stream [open] returns into [target], counting bytes, so a stream that declares no
 * size or never ends stops at [limitBytes] with [DocumentTooLargeException]. On any failure
 * [target] is deleted.
 */
internal fun copyToFileLimited(
  open: () -> InputStream?,
  target: File,
  limitBytes: Long,
) {
  try {
    open().use { input ->
      requireNotNull(input) { "Unable to open selected document" }
      target.outputStream().use { output ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0L
        while (true) {
          val read = input.read(buffer)
          if (read < 0) break
          total += read
          if (total > limitBytes) throw DocumentTooLargeException()
          output.write(buffer, 0, read)
        }
      }
    }
  } catch (t: Throwable) {
    target.delete()
    throw t
  }
}

internal fun isImageUri(
  context: Context,
  uri: Uri,
): Boolean = context.contentResolver.getType(uri)?.startsWith("image/") == true
