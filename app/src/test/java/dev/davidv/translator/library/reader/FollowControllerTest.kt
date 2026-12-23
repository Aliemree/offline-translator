package dev.davidv.translator.library.reader

import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationSnapshot
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import dev.davidv.translator.library.text.PageSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowControllerTest {
  @Test
  fun followingTurnsPageWhenActiveMoves() {
    val follow = FollowController(autoPageTurn = true)

    assertEquals(FollowDecision(5, true, null), follow.decide(5, 4))
  }

  @Test
  fun samePageOnlyScrolls() {
    val follow = FollowController(autoPageTurn = true)

    assertEquals(FollowDecision(null, true, null), follow.decide(4, 4))
    follow.setAutoPageTurn(false)
    assertEquals(FollowDecision(null, true, null), follow.decide(4, 4))
  }

  @Test
  fun userInteractionStopsFollowAndShowsChip() {
    val follow = FollowController(autoPageTurn = true)

    follow.onUserInteraction()

    assertFalse(follow.following.value)
    assertEquals(FollowDecision(null, false, FollowChip.FOLLOW), follow.decide(5, 4))
    assertEquals(FollowDecision(null, false, FollowChip.FOLLOW), follow.decide(4, 4))
  }

  @Test
  fun resumeRestoresFollowing() {
    val follow = FollowController(autoPageTurn = true)
    follow.onUserInteraction()

    follow.resume()

    assertTrue(follow.following.value)
    assertEquals(FollowDecision(5, true, null), follow.decide(5, 4))
  }

  @Test
  fun autoPageTurnOffOffersGoToPage() {
    val follow = FollowController(autoPageTurn = false)

    assertEquals(FollowDecision(null, false, FollowChip.GO_TO_NARRATED_PAGE), follow.decide(5, 4))
    follow.setAutoPageTurn(true)
    assertEquals(FollowDecision(5, true, null), follow.decide(5, 4))
  }

  @Test
  fun noActiveNoChip() {
    val follow = FollowController(autoPageTurn = true)

    assertEquals(FollowDecision(null, false, null), follow.decide(null, 4))
    follow.onUserInteraction()
    assertEquals(FollowDecision(null, false, null), follow.decide(null, 4))
  }

  @Test
  fun otherBookShowsNothing() {
    val state = NarrationUiState(bookId = "a", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING, active = item("p0:s0", 0)))

    assertNull(narratedSentence(state, "b"))
    assertEquals("p0:s0", narratedSentence(state, "a")?.item?.segmentId)
  }

  @Test
  fun preparingSentenceShownAsPendingInsteadOfTheLastHeard() {
    val state =
      NarrationUiState(
        bookId = "a",
        snapshot = NarrationSnapshot(status = NarrationStatus.PREPARING, active = item("p0:s0", 0), seekTarget = item("p2:s1", 2)),
      )

    val shown = narratedSentence(state, "a")

    assertEquals("p2:s1", shown?.item?.segmentId)
    assertTrue(shown!!.preparing)
  }

  @Test
  fun heardSentenceIsNotPending() {
    val state = NarrationUiState(bookId = "a", snapshot = NarrationSnapshot(status = NarrationStatus.PLAYING, active = item("p0:s0", 0)))

    assertFalse(narratedSentence(state, "a")!!.preparing)
  }

  @Test
  fun stoppedNarrationShowsNoSentence() {
    val idle = NarrationUiState(bookId = "a", snapshot = NarrationSnapshot(status = NarrationStatus.IDLE, active = item("p0:s0", 0)))
    val ended = NarrationUiState(bookId = "a", snapshot = NarrationSnapshot(status = NarrationStatus.ENDED, active = item("p0:s0", 0)))

    assertNull(narratedSentence(idle, "a"))
    assertNull(narratedSentence(ended, "a"))
  }

  @Test
  fun narrationBoxesReplaceTheSelectionOnEveryPageTheyCover() {
    val rectA = PdfRect(1f, 1f, 2f, 2f)
    val rectB = PdfRect(3f, 3f, 4f, 4f)
    val selection = mapOf(0 to listOf(PdfRect(9f, 9f, 10f, 10f)))
    val crossing = item("p0:s3", 0, listOf(PageSpan(0, listOf(rectA)), PageSpan(1, listOf(rectB))))

    assertEquals(mapOf(0 to listOf(rectA), 1 to listOf(rectB)), readerHighlights(NarratedSentence(crossing, false), selection))
    assertEquals(selection, readerHighlights(null, selection))
  }

  @Test
  fun sentenceWithoutTrustedBoxesKeepsTheSelection() {
    val selection = mapOf(0 to listOf(PdfRect(9f, 9f, 10f, 10f)))
    val untrusted = item("p0:s3", 0, listOf(PageSpan(0, emptyList())))

    assertEquals(selection, readerHighlights(NarratedSentence(untrusted, false), selection))
  }

  @Test
  fun preparingSentenceDrawsNoBoxOnThePage() {
    val selection = mapOf(0 to listOf(PdfRect(9f, 9f, 10f, 10f)))
    val target = item("p1:s0", 1, listOf(PageSpan(1, listOf(PdfRect(1f, 1f, 2f, 2f)))))

    assertEquals(selection, readerHighlights(NarratedSentence(target, preparing = true), selection))
  }

  private fun item(
    id: String,
    page: Int,
    spans: List<PageSpan> = emptyList(),
  ) = NarrationItem(id, page, 0, "text", "tr", spans)
}
