package dev.davidv.translator

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A shared stream is read only through a content provider, never as a file path in app storage. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SendIntentStreamTest {
  private fun send(uri: Uri) = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri)

  @Test
  fun contentStreamIsAccepted() {
    val uri = Uri.parse("content://com.example.files/doc/1")
    assertEquals(SharedPayload.Stream(uri), parseSendIntent(send(uri)))
  }

  @Test
  fun fileStreamIsRejected() {
    val uri = Uri.parse("file:///data/user/0/dev.davidv.translator/files/settings.json")
    assertEquals(SharedPayload.Empty, parseSendIntent(send(uri)))
  }
}
