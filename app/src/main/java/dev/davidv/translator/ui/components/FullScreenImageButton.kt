package dev.davidv.translator.ui.components

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorMessage

/**
 * The pill that opens [displayImage] in the full-screen viewer, and the viewer while it is open.
 * The viewer zooms the image, for small print and for readers with low vision, and can show
 * [originalImage]; its share, dictionary and edit actions go to [onMessage]. Editing the text
 * closes the viewer.
 */
@Composable
fun FullScreenImageButton(
  displayImage: Bitmap,
  originalImage: Bitmap,
  wordSelection: ImageWordSelection?,
  onMessage: (TranslatorMessage) -> Unit,
) {
  var open by remember { mutableStateOf(false) }
  ActionPillButton(
    iconRes = R.drawable.open_in_full,
    contentDescription = stringResource(R.string.a11y_open_image_full_screen),
    showBackdrop = true,
    modifier = Modifier.testTag("image-full-screen"),
    onClick = { open = true },
  )
  if (open) {
    ZoomableImageViewer(
      bitmap = displayImage,
      originalBitmap = originalImage,
      wordSelection = wordSelection,
      onDismiss = { open = false },
      onShare = { onMessage(TranslatorMessage.ShareTranslatedImage) },
      onDictionaryLookup = { word, language -> onMessage(TranslatorMessage.DictionaryLookup(word, language)) },
      onEditAsText = { text, language ->
        open = false
        onMessage(TranslatorMessage.EditAsText(text, language))
      },
    )
  }
}
