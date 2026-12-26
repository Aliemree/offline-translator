package dev.davidv.translator.licenses

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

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
      assertTrue("${item.id}: blank name", item.name.isNotBlank())
      assertFalse("${item.id}: missing Turkish or English note", item.note.isNullOrBlank() || item.noteEn.isNullOrBlank())
      assertTrue("${item.id}: source is not a URL", item.source.startsWith("https://"))
      val text = LicenseIndex.loadText(context.assets, item)
      assertTrue("${item.id}: license text too short", text.trim().length >= 200)
    }
  }

  @Test
  fun everyOttomanPackModelIsListed() {
    // The printed-page recognizer is a model the app runs when its pack is installed, so it is
    // listed like the dictionary pack, with the licence its source states.
    val kraken = items.single { it.id == "ota-rec-kraken" }
    assertEquals("CC0-1.0", kraken.license)
    assertTrue(kraken.verified)
    assertTrue(kraken.source, kraken.source.contains("zenodo.org/records/7050270"))
    assertTrue(LicenseIndex.loadText(context.assets, kraken).contains("CC0 1.0 Universal"))
    assertTrue(items.any { it.id == "ota-lex-wiktionary" })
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
      assertTrue("${item.id}: unverified item must not name a license", item.license.isBlank())
      assertTrue("${item.id}: missing 'Lisans doğrulanamadı: ${item.id}' in DECISIONS", "Lisans doğrulanamadı: ${item.id}" in decisions)
    }
    items.filter { it.verified }.forEach { item ->
      assertTrue("${item.id}: verified item needs a license name", item.license.isNotBlank())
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
    assertEquals("GPL-2.0-or-later", items.first { it.id == "slimt" }.license)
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
    assertEquals(emptyList<String>(), item.natives)
    assertEquals(null, item.noteFor("en"))
  }

  @Test
  fun noteFollowsUiLanguage() {
    val item =
      LicenseIndex
        .parse(
          """{"version":1,"items":[{"id":"a","name":"A","license":"MIT","source":"https://x","verified":true,
            "note":"Türkçe","note_en":"English"}]}""",
        ).single()
    assertEquals("Türkçe", item.noteFor("tr"))
    assertEquals("English", item.noteFor("en"))
    assertEquals("English", item.noteFor("de"))
  }

  @Test
  fun everyNativeLibraryListed() {
    val build = repoFile("app/build.gradle.kts").readText()
    val fromBuild = Regex(""""(lib[\w+.-]+\.so)"""").findAll(build).map { it.groupValues[1] }.toSet()
    val jniLibs = listOf(File("src/main/jniLibs"), File("app/src/main/jniLibs")).firstOrNull(File::isDirectory)
    val built = jniLibs?.walk()?.filter { it.isFile && it.name.endsWith(".so") }?.map { it.name }?.toSet().orEmpty()
    val fromAars = aarNativeLibraries()
    val shipped = fromBuild + built + fromAars.keys
    assertTrue("no native libraries found in app/build.gradle.kts", "libbindings.so" in shipped)
    val claimed = items.flatMap { it.natives }.toSet()
    val missing = shipped - claimed
    val origins = missing.map { lib -> fromAars[lib]?.let { "$lib ($it)" } ?: lib }
    assertTrue("native libraries without a license entry (add them to an item's natives): $origins", missing.isEmpty())
  }

  /**
   * Native libraries packaged from runtime AARs, keyed by file name with the artifact that ships
   * them. Every cached version of each artifact in expected-artifacts.txt is read, so a library
   * added by a dependency update fails [everyNativeLibraryListed] until an entry claims it.
   * expected-artifacts.txt carries no versions, so an older cached version is read too; a library
   * only that version ships then also needs an entry. This errs on the strict side on purpose: no
   * shipped library can go unlisted, and a stale cache entry is cleared by deleting it.
   */
  private fun aarNativeLibraries(): Map<String, String> {
    // The test JVM's user.home points at the Robolectric home, so Gradle passes its own user home.
    val gradleHome =
      System.getProperty("okumahane.gradleUserHome")?.let(::File)
        ?: System.getenv("GRADLE_USER_HOME")?.let(::File)
        ?: error("okumahane.gradleUserHome is not set; run the test through Gradle")
    val cache = File(gradleHome, "caches/modules-2/files-2.1")
    assertTrue("Gradle module cache not found at $cache", cache.isDirectory)
    val found = mutableMapOf<String, String>()
    var aars = 0
    expectedArtifacts().forEach { coordinate ->
      val (group, artifact) = coordinate.split(':', limit = 2)
      File(cache, "$group/$artifact").walk().filter { it.isFile && it.name.endsWith(".aar") }.forEach { aar ->
        aars++
        ZipFile(aar).use { zip ->
          zip.entries().asSequence()
            .map { it.name }
            .filter { it.startsWith("jni/") && it.endsWith(".so") }
            .forEach { found.putIfAbsent(it.substringAfterLast('/'), coordinate) }
        }
      }
    }
    assertTrue("no runtime AARs found in $cache", aars >= 50)
    assertEquals("JNA AAR not read from $cache", "net.java.dev.jna:jna", found["libjnidispatch.so"])
    return found
  }

  @Test
  fun aggregateCrateLabelNamesEveryCrateLicense() {
    val declared =
      rustCrateSections().values
        .map { it.license }
        .filterNot { "no license field" in it }
        .flatMap { it.split(Regex("""\s+OR\s+|\s+AND\s+|/|\(|\)""")) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toSet()
    assertTrue("too few license identifiers read from rust-crates.txt: $declared", declared.size >= 5)
    val label = items.first { it.id == "rust-crates" }.license
    val named = label.substringBefore(" (").split(',').map(String::trim).toSet()
    val missing = declared - named
    assertTrue("rust-crates license label does not name $missing", missing.isEmpty())
  }

  @Test
  fun aggregateCratesWithoutLicenseHaveUnverifiedEntry() {
    val sections = rustCrateSections().filterValues { it.license.contains("no license field") }
    val noLicense = sections.keys.map { it.substringBefore(' ') }
    assertTrue("expected tarkka without a license field", "tarkka" in noLicense)
    REPO_LICENSED.forEach { (crate, owner) ->
      assertTrue("reviewed exception $crate now has a license field", crate in noLicense)
      assertTrue("$owner must be a verified entry", items.any { it.id == owner && it.verified })
      val body = sections.entries.first { it.key.substringBefore(' ') == crate }.value.body
      assertTrue("$crate section must carry its repository LICENSE", "--- " in body && "LICENSE" in body)
    }
    val aggregate = items.first { it.id == "rust-crates" }
    val unverified = items.filterNot { it.verified }
    noLicense.filterNot { it in REPO_LICENSED }.forEach { crate ->
      val family = crate.substringBefore('_')
      assertTrue(
        "$crate has no license field but no unverified entry names it",
        unverified.any { it.id == family || it.name.contains(family, ignoreCase = true) },
      )
      assertTrue("rust-crates note must open with the $crate exception", aggregate.note.orEmpty().substringBefore('.').contains(crate))
      assertTrue("rust-crates note_en must open with the $crate exception", aggregate.noteEn.orEmpty().substringBefore('.').contains(crate))
    }
  }

  @Test
  fun rustCratesMatchCargoLock() {
    val recorded =
      javaClass.classLoader!!
        .getResourceAsStream("licenses/rust-crates-lock.txt")!!
        .bufferedReader()
        .readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .associate { line -> line.substringBefore(' ') to line.substringAfter(' ') }
    assertEquals(
      setOf("app/src/main/bindings/Cargo.lock", "app/src/main/model-converter/Cargo.lock"),
      recorded.keys,
    )
    val locked = mutableSetOf<String>()
    recorded.forEach { (path, sha) ->
      val lock = repoFile(path)
      assertEquals("$path changed: regenerate with tools/licenses/rust-crates.py", sha, sha256(lock.readBytes()))
      Regex("""\[\[package]]\s*\nname = "([^"]+)"\s*\nversion = "([^"]+)"""")
        .findAll(lock.readText())
        .forEach { locked += "${it.groupValues[1]} ${it.groupValues[2]}" }
    }
    val listed = rustCrateSections().keys
    assertTrue("rust-crates.txt lists too few crates", listed.size >= 300)
    val unknown = listed.filterNot { it in locked }
    assertTrue("rust-crates.txt lists crates not in any Cargo.lock: $unknown", unknown.isEmpty())
  }

  @Test
  fun noticeLicensedCratesCarryCopyrightLine() {
    val notice = setOf("MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC")
    val holder = Regex("""(?im)^.*(copyright\s*(\(c\)|©|\d)|©\s*\d|\(c\)\s*\d)""")
    val checked =
      rustCrateSections().filter { (_, section) ->
        val alternatives = section.license.split(Regex("""\s+OR\s+|/""")).map(String::trim)
        alternatives.all { it in notice }
      }
    assertTrue("no MIT/BSD-only crates found", checked.size >= 20)
    val missing = checked.filter { (crate, section) -> crate !in NO_HOLDER_LINE && !holder.containsMatchIn(section.body) }.keys
    assertTrue("MIT/BSD/ISC crates without a copyright line in rust-crates.txt: $missing", missing.isEmpty())
    val stale = NO_HOLDER_LINE.filterNot { it in checked.keys }
    assertTrue("reviewed exceptions no longer in rust-crates.txt: $stale", stale.isEmpty())
  }

  private class CrateSection(
    val license: String,
    val body: String,
  )

  /** Sections of rust-crates.txt keyed by "name version", each with its declared license and text. */
  private fun rustCrateSections(): Map<String, CrateSection> {
    val text = context.assets.open("licenses/rust-crates.txt").bufferedReader().use { it.readText() }
    val rule = "=".repeat(66)
    val header = Regex("^$rule\\n(\\S+ \\S+) — (.+)\\n$rule\\n", RegexOption.MULTILINE)
    val matches = header.findAll(text).toList()
    return matches
      .mapIndexed { i, match ->
        val end = if (i + 1 < matches.size) matches[i + 1].range.first else text.length
        match.groupValues[1] to CrateSection(match.groupValues[2], text.substring(match.range.last + 1, end))
      }.toMap()
  }

  private fun sha256(bytes: ByteArray): String =
    java.security.MessageDigest
      .getInstance("SHA-256")
      .digest(bytes)
      .joinToString("") { "%02x".format(it) }

  private companion object {
    /**
     * Crates with no Cargo.toml license field whose repository root LICENSE covers them, mapped
     * to the verified entry for that repository; rust-crates.txt carries that LICENSE file.
     */
    val REPO_LICENSED = mapOf("translator-convert" to "translator-rs")

    /**
     * MIT crates whose source has no copyright holder line; the license file (or the Cargo.toml
     * license field) is shipped as published, with the Cargo.toml authors where listed.
     */
    val NO_HOLDER_LINE = setOf("mucab 0.1.0", "piper-rs 0.1.9", "seahash 4.1.0", "winnow 0.7.15", "winnow 1.0.4", "zmij 1.0.23")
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
