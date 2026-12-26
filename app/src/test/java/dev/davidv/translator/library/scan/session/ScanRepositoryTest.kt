package dev.davidv.translator.library.scan.session

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.scan.files.MetadataStripper
import dev.davidv.translator.library.scan.recognize.RecognizedPageJson
import dev.davidv.translator.library.scan.review.ReviewText
import dev.davidv.translator.storage.TempFileJanitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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

  @Test
  fun sessionStoresLanguage() =
    runBlocking {
      val ottoman = repo.createSession(ScanKind.DOCUMENT, "Mecelle", language = "ota")
      val turkish = repo.createSession(ScanKind.HANDWRITING, "Not")

      assertEquals("ota", ottoman.language)
      assertEquals("ota", repo.session(ottoman.id)?.language)
      assertEquals("tr", repo.session(turkish.id)?.language)
    }

  @Test
  fun bookLanguageOfANewBookIsTranslated() =
    runBlocking {
      insertBook("b")

      repo.setBookLanguage("b", "ota")

      assertEquals(BookSettingsEntity("b", "ota", translate = true, viewMode = null), db.bookSettingsDao().get("b"))
    }

  @Test
  fun bookLanguageKeepsTheBooksTranslationChoice() =
    runBlocking {
      insertBook("b")
      db.bookSettingsDao().upsert(BookSettingsEntity("b", "ota", translate = false, viewMode = "DUAL"))

      // The same scan finished again.
      repo.setBookLanguage("b", "ota")

      assertEquals(BookSettingsEntity("b", "ota", translate = false, viewMode = "DUAL"), db.bookSettingsDao().get("b"))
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
        repo.updatePage(first.id) {
          it.copy(quadJson = "{\"q\":1}", quadSource = "USER", rotation = 1, processedName = processed.name, processedVersion = 3)
        }!!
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
  fun reorderMadeBeforeADeleteSkipsTheDeletedPage() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val ids = List(3) { capture(session.id).id }
      // The order was made while page 2 was still listed; its delete finished first.
      repo.deletePage(ids[1])

      repo.reorder(session.id, listOf(ids[2], ids[1], ids[0]), skipDeleted = true)

      assertEquals(listOf(ids[2], ids[0]), pages(session.id).map { it.id })
      assertEquals(listOf(0, 1), pages(session.id).map { it.position })
      try {
        repo.reorder(session.id, listOf(ids[2]), skipDeleted = true)
        fail("every stored page must still be named")
      } catch (e: IllegalArgumentException) {
        // Expected: only pages that are gone may be left out of the stored order.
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
      repo.updatePage(gone.id) { it.copy(processedName = processed.name, recognitionName = recognition.name) }

      repo.deletePage(gone.id)

      assertEquals(listOf(keep.id), pages(session.id).map { it.id })
      assertEquals(listOf(keep.originalName), sessionFiles(session.id))
      assertTrue(repo.sessionBytes(session.id) > 0)
      assertEquals(repo.files.original(session, keep.originalName).length(), repo.sessionBytes(session.id))
    }

  @Test
  fun deleteDraftRemovesRowPagesAndFilesOnlyForDrafts() =
    runBlocking {
      val draft = repo.createSession(ScanKind.DOCUMENT, "Taslak")
      capture(draft.id)
      val exporting = repo.createSession(ScanKind.DOCUMENT, "Belge")
      capture(exporting.id)
      repo.setState(exporting.id, ScanState.EXPORTING)

      assertTrue(repo.deleteDraft(draft.id))
      assertFalse("a session being exported is not deleted", repo.deleteDraft(exporting.id))
      assertFalse("an unknown session is not deleted", repo.deleteDraft("missing"))

      assertNull(repo.session(draft.id))
      assertTrue(pages(draft.id).isEmpty())
      assertFalse(repo.files.sessionDir(draft.id).exists())
      assertNotNull(repo.session(exporting.id))
      assertEquals(1, pages(exporting.id).size)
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
      assertEquals(listOf(page.originalName, ScanFiles.EXPORT_CUT_OFF_NAME).sorted(), sessionFiles(exporting.id).sorted())
      assertTrue(sessionFiles(draft.id).isEmpty())
      assertEquals(0, repo.recoverInterrupted())
      // The cut-off export is told once: the draft stays listed until its screen takes it.
      assertEquals(setOf(exporting.id), repo.interruptedExports.value)
      assertFalse(repo.takeInterruptedExport(draft.id))
      assertTrue(repo.takeInterruptedExport(exporting.id))
      assertFalse(repo.takeInterruptedExport(exporting.id))
      assertTrue(repo.interruptedExports.value.isEmpty())
      assertFalse(repo.files.exportCutOffMarker(exporting.id).exists())
    }

  /** A repository over the same database and directories, as after a new start of the app. */
  private fun startAgain(): ScanRepository =
    ScanRepository(db, scanRoot, booksDir, MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))), {
      now
    }, Dispatchers.IO, usableSpace = { freeBytes })

  @Test
  fun cutOffExportUntoldIsStillListedAfterLaterStarts() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      capture(session.id)
      repo.setState(session.id, ScanState.EXPORTING)
      repo.repairAtStartup()
      assertEquals(setOf(session.id), repo.interruptedExports.value)

      // The user does not open the draft; the process ends again and the app starts twice more.
      repeat(2) {
        val restarted = startAgain()
        restarted.repairAtStartup()
        assertEquals(ScanState.DRAFT.name, restarted.session(session.id)?.state)
        assertEquals(setOf(session.id), restarted.interruptedExports.value)
      }

      // Once told, the draft is no longer listed on the next start.
      assertTrue(repo.takeInterruptedExport(session.id))
      val told = startAgain()
      told.repairAtStartup()
      assertTrue(told.interruptedExports.value.isEmpty())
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
      repo.updatePage(page.id) { it.copy(recognitionName = recognition.name, processedName = processed.name) }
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
  fun failedPagesOfAKeptBookScanAreFoundByTheBook() =
    runBlocking {
      insertBook("book3")
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val failed = capture(session.id)
      val read = capture(session.id)
      val removed = capture(session.id)
      repo.updatePage(failed.id) { it.copy(recognitionStatus = RecognitionStatus.FAILED.name) }
      repo.updatePage(read.id) { it.copy(recognitionStatus = RecognitionStatus.DONE.name) }
      repo.updatePage(removed.id) { it.copy(recognitionStatus = RecognitionStatus.FAILED.name, pendingDeleteAt = now) }
      // A scan still being made is not a book's scan yet.
      assertNull(repo.failedRecognition("book3"))

      repo.finishSession(session.id, "book3", keepOriginals = true)

      assertEquals(FailedRecognition(session.id, 1), repo.failedRecognition("book3"))
      repo.updatePage(failed.id) { it.copy(recognitionStatus = RecognitionStatus.DONE.name) }
      assertNull(repo.failedRecognition("book3"))
      assertNull(repo.failedRecognition("no-such-book"))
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

  // ---- cancellation ------------------------------------------------------------------------

  @Test
  fun captureSurvivesCallerCancellation() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      lateinit var job: Job
      job =
        launch {
          repo.addCapturedPage(session.id) { file ->
            // The user leaves the camera screen while the photo is being stored.
            job.cancel()
            file.writeBytes(encoded(40, 30))
          }
        }
      job.join()

      val stored = pages(session.id)
      assertEquals(1, stored.size)
      assertTrue(repo.files.original(session, stored[0].originalName).isFile)
      assertEquals(listOf(stored[0].originalName), sessionFiles(session.id))
    }

  @Test
  fun replaceSurvivesCallerCancellation() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val first = capture(session.id)
      lateinit var job: Job
      job =
        launch {
          repo.replaceOriginal(first.id) { file ->
            job.cancel()
            file.writeBytes(encoded(50, 70))
          }
        }
      job.join()

      val replaced = db.scanPageDao().get(first.id)!!
      assertTrue(replaced.originalName != first.originalName)
      assertEquals(50, BitmapFactory.decodeFile(repo.files.original(session, replaced.originalName).path).width)
      assertEquals(listOf(replaced.originalName), sessionFiles(session.id))
    }

  @Test
  fun importCancelledWhileReadingTheSourceLeavesNoPage() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val jpeg = encoded(30, 20)
      lateinit var job: Job
      val first =
        PickedImage(open = {
          job.cancel()
          ByteArrayInputStream(jpeg)
        }, mimeType = "image/jpeg")
      job = launch { repo.importPickedImages(session.id, listOf(first, picked(jpeg, "image/jpeg"))) }
      job.join()

      assertTrue(pages(session.id).isEmpty())
      assertTrue(sessionFiles(session.id).isEmpty())
      assertTrue(File(tmp.root, "okumahane-tmp").listFiles().orEmpty().isEmpty())
    }

  @Test
  fun importCancelledWhileStoringKeepsTheImageAndStops() =
    runBlocking {
      lateinit var job: Job
      var checks = 0
      val cancelling =
        ScanRepository(
          db,
          scanRoot,
          booksDir,
          MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))),
          { now },
          Dispatchers.IO,
          usableSpace = {
            // The space check under the lock comes after the source is read: the page is being stored.
            if (++checks == 2) job.cancel()
            freeBytes
          },
        )
      val session = cancelling.createSession(ScanKind.DOCUMENT, "Belge")
      val jpeg = encoded(30, 20)
      job = launch { cancelling.importPickedImages(session.id, listOf(picked(jpeg, "image/jpeg"), picked(jpeg, "image/jpeg"))) }
      job.join()

      val stored = pages(session.id)
      assertEquals(1, stored.size)
      assertEquals(listOf(stored[0].originalName), sessionFiles(session.id))
    }

  @Test
  fun slowPickedSourceDoesNotBlockOtherPageWork() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val reading = CountDownLatch(1)
      val release = CountDownLatch(1)
      val slow =
        object : InputStream() {
          override fun read(): Int {
            reading.countDown()
            release.await()
            return -1
          }
        }
      val importJob = launch(Dispatchers.IO) { repo.importPickedImages(session.id, listOf(PickedImage({ slow }, "image/jpeg"))) }
      val captured =
        try {
          assertTrue(reading.await(5, TimeUnit.SECONDS))
          // A capture and an edit go ahead while the picked image is still being read.
          val page = withTimeout(5_000) { capture(session.id) }
          withTimeout(5_000) { repo.updatePage(page.id) { it.copy(rotation = 1) } }
          // Leaving the screen stops the read at once, even though the provider has not answered.
          withTimeout(5_000) { importJob.cancelAndJoin() }
          page
        } finally {
          release.countDown()
        }

      assertEquals(listOf(captured.id), pages(session.id).map { it.id })
      assertEquals(listOf(captured.originalName), sessionFiles(session.id))
    }

  // ---- export start against page work ------------------------------------------------------

  @Test
  fun exportStartWaitsForAPhotoBeingStored() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val storing = CountDownLatch(1)
      val release = CountDownLatch(1)
      val captureJob =
        launch(Dispatchers.IO) {
          repo.addCapturedPage(session.id) { file ->
            storing.countDown()
            release.await()
            file.writeBytes(encoded(40, 30))
          }
        }
      val export =
        try {
          assertTrue(storing.await(5, TimeUnit.SECONDS))
          val started =
            async(Dispatchers.IO) {
              repo.setState(session.id, ScanState.EXPORTING)
              repo.pages(session.id)
            }
          delay(200)
          assertFalse(started.isCompleted)
          started
        } finally {
          release.countDown()
        }
      captureJob.join()

      assertEquals(1, export.await().size)
      assertEquals(ScanState.EXPORTING.name, db.scanSessionDao().get(session.id)!!.state)
    }

  @Test
  fun importStopsWithAResultWhenExportStarts() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val jpeg = encoded(30, 20)
      val startsExport =
        PickedImage(open = {
          runBlocking { repo.setState(session.id, ScanState.EXPORTING) }
          ByteArrayInputStream(jpeg)
        }, mimeType = "image/jpeg")

      val result = repo.importPickedImages(session.id, listOf(picked(jpeg, "image/jpeg"), startsExport, picked(jpeg, "image/jpeg")))

      assertEquals(ImportPickedResult(added = 1, rejected = 0, stoppedFull = false, stoppedSessionClosed = true), result)
      assertEquals(1, pages(session.id).size)
      assertEquals(1, sessionFiles(session.id).size)
    }

  @Test
  fun importStopsWithAResultWhenTheSessionIsGone() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val jpeg = encoded(30, 20)
      val finishes =
        PickedImage(open = {
          runBlocking {
            insertBook("book9")
            repo.finishSession(session.id, "book9", keepOriginals = false)
          }
          ByteArrayInputStream(jpeg)
        }, mimeType = "image/jpeg")

      val result = repo.importPickedImages(session.id, listOf(picked(jpeg, "image/jpeg"), finishes, picked(jpeg, "image/jpeg")))

      assertEquals(ImportPickedResult(added = 1, rejected = 0, stoppedFull = false, stoppedSessionClosed = true), result)
      assertFalse(repo.files.sessionDir(session.id).exists())
    }

  // ---- storage failures --------------------------------------------------------------------

  /** A repository whose picker spool file fails after a few bytes with [error]. */
  private fun repoWithFailingSpool(error: String): ScanRepository {
    val stripper =
      MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp")), openSpool = { file ->
        object : OutputStream() {
          private val out = FileOutputStream(file)
          private var written = 0

          override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

          override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
          ) {
            if (written + len > 16) throw IOException(error)
            out.write(b, off, len)
            written += len
          }

          override fun close() = out.close()
        }
      })
    return ScanRepository(db, scanRoot, booksDir, stripper, { now }, Dispatchers.IO, usableSpace = { freeBytes })
  }

  @Test
  fun fullStorageWhileCopyingAPickedImageStopsTheImportAsNoSpace() =
    runBlocking {
      val failing = repoWithFailingSpool("write failed: ENOSPC (No space left on device)")
      val session = failing.createSession(ScanKind.DOCUMENT, "Belge")

      val result = failing.importPickedImages(session.id, List(3) { picked(encoded(40, 30), "image/jpeg") })

      assertEquals(ImportPickedResult(added = 0, rejected = 0, stoppedFull = false, stoppedNoSpace = true), result)
      assertTrue(pages(session.id).isEmpty())
      assertTrue(sessionFiles(session.id).isEmpty())
    }

  @Test
  fun storageErrorWhileWritingAPickedImageIsNotCalledUnreadable() =
    runBlocking {
      val failing = repoWithFailingSpool("I/O error")
      val session = failing.createSession(ScanKind.DOCUMENT, "Belge")

      val result = failing.importPickedImages(session.id, List(3) { picked(encoded(40, 30), "image/jpeg") })

      assertEquals(ImportPickedResult(added = 0, rejected = 0, stoppedFull = false, stoppedWriteFailed = true), result)
      assertTrue(sessionFiles(session.id).isEmpty())
    }

  @Test
  fun sessionDirectoryThatCannotBeMadeIsAWriteFailure() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val dir = repo.files.sessionDir(session.id)
      dir.deleteRecursively()
      dir.writeBytes(byteArrayOf(1))

      assertEquals(AddPageResult.WriteFailed, repo.addCapturedPage(session.id) { it.writeBytes(encoded(20, 20)) })
      assertEquals(
        ImportPickedResult(added = 0, rejected = 0, stoppedFull = false, stoppedWriteFailed = true),
        repo.importPickedImages(session.id, listOf(picked(encoded(20, 20), "image/jpeg"))),
      )
      assertTrue(pages(session.id).isEmpty())
    }

  @Test
  fun freeSpaceIsMeasuredBeforeTheScanDirectoryExists() {
    val fresh = File(tmp.root, "fresh/no_backup/scan")
    val unmeasured = ScanRepository(db, fresh, booksDir, MetadataStripper(TempFileJanitor(File(tmp.root, "okumahane-tmp"))))

    assertFalse(fresh.exists())
    assertTrue(unmeasured.hasSpaceFor(0))
  }

  // ---- page edits against concurrent changes -----------------------------------------------

  @Test
  fun processingResultOfAReplacedPhotoIsDiscarded() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val started = capture(session.id)
      repo.replaceOriginal(started.id) { it.writeBytes(encoded(50, 70)) }
      val late = repo.files.processed(session.id, "proc_late.jpg").apply { writeBytes(byteArrayOf(1)) }

      assertFalse(repo.setProcessed(started, late.name))

      val stored = db.scanPageDao().get(started.id)!!
      assertTrue(stored.originalName != started.originalName)
      assertNull(stored.processedName)
      assertFalse(late.exists())
      assertTrue(repo.files.original(session, stored.originalName).isFile)
    }

  @Test
  fun processingResultKeepsConcurrentEdits() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val a = capture(session.id)
      val b = capture(session.id)
      val earlier = repo.files.processed(session.id, "proc_a1.jpg").apply { writeBytes(byteArrayOf(1)) }
      val started = repo.updatePage(a.id) { it.copy(processedName = earlier.name, processedVersion = it.processedVersion + 1) }!!
      repo.reorder(session.id, listOf(b.id, a.id))
      repo.updatePage(a.id) { it.copy(reviewState = ReviewState.PARTIAL.name) }
      val result = repo.files.processed(session.id, "proc_a2.jpg").apply { writeBytes(byteArrayOf(2)) }

      assertTrue(repo.setProcessed(started, result.name))

      val stored = db.scanPageDao().get(a.id)!!
      assertEquals(1, stored.position)
      assertEquals(ReviewState.PARTIAL.name, stored.reviewState)
      assertEquals(result.name, stored.processedName)
      assertFalse(earlier.exists())
      assertEquals(listOf(b.id, a.id), pages(session.id).map { it.id })
    }

  @Test
  fun lateResultUnderTheCurrentResultsNameKeepsTheCurrentFile() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val runA = capture(session.id)
      val runB = repo.updatePage(runA.id) { it.copy(rotation = 1, processedVersion = it.processedVersion + 1) }!!
      val shared = repo.files.processed(session.id, "proc_${runA.id}.jpg").apply { writeBytes(byteArrayOf(2)) }

      assertTrue(repo.setProcessed(runB, shared.name))
      assertFalse(repo.setProcessed(runA, shared.name))

      assertEquals(shared.name, db.scanPageDao().get(runA.id)!!.processedName)
      assertTrue(shared.isFile)
    }

  @Test
  fun processedNamesDifferPerRun() {
    assertEquals("proc_p1_v0.jpg", ScanFiles.processedName("p1", 0, "jpg"))
    assertTrue(ScanFiles.processedName("p1", 0, "jpg") != ScanFiles.processedName("p1", 1, "jpg"))
    assertTrue(ScanFiles.processedName("p1", 3, "png").startsWith(ScanFiles.PROCESSED_PREFIX))
  }

  @Test
  fun processingResultOfOldSettingsIsDiscarded() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val started = capture(session.id)
      repo.updatePage(started.id) { it.copy(rotation = 1, processedVersion = it.processedVersion + 1) }
      val late = repo.files.processed(session.id, "proc_old.jpg").apply { writeBytes(byteArrayOf(1)) }

      assertFalse(repo.setProcessed(started, late.name))
      assertNull(db.scanPageDao().get(started.id)!!.processedName)
      assertFalse(late.exists())
    }

  // ---- the reader's text across page edits -------------------------------------------------

  /** Stores [text] as the recognition of [page]'s current image, with [review]. */
  private suspend fun withText(
    page: ScanPageEntity,
    text: RecognizedPage,
    review: ReviewState,
  ): ScanPageEntity {
    val session = repo.session(page.sessionId)!!
    val name = ScanFiles.recognitionName(page.id, page.processedVersion)
    repo.files.recognition(session, name).writeText(RecognizedPageJson.encode(text))
    return repo.updatePage(page.id) {
      it.copy(recognitionName = name, recognitionStatus = RecognitionStatus.DONE.name, reviewState = review.name)
    }!!
  }

  private suspend fun storedText(row: ScanPageEntity): RecognizedPage =
    RecognizedPageJson.decode(repo.files.recognition(repo.session(row.sessionId)!!, row.recognitionName!!).readText())

  /** A recognized line "Bugün okla gittim" on a 40 x 30 page, read by [recognizer]. */
  private fun readPage(recognizer: String = "printed"): RecognizedPage {
    fun box(
      left: Float,
      right: Float,
    ) = DocumentQuad(DocumentPoint(left, 5f), DocumentPoint(right, 5f), DocumentPoint(right, 12f), DocumentPoint(left, 12f))
    val words =
      listOf(
        RecognizedWord("Bugün", box(2f, 12f), 0.9f, WordLevel.OK),
        RecognizedWord("okla", box(14f, 22f), 0.5f, WordLevel.CHECK),
        RecognizedWord("gittim", box(24f, 36f), 0.4f, WordLevel.CHECK),
      )
    return RecognizedPage(recognizer, "2", 40u, 30u, listOf(RecognizedLine(words, TextDirection.LTR, "latin", 0.6f, box(2f, 36f))))
  }

  private fun edited(change: (ScanPageEntity) -> ScanPageEntity): (ScanPageEntity) -> ScanPageEntity =
    { change(it).copy(processedName = null, processedVersion = it.processedVersion + 1) }

  @Test
  fun typedTextFollowsAQuarterTurn() =
    runBlocking {
      val session = repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota")
      val typed = ReviewText.typedPage("\u0628\u0631 \u0627\u06cc\u0643\u06cc\n\u0627\u0648\u0686", 40, 30, rightToLeft = true)!!
      val page = withText(capture(session.id), typed, ReviewState.REVIEWED)
      val before = repo.files.recognition(session, page.recognitionName!!)

      val turned = repo.editPage(page.id, edited { it.copy(rotation = 1) })!!

      assertEquals(ScanFiles.recognitionName(page.id, turned.processedVersion), turned.recognitionName)
      assertEquals(RecognitionStatus.DONE.name, turned.recognitionStatus)
      assertEquals(ReviewState.REVIEWED.name, turned.reviewState)
      assertEquals(ReviewText.turned(typed, 1), storedText(turned))
      assertFalse(before.exists())
      // Three more turns bring the typed rows back to the first size.
      var row = turned
      repeat(3) { row = repo.editPage(page.id, edited { it.copy(rotation = (it.rotation + 1).mod(4)) })!! }
      assertEquals(typed, storedText(row))
    }

  @Test
  fun reviewedTextStaysOnAColourOrAdjustmentChange() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val page = withText(capture(session.id), readPage(), ReviewState.REVIEWED)

      val coloured = repo.editPage(page.id, edited { it.copy(colorMode = "COLOR") })!!
      val adjusted = repo.editPage(page.id, edited { it.copy(filterJson = "{\"brightness\":0.2}") })!!

      assertEquals(ScanFiles.recognitionName(page.id, coloured.processedVersion), coloured.recognitionName)
      assertEquals(ScanFiles.recognitionName(page.id, adjusted.processedVersion), adjusted.recognitionName)
      assertEquals(ReviewState.REVIEWED.name, adjusted.reviewState)
      // The page keeps its size and its ink, so every box stays where it was.
      assertEquals(readPage(), storedText(adjusted))
      assertEquals(listOf(adjusted.originalName, adjusted.recognitionName!!).sorted(), sessionFiles(session.id))
    }

  @Test
  fun correctedHandwritingOnANewOutlineKeepsItsTextAndFitsTheNewImage() =
    runBlocking {
      val session = repo.createSession(ScanKind.HANDWRITING, "Mektup")
      val read = readPage("handwriting")
      val corrected = read.copy(lines = listOf(ReviewText.applyLineEdit(read.lines[0], "Bugün okula gittim")))
      val page = withText(capture(session.id), corrected, ReviewState.NOT_REVIEWED)

      val cropped = repo.editPage(page.id, edited { it.copy(quadJson = "[[1,1],[39,1],[39,29],[1,29]]") })!!

      // The boxes no longer follow the ink; the words, their marks and the correction stay.
      val laid = ReviewText.laidOut(corrected, 40, 30)
      assertEquals(laid, storedText(cropped))
      assertEquals(listOf("Bugün", "okula", "gittim"), storedText(cropped).lines.single().words.map { it.text })
      assertEquals(ReviewState.NOT_REVIEWED.name, cropped.reviewState)

      // The new processed image is 80 x 50: the text is stretched onto it.
      val name = ScanFiles.processedName(page.id, cropped.processedVersion, "jpg")
      repo.files.processed(session.id, name).writeBytes(encoded(80, 50))
      assertTrue(repo.setProcessed(cropped, name))
      val fitted = storedText(repo.page(page.id)!!)
      assertEquals(ReviewText.scaled(laid, 80, 50), fitted)
      assertEquals(80u to 50u, fitted.width to fitted.height)
    }

  @Test
  fun retakenPhotoKeepsTypedText() =
    runBlocking {
      val session = repo.createSession(ScanKind.HANDWRITING, "Defter", language = "ota")
      val typed = ReviewText.typedPage("\u0628\u0631", 40, 30, rightToLeft = true)!!
      val page = withText(capture(session.id), typed, ReviewState.REVIEWED)

      val retaken = (repo.replaceOriginal(page.id) { it.writeBytes(encoded(60, 40)) } as AddPageResult.Added).page

      assertEquals(ScanFiles.recognitionName(page.id, retaken.processedVersion), retaken.recognitionName)
      assertEquals(ReviewState.REVIEWED.name, retaken.reviewState)
      assertEquals(typed, storedText(retaken))
    }

  @Test
  fun retakenReviewedRecognizerTextIsReadAgain() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val page = withText(capture(session.id), readPage(), ReviewState.REVIEWED)
      val before = repo.files.recognition(session, page.recognitionName!!)

      val retaken = (repo.replaceOriginal(page.id) { it.writeBytes(encoded(60, 40)) } as AddPageResult.Added).page

      // The review approved these words on the old photo; the new photo is read again.
      assertNull(retaken.recognitionName)
      assertEquals(RecognitionStatus.NONE.name, retaken.recognitionStatus)
      assertEquals(ReviewState.NOT_REVIEWED.name, retaken.reviewState)
      assertFalse(before.exists())
    }

  @Test
  fun retakenReviewedPageWithOneCorrectionNeedsAnotherCheck() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val read = readPage()
      val corrected = read.copy(lines = listOf(ReviewText.applyLineEdit(read.lines[0], "Bugün okula gittim")))
      val page = withText(capture(session.id), corrected, ReviewState.REVIEWED)

      val retaken = (repo.replaceOriginal(page.id) { it.writeBytes(encoded(60, 40)) } as AddPageResult.Added).page

      // The correction is kept with the rest of the page text, but the recognizer words were
      // approved on the old photo only, so the page is no longer marked as reviewed.
      assertEquals(ScanFiles.recognitionName(page.id, retaken.processedVersion), retaken.recognitionName)
      assertEquals(listOf("Bugün", "okula", "gittim"), storedText(retaken).lines.single().words.map { it.text })
      assertEquals(ReviewState.PARTIAL.name, retaken.reviewState)
    }

  @Test
  fun reviewedPageWithOneCorrectionOnANewOutlineNeedsAnotherCheck() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val read = readPage()
      val corrected = read.copy(lines = listOf(ReviewText.applyLineEdit(read.lines[0], "Bugün okula gittim")))
      val page = withText(capture(session.id), corrected, ReviewState.REVIEWED)

      val cropped = repo.editPage(page.id, edited { it.copy(quadJson = "[[1,1],[39,1],[39,29],[1,29]]") })!!

      assertEquals(ReviewText.laidOut(corrected, 40, 30), storedText(cropped))
      assertEquals(ReviewState.PARTIAL.name, cropped.reviewState)
    }

  @Test
  fun reviewedPageWithOneCorrectionKeepsItsReviewOnATurn() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val read = readPage()
      val corrected = read.copy(lines = listOf(ReviewText.applyLineEdit(read.lines[0], "Bugün okula gittim")))
      val page = withText(capture(session.id), corrected, ReviewState.REVIEWED)

      val turned = repo.editPage(page.id, edited { it.copy(rotation = 1) })!!

      // A turn keeps the review: every box still covers the ink it was checked against.
      assertEquals(ReviewState.REVIEWED.name, turned.reviewState)
    }

  @Test
  fun reviewedRecognizerTextOnANewOutlineIsReadAgain() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val page = withText(capture(session.id), readPage(), ReviewState.REVIEWED)

      val cropped = repo.editPage(page.id, edited { it.copy(quadJson = "[[1,1],[39,1],[39,29],[1,29]]") })!!

      assertNull(cropped.recognitionName)
      assertEquals(RecognitionStatus.NONE.name, cropped.recognitionStatus)
      assertEquals(ReviewState.NOT_REVIEWED.name, cropped.reviewState)
    }

  @Test
  fun unreviewedTextGoesWithItsImage() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val page = withText(capture(session.id), readPage(), ReviewState.NOT_REVIEWED)
      val before = repo.files.recognition(session, page.recognitionName!!)

      val turned = repo.editPage(page.id, edited { it.copy(rotation = 1) })!!

      // The recognizer reads the turned page again; nothing the reader wrote is lost.
      assertNull(turned.recognitionName)
      assertEquals(RecognitionStatus.NONE.name, turned.recognitionStatus)
      assertFalse(before.exists())
    }

  @Test
  fun updatePageLeavesIdentityPositionAndOriginalToTheRepository() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val page = capture(session.id)
      for (edit in listOf<(ScanPageEntity) -> ScanPageEntity>(
        { it.copy(position = 5) },
        { it.copy(originalName = "orig_other.jpg") },
        { it.copy(sessionId = "other") },
      )) {
        try {
          repo.updatePage(page.id, edit)
          fail("edit must be rejected")
        } catch (e: IllegalArgumentException) {
          // Expected: these fields change only through reorder and replaceOriginal.
        }
      }
      assertEquals(page, db.scanPageDao().get(page.id))
      assertNull(repo.updatePage("missing") { it.copy(rotation = 1) })
    }

  @Test
  fun deleteClosesThePositionGap() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Belge")
      val ids = List(4) { capture(session.id).id }

      repo.deletePage(ids[1])
      val next = capture(session.id)

      assertEquals(listOf(ids[0], ids[2], ids[3], next.id), pages(session.id).map { it.id })
      assertEquals(listOf(0, 1, 2, 3), pages(session.id).map { it.position })
    }

  // ---- finished sessions -------------------------------------------------------------------

  @Test
  fun finishedSessionTakesNoNewPhotos() =
    runBlocking {
      insertBook("book3")
      val session = repo.createSession(ScanKind.HANDWRITING, "Not")
      val page = capture(session.id)
      repo.finishSession(session.id, "book3", keepOriginals = true)
      val originals = repo.files.originalsDir("book3").list()!!.sorted()

      for (call in listOf<suspend () -> Unit>(
        { repo.addCapturedPage(session.id) { it.writeBytes(encoded(20, 20)) } },
        { repo.replaceOriginal(page.id) { it.writeBytes(encoded(20, 20)) } },
      )) {
        try {
          call()
          fail("a finished session must not change")
        } catch (e: IllegalStateException) {
          // Expected: only drafts take new photos.
        }
      }
      assertEquals(
        ImportPickedResult(added = 0, rejected = 0, stoppedFull = false, stoppedSessionClosed = true),
        repo.importPickedImages(session.id, listOf(picked(encoded(20, 20), "image/jpeg"))),
      )
      assertEquals(originals, repo.files.originalsDir("book3").list()!!.sorted())
      assertEquals(listOf(page), pages(session.id))
    }

  @Test
  fun deletingTheBookDeletesItsFinishedSession() =
    runBlocking {
      insertBook("book5")
      insertBook("book6")
      val gone = repo.createSession(ScanKind.HANDWRITING, "Not")
      capture(gone.id)
      repo.finishSession(gone.id, "book5", keepOriginals = true)
      val kept = repo.createSession(ScanKind.HANDWRITING, "Not 2")
      val keptPage = capture(kept.id)
      repo.finishSession(kept.id, "book6", keepOriginals = true)

      // The library deletes the row and the originals directory; the foreign key takes the session.
      db.bookDao().deleteById("book5")
      repo.files.originalsDir("book5").deleteRecursively()
      repo.cleanupOrphans()

      assertNull(db.scanSessionDao().get(gone.id))
      assertTrue(pages(gone.id).isEmpty())
      val done = db.scanSessionDao().get(kept.id)!!
      assertTrue(repo.files.original(done, keptPage.originalName).isFile)
    }

  // ---- startup repair ----------------------------------------------------------------------

  @Test
  fun recoverDeletesPartialFilesInKeptOriginals() =
    runBlocking {
      insertBook("book7")
      val session = repo.createSession(ScanKind.HANDWRITING, "Not")
      val page = capture(session.id)
      repo.finishSession(session.id, "book7", keepOriginals = true)
      val partial = File(repo.files.originalsDir("book7"), "orig_z.jpg.part").apply { writeBytes(byteArrayOf(1)) }

      repo.recoverInterrupted()

      assertFalse(partial.exists())
      assertEquals(listOf(page.originalName), repo.files.originalsDir("book7").list()!!.toList())
    }

  @Test
  fun scanWorkCanWaitForStartupRepair() =
    runBlocking {
      val exporting = repo.createSession(ScanKind.DOCUMENT, "Belge")
      repo.setState(exporting.id, ScanState.EXPORTING)
      val waiter = async { repo.awaitStartupRepair() }
      yield()
      assertFalse(waiter.isCompleted)

      repo.repairAtStartup()

      waiter.await()
      assertEquals(ScanState.DRAFT.name, db.scanSessionDao().get(exporting.id)!!.state)
    }

  @Test
  fun userChangesAreRefusedWhileTheSessionIsExported() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Scan")
      val first = capture(session.id)
      val second = capture(session.id)
      val marked = capture(session.id)
      assertTrue(repo.markPendingDelete(marked.id, pending = true))
      repo.setState(session.id, ScanState.EXPORTING)

      assertNull(repo.editPage(first.id) { it.copy(rotation = 1) })
      assertFalse(repo.markPendingDelete(second.id, pending = true))
      assertFalse(repo.reorder(session.id, listOf(second.id, first.id, marked.id)))
      assertFalse(repo.deletePage(first.id))
      val stored = pages(session.id)
      assertEquals(listOf(first.id, second.id, marked.id), stored.map { it.id })
      assertEquals(0, stored.first { it.id == first.id }.rotation)
      assertNull(stored.first { it.id == second.id }.pendingDeleteAt)

      // The export's own changes still apply, and a page marked before the export started (which
      // the export leaves out) is still deleted when its undo window ends.
      assertNotNull(repo.updatePage(first.id) { it.copy(processedVersion = it.processedVersion + 1) })
      assertTrue(repo.deletePage(marked.id))
      assertEquals(listOf(first.id, second.id), pages(session.id).map { it.id })

      repo.setState(session.id, ScanState.DRAFT)
      assertEquals(1, repo.editPage(first.id) { it.copy(rotation = 1) }?.rotation)
      assertTrue(repo.reorder(session.id, listOf(second.id, first.id)))
      assertTrue(repo.markPendingDelete(second.id, pending = true))
    }

  @Test
  fun undoOfADeleteIsRefusedWhileExported() =
    runBlocking {
      val session = repo.createSession(ScanKind.DOCUMENT, "Scan")
      val page = capture(session.id)
      repo.markPendingDelete(page.id, pending = true)
      repo.setState(session.id, ScanState.EXPORTING)

      // The export has left the page out; it cannot come back into a PDF already being written.
      assertFalse(repo.markPendingDelete(page.id, pending = false))
      assertNotNull(pages(session.id).single().pendingDeleteAt)

      repo.setState(session.id, ScanState.DRAFT)
      assertTrue(repo.markPendingDelete(page.id, pending = false))
      assertNull(pages(session.id).single().pendingDeleteAt)
    }
}
