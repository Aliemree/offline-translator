package dev.davidv.translator

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Two downloads of the same target file never share a partly written temporary file: a second
 * download that starts and fails while the first one is writing leaves the first one's bytes
 * intact, and the first one installs exactly the served file.
 */
class PackDownloaderSameTargetTest {
  @get:Rule
  val tmp = TemporaryFolder()

  @Test
  fun aFailedSecondDownloadOfTheSameTargetDoesNotDamageTheFirst() {
    val body = ByteArray(200_000) { (it % 251 + 1).toByte() }
    val half = body.size / 2
    val releaseRest = CountDownLatch(1)
    ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { server ->
      val header = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()
      val serving =
        thread(isDaemon = true) {
          try {
            // First connection: half the body, then the rest once the test allows it.
            val first = server.accept()
            first.readRequestHead()
            val firstOut = first.getOutputStream()
            firstOut.write(header)
            firstOut.write(body, 0, half)
            firstOut.flush()
            // Second connection: the headers, then the connection drops before any body byte.
            thread(isDaemon = true) {
              try {
                releaseRest.await(10, TimeUnit.SECONDS)
                firstOut.write(body, half, body.size - half)
                firstOut.flush()
                first.close()
              } catch (_: IOException) {
                // The client gave up on the first download.
              }
            }
            val second = server.accept()
            second.readRequestHead()
            second.getOutputStream().apply {
              write(header)
              flush()
            }
            second.close()
          } catch (_: IOException) {
            // The server socket was closed at the end of the test.
          }
        }
      val target = File(tmp.root, "pack/model.bin")
      val url = "http://127.0.0.1:${server.localPort}/model.bin"
      val sha256 = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
      val digests = PackDigests(mapOf(url to PackDigests.Entry(body.size.toLong(), sha256)))
      val downloader = PackDownloader({ digests }, connectTimeoutMs = 5_000, readTimeoutMs = 10_000)
      val firstError = AtomicReference<Throwable?>()
      val firstRun =
        thread {
          try {
            runBlocking { downloader.downloadFile(url, target, expectedBytes = body.size.toLong()) }
          } catch (e: Throwable) {
            firstError.set(e)
          }
        }
      val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (target.parentFile!!.listFiles().orEmpty().none { it.name != "model.bin" && it.length() >= half }) {
        assertTrue("the first download must write its first half", System.nanoTime() < deadline)
        Thread.sleep(10)
      }
      val secondError = AtomicReference<Throwable?>()
      val secondRun =
        thread {
          try {
            runBlocking { downloader.downloadFile(url, target, expectedBytes = body.size.toLong()) }
          } catch (e: Throwable) {
            secondError.set(e)
          }
        }
      // Gives the second download time to reach the temporary file before the first one ends.
      Thread.sleep(500)
      releaseRest.countDown()
      firstRun.join(15_000)
      secondRun.join(15_000)
      server.close()
      serving.join(1_000)

      assertEquals(null, firstError.get())
      assertNotNull(secondError.get())
      assertArrayEquals(body, target.readBytes())
      assertEquals(listOf("model.bin"), target.parentFile!!.list()!!.toList())
    }
  }
}

/**
 * Reads the HTTP request up to the blank line that ends its head. A socket closed with unread
 * received bytes is reset (RST) instead of closed in order (FIN), and the reset discards response
 * bytes the client has not read yet, so the server must consume the request before it closes.
 */
private fun Socket.readRequestHead() {
  val input = getInputStream()
  var matched = 0
  val end = "\r\n\r\n"
  while (matched < end.length) {
    val byte = input.read()
    if (byte == -1) throw IOException("request ended before its head")
    matched =
      when (byte.toChar()) {
        end[matched] -> matched + 1
        end[0] -> 1
        else -> 0
      }
  }
}
