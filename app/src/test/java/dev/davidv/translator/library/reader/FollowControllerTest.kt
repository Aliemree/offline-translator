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
  fun sentenceHeldBySleepTimerShowsTheLastHeardInstead() {
    val heard = item("p0:s2", 0, listOf(PageSpan(0, listOf(PdfRect(1f, 1f, 2f, 2f)))))
    val state =
      NarrationUiState(
        bookId = "a",
        snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED, active = heard, seekTarget = item("p1:s0", 1), sleepHeld = true),
      )

    val shown = narratedSentence(state, "a")

    assertEquals("p0:s2", shown?.item?.segmentId)
    assertFalse(shown!!.preparing)
    assertEquals(setOf(0), narrationBoxes(shown).keys)
  }

  @Test
  fun moveWhilePausedIsShownAsTheSentenceWithItsBox() {
    val target = item("p0:s1", 0, listOf(PageSpan(0, listOf(PdfRect(1f, 1f, 2f, 2f)))))
    val state =
      NarrationUiState(
        bookId = "a",
        snapshot = NarrationSnapshot(status = NarrationStatus.PAUSED, active = item("p0:s2", 0), seekTarget = target),
      )

    val shown = narratedSentence(state, "a")

    assertEquals("p0:s1", shown?.item?.segmentId)
    assertFalse(shown!!.preparing)
    assertEquals(mapOf(0 to listOf(PdfRect(1f, 1f, 2f, 2f))), narrationBoxes(shown))
  }

  @Test
  fun narrationBoxesCoverEveryPageOfTheSentence() {
    val rectA = PdfRect(1f, 1f, 2f, 2f)
    val rectB = PdfRect(3f, 3f, 4f, 4f)
    val crossing = item("p0:s3", 0, listOf(PageSpan(0, listOf(rectA)), PageSpan(1, listOf(rectB))))

    assertEquals(mapOf(0 to listOf(rectA), 1 to listOf(rectB)), narrationBoxes(NarratedSentence(crossing, false)))
    assertEquals(emptyMap<Int, List<PdfRect>>(), narrationBoxes(null))
  }

  @Test
  fun sentenceWithoutTrustedBoxesHasNoBox() {
    val untrusted = item("p0:s3", 0, listOf(PageSpan(0, emptyList())))

    assertEquals(emptyMap<Int, List<PdfRect>>(), narrationBoxes(NarratedSentence(untrusted, false)))
  }

  @Test
  fun preparingSentenceDrawsNoBoxOnThePage() {
    val target = item("p1:s0", 1, listOf(PageSpan(1, listOf(PdfRect(1f, 1f, 2f, 2f)))))

    assertEquals(emptyMap<Int, List<PdfRect>>(), narrationBoxes(NarratedSentence(target, preparing = true)))
  }

  @Test
  fun openingABookFollowsOnlyNarrationThatIsRunning() {
    fun state(
      book: String,
      status: NarrationStatus,
    ) = NarrationUiState(bookId = book, snapshot = NarrationSnapshot(status = status, active = item("p5:s0", 5)))

    assertFalse(initialFollowing(state("a", NarrationStatus.PAUSED), "a"))
    assertTrue(initialFollowing(state("a", NarrationStatus.PLAYING), "a"))
    assertTrue(initialFollowing(state("a", NarrationStatus.PREPARING), "a"))
    assertTrue(initialFollowing(state("b", NarrationStatus.PAUSED), "a"))
    assertTrue(initialFollowing(null, "a"))
  }

  private fun item(
    id: String,
    page: Int,
    spans: List<PageSpan> = emptyList(),
  ) = NarrationItem(id, page, 0, "text", "tr", spans)
}
