package dev.davidv.translator.library.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A screen reader hears the end of a search (its result count, no result or a failure) once,
 * and is not read every page count while the search runs.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchStatusLiveRegionTest {
  @get:Rule
  val rule = createComposeRule()

  private fun liveRegionsWithTag(tag: String): List<LiveRegionMode?> =
    rule.onAllNodesWithTag(tag).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.LiveRegion) }

  @Test
  fun progressIsNotALiveRegionButTheEndIs() {
    var progress by mutableStateOf<SearchProgress?>(SearchProgress(emptyList(), 8, 600, done = false))
    var failed by mutableStateOf(false)
    rule.setContent { MaterialTheme { SearchStatus(progress, failed, "savaş") } }

    assertEquals(listOf<LiveRegionMode?>(null), liveRegionsWithTag("reader-search-progress"))

    progress = SearchProgress(listOf(SearchHit(3, "savaş")), 600, 600, done = true)
    rule.waitForIdle()
    assertEquals(listOf<LiveRegionMode?>(LiveRegionMode.Polite), liveRegionsWithTag("reader-search-count"))

    progress = SearchProgress(emptyList(), 600, 600, done = true)
    rule.waitForIdle()
    assertEquals(listOf<LiveRegionMode?>(LiveRegionMode.Polite), liveRegionsWithTag("reader-search-none"))

    failed = true
    rule.waitForIdle()
    assertEquals(listOf<LiveRegionMode?>(LiveRegionMode.Polite), liveRegionsWithTag("reader-search-failed"))
    assertTrue(liveRegionsWithTag("reader-search-progress").isEmpty())
  }
}
