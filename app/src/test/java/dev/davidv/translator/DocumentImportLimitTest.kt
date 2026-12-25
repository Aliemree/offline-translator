package dev.davidv.translator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.InputStream

class DocumentImportLimitTest {
  @get:Rule val folder = TemporaryFolder()

  /** A stream that declares no size and never ends, as a hostile content provider can serve. */
  private class EndlessStream : InputStream() {
    override fun read(): Int = 0

    override fun read(
      b: ByteArray,
      off: Int,
      len: Int,
    ): Int {
      b.fill(0, off, off + len)
      return len
    }
  }

  @Test
  fun anEndlessStreamStopsAtTheLimitAndLeavesNoFile() {
    val target = folder.root.resolve("input_document_1.pdf")
    try {
      copyToFileLimited({ EndlessStream() }, target, limitBytes = 64 * 1024)
      fail("expected the copy to stop at the limit")
    } catch (e: DocumentTooLargeException) {
      // Expected.
    }
    assertFalse(target.exists())
  }

  @Test
  fun aDocumentWithinTheLimitIsCopiedWhole() {
    val bytes = ByteArray(100_000) { (it % 251).toByte() }
    val target = folder.root.resolve("input_document_2.pdf")
    copyToFileLimited({ ByteArrayInputStream(bytes) }, target, limitBytes = bytes.size.toLong())
    assertArrayEquals(bytes, target.readBytes())
  }

  @Test
  fun aFailedReadRemovesThePartialCopy() {
    val target = folder.root.resolve("input_document_3.pdf")
    val failing =
      object : InputStream() {
        var sent = 0

        override fun read(): Int {
          if (sent++ > 10) throw java.io.IOException("provider closed")
          return 1
        }
      }
    runCatching { copyToFileLimited({ failing }, target, limitBytes = 1_000) }
    assertFalse(target.exists())
  }
}
