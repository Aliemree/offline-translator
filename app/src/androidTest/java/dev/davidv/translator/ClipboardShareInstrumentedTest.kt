/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spanned
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.reader.flowSentences
import dev.davidv.translator.library.reader.longClickFlowSentence
import dev.davidv.translator.ui.TranslatorViewModel
import dev.davidv.translator.ui.components.INPUT_PREVIEW_TAG
import dev.davidv.translator.ui.components.LONG_OUTPUT_CHARS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Clipboard and share paths of the translator and the reader, driven through the real activities
 * with the en/es test models: paste into the main input, copy a result, copy and share a reader
 * sentence, and the PROCESS_TEXT and SEND text entries started by the activity manager.
 *
 * Every text that leaves the app through the clipboard must be plain text (no spans, MIME
 * text/plain), so a paste elsewhere never carries styling or links. Books added by a test are
 * deleted afterwards; books that existed before it are never touched.
 */
@RunWith(AndroidJUnit4::class)
class ClipboardShareInstrumentedTest {
  @get:Rule val composeRule = createEmptyComposeRule()

  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  private val device = UiDevice.getInstance(instrumentation)
  private val app get() = context.applicationContext as TranslatorApplication
  private val scenarios = mutableListOf<ActivityScenario<MainActivity>>()
  private val shareDir = File(context.cacheDir, "okumahane-tmp/clipboard-share-test")
  private var preexistingBooks: Set<String> = emptySet()

  @Before
  fun setUp() {
    TestUtils.setupLanguagesForApp()
    preexistingBooks = bookIds()
    shareDir.deleteRecursively()
    shareDir.mkdirs()
  }

  @After
  fun tearDown() {
    scenarios.forEach { it.close() }
    scenarios.clear()
    finishProcessTextActivities()
    device.setOrientationNatural()
    device.unfreezeRotation()
    device.pressHome()
    SystemClock.sleep(SETTLE_MS)
    runBlocking { (bookIds() - preexistingBooks).forEach { app.library.delete(it) } }
    shareDir.deleteRecursively()
  }

  @Test
  fun pasteIntoMainInput() {
    setClipboard(SPANISH_SENTENCE)
    val scenario = launchMain()
    val viewModel = translatorViewModel(scenario)
    waitForDescription(context.getString(R.string.a11y_main_screen))

    waitForDescription(context.getString(R.string.a11y_paste))
    composeRule.onNodeWithContentDescription(context.getString(R.string.a11y_paste)).performClick()

    composeRule.waitUntil(TIMEOUT_MS) { viewModel.translation.input.value.text == SPANISH_SENTENCE }
    composeRule.waitUntil(TRANSLATE_TIMEOUT_MS) { !viewModel.translation.output.value?.translated.isNullOrBlank() }
  }

  @Test
  fun copyResultPutsPlainText() {
    setClipboard(SPANISH_SENTENCE)
    val scenario = launchMain()
    val viewModel = translatorViewModel(scenario)
    waitForDescription(context.getString(R.string.a11y_paste))
    composeRule.onNodeWithContentDescription(context.getString(R.string.a11y_paste)).performClick()
    composeRule.waitUntil(TRANSLATE_TIMEOUT_MS) { !viewModel.translation.output.value?.translated.isNullOrBlank() }
    val translated = checkNotNull(viewModel.translation.output.value).translated
    setClipboard("placeholder")

    waitForDescription(context.getString(R.string.a11y_copy_translation))
    composeRule.onNodeWithContentDescription(context.getString(R.string.a11y_copy_translation)).performClick()

    assertPlainClip(translated)
  }

  @Test
  fun readerPaneLongPressCopiesSentence() {
    openReaderOnSyntheticBook()
    setClipboard("placeholder")

    longPressFirstSentence()
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("pane-copy") > 0 }
    composeRule.onNodeWithTag("pane-copy").performClick()

