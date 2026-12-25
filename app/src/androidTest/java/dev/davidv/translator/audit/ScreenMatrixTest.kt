package dev.davidv.translator.audit

import android.Manifest
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.audit.LayoutRules.containsRect
import dev.davidv.translator.audit.LayoutRules.label
import dev.davidv.translator.ui.screens.SETTINGS_ADVANCED_HEADER_TAG
import org.junit.AfterClass
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * Lays every [AuditScreen] out in every [AuditWindow] at every [AUDIT_FONT_SCALES] scale and
 * checks the [LayoutRules]: no text is cut off, the screen's primary action and every fixed
 * control can be reached, and nothing sits under the system bars.
 *
 * The display itself is resized (`wm size`, `wm density`) and the system font scale set, so
 * dialogs and sheets, which are windows of their own, get the modelled device too. A screenshot of
 * each combination is written to `files/audit/<ekran>-<pencere>-<ölçek>.png` and every finding to
 * `files/audit/findings.txt`. Screens not laid out yet are listed there as waiting.
 *
 * Instrumentation arguments narrow a run: `auditWindows` (window names), `auditScales` (such as
 * `1.0,2.0`) and `auditScreens` (enum names), each comma-separated.
 */
@RunWith(Parameterized::class)
class ScreenMatrixTest(
  private val window: AuditWindow,
  private val fontScale: Float,
) {
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val rules: RuleChain = RuleChain.outerRule(DisplayRule(window, fontScale)).around(compose)

  @Test
  fun noClippedText() = assertRule(Check.CLIPPED)

  @Test
  fun primaryActionReachable() = assertRule(Check.REACH)

  @Test
  fun nothingUnderSystemBars() = assertRule(Check.BARS)

  private enum class Check(
    val title: String,
  ) {
    CLIPPED("kırpılan metin"),
    REACH("ulaşılamayan eylem"),
    BARS("sistem çubuğu altında"),
  }

  private val key get() = "${window.name}-$fontScale"

  private fun assertRule(rule: Check) {
    val findings = synchronized(results) { results.getOrPut(key) { audit() } }
    val lines = findings.filter { it.first == rule && accepted(it.second) == null }.map { it.second }
    assertTrue("$key ${rule.title}:\n" + lines.joinToString("\n"), lines.isEmpty())
  }

  private fun audit(): List<Pair<Check, String>> {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
    val fixtures = AuditFixtures.get(context)
    val out = mutableListOf<Pair<Check, String>>()
    var current by mutableStateOf<AuditScreen?>(null)
    compose.setContent { current?.let { screen -> key(screen) { fixtures.Host(screen) } } }
    for (screen in screens()) {
      val name = "${screen.fileName}-${window.name}-$fontScale"
      try {
        compose.runOnIdle { current = screen }
        compose.waitForIdle()
        prepare(screen)
        SystemClock.sleep(SETTLE_MS)
        compose.waitForIdle()
        screenshot(File(auditDir(), "$name.png"))
        out += check(screen).map { (rule, line) -> rule to "$name: $line" }
      } catch (e: Throwable) {
        Log.w(TAG, "Screen $name could not be laid out", e)
        out += Check.REACH to "$name: ekran kurulamadı: ${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull()}"
      }
    }
    compose.runOnIdle { current = null }
    compose.waitForIdle()
    File(auditDir(), FINDINGS).appendText(
      "## $key\n" +
        if (out.isEmpty()) {
          "bulgu yok\n"
        } else {
          out.joinToString("") { (rule, line) ->
            val note = accepted(line)?.let { " — kabul edildi: ${it.reason}" }.orEmpty()
            "- [${rule.title}] $line$note\n"
          }
        },
    )
    return out
  }

  /** Opens the dialog or sheet [screen] is about and waits for slow content. */
  private fun prepare(screen: AuditScreen) {
    when (screen) {
      AuditScreen.READER_PAGE -> waitForTag("reader-page-indicator")
      AuditScreen.READER_TOC -> {
        waitForTag("reader-page-indicator")
        clickMaybeInOverflow("reader-toc-button")
        waitForTag("reader-toc")
      }
      AuditScreen.READER_GO_TO_PAGE -> {
        waitForTag("reader-page-indicator")
        compose.onNode(hasTestTag("reader-page-indicator")).performClick()
        waitForTag("reader-goto")
      }
      AuditScreen.READER_BOOKMARKS -> {
        waitForTag("reader-page-indicator")
        clickMaybeInOverflow("reader-bookmarks")
        waitForTag("reader-bookmarks-list")
      }
      AuditScreen.SETTINGS_ADVANCED -> {
        compose.onNode(hasTestTag(SETTINGS_ADVANCED_HEADER_TAG)).performScrollTo().performClick()
      }
      AuditScreen.SCAN_EDITOR -> waitForTag("editor-make-pdf")
      AuditScreen.SCAN_CAPTURE -> waitForTag("scan-shutter")
      else -> Unit
    }
  }

  private fun clickMaybeInOverflow(tag: String) {
    compose.waitUntil(TIMEOUT_MS) { has(tag) || has("reader-overflow") }
    if (!has(tag)) {
      compose.onNode(hasTestTag("reader-overflow")).performClick()
      waitForTag(tag)
    }
    compose.onNode(hasTestTag(tag)).performClick()
  }

  private fun waitForTag(tag: String) = compose.waitUntil(TIMEOUT_MS) { has(tag) }

  private fun has(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  private fun check(screen: AuditScreen): List<Pair<Check, String>> {
    val activity = compose.activity
    val decor = activity.window.decorView
    val insets =
      ViewCompat
        .getRootWindowInsets(decor)
        ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        ?: Insets.NONE
    val size = IntSize(decor.width, decor.height)
    val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes()
    val out = mutableListOf<Pair<Check, String>>()
    for (root in roots) {
      out += LayoutRules.clippedText(root).map { Check.CLIPPED to it }
      out += LayoutRules.offscreenPrimaryActions(root, size).map { Check.REACH to it }
      out += LayoutRules.underSystemBars(root, insets, size).map { Check.BARS to it }
    }
    primaryTag(screen)?.let { tag -> primaryProblem(tag, size, insets)?.let { out += Check.REACH to it } }
    return out.distinct()
  }

  /** Null when the primary action [tag] is on the screen or comes there by scrolling. */
  private fun primaryProblem(
    tag: String,
    size: IntSize,
    insets: Insets,
  ): String? {
    if (!has(tag)) {
      compose.onAllNodes(hasScrollToNodeAction()).fetchSemanticsNodes().indices.forEach { i ->
        if (!has(tag)) runCatching { compose.onAllNodes(hasScrollToNodeAction())[i].performScrollToNode(hasTestTag(tag)) }
      }
    }
    val node =
      compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
        ?: return "birincil eylem yok: #$tag"
    // A partly shown action in a scrolling column is scrolled fully into view first.
    if (node.boundsInWindow.height < node.size.height * MIN_SHOWN) {
      runCatching { compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true)[0].performScrollTo() }
    }
    val fresh = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().first()
    val offset = fresh.positionOnScreen - fresh.positionInWindow
    val visible = fresh.boundsInWindow.translate(offset)
    val usable =
      androidx.compose.ui.geometry.Rect(
        insets.left.toFloat(),
        insets.top.toFloat(),
        (size.width - insets.right).toFloat(),
        (size.height - insets.bottom).toFloat(),
      )
    return when {
      visible.height < fresh.size.height * MIN_SHOWN -> "birincil eylem görünmüyor: ${fresh.label()} $visible"
      !usable.inflate(2f).containsRect(visible) -> "birincil eylem kullanılabilir alanın dışında: ${fresh.label()} $visible"
      else -> null
    }
  }

  /** The accepted finding [line] matches in this window and scale; lines start with "<ekran>-<pencere>-<ölçek>: ". */
  private fun accepted(line: String): AcceptedFinding? =
    ACCEPTED_FINDINGS.firstOrNull {
      window in it.windows &&
        fontScale in it.scales &&
        line.startsWith("${it.screen.fileName}-$key: ") &&
        it.match in line
    }

  private fun primaryTag(screen: AuditScreen): String? =
    when (screen) {
      AuditScreen.HOME -> "home-continue"
      AuditScreen.HOME_FIRST_RUN -> "home-pack-download"
      AuditScreen.LIBRARY -> "library-import"
      AuditScreen.LIBRARY_DELETE_CONFIRM -> "library-delete-confirm"
      AuditScreen.READER_PAGE -> "reader-page-indicator"
      AuditScreen.READER_GO_TO_PAGE -> "reader-goto-confirm"
      AuditScreen.READER_TOC -> "toc-item-1"
      AuditScreen.READER_EXIT_PROMPT -> "narration-exit-continue"
      AuditScreen.NARRATION_BAR -> "narration-play"
      AuditScreen.VOICE_SETTINGS -> "voice-preview"
      AuditScreen.MISSING_VOICE -> "missing-voice-download"
      AuditScreen.PACK_DOWNLOAD -> "pane-pack-confirm"
      AuditScreen.SETTINGS_ADVANCED -> SETTINGS_ADVANCED_HEADER_TAG
      AuditScreen.CAMERA_PERMISSION -> "scan-gallery"
      AuditScreen.SCAN_CAPTURE -> "scan-shutter"
      AuditScreen.SCAN_DRAFTS -> "scan-new-document"
      AuditScreen.SCAN_EDITOR -> "editor-make-pdf"
      AuditScreen.SCAN_REVIEW -> "review-next-flag"
      else -> null
    }

  private fun screenshot(file: File) {
    val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bitmap.recycle()
  }

  /**
   * Sets the display to [window] and the font scale to [scale] before the activity starts, and
   * waits until the app's configuration has them.
   */
  private class DisplayRule(
    private val window: AuditWindow,
    private val scale: Float,
  ) : ExternalResource() {
    override fun before() {
      saveOriginalFontScale()
      shell("wm size ${window.widthPx}x${window.heightPx}")
      shell("wm density ${window.densityDpi}")
      shell("settings put system font_scale $scale")
      val resources =
        InstrumentationRegistry
          .getInstrumentation()
          .targetContext.applicationContext.resources
      val deadline = SystemClock.uptimeMillis() + CONFIG_TIMEOUT_MS
      while (SystemClock.uptimeMillis() < deadline) {
        val config = resources.configuration
        if (config.densityDpi == window.densityDpi && kotlin.math.abs(config.fontScale - scale) < 0.01f) break
        SystemClock.sleep(POLL_MS)
      }
      SystemClock.sleep(SETTLE_MS)
    }
  }

  companion object {
    private const val TAG = "ScreenMatrixTest"
    private const val FINDINGS = "findings.txt"
    private const val TIMEOUT_MS = 20_000L
    private const val CONFIG_TIMEOUT_MS = 15_000L
    private const val POLL_MS = 100L
    private const val SETTLE_MS = 600L
    private const val MIN_SHOWN = 0.9f
    private val results = mutableMapOf<String, List<Pair<Check, String>>>()
    private var originalFontScale: String? = null

    private fun args() = InstrumentationRegistry.getArguments()

    private fun listArg(name: String): List<String>? =
      args()
        .getString(name)
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }

    @JvmStatic
    @Parameterized.Parameters(name = "{0}-{1}")
    fun parameters(): List<Array<Any>> {
      val windows = listArg("auditWindows")?.let { names -> AuditWindow.ALL.filter { it.name in names } } ?: AuditWindow.ALL
      val scales = listArg("auditScales")?.map { it.toFloat() } ?: AUDIT_FONT_SCALES
      File(auditDir(), FINDINGS).delete()
      return windows.flatMap { w -> scales.map { s -> arrayOf<Any>(w, s) } }
    }

    private fun screens(): List<AuditScreen> {
      val names = listArg("auditScreens")
      return AuditScreen.entries.filter { it.pending == null && (names == null || it.name in names) }
    }

    fun auditDir(): File =
      File(
        InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
        "audit",
      ).apply { mkdirs() }

    private fun shell(command: String): String {
      val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
      return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
    }

    private fun saveOriginalFontScale() {
      if (originalFontScale == null) originalFontScale = shell("settings get system font_scale").trim()
    }

    @AfterClass
    @JvmStatic
    fun restoreDisplay() {
      shell("wm size reset")
      shell("wm density reset")
      val font = originalFontScale?.takeIf { it.toFloatOrNull() != null } ?: "1.0"
      shell("settings put system font_scale $font")
      AuditFixtures.closeIfOpen()
      val waiting = AuditScreen.entries.filter { it.pending != null }
      File(auditDir(), FINDINGS).appendText(
        "## bekleyen ekranlar\n" + waiting.joinToString("") { "- ${it.fileName}: ${it.pending}\n" },
      )
    }
  }
}
