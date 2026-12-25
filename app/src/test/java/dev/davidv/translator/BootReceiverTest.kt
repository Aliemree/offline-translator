package dev.davidv.translator

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The receiver is exported without a caller permission, so any app can send it an explicit
 * broadcast. Only BOOT_COMPLETED may reach the service restore. The test application is a plain
 * [Application]: reaching the restore path casts it to [TranslatorApplication] and throws, which
 * makes "did nothing" observable.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], application = Application::class)
class BootReceiverTest {
  private val context: Application = ApplicationProvider.getApplicationContext()

  @Test
  fun otherActionsDoNothing() {
    BootReceiver().onReceive(context, Intent("dev.example.SPOOFED"))
    BootReceiver().onReceive(context, Intent())
  }

  @Test
  fun bootCompletedReachesTheRestorePath() {
    assertThrows(ClassCastException::class.java) {
      BootReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
    }
  }
}
