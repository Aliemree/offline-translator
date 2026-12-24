package dev.davidv.translator.ui.components

import android.net.Uri
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The image being cropped survives a recreation of the translator (leaving the portrait camera
 * rotates the screen back while the crop screen is open), so the crop result still finds the
 * camera photo to delete and the switch between crop modes still has its source.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PendingImageImportStateTest {
  @get:Rule
  val rule = createComposeRule()

  @Test
  fun pendingCropSurvivesRecreation() {
    val restoration = StateRestorationTester(rule)
    val photo = Uri.parse("content://dev.aliemree.okumahane.fileprovider/scratch/camera_capture_1.jpg")
    val output = Uri.parse("content://dev.aliemree.okumahane.fileprovider/scratch/cropped_image2.jpg")
    var state: CropState? = null
    restoration.setContent { state = rememberCropState() }
    rule.runOnIdle {
      state!!.pending.value = PendingImageImport(sourceUri = photo, cropOutputUri = output)
      state!!.activeSource.value = photo
    }

    restoration.emulateSavedInstanceStateRestore()

    rule.runOnIdle {
      assertEquals(PendingImageImport(sourceUri = photo, cropOutputUri = output), state!!.pending.value)
      assertEquals(photo, state!!.activeSource.value)
    }
  }
}
