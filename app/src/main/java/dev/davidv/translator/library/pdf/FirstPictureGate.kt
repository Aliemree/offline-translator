package dev.davidv.translator.library.pdf

import dev.davidv.translator.library.FIRST_PICTURE_WAIT_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Holds background page reads (text recognition) of a newly opened document back until the
 * reader has drawn its first picture of it, or until [waitMs] after the document opened. The
 * document draws one page at a time, so the page on screen is drawn before any page drawn for
 * recognition, and the recognizer loads its models after that first picture.
 */
internal class FirstPictureGate(
  private val clock: () -> Long,
  private val waitMs: Long = FIRST_PICTURE_WAIT_MS,
) {
  private val openedAt = clock()
  private val shown = CompletableDeferred<Unit>()

  /** Marks the reader's first picture as drawn; later calls do nothing. */
  fun pictureShown() {
    shown.complete(Unit)
  }

  /** Returns once the first picture is drawn or the wait after opening is over. */
  suspend fun awaitFirstPicture() {
    if (shown.isCompleted) return
    val left = openedAt + waitMs - clock()
    if (left > 0) withTimeoutOrNull(left) { shown.await() }
  }
}
