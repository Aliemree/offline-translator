package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogSelectionTest {
  private fun catalog(
    formatVersion: Int,
    generatedAt: Long,
  ): String = """{"formatVersion":$formatVersion,"generatedAt":$generatedAt,"packs":{}}"""

  private val bundled = catalog(formatVersion = 7, generatedAt = 200)

  @Test
  fun newerBundledWinsOverOlderDisk() {
    assertEquals(bundled, selectCatalogJson(bundled, catalog(formatVersion = 7, generatedAt = 100)))
  }

  @Test
  fun diskWinsWhenAtLeastAsNew() {
    val sameAge = catalog(formatVersion = 7, generatedAt = 200)
    val newer = catalog(formatVersion = 7, generatedAt = 300)

    assertEquals(sameAge, selectCatalogJson(bundled, sameAge))
    assertEquals(newer, selectCatalogJson(bundled, newer))
  }

  @Test
  fun malformedDiskFallsBackToBundled() {
    assertEquals(bundled, selectCatalogJson(bundled, "{not json"))
    assertEquals(bundled, selectCatalogJson(bundled, """{"formatVersion":7}"""))
    assertEquals(bundled, selectCatalogJson(bundled, "[]"))
  }

  @Test
  fun oldFormatDiskFallsBackToBundled() {
    assertEquals(bundled, selectCatalogJson(bundled, catalog(formatVersion = 5, generatedAt = 900)))
  }

  @Test
  fun missingDiskUsesBundled() {
    assertEquals(bundled, selectCatalogJson(bundled, null))
  }

  @Test
  fun validDiskWinsOverInvalidBundled() {
    val disk = catalog(formatVersion = 7, generatedAt = 1)

    assertEquals(disk, selectCatalogJson("{broken", disk))
  }
}
