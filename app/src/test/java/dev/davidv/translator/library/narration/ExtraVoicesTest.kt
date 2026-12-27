package dev.davidv.translator.library.narration

import dev.davidv.translator.PackDigests
import dev.davidv.translator.library.ottoman.LexiconPackException
import dev.davidv.translator.library.ottoman.OttomanReleaseFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtraVoicesTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val antalia = ExtraVoices.ANTALIA

  private fun sha(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

  /** A pack zip of [antalia] in its release layout; [brokenSha] replaces one file's digest. */
  private fun packZip(
    target: File,
    brokenSha: String? = null,
  ): File {
    val files = antalia.files.associateWith { "$it-bytes".toByteArray() } + mapOf("LICENSE" to "Apache License".toByteArray())
    val entries =
      files.entries.joinToString(",") { (name, data) ->
        val digest = if (name == "flow.mnn" && brokenSha != null) brokenSha else sha(data)
        "\"$name\": {\"size\": ${data.size}, \"sha256\": \"$digest\"}"
      }
    val manifest = "{\"formatVersion\": \"1.0\", \"packId\": \"${antalia.packId}\", \"files\": {$entries}}"
    ZipOutputStream(target.outputStream()).use { zip ->
      (files + mapOf("manifest.json" to manifest.toByteArray())).forEach { (name, data) ->
        zip.putNextEntry(ZipEntry("antalia_tr_v1/$name"))
        zip.write(data)
        zip.closeEntry()
      }
    }
    return target
  }

  @Test
  fun installedPackIsListedForItsLanguageOnly() =
    runBlocking {
      val base = tmp.newFolder()
      assertFalse(ExtraVoices.installed(base, antalia))
      assertTrue(ExtraVoices.installedFor(base, "tr").isEmpty())

      ExtraVoices.install(packZip(tmp.newFile("pack.zip")), base, antalia)

      assertTrue(ExtraVoices.installed(base, antalia))
      assertEquals(listOf(antalia), ExtraVoices.installedFor(base, "tr"))
      assertTrue(ExtraVoices.installedFor(base, "en").isEmpty())
      assertEquals(File(base, "okumahane/tts/okumahane-tts-antalia-v1"), ExtraVoices.packDir(base, antalia))
      assertTrue(File(ExtraVoices.packDir(base, antalia), "LICENSE").isFile)
    }

  @Test
  fun packThatDoesNotMatchItsManifestIsNotInstalled() =
    runBlocking {
      val base = tmp.newFolder()
      try {
        ExtraVoices.install(packZip(tmp.newFile("pack.zip"), brokenSha = "0".repeat(64)), base, antalia)
        fail("a pack that does not match its manifest must not install")
      } catch (e: LexiconPackException) {
        assertFalse(ExtraVoices.installed(base, antalia))
      }
    }

  @Test
  fun deleteRemovesThePack() =
    runBlocking {
      val base = tmp.newFolder()
      ExtraVoices.install(packZip(tmp.newFile("pack.zip")), base, antalia)
      assertTrue(ExtraVoices.delete(base, antalia))
      assertFalse(ExtraVoices.installed(base, antalia))
      assertTrue(ExtraVoices.delete(base, antalia))
    }

  @Test
  fun antaliaAndEmaArePublishedAndSupertonicIsNotYet() {
    assertTrue(ExtraVoices.released(ExtraVoices.ANTALIA) && ExtraVoices.released(ExtraVoices.EMA))
    assertFalse(ExtraVoices.released(ExtraVoices.SUPERTONIC_MALE))
    assertFalse(ExtraVoices.released(ExtraVoices.SUPERTONIC_FEMALE))
    assertEquals(
      "https://github.com/Aliemree/offline-translator/releases/download/voices-tr-v2/supertonic_tr_v1.zip",
      ExtraVoices.SUPERTONIC_MALE.url,
    )
    assertTrue(ExtraVoices.released(antalia, listOf(OttomanReleaseFile(antalia.url, antalia.sizeBytes))))
    assertFalse(ExtraVoices.released(antalia, listOf(OttomanReleaseFile(antalia.url, 1L))))
    assertEquals("https://github.com/Aliemree/offline-translator/releases/download/voices-tr-v1/antalia_tr_v1.zip", antalia.url)
  }

  @Test
  fun unpublishedPackIsNotDownloaded() =
    runBlocking {
      var called = false
      try {
        ExtraVoices.download(antalia, { _, _, _, _ -> called = true }, tmp.newFolder(), {}, released = false)
        fail("an unpublished pack must not be downloaded")
      } catch (e: IllegalStateException) {
        assertFalse(called)
      }
    }

  @Test
  fun publishedPackDownloadInstallsAndRemovesTheZip() =
    runBlocking {
      val base = tmp.newFolder()
      var fetched: Triple<String, File, Long>? = null
      ExtraVoices.download(antalia, { url, target, bytes, onProgress ->
        fetched = Triple(url, target, bytes)
        packZip(target)
        onProgress(bytes)
      }, base, {}, released = true)

      val (url, zip, bytes) = fetched!!
      assertEquals(antalia.url, url)
      assertEquals(antalia.sizeBytes, bytes)
      assertFalse("the zip is removed after the install", zip.exists())
      assertTrue(ExtraVoices.installed(base, antalia))
    }

  @Test
  fun digestTableListsEveryStagedPack() {
    val table = PackDigests.parse(File("src/main/assets/pack_digests.json").readText())
    for (voice in ExtraVoices.ALL) {
      assertEquals(voice.packId, voice.sha256, table.expected(voice.url, voice.sizeBytes))
    }
    assertEquals(
      listOf(ExtraVoices.ANTALIA_PACK_ID, ExtraVoices.EMA_PACK_ID, ExtraVoices.SUPERTONIC_PACK_ID),
      ExtraVoices.PACKS.map { it.packId },
    )
  }

  @Test
  fun supertonicVoicesShareOnePack() =
    runBlocking {
      val male = ExtraVoices.SUPERTONIC_MALE
      val female = ExtraVoices.SUPERTONIC_FEMALE
      assertEquals(male.packId, female.packId)
      assertEquals(male.url, female.url)
      assertEquals(male.files, female.files)
      assertEquals(listOf("M1", "F1"), listOf(male.voiceName, female.voiceName))
      assertEquals(ExtraVoiceEngine.SUPERTONIC, female.engine)
      assertTrue("both voice styles are pack files", listOf("M1.json", "F1.json").all { it in male.files })

      // One installed pack gives both voices; removing it removes both.
      val base = tmp.newFolder()
      val dir = ExtraVoices.packDir(base, male).apply { mkdirs() }
      (male.files + "manifest.json").forEach { File(dir, it).writeText("x") }
      assertEquals(listOf(male, female), ExtraVoices.installedFor(base, "tr"))
      assertTrue(ExtraVoices.delete(base, female))
      assertFalse(ExtraVoices.installed(base, male))
    }

  @Test
  fun byPackFindsOnlyExtraVoices() {
    assertEquals(antalia, ExtraVoices.byPack(ExtraVoices.ANTALIA_PACK_ID))
    assertEquals(ExtraVoiceEngine.EMA, ExtraVoices.byPack(ExtraVoices.EMA_PACK_ID)?.engine)
    assertNull(ExtraVoices.byPack("tts-piper-tr-tr-dfki-medium"))
    assertNull(ExtraVoices.byPack(null))
    assertEquals(ExtraVoices.SUPERTONIC_MALE, ExtraVoices.byPack(ExtraVoices.SUPERTONIC_PACK_ID))
  }

  @Test
  fun byVoiceFindsTheNamedVoiceOfAPack() {
    assertEquals(ExtraVoices.SUPERTONIC_FEMALE, ExtraVoices.byVoice(ExtraVoices.SUPERTONIC_PACK_ID, "F1"))
    assertEquals(ExtraVoices.SUPERTONIC_MALE, ExtraVoices.byVoice(ExtraVoices.SUPERTONIC_PACK_ID, null))
    assertNull(ExtraVoices.byVoice(ExtraVoices.SUPERTONIC_PACK_ID, "F2"))
    assertNull(ExtraVoices.byVoice("tts-piper-tr-tr-dfki-medium", "dfki"))
  }
}
