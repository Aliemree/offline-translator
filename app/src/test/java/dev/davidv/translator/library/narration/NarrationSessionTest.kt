package dev.davidv.translator.library.narration

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.AppSettings
import dev.davidv.translator.ResolvedVoice
import dev.davidv.translator.VoiceOverride
import dev.davidv.translator.library.BookTextServices
import dev.davidv.translator.library.LibraryRepository
import dev.davidv.translator.library.data.BookEntity
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.audio.AudioSinkFactory
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.PollSteppedClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfOpenResult
import dev.davidv.translator.library.pdf.PdfOpener
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.text.FakeBookEngine
import dev.davidv.translator.library.text.RawBlock
import dev.davidv.translator.library.text.RawLine
import dev.davidv.translator.library.text.RawPageLayout
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [NarrationSession] over the real library, book text services and database, with scripted page
 * layouts ([FakeBookEngine]), a synthesizer of known length ([FakeNarrationSynth]) and an output
 * on a virtual clock that plays [PLAY_SPEEDUP] times faster than real time. Engines run on real
 * threads, so results are awaited with [awaitUntil].
 *
 * Every page holds three sentences `p{page}:s0..2`; each sentence lasts [ITEM_MS] of audio.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class NarrationSessionTest {
  @get:Rule val folder = TemporaryFolder()

  private lateinit var booksDir: File
  private lateinit var db: OkumaHaneDatabase
  private lateinit var library: LibraryRepository
  private lateinit var bookText: BookTextServices
  private lateinit var prefs: NarrationPreferences
  private val engine = FakeBookEngine().apply { pairs = setOf("en" to "tr") }
  private val failures: MutableList<Throwable> = Collections.synchronizedList(mutableListOf())
  private val scope =
    CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> failures += e })
  private val synth = FakeNarrationSynth(framesFor = { _, _ -> (ITEM_MS * SAMPLE_RATE / 1000).toInt() })
  private var voices = setOf("tr")
  private var settings = AppSettings()
  private val resolveCalls: MutableList<Triple<String, VoiceOverride?, Float?>> = Collections.synchronizedList(mutableListOf())

  private class FakeHandle(
    override val pageCount: Int,
  ) : PdfDocumentHandle {
    override val pageSizes = List(pageCount) { PdfPageSize(595f, 842f) }

    override suspend fun renderPage(
      pageIndex: Int,
      widthPx: Int,
    ): Bitmap = Bitmap.createBitmap(widthPx, widthPx * 842 / 595, Bitmap.Config.ARGB_8888)

    override suspend fun renderRegion(
      pageIndex: Int,
      region: PageRegion,
      outWidthPx: Int,
      outHeightPx: Int,
    ): Bitmap = Bitmap.createBitmap(outWidthPx, outHeightPx, Bitmap.Config.ARGB_8888)

    override fun close() = Unit
  }

  @Before
  fun setUp() {
    booksDir = folder.newFolder("books")
    db = OkumaHaneDatabase.inMemory(ApplicationProvider.getApplicationContext())
    val opener =
      object : PdfOpener {
        override suspend fun open(file: File): PdfOpenResult = PdfOpenResult.Opened(FakeHandle(PAGES))
      }
    library = LibraryRepository(booksDir, db, opener)
    bookText =
      BookTextServices(
        library = library,
        engine = engine,
        pageTextDao = db.pageTextDao(),
        bookSettingsDao = db.bookSettingsDao(),
        segmentTranslationDao = db.segmentTranslationDao(),
        ocrModels = { null },
        catalogLanguages = { setOf("tr", "en") },
        scope = scope,
      )
    prefs = NarrationPreferences(ApplicationProvider.getApplicationContext())
    for (page in 0 until PAGES) {
      val lines = (0 until 3).map { line("Bu sayfa $page içindeki $it numaralı cümle okunuyor.", 300f + 30f * it) }
      engine.layouts[page] = RawPageLayout(page, 595f, 842f, imageCoverage = 0f, imagePxPerPt = 0f, blocks = listOf(RawBlock(lines)))
    }
  }

  @After
  fun tearDown() {
    scope.cancel()
    db.close()
  }

  private fun line(
    text: String,
    y: Float,
  ) = RawLine(
    text = text,
    x0 = 72f,
    y0 = y,
    x1 = 72f + text.length * 6f,
    y1 = y + 12f,
    fontSize = 10f,
    baseline = y + 10f,
    charX0 = List(text.length) { 72f + it * 6f },
    charX1 = List(text.length) { 72f + (it + 1) * 6f },
  )

  private fun session() =
    NarrationSession(
      bookText = bookText,
      library = library,
      settingsDao = db.bookSettingsDao(),
      resolveVoice = { language, override, speed ->
        resolveCalls += Triple(language, override, speed)
        ResolvedVoice(language, override?.packId, override?.voiceName, speed ?: 1f)
      },
      hasVoice = { it in voices },
      voiceInstalled = { language, voice -> language == "tr" && voice.packId == TR_PACK },
      updateSettings = { update -> settings = update(settings) },
      synth = { synth },
      sinkFactory = { AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * 5, PollSteppedClock(POLL_MS * PLAY_SPEEDUP)) } },
      prefs = prefs,
      scope = scope,
      nowMs = System::currentTimeMillis,
    )

  private fun addBook(
    id: String,
    language: String?,
    readMode: ReadMode = ReadMode.TRANSLATION,
    voiceName: String? = null,
    speed: Float? = null,
  ) = runBlocking {
    File(booksDir, "$id.pdf").writeText("%PDF-1.4\n%%EOF")
    db.bookDao().insert(BookEntity(id, "Kitap $id", "$id.pdf", "sha-$id", 1, PAGES, 0, null, null))
    db.bookSettingsDao().upsert(
      BookSettingsEntity(id, language, language != null && language != "tr", null, voiceName, speed, readMode.name),
    )
  }

  private fun awaitUntil(
    message: () -> String,
    condition: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out: ${message()}")
      Thread.sleep(AWAIT_POLL_MS)
    }
  }

  private fun NarrationSession.awaitActive(segmentId: String) =
    awaitUntil({ "waiting for $segmentId, state ${state.value.snapshot}" }) { state.value.snapshot.active?.segmentId == segmentId }

  private fun NarrationSession.awaitStatus(status: NarrationStatus) =
    awaitUntil({ "waiting for $status, state ${state.value}" }) { state.value.snapshot.status == status }

  private fun savedPosition(id: String) = runBlocking { db.readingPositionDao().get(id) }

  @Test
  fun turkishBookNarratesSourceWithTurkishVoice() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.awaitStatus(NarrationStatus.PLAYING)
    session.awaitActive("p0:s0")
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals("Kitap b1", session.state.value.bookTitle)
    assertTrue("translations ${engine.translateCalls}", engine.translateCalls.isEmpty())
    assertTrue("spoken ${synth.calls}", synth.calls.first().first.startsWith("Bu sayfa"))
    assertTrue(failures.isEmpty())
  }

  @Test
  fun foreignBookDefaultsToTranslation() {
    addBook("b1", "en")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.awaitActive("p0:s0")
    assertEquals(ReadMode.TRANSLATION, session.state.value.readMode)
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals(NarrationStatus.PLAYING, session.state.value.snapshot.status)
    assertFalse(engine.translateCalls.isEmpty())
  }

  @Test
  fun originalModeWithoutSourceVoiceIsNoVoice() {
    addBook("b1", "en", readMode = ReadMode.ORIGINAL)
    val session = session()
    runBlocking { session.startBook("b1") }

    val state = session.state.value
    assertEquals(NarrationStatus.ERROR, state.snapshot.status)
    assertEquals(NarrationError.NoVoice("en"), state.snapshot.error)
    assertEquals("en", state.voiceLanguage)
    assertTrue(synth.calls.isEmpty())
  }

  @Test
  fun missingTurkishVoiceIsNoVoice() {
    voices = emptySet()
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    assertEquals(NarrationError.NoVoice("tr"), session.state.value.snapshot.error)
    assertEquals(NarrationStatus.ERROR, session.state.value.snapshot.status)
    assertTrue(synth.calls.isEmpty())
  }

  @Test
  fun unknownLanguageLeavesTheChoiceToTheUser() {
    addBook("b1", null)
    val session = session()
    runBlocking { session.startBook("b1") }

    val state = session.state.value
    assertEquals("b1", state.bookId)
    assertNull(state.voiceLanguage)
    assertEquals(NarrationStatus.IDLE, state.snapshot.status)
    assertNull(state.snapshot.error)
    assertTrue(synth.calls.isEmpty())
  }

  @Test
  fun positionWrittenOnEveryItemChange() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    for (segment in listOf("p0:s0", "p0:s1", "p0:s2")) {
      session.awaitActive(segment)
      awaitUntil({ "position ${savedPosition("b1")} while $segment plays" }) {
        val saved = savedPosition("b1")
        saved?.segmentId == segment || saved?.segmentId == session.state.value.snapshot.active?.segmentId
      }
    }
    session.pause()
    session.awaitStatus(NarrationStatus.PAUSED)
    val active = session.state.value.snapshot.active!!
    awaitUntil({ "position ${savedPosition("b1")}, active $active" }) { savedPosition("b1")?.segmentId == active.segmentId }
    assertEquals(active.pageIndex, savedPosition("b1")!!.pageIndex)
    assertEquals("b1", prefs.lastBookId)
  }

  @Test
  fun freshSessionResumesFromSavedSegment() {
    addBook("b1", "tr")
    val first = session()
    runBlocking { first.startBook("b1") }
    first.awaitActive("p1:s1")
    first.pause()
    first.awaitStatus(NarrationStatus.PAUSED)
    val saved = first.state.value.snapshot.active!!.segmentId
    awaitUntil({ "position ${savedPosition("b1")}" }) { savedPosition("b1")?.segmentId == saved }
    first.stop()

    val second = session()
    assertEquals("b1" to NarrationStart(segmentPage(saved)!!, saved), runBlocking { second.lastBook() })
    val heard = Collections.synchronizedList(mutableListOf<String>())
    scope.launch { second.state.collect { state -> state.snapshot.active?.let { heard += it.segmentId } } }
    runBlocking { second.startBook("b1") }
    awaitUntil({ "heard $heard" }) { heard.isNotEmpty() }
    assertEquals(saved, heard.first())
  }

  @Test
  fun bookVoiceOverridesGlobalOnlyForItsLanguage() {
    voices = setOf("tr", "en")
    addBook("b1", "en", voiceName = "$TR_PACK|ayse", speed = 1.3f)
    val session = session()
    runBlocking { session.startBook("b1") }
    assertEquals(Triple("tr", VoiceOverride(TR_PACK, "ayse"), 1.3f), resolveCalls.last())

    runBlocking { session.setReadMode(ReadMode.ORIGINAL) }
    assertEquals(Triple("en", null, 1.3f), resolveCalls.last())
    assertEquals("en", session.state.value.voiceLanguage)
    assertEquals(ReadMode.ORIGINAL, session.state.value.readMode)
    assertEquals("ORIGINAL", runBlocking { db.bookSettingsDao().get("b1") }!!.readMode)
  }

  @Test
  fun setVoiceBookOnlyWritesBookSettingsElseGlobal() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    runBlocking { session.setVoice(VoiceOverride(TR_PACK, "ayse"), 1.2f, bookOnly = true) }
    val bookRow = runBlocking { db.bookSettingsDao().get("b1") }!!
    assertEquals("$TR_PACK|ayse", bookRow.voiceName)
    assertEquals(1.2f, bookRow.speechSpeed)
    assertEquals(AppSettings(), settings)
    assertEquals(Triple("tr", VoiceOverride(TR_PACK, "ayse"), 1.2f), resolveCalls.last())

    runBlocking { session.setVoice(VoiceOverride(TR_PACK, "fatma"), 0.8f, bookOnly = false) }
    val cleared = runBlocking { db.bookSettingsDao().get("b1") }!!
    assertNull(cleared.voiceName)
    assertNull(cleared.speechSpeed)
    assertEquals("$TR_PACK|fatma", settings.ttsVoiceOverrides["tr"])
    assertEquals(0.8f, settings.ttsPlaybackSpeedOverrides["tr:fatma"])
    assertEquals(Triple("tr", null, null), resolveCalls.last())
  }

  @Test
  fun startingOtherBookStopsFirst() {
    addBook("b1", "tr")
    addBook("b2", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.awaitActive("p0:s1")

    runBlocking { session.startBook("b2") }
    session.awaitActive("p0:s0")
    assertEquals("b2", session.state.value.bookId)
    // A write queued just before the switch may still land; nothing may follow it.
    Thread.sleep(GATE_WAIT_MS)
    val first = savedPosition("b1")
    Thread.sleep(3 * ITEM_MS / PLAY_SPEEDUP)
    assertEquals(first, savedPosition("b1"))
    assertEquals(NarrationStatus.PLAYING, session.state.value.snapshot.status)
    assertNotNull(savedPosition("b2"))
  }

  @Test
  fun bookDeletedWhileNarratingStopsCleanly() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.awaitActive("p0:s1")

    runBlocking { library.delete("b1") }
    assertNull(session.state.value.bookId)
    assertEquals(NarrationStatus.IDLE, session.state.value.snapshot.status)
    Thread.sleep(3 * ITEM_MS / PLAY_SPEEDUP)
    assertNull(session.state.value.bookId)
    assertNull(savedPosition("b1"))
    assertNull(prefs.lastBookId)
    assertNull(runBlocking { session.lastBook() })
    assertTrue("failures $failures", failures.isEmpty())
  }

  @Test
  fun workGateAttachedWhilePlaying() {
    addBook("b1", "tr")
    // Synthesis stays slower than playback, so ready audio stays low and the worker stays busy.
    synth.delayMs = { 60_000 }
    val session = session()
    runBlocking { session.startBook("b1") }
    awaitUntil({ "synthesis ${synth.calls}" }) { synth.calls.isNotEmpty() }

    val ran = AtomicBoolean(false)
    scope.launch { bookText.heavyWork.run(HeavyWorkQueue.PRIORITY_PREFETCH) { ran.set(true) } }
    Thread.sleep(GATE_WAIT_MS)
    assertFalse("prefetch ran while narration was preparing", ran.get())

    session.stop()
    awaitUntil({ "prefetch after stop" }) { ran.get() }
    assertEquals(NarrationStatus.IDLE, session.state.value.snapshot.status)
  }

  private companion object {
    const val PAGES = 4
    const val SAMPLE_RATE = 22_050
    const val ITEM_MS = 600L
    const val POLL_MS = 50L
    const val PLAY_SPEEDUP = 4L
    const val TR_PACK = "tr-pack"
    const val AWAIT_TIMEOUT_MS = 10_000L
    const val AWAIT_POLL_MS = 10L
    const val GATE_WAIT_MS = 300L
  }
}
