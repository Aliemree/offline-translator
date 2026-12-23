package dev.davidv.translator.library.reader

import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The chip the narration bar offers while the reader is not following narration. */
enum class FollowChip { FOLLOW, GO_TO_NARRATED_PAGE }

/**
 * What the reader does for the narrated sentence: turn to page [turnToPage] when it is not null,
 * scroll both panels to the sentence when [scrollToActive], and offer [chip] when it is not null.
 */
data class FollowDecision(
  val turnToPage: Int?,
  val scrollToActive: Boolean,
  val chip: FollowChip?,
)

/**
 * Decides whether the reader follows narration. Following starts on. A user's own scroll, zoom
 * or page change stops it ([onUserInteraction]), so the reader never moves a page the user is
 * looking at; [resume] starts it again. While following with [autoPageTurn] off, the reader stays
 * on its page and offers to go to the narrated one. Calls are expected on one thread (the main
 * thread).
 */
class FollowController(
  autoPageTurn: Boolean,
  following: Boolean = true,
) {
  private var autoPageTurn = autoPageTurn
  private val mutableFollowing = MutableStateFlow(following)

  /** True while the reader follows narration. */
  val following: StateFlow<Boolean> = mutableFollowing.asStateFlow()

  fun setAutoPageTurn(value: Boolean) {
    autoPageTurn = value
  }

  /** The user scrolled, zoomed or changed the page; following stops. */
  fun onUserInteraction() {
    mutableFollowing.value = false
  }

  fun resume() {
    mutableFollowing.value = true
  }

  /**
   * What to do for a narrated sentence starting on [activePage] (null when none is narrated)
   * while the reader shows [currentPage].
   */
  fun decide(
    activePage: Int?,
    currentPage: Int,
  ): FollowDecision =
    when {
      activePage == null -> FollowDecision(null, false, null)
      !mutableFollowing.value -> FollowDecision(null, false, FollowChip.FOLLOW)
      activePage == currentPage -> FollowDecision(null, true, null)
      autoPageTurn -> FollowDecision(activePage, true, null)
      else -> FollowDecision(null, false, FollowChip.GO_TO_NARRATED_PAGE)
    }
}

/**
 * The sentence the reader marks for narration: [item] is being heard, or, when [preparing], it is
 * the place narration was just sent to and is still getting ready, so it must not look spoken.
 */
data class NarratedSentence(
  val item: NarrationItem,
  val preparing: Boolean,
)

/**
 * The sentence narration marks in the reader of [bookId], or null when narration belongs to
 * another book or is not running or paused. A pending start, seek or skip shows its target as
 * preparing instead of the last sentence heard. While paused, a move's target is where play
 * resumes and nothing plays meanwhile, so it is shown as the sentence, with its box. A sentence the
 * sleep timer held back was never heard: the last sentence heard stays marked, on its own page.
 */
fun narratedSentence(
  state: NarrationUiState,
  bookId: String,
): NarratedSentence? {
  if (state.bookId != bookId) return null
  val snapshot = state.snapshot
  if (snapshot.status !in SHOWN_STATUSES) return null
  val target = snapshot.seekTarget?.takeUnless { snapshot.sleepHeld && snapshot.active != null }
  target?.let { return NarratedSentence(it, preparing = snapshot.status != NarrationStatus.PAUSED) }
  return snapshot.active?.let { NarratedSentence(it, preparing = false) }
}

private val SHOWN_STATUSES =
  setOf(NarrationStatus.PREPARING, NarrationStatus.PLAYING, NarrationStatus.BUFFERING, NarrationStatus.PAUSED)

/**
 * The boxes of the narrated sentence on every page it covers, drawn apart from the selection. A
 * sentence on a page whose geometry is not trusted has none, and so has a sentence still
 * [NarratedSentence.preparing], because a box on the page reads as the sentence being heard.
 */
fun narrationBoxes(narrated: NarratedSentence?): Map<Int, List<PdfRect>> {
  if (narrated == null || narrated.preparing) return emptyMap()
  return narrated.item.spans
    .filter { it.rects.isNotEmpty() }
    .groupBy({ it.pageIndex }, { it.rects })
    .mapValues { (_, rects) -> rects.flatten() }
}

/**
 * Whether a reader opened on [bookId] starts following narration: not while this book's
 * narration is paused, so opening the book never moves away from the page it opens on; the
 * user's play or "Takip et" starts following then.
 */
fun initialFollowing(
  state: NarrationUiState?,
  bookId: String,
): Boolean = state?.bookId != bookId || state.snapshot.status !in PAUSED_STATUSES

private val PAUSED_STATUSES = setOf(NarrationStatus.PAUSED)
