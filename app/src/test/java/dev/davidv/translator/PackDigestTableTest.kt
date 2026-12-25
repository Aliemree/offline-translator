package dev.davidv.translator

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

  @Test
  fun everyTableEntryExistsInCatalogWithSameSize() {
    assertTrue(rows.isNotEmpty())
    for (row in rows) {
      val url = row["url"]!!.jsonPrimitive.content
      if (url.startsWith(APP_RELEASES)) continue
      assertEquals(url, catalogSizes[url], row["sizeBytes"]!!.jsonPrimitive.long)
    }
  }

  // The app's own packs come from the project's releases, not from the catalog; their size and
  // digest are pinned in the table and in the code that downloads them.
  @Test
  fun appReleaseEntriesAreTheAppsOwnPacks() {
    val releaseRows = rows.filter { it["url"]!!.jsonPrimitive.content.startsWith(APP_RELEASES) }
    assertEquals(
      listOf(TurkishWordListPack.URL to TurkishWordListPack.SIZE_BYTES),
      releaseRows.map { it["url"]!!.jsonPrimitive.content to it["sizeBytes"]!!.jsonPrimitive.long },
    )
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
