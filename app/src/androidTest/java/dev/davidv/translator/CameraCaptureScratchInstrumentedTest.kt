package dev.davidv.translator

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import dev.davidv.translator.storage.CAMERA_CAPTURE_PREFIX
import dev.davidv.translator.storage.SHARED_IMAGE_PREFIX
import dev.davidv.translator.storage.deleteTranslatorScratch
import dev.davidv.translator.storage.scratchDir
import dev.davidv.translator.storage.scratchUri
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.components.AppCropActivity
import dev.davidv.translator.ui.components.DocAlignActivity
import dev.davidv.translator.ui.screens.newCameraCaptureFile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Images that reach the translator's crop from the live camera or a share intent, end to end in
 * MainActivity: a camera photo is deleted once its crop ends, a shared file never is, and a
 * recreated activity does not crop the same shared image again.
 *
 * Kept apart from [CameraFlowInstrumentedTest] on purpose: a Compose test rule runs the app's
 * Compose effects only while the test waits on it, so under that rule MainActivity would stay on
 * its first loading screen and never reach the crop.
 */
@RunWith(AndroidJUnit4::class)
class CameraCaptureScratchInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val device = UiDevice.getInstance(instrumentation)

  /** One installed pair for the translator screen; a device that already has one keeps it. */
  private fun ensureOnePair() {
    val dataDir = FilePathManager(context, SettingsManager(context).settings).getDataDir()
    if (dataDir.listFiles().orEmpty().none { it.name.startsWith("model.") }) TestUtils.setupLanguagesForApp()
  }

  private fun scratchImage(file: File): Uri {
    instrumentation.context.assets.open("example.png").use { input -> file.outputStream().use { input.copyTo(it) } }
    return scratchUri(context, file)
  }

  private fun launchMain(): ActivityScenario<MainActivity> {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return ActivityScenario.launch<MainActivity>(launch).also { awaitResumed(MainActivity::class.java) }
  }

  @Test
  fun captureFileDeletedAfterLeavingResult() {
    ensureOnePair()
    deleteTranslatorScratch(context)
    // A photo as "Freeze and translate" leaves it: an app scratch file shared through the provider.
    val capture = newCameraCaptureFile(context)
    val uri = scratchImage(capture)
    assertTrue(capture.name.startsWith(CAMERA_CAPTURE_PREFIX))

    launchMain().use { scenario ->
      // The camera hands its photo to the translator as a capture, which opens the crop on it. A
      // launcher start shows the home screen, so the translator is brought up as a share does.
      scenario.onActivity {
        val viewModel = ViewModelProvider(it)[TranslatorViewModel::class.java]
        viewModel.requestTranslator()
        viewModel.setCapturedImage(uri)
      }
      awaitResumed(AppCropActivity::class.java, DocAlignActivity::class.java)
      // Leaving the crop either way ends the photo's use.
      device.pressBack()
      device.waitForIdle()
      val deadline = System.currentTimeMillis() + 10_000
      while (capture.exists() && System.currentTimeMillis() < deadline) Thread.sleep(200)
      assertFalse("camera photo deleted after its crop and result", capture.exists())
      assertTrue(scratchDir(context).listFiles().orEmpty().none { it.name.startsWith(CAMERA_CAPTURE_PREFIX) })
    }
  }

  @Test
  fun sharedImageCroppedOnceAcrossRecreation() {
    ensureOnePair()
    deleteTranslatorScratch(context)
    // A share intent naming one of the app's own scratch files: it is cropped, but never deleted
    // on the sender's behalf.
    val own = File(scratchDir(context), "${SHARED_IMAGE_PREFIX}incoming.png").also { it.parentFile?.mkdirs() }
    val uri = scratchImage(own)
    val send =
      Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ActivityScenario.launch<MainActivity>(send).use { scenario ->
      awaitResumed(AppCropActivity::class.java, DocAlignActivity::class.java)
      device.pressBack()
      awaitResumed(MainActivity::class.java)
      assertTrue("a shared file is not deleted after its crop", own.exists())

      // A rotation, or the camera's portrait lock, recreates the activity from the same intent.
      scenario.recreate()
      awaitResumed(MainActivity::class.java)
      val until = System.currentTimeMillis() + 5_000
      while (System.currentTimeMillis() < until) {
        assertFalse("the crop opened again after recreation", isResumed(AppCropActivity::class.java, DocAlignActivity::class.java))
        Thread.sleep(200)
      }
      assertTrue(own.exists())
    }
    own.delete()
  }

  // Generous for a loaded emulator, where the translator and the crop screen start slowly.
  private fun awaitResumed(vararg activities: Class<*>) {
    val deadline = System.currentTimeMillis() + 60_000
    while (System.currentTimeMillis() < deadline) {
      if (isResumed(*activities)) return
      Thread.sleep(200)
    }
    throw AssertionError("none of ${activities.map { it.simpleName }} opened")
  }

  private fun isResumed(vararg activities: Class<*>): Boolean {
    var resumed = false
    instrumentation.runOnMainSync {
      resumed =
        ActivityLifecycleMonitorRegistry
          .getInstance()
          .getActivitiesInStage(Stage.RESUMED)
          .any { resumedActivity -> activities.any { it.isInstance(resumedActivity) } }
    }
    return resumed
  }
}
