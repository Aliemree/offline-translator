package dev.davidv.translator.library

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R
import dev.davidv.translator.ui.components.FittingAlertDialog

private val MIN_TOUCH_TARGET = 48.dp

/**
 * Asks what to do with a shared PDF: read it from the library, translate it as a document, or
 * nothing. The buttons stand one under the other, so each keeps its whole label at a large font.
 */
@Composable
fun SharedPdfChoiceDialog(
  onRead: () -> Unit,
  onTranslate: () -> Unit,
  onDismiss: () -> Unit,
) {
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.share_pdf_title),
    stackedButtons = true,
    modifier = Modifier.testTag("share-pdf-dialog"),
    text = {},
    buttons = {
      DialogButton(R.string.share_pdf_read, "share-pdf-read", onRead)
      DialogButton(R.string.share_pdf_translate, "share-pdf-translate", onTranslate)
      DialogButton(R.string.common_cancel, "share-pdf-cancel", onDismiss)
    },
  )
}

/**
 * Says that a shared EPUB or ODT document cannot be added to the library, which opens PDF files
 * only, and offers to translate it as a document instead.
 */
@Composable
fun SharedDocumentNotABookDialog(
  onTranslate: () -> Unit,
  onDismiss: () -> Unit,
) {
  FittingAlertDialog(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.share_document_not_book_title),
    stackedButtons = true,
    modifier = Modifier.testTag("share-document-dialog"),
    text = { Text(stringResource(R.string.share_document_not_book_message)) },
    buttons = {
      DialogButton(R.string.share_pdf_translate, "share-document-translate", onTranslate)
      DialogButton(R.string.common_cancel, "share-document-cancel", onDismiss)
    },
  )
}

@Composable
private fun DialogButton(
  label: Int,
  tag: String,
  onClick: () -> Unit,
) {
  TextButton(
    onClick = onClick,
    modifier = Modifier.fillMaxWidth().heightIn(min = MIN_TOUCH_TARGET).testTag(tag),
  ) { Text(stringResource(label)) }
}
