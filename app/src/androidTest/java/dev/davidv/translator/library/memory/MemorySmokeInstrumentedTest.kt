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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * translation into Turkish and Turkish narration, for a Polish and then an Italian book, through
 * the application's governed engines. The process PSS is sampled throughout.
 *
 * Checked without any trim signal: the second book's pair evicts the first book's models, and
 * once OCR has stayed idle past its timeout it is freed. The peak must stay below
 * [PEAK_LIMIT_KB]. Finally, once the app is told it is in the background, the PSS must fall back
 * to within [RETAINED_LIMIT_KB] of the PSS before the flow.
 *
 * Skipped when OCR, the pl→tr and it→tr pairs or a Turkish voice is not installed, as on CI.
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
    for ((language, _) in BOOKS) {
      assumeTrue("$language→tr models are not installed", app.bookEngine.canTranslate(language, "tr"))
    }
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
        catalogLanguages = { BOOKS.map { it.first }.toSet() + setOf("en", "tr") },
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
          // Only this thread writes peakKb, so a plain read-compare-set keeps the maximum;
          // AtomicLong.accumulateAndGet needs API 24.
          val sample = Debug.getPss()
          if (sample > peakKb.get()) peakKb.set(sample)
          Thread.sleep(SAMPLE_MILLIS)
        }
      }
    val governor = app.engineGovernor
    var nativeAtEnd = 0L
    var ocrLoadedAtEnd = false
    try {
      for ((language, text) in BOOKS) readTranslateAndNarrate(importScanned(text, language), language)
      nativeAtEnd = Debug.getNativeHeapAllocatedSize()
      ocrLoadedAtEnd = HeavyEngine.OCR in governor.loadedEngines()
      // The Italian pair needs it→en and en→tr; the Polish book's pl→en is gone without a trim.
      assertEquals(TranslationModelBudget().modelsFor("it", "tr").toSet(), governor.loadedModels().toSet())
      Thread.sleep(EngineMemoryGovernor.OCR_IDLE_MILLIS + SETTLE_MILLIS)
    } finally {
      sampling.set(false)
      sampler.join()
    }
    val nativeAfterIdle = Debug.getNativeHeapAllocatedSize()
    val idleKb = Debug.getPss()
    assertFalse("OCR is still loaded after its idle time", HeavyEngine.OCR in governor.loadedEngines())
    // The budget may already have freed OCR to make room for the voice.
    if (ocrLoadedAtEnd) {
      assertTrue(
        "native heap did not shrink once OCR went idle: ${nativeAtEnd / MIB} -> ${nativeAfterIdle / MIB} MiB",
        nativeAfterIdle < nativeAtEnd,
      )
    }

    app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
    settle()
    val afterKb = Debug.getPss()
    Log.i(
      TAG,
      "PSS baseline=${baselineKb}kB peak=${peakKb.get()}kB idle=${idleKb}kB afterTrim=${afterKb}kB " +
        "native end=${nativeAtEnd / MIB}MiB (OCR loaded: $ocrLoadedAtEnd) idle=${nativeAfterIdle / MIB}MiB",
    )

    assertTrue("peak PSS ${peakKb.get()} kB is above $PEAK_LIMIT_KB kB", peakKb.get() < PEAK_LIMIT_KB)
    assertTrue(
      "PSS after trim $afterKb kB keeps more than $RETAINED_LIMIT_KB kB over the baseline $baselineKb kB",
      afterKb - baselineKb < RETAINED_LIMIT_KB,
    )
  }

  private fun readTranslateAndNarrate(
    bookId: String,
    language: String,
  ) = runBlocking {
    val page = services.pageSegments(bookId, 0, language, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
    assertTrue("OCR found no sentence", page.segments.isNotEmpty())
    val translated = services.translatedPageSegments(bookId, page.segments, language, HeavyWorkQueue.PRIORITY_VISIBLE_PAGE)
    val turkish = translated.joinToString(" ") { it.text }
    assertTrue("translation is empty", turkish.isNotBlank())
    val audio = app.narrationSynth().synthesize(turkish, "tr", NarrationVoice(null, null), 1f)
    assertTrue("narration produced no audio", audio.isNotEmpty())
  }

  private fun importScanned(
    text: String,
    language: String,
  ): String =
    runBlocking {
      val pdf = TestPdfs.scannedPage(context, text).also { tempFiles += it }
      val result = repo.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Başlıksız")
      assertTrue("import failed: $result", result is ImportResult.Imported)
      val id = (result as ImportResult.Imported).bookId
      db.bookSettingsDao().upsert(BookSettingsEntity(id, language, translate = true, viewMode = null))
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

    // Two source languages, so the second book switches the translation pair.
    val BOOKS =
      listOf(
        "pl" to
          "Port był cichy przed świtem. Rybacy w milczeniu sprawdzali sieci, a latarnia morska powoli " +
          "obracała swoje światło nad wodą. Nikt nie mówił o burzy, która przeszła w nocy.",
        "it" to
          "Nella vecchia biblioteca gli orologi si erano fermati da tempo. Il custode camminava tra gli " +
          "scaffali con una lampada e ogni sera scriveva una riga in un quaderno che nessuno aveva mai aperto.",
      )
  }
}
