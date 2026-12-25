package dev.davidv.translator.library.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.TestPdfs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections

/**
 * In multi-window mode the reader's window can be squeezed to no height while the user drags the
 * divider. The reading position must survive that: nothing is reported for a window with no size,
 * and the page shown before is shown again when the window grows back.
 */
@RunWith(AndroidJUnit4::class)
class ReaderZeroSizeTest {
  @get:Rule val composeRule = createComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val app = context.applicationContext as TranslatorApplication
  private val store = ViewModelStore()
  private val persistJob = SupervisorJob()
  private val persistScope = CoroutineScope(persistJob + Dispatchers.IO)
  private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
  private val books = mutableListOf<String>()
  private val tempFiles = mutableListOf<File>()

  @After
  fun tearDown() {
    watchScope.cancel()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { store.clear() }
    runBlocking {
      persistJob.children.forEach { it.join() }
      books.forEach { app.library.delete(it) }
    }
    tempFiles.forEach { it.delete() }
  }

  @Test
  fun zeroSizeLayoutDoesNotRewindPosition() {
    val pdf = TestPdfs.uniform(context, PAGES).also { tempFiles += it }
    val bookId =
      runBlocking {
        (app.library.import({ pdf.inputStream() }, "Kitap.pdf", pdf.length(), "Sıfır") as ImportResult.Imported).bookId
      }.also { books += it }
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReaderViewModel(
            bookId,
            app.library,
            app.bookText.documents,
            ReaderPreferences(context),
            SavedStateHandle(mapOf("page" to OPEN_AT, "offset" to 0f)),
            persistScope,
          ) as T
      }
    val vm = ViewModelProvider(store, factory)[bookId, ReaderViewModel::class.java]
    // The reader opens in a window that has no height yet, as when it starts in a squeezed split.
    var squeezed by mutableStateOf(true)
    composeRule.setContent {
      MaterialTheme {
        Box(Modifier.fillMaxSize()) {
          val size = if (squeezed) Modifier.fillMaxWidth().height(0.dp) else Modifier.fillMaxSize()
          Box(size) {
            ReaderScreen(vm, onBack = {}, onRemoveFromLibrary = {}, onOpenLanguageManager = {}, textViewModel = { _, _, _, _ -> null })
          }
        }
      }
    }
    val pages = Collections.synchronizedList(mutableListOf<Int>())
    watchScope.launch { vm.currentPage.collect { pages += it } }
    composeRule.waitUntil(TIMEOUT_MS) { vm.state.value is ReaderUiState.Ready }
    Thread.sleep(SETTLE_MS)
    composeRule.runOnIdle { squeezed = false }
    waitForIndicator("${OPEN_AT + 1} / $PAGES")

    repeat(SQUEEZES) {
      composeRule.runOnIdle { squeezed = true }
      composeRule.waitForIdle()
      Thread.sleep(SETTLE_MS)
      composeRule.runOnIdle { squeezed = false }
      composeRule.waitForIdle()
      Thread.sleep(SETTLE_MS)
    }

    waitForIndicator("${OPEN_AT + 1} / $PAGES")
    assertTrue("pages reported while squeezed: $pages", pages.all { it == OPEN_AT })
    vm.flushPosition()
    composeRule.waitUntil(TIMEOUT_MS) { runBlocking { app.library.position(bookId)?.pageIndex } != null }
    assertEquals(OPEN_AT, runBlocking { app.library.position(bookId)?.pageIndex })
  }

  private fun waitForIndicator(expected: String) =
    composeRule.waitUntil(TIMEOUT_MS) {
      composeRule
        .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.TestTag, "reader-page-indicator"))
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text } == expected
    }

  private companion object {
    const val PAGES = 40
    const val OPEN_AT = 20
    const val SQUEEZES = 3
    const val SETTLE_MS = 400L
    const val TIMEOUT_MS = 15_000L
  }
}
