package dev.davidv.translator

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.Collections
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread

/**
 * [PackDownloader] ends a download whose server accepts the connection and then sends nothing, as
 * a stalled TLS handshake does, with an exception instead of waiting forever; and
 * [isSecureConnectionFailure] tells such secure-connection failures from network ones.
 */
class PackDownloaderTimeoutTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun silentServerEndsTheDownloadWithATimeout() {
    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
      val accepted = Collections.synchronizedList(ArrayList<Socket>())
      // Accepts connections and never answers them.
      val acceptor =
        thread(isDaemon = true) {
          try {
            while (true) accepted += server.accept()
          } catch (_: IOException) {
            // The server socket was closed at the end of the test.
          }
        }
      val target = File(tmp.root, "pack/model.bin")
      val downloader = PackDownloader({ PackDigests(emptyMap()) }, connectTimeoutMs = 1_000, readTimeoutMs = 300)
      val started = System.nanoTime()
      try {
        runBlocking {
          withTimeout(10_000) { downloader.downloadFile("http://127.0.0.1:${server.localPort}/model.bin", target, expectedBytes = 10) }
        }
        fail("a server that never answers must fail the download")
      } catch (e: SocketTimeoutException) {
        // The read timeout ended the download, well before the test's own limit.
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
      } finally {
        accepted.toList().forEach { it.close() }
        server.close()
        acceptor.join(1_000)
      }
      assertFalse(target.exists())
      assertFalse(File(target.parentFile, "model.bin.tmp").exists())
    }
  }

  @Test
  fun handshakeAndCertificateFailuresAreSecureConnectionFailures() {
    assertTrue(isSecureConnectionFailure(SSLHandshakeException("Chain validation failed")))
    assertTrue(isSecureConnectionFailure(IOException("download", CertificateException("certificate not yet valid"))))
    assertTrue(isSecureConnectionFailure(IOException("outer", IOException("inner", SSLHandshakeException("handshake")))))
  }

  @Test
  fun droppedConnectionIsNotASecureConnectionFailure() {
    assertFalse(isSecureConnectionFailure(SocketTimeoutException("Read timed out")))
    assertFalse(isSecureConnectionFailure(SSLException("Read error: connection reset")))
    assertFalse(isSecureConnectionFailure(IOException("Failed to move file")))
  }
}
