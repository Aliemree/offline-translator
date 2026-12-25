package dev.davidv.translator.library.scan.export

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** The export result notification keeps the book title off the lock screen. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ScanExportNotificationTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test
  fun finishedNotificationHidesTheTitleOnTheLockScreen() {
    val result =
      ExportResult(
        bookId = "book",
        pdf = File("x.pdf"),
        pageCount = 2,
        unsearchablePages = 0,
        alreadyInLibrary = false,
        title = "Aile mektupları",
      )

    val notification = ScanExportService.resultNotification(context, ExportProgress.Done(result))!!

    assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
    assertTrue(notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().contains("Aile mektupları"))
    val public = notification.publicVersion
    assertNotNull(public)
    assertNull(public.extras.getCharSequence(Notification.EXTRA_TEXT))
    assertFalse(public.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("Aile mektupları"))
  }

  @Test
  fun cancelledExportLeavesNoNotification() {
    assertNull(ScanExportService.resultNotification(context, ExportProgress.Failed(ExportFailure.CANCELLED)))
  }
}
