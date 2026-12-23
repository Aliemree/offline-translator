package dev.davidv.translator

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CatalogIndexCacheTest {
  private val dir = Files.createTempDirectory("catalog-index").toFile()
  private val disk = File(dir, "index_v7.json")
  private var bundledReads = 0
  private var diskReads = 0
  private var selections = 0

  private val cache =
    CatalogIndexCache(
      readBundled = {
        bundledReads++
        "bundled"
      },
      diskFile = { disk },
      select = { bundled, downloaded ->
        selections++
        downloaded ?: bundled
      },
      readDisk = { file ->
        diskReads++
        file.takeIf(File::exists)?.readText()
      },
    )

  @After
  fun tearDown() {
    dir.deleteRecursively()
  }

  @Test
  fun unchangedFileAndRevisionReuseTheSelection() {
    disk.writeText("downloaded")
    val first = cache.json(revision = 1)
    repeat(5) { assertSame(first, cache.json(revision = 1)) }

    assertEquals("downloaded", first)
    assertEquals(1, bundledReads)
    assertEquals(1, diskReads)
    assertEquals(1, selections)
  }

  @Test
  fun rewrittenFileIsReadAgain() {
    disk.writeText("first")
    assertEquals("first", cache.json(revision = 1))

    disk.writeText("second, longer")
    assertEquals("second, longer", cache.json(revision = 1))
    assertEquals(2, diskReads)
    assertEquals(1, bundledReads)
  }

  @Test
  fun newRevisionSelectsAgainEvenWhenTheFileLooksTheSame() {
    disk.writeText("same")
    val stamp = disk.lastModified()
    cache.json(revision = 1)

    disk.writeText("SAME")
    disk.setLastModified(stamp)
    assertEquals("same", cache.json(revision = 1))
    assertEquals("SAME", cache.json(revision = 2))
  }

  @Test
  fun removedFileFallsBackToTheBundledIndex() {
    disk.writeText("downloaded")
    cache.json(revision = 1)

    disk.delete()
    assertEquals("bundled", cache.json(revision = 1))
    assertEquals(1, bundledReads)
  }
}
