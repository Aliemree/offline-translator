package dev.davidv.translator.audit

import android.Manifest
import android.util.Log
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.library.reader.ReaderLayout
import dev.davidv.translator.library.translate.ViewMode
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * Walks the merged semantics tree of every [AuditScreen], the tree a screen reader reads, with
 * [A11yAudit], and checks the order a screen reader moves through the reader's two panels.
 *
 * The screens are the screen matrix's, laid out by the same hosts in a phone and a tablet window.
 * Every finding is written to `files/audit/a11y-findings.txt`. Instrumentation arguments
 * `auditWindows`, `auditScales` and `auditScreens` narrow a run as in [ScreenMatrixTest].
 */
@RunWith(Parameterized::class)
class A11yAuditTest(
  private val window: AuditWindow,
  private val fontScale: Float,
) {
  private val compose = createAndroidComposeRule<ComponentActivity>()

  @get:Rule val rules: RuleChain = RuleChain.outerRule(DisplayRule(window, fontScale)).around(compose)

  private val driver = AuditDriver(compose)

  private val key get() = "${window.name}-$fontScale"

  @Test
  fun noFindingsOnEveryScreen() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
    val fixtures = AuditFixtures.get(context)
    val lines = mutableListOf<String>()
    var current by mutableStateOf<AuditScreen?>(null)
    compose.setContent { current?.let { screen -> key(screen) { fixtures.Host(screen) } } }
    for (screen in AuditDriver.screens()) {
      val name = "${screen.fileName}-$key"
      try {
        compose.runOnIdle { current = screen }
        compose.waitForIdle()
        driver.prepare(screen)
        compose.waitForIdle()
        val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes()
        lines += roots.flatMap { A11yAudit.check(it) }.distinct().map { "$name: [${it.rule}] ${it.node}" }
      } catch (e: Throwable) {
        Log.w(TAG, "Screen $name could not be laid out", e)
        lines += "$name: ekran kurulamadı: ${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull()}"
      }
    }
    compose.runOnIdle { current = null }
    val failing = lines.filter { line -> ACCEPTED_A11Y_FINDINGS.none { it.matches(line, window, fontScale) } }
    File(AuditDriver.auditDir(), FINDINGS).appendText(
      "## $key\n" +
        lines.ifEmpty { listOf("bulgu yok") }.joinToString("") { line ->
          val note = ACCEPTED_A11Y_FINDINGS.firstOrNull { it.matches(line, window, fontScale) }?.let { " — kabul edildi: ${it.reason}" }
          "- $line${note.orEmpty()}\n"
        },
    )
    assertTrue("$key erişilebilirlik bulguları:\n" + failing.joinToString("\n"), failing.isEmpty())
  }

  /**
   * With the page and the text side by side, a screen reader reads the whole page panel, then the
   * whole text panel, then the bar under them; with the panels stacked, top panel first. Without
   * a traversal group per panel it would read the two panels line by line across.
   */
  @Test
  fun readerFocusOrderLeftPaneRightPaneBar() {
    compose.setContent {
      Turkish {
        Scaffold(
          bottomBar = {
            Row(Modifier.padding(8.dp)) {
              Button(onClick = {}) { Text("$BAR 1") }
              Button(onClick = {}) { Text("$BAR 2") }
            }
          },
        ) { padding ->
          ReaderLayout(
            mode = ViewMode.BOTH,
            original = { m -> Column(m) { repeat(LINES) { Text("$PAGE ${it + 1}", Modifier.padding(12.dp)) } } },
            pane = { m -> Column(m) { repeat(LINES) { Text("$PANE ${it + 1}", Modifier.padding(12.dp)) } } },
            modifier = Modifier.fillMaxSize().padding(padding),
          )
        }
      }
    }
    compose.waitForIdle()
    val order = traversalOrder().filter { it.startsWith(PAGE) || it.startsWith(PANE) || it.startsWith(BAR) }
    val expected = (1..LINES).map { "$PAGE $it" } + (1..LINES).map { "$PANE $it" } + listOf("$BAR 1", "$BAR 2")
    assertEquals("$key ekran okuyucu sırası", expected, order)
  }

  /**
   * The order a screen reader moves through the screen: Compose links each node to the next with
   * traversal-before values, which it computes only while accessibility is on; the test turns that
   * on for the view and reads the values the node provider reports.
   */
  private fun traversalOrder(): List<String> {
    val view = compose.runOnUiThread { composeView(compose.activity.window.decorView) } ?: error("no Compose view")
    val delegate = ViewCompat.getAccessibilityDelegate(view) ?: error("no accessibility delegate")
    compose.runOnUiThread {
      // The setter is internal to Compose; its JVM name carries the module suffix.
      val force =
        delegate.javaClass.methods.firstOrNull { it.name.startsWith(FORCE_ACCESSIBILITY) }
          ?: error(
            "${delegate.javaClass.name} has no $FORCE_ACCESSIBILITY* method; Compose UI ${composeUiVersion()} " +
              "changed this internal test hook, and the focus-order test needs a new one",
          )
      force.invoke(delegate, true)
      view.invalidate()
    }
    compose.waitForIdle()
    val nodes = compose.onAllNodes(isRoot()).fetchSemanticsNodes().flatMap { with(LayoutRules) { it.descendants() } }
    val labels =
      nodes.associate { node ->
        node.id to node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
      }
    val before =
      compose.runOnUiThread {
        val provider = view.accessibilityNodeProvider ?: error("no node provider")
        // The first request rebuilds the node map and the traversal values with accessibility on.
        provider.createAccessibilityNodeInfo(View.NO_ID)
        nodes.associate { node ->
          val info = provider.createAccessibilityNodeInfo(node.id)
          node.id to (info?.extras?.getInt(TRAVERSAL_BEFORE, NONE) ?: NONE)
        }
      }
    val next = before.filterValues { it != NONE }
    val first = next.keys.firstOrNull { id -> id !in next.values } ?: return emptyList()
    val order = mutableListOf<Int>()
    var id: Int? = first
    while (id != null && id !in order) {
      order += id
      id = next[id]
    }
    return order.mapNotNull { labels[it]?.takeIf(String::isNotEmpty) }
  }

  /** The Compose UI version from the library's version file in the APK, or "unknown" without one. */
  private fun composeUiVersion(): String =
    javaClass.classLoader
      ?.getResourceAsStream("META-INF/androidx.compose.ui_ui.version")
      ?.use { it.bufferedReader().readText().trim() }
      ?: "unknown"

  private fun composeView(view: View): View? {
    if (view.javaClass.name.endsWith("AndroidComposeView")) return view
    if (view is ViewGroup) {
      for (i in 0 until view.childCount) composeView(view.getChildAt(i))?.let { return it }
    }
    return null
  }

  companion object {
    private const val TAG = "A11yAuditTest"
    private const val FINDINGS = "a11y-findings.txt"
    private const val FORCE_ACCESSIBILITY = "setAccessibilityForceEnabledForTesting"
    private const val TRAVERSAL_BEFORE = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
    private const val NONE = -1
    private const val LINES = 4
    private const val PAGE = "Sayfa satırı"
    private const val PANE = "Çeviri satırı"
    private const val BAR = "Çubuk düğmesi"

    @JvmStatic
    @Parameterized.Parameters(name = "{0}-{1}")
    fun parameters(): List<Array<Any>> {
      val windows =
        AuditDriver.listArg("auditWindows")?.let { names -> AuditWindow.ALL.filter { it.name in names } }
          ?: listOf(AuditWindow.PHONE_PORTRAIT, AuditWindow.TABLET_LANDSCAPE)
      val scales = AuditDriver.listArg("auditScales")?.map { it.toFloat() } ?: listOf(1.0f)
      File(AuditDriver.auditDir(), FINDINGS).delete()
      return windows.flatMap { w -> scales.map { s -> arrayOf<Any>(w, s) } }
    }

    @AfterClass
    @JvmStatic
    fun restoreDisplay() {
      AuditDisplay.restore()
      AuditFixtures.closeIfOpen()
    }
  }
}

/**
 * An accessibility finding the audit reports but does not fail on: lines of [screen] in [windows]
 * at [scales] that contain [match]. Each one is recorded with its reason in docs/DECISIONS.md.
 */
data class AcceptedA11yFinding(
  val screen: AuditScreen,
  val match: String,
  val windows: List<AuditWindow>,
  val scales: List<Float>,
  val reason: String,
) {
  fun matches(
    line: String,
    window: AuditWindow,
    scale: Float,
  ): Boolean = window in windows && scale in scales && line.startsWith("${screen.fileName}-${window.name}-$scale: ") && match in line
}

val ACCEPTED_A11Y_FINDINGS = emptyList<AcceptedA11yFinding>()
