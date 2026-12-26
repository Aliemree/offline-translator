package dev.davidv.translator.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DiskSpaceTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun downloadNeedsTenPercentPlus100Mb() {
    val pack = 200L * MB
    // 200 MB × 1.1 + 100 MB = 320 MB.
    assertTrue(canDownload(usableBytes = 320L * MB, packBytes = pack))
    assertFalse(canDownload(usableBytes = 320L * MB - 1, packBytes = pack))
    assertFalse("the 10 % margin is required", canDownload(usableBytes = 300L * MB, packBytes = pack))
    // A tiny pack still needs the 100 MB headroom.
    assertFalse(canDownload(usableBytes = 100L * MB, packBytes = 1))
    assertTrue(canDownload(usableBytes = 101L * MB, packBytes = 1))
    // Unknown sizes are never negative headroom.
    assertTrue(canDownload(usableBytes = 100L * MB, packBytes = 0))
    assertFalse(canDownload(usableBytes = 0, packBytes = 0))
  }

  @Test
  fun hugeCatalogSizeIsRefusedNotOverflowed() {
    assertFalse(canDownload(usableBytes = Long.MAX_VALUE, packBytes = Long.MAX_VALUE))
    // Without the guard this size wraps the margin sum to a negative number, which any space passes.
    assertFalse(canDownload(usableBytes = Long.MAX_VALUE, packBytes = Long.MAX_VALUE / 11 * 10 + MB))
    assertTrue(canDownload(usableBytes = Long.MAX_VALUE, packBytes = Long.MAX_VALUE / 11 * 9))
  }

  @Test
  fun folderProblemIsNotReportedAsFullDisk() {
    // A file in the folder's place: the folder can be neither found nor made.
    val blocked = folder.newFile("Documents")
    val missing = java.io.File(blocked, "okumahane")
    val failure = messageOf { requireDownloadSpace(missing, 1, usableSpace = { 0L }) }
    assertTrue("the download is refused", failure != null)
    assertFalse("but not as a full disk", failure!!.contains("ENOSPC"))

    // A folder that exists and is writable but has no room is a full disk.
    val dir = folder.newFolder("packs")
    assertTrue(messageOf { requireDownloadSpace(dir, 1, usableSpace = { 0L }) }!!.contains("ENOSPC"))
    assertEquals(null, messageOf { requireDownloadSpace(dir, 1, usableSpace = { 200L * MB }) })

    // A folder that is missing but can be made is made, then measured.
    val fresh = java.io.File(folder.root, "new/packs")
    assertEquals(null, messageOf { requireDownloadSpace(fresh, 1, usableSpace = { 200L * MB }) })
    assertTrue(fresh.isDirectory)
  }

  private fun messageOf(block: () -> Unit): String? =
    try {
      block()
      null
    } catch (e: IOException) {
      e.message.orEmpty()
    }

  private companion object {
    const val MB = 1024L * 1024
  }
}
