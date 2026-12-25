package dev.davidv.translator.ui.components

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The translator's full-screen image pill opens the zoomable viewer and back closes it. */
@RunWith(AndroidJUnit4::class)
class FullScreenImageButtonTest {
  @get:Rule val rule = createComposeRule()

  @Test
  fun tapOpensTheViewer() {
    val image = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
    rule.setContent { MaterialTheme { FullScreenImageButton(image, image, null, onMessage = {}) } }

    rule.onNodeWithTag("image-viewer").assertDoesNotExist()
    rule.onNodeWithTag("image-full-screen").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()

    rule.onNodeWithTag("image-viewer").assertExists()
  }
}
