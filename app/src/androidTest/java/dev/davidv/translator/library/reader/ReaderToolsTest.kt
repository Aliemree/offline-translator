package dev.davidv.translator.library.reader

import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.library.translate.ViewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The reader's search sheet, pane text size dialog and draggable divider, as a reader uses them. */
@RunWith(AndroidJUnit4::class)
class ReaderToolsTest {
  @get:Rule val composeRule = createComposeRule()
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun searchListsPagesWithTheWordsAndGoesToTheChosenOne() {
    val pages = mapOf(2 to listOf("Eski kütüphane açılıyor."), 7 to listOf("Kütüphanede çocuklar okuyor."))
    val search = BookSearch(10) { indices -> indices.map { pages[it].orEmpty() } }
    var went: Pair<Int, String>? = null
    composeRule.setContent { ReaderSearchSheet(search, onGo = { page, query -> went = page to query }, onDismiss = {}) }

    composeRule.onNodeWithTag("reader-search-go").assertIsNotEnabled()
    composeRule.onNodeWithTag("reader-search-field").performTextInput("KUTUPHANE")
    composeRule.onNodeWithTag("reader-search-field").performImeAction()

    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag("reader-search-count").fetchSemanticsNodes().isNotEmpty() }
    composeRule.onNodeWithTag("reader-search-hit-2").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
    // A short window may not show every result; the reader scrolls to the next one.
    composeRule.onNodeWithTag("reader-search-results").performScrollToNode(hasTestTag("reader-search-hit-7"))
    composeRule.onNodeWithTag("reader-search-hit-7").performClick()
    composeRule.runOnIdle { assertEquals(7 to "KUTUPHANE", went) }
  }

  @Test
  fun searchClosesTheKeyboardAndThreeResultsStayInViewWhenItOpensAgain() {
    val sentence = "Eski kütüphane bu sayfada uzun bir cümlenin içinde geçer ve okuyucu onu arar."
    val pages = (0 until 12).associateWith { listOf(sentence) }
    val search = BookSearch(12) { indices -> indices.map { pages[it].orEmpty() } }
    composeRule.setContent { ReaderSearchSheet(search, onGo = { _, _ -> }, onDismiss = {}) }
    composeRule.onNodeWithTag("reader-search-field").performTextInput("kütüphane")
    // A device whose soft keyboard never shows (a hardware keyboard is attached) has nothing to close.
    assumeTrue("the soft keyboard is shown", waitForKeyboard(shown = true))

    composeRule.onNodeWithTag("reader-search-field").performImeAction()

    assertTrue("running a search closes the keyboard", waitForKeyboard(shown = false))
    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag("reader-search-count").fetchSemanticsNodes().isNotEmpty() }
    assertFirstResultsInView("with the keyboard closed")

    // A window as high as a 1340x800 tablet held sideways keeps three results above the keyboard;
    // a phone held sideways has room for less than one.
    if (context.resources.configuration.screenHeightDp >= TABLET_LANDSCAPE_HEIGHT_DP) {
      composeRule.onNodeWithTag("reader-search-field").performClick()
      assertTrue("a tap on the field opens the keyboard", waitForKeyboard(shown = true))
      assertFirstResultsInView("above the keyboard")
    }
  }

  private fun assertFirstResultsInView(where: String) {
    composeRule.waitForIdle()
    val list = composeRule.onNodeWithTag("reader-search-results").getBoundsInRoot()
    for (page in 0..2) {
      val hit = composeRule.onNodeWithTag("reader-search-hit-$page").assertIsDisplayed().getUnclippedBoundsInRoot()
      assertTrue("result $page lies inside the list $where: $hit in $list", hit.bottom <= list.bottom + 1.dp)
    }
  }

  @Test
  fun searchWithoutResultsSaysSo() {
    val search = BookSearch(3) { indices -> indices.map { emptyList() } }
    composeRule.setContent { ReaderSearchSheet(search, onGo = { _, _ -> }, onDismiss = {}) }

    composeRule.onNodeWithTag("reader-search-field").performTextInput("savaş")
    composeRule.onNodeWithTag("reader-search-go").performClick()

    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag("reader-search-none").fetchSemanticsNodes().isNotEmpty() }
  }

  @Test
  fun aPageThatCannotBeReadIsSkippedAndSaid() {
    val search =
      BookSearch(10) { indices ->
        if (4 in indices) error("page 4 cannot be read")
        indices.map { if (it == 6) listOf("Bulunan söz burada.") else emptyList() }
      }
    composeRule.setContent { ReaderSearchSheet(search, onGo = { _, _ -> }, onDismiss = {}) }

    composeRule.onNodeWithTag("reader-search-field").performTextInput("söz")
    composeRule.onNodeWithTag("reader-search-go").performClick()

    composeRule.waitUntil(TIMEOUT_MS) { composeRule.onAllNodesWithTag("reader-search-skipped").fetchSemanticsNodes().isNotEmpty() }
    composeRule.onNodeWithTag("reader-search-hit-6").assertIsDisplayed()
    composeRule
      .onNodeWithTag("reader-search-count")
      .assertTextEquals(context.resources.getQuantityString(R.plurals.reader_search_count, 1, 1))
  }

  @Test
  fun textSizeStepsAndStopsAtTheEnds() {
    var scale by mutableFloatStateOf(1.75f)
    composeRule.setContent { PaneTextSizeDialog(scale, onChange = { scale = it }, onDismiss = {}) }

    composeRule.onNodeWithTag("reader-text-larger").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
    composeRule.runOnIdle { assertEquals(2f, scale) }
    composeRule.onNodeWithTag("reader-text-larger").assertIsNotEnabled()
    composeRule.onNodeWithTag("reader-text-size-value").assertTextEquals(context.getString(R.string.reader_text_size_value, 200))
    composeRule.onNodeWithTag("reader-text-smaller").performClick()
    composeRule.runOnIdle { assertEquals(1.75f, scale) }
  }

  @Test
  fun dividerDragMovesTheSplitSideBySide() {
    var share by mutableFloatStateOf(0.5f)
    var commits = 0
    composeRule.setContent {
      Box(Modifier.requiredSize(1000.dp, 600.dp)) {
        ReaderLayout(
          mode = ViewMode.BOTH,
          original = { Box(it) { Text("page") } },
          pane = { Box(it) { Text("pane") } },
          rowShare = share,
          onShareChange = { row, value -> if (row) share = value },
          onShareCommit = { commits++ },
        )
      }
    }

    composeRule.onNodeWithTag("reader-split-handle").assertWidthIsAtLeast(48.dp).performTouchInput { swipeLeft(centerX, centerX - 300f) }
    composeRule.runOnIdle {
      assertTrue("share $share", share < 0.5f && share >= PaneDisplay.MIN_SHARE)
      assertTrue(commits >= 1)
    }
    val page = composeRule.onNodeWithTag("reader-original").fetchSemanticsNode().boundsInRoot
    val pane = composeRule.onNodeWithTag("reader-pane").fetchSemanticsNode().boundsInRoot
    assertTrue("page $page is not narrower than the pane $pane", page.width < pane.width)
  }

  @Test
  fun dividerIsAdjustableByAScreenReaderAndStaysWithinLimits() {
    var share by mutableFloatStateOf(0.55f)
    composeRule.setContent {
      Box(Modifier.requiredSize(400.dp, 800.dp)) {
        ReaderLayout(
          mode = ViewMode.BOTH,
          original = { Box(it) },
          pane = { Box(it) },
          columnShare = share,
          onShareChange = { row, value -> if (!row) share = value },
        )
      }
    }

    composeRule.onNodeWithTag("reader-split-handle").performSemanticsAction(SemanticsActions.SetProgress) { it(0.95f) }
    composeRule.runOnIdle { assertEquals(PaneDisplay.MAX_SHARE, share) }
    composeRule.onNodeWithTag("reader-split-handle").performTouchInput { swipeUp(centerY, centerY - 2000f) }
    composeRule.runOnIdle { assertEquals(PaneDisplay.MIN_SHARE, share) }
  }

  /** Waits until the input method service reports the soft keyboard [shown] or hidden. */
  private fun waitForKeyboard(shown: Boolean): Boolean {
    val deadline = System.currentTimeMillis() + TIMEOUT_MS
    while (System.currentTimeMillis() < deadline) {
      if (keyboardShown() == shown) return true
      Thread.sleep(POLL_MS)
    }
    return false
  }

  private fun keyboardShown(): Boolean {
    val pipe = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("dumpsys input_method")
    val dump = ParcelFileDescriptor.AutoCloseInputStream(pipe).bufferedReader().use { it.readText() }
    return dump.contains("mInputShown=true")
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val POLL_MS = 100L
    const val TABLET_LANDSCAPE_HEIGHT_DP = 560
  }
}
