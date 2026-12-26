package dev.davidv.translator

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Replace text" is offered only when the selected text is editable and an app waits for the
 * reply; otherwise the button would close the window and change nothing.
 */
class ProcessTextReplyTest {
  @Test
  fun replaceNeedsEditableTextAndAWaitingCaller() {
    assertTrue(canReplaceProcessedText(readonlyExtra = false, callerWaitsForResult = true))
    assertFalse(canReplaceProcessedText(readonlyExtra = true, callerWaitsForResult = true))
    assertFalse(canReplaceProcessedText(readonlyExtra = false, callerWaitsForResult = false))
  }
}
