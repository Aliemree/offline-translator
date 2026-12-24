package dev.davidv.translator.ui.screens

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import dev.davidv.translator.library.reader.PageBitmapCache
import dev.davidv.translator.library.reader.PageBitmapKey
import dev.davidv.translator.ui.claimSpeechSlot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The live camera and book narration share memory and the single speech slot: opening the camera
 * pauses narration and says so, leaving it never starts narration again, the camera frees page
 * bitmaps and book OCR models on entry, and the listen button pauses narration before it speaks.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LiveCameraNarrationTest {
  @get:Rule
  val rule = createComposeRule()

  private val context: Context = ApplicationProvider.getApplicationContext()
  private val pausedNote = context.getString(R.string.camera_narration_paused)
  private val mib = 1024 * 1024

  /** Narration as [CameraSessionPorts] sees it: blocking pauses it, unblocking leaves it paused. */
  private class FakeNarration(
    var playing: Boolean,
  ) : CameraSessionPorts {
    var blockers = 0
    var playRequests = 0
    var ocrReleases = 0

    override fun narrationPlaying(): Boolean = playing

    override fun setNarrationBlocked(blocked: Boolean) {
      if (blocked) {
        blockers++
        playing = false
      } else {
        blockers = maxOf(0, blockers - 1)
      }
    }

    override fun releaseBookOcr() {
      ocrReleases++
    }

    fun pause() {
      playing = false
    }
  }

  @After
  fun restoreCaches() {
    repeat(4) { PageBitmapCache.restore() }
  }

  private fun showCamera(
    narration: FakeNarration,
    open: () -> Boolean,
  ) {
    rule.setContent {
      if (open()) {
        val noteVisible = rememberCameraSession(narration)
        if (noteVisible.value) CameraNarrationNote(onDismiss = { noteVisible.value = false })
      }
    }
  }

  @Test
  fun enteringCameraPausesNarrationAndShowsNote() {
    val narration = FakeNarration(playing = true)

    showCamera(narration) { true }

    rule.onNodeWithText(pausedNote).assertIsDisplayed()
    assertFalse(narration.playing)
    assertEquals(1, narration.blockers)
  }

  @Test
  fun noNoteWhenNothingWasPlaying() {
    val narration = FakeNarration(playing = false)

    showCamera(narration) { true }

    rule.onNodeWithText(pausedNote).assertDoesNotExist()
    assertEquals(1, narration.blockers)
  }

  @Test
  fun leavingCameraDoesNotResume() {
    val narration = FakeNarration(playing = true)
    var open by mutableStateOf(true)
    showCamera(narration) { open }
    rule.waitForIdle()

    open = false
    rule.waitForIdle()

    assertEquals("the block is released", 0, narration.blockers)
    assertFalse("narration stays paused", narration.playing)
    assertEquals(0, narration.playRequests)
  }

  @Test
  fun listenPausesBookNarrationFirst() {
    val narration = FakeNarration(playing = true)
    val order = mutableListOf<String>()

    claimSpeechSlot(
      pauseBookNarration = {
        order += "pause narration"
        narration.pause()
      },
      stopOwnSpeech = {
        order += if (narration.playing) "own speech while narrating" else "own speech"
      },
    )

    assertEquals(listOf("pause narration", "own speech"), order)
  }

  @Test
  fun cameraEntryHalvesPageCacheAndReleasesOcr() {
    val cache = PageBitmapCache(10 * mib)
    cache.put(PageBitmapKey(0, 1024), Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888))
    cache.put(PageBitmapKey(1, 1024), Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888))
    val narration = FakeNarration(playing = false)
    var open by mutableStateOf(true)
    showCamera(narration) { open }
    rule.waitForIdle()

    assertEquals(5 * mib, cache.budgetBytes())
    assertNull("the older page is evicted to fit half the budget", cache.get(PageBitmapKey(0, 1024)))
    assertNotNull(cache.get(PageBitmapKey(1, 1024)))
    assertEquals(1, narration.ocrReleases)

    open = false
    rule.waitForIdle()

    assertEquals(10 * mib, cache.budgetBytes())
    assertTrue(PageBitmapCache(8 * mib).budgetBytes() == 8 * mib)
  }
}
