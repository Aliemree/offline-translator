package dev.davidv.translator.library.ottoman

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class OttomanPacksLexiconTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  /** A pack zip whose manifest lists [files]; [manifestFiles] overrides what the manifest says. */
  private fun packZip(
    files: Map<String, ByteArray>,
    manifestFiles: Map<String, ByteArray> = files,
    format: String = "1.0",
  ): ByteArray {
    val list =
      manifestFiles.entries.joinToString(
        ",",
      ) { (name, bytes) -> "\"$name\":{\"size\":${bytes.size},\"sha256\":\"${sha(bytes)}\"}" }
    val manifest = "{\"formatVersion\":\"$format\",\"version\":\"t1\",\"files\":{$list}}"
    val out = java.io.ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("manifest.json"))
      zip.write(manifest.toByteArray())
      for ((name, bytes) in files) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
      }
    }
    return out.toByteArray()
  }

  private val files = mapOf("records.bin" to byteArrayOf(1, 2, 3), "suffixes.tsv" to "a\tb\n".toByteArray())

  @Test
  fun downloadVerifiesZipDigestThenManifest() =
    runTest {
      val base = tmp.newFolder()
      val calls = ArrayList<String>()
      // The downloader refuses a zip whose digest is not in the table: nothing is installed.
      try {
        OttomanPacks.downloadLexicon({ url, _, _, _ ->
          calls.add(url)
          throw IOException("digest mismatch")
        }, base, {}, released = true)
        fail("download should fail")
      } catch (e: IOException) {
        assertEquals("digest mismatch", e.message)
      }
      assertNull(OttomanPacks.lexiconDir(base))

      val zip = packZip(files)
      var progress = 0L
      OttomanPacks.downloadLexicon({ url, target, expected, onProgress ->
        calls.add(url)
        assertEquals(OttomanPacks.LEX_SIZE_BYTES, expected)
        target.parentFile!!.mkdirs()
        target.writeBytes(zip)
        onProgress(expected)
      }, base, { progress += it }, released = true)

      assertEquals(listOf(OttomanPacks.LEX_URL, OttomanPacks.LEX_URL), calls)
      val dir = OttomanPacks.lexiconDir(base)!!
      assertEquals(LexiconState.INSTALLED, OttomanPacks.lexiconState(base))
      assertTrue(File(dir, "records.bin").isFile)
      assertEquals(OttomanPacks.LEX_SIZE_BYTES, progress)
      // The zip is not kept.
      assertFalse(File(dir.parentFile, "${OttomanPacks.LEX_PACK_ID}.zip").exists())

      assertTrue(OttomanPacks.deleteLexicon(base))
      assertNull(OttomanPacks.lexiconDir(base))
      assertEquals(LexiconState.MISSING, OttomanPacks.lexiconState(base))
    }

  @Test
  fun manifestMismatchDeletesPack() =
    runTest {
      val base = tmp.newFolder()
      val bad = packZip(files, manifestFiles = files + ("records.bin" to byteArrayOf(9, 9, 9)))
      try {
        OttomanPacks.downloadLexicon({ _, target, _, _ ->
          target.parentFile!!.mkdirs()
          target.writeBytes(bad)
        }, base, {}, released = true)
        fail("a manifest mismatch must refuse the pack")
      } catch (e: LexiconPackException) {
        assertEquals(LexiconState.CORRUPT, e.state)
      }
      assertNull(OttomanPacks.lexiconDir(base))
      assertFalse(File(OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID).parentFile, "${OttomanPacks.LEX_PACK_ID}.new").exists())
      assertFalse(File(OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID).parentFile, "${OttomanPacks.LEX_PACK_ID}.zip").exists())
    }

  @Test
  fun damagedOrNewerPackIsNamed() {
    val dir = OttomanPacks.packDir(tmp.newFolder(), OttomanPacks.LEX_PACK_ID)
    dir.mkdirs()
    File(dir, "records.bin").writeBytes(byteArrayOf(1, 2, 3))
    File(dir, "manifest.json").writeText("{\"formatVersion\":\"2.0\",\"files\":{}}")
    assertEquals(LexiconState.UNSUPPORTED, OttomanLexiconPack.state(dir))

    File(dir, "manifest.json").writeText(
      "{\"formatVersion\":\"1.0\",\"files\":{\"records.bin\":{\"size\":3,\"sha256\":\"${sha(byteArrayOf(1, 2, 4))}\"}}}",
    )
    assertEquals(LexiconState.CORRUPT, OttomanLexiconPack.state(dir))

    File(dir, "manifest.json").writeText(
      "{\"formatVersion\":\"1.0\",\"files\":{\"../x\":{\"size\":3,\"sha256\":\"${sha(byteArrayOf(1, 2, 3))}\"}}}",
    )
    assertEquals(LexiconState.CORRUPT, OttomanLexiconPack.state(dir))
  }

  @Test
  fun pendingWithoutDigestEntryHasNoDownload() =
    runTest {
      // No Ottoman pack is published, so the lexicon waits for publication.
      assertFalse(OttomanPacks.lexiconReleased())
      assertTrue(OttomanPacks.lexiconReleased(listOf(OttomanReleaseFile(OttomanPacks.LEX_URL, OttomanPacks.LEX_SIZE_BYTES))))
      var called = false
      try {
        OttomanPacks.downloadLexicon({ _, _, _, _ -> called = true }, tmp.newFolder(), {})
        fail("an unpublished pack must not download")
      } catch (e: IllegalStateException) {
        assertFalse(called)
      }
    }
}
