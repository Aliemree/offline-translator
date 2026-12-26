package dev.davidv.translator.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiskSpaceTest {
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

  private companion object {
    const val MB = 1024L * 1024
  }
}
