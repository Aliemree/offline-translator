package dev.davidv.translator

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PackInstallerDigestTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val payload = ByteArray(300_000) { (it * 31 % 251).toByte() }

  private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun source(bytes: ByteArray): String {
    val file = tmp.newFile()
    file.writeBytes(bytes)
    return file.toURI().toString()
  }

  private fun table(
    url: String,
    size: Long,
    sha: String,
  ) = PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":$size,"sha256":"$sha"}]}""")

  private fun target(): File = File(tmp.root, "out/pack/model.bin")

  private fun leftovers(target: File): List<String> = target.parentFile?.list()?.toList().orEmpty()

  @Test
  fun matchingDigestInstalls() {
    val url = source(payload)
    val downloader = PackDownloader(table(url, payload.size.toLong(), sha256(payload)))
    val target = target()
    var progress = 0L
    runBlocking { downloader.downloadFile(url, target, payload.size.toLong()) { progress += it } }
    assertArrayEquals(payload, target.readBytes())
    assertEquals(payload.size.toLong(), progress)
    assertEquals(listOf(target.name), leftovers(target))
  }

  @Test
  fun mismatchDeletesTempAndThrows() {
    val url = source(payload)
    val downloader = PackDownloader(table(url, payload.size.toLong(), "0".repeat(64)))
    val target = target()
    try {
      runBlocking { downloader.downloadFile(url, target, payload.size.toLong()) }
      fail("a digest mismatch must not install")
    } catch (e: PackDigestMismatchException) {
      assertEquals(url, e.url)
    }
    assertFalse(target.exists())
    assertEquals(emptyList<String>(), leftovers(target))
  }

  @Test
  fun mismatchKeepsAnEarlierInstalledFile() {
    val url = source(payload)
    val downloader = PackDownloader(table(url, payload.size.toLong(), "0".repeat(64)))
    val target = target()
    target.parentFile!!.mkdirs()
    target.writeText("previous")
    try {
      runBlocking { downloader.downloadFile(url, target, payload.size.toLong()) }
      fail("a digest mismatch must not install")
    } catch (_: PackDigestMismatchException) {
    }
    assertEquals("previous", target.readText())
  }

  @Test
  fun unlistedUrlInstallsAndLogsUnverified() {
    ShadowLog.clear()
    val url = source(payload)
    val downloader = PackDownloader(PackDigests(emptyMap()))
    val target = target()
    runBlocking { downloader.downloadFile(url, target, payload.size.toLong()) }
    assertArrayEquals(payload, target.readBytes())
    assertTrue(
      ShadowLog.getLogsForTag("PackDownloader").any { it.type == Log.WARN && "doğrulanmadı" in it.msg },
    )
  }

  @Test
  fun unlistedUrlWithWrongSizeFails() {
    val url = source(payload)
    val downloader = PackDownloader(PackDigests(emptyMap()))
    val target = target()
    try {
      runBlocking { downloader.downloadFile(url, target, payload.size + 1L) }
      fail("a size mismatch must not install")
    } catch (e: IOException) {
      assertFalse(e is PackDigestMismatchException)
    }
    assertFalse(target.exists())
    assertEquals(emptyList<String>(), leftovers(target))
  }

  @Test
  fun unlistedUrlOfUnknownSizeInstalls() {
    val url = source(payload)
    val target = target()
    runBlocking { PackDownloader(PackDigests(emptyMap())).downloadFile(url, target) }
    assertArrayEquals(payload, target.readBytes())
  }

  @Test
  fun listedUrlIsVerifiedWhenTheCallerKnowsNoSize() {
    val url = source(payload)
    val downloader = PackDownloader(table(url, payload.size.toLong(), "0".repeat(64)))
    val target = target()
    try {
      runBlocking { downloader.downloadFile(url, target) }
      fail("a listed URL must be verified even without a caller size")
    } catch (_: PackDigestMismatchException) {
    }
    assertFalse(target.exists())
  }

  @Test
  fun gzipDigestIsOverDownloadedBytes() {
    val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(payload) } }.toByteArray()
    val url = source(gz)
    val downloader = PackDownloader(table(url, gz.size.toLong(), sha256(gz)))
    val target = target()
    var progress = 0L
    runBlocking { downloader.download(url, target, gunzip = true, expectedBytes = gz.size.toLong()) { progress += it } }
    assertArrayEquals(payload, target.readBytes())
    assertEquals(gz.size.toLong(), progress)
  }

  @Test
  fun gzipDigestOverDecodedBytesIsAMismatch() {
    val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(payload) } }.toByteArray()
    val url = source(gz)
    val downloader = PackDownloader(table(url, gz.size.toLong(), sha256(payload)))
    val target = target()
    try {
      runBlocking { downloader.download(url, target, gunzip = true, expectedBytes = gz.size.toLong()) {} }
      fail("the table holds the digest of the served bytes, not of the decoded ones")
    } catch (_: PackDigestMismatchException) {
    }
    assertFalse(target.exists())
  }

  @Test
  fun missingTableLoadsAsEmpty() {
    ShadowLog.clear()
    val table = PackDigests.loadOrEmpty { throw FileNotFoundException(PackDigests.ASSET_NAME) }
    assertEquals(DigestCheck.Unlisted, checkDigest("https://example.invalid/a.bin", 1, "0".repeat(64), table))
    assertTrue(ShadowLog.getLogsForTag("PackDigests").any { it.type == Log.ERROR })
  }

  @Test
  fun corruptTableLoadsAsEmpty() {
    val url = "https://example.invalid/a.bin"
    val broken =
      listOf(
        "{not json",
        """{"version":1,"files":[{"url":"$url","sizeBytes":1,"sha256":"xyz"}]}""",
        """{"version":2,"files":[]}""",
      )
    for (text in broken) {
      val table = PackDigests.loadOrEmpty { text }
      assertEquals(text, null, table.expected(url, 1))
    }
  }

  @Test
  fun tableLoadsOnFirstDownloadNotAtConstruction() {
    var loads = 0
    val downloader =
      PackDownloader {
        loads++
        PackDigests(emptyMap())
      }
    assertEquals(0, loads)
    val url = source(payload)
    runBlocking {
      downloader.downloadFile(url, target(), payload.size.toLong())
      downloader.downloadFile(url, File(tmp.root, "second.bin"), payload.size.toLong())
    }
    assertEquals(1, loads)
  }

  @Test
  fun unreadableTableStillInstallsWithSizeCheck() {
    ShadowLog.clear()
    val downloader = PackDownloader { PackDigests.loadOrEmpty { throw FileNotFoundException(PackDigests.ASSET_NAME) } }
    val url = source(payload)
    val target = target()
    runBlocking { downloader.downloadFile(url, target, payload.size.toLong()) }
    assertArrayEquals(payload, target.readBytes())
    assertTrue(ShadowLog.getLogsForTag("PackDownloader").any { it.type == Log.WARN && "doğrulanmadı" in it.msg })
    try {
      runBlocking { downloader.downloadFile(url, File(tmp.root, "short.bin"), payload.size + 1L) }
      fail("a size mismatch must not install")
    } catch (e: IOException) {
      assertFalse(e is PackDigestMismatchException)
    }
  }
}
