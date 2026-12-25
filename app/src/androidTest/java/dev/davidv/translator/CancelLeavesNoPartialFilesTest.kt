package dev.davidv.translator

import android.content.Context
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.MAX_IMPORT_BYTES
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * A long job stopped by the reader leaves no half-written file behind: a pack download, a book
 * import, the scratch copy a document translation reads and the partial output it was writing,
 * without touching an earlier finished translation of the same name. OCR is not
 * here because it reads a bitmap in memory and writes no file.
 */
@RunWith(AndroidJUnit4::class)
class CancelLeavesNoPartialFilesTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val root = File(context.cacheDir, "cancel-partial-test")

  @Before
  fun setUp() {
    root.deleteRecursively()
    assertTrue(root.mkdirs())
  }

  @After
  fun tearDown() {
    root.deleteRecursively()
  }

  @Test
  fun cancelledPackDownloadLeavesNoPartFile() =
    runBlocking {
      // A named pipe stands in for a slow server: each read returns only what the writer has
      // sent, so the download is still running when it is cancelled.
      val pipe = File(root, "served.bin")
      Os.mkfifo(pipe.absolutePath, PIPE_MODE)
      val stop = AtomicBoolean(false)
      val writer =
        thread(isDaemon = true) {
          try {
            pipe.outputStream().use { out ->
              while (!stop.get()) {
                out.write(ByteArray(CHUNK_BYTES))
                out.flush()
                Thread.sleep(WRITE_PAUSE_MS)
              }
            }
          } catch (_: IOException) {
            // The reader closed the pipe when the download was cancelled.
          } catch (_: InterruptedException) {
            // The test ended.
          }
        }
      val target = File(root, "pack/model.bin")
      val partial = File(target.parentFile, "model.bin.tmp")
      val downloader = PackDownloader({ PackDigests(emptyMap()) })
      val job =
        launch(Dispatchers.IO) {
          downloader.downloadFile(pipe.toURI().toString(), target, expectedBytes = DECLARED_BYTES)
        }
      awaitTrue("the download never started writing") { partial.length() > 0 }
      job.cancelAndJoin()
      stop.set(true)
      writer.join(JOIN_MS)
      assertFalse("partial download left behind", partial.exists())
      assertFalse("cancelled download installed", target.exists())
    }

  @Test
  fun cancelledBookImportLeavesNoFileOrRow() =
    runBlocking {
      val db = OkumaHaneDatabase.inMemory(context)
      try {
        val books = File(root, "books")
        val repository = LibraryRepository(books, db, PdfOpener { PdfOpenResult.Unreadable })
        val copying = CountDownLatch(1)
        val job =
          launch(Dispatchers.IO) {
            repository.import({ SlowPdfStream(copying) }, "slow.pdf", null, "slow")
          }
        assertTrue("the import never started copying", copying.await(WAIT_MS, TimeUnit.MILLISECONDS))
        job.cancelAndJoin()
        assertEquals("files left in the books folder", emptyList<String>(), books.list().orEmpty().toList())
        assertTrue("a cancelled import added a book", db.bookDao().observeAll().first().isEmpty())
      } finally {
        db.close()
      }
    }

  @Test
  fun interruptedDocumentCopyRemovesTheScratchFile() {
    val target = File(root, "input_document_1.pdf")
    try {
      copyToFileLimited({ InterruptedAfter(CHUNK_BYTES * 4) }, target, MAX_IMPORT_BYTES)
    } catch (_: InterruptedIOException) {
      // The copy stopped part-way, as it does when the reader leaves the import.
    }
    assertFalse("partial scratch copy left behind", target.exists())
  }

  @Test
  fun cancelledDocumentTranslationRemovesItsPartialOutputAndInput() {
    val input = File(root, "input_document_2.pdf").apply { writeBytes(ByteArray(CHUNK_BYTES)) }
    val output = File(root, "translated_documents/book_tr.pdf")
    val partial = partialOutputFile(output, taskId = 2)
    partial.parentFile?.mkdirs()
    partial.writeBytes(ByteArray(CHUNK_BYTES))
    removeWorkFiles(input, partial, deleteInput = true)
    assertFalse("scratch input left behind", input.exists())
    assertFalse("partial output left behind", partial.exists())
    assertFalse("a cancelled run published its output", output.exists())
  }

  @Test
  fun cancelledRerunKeepsTheEarlierFinishedTranslation() {
    val output =
      File(root, "translated_documents/book_tr.pdf").apply {
        parentFile?.mkdirs()
        writeText("finished")
      }
    val partial = partialOutputFile(output, taskId = 3).apply { writeText("half") }
    removeWorkFiles(File(root, "input_document_3.pdf"), partial, deleteInput = true)
    assertEquals("finished", output.readText())
  }

  @Test
  fun runsWriteToTheirOwnPartialFiles() {
    val output = File(root, "book_tr.pdf")
    assertNotEquals(partialOutputFile(output, taskId = 4), partialOutputFile(output, taskId = 5))
    assertEquals("pdf", partialOutputFile(output, taskId = 4).extension)
    assertEquals(output.parentFile, partialOutputFile(output, taskId = 4).parentFile)
  }

  @Test
  fun finishedDocumentTranslationReplacesTheEarlierResult() {
    val input = File(root, "input_document_6.pdf").apply { writeBytes(ByteArray(CHUNK_BYTES)) }
    val output = File(root, "book_tr.pdf").apply { writeText("old") }
    val partial = partialOutputFile(output, taskId = 6).apply { writeText("new") }
    assertEquals(output, publishOutput(partial, output))
    removeWorkFiles(input, partial, deleteInput = true)
    assertFalse(input.exists())
    assertEquals("a finished translation lost its output", "new", output.readText())
    assertFalse(partial.exists())
  }

  private fun awaitTrue(
    message: String,
    condition: () -> Boolean,
  ) {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WAIT_MS)
    while (!condition()) {
      assertTrue(message, System.nanoTime() < deadline)
      Thread.sleep(POLL_MS)
    }
  }

  /** A PDF header and then zeros, slowly and without end; it signals [copying] on its first read. */
  private class SlowPdfStream(
    private val copying: CountDownLatch,
  ) : InputStream() {
    private val head = "%PDF-1.7\n".toByteArray()
    private var position = 0

    override fun read(): Int {
      val buffer = ByteArray(1)
      return if (read(buffer, 0, 1) == 1) buffer[0].toInt() and BYTE_MASK else -1
    }

    override fun read(
      b: ByteArray,
      off: Int,
      len: Int,
    ): Int {
      copying.countDown()
      Thread.sleep(WRITE_PAUSE_MS)
      val n = minOf(len, CHUNK_BYTES)
      for (i in 0 until n) b[off + i] = if (position + i < head.size) head[position + i] else 0
      position += n
      return n
    }
  }

  /** Bytes until [limit], then the interruption a stopped copy sees. */
  private class InterruptedAfter(
    private val limit: Int,
  ) : InputStream() {
    private var served = 0

    override fun read(): Int {
      if (served >= limit) throw InterruptedIOException("copy stopped")
      served++
      return 0
    }
  }

  private companion object {
    const val PIPE_MODE = 384 // 0600
    const val CHUNK_BYTES = 4096
    const val DECLARED_BYTES = 50L * 1024 * 1024
    const val WRITE_PAUSE_MS = 20L
    const val WAIT_MS = 10_000L
    const val POLL_MS = 20L
    const val JOIN_MS = 2_000L
    const val BYTE_MASK = 0xFF
  }
}
