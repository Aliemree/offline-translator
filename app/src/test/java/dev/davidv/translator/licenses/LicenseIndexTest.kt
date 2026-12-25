package dev.davidv.translator.licenses

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Keeps the in-app license inventory complete and honest: every entry has its original license
 * text in the APK, every Gradle runtime artifact belongs to an entry, and every entry whose
 * license could not be read from its source is flagged and recorded in DECISIONS.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LicenseIndexTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val items: List<LicenseItem> by lazy { LicenseIndex.load(context.assets) }

  private fun repoFile(path: String): File =
    listOf(File(path), File("../$path"))
      .firstOrNull(File::isFile)
      ?: error("missing $path")

  private fun expectedArtifacts(): List<String> =
    javaClass.classLoader!!
      .getResourceAsStream("licenses/expected-artifacts.txt")!!
      .bufferedReader()
      .readLines()
      .map(String::trim)
      .filter { it.isNotEmpty() && !it.startsWith("#") }

  @Test
  fun everyItemHasTextAsset() {
    assertTrue("inventory is empty", items.size >= 20)
    assertEquals("duplicate ids", items.size, items.map { it.id }.toSet().size)
    items.forEach { item ->
      assertTrue("${item.id}: blank name or license", item.name.isNotBlank() && item.license.isNotBlank())
      assertTrue("${item.id}: source is not a URL", item.source.startsWith("https://"))
      val text = LicenseIndex.loadText(context.assets, item)
      assertTrue("${item.id}: license text too short", text.trim().length >= 200)
    }
  }

  @Test
  fun everyGradleRuntimeArtifactListed() {
    val artifacts = expectedArtifacts()
    assertTrue("expected-artifacts.txt is empty", artifacts.size >= 100)
    val missing = artifacts.filter { LicenseIndex.ownerOf(items, it) == null }
    assertTrue("runtime artifacts without a license entry: $missing", missing.isEmpty())
  }

  @Test
  fun everyDeclaredDependencyIsInExpectedArtifacts() {
    val aliases = libraryAliases(repoFile("gradle/libs.versions.toml").readText())
    val build = repoFile("app/build.gradle.kts").readText()
    val declared =
      Regex("""^\s*implementation\((.+)\)\s*$""", RegexOption.MULTILINE)
        .findAll(build)
        .map { it.groupValues[1].trim() }
        .filterNot { it.startsWith("platform(") }
        .map { dep ->
          if (dep.startsWith("libs.")) {
            aliases[dep.removePrefix("libs.").replace('.', '-')] ?: error("unknown alias $dep")
          } else {
            dep.trim('"').split(':').take(2).joinToString(":")
          }
        }.toList()
    assertTrue("no implementation dependencies parsed", declared.size >= 20)
    val expected = expectedArtifacts().toSet()
    val stale = declared.filterNot { it in expected }
    assertTrue("regenerate licenses/expected-artifacts.txt (tools/licenses/runtime-artifacts.sh): $stale", stale.isEmpty())
  }

  @Test
  fun unverifiedItemsFlagged() {
    val unverified = items.filterNot { it.verified }
    val decisions = repoFile("docs/DECISIONS.md").readText()
    unverified.forEach { item ->
      assertFalse("${item.id}: unverified item needs a note for the user", item.note.isNullOrBlank())
      assertTrue(
        "${item.id}: unverified item must say so in its license field",
        item.license.contains("doğrulanamadı", ignoreCase = true),
      )
      assertTrue("${item.id}: missing 'Lisans doğrulanamadı: ${item.id}' in DECISIONS", "Lisans doğrulanamadı: ${item.id}" in decisions)
    }
    items.filter { it.verified }.forEach { item ->
      assertFalse("${item.id}: verified item says unverified", item.license.contains("doğrulanamadı", ignoreCase = true))
    }
  }

  @Test
  fun specComponentsArePresent() {
    val ids = items.map { it.id }.toSet()
    listOf(
      "okumahane",
      "translator-rs",
      "mupdf",
      "firefox-translations-models",
      "paddleocr",
      "mnn",
      "piper-tr-dfki",
      "espeak-ng",
      "androidx",
      "ucrop",
      "jna",
      "wiktionary-dictionaries",
      "adblock-lists",
      "docaligner-weights",
      "hunspell-tr",
      "lopdf",
      "fax",
      "fst",
      "ota-lex-wiktionary",
    ).forEach { assertTrue("missing $it", it in ids) }
    assertEquals("AGPL-3.0", items.first { it.id == "mupdf" }.license)
    assertEquals("CC-BY-NC-SA-4.0", items.first { it.id == "piper-tr-dfki" }.license)
  }

  @Test
  fun patternsMatchWholeCoordinates() {
    assertTrue(LicenseIndex.matches("androidx.*", "androidx.room:room-runtime"))
    assertTrue(LicenseIndex.matches("org.jetbrains.kotlin:*", "org.jetbrains.kotlin:kotlin-stdlib"))
    assertFalse(LicenseIndex.matches("org.jetbrains.kotlin:*", "org.jetbrains.kotlinx:kotlinx-coroutines-core"))
    assertFalse(LicenseIndex.matches("com.github.yalantis:ucrop", "com.github.yalantis:ucrop-extra"))
  }

  @Test
  fun parseAcceptsOptionalFields() {
    val parsed =
      LicenseIndex.parse(
        """{"version":1,"items":[{"id":"a","name":"A","license":"MIT","source":"https://x","verified":true}]}""",
      )
    val item = parsed.single()
    assertEquals("a", item.text)
    assertEquals(emptyList<String>(), item.artifacts)
    assertNotNull(item)
  }

  private fun libraryAliases(toml: String): Map<String, String> {
    val section = toml.substringAfter("[libraries]").substringBefore("\n[")
    return section
      .lines()
      .mapNotNull { line ->
        val alias = line.substringBefore('=').trim()
        if (alias.isEmpty() || line.isBlank()) return@mapNotNull null
        val module = Regex("""module\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)
        val group = Regex("""group\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)
        val name = Regex("""name\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)
        val coordinate = module ?: if (group != null && name != null) "$group:$name" else return@mapNotNull null
        alias to coordinate
      }.toMap()
  }
}
