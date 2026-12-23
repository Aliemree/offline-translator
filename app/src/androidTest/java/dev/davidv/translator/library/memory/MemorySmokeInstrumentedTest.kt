package dev.davidv.translator.library.memory

import android.content.ComponentCallbacks2
import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.NarrationVoice
import dev.davidv.translator.library.pdf.AndroidPdfOpener
import dev.davidv.translator.library.text.OcrQualityPack
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Memory smoke test of the heavy book path with the installed models: OCR of scanned pages,
 * English→Turkish translation and Turkish narration, for two books one after the other, through
 * the application's governed engines. The process PSS is sampled throughout.
 *
 * The peak must stay below [PEAK_LIMIT_KB] and, once the app is told it is in the background,
 * the PSS must fall back to within [RETAINED_LIMIT_KB] of the PSS before the flow. On a 3 GB
 * emulator the flow peaks at about 870 MB and keeps about 90 MB after the trim; without the
 * engine budget the voice and the translation models stay loaded and about 420 MB remain. Both
 * limits leave room for emulator variance.
 *
 * Skipped when OCR, the en→tr pair or a Turkish voice is not installed, as on CI.
 */
@RunWith(AndroidJUnit4::class)
class MemorySmokeInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val servicesJob = SupervisorJob()
  private val servicesScope = CoroutineScope(servicesJob + Dispatchers.IO)
  private val tempFiles = mutableListOf<File>()
  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var repo: LibraryRepository
  private lateinit var services: BookTextServices

  @Before
  fun setUp() {
    app.ensureServicesInitialized()
    val catalog = app.catalogRepository.catalog.value
    assumeTrue("OCR models are not installed", catalog.ocrEngineReady())
    assumeTrue("en→tr models are not installed", app.bookEngine.canTranslate("en", "tr"))
    assumeTrue("no Turkish voice is installed", app.narrationHasVoice("tr"))
    booksDir = File(context.cacheDir, "books-${UUID.randomUUID()}")
    db = OkumaHaneDatabase.inMemory(context)
    repo = LibraryRepository(booksDir, db, AndroidPdfOpener())
    services =
      BookTextServices(
        library = repo,
        engine = app.bookEngine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { OcrQualityPack.models(app.catalogRepository.currentIndexJson(), File(catalog.baseDir)) },
        catalogLanguages = { setOf("en", "tr") },
        scope = servicesScope,
        heavyWork = app.bookText.heavyWork,
      )
  }

  @After
  fun tearDown() {
    if (!::db.isInitialized) return
    runBlocking { servicesJob.cancelAndJoin() }
    db.close()
    booksDir.deleteRecursively()
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun scannedBooksTranslatedAndNarratedStayWithinBudget() {
    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    settle()
    val baselineKb = Debug.getPss()
    val peakKb = AtomicLong(baselineKb)
    val sampling = AtomicBoolean(true)
    val sampler =
      thread(name = "pss-sampler") {
        while (sampling.get()) {
          peakKb.accumulateAndGet(Debug.getPss(), ::maxOf)
          Thread.sleep(SAMPLE_MILLIS)
        }
      }
    try {
      for (text in BOOKS) readTranslateAndNarrate(importScanned(text))
    } finally {
      sampling.set(false)
      sampler.join()
    }

    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    settle()
    val afterKb = Debug.getPss()
    Log.i(TAG, "PSS baseline=${baselineKb}kB peak=${peakKb.get()}kB afterTrim=${afterKb}kB")

    assertTrue("peak PSS ${peakKb.get()} kB is above $PEAK_LIMIT_KB kB", peakKb.get() < PEAK_LIMIT_KB)
    assertTrue(
      "PSS after trim $afterKb kB keeps more than $RETAINED_LIMIT_KB kB over the baseline $baselineKb kB",
      afterKb - baselineKb < RETAINED_LIMIT_KB,
    )
  }

  private fun readTranslateAndNarrate(bookId: String) =
    runBlocking {
      val page = services.pageSegments(bookId, 0, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      assertTrue("OCR found no sentence", page.segments.isNotEmpty())
      val translated = services.translatedPageSegments(bookId, page.segments, "en", HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
      val turkish = translated.joinToString(" ") { it.text }
      assertTrue("translation is empty", turkish.isNotBlank())
      val audio = app.narrationSynth().synthesize(turkish, "tr", NarrationVoice(null, null), 1f)
      assertTrue("narration produced no audio", audio.isNotEmpty())
    }

  private fun importScanned(text: String): String =
    runBlocking {
      val pdf = TestPdfs.scannedPage(context, text).also { tempFiles += it }
      val result = repo.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      db.bookSettingsDao().upsert(BookSettingsEntity(id, "en", translate = true, viewMode = null))
      id
    }

  /** Lets the asynchronous releases finish and the collector free the bitmaps of the flow. */
  private fun settle() {
    Thread.sleep(SETTLE_MILLIS)
    Runtime.getRuntime().gc()
    Thread.sleep(SETTLE_MILLIS)
  }

  private companion object {
    const val TAG = "MemorySmokeTest"
    const val SAMPLE_MILLIS = 250L
    const val SETTLE_MILLIS = 3_000L
    const val PEAK_LIMIT_KB = 1_100L * 1024L
    const val RETAINED_LIMIT_KB = 250L * 1024L

    val BOOKS =
      listOf(
        "The harbour was quiet before dawn. Fishermen checked their nets in silence while the lighthouse " +
          "turned its slow beam across the water. Nobody spoke of the storm that had passed in the night, " +
          "but every boat carried a little more rope than usual.",
        "In the old library the clocks had stopped long ago. The keeper walked between the shelves with " +
          "a lamp, reading the titles aloud as if the books could hear him, and every evening he wrote one " +
          "line in a notebook that nobody else had ever opened.",
      )
  }
}
