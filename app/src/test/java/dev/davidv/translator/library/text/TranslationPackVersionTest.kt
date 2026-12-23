package dev.davidv.translator.library.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TranslationPackVersionTest {
  @get:Rule
  val folder = TemporaryFolder()

  private val baseDir: File get() = folder.root

  private fun pack(
    from: String,
    to: String,
    url: String = "v1",
  ): String {
    val code = "$from$to"
    val files =
      listOf("model.$code.bin", "vocab.$code.spm").joinToString(",") { name ->
        """{"name":"$name","sizeBytes":10,"installPath":"bin/$name","url":"https://example.invalid/$url/$name"}"""
      }
    return """"translate-$from-$to":{"feature":"translation","from":"$from","to":"$to","files":[$files]}"""
  }

  private fun index(vararg packs: String) = """{"formatVersion":7,"generatedAt":1,"packs":{${packs.joinToString(",")}}}"""

  private fun install(
    from: String,
    to: String,
    size: Int = 10,
  ) {
    val code = "$from$to"
    for (name in listOf("model.$code.bin", "vocab.$code.spm")) {
      File(baseDir, "bin/$name").apply {
        parentFile.mkdirs()
        writeBytes(ByteArray(size))
      }
    }
  }

  private val catalog = index(pack("en", "tr"), pack("de", "en"), pack("fr", "en"))

  private fun version(
    from: String,
    json: String = catalog,
  ) = TranslationPackVersion.of(json, baseDir, from, "tr")

  @Test
  fun directPairDependsOnItsOwnFilesOnly() {
    install("en", "tr")
    install("fr", "en")
    val before = version("en")
    install("fr", "en", size = 20)
    assertEquals(before, version("en"))
    install("en", "tr", size = 20)
    assertNotEquals(before, version("en"))
  }

  @Test
  fun pivotPairDependsOnBothLegs() {
    install("en", "tr")
    install("de", "en")
    val before = version("de")
    assertNotEquals(TranslationPackVersion.NOT_INSTALLED, before)
    install("de", "en", size = 20)
    val afterFirstLeg = version("de")
    assertNotEquals(before, afterFirstLeg)
    install("en", "tr", size = 30)
    assertNotEquals(afterFirstLeg, version("de"))
  }

  @Test
  fun refreshedCatalogDoesNotChangeTheVersionBeforeNewFilesArrive() {
    install("en", "tr")
    val before = version("en")
    val refreshed = index(pack("en", "tr", url = "v2"), pack("de", "en", url = "v2"), pack("fr", "en"))
    assertEquals(before, version("en", refreshed))
  }

  @Test
  fun missingLegIsNotInstalled() {
    install("en", "tr")
    assertEquals(TranslationPackVersion.NOT_INSTALLED, version("de"))
    assertEquals(TranslationPackVersion.NOT_INSTALLED, version("it"))
    assertEquals(TranslationPackVersion.NOT_INSTALLED, version("en", "not json"))
  }
}
