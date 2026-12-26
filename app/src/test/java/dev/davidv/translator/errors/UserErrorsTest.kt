package dev.davidv.translator.errors

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.PackArchiveException
import dev.davidv.translator.PackDigestMismatchException
import dev.davidv.translator.library.ImportResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateExpiredException
import java.util.Locale
import java.util.zip.ZipException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/**
 * The error catalog: every error has a Turkish message and an action, no message gives up with
 * "unknown error", import results and download failures map to the right entry, and a failed
 * download's text names the fix instead of quoting the exception.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class UserErrorsTest {
  private val app: Context = ApplicationProvider.getApplicationContext()

  private fun localized(language: String): Context {
    val config = Configuration(app.resources.configuration)
    config.setLocale(Locale.forLanguageTag(language))
    return app.createConfigurationContext(config)
  }

  private val turkish = localized("tr")
  private val english = localized("en")

  private fun UserError.text(context: Context): String = context.getString(message, "51 MB")

  @Test
  fun everyErrorHasTurkishMessageAndAtLeastOneAction() {
    for (error in UserError.entries) {
      val tr = error.text(turkish)
      assertTrue("$error has no Turkish message", tr.isNotBlank())
      assertNotEquals("$error has only the English message", error.text(english), tr)
      assertTrue("$error has no action", error.actions.isNotEmpty())
      assertEquals("$error repeats an action", error.actions.size, error.actions.toSet().size)
      for (action in error.actions) {
        assertNotEquals("$action has only the English label", english.getString(action.label), turkish.getString(action.label))
      }
    }
  }

  @Test
  fun noMessageSaysUnknownError() {
    val giveUp = listOf("bilinmeyen", "beklenmeyen", "hata oluştu", "unknown", "unexpected", "error occurred")
    for (error in UserError.entries) {
      for (context in listOf(turkish, english)) {
        val text = error.text(context).lowercase(Locale.ROOT)
        assertTrue("$error says '$text'", giveUp.none { it in text })
      }
    }
  }

  @Test
  fun importResultsMapToCatalog() {
    assertNull(ImportResult.Imported("b").toUserError())
    assertNull(ImportResult.AlreadyInLibrary("b").toUserError())
    assertEquals(UserError.BOOK_MANY_PAGES, ImportResult.Imported("b", manyPages = true).toUserError())
    assertEquals(UserError.NOT_PDF, ImportResult.NotPdf.toUserError())
    assertEquals(UserError.PASSWORD_PDF, ImportResult.PasswordProtected.toUserError())
    assertEquals(UserError.WRONG_PASSWORD, ImportResult.WrongPassword.toUserError())
    assertEquals(UserError.BROKEN_PDF, ImportResult.Unreadable.toUserError())
    assertEquals(UserError.DISK_FULL, ImportResult.InsufficientStorage.toUserError())
    assertEquals(UserError.BOOK_TOO_LARGE, ImportResult.TooLarge.toUserError())
    assertEquals(UserError.IMPORT_FAILED, ImportResult.Failed(IOException("x")).toUserError())
  }

  @Test
  fun specMessagesAreUsedWordForWord() {
    assertEquals("Bu dosya açılamadı. Dosya bozuk olabilir.", UserError.BROKEN_PDF.text(turkish))
    assertEquals("Bu kitap parolalı. Açmak için parolasını girin.", UserError.PASSWORD_PDF.text(turkish))
    assertEquals("Parola yanlış. Yeniden deneyin.", UserError.WRONG_PASSWORD.text(turkish))
    assertEquals("Depolama dolu. Yer açın veya önbelleği temizleyin.", UserError.DISK_FULL.text(turkish))
    assertEquals("Bu dil için çeviri paketi yok (51 MB).", UserError.PACK_MISSING.text(turkish))
    assertEquals("İndirme tamamlanamadı. İnternet bağlantısını kontrol edin.", UserError.DOWNLOAD_FAILED.text(turkish))
    assertEquals("Kamera izni verilmedi.", UserError.CAMERA_DENIED.text(turkish))
    assertEquals("Sayfa çiziliyor, biraz sürebilir.", UserError.PAGE_HEAVY.text(turkish))
    assertEquals("Bu sayfadaki yazı okunamadı.", UserError.OCR_UNREADABLE.text(turkish))
    assertEquals("İndirilen paket bozuk. Yeniden indirin.", UserError.PACK_DIGEST_MISMATCH.text(turkish))
    assertEquals("Bu kitap son açılışta uygulamayı kapattı.", UserError.CRASH_LOOP_BOOK.text(turkish))
    assertEquals(listOf(ErrorAction.CLOSE, ErrorAction.REMOVE_FROM_LIBRARY), UserError.CRASH_LOOP_BOOK.actions)
    assertEquals(listOf(ErrorAction.RETRY), UserError.PACK_DIGEST_MISMATCH.actions)
    assertEquals(ErrorAction.OPEN_STORAGE, UserError.DISK_FULL.actions.first())
    assertEquals(ErrorAction.OPEN_SETTINGS, UserError.CAMERA_DENIED.actions.first())
  }

  @Test
  fun certificateAndHandshakeFailuresAskToCheckTheDate() {
    assertEquals(UserError.DOWNLOAD_SECURE_CONNECTION, downloadErrorOf(SSLHandshakeException("Chain validation failed")))
    assertEquals(
      UserError.DOWNLOAD_SECURE_CONNECTION,
      downloadErrorOf(IOException("download", CertificateExpiredException("certificate expired"))),
    )
    assertTrue(UserError.DOWNLOAD_SECURE_CONNECTION.text(turkish).contains("tarih ve saatini kontrol edin"))
  }

  @Test
  fun missingNetworkAsksToConnect() {
    assertEquals(UserError.DOWNLOAD_NO_NETWORK, downloadErrorOf(UnknownHostException("Unable to resolve host")))
    assertEquals(UserError.DOWNLOAD_NO_NETWORK, downloadErrorOf(ConnectException("failed to connect")))
    assertEquals(UserError.DOWNLOAD_NO_NETWORK, downloadErrorOf(SocketTimeoutException("Read timed out")))
    // A connection reset after the handshake is a network failure, not a certificate one.
    assertEquals(UserError.DOWNLOAD_NO_NETWORK, downloadErrorOf(SSLException("Read error: connection reset")))
    assertTrue(UserError.DOWNLOAD_NO_NETWORK.text(turkish).contains("İnternete bağlanın"))
  }

  @Test
  fun fullDiskAsksToFreeSpace() {
    assertEquals(UserError.DISK_FULL, downloadErrorOf(IOException("write failed: ENOSPC (No space left on device)")))
    assertEquals(UserError.DISK_FULL, downloadErrorOf(IOException("copy", IOException("No space left on device"))))
    assertTrue(UserError.DISK_FULL.text(turkish).contains("Yer açın"))
  }

  @Test
  fun serverRefusalAsksToTryLater() {
    assertEquals(UserError.DOWNLOAD_SERVER, downloadErrorOf(IOException("Server returned HTTP response code: 503 for URL: x")))
    assertEquals(UserError.DOWNLOAD_SERVER, downloadErrorOf(FileNotFoundException("https://example.invalid/pack.bin")))
  }

  @Test
  fun damagedDownloadAsksToDownloadAgain() {
    assertEquals(UserError.PACK_DIGEST_MISMATCH, downloadErrorOf(PackDigestMismatchException("https://example.invalid/p")))
  }

  @Test
  fun otherNetworkFailuresUseTheGeneralDownloadMessage() {
    assertEquals(UserError.DOWNLOAD_FAILED, downloadErrorOf(EOFException("unexpected end of stream")))
    assertEquals(UserError.DOWNLOAD_FAILED, downloadErrorOf(IOException("download", ProtocolException("too many redirects"))))
  }

  @Test
  fun localFailuresGiveNoNetworkAdvice() {
    val local =
      listOf(
        IOException("Failed to move a.tmp to a"),
        IllegalStateException("Catalog has nothing to download"),
        ZipException("invalid entry size"),
        FileNotFoundException("/data/user/0/x/pack.bin.tmp: open failed: EACCES (Permission denied)"),
        FileNotFoundException("/storage/emulated/0/x/pack.bin: open failed: EROFS (Read-only file system)"),
      )
    for (error in local) assertEquals(error.toString(), UserError.DOWNLOAD_NOT_INSTALLED, downloadErrorOf(error))
    val text = UserError.DOWNLOAD_NOT_INSTALLED.text(turkish)
    assertFalse(text, text.contains("İnternet"))
    assertFalse(text, text.contains("sunucu"))
  }

  @Test
  fun anArchiveThatEndsEarlyIsDamagedNotANetworkFailure() {
    val truncated = PackArchiveException("Archive of p:x could not be unpacked", EOFException("Unexpected end of ZLIB input stream"))
    assertEquals(UserError.DOWNLOAD_NOT_INSTALLED, downloadErrorOf(truncated))
    val full = PackArchiveException("Archive of p:x could not be unpacked", IOException("write failed: ENOSPC (No space left on device)"))
    assertEquals(UserError.DISK_FULL, downloadErrorOf(full))
  }

  @Test
  fun aLanguageListThatCannotBeReadNamesNoPack() {
    val malformed = IllegalStateException("Expected BEGIN_OBJECT")
    assertEquals(UserError.DOWNLOAD_NOT_READ, downloadErrorOf(malformed, UserError.DOWNLOAD_NOT_READ))
    val text = downloadFailureText(turkish, "Dil listesi indirilemedi", malformed, UserError.DOWNLOAD_NOT_READ)
    assertEquals("Dil listesi indirilemedi. İndirilen dosya okunamadı. Yeniden deneyin.", text)
    assertFalse(text, text.contains("Paket"))
    // A network cause still gets its own fix.
    assertEquals(UserError.DOWNLOAD_NO_NETWORK, downloadErrorOf(UnknownHostException("x"), UserError.DOWNLOAD_NOT_READ))
  }

  @Test
  fun aBookWithoutItsFileIsNotCalledDamaged() {
    val text = UserError.BOOK_FILE_MISSING.text(turkish)
    assertTrue(text, text.contains("bulunamadı"))
    assertNotEquals(UserError.BROKEN_PDF.text(turkish), text)
    assertEquals(listOf(ErrorAction.CLOSE, ErrorAction.REMOVE_FROM_LIBRARY), UserError.BOOK_FILE_MISSING.actions)
  }

  @Test
  fun downloadFailureTextNamesTheFixNotTheException() {
    val text = downloadFailureText(turkish, "Türkçe indirilemedi", SSLHandshakeException("Chain validation failed"))
    assertTrue(text, text.startsWith("Türkçe indirilemedi. Güvenli bağlantı kurulamadı."))
    assertFalse(text, text.contains("Chain"))
    val noSpace = downloadFailureText(turkish, "Türkçe indirilemedi", IOException("/data/user/0/x/pack.bin.tmp: ENOSPC"))
    assertFalse(noSpace, noSpace.contains("/data"))
    assertTrue(noSpace, noSpace.endsWith("Depolama dolu. Yer açın veya önbelleği temizleyin."))
  }
}
