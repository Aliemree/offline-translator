package dev.davidv.translator

import dev.davidv.translator.library.narration.ExtraVoices
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.scan.lexicon.TurkishWordListPack
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Keeps the shipped digest table in step with the bundled catalog. */
class PackDigestTableTest {
  private fun asset(name: String): String =
    listOf("src/main/assets/$name", "app/src/main/assets/$name")
      .map(::File)
      .first(File::isFile)
      .readText()

  private val packs: JsonObject = Json.parseToJsonElement(asset("index_v7.json")).jsonObject["packs"]!!.jsonObject
  private val tableJson = asset("pack_digests.json")
  private val rows: List<JsonObject> =
    Json
      .parseToJsonElement(tableJson)
      .jsonObject["files"]!!
      .jsonArray
      .map { it.jsonObject }

  private val catalogSizes: Map<String, Long> =
    packs.values
      .flatMap { (it.jsonObject["files"] as JsonArray).map { file -> file.jsonObject } }
      .associate { it["url"]!!.jsonPrimitive.content to it["sizeBytes"]!!.jsonPrimitive.long }

  private val requiredPacks =
    listOf(
      "translate-en-tr",
      "translate-tr-en",
      "dict-tr",
      "tts-piper-tr-tr-dfki-medium",
      "tts-espeak-dict-tr",
      "ocr-ppocr-detector",
      "ocr-ppocr-latin",
      "support-doc_detect-v1",
    )

  private fun closure(roots: List<String>): Set<String> {
    val seen = linkedSetOf<String>()
    val stack = ArrayDeque(roots)
    while (stack.isNotEmpty()) {
      val id = stack.removeLast()
      if (!seen.add(id)) continue
      val pack = packs[id]?.jsonObject ?: error("catalog has no pack $id")
      (pack["dependsOn"] as? JsonArray)?.forEach { stack.addLast(it.jsonPrimitive.content) }
    }
    return seen
  }

  /**
   * The app's own release files: the Turkish word list, every published Ottoman pack file and every
   * extra voice pack. A voice pack is listed before it is published, so the download that follows
   * its publication is checked against the digest of the staged file. Only the project's release
   * URL prefix is accepted here.
   */
  private val appOwnedFiles: List<Pair<String, Long>> =
    listOf(TurkishWordListPack.URL to TurkishWordListPack.SIZE_BYTES) +
      OttomanPacks.RELEASED_FILES.map { it.url to it.sizeBytes } +
      ExtraVoices.PACKS.map { it.url to it.sizeBytes }

  @Test
  fun everyTableEntryExistsInCatalogWithSameSize() {
    assertTrue(rows.isNotEmpty())
    val owned = appOwnedFiles.toMap()
    for (row in rows) {
      val url = row["url"]!!.jsonPrimitive.content
      val size = row["sizeBytes"]!!.jsonPrimitive.long
      val expected = catalogSizes[url] ?: owned[url]
      assertEquals("$url is neither in the catalog nor an app-owned release file", expected, size)
    }
  }

  // The app's own packs come from the project's releases, not from the catalog; their size and
  // digest are pinned in the table and in the code that downloads them.
  @Test
  fun appReleaseEntriesAreTheAppsOwnPacks() {
    val releaseRows = rows.filter { it["url"]!!.jsonPrimitive.content.startsWith(APP_RELEASES) }
    assertEquals(
      appOwnedFiles.sortedBy { it.first },
      releaseRows.map { it["url"]!!.jsonPrimitive.content to it["sizeBytes"]!!.jsonPrimitive.long }.sortedBy { it.first },
    )
  }

  @Test
  fun appOwnedOttomanPackUrlsWhitelisted() {
    assertEquals(APP_RELEASES, OttomanPacks.RELEASES)
    for ((url, size) in appOwnedFiles) {
      assertTrue(url, url.startsWith(APP_RELEASES))
      assertTrue(url, url !in catalogSizes)
      assertTrue(url, size > 0)
    }
    // A table row outside the catalog must be on the app-owned list.
    val owned = appOwnedFiles.map { it.first }.toSet()
    for (row in rows) {
      val url = row["url"]!!.jsonPrimitive.content
      assertTrue(url, url in catalogSizes || url in owned)
    }
  }

  // The published Kraken pack is pinned at the digest a fresh download of it matched; the
  // unpublished lexicon pack has no row, so no download of it can pass the table.
  @Test
  fun krakenPackIsPinnedAndTheLexiconIsNotListed() {
    val kraken = rows.single { it["url"]!!.jsonPrimitive.content == OttomanPacks.KRAKEN_URL }
    assertEquals(OttomanPacks.KRAKEN_SIZE_BYTES, kraken["sizeBytes"]!!.jsonPrimitive.long)
    assertEquals("0229f61b470f8b325d924dfb445d9f51d8b6723d06f23590523255cee5e8f8dd", kraken["sha256"]!!.jsonPrimitive.content)
    assertTrue(rows.none { it["url"]!!.jsonPrimitive.content == OttomanPacks.LEX_URL })
  }

  @Test
  fun coversArabicOcrPack() {
    val table = PackDigests.parse(tableJson)
    for (id in closure(listOf(OttomanPacks.CATALOG_ARABIC_PACK_ID))) {
      for (file in (packs[id]!!.jsonObject["files"] as JsonArray).map { it.jsonObject }) {
        val url = file["url"]!!.jsonPrimitive.content
        assertTrue("$id: $url", table.expected(url, file["sizeBytes"]!!.jsonPrimitive.long) != null)
      }
    }
    val arabic =
      (packs[OttomanPacks.CATALOG_ARABIC_PACK_ID]!!.jsonObject["files"] as JsonArray).map {
        it.jsonObject["sizeBytes"]!!.jsonPrimitive.long
      }
    assertEquals(listOf(2_178_136L, 2_369L), arabic)
  }

  private companion object {
    const val APP_RELEASES = "https://github.com/Aliemree/offline-translator/releases/download/"
  }

  @Test
  fun coversEveryFileOfRequiredPacks() {
    val table = PackDigests.parse(tableJson)
    val packIds = closure(requiredPacks)
    assertTrue("espeak core comes in through the voice", "tts-espeak-core-v1" in packIds)
    for (id in packIds) {
      for (file in (packs[id]!!.jsonObject["files"] as JsonArray).map { it.jsonObject }) {
        val url = file["url"]!!.jsonPrimitive.content
        val size = file["sizeBytes"]!!.jsonPrimitive.long
        assertTrue("$id: $url", table.expected(url, size) != null)
      }
    }
  }

  @Test
  fun allDigestsAre64LowercaseHex() {
    val hex = Regex("^[0-9a-f]{64}$")
    for (row in rows) assertTrue(row.toString(), hex.matches(row["sha256"]!!.jsonPrimitive.content))
  }

  @Test
  fun urlsAreHttpsAndUnique() {
    val urls = rows.map { it["url"]!!.jsonPrimitive.content }
    assertEquals(urls.size, urls.toSet().size)
    assertTrue(urls.all { it.startsWith("https://") })
    assertEquals(urls.sorted(), urls)
  }
}
