package dev.davidv.translator.library.scan.session

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScanRepositoryTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private lateinit var db: OkumaHaneDatabase
  private lateinit var scanRoot: File
  private lateinit var booksDir: File
  private lateinit var repo: ScanRepository
  private var freeBytes = Long.MAX_VALUE / 4
  private var now = 1_000L

  @Before
  fun setUp() {
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    scanRoot = File(tmp.root, "scan")
    booksDir = tmp.newFolder("books")
    val stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp")))
    repo =
      ScanRepository(
        db = db,
        scanRoot = scanRoot,
        booksDir = booksDir,
        stripper = stripper,
        clock = { now },
        ioDispatcher = Dispatchers.IO,
        usableSpace = { freeBytes },
      )
  }

  @After
  fun tearDown() {
    db.close()
  }

  // ---- fixtures ----------------------------------------------------------------------------

  /** Left half red, right half blue: after a quarter turn the red half is on top. */
  private fun twoTone(
    width: Int,
    height: Int,
  ): Bitmap {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    for (y in 0 until height) {
      for (x in 0 until width) bitmap.setPixel(x, y, if (x < width / 2) Color.RED else Color.BLUE)
    }
    return bitmap
  }

  private fun encoded(
    width: Int,
    height: Int,
    format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
  ): ByteArray = ByteArrayOutputStream().also { twoTone(width, height).compress(format, 95, it) }.toByteArray()

  /** An image file carrying camera metadata (make, model, GPS) and EXIF [orientation]. */
  private fun tagged(
    bytes: ByteArray,
    orientation: Int,
    name: String,
  ): ByteArray {
    val file = File(tmp.root, name).apply { writeBytes(bytes) }
    ExifInterface(file.path).apply {
      setAttribute(ExifInterface.TAG_MAKE, "Make Co")
      setAttribute(ExifInterface.TAG_MODEL, "Model X")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE, "41/1,24/1,3000/100")
      setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
      setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
      saveAttributes()
    }
    return file.readBytes()
  }

  private fun assertNoMetadata(file: File) {
    val exif = ExifInterface(file.path)
    assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
    assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
    assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
    val orientation = exif.getAttribute(ExifInterface.TAG_ORIENTATION)
    assertTrue("orientation tag $orientation", orientation == null || orientation == "0" || orientation == "1")
  }

  private fun picked(
    bytes: ByteArray,
    mime: String?,
  ) = PickedImage(open = { ByteArrayInputStream(bytes) }, mimeType = mime)

  private suspend fun capture(
    sessionId: String,
    bytes: ByteArray = encoded(40, 30),
  ): ScanPageEntity = (repo.addCapturedPage(sessionId) { it.writeBytes(bytes) } as AddPageResult.Added).page

  private suspend fun pages(sessionId: String) = db.scanPageDao().pages(sessionId)

  private fun sessionFiles(sessionId: String): List<String> =
    repo.files
      .sessionDir(sessionId)
      .listFiles()
      .orEmpty()
      .map { it.name }
      .sorted()

  private fun page(
    id: String,
    sessionId: String,
    position: Int,
  ) = ScanPageEntity(
    id = id,
    sessionId = sessionId,
    position = position,
    originalName = "orig_$id.jpg",
    quadJson = null,
    quadSource = null,
    rotation = 0,
    colorMode = "GRAY",
    filterJson = "{}",
    processedName = null,
    processedVersion = 0,
    recognitionName = null,
    recognitionStatus = "NONE",
    reviewState = "NOT_REVIEWED",
    pdfMode = null,
  )

  private suspend fun insertBook(id: String) {
    db.bookDao().insert(
      BookEntity(
        id = id,
        title = "Book",
        fileName = "$id.pdf",
        sha256 = "sha-$id",
        fileSizeBytes = 10,
        pageCount = 1,
        addedAt = 1,
        lastOpenedAt = null,
        coverFileName = null,
      ),
    )
  }

  // ---- sessions ----------------------------------------------------------------------------

  @Test
  fun createSessionAppliesKindDefaultsAndIsListedAsDraft() =
    runBlocking {
      val document = repo.createSession(ScanKind.DOCUMENT, "Belge")
      now = 2_000L
      val handwriting = repo.createSession(ScanKind.HANDWRITING, "Not")

      assertEquals(ScanState.DRAFT.name, document.state)
      assertEquals(ScanKind.DOCUMENT.name, document.kind)
      assertFalse(document.keepOriginals)
      assertTrue(handwriting.keepOriginals)
      assertTrue(repo.files.sessionDir(document.id).isDirectory)
      assertEquals(listOf(handwriting.id, document.id), repo.observeDrafts().first().map { it.id })
    }

  // ---- capture -----------------------------------------------------------------------------

  @Test
  fun captureWritesFileBeforeRow() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      var rowsWhileWriting = -1
      val result =
        repo.addCapturedPage(session.id) { file ->
          rowsWhileWriting = runBlocking { db.scanPageDao().count(session.id) }
          file.writeBytes(encoded(40, 30))
        }

      assertEquals(0, rowsWhileWriting)
      val page = (result as AddPageResult.Added).page
      assertEquals(listOf(page), pages(session.id))
      assertEquals(0, page.position)
      assertEquals("GRAY", page.colorMode)
      assertTrue(repo.files.original(session, page.originalName).isFile)
      assertEquals(listOf(page.originalName), sessionFiles(session.id))

      try {
        repo.addCapturedPage(session.id) { file ->
          file.writeBytes(byteArrayOf(1, 2, 3))
          throw IOException("camera failed")
        }
        fail("write failure must reach the caller")
      } catch (e: IOException) {
        assertEquals("camera failed", e.message)
      }
      assertEquals(1, pages(session.id).size)
      assertEquals(listOf(page.originalName), sessionFiles(session.id))
    }

  @Test
  fun cameraCaptureIsUprightAndMetadataFree() =
    runBlocking {
      val session = repo.createSession(ScanKind.HANDWRITING, "Not")
      val page = capture(session.id, tagged(encoded(100, 60), ExifInterface.ORIENTATION_ROTATE_90, "cam.jpg"))

      val original = repo.files.original(session, page.originalName)
      assertNoMetadata(original)
      val decoded = BitmapFactory.decodeFile(original.path)
      assertEquals(60, decoded.width)
      assertEquals(100, decoded.height)
      val top = decoded.getPixel(30, 25)
      assertTrue("top ${Integer.toHexString(top)}", Color.red(top) > 200 && Color.blue(top) < 60)
      assertEquals("COLOR", page.colorMode)
    }

  @Test
  fun unreadableCaptureIsRejectedWithoutRowOrFile() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val result = repo.addCapturedPage(session.id) { it.writeBytes(ByteArray(0)) }

      assertTrue(result is AddPageResult.Rejected)
      assertTrue(pages(session.id).isEmpty())
      assertTrue(sessionFiles(session.id).isEmpty())
    }

  @Test
  fun corruptPickedImageIsSkippedOthersImported() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val jpeg = tagged(encoded(80, 50), ExifInterface.ORIENTATION_NORMAL, "pick.jpg")
      val png = tagged(encoded(100, 60, Bitmap.CompressFormat.PNG), ExifInterface.ORIENTATION_ROTATE_90, "pick.png")
      val items =
        listOf(
          picked(jpeg, "image/jpeg"),
          picked(ByteArray(0), "image/jpeg"),
          picked(jpeg, "image/jpeg"),
          picked(png, "image/png"),
          picked(jpeg, "image/jpeg"),
          picked(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00, 0x13, 0x37, 0x42), "image/jpeg"),
          picked(jpeg, "image/jpeg"),
          picked(jpeg, "image/jpeg"),
          picked(jpeg, "image/jpeg"),
          picked(jpeg, null),
        )

      val result = repo.importPickedImages(session.id, items)

      assertEquals(ImportPickedResult(added = 8, rejected = 2, stoppedFull = false), result)
      val stored = pages(session.id)
      assertEquals((0..7).toList(), stored.map { it.position })
      stored.forEach { assertNoMetadata(repo.files.original(session, it.originalName)) }
      val fromPng = BitmapFactory.decodeFile(repo.files.original(session, stored[2].originalName).path)
      assertEquals(60, fromPng.width)
      assertEquals(100, fromPng.height)
      assertEquals(stored.map { it.originalName }.sorted(), sessionFiles(session.id))
    }

  @Test
  fun pickedImageOverTheSizeLimitIsCountedAsTooLarge() =
    runBlocking {
      val stripper = MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp")), maxSourceBytes = 100)
      val small =
        ScanRepository(db, scanRoot, booksDir, stripper, { now }, Dispatchers.IO, usableSpace = { freeBytes })
      val session = small.createSession(ScanKind.DOCUMENT, "Belge")

      val result = small.importPickedImages(session.id, listOf(picked(encoded(80, 50), "image/jpeg")))

      assertEquals(ImportPickedResult(added = 0, rejected = 1, stoppedFull = false, tooLarge = 1), result)
    }

  @Test
  fun sessionFullAt200() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      for (i in 0 until ScanRepository.MAX_PAGES - 1) db.scanPageDao().insert(page("p$i", session.id, i))

      val picked = repo.importPickedImages(session.id, List(3) { picked(encoded(20, 20), "image/jpeg") })
      assertEquals(ImportPickedResult(added = 1, rejected = 0, stoppedFull = true), picked)
      assertEquals(ScanRepository.MAX_PAGES, db.scanPageDao().count(session.id))

      var written = false
      val result = repo.addCapturedPage(session.id) { written = true }

      assertEquals(AddPageResult.SessionFull, result)
      assertFalse(written)
      assertEquals(ScanRepository.MAX_PAGES, db.scanPageDao().count(session.id))
      assertEquals(1, sessionFiles(session.id).size)
    }

  @Test
  fun noSpaceRejectsBeforeWriting() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      freeBytes = LibraryRepository.MIN_FREE_BYTES + ScanRepository.CAPTURE_ESTIMATE_BYTES - 1
      var written = false

      assertEquals(AddPageResult.NoSpace, repo.addCapturedPage(session.id) { written = true })
      assertFalse(written)
      assertEquals(
        ImportPickedResult(added = 0, rejected = 0, stoppedFull = false, stoppedNoSpace = true),
        repo.importPickedImages(session.id, listOf(picked(encoded(20, 20), "image/jpeg"))),
      )
      assertTrue(pages(session.id).isEmpty())
      assertTrue(sessionFiles(session.id).isEmpty())
      assertFalse(repo.hasSpaceFor(ScanRepository.CAPTURE_ESTIMATE_BYTES))

      freeBytes += 1
      assertTrue(repo.hasSpaceFor(ScanRepository.CAPTURE_ESTIMATE_BYTES))
      assertTrue(repo.addCapturedPage(session.id) { it.writeBytes(encoded(20, 20)) } is AddPageResult.Added)
    }

  // ---- page edits --------------------------------------------------------------------------

  @Test
  fun recaptureKeepsOldOriginalUntilNewIsStored() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      capture(session.id)
      val first = capture(session.id)
      val processed = repo.files.processed(session.id, "proc_${first.id}.jpg").apply { writeBytes(byteArrayOf(9)) }
      val edited =
        first.copy(quadJson = "{\"q\":1}", quadSource = "USER", rotation = 1, processedName = processed.name, processedVersion = 3)
      repo.updatePage(edited)
      val oldOriginal = repo.files.original(session, first.originalName)
      val oldBytes = oldOriginal.readBytes()

      try {
        repo.replaceOriginal(first.id) { file ->
          file.writeBytes(byteArrayOf(1))
          throw IOException("camera failed")
        }
        fail("write failure must reach the caller")
      } catch (e: IOException) {
        assertEquals("camera failed", e.message)
      }
      assertEquals(edited, db.scanPageDao().get(first.id))
      assertArrayEquals(oldBytes, oldOriginal.readBytes())
      assertTrue(processed.isFile)

      val replaced = (repo.replaceOriginal(first.id) { it.writeBytes(encoded(50, 70)) } as AddPageResult.Added).page

      assertEquals(first.id, replaced.id)
      assertEquals(first.position, replaced.position)
      assertNull(replaced.quadJson)
      assertNull(replaced.quadSource)
      assertNull(replaced.processedName)
      assertEquals(0, replaced.rotation)
      assertEquals(4, replaced.processedVersion)
      assertEquals(replaced, db.scanPageDao().get(first.id))
      assertFalse(oldOriginal.exists())
      assertFalse(processed.exists())
      assertEquals(50, BitmapFactory.decodeFile(repo.files.original(session, replaced.originalName).path).width)
    }

  @Test
  fun reorderIsAtomic() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val ids = List(3) { capture(session.id).id }

      repo.reorder(session.id, ids.reversed())
      assertEquals(ids.reversed(), pages(session.id).map { it.id })
      assertEquals(listOf(0, 1, 2), pages(session.id).map { it.position })

      for (bad in listOf(listOf(ids[0], ids[1], "missing"), listOf(ids[0], ids[1]), listOf(ids[0], ids[0], ids[1], ids[2]))) {
        try {
          repo.reorder(session.id, bad)
          fail("reorder must reject $bad")
        } catch (e: IllegalArgumentException) {
          // Expected: the order names exactly the session's pages or nothing changes.
        }
        assertEquals(ids.reversed(), pages(session.id).map { it.id })
        assertEquals(listOf(0, 1, 2), pages(session.id).map { it.position })
      }
    }

  @Test
  fun deleteRemovesRowAndFiles() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val keep = capture(session.id)
      val gone = capture(session.id)
      val processed = repo.files.processed(session.id, "proc_${gone.id}.png").apply { writeBytes(byteArrayOf(1)) }
      val recognition = repo.files.recognition(session, "rec_${gone.id}.json").apply { writeText("{}") }
      repo.updatePage(gone.copy(processedName = processed.name, recognitionName = recognition.name))

      repo.deletePage(gone.id)

      assertEquals(listOf(keep.id), pages(session.id).map { it.id })
      assertEquals(listOf(keep.originalName), sessionFiles(session.id))
      assertTrue(repo.sessionBytes(session.id) > 0)
      assertEquals(repo.files.original(session, keep.originalName).length(), repo.sessionBytes(session.id))
    }

  // ---- recovery ----------------------------------------------------------------------------

  @Test
  fun recoverInterruptedResetsExportingAndDeletesParts() =
    runBlocking {
      val exporting = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val draft = repo.createSession(ScanKind.DOCUMENT, "Taslak")
      val page = capture(exporting.id)
      repo.setState(exporting.id, ScanState.EXPORTING)
      File(repo.files.sessionDir(exporting.id), "out.pdf.part").writeBytes(byteArrayOf(1))
      File(repo.files.sessionDir(exporting.id), "proc_x.jpg.part").writeBytes(byteArrayOf(1))
      File(repo.files.sessionDir(draft.id), "cap_y.part").writeBytes(byteArrayOf(1))
      now = 5_000L

      assertEquals(1, repo.recoverInterrupted())

      val reset = db.scanSessionDao().get(exporting.id)!!
      assertEquals(ScanState.DRAFT.name, reset.state)
      assertEquals(5_000L, reset.updatedAt)
      assertEquals(listOf(page.originalName), sessionFiles(exporting.id))
      assertTrue(sessionFiles(draft.id).isEmpty())
      assertEquals(0, repo.recoverInterrupted())
    }

  @Test
  fun cleanupOrphansNeverDeletesDrafts() =
    runBlocking {
      val draft = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val empty = repo.createSession(ScanKind.HANDWRITING, "Boş")
      val page = capture(draft.id)
      val stray = File(repo.files.sessionDir(draft.id), "orig_x.jpg").apply { writeBytes(byteArrayOf(1)) }
      val orphanDir = repo.files.sessionDir("no-such-session").apply { mkdirs() }
      File(orphanDir, "orig_a.jpg").writeBytes(byteArrayOf(1))
      val orphanOriginals = repo.files.originalsDir("no-such-book").apply { mkdirs() }
      File(orphanOriginals, "orig_b.jpg").writeBytes(byteArrayOf(1))
      val unrelated = File(booksDir, "book.pdf").apply { writeBytes(byteArrayOf(1)) }

      val removed = repo.cleanupOrphans()

      assertEquals(3, removed)
      assertTrue(repo.files.original(draft, page.originalName).isFile)
      assertFalse(stray.exists())
      assertFalse(orphanDir.exists())
      assertFalse(orphanOriginals.exists())
      assertTrue(repo.files.sessionDir(empty.id).isDirectory)
      assertTrue(unrelated.isFile)
      assertEquals(listOf(draft.id, empty.id).sorted(), repo.observeDrafts().first().map { it.id }.sorted())
      assertEquals(listOf(page), pages(draft.id))
    }

  // ---- finish ------------------------------------------------------------------------------

  @Test
  fun finishMovesOriginalsWhenKept() =
    runBlocking {
      insertBook("book1")
      val session = repo.createSession(ScanKind.HANDWRITING, "Not")
      val page = capture(session.id)
      val recognition = repo.files.recognition(session, "rec_${page.id}.json").apply { writeText("{\"lines\":[]}") }
      val processed = repo.files.processed(session.id, "proc_${page.id}.jpg").apply { writeBytes(byteArrayOf(7)) }
      repo.updatePage(page.copy(recognitionName = recognition.name, processedName = processed.name))
      val originalBytes = repo.files.original(session, page.originalName).readBytes()
      val originalsDir = repo.files.originalsDir("book1")

      repo.finishSession(session.id, "book1", keepOriginals = true, originalsDir = originalsDir)

      val done = db.scanSessionDao().get(session.id)!!
      assertEquals(ScanState.DONE.name, done.state)
      assertEquals("book1", done.bookId)
      assertTrue(done.keepOriginals)
      assertEquals(listOf(page.originalName, recognition.name).sorted(), originalsDir.list()!!.sorted())
      assertArrayEquals(originalBytes, repo.files.original(done, page.originalName).readBytes())
      assertEquals(File(originalsDir, page.originalName), repo.files.original(done, page.originalName))
      assertEquals("{\"lines\":[]}", repo.files.recognition(done, recognition.name).readText())
      assertFalse(repo.files.sessionDir(session.id).exists())
      assertEquals(1, pages(session.id).size)
      assertTrue(repo.observeDrafts().first().isEmpty())

      // The finished session's files are referenced, so startup cleanup keeps them.
      repo.cleanupOrphans()
      assertTrue(repo.files.original(done, page.originalName).isFile)
    }

  @Test
  fun finishDeletesSessionWhenNotKept() =
    runBlocking {
      insertBook("book2")
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      capture(session.id)
      capture(session.id)
      val originalsDir = repo.files.originalsDir("book2")

      repo.finishSession(session.id, "book2", keepOriginals = false, originalsDir = originalsDir)

      assertNull(db.scanSessionDao().get(session.id))
      assertTrue(pages(session.id).isEmpty())
      assertFalse(repo.files.sessionDir(session.id).exists())
      assertFalse(originalsDir.exists())
    }

  @Test
  fun pagesFlowFollowsCapturesInOrder() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val a = capture(session.id)
      val b = capture(session.id)

      assertEquals(listOf(a.id, b.id), repo.observePages(session.id).first().map { it.id })
      assertEquals(listOf(0, 1), repo.observePages(session.id).first().map { it.position })
    }
}
