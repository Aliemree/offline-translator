package dev.davidv.translator.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class TempFileJanitorTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private val now = 10_000_000_000L
  private val day = 24 * 3_600_000L

  private fun file(
    parent: File,
    name: String,
    ageMs: Long,
  ): File {
    parent.mkdirs()
    return File(parent, name).apply {
      writeText(name)
      setLastModified(now - ageMs)
    }
  }

  @Test
  fun sweepDeletesOnlyOldFilesUnderRoot() {
    val root = File(tmp.root, "okumahane-tmp")
    val oldA = file(root, "a.bin", day + 1_000)
    val oldB = file(File(root, "nested"), "b.bin", 3 * day)
    val fresh = file(root, "c.bin", 1_000)
    val outside = file(File(tmp.root, "other"), "d.bin", 5 * day)

    val deleted = TempFileJanitor(root, clock = { now }).sweep()

    assertEquals(2, deleted)
    assertFalse(oldA.exists())
    assertFalse(oldB.exists())
    assertTrue(fresh.exists())
    assertTrue(outside.exists())
    assertTrue(root.isDirectory)
  }

  @Test
  fun newFileIsUnderRoot() {
    val root = File(tmp.root, "okumahane-tmp")
    val janitor = TempFileJanitor(root, clock = { now })

    val a = janitor.newFile("import", ".jpg")
    val b = janitor.newFile("import", ".jpg")

    assertEquals(root.canonicalFile, a.canonicalFile.parentFile)
    assertTrue(a.name.startsWith("import") && a.name.endsWith(".jpg"))
    assertTrue(a.exists())
    assertFalse(a == b)
  }

  @Test
  fun sweepDoesNotFollowLinksOutOfRoot() {
    val root = File(tmp.root, "okumahane-tmp").apply { mkdirs() }
    val outsideDir = File(tmp.root, "outside")
    val outsideFile = file(outsideDir, "keep.bin", 5 * day)
    Files.createSymbolicLink(File(root, "dir-link").toPath(), outsideDir.toPath())
    Files.createSymbolicLink(File(root, "file-link").toPath(), outsideFile.toPath())

    TempFileJanitor(root, clock = { now }).sweep()

    assertTrue(outsideFile.exists())
    assertEquals("keep.bin", outsideFile.readText())
  }

  @Test
  fun sweepOfMissingRootDeletesNothing() {
    val root = File(tmp.root, "absent")

    assertEquals(0, TempFileJanitor(root, clock = { now }).sweep())
  }
}
