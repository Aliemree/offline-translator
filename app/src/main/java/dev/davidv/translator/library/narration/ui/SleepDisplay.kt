package dev.davidv.translator.library.narration.ui

import dev.davidv.translator.library.narration.SleepChoice
import dev.davidv.translator.library.narration.SleepTimer

private const val MILLIS_PER_MINUTE = 60_000L

/** What the narration bar says about a running sleep timer. */
sealed interface SleepStatus {
  /** Narration pauses in [minutes] minutes, rounded up, at the end of the sentence heard then. */
  data class MinutesLeft(
    val minutes: Int,
  ) : SleepStatus

  data object EndOfPage : SleepStatus

  data object EndOfChapter : SleepStatus
}

/**
 * The sleep menu choice that set [timer], or null when no timer runs or it was not set from an
 * offered choice; the menu marks it as selected.
 */
fun sleepSelection(timer: SleepTimer?): SleepChoice? =
  when (timer) {
    null -> null
    is SleepTimer.AtTime -> timer.minutes?.takeIf { it in SleepChoice.Minutes.CHOICES }?.let { SleepChoice.Minutes(it) }
    SleepTimer.EndOfPage -> SleepChoice.EndOfPage
    is SleepTimer.EndOfChapter -> SleepChoice.EndOfChapter
  }

/**
 * What the bar shows for [timer] at [nowMs] (the clock the timer's deadline uses). The minutes left
 * are rounded up and at least one: past the deadline narration still finishes the sentence heard.
 */
fun sleepStatus(
  timer: SleepTimer?,
  nowMs: Long,
): SleepStatus? =
  when (timer) {
    null -> null
    is SleepTimer.AtTime -> {
      val left = (timer.deadlineMs - nowMs).coerceAtLeast(0)
      SleepStatus.MinutesLeft(((left + MILLIS_PER_MINUTE - 1) / MILLIS_PER_MINUTE).toInt().coerceAtLeast(1))
    }
    SleepTimer.EndOfPage -> SleepStatus.EndOfPage
    is SleepTimer.EndOfChapter -> SleepStatus.EndOfChapter
  }

/**
 * Milliseconds from [nowMs] until the minutes left before [deadlineMs] next change, so the bar
 * redraws once a minute; a whole minute once the deadline has passed.
 */
fun untilNextMinuteChange(
  deadlineMs: Long,
  nowMs: Long,
): Long {
  val left = deadlineMs - nowMs
  if (left <= 0) return MILLIS_PER_MINUTE
  return (left - 1) % MILLIS_PER_MINUTE + 1
}
