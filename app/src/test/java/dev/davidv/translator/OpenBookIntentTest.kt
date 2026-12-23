package dev.davidv.translator

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OpenBookIntentTest {
  @Test
  fun notificationIntentOpensItsBook() {
    val intent = Intent().putExtra(MainActivity.EXTRA_OPEN_BOOK, "b1")

    assertEquals("b1", MainActivity.bookToOpen(intent))
  }

  @Test
  fun launchFromRecentsDoesNotOpenTheBookAgain() {
    val intent =
      Intent()
        .putExtra(MainActivity.EXTRA_OPEN_BOOK, "b1")
        .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

    assertNull(MainActivity.bookToOpen(intent))
  }

  @Test
  fun otherIntentsOpenNoBook() {
    assertNull(MainActivity.bookToOpen(Intent(Intent.ACTION_MAIN)))
    assertNull(MainActivity.bookToOpen(null))
  }
}
