package dev.davidv.translator.audit

import android.app.LocaleManager
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.ui.screens.SETTINGS_ADVANCED_HEADER_TAG
import org.junit.rules.ExternalResource
import java.io.File

/** Opens the dialog or sheet an [AuditScreen] is about, on the screen the audit host shows. */
internal class AuditDriver(
  private val compose: AndroidComposeTestRule<*, ComponentActivity>,
) {
  /** Opens the dialog or sheet [screen] is about and waits for slow content. */
  fun prepare(screen: AuditScreen) {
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

  fun waitForTag(tag: String) = compose.waitUntil(TIMEOUT_MS) { has(tag) }

  fun has(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

  private fun clickMaybeInOverflow(tag: String) {
    compose.waitUntil(TIMEOUT_MS) { has(tag) || has("reader-overflow") }
    if (!has(tag)) {
      compose.onNode(hasTestTag("reader-overflow")).performClick()
      waitForTag(tag)
    }
    compose.onNode(hasTestTag(tag)).performClick()
  }

  companion object {
    const val TIMEOUT_MS = 20_000L

    /** Screens laid out by default, or the `auditScreens` instrumentation argument's subset. */
    fun screens(): List<AuditScreen> {
      val names = listArg("auditScreens")
      return AuditScreen.entries.filter { it.pending == null && (names == null || it.name in names) }
    }

    fun listArg(name: String): List<String>? =
      InstrumentationRegistry
        .getArguments()
        .getString(name)
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }

    fun auditDir(): File =
      File(
        InstrumentationRegistry.getInstrumentation().targetContext.filesDir,
        "audit",
      ).apply { mkdirs() }
  }
}

/**
 * Sets the display to [window], the font scale to [scale] and the app's language to Turkish before
 * the activity starts, and waits until the app's configuration has them. [AuditDisplay.restore]
 * puts the display and the app's language back.
 */
internal class DisplayRule(
  private val window: AuditWindow,
  private val scale: Float,
) : ExternalResource() {
  override fun before() {
    AuditDisplay.saveOriginalFontScale()
    AuditDisplay.shell("wm size ${window.widthPx}x${window.heightPx}")
    AuditDisplay.shell("wm density ${window.densityDpi}")
    AuditDisplay.shell("settings put system font_scale $scale")
    AuditDisplay.useAuditLanguage()
    val resources =
      InstrumentationRegistry
        .getInstrumentation()
        .targetContext.applicationContext.resources
    val deadline = SystemClock.uptimeMillis() + CONFIG_TIMEOUT_MS
    while (SystemClock.uptimeMillis() < deadline) {
      val config = resources.configuration
      if (config.densityDpi == window.densityDpi &&
        kotlin.math.abs(config.fontScale - scale) < 0.01f &&
        AuditDisplay.hasAuditLanguage(config)
      ) {
        break
      }
      SystemClock.sleep(POLL_MS)
    }
    SystemClock.sleep(AuditDisplay.SETTLE_MS)
  }

  private companion object {
    const val CONFIG_TIMEOUT_MS = 15_000L
    const val POLL_MS = 100L
  }
}

/** Shell access for the audits and the display state they change. */
internal object AuditDisplay {
  const val SETTLE_MS = 600L
  private var originalFontScale: String? = null

  /**
   * The language the matrix measures the app in: Turkish, the app's main language, which its
   * accepted findings name. Without it the device's language would decide which strings are
   * measured, and an English device would fail on strings the matrix never accepted.
   */
  private const val AUDIT_LANGUAGE = "tr-TR"
  private var originalLocales: LocaleList? = null

  private fun localeManager(): LocaleManager? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(LocaleManager::class.java)
    } else {
      null
    }

  /** Sets the app's own language to [AUDIT_LANGUAGE] (Android 13 and later have per-app languages). */
  fun useAuditLanguage() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val manager = localeManager() ?: return
    if (originalLocales == null) originalLocales = manager.applicationLocales
    manager.applicationLocales = LocaleList.forLanguageTags(AUDIT_LANGUAGE)
  }

  /** Whether [config] has the audit language, or the device has no per-app languages. */
  fun hasAuditLanguage(config: Configuration): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      config.locales[0].toLanguageTag() == AUDIT_LANGUAGE

  fun shell(command: String): String {
    val pfd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().decodeToString() }
  }

  fun saveOriginalFontScale() {
    if (originalFontScale == null) originalFontScale = shell("settings get system font_scale").trim()
  }

  /** Puts the display size, density, font scale and the app's language back as they were before the first audit. */
  fun restore() {
    shell("wm size reset")
    shell("wm density reset")
    val font = originalFontScale?.takeIf { it.toFloatOrNull() != null } ?: "1.0"
    shell("settings put system font_scale $font")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      originalLocales?.let { localeManager()?.applicationLocales = it }
    }
  }
}