    val clip = waitForClip { it != "placeholder" }
    assertTrue("copied text '$clip' starts with a source sentence of the book", BOOK_SENTENCES.any { clip.startsWith(it) })
    assertPlainClip(clip)
  }

  @Test
  fun shareSelectionFromReader() {
    openReaderOnSyntheticBook()

    longPressFirstSentence()
    composeRule.waitUntil(TIMEOUT_MS) { tagCount("pane-share") > 0 }
    composeRule.onNodeWithTag("pane-share").performClick()

    // The system share sheet previews the shared text; finding a book sentence in it proves the
    // sheet received the sentence as plain EXTRA_TEXT.
    val preview = BOOK_SENTENCES.first().take(PREVIEW_PREFIX)
    val shown =
      device.wait(Until.hasObject(By.textContains(preview)), SHEET_TIMEOUT_MS) &&
        device.findObject(By.textContains(preview))?.applicationPackage != context.packageName
    if (!shown) device.takeScreenshot(File(context.getExternalFilesDir(null), "share-sheet.png"))
    device.pressBack()
    assertTrue("share sheet shows the sentence", shown)
  }

  @Test
  fun processTextIntentOpensPopup() {
    shell(
      "am start -a android.intent.action.PROCESS_TEXT -t text/plain " +
        "--es android.intent.extra.PROCESS_TEXT '$SPANISH_SENTENCE' " +
        "--ez android.intent.extra.PROCESS_TEXT_READONLY true ${context.packageName}",
    )

    val activity = waitForProcessTextActivity()
    val viewModel = processTextViewModel(activity)
    assertEquals(SPANISH_SENTENCE, viewModel.translation.input.value.text)
    waitForDescription(context.getString(R.string.a11y_translation_output))
    composeRule.waitUntil(TRANSLATE_TIMEOUT_MS) { !viewModel.translation.output.value?.translated.isNullOrBlank() }
  }

  @Test
  fun sendTextIntentOpensTranslator() {
    shell(
      "am start -a android.intent.action.SEND -t text/plain " +
        "--es android.intent.extra.TEXT '$SPANISH_SENTENCE' ${context.packageName}",
    )

    val activity = waitForProcessTextActivity()
    val viewModel = processTextViewModel(activity)
    assertEquals(SPANISH_SENTENCE, viewModel.translation.input.value.text)
    waitForDescription(context.getString(R.string.a11y_translation_output))
    composeRule.waitUntil(TRANSLATE_TIMEOUT_MS) { !viewModel.translation.output.value?.translated.isNullOrBlank() }
  }

  /**
   * A 50 000-character PROCESS_TEXT reaches the popup whole, every part of it comes back
   * translated, and laying out the long text never holds the main thread for more than
   * [MAX_MAIN_STALL_MS]: not while the popup opens, not while the text is translated and shown,
   * and not when the screen is rotated and the popup is built again. Neither the input nor the
   * output is ever one view holding the whole text.
   *
   * A probe samples the main thread's stack during every stretch over the limit. A stretch whose
   * samples are mostly in text layout ([TEXT_LAYOUT_FRAMES]) fails the test in every phase. A
   * loaded emulator also holds an idle main thread off the CPU, and timing alone cannot tell the
   * two apart, so a stretch elsewhere fails the test only while the open popup translates, only
   * above [MAX_ANY_STALL_MS], and only when most samples show the thread running a message rather
   * than waiting in its looper between messages. Every stretch is printed with its stack, and
   * the open and rotation times are printed.
   */
  @Test
  fun fiftyThousandCharsTranslateWithoutBlockingMain() {
    val text = longSpanishText(LONG_TEXT_CHARS)
    val intent =
      Intent(context, ProcessTextActivity::class.java)
        .setAction(Intent.ACTION_PROCESS_TEXT)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    // The popup floats over the app whose text was selected and turns with it. A phone launcher
    // keeps portrait, so a rotatable app is opened underneath first, as a reader or browser would be.
    launch(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
    val openProbe = MainStallProbe().apply { start() }
    val openStarted = SystemClock.elapsedRealtime()
    context.startActivity(intent)
    val activity = waitForProcessTextActivity()
    val viewModel = processTextViewModel(activity)
    assertEquals(text, viewModel.translation.input.value.text)
    waitForDescription(context.getString(R.string.a11y_translation_output))
    val openMs = SystemClock.elapsedRealtime() - openStarted
    val openStalls = openProbe.stop()

    val translateProbe = MainStallProbe().apply { start() }
    val started = SystemClock.elapsedRealtime()
    composeRule.waitUntil(LONG_TRANSLATE_TIMEOUT_MS) { !viewModel.translation.output.value?.translated.isNullOrBlank() }
    val translateMs = SystemClock.elapsedRealtime() - started
    SystemClock.sleep(RENDER_SETTLE_MS)
    val translateStalls = translateProbe.stop()
    val output = checkNotNull(viewModel.translation.output.value).translated
    assertEquals("views holding the whole text", emptyList<Int>(), wholeTextViews(activity))

    val rotateProbe = MainStallProbe().apply { start() }
    val rotateStarted = SystemClock.elapsedRealtime()
    val rotated =
      try {
        if (device.isNaturalOrientation) device.setOrientationLeft() else device.setOrientationNatural()
        waitForNewProcessTextActivity(activity).also {
          waitForDescription(context.getString(R.string.a11y_translation_output))
        }
      } finally {
        val rotateMs = SystemClock.elapsedRealtime() - rotateStarted
        println("long PROCESS_TEXT: open $openMs ms, rotation to a rebuilt popup $rotateMs ms")
      }
    SystemClock.sleep(RENDER_SETTLE_MS)
    val rotateStalls = rotateProbe.stop()
    assertEquals("views holding the whole text after rotation", emptyList<Int>(), wholeTextViews(rotated))

    val phases = mapOf("open" to openStalls, "translate" to translateStalls, "rotate" to rotateStalls)
    phases.forEach { (phase, stalls) ->
      println(
        "long PROCESS_TEXT $phase: main stretches over $MAX_MAIN_STALL_MS ms: ${stalls.size}, " +
          "longest ${stalls.maxOfOrNull { it.ms } ?: 0} ms; in text layout: ${stalls.filter { it.inTextLayout }.map { it.ms }}",
      )
      stalls.forEach { println("main thread held ${it.ms} ms ($phase), sampled:\n  ${it.stack}") }
    }
    println(
      "long PROCESS_TEXT: ${text.length} chars in, ${output.length} chars out, translated in $translateMs ms " +
        "(${viewModel.translation.selection.value})",
    )

    // Every sentence carries its number. The model may misread a few numbers (201 as 2011), but
    // a lost piece of text drops a run of consecutive numbers, the start or the end, or many.
    val count = sentenceCount(text)
    val missing = (1..count).filterNot { Regex("(?<!\\d)$it(?!\\d)").containsMatchIn(output) }
    println("long PROCESS_TEXT numbers not found in the translation: $missing")
    assertTrue("first or last sentence missing: $missing", 1 !in missing && count !in missing)
    assertTrue("consecutive sentences missing: $missing", missing.zipWithNext().none { (a, b) -> b == a + 1 })
    val allowedMissing = maxOf(1, count / 100)
    assertTrue("${missing.size} of $count sentences missing, at most $allowedMissing allowed", missing.size <= allowedMissing)

    val inLayout = phases.flatMap { (phase, stalls) -> stalls.filter { it.inTextLayout }.map { phase to it } }
    assertTrue(
      "text layout held the main thread ${inLayout.map { (phase, it) -> "$phase ${it.ms}" }} ms; " +
        "sampled:\n  ${inLayout.firstOrNull()?.second?.stack}",
      inLayout.isEmpty(),
    )
    val long = translateStalls.filter { it.ms > MAX_ANY_STALL_MS && it.busy }
    assertTrue(
      "main thread held ${long.map { it.ms }} ms after the popup opened; sampled:\n  ${long.firstOrNull()?.stack}",
      long.isEmpty(),
    )
  }

  /**
   * A 50 000-character text pasted into the empty field through its context menu (the path the
   * long-press "Paste" and a keyboard clipboard chip take) is shown as the read-only preview, and
   * after a rotation no view holds the whole text.
   */
  @Test
  fun longPasteIntoTheFieldStaysPreviewedAcrossRotation() {
    val text = longSpanishText(LONG_TEXT_CHARS)
    setClipboard(text)
    val scenario = launchMain()
    val viewModel = translatorViewModel(scenario)
    waitForDescription(context.getString(R.string.a11y_main_screen))
    var activity: Activity? = null
    scenario.onActivity { activity = it }
    val main = checkNotNull(activity)

    instrumentation.runOnMainSync {
      val field = checkNotNull(editTexts(main).singleOrNull()) { "one input field" }
      field.requestFocus()
      assertTrue("paste handled", field.onTextContextMenuItem(android.R.id.paste))
    }
    composeRule.waitUntil(TIMEOUT_MS) { viewModel.translation.input.value.text == text }
    composeRule.waitUntil(TIMEOUT_MS) { tagCount(INPUT_PREVIEW_TAG) > 0 }
    SystemClock.sleep(SETTLE_MS)
    assertEquals("views holding the whole text after the paste", emptyList<Int>(), wholeTextViews(main))

    if (device.isNaturalOrientation) device.setOrientationLeft() else device.setOrientationNatural()
    val rotated = waitForNewActivity(main)
    waitForDescription(context.getString(R.string.a11y_main_screen))
    composeRule.waitUntil(ROTATION_TIMEOUT_MS) { tagCount(INPUT_PREVIEW_TAG) > 0 }
    SystemClock.sleep(SETTLE_MS)
    assertEquals("views holding the whole text after rotation", emptyList<Int>(), wholeTextViews(rotated))
  }

  private fun editTexts(activity: Activity): List<android.widget.EditText> {
    val found = mutableListOf<android.widget.EditText>()

    fun walk(view: android.view.View) {
      if (view is android.widget.EditText) found += view
      if (view is android.view.ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
    }
    walk(activity.window.decorView)
    return found
  }

  /** Lengths of the text views in [activity] that hold more than one piece's worth of text. */
  private fun wholeTextViews(activity: Activity): List<Int> {
    val found = mutableListOf<Int>()
    instrumentation.runOnMainSync {
      fun walk(view: android.view.View) {
        if (view is android.widget.TextView && view.length() > LONG_OUTPUT_CHARS) found += view.length()
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
      }
      walk(activity.window.decorView)
    }
    return found
  }

  /** Waits for the popup that replaces [previous] once a configuration change rebuilds it. */
  private fun waitForNewProcessTextActivity(previous: Activity): Activity = waitForNewActivity(previous)

  /** Waits for the activity of [previous]'s class that replaces it once a configuration change rebuilds it. */
  private fun waitForNewActivity(previous: Activity): Activity {
    var found: Activity? = null
    waitFor(ROTATION_TIMEOUT_MS) {
      instrumentation.runOnMainSync {
        found =
          ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull {
            it.javaClass == previous.javaClass && it !== previous
          }
      }
      found != null
    }
    return checkNotNull(found)
  }

  /** Imports a synthetic English text PDF and opens it in the reader until the pane lists its sentences. */
  private fun openReaderOnSyntheticBook() {
    // The reader pane translates into Turkish and lists a book's sentences only with that pack;
    // the en/es test models cannot serve it, so a device without the English to Turkish pack skips.
    val catalog = app.catalogRepository.catalog.value
    val english = catalog.languageByCode("en")
    val turkish = catalog.languageByCode("tr")
    assumeTrue(
      "the English to Turkish pack is installed",
      english != null && turkish != null && catalog.canTranslate(english, turkish),
    )
    val generated = TestPdfs.textPages(context, listOf(BOOK_SENTENCES.joinToString(" ")))
    val pdf = File(shareDir, "Pano-${UUID.randomUUID().toString().take(8)}.pdf")
    generated.copyTo(pdf, overwrite = true)
    generated.delete()
    pdf.appendText("\n% ${UUID.randomUUID()}\n")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdf)
    launch(
      Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/pdf")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
    )
    try {
      composeRule.waitUntil(READER_TIMEOUT_MS) {
        pairSegmentTags().isNotEmpty() || runCatching { composeRule.flowSentences().isNotEmpty() }.getOrDefault(false)
      }
    } catch (e: Throwable) {
      device.takeScreenshot(File(context.getExternalFilesDir(null), "reader-no-sentences.png"))
      throw e
    }
  }

  /** Long-presses the first sentence of the pane, shown either as source/translation pairs or as flowing text. */
  private fun longPressFirstSentence() {
    val pairTag = pairSegmentTags().firstOrNull()
    if (pairTag != null) {
      composeRule.onNodeWithTag(pairTag, useUnmergedTree = true).performTouchInput { longClick() }
    } else {
      composeRule.longClickFlowSentence(composeRule.flowSentences().first().id)
    }
  }

  private fun pairSegmentTags(): List<String> =
    runCatching {
      composeRule
        .onAllNodes(
          SemanticsMatcher("pane sentence pair") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(PAIR_TAG_PREFIX) == true
          },
          useUnmergedTree = true,
        )
        .fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .map { it.config[SemanticsProperties.TestTag] }
    }.getOrDefault(emptyList())

  /** A launcher start opens the home screen; the translator is its Translate tab. */
  private fun launchMain(): ActivityScenario<MainActivity> =
    launch(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_MAIN)).also {
      TestUtils.openTranslatorTab(composeRule)
    }

  private fun launch(intent: Intent): ActivityScenario<MainActivity> =
    ActivityScenario.launch<MainActivity>(
      intent,
    ).also { scenarios += it }

  private fun translatorViewModel(scenario: ActivityScenario<MainActivity>): TranslatorViewModel {
    var viewModel: TranslatorViewModel? = null
    scenario.onActivity { viewModel = ViewModelProvider(it)[TranslatorViewModel::class.java] }
    return checkNotNull(viewModel)
  }

  private fun processTextViewModel(activity: Activity): TranslatorViewModel {
    var viewModel: TranslatorViewModel? = null
    // The activity built this instance with its own factory in onCreate; the store returns it.
    instrumentation.runOnMainSync { viewModel = ViewModelProvider(activity as ProcessTextActivity)[TranslatorViewModel::class.java] }
    return checkNotNull(viewModel)
  }

  private fun waitForProcessTextActivity(): Activity {
    var found: Activity? = null
    waitFor(TIMEOUT_MS) {
      instrumentation.runOnMainSync {
        found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull { it is ProcessTextActivity }
      }
      found != null
    }
    return checkNotNull(found)
  }

  private fun finishProcessTextActivities() {
    instrumentation.runOnMainSync {
      Stage.values().forEach { stage ->
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(
          stage,
        ).filterIsInstance<ProcessTextActivity>().forEach { it.finish() }
      }
    }
  }

  /** Runs [command] in a shell as the shell user, so quoting works and `am start` resolves intent filters. */
  private fun shell(command: String) {
    val (stdout, stdin) = instrumentation.uiAutomation.executeShellCommandRw("sh")
    android.os.ParcelFileDescriptor.AutoCloseOutputStream(stdin).use { it.write("$command\nexit\n".toByteArray()) }
    val output = android.os.ParcelFileDescriptor.AutoCloseInputStream(stdout).use { it.readBytes().decodeToString() }
    println("shell: $output")
    assertFalse("am start failed: $output", output.contains("Error"))
  }

  private fun clipboard(): ClipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

  private fun setClipboard(text: String) {
    instrumentation.runOnMainSync { clipboard().setPrimaryClip(ClipData.newPlainText("test", text)) }
  }

  private fun primaryClip(): ClipData? {
    var clip: ClipData? = null
    instrumentation.runOnMainSync { clip = clipboard().primaryClip }
    return clip
  }

  private fun waitForClip(accept: (String) -> Boolean): String {
    var text = ""
    waitFor(TIMEOUT_MS) {
      text = primaryClip()?.getItemAt(0)?.text?.toString().orEmpty()
      accept(text)
    }
    return text
  }

  private fun assertPlainClip(expected: String) {
    val clip = waitForClip { it == expected }
    val data = checkNotNull(primaryClip())
    assertEquals(expected, clip)
    assertTrue("clip is text/plain", data.description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN))
    assertFalse("clip carries no styling spans", data.getItemAt(0).text is Spanned)
  }

  private fun waitForDescription(description: String) =
    composeRule.waitUntil(TIMEOUT_MS) {
      runCatching { composeRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    }

  private fun tagCount(tag: String): Int = runCatching { composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().size }.getOrDefault(0)

  private fun waitFor(
    timeoutMs: Long,
    condition: () -> Boolean,
  ) {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    while (!condition()) {
      if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("condition not met within $timeoutMs ms")
      SystemClock.sleep(POLL_MS)
    }
  }

  private fun bookIds(): Set<String> = runBlocking { app.library.observeBooks().first().map { it.book.id }.toSet() }

  /**
   * One stretch in which the main thread did not run a posted message for longer than
   * [MAX_MAIN_STALL_MS], with the main thread's stacks sampled during it.
   */
  private class Stall(
    val ms: Long,
    val samples: List<String>,
  ) {
    private val layoutSamples get() = samples.filter { sample -> TEXT_LAYOUT_FRAMES.any { sample.contains(it) } }

    /**
     * Whether at least half of the samples caught the main thread laying out text. A stretch
     * spent laying out a long text is sampled there throughout; a short label laid out while the
     * thread was held for another reason shows up in one sample at most.
     */
    val inTextLayout: Boolean get() = layoutSamples.size * 2 >= samples.size

    /**
     * Whether most samples caught the main thread running a message or an input event. A sample
     * outside both shows the looper between messages: the thread had nothing to run but was not
     * given the CPU, which is the loaded host, not the app.
     */
    val busy: Boolean get() = samples.count { sample -> WORK_FRAMES.any { sample.contains(it) } } * 2 > samples.size

    /** The first sample in text layout, else the first sample. */
    val stack: String get() = layoutSamples.firstOrNull() ?: samples.first()
  }

  /**
   * A worker thread posts one message at a time to the main looper and times how long it waits.
   * Once a message has waited [MAX_MAIN_STALL_MS], the main thread's stack is sampled every
   * [SAMPLE_INTERVAL_MS] until the message runs, which shows what held the thread.
   */
  private class MainStallProbe {
    private val main = Handler(Looper.getMainLooper())
    private val stalls = java.util.Collections.synchronizedList(mutableListOf<Stall>())

    @Volatile private var running = true
    private var worker: Thread? = null

    fun start() {
      worker =
        thread(name = "main-stall-probe") {
          while (running) {
            val posted = SystemClock.uptimeMillis()
            val done = java.util.concurrent.CountDownLatch(1)
            main.post { done.countDown() }
            val samples = mutableListOf<String>()
            var wait = MAX_MAIN_STALL_MS
            while (!done.await(wait, java.util.concurrent.TimeUnit.MILLISECONDS)) {
              samples += Looper.getMainLooper().thread.stackTrace.take(STACK_DEPTH).joinToString("\n  ")
              wait = SAMPLE_INTERVAL_MS
            }
            if (samples.isNotEmpty()) stalls += Stall(SystemClock.uptimeMillis() - posted, samples)
            SystemClock.sleep(PROBE_INTERVAL_MS)
          }
        }
    }

    fun stop(): List<Stall> {
      running = false
      worker?.join()
      return stalls.toList()
    }
  }

  private companion object {
    const val SPANISH_SENTENCE = "Hola mundo, me gusta mucho leer libros en la casa."
    val BOOK_SENTENCES =
      listOf(
        "The old library opens early every morning.",
        "Readers sit by the window and turn the pages slowly.",
        "A quiet garden lies behind the building.",
      )
    const val LONG_TEXT_CHARS = 50_000
    const val TIMEOUT_MS = 15_000L
    const val TRANSLATE_TIMEOUT_MS = 60_000L
    const val READER_TIMEOUT_MS = 90_000L
    const val LONG_TRANSLATE_TIMEOUT_MS = 600_000L
    const val SHEET_TIMEOUT_MS = 30_000L
    const val SETTLE_MS = 1_000L
    const val RENDER_SETTLE_MS = 3_000L
    const val POLL_MS = 100L
    const val PROBE_INTERVAL_MS = 10L
    const val MAX_MAIN_STALL_MS = 100L
    const val PREVIEW_PREFIX = 20
    const val PAIR_TAG_PREFIX = "pane-segment-"

    /** Frames that run while a text view or a Compose text lays out its text. */
    val TEXT_LAYOUT_FRAMES =
      listOf(
        "android.text.DynamicLayout.reflow",
        "android.text.DynamicLayout.<init>",
        "android.widget.TextView.makeNewLayout",
        "android.text.StaticLayout.generate",
        "android.text.StaticLayout\$Builder.build",
        "android.text.BoringLayout.isBoring",
        "androidx.compose.ui.text.android.TextLayout.<init>",
        "androidx.compose.ui.text.AndroidParagraph.<init>",
      )
    const val MAX_ANY_STALL_MS = 500L

    /** Frames under which the main thread runs a posted message or an input event. */
    val WORK_FRAMES = listOf("android.os.Handler.dispatchMessage", "android.view.InputEventReceiver.dispatchInputEvent")
    const val ROTATION_TIMEOUT_MS = 60_000L
    const val STACK_DEPTH = 40
    const val SAMPLE_INTERVAL_MS = 50L

    /** Numbered Spanish sentences; numbers survive translation, so each one marks its sentence. */
    fun spanishSentence(number: Int): String = "La frase $number habla de un gato que duerme en la casa. "

    /** At least [chars] characters of whole numbered sentences. */
    fun longSpanishText(chars: Int): String {
      val text = StringBuilder()
      var number = 0
      while (text.length < chars) text.append(spanishSentence(++number))
      return text.toString()
    }

    fun sentenceCount(text: String): Int = Regex("La frase \\d+ ").findAll(text).count()
  }
}
