package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepDisplayTest {
  @Test
  fun eachTimerSelectsTheChoiceThatSetIt() {
    assertEquals(SleepChoice.Minutes(30), sleepSelection(SleepTimer.AtTime(1_000, minutes = 30)))
    assertEquals(SleepChoice.EndOfPage, sleepSelection(SleepTimer.EndOfPage))
    assertEquals(SleepChoice.EndOfChapter, sleepSelection(SleepTimer.EndOfChapter(4)))
    assertNull(sleepSelection(null))
  }

  @Test
  fun timerWithoutAnOfferedChoiceSelectsNone() {
    assertNull(sleepSelection(SleepTimer.AtTime(1_000)))
    assertNull(sleepSelection(SleepTimer.AtTime(1_000, minutes = 7)))
  }

  @Test
  fun minutesLeftRoundUpAndNeverShowZero() {
    val deadline = 20 * MINUTE

    assertEquals(SleepStatus.MinutesLeft(15), sleepStatus(SleepTimer.AtTime(deadline, 15), deadline - 15 * MINUTE))
    assertEquals(SleepStatus.MinutesLeft(12), sleepStatus(SleepTimer.AtTime(deadline, 15), deadline - 11 * MINUTE - 1))
    assertEquals(SleepStatus.MinutesLeft(1), sleepStatus(SleepTimer.AtTime(deadline, 15), deadline - 1))
    // Past the deadline narration still finishes the sentence being heard.
    assertEquals(SleepStatus.MinutesLeft(1), sleepStatus(SleepTimer.AtTime(deadline, 15), deadline + 5_000))
  }

  @Test
  fun pageAndChapterTimersShowWhereNarrationStops() {
    assertEquals(SleepStatus.EndOfPage, sleepStatus(SleepTimer.EndOfPage, 0))
    assertEquals(SleepStatus.EndOfChapter, sleepStatus(SleepTimer.EndOfChapter(2), 0))
    assertNull(sleepStatus(null, 0))
  }

  @Test
  fun nextChangeOfTheMinutesLeftIsAtTheNextWholeMinute() {
    val deadline = 20 * MINUTE

    assertEquals(MINUTE, untilNextMinuteChange(deadline, deadline - 15 * MINUTE))
    assertEquals(1L, untilNextMinuteChange(deadline, deadline - 11 * MINUTE - 1))
    assertEquals(MINUTE - 1, untilNextMinuteChange(deadline, deadline - 11 * MINUTE + 1))
    assertEquals(MINUTE, untilNextMinuteChange(deadline, deadline + 1))
  }

  private companion object {
    const val MINUTE = 60_000L
  }
}
