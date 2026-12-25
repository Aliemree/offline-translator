package dev.davidv.translator.library.ottoman

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.scan.recognize.Availability
import dev.davidv.translator.library.scan.recognize.PageRecognizer
import dev.davidv.translator.library.scan.recognize.ProcessedPage
import dev.davidv.translator.library.text.NativeBookEngine
import dev.davidv.translator.library.text.PageText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.CancelToken
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import java.io.File
import java.util.UUID

/**
 * Measures where the Ottoman quality gate sends the pages of local PDFs: kept text layer or the
 * Ottoman recognizer. Not a pass/fail test: it runs only when PDFs were pushed to
 * `<external files>/ota-gate/` (`adb push x.pdf /sdcard/Android/data/<app id>/files/ota-gate/`) and
 * writes one row per page to `ota-gate/result.tsv` there. At most `otaGateMaxPages` pages of each
 * PDF (instrumentation argument, default 100), evenly spaced, are read through the reader's real path (native
 * extraction, page furniture, gate, stored rows); the recognizer is a stub that reads one word, so
 * no model is needed and only the routing is measured. The book has no lexicon pack.
 */
@RunWith(AndroidJUnit4::class)
class OttomanGateMeasurementTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  @Test
  fun measureGateRouting() {
    val dir = File(context.getExternalFilesDir(null), "ota-gate")
    val pdfs = dir.listFiles { file -> file.extension == "pdf" }?.sortedBy { it.name }.orEmpty()
    assumeTrue("no PDFs in $dir", pdfs.isNotEmpty())
    val maxPages = InstrumentationRegistry.getArguments().getString("otaGateMaxPages")?.toInt() ?: DEFAULT_MAX_PAGES
    val app = context.applicationContext as TranslatorApplication
    val db = OkumaHaneDatabase.inMemory(context)
    val booksDir = File(context.cacheDir, "gate-books-${UUID.randomUUID()}")
    val imageDir = File(context.cacheDir, "gate-images-${UUID.randomUUID()}")
    val job = SupervisorJob()
    val repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    val services =
      BookTextServices(
        library = repo,
        engine =
          NativeBookEngine(
            { app.catalogRepository.catalog.value },
            { app.catalogRepository.currentIndexJson() },
            { app.catalogRepository.revision },
          ),
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("tr", "ar", "fa") },
        scope = CoroutineScope(job + Dispatchers.IO),
        ottomanRecognizer = OneWordRecognizer,
        ottomanImageDir = imageDir,
      )
    val json = Json { ignoreUnknownKeys = true }
    val out = StringBuilder("pdf\tpage\tversion\torigin\tletters\tgate\tarabicShare\tbadShare\tfragmentShare\toverPageImage\ttextDamaged\n")
    try {
      for (pdf in pdfs) {
        val id =
          runBlocking {
            val result = repo.import({ pdf.inputStream() }, pdf.name, pdf.length(), pdf.nameWithoutExtension)
            check(result is ImportResult.Imported) { "import of ${pdf.name} failed: $result" }
            db.bookSettingsDao().upsert(BookSettingsEntity(result.bookId, AppLanguages.OTTOMAN, translate = false, viewMode = null))
            result.bookId
          }
        val source = runBlocking { services.pageTextSource(id) }
        val step = (source.pageCount + maxPages - 1) / maxPages
        for (page in 0 until source.pageCount step step) {
          val row =
            try {
              runBlocking { source.pageText(page, AppLanguages.OTTOMAN, 0) }
              runBlocking { db.pageTextDao().get(id, page) }
            } catch (e: Exception) {
              out.append("${pdf.name}\t$page\terror:${e.javaClass.simpleName}\t\t\t\t\t\t\t\t\n")
              continue
            }
          val text = row?.let { json.decodeFromString(PageText.serializer(), it.json) }
          val gate = text?.gate
          val letters = text?.lines?.sumOf { line -> line.text.count(Char::isLetter) } ?: 0
          out.append(
            listOf(
              pdf.name,
              page,
              row?.extractorVersion?.substringBefore(':'),
              text?.origin,
              letters,
              gate?.passed?.let { if (it) "pass" else "fail" } ?: "none",
              gate?.arabicShare,
              gate?.badShare,
              gate?.fragmentShare,
              gate?.overPageImage,
              gate?.textDamaged,
            ).joinToString("\t", postfix = "\n"),
          )
        }
      }
    } finally {
      File(dir, "result.tsv").writeText(out.toString())
      runBlocking { job.cancelAndJoin() }
      db.close()
      booksDir.deleteRecursively()
      imageDir.deleteRecursively()
    }
  }

  private companion object {
    const val DEFAULT_MAX_PAGES = 100
  }

  /** Reads one OK word on every page, so a page sent to the recognizer is stored as OCR. */
  private object OneWordRecognizer : PageRecognizer {
    override val id = "gate-stub"
    override val version = "gate-stub:1"

    override fun availability(): Availability = Availability.Ready

    override suspend fun recognize(
      page: ProcessedPage,
      cancel: CancelToken,
    ): RecognizedPage {
      val quad = DocumentQuad(DocumentPoint(500f, 100f), DocumentPoint(600f, 100f), DocumentPoint(600f, 150f), DocumentPoint(500f, 150f))
      return RecognizedPage(
        "gate-stub",
        version,
        page.width.toUInt(),
        page.height.toUInt(),
        listOf(RecognizedLine(listOf(RecognizedWord("کتاب", quad, 0.9f, WordLevel.OK)), TextDirection.RTL, "arabic", 0.9f, quad)),
      )
    }
  }
}
