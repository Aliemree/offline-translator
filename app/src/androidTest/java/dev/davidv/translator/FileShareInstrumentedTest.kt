package dev.davidv.translator

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.storage.SHARED_IMAGE_PREFIX
import dev.davidv.translator.storage.scratchDir
import dev.davidv.translator.ui.screens.openDocumentPath
import dev.davidv.translator.ui.screens.saveImage
import dev.davidv.translator.ui.screens.shareImageUri
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Files the translator hands to other apps leave through the app's FileProvider with a readable
 * content URI and a read grant, and the shared copies are deleted once the translator is left.
 * Outgoing activity starts are intercepted, so no viewer or share target needs to be installed.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.O)
class FileShareInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context: Context = instrumentation.targetContext
  private val monitors = mutableListOf<Instrumentation.ActivityMonitor>()

  @Before
  fun setUp() {
    TestUtils.setupLanguagesForApp()
  }

  @After
  fun tearDown() {
    monitors.forEach(instrumentation::removeMonitor)
  }

  /** Blocks the next start of an activity for [action] and returns the intent it was started with. */
  private fun intercept(action: String): () -> Intent? {
    var seen: Intent? = null
    val monitor =
      // Only a monitor made with the no-argument constructor is asked through onStartActivity.
      object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
          if (intent.action != action) return null
          seen = intent
          return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
      }
    monitors += monitor
    instrumentation.addMonitor(monitor)
    return { seen }
  }

  private fun assertReadable(uri: Uri) {
    assertEquals("content", uri.scheme)
    assertEquals("${context.packageName}.fileprovider", uri.authority)
    context.contentResolver.openInputStream(uri)!!.use { assertTrue("stream has bytes", it.read() >= 0) }
  }

  private fun launchMain(): ActivityScenario<MainActivity> {
    val main = context.packageManager.getLaunchIntentForPackage(context.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return ActivityScenario.launch(main)
  }

  @Test
  fun openTranslatedDocumentLaunchesViewerWithReadableUri() {
    val dir = FilePathManager(context, SettingsManager(context).settings).getTranslatedDocumentsDir()
    val output = File(dir, "translated.txt").apply { writeText("Işık, göğüs, şarkı, İstanbul, çiçek.") }
    val chooser = intercept(Intent.ACTION_CHOOSER)

    launchMain().use { scenario ->
      scenario.onActivity { openDocumentPath(output.path, "text/plain", it) }
    }

    val view =
      requireNotNull(chooser()) { "no chooser started" }.let {
        @Suppress("DEPRECATION")
        it.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
      }
    assertNotNull(view)
    assertEquals(Intent.ACTION_VIEW, view!!.action)
    assertTrue("read grant", view.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    assertReadable(view.data!!)
    output.delete()
  }

  @Test
  fun shareImageIntentCarriesReadableUri() {
    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    val send = intercept(Intent.ACTION_SEND)

    // Checked while the translator is open: leaving it deletes the shared copy.
    launchMain().use { scenario ->
      val uri = runBlocking { saveImage(bitmap, context) }
      assertNotNull(uri)
      scenario.onActivity { shareImageUri(uri!!, it) }

      val intent = requireNotNull(send()) { "no share started" }
      assertTrue("read grant", intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
      @Suppress("DEPRECATION")
      assertReadable(intent.getParcelableExtra(Intent.EXTRA_STREAM)!!)
    }
  }

  @Test
  fun scratchFilesSweptAfterLeaving() {
    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
    lateinit var shared: Uri
    launchMain().use {
      shared = requireNotNull(runBlocking { saveImage(bitmap, context) })
      assertTrue(scratchDir(context).listFiles().orEmpty().any { it.name == shared.lastPathSegment })
    }
    // Closing the activity leaves the translator for good: its share copies go with it.
    val deadline = System.currentTimeMillis() + 5_000
    while (System.currentTimeMillis() < deadline &&
      scratchDir(context).listFiles().orEmpty().any { it.name.startsWith(SHARED_IMAGE_PREFIX) }
    ) {
      Thread.sleep(100)
    }
    assertFalse(scratchDir(context).listFiles().orEmpty().any { it.name.startsWith(SHARED_IMAGE_PREFIX) })
  }
}
