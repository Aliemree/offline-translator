package dev.davidv.translator.library.ottoman

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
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
    folder: String = "",
  ): ByteArray {
    val list =
      manifestFiles.entries.joinToString(
        ",",
      ) { (name, bytes) -> "\"$name\":{\"size\":${bytes.size},\"sha256\":\"${sha(bytes)}\"}" }
    val manifest = "{\"formatVersion\":\"$format\",\"version\":\"t1\",\"files\":{$list}}"
    val out = java.io.ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
      zip.putNextEntry(ZipEntry("${folder}manifest.json"))
      zip.write(manifest.toByteArray())
      for ((name, bytes) in files) {
        zip.putNextEntry(ZipEntry("$folder$name"))
        zip.write(bytes)
      }
    }
    return out.toByteArray()
  }

  private val files = mapOf("records.bin" to byteArrayOf(1, 2, 3), "suffixes.tsv" to "a\tb\n".toByteArray())

  @Test
  fun downloaderFailureInstallsNothingThenManifestIsChecked() =
    runTest {
      val base = tmp.newFolder()
      val calls = ArrayList<String>()
      // The downloader (which checks the zip against the digest table) fails: nothing is installed.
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
      }, base, { progress += it }, released = true, expectedSha256 = sha(zip))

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
        }, base, {}, released = true, expectedSha256 = sha(bad))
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

  @Test
  fun releaseZipWithItsPackFolderInstalls() =
    runTest {
      // ota_lex_build writes every entry under the pack folder (ota_lex_v1/manifest.json, …).
      val base = tmp.newFolder()
      val zip = packZip(files, folder = "ota_lex_v1/")
      OttomanPacks.downloadLexicon({ _, target, _, _ ->
        target.parentFile!!.mkdirs()
        target.writeBytes(zip)
      }, base, {}, released = true, expectedSha256 = sha(zip))

      val dir = OttomanPacks.lexiconDir(base)!!
      assertEquals(LexiconState.INSTALLED, OttomanPacks.lexiconState(base))
      assertTrue(File(dir, "records.bin").isFile)
      assertFalse(File(dir, "ota_lex_v1").exists())
    }

  @Test
  fun zipWithAnotherDigestIsRefusedBeforeUnpacking() =
    runTest {
      // The digest table may lack the file: the pinned digest still decides.
      val base = tmp.newFolder()
      val zip = packZip(files)
      try {
        OttomanPacks.downloadLexicon({ _, target, _, _ ->
          target.parentFile!!.mkdirs()
          target.writeBytes(zip)
        }, base, {}, released = true)
        fail("a zip without the pinned digest must be refused")
      } catch (e: LexiconPackException) {
        assertEquals(LexiconState.CORRUPT, e.state)
      }
      assertNull(OttomanPacks.lexiconDir(base))
      assertFalse(File(OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID).parentFile, "${OttomanPacks.LEX_PACK_ID}.new").exists())
      assertFalse(File(OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID).parentFile, "${OttomanPacks.LEX_PACK_ID}.zip").exists())
    }

  @Test
  fun packUnpackingPastTheLimitIsRefused() =
    runTest {
      val base = tmp.newFolder()
      val target = OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID)
      target.parentFile!!.mkdirs()
      val zip = File(base, "big.zip")
      zip.writeBytes(packZip(files + ("filler.bin" to ByteArray(4096))))
      try {
        OttomanLexiconPack.install(zip, target, maxUnpackedBytes = 1024)
        fail("a pack unpacking past the limit must be refused")
      } catch (e: LexiconPackException) {
        assertEquals(LexiconState.CORRUPT, e.state)
      }
      assertFalse(target.exists())
      assertFalse(File(target.parentFile, "${target.name}.new").exists())
      OttomanLexiconPack.install(zip, target)
      assertEquals(LexiconState.INSTALLED, OttomanLexiconPack.state(target))
    }

  @Test
  fun builtReleaseZipInstalls() =
    runTest {
      // The zip ota_lex_build made for release, when given (local check; not in the repository). It
      // installs with the pinned digest, so the constants match the built file.
      val path = System.getenv("OKUMAHANE_OTA_LEX_ZIP")
      assumeTrue(path != null && File(path).isFile)
      assertEquals(OttomanPacks.LEX_SIZE_BYTES, File(path!!).length())
      val base = tmp.newFolder()
      OttomanPacks.downloadLexicon({ _, target, _, _ ->
        target.parentFile!!.mkdirs()
        File(path).copyTo(target, overwrite = true)
      }, base, {}, released = true)

      assertEquals(LexiconState.INSTALLED, OttomanPacks.lexiconState(base))
    }

  @Test
  fun manifestFieldsOfTheWrongTypeAreCorrupt() {
    val dir = OttomanPacks.packDir(tmp.newFolder(), OttomanPacks.LEX_PACK_ID)
    dir.mkdirs()
    File(dir, "records.bin").writeBytes(byteArrayOf(1, 2, 3))
    val good = "{\"size\":3,\"sha256\":\"${sha(byteArrayOf(1, 2, 3))}\"}"
    for (manifest in listOf(
      "{\"formatVersion\":{},\"files\":{\"records.bin\":$good}}",
      "{\"formatVersion\":[1],\"files\":{\"records.bin\":$good}}",
      "{\"formatVersion\":\"1.0\",\"files\":{\"records.bin\":{\"size\":[],\"sha256\":\"00\"}}}",
      "{\"formatVersion\":\"1.0\",\"files\":{\"records.bin\":{\"size\":3,\"sha256\":{}}}}",
      "{\"formatVersion\":\"1.0\",\"files\":[]}",
      "[]",
      "\"text\"",
    )) {
      File(dir, "manifest.json").writeText(manifest)
      assertEquals(manifest, LexiconState.CORRUPT, OttomanLexiconPack.state(dir))
    }
  }

  @Test
  fun damagedPackFoundByTheManagerIsRemovedAndNamed() =
    runTest {
      val base = tmp.newFolder()
      val dir = OttomanPacks.packDir(base, OttomanPacks.LEX_PACK_ID)
      dir.mkdirs()
      File(dir, "records.bin").writeBytes(byteArrayOf(1, 2, 3))
      File(dir, "manifest.json").writeText(
        "{\"formatVersion\":\"1.0\",\"files\":{\"records.bin\":{\"size\":3,\"sha256\":\"${sha(byteArrayOf(1, 2, 4))}\"}}}",
      )
      val lexicon = OttomanLexicon(base, "?")
      val downloads =
        OttomanLexiconDownloads(
          this,
          base,
          { _, _, _, _ -> },
          OttomanLexiconChanges(lexicon),
          ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

      assertEquals(LexiconState.MISSING, downloads.check())

      assertFalse(dir.exists())
      assertEquals(LexiconFailure.CORRUPT, downloads.state.value.failure)
    }

  @Test
  fun downloadFailuresAreNamedNotShownRaw() =
    runTest {
      val base = tmp.newFolder()
      val changes = OttomanLexiconChanges(OttomanLexicon(base, "?"))
      val io = UnconfinedTestDispatcher(testScheduler)
      // What the downloader leaves at the target: nothing (it throws), a newer format, or a zip
      // whose manifest does not match its files.
      val zips = listOf(null to LexiconFailure.DOWNLOAD, packZip(files, format = "2.0") to LexiconFailure.UNSUPPORTED)
      val mismatch = packZip(files, manifestFiles = files + ("records.bin" to byteArrayOf(9)))
      val cases =
        (zips + (mismatch to LexiconFailure.CORRUPT)).map { (zip, failure) ->
          val download: suspend (String, File, Long, (Long) -> Unit) -> Unit = { _, target, _, _ ->
            if (zip == null) throw IOException("digest mismatch")
            target.parentFile!!.mkdirs()
            target.writeBytes(zip)
          }
          Triple(download, zip?.let { sha(it) }.orEmpty(), failure)
        }
      for ((download, digest, failure) in cases) {
        val downloads =
          OttomanLexiconDownloads(this, base, download, changes, released = { true }, ioDispatcher = io, expectedSha256 = digest)
        downloads.start()
        advanceUntilIdle()
        // Unpacking runs on the real IO dispatcher.
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (downloads.state.value.progress != null) delay(10) } }
        assertEquals(LexiconDownload(failure = failure), downloads.state.value)
      }
    }

  @Test
  fun lexiconTextNamesOnlyThePackSources() {
    // The v1 pack's LICENSES/SOURCES.txt lists Turkish Wiktionary and OkumaHane's own closed-class
    // list and suffix table as word sources; Redhouse, Kâmûs and Ottoman2Turkish are not in it.
    val app = ApplicationProvider.getApplicationContext<android.content.Context>()
    for ((locale, wiktionary) in listOf(Locale.ENGLISH to "Wiktionary", Locale.forLanguageTag("tr") to "Vikisözlük")) {
      val config = android.content.res.Configuration(app.resources.configuration).apply { setLocale(locale) }
      val body = app.createConfigurationContext(config).getString(R.string.ota_lexicon_body)
      assertTrue(body, body.contains(wiktionary))
      assertTrue(body, body.contains("OkumaHane"))
      for (absent in listOf("Redhouse", "Kâmûs", "Kamus", "Ottoman2Turkish")) assertFalse(body, body.contains(absent))
    }
  }
}
