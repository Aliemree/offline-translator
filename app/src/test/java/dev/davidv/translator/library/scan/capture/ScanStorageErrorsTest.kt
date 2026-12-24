package dev.davidv.translator.library.scan.capture

import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ScanStorageErrorsTest {
  @Test
  fun aFullDiskOrDatabaseIsToldAsLowSpace() {
    assertEquals(CaptureMessage.NO_SPACE, storageFailureMessage(SQLiteFullException("database or disk is full")))
    assertEquals(CaptureMessage.NO_SPACE, storageFailureMessage(IOException("write failed", ErrnoException("write", OsConstants.ENOSPC))))
    assertEquals(CaptureMessage.NO_SPACE, storageFailureMessage(IOException("write failed: ENOSPC (No space left on device)")))
    assertEquals(CaptureMessage.NO_SPACE, storageFailureMessage(IllegalStateException(SQLiteFullException())))
  }

  @Test
  fun otherStorageErrorsAreToldAsAFailedWrite() {
    assertEquals(CaptureMessage.WRITE_FAILED, storageFailureMessage(SQLiteDiskIOException("disk I/O error")))
    assertEquals(CaptureMessage.WRITE_FAILED, storageFailureMessage(IOException("Permission denied")))
  }

  @Test
  fun storageActionReportsAFailureInsteadOfThrowing() =
    runBlocking {
      assertNull(storageAction {})
      assertEquals(CaptureMessage.NO_SPACE, storageAction { throw SQLiteFullException() })
      assertEquals(CaptureMessage.WRITE_FAILED, storageAction { throw SQLiteDiskIOException() })
    }

  @Test
  fun storageActionLetsCancellationThrough() =
    runBlocking {
      try {
        storageAction { throw CancellationException("left the screen") }
        fail("cancellation must not be reported as a storage failure")
      } catch (_: CancellationException) {
      }
    }
}
