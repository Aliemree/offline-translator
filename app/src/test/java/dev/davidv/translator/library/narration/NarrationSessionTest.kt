package dev.davidv.translator.library.narration

import android.content.Context
import android.content.SharedPreferences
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
import dev.davidv.translator.library.narration.testing.VirtualClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.ottoman.AppLanguages
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OtaSpoken
import dev.davidv.translator.library.ottoman.OttomanNarrationText
import dev.davidv.translator.library.ottoman.OttomanPreferences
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
import dev.davidv.translator.parseVoiceOverride
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * [NarrationSession] over the real library, book text services and database, with scripted page
 * layouts ([FakeBookEngine]) and a synthesizer of known length ([FakeNarrationSynth]).
 *
 * Playback is driven by the test: the output plays against [StepClock], which moves only when
 * [step] advances it, and [step] returns once the engine has polled the new time twice. The
 * session copies the engine state within the same poll, so after a step the state shows exactly
 * the sentence at that time and no sentence can be passed over unseen. Engines and the database
 * still run on real threads; [awaitUntil] waits for conditions that stay true once reached.
 *
 * Every page holds three sentences `p{page}:s0..2`; each sentence lasts [ITEM_MS] of audio, three
 * steps of [STEP_MS].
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
  private val handler = CoroutineExceptionHandler { _, e -> failures += e }
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)

  // The session gets a scope of its own, so the jobs it leaves running can be counted.
  private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
  private val synth = FakeNarrationSynth(framesFor = { _, _ -> (ITEM_MS * SAMPLE_RATE / 1000).toInt() })
  private val clock = StepClock()

  // The voice of every synthesis call, in call order.
  private val spokenVoices: MutableList<NarrationVoice> = Collections.synchronizedList(mutableListOf())
  private val recordingSynth =
    object : NarrationSynth {
      override suspend fun synthesize(
        text: String,
        language: String,
        voice: NarrationVoice,
        speed: Float,
      ) = synth.synthesize(text, language, voice, speed).also { spokenVoices += voice }
    }
  private var voices = setOf("tr")
  private var settings = AppSettings()
  private val resolveCalls: MutableList<Triple<String, VoiceOverride?, Float?>> = Collections.synchronizedList(mutableListOf())

  /** A clock that moves only when the test advances [now]; [reads] counts the engine's head polls. */
  private class StepClock : VirtualClock {
    @Volatile var now = 0L
    val reads = AtomicInteger()

    override fun nowMs(): Long {
      reads.incrementAndGet()
      return now
    }
  }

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
        // As the app: its own languages (Ottoman Turkish) join the catalog's.
        catalogLanguages = { setOf("tr", "en") + AppLanguages.ALL },
        scope = scope,
      )
    prefs = NarrationPreferences(ApplicationProvider.getApplicationContext<Context>())
    for (page in 0 until PAGES) {
      val lines = (0 until 3).map { line("Bu sayfa $page içindeki $it numaralı cümle okunuyor.", 300f + 30f * it) }
      engine.layouts[page] = RawPageLayout(page, 595f, 842f, imageCoverage = 0f, imagePxPerPt = 0f, blocks = listOf(RawBlock(lines)))
    }
  }

  @After
  fun tearDown() {
    sessionScope.cancel()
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

  private fun session(
    preferences: NarrationPreferences = prefs,
    engineDispatcher: () -> CoroutineDispatcher = NarrationEngine::confinedDispatcher,
    ottomanText: (String) -> OttomanNarrationText? = { null },
    ottomanPrefs: OttomanPreferences? = null,
  ) = NarrationSession(
    bookText = bookText,
    library = library,
    settingsDao = db.bookSettingsDao(),
    resolveVoice = { language, override, speed ->
      resolveCalls += Triple(language, override, speed)
      // As the speech service: without a book voice, the global voice of the language.
      val voice = override ?: parseVoiceOverride(settings.ttsVoiceOverrides[language])
      ResolvedVoice(language, voice?.packId, voice?.voiceName, speed ?: 1f)
    },
    hasVoice = { it in voices },
    voiceInstalled = { language, voice -> language == "tr" && voice.packId == TR_PACK },
    updateSettings = { update -> settings = update(settings) },
    synth = { recordingSynth },
    sinkFactory = { AudioSinkFactory { rate -> VirtualClockAudioSink(rate, rate * 5, clock) } },
    prefs = preferences,
    scope = sessionScope,
    nowMs = System::currentTimeMillis,
    engineDispatcher = engineDispatcher,
    engineConfig = EngineConfig(pollMs = POLL_MS),
    ottomanText = ottomanText,
    ottomanPrefs = ottomanPrefs,
  )

  private fun addBook(
    id: String,
    language: String?,
    readMode: ReadMode = ReadMode.TRANSLATION,
    voiceName: String? = null,
    speed: Float? = null,
    pages: Int = PAGES,
  ) = runBlocking {
    File(booksDir, "$id.pdf").writeText("%PDF-1.4\n%%EOF")
    db.bookDao().insert(BookEntity(id, "Kitap $id", "$id.pdf", "sha-$id", 1, pages, 0, null, null))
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

  private fun NarrationSession.status() = state.value.snapshot.status

  private fun NarrationSession.active() = state.value.snapshot.active?.segmentId

  private fun NarrationSession.outputRunning() = status() == NarrationStatus.PLAYING || status() == NarrationStatus.BUFFERING

  /** Advances playback by [STEP_MS] and returns once the engine has polled the new time twice. */
  private fun NarrationSession.step() {
    val reads = clock.reads.get()
    clock.now += STEP_MS
    awaitUntil({ "engine poll after step, state ${state.value.snapshot}" }) { clock.reads.get() >= reads + 2 || !outputRunning() }
  }

  /** Steps playback until [condition] holds; waits without stepping while the output is not running. */
  private fun NarrationSession.stepUntil(
    message: () -> String,
    condition: () -> Boolean,
  ) {
    val deadline = System.currentTimeMillis() + AWAIT_TIMEOUT_MS
    while (!condition()) {
      if (System.currentTimeMillis() > deadline) throw AssertionError("Timed out: ${message()}, state ${state.value.snapshot}")
      if (outputRunning()) step() else Thread.sleep(AWAIT_POLL_MS)
    }
  }

  private fun NarrationSession.playUntil(segmentId: String) = stepUntil({ "waiting for $segmentId" }) { active() == segmentId }

  private fun NarrationSession.awaitStatus(status: NarrationStatus) =
    awaitUntil({ "waiting for $status, state ${state.value}" }) { status() == status }

  private fun savedPosition(id: String) = runBlocking { db.readingPositionDao().get(id) }

  private fun awaitSaved(
    id: String,
    segmentId: String,
  ) = awaitUntil({ "position ${savedPosition(id)}, expected $segmentId" }) { savedPosition(id)?.segmentId == segmentId }

  private fun sessionJobs() = sessionScope.coroutineContext[Job]!!.children.count()

  @Test
  fun turkishBookNarratesSourceWithTurkishVoice() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s0")
    assertEquals(NarrationStatus.PLAYING, session.status())
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals("Kitap b1", session.state.value.bookTitle)
    assertTrue("translations ${engine.translateCalls}", engine.translateCalls.isEmpty())
    assertTrue("spoken ${synth.calls}", synth.calls.first().first.startsWith("Bu sayfa"))
    assertTrue("failures $failures", failures.isEmpty())
  }

  @Test
  fun sleepTimerInMinutesKeepsTheChoiceAndItsDeadline() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s0")

    val before = System.currentTimeMillis()
    session.setSleepTimer(SleepChoice.Minutes(15))
    awaitUntil({ "sleep ${session.state.value.snapshot.sleep}" }) { session.state.value.snapshot.sleep != null }

    val timer = session.state.value.snapshot.sleep as SleepTimer.AtTime
    assertEquals(15, timer.minutes)
    assertTrue("deadline ${timer.deadlineMs}", timer.deadlineMs in before + 15 * 60_000L..System.currentTimeMillis() + 15 * 60_000L)
  }

  @Test
  fun foreignBookDefaultsToTranslation() {
    addBook("b1", "en")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s0")
    assertEquals(ReadMode.TRANSLATION, session.state.value.readMode)
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals(NarrationStatus.PLAYING, session.status())
    assertFalse(engine.translateCalls.isEmpty())
  }

  @Test
  fun ottomanBookReadsTheNarrationLayerAndKeepsItsPlaceOnSwitch() {
    addBook("b1", "ota", readMode = ReadMode.TRANSLATION)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val ottomanPrefs = OttomanPreferences(context.getSharedPreferences("ota-narration-test", Context.MODE_PRIVATE))
    ottomanPrefs.narrationLayer = OtaLayer.LATN
    val asked: MutableList<Pair<String, OtaLayer>> = Collections.synchronizedList(mutableListOf())
    val reader =
      OttomanNarrationText { segments, _, layer ->
        segments.map {
          asked += it.id to layer
          OtaSpoken.Text(if (layer == OtaLayer.LATN) "Latin kitâb ${words[it.index]}" else "Günümüz kitap ${words[it.index]}")
        }
      }
    val session = session(ottomanText = { reader }, ottomanPrefs = ottomanPrefs)
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s1")
    // The stored read mode says translation; the Ottoman narration layer of Settings wins.
    assertEquals(ReadMode.ORIGINAL, session.state.value.readMode)
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals(ReadMode.ORIGINAL, runBlocking { session.readMode("b1") })
    assertTrue(synth.calls.map { it.first }.contains("Latin kitab bir"))
    assertTrue(engine.translateCalls.isEmpty())

    runBlocking { session.setReadMode("b1", ReadMode.TRANSLATION) }
    assertEquals(OtaLayer.MODERN, ottomanPrefs.narrationLayer)
    assertEquals(ReadMode.TRANSLATION, session.state.value.readMode)
    val heard = Collections.synchronizedList(mutableListOf<String>())
    session.stepUntil({ "waiting for the present-day layer, heard $heard" }) {
      session.active()?.let { if (heard.lastOrNull() != it) heard += it }
      synth.calls.any { it.first.startsWith("Günümüz kitap") } && session.active() == "p1:s0"
    }
    // The switch applies after the sentence being heard: narration goes on, never back to the page start.
    assertFalse("restarted: $heard", heard.contains("p0:s0"))
    assertTrue(engine.translateCalls.isEmpty())
    assertTrue(asked.any { it.second == OtaLayer.MODERN })
  }

  @Test
  fun weaklyDetectedOttomanBookSharesTheNarrationLayer() {
    // One page voting for Ottoman returns it without storing it, so the book row keeps no language.
    addBook("b1", null, readMode = ReadMode.TRANSLATION, pages = 1)
    engine.detect = { "ota" }
    val context = ApplicationProvider.getApplicationContext<Context>()
    val ottomanPrefs = OttomanPreferences(context.getSharedPreferences("ota-weak-test", Context.MODE_PRIVATE))
    ottomanPrefs.narrationLayer = OtaLayer.LATN
    val session =
      session(ottomanText = {
        OttomanNarrationText {
            segments,
            _,
            _,
          ->
          segments.map { OtaSpoken.Text("x") }
        }
      }, ottomanPrefs = ottomanPrefs)

    assertEquals(ReadMode.ORIGINAL, runBlocking { session.readMode("b1") })
    runBlocking { session.setReadMode("b1", ReadMode.TRANSLATION) }
    assertEquals(OtaLayer.MODERN, ottomanPrefs.narrationLayer)
    assertEquals(ReadMode.TRANSLATION, runBlocking { session.readMode("b1") })
    runBlocking { session.setReadMode("b1", ReadMode.ORIGINAL) }
    assertEquals(OtaLayer.LATN, ottomanPrefs.narrationLayer)
    assertEquals(ReadMode.ORIGINAL, runBlocking { session.readMode("b1") })
    assertNull(runBlocking { db.bookSettingsDao().get("b1")?.sourceLanguage })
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
    assertEquals(NarrationStatus.ERROR, session.status())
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

    for (segment in listOf("p0:s0", "p0:s1", "p0:s2", "p1:s0")) {
      session.playUntil(segment)
      // Playback does not move until the next step, so the newest write is this sentence.
      awaitSaved("b1", segment)
      assertEquals(segmentPage(segment), savedPosition("b1")!!.pageIndex)
    }
    assertEquals("b1", prefs.lastBookId)
  }

  @Test
  fun freshSessionResumesFromSavedSegment() {
    addBook("b1", "tr")
    val first = session()
    runBlocking { first.startBook("b1") }
    first.playUntil("p1:s1")
    first.pause()
    first.awaitStatus(NarrationStatus.PAUSED)
    awaitSaved("b1", "p1:s1")
    first.stop()

    val second = session()
    assertEquals("b1" to NarrationStart(1, "p1:s1"), runBlocking { second.lastBook() })
    runBlocking { second.startBook("b1") }
    second.stepUntil({ "first sentence of the second session" }) { second.active() != null }
    assertEquals("p1:s1", second.active())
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
  fun voiceAndReadModeOfAnotherBookLeaveTheSelectedBook() {
    voices = setOf("tr", "en")
    addBook("b1", "tr")
    addBook("b2", "en")
    val session = session()
    runBlocking { session.startBook("b1") }
    resolveCalls.clear()

    runBlocking { session.setVoice("b2", "tr", VoiceOverride(TR_PACK, "ayse"), 1.2f, bookOnly = true) }
    runBlocking { session.setReadMode("b2", ReadMode.ORIGINAL) }

    val other = runBlocking { db.bookSettingsDao().get("b2") }!!
    assertEquals("$TR_PACK|ayse", other.voiceName)
    assertEquals(1.2f, other.speechSpeed)
    assertEquals("ORIGINAL", other.readMode)
    val selected = runBlocking { db.bookSettingsDao().get("b1") }!!
    assertNull(selected.voiceName)
    assertEquals("b1", session.state.value.bookId)
    assertEquals("tr", session.state.value.voiceLanguage)
    assertEquals(AppSettings(), settings)

    // A global change made for a book without a binding still reaches the selected book.
    runBlocking { session.setVoice(null, "tr", VoiceOverride(TR_PACK, "fatma"), 0.8f, bookOnly = false) }
    assertEquals("$TR_PACK|fatma", settings.ttsVoiceOverrides["tr"])
    assertEquals(Triple("tr", null, null), resolveCalls.last())
  }

  @Test
  fun clearBookVoiceFollowsGlobalAndKeepsIt() {
    addBook("b1", "tr", voiceName = "$TR_PACK|ayse", speed = 1.3f)
    settings = AppSettings().withNarrationVoice("tr", VoiceOverride(TR_PACK, "fatma"), 0.8f)
    val before = settings
    val session = session()
    runBlocking { session.startBook("b1") }

    runBlocking { session.clearBookVoice("b1") }

    val row = runBlocking { db.bookSettingsDao().get("b1") }!!
    assertNull(row.voiceName)
    assertNull(row.speechSpeed)
    assertEquals(before, settings)
    assertEquals(Triple("tr", null, null), resolveCalls.last())
  }

  @Test
  fun startingOtherBookStopsFirst() {
    addBook("b1", "tr")
    addBook("b2", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s1")
    awaitSaved("b1", "p0:s1")

    runBlocking { session.startBook("b2") }
    session.playUntil("p0:s0")
    assertEquals("b2", session.state.value.bookId)
    session.playUntil("p0:s2")
    assertEquals("p0:s1", savedPosition("b1")!!.segmentId)
    assertEquals(NarrationStatus.PLAYING, session.status())
    assertNotNull(savedPosition("b2"))
  }

  @Test
  fun startingTheSameBookAgainNeitherRestartsNorJumps() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s1")

    runBlocking { session.startBook("b1") }
    assertEquals(NarrationStatus.PLAYING, session.status())
    assertEquals("p0:s1", session.active())

    session.pause()
    session.awaitStatus(NarrationStatus.PAUSED)
    runBlocking { session.startBook("b1") }
    session.awaitStatus(NarrationStatus.PLAYING)
    assertEquals("p0:s1", session.active())
    session.playUntil("p0:s2")
    val texts = synth.calls.map { it.first }
    assertEquals("synthesized again: $texts", texts.distinct(), texts)
  }

  @Test
  fun playAfterTheEndRestartsTheBook() {
    addBook("b1", "tr", pages = 1)
    val session = session()
    runBlocking { session.startBook("b1") }
    session.stepUntil({ "end of book" }) { session.status() == NarrationStatus.ENDED }
    awaitSaved("b1", "p0:s2")
    assertEquals("b1" to NarrationStart(0, null), runBlocking { session.lastBook() })

    session.play()
    session.awaitStatus(NarrationStatus.PLAYING)
    session.playUntil("p0:s0")
  }

  @Test
  fun startAfterTheEndAndAStopRestartsTheBook() {
    addBook("b1", "tr", pages = 1)
    val first = session()
    runBlocking { first.startBook("b1") }
    first.stepUntil({ "end of book" }) { first.status() == NarrationStatus.ENDED }
    awaitSaved("b1", "p0:s2")
    first.stop()

    val second = session()
    runBlocking { second.startBook("b1") }
    second.stepUntil({ "first sentence after the end" }) { second.active() != null }
    assertEquals("p0:s0", second.active())
  }

  @Test
  fun startAtAChosenSentenceAfterTheEndClearsTheRestart() {
    addBook("b1", "tr", pages = 1)
    val session = session()
    runBlocking { session.startBook("b1") }
    session.stepUntil({ "end of book" }) { session.status() == NarrationStatus.ENDED }
    assertNotNull(prefs.finished)
    session.stop()

    runBlocking { session.startBook("b1", NarrationStart(0, "p0:s1")) }

    assertNull(prefs.finished)
    session.stepUntil({ "chosen sentence" }) { session.active() != null }
    assertEquals("p0:s1", session.active())
  }

  @Test
  fun seekWhileBlockedNeverRestartsAFinishedBook() {
    addBook("b1", "tr", pages = 1)
    val session = session()
    runBlocking { session.startBook("b1") }
    session.stepUntil({ "end of book" }) { session.status() == NarrationStatus.ENDED }

    session.setPlaybackBlocked(true)
    session.seekTo(NarrationStart(0, "p0:s0"))
    Thread.sleep(GATE_WAIT_MS)

    assertEquals(NarrationStatus.ENDED, session.status())
  }

  @Test
  fun bookDeletedWhileNarratingStopsCleanly() {
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s1")

    runBlocking { library.delete("b1") }
    assertNull(session.state.value.bookId)
    assertEquals(NarrationStatus.IDLE, session.status())
    clock.now += 10 * ITEM_MS
    Thread.sleep(GATE_WAIT_MS)
    assertNull(session.state.value.bookId)
    assertNull(savedPosition("b1"))
    assertNull(prefs.lastBookId)
    assertNull(runBlocking { session.lastBook() })
    assertTrue("failures $failures", failures.isEmpty())
  }

  @Test
  fun workGateAttachedWhilePlaying() {
    addBook("b1", "tr")
    // Synthesis never finishes, so ready audio stays at zero and the worker stays busy.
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
    assertEquals(NarrationStatus.IDLE, session.status())
  }

  @Test
  fun failedBindLeavesNothingRunning() {
    addBook("b1", "tr")
    val real = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("failing", Context.MODE_PRIVATE)
    val failing =
      Proxy.newProxyInstance(SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
        if (method.name == "edit") throw IllegalStateException("storage unavailable")
        method.invoke(real, *(args ?: emptyArray()))
      } as SharedPreferences
    val session = session(NarrationPreferences(failing))
    val jobs = sessionJobs()

    runBlocking { session.startBook("b1") }

    assertEquals(NarrationStatus.ERROR, session.status())
    awaitUntil({ "session jobs ${sessionJobs()}, before $jobs" }) { sessionJobs() == jobs }
    val ran = AtomicBoolean(false)
    scope.launch { bookText.heavyWork.run(HeavyWorkQueue.PRIORITY_PREFETCH) { ran.set(true) } }
    awaitUntil({ "prefetch after failed start" }) { ran.get() }
    assertTrue("spoken ${synth.calls}", synth.calls.isEmpty())
  }

  @Test
  fun blockedPlaybackStaysPausedUntilReleased() {
    addBook("b1", "tr")
    addBook("b2", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s1")

    session.setPlaybackBlocked(true)
    session.awaitStatus(NarrationStatus.PAUSED)
    session.play()
    runBlocking { session.startBook("b2") }
    Thread.sleep(GATE_WAIT_MS)
    assertEquals(NarrationStatus.PAUSED, session.status())
    assertEquals("b1", session.state.value.bookId)
    assertNotEquals(NarrationStatus.PLAYING, session.status())

    session.setPlaybackBlocked(false)
    session.play()
    session.awaitStatus(NarrationStatus.PLAYING)
    assertEquals("p0:s1", session.active())
  }

  /**
   * Starts [id], a book of unknown language, in the background with its language detection held
   * until the returned latch is released; returns once the start shows the book as preparing.
   */
  private fun NarrationSession.startHeldAtLanguage(id: String): Pair<CountDownLatch, Deferred<Boolean>> {
    val release = CountDownLatch(1)
    engine.detect = {
      release.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
      "tr"
    }
    val start = scope.async { startBook(id) }
    awaitUntil({ "preparing $id, state ${state.value}" }) {
      state.value.bookId == id && status() == NarrationStatus.PREPARING
    }
    return release to start
  }

  @Test
  fun pauseWhileTheFirstStartResolvesTheLanguageKeepsNarrationSilent() {
    addBook("b1", null)
    val session = session()
    val (release, start) = session.startHeldAtLanguage("b1")

    session.pause()
    release.countDown()
    assertTrue(runBlocking { start.await() })
    Thread.sleep(GATE_WAIT_MS)

    assertEquals("b1", session.state.value.bookId)
    assertEquals("tr", session.state.value.voiceLanguage)
    val silent = setOf(NarrationStatus.IDLE, NarrationStatus.PAUSED)
    assertTrue("state ${session.state.value.snapshot}", session.status() in silent)
    assertTrue("spoken ${synth.calls}", synth.calls.isEmpty())

    session.play()
    session.playUntil("p0:s0")
    assertEquals(NarrationStatus.PLAYING, session.status())
  }

  @Test
  fun playAfterAPauseDuringTheStartLetsTheStartPlay() {
    addBook("b1", null)
    val session = session()
    val (release, start) = session.startHeldAtLanguage("b1")

    session.pause()
    session.play()
    release.countDown()
    assertTrue(runBlocking { start.await() })

    session.playUntil("p0:s0")
    assertEquals(NarrationStatus.PLAYING, session.status())
  }

  @Test
  fun stopWhileTheFirstStartResolvesTheLanguageStartsNothing() {
    addBook("b1", null)
    val session = session()
    val jobs = sessionJobs()
    val (release, start) = session.startHeldAtLanguage("b1")

    session.stop()
    release.countDown()
    runBlocking { start.await() }
    Thread.sleep(GATE_WAIT_MS)

    assertEquals(NarrationStatus.IDLE, session.status())
    assertTrue("spoken ${synth.calls}", synth.calls.isEmpty())
    awaitUntil({ "session jobs ${sessionJobs()}, before $jobs" }) { sessionJobs() == jobs }
  }

  @Test
  fun startedBookShowsPreparingUntilItsEngineRuns() {
    addBook("b1", "tr")
    // The engine's thread is held, so the start is published before the engine takes it.
    val engineThread = Executors.newSingleThreadExecutor()
    val held = CountDownLatch(1)
    engineThread.execute { held.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS) }
    val session = session(engineDispatcher = { engineThread.asCoroutineDispatcher() })
    val statuses = Collections.synchronizedList(mutableListOf<NarrationStatus>())
    val watch =
      scope.launch(Dispatchers.Unconfined) {
        session.state.collect { if (it.bookId == "b1") statuses += it.snapshot.status }
      }

    try {
      assertTrue(runBlocking { session.startBook("b1") })
      assertEquals(NarrationStatus.PREPARING, session.status())
    } finally {
      held.countDown()
    }
    session.playUntil("p0:s0")

    watch.cancel()
    engineThread.shutdown()
    val beforePlaying = statuses.takeWhile { it != NarrationStatus.PLAYING }
    assertFalse("statuses $statuses", NarrationStatus.IDLE in beforePlaying)
  }

  @Test
  fun languageDetectionIsShownWhileTheStartWaitsForIt() {
    addBook("b1", null)
    val session = session()
    val (release, start) = session.startHeldAtLanguage("b1")

    assertTrue("state ${session.state.value}", session.state.value.resolvingLanguage)
    release.countDown()
    assertTrue(runBlocking { start.await() })
    assertFalse(session.state.value.resolvingLanguage)
    session.playUntil("p0:s0")
    assertFalse(session.state.value.resolvingLanguage)
  }

  @Test
  fun storedLanguageIsNeverShownAsDetected() {
    addBook("b1", "tr")
    val session = session()
    val shown = AtomicBoolean(false)
    val watch = scope.launch(Dispatchers.Unconfined) { session.state.collect { if (it.resolvingLanguage) shown.set(true) } }

    assertTrue(runBlocking { session.startBook("b1") })
    session.playUntil("p0:s0")

    watch.cancel()
    assertFalse(shown.get())
  }

  @Test
  fun unknownLanguageEndsTheDetectionState() {
    addBook("b1", null)
    engine.detect = { null }
    val session = session()

    assertFalse(runBlocking { session.startBook("b1") })

    assertFalse(session.state.value.resolvingLanguage)
    assertNull(session.state.value.voiceLanguage)
    assertEquals(NarrationStatus.IDLE, session.status())
  }

  @Test
  fun startBookReportsWhetherNarrationWillPlay() {
    addBook("b1", "tr")
    addBook("b2", null)
    val session = session()

    assertTrue(runBlocking { session.startBook("b1") })
    assertTrue("already playing", runBlocking { session.startBook("b1") })
    assertFalse("unknown language", runBlocking { session.startBook("b2") })
    assertFalse("no such book", runBlocking { session.startBook("missing") })
    session.setPlaybackBlocked(true)
    assertFalse("blocked", runBlocking { session.startBook("b1") })
  }

  @Test
  fun languageChoiceReachesTheRunningNarration() {
    addBook("b1", "en")
    val session = session()
    runBlocking { session.startBook("b1") }
    session.playUntil("p0:s1")
    val before = synth.calls.size
    assertTrue("spoken ${synth.calls}", synth.calls.all { it.first.startsWith("tr:") })

    // The book was Turkish all along: the user reads it as Turkish without translation.
    runBlocking { bookText.setBookLanguage("b1", "tr", translate = false) }

    session.stepUntil({ "an untranslated sentence after the choice, spoken ${synth.calls}" }) {
      synth.calls.drop(before).any { it.first.startsWith("Bu sayfa") }
    }
    assertEquals("tr", session.state.value.voiceLanguage)
  }

  @Test
  fun deletedGlobalVoiceFallsBackToTheLanguageDefault() {
    settings = AppSettings().withNarrationVoice("tr", VoiceOverride("deleted-pack", "eski"), 1f)
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s0")
    assertEquals(NarrationVoice(null, null), spokenVoices.first())
  }

  @Test
  fun withheldVoicesAreNeverSpoken() {
    settings = AppSettings().withNarrationVoice("tr", VoiceOverride(TR_PACK, "fettah"), 1f)
    addBook("b1", "tr", voiceName = "$TR_PACK|fahrettin")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s0")
    assertNull(resolveCalls.last().second)
    assertEquals(NarrationVoice(null, null), spokenVoices.first())
  }

  @Test
  fun installedGlobalVoiceIsSpoken() {
    settings = AppSettings().withNarrationVoice("tr", VoiceOverride(TR_PACK, "fatma"), 1f)
    addBook("b1", "tr")
    val session = session()
    runBlocking { session.startBook("b1") }

    session.playUntil("p0:s0")
    assertEquals(NarrationVoice(TR_PACK, "fatma"), spokenVoices.first())
  }

  private companion object {
    val words = listOf("sıfır", "bir", "iki")
    const val PAGES = 4
    const val SAMPLE_RATE = 22_050
    const val ITEM_MS = 600L
    const val STEP_MS = 200L
    const val POLL_MS = 10L
    const val TR_PACK = "tr-pack"
    const val AWAIT_TIMEOUT_MS = 20_000L
    const val AWAIT_POLL_MS = 5L
    const val GATE_WAIT_MS = 300L
  }
}
