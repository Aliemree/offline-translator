package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.narration.audio.AudioSink
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.VirtualClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackException
import dev.davidv.translator.library.text.MissingPackKind
import dev.davidv.translator.library.text.PageExtractionException
import dev.davidv.translator.library.text.TranslationFailedException
import dev.davidv.translator.library.translate.HeavyWorkQueue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Narration across the pages of a book through [NarrationEngine] against a virtual-clock output.
 *
 * Every sample of item k on page p carries the value `k + 1 + 100 p`, so the item heard at any head
 * frame can be read back from the PCM the output received. Item k of page p is `p{p}:s{k}`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NarrationEngineBookTest {
  @Test
  fun readsAcrossPagesWithoutUnderrun() =
    runTest {
      val rig = Rig(this, List(3) { List(4) { 3000L } })
      rig.pages.delayMs = (0..2).associateWith { 2000L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2000L + 12 * 3000L + 1000L)
      runCurrent()

      val expected = (0..2).flatMap { page -> (0..3).map { id(it, page) } }
      assertEquals(expected, rig.changes.map { it.id })
      assertFalse("statuses ${rig.statuses}", NarrationStatus.BUFFERING in rig.statuses)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      val sink = rig.sinks.single()
      assertEquals(0, sink.flushes)
      assertTrue("longest silence ${sink.longestStarvedMs} ms", sink.longestStarvedMs < 300)
      for (page in 1..2) {
        val change = rig.changes.single { it.id == id(0, page) }
        val boundary = page * rig.frames(page - 1, 0..3)
        assertTrue("page $page heard at ${change.frame}, boundary $boundary", change.frame in boundary until boundary + rig.pollFrames)
      }
    }

  @Test
  fun prefetchStartsInLastThreeItems() =
    runTest {
      val rig = Rig(this, listOf(List(8) { 12_000L }, List(2) { 1000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(8 * 12_000L + 3000L)
      runCurrent()

      val call = rig.pages.calls.first { it.page == 1 }
      assertEquals(HeavyWorkQueue.PRIORITY_NARRATED_PAGE, call.priority)
      assertEquals(id(5), call.active)
      assertTrue("ready audio ${call.readyMs} ms", call.readyMs > 30_000)
      assertEquals(listOf(id(0, 1), id(1, 1)), rig.changes.takeLast(2).map { it.id })
    }

  @Test
  fun prefetchStartsWhenReadyAudioLow() =
    runTest {
      val rig = Rig(this, listOf(List(10) { 4000L }, List(1) { 1000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(10 * 4000L + 2000L)
      runCurrent()

      val call = rig.pages.calls.first { it.page == 1 }
      // Page audio left drops to 30 s two seconds into item 2 (8 × 4 s − 2 s); item 7 is the third-last.
      assertEquals(id(2), call.active)
      assertTrue("requested at ${call.timeMs}", call.timeMs in 10_000L..10_000L + 2 * POLL_MS)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun consecutiveEmptyPagesGiveOneNote() =
    runTest {
      val rig = Rig(this, listOf(List(2) { 1000L }, List(2) { 1000L }, null, null, null, List(2) { 1000L }, emptyList(), List(1) { 1000L }))
      rig.engine.start(NarrationStart(1, null))
      advanceTimeBy(10_000)
      runCurrent()

      assertEquals(listOf(id(0, 1), id(1, 1), id(0, 5), id(1, 5), id(0, 7)), rig.changes.map { it.id })
      assertEquals(listOf(NarrationNote.NoTextPages(2, 4)), rig.engine.state.value.notes)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun startsFromSavedSegmentOrPageStart() =
    runTest {
      val saved = Rig(this, List(5) { List(4) { 1000L } })
      saved.engine.start(NarrationStart(3, "p3:s2"))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(id(2, 3), saved.changes.first().id)
      saved.engine.stop()

      val stale = Rig(this, List(5) { List(4) { 1000L } })
      stale.engine.start(NarrationStart(3, "p3:s99"))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(id(0, 3), stale.changes.first().id)
    }

  @Test
  fun nextAndPreviousPageJump() =
    runTest {
      val rig = Rig(this, List(3) { List(4) { 2000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(1000)
      runCurrent()
      assertEquals(id(0, 0), rig.active())

      rig.engine.nextPage()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(id(0, 1), rig.active())
      val sink = rig.sinks.single()
      assertEquals(1, sink.flushes)
      assertEquals(tag(0, 1), sink.tagsAfterFlush(1).first())

      advanceTimeBy(2500)
      runCurrent()
      assertEquals(id(1, 1), rig.active())
      rig.engine.previousPage()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(id(0, 0), rig.active())
      assertEquals(2, sink.flushes)
      assertEquals(tag(0, 0), sink.tagsAfterFlush(2).first())
    }

  @Test
  fun failedPagesAreSkippedWithANote() =
    runTest {
      val rig = Rig(this, List(5) { List(2) { 1000L } })
      rig.pages.failures =
        mapOf(
          1 to TranslationFailedException("no sentence translated"),
          3 to PageExtractionException("ocr failed", reason = FailureReason.OCR_FAILED),
        )
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(8000)
      runCurrent()

      assertEquals(listOf(id(0), id(1), id(0, 2), id(1, 2), id(0, 4), id(1, 4)), rig.changes.map { it.id })
      val expected =
        listOf(
          NarrationNote.PageSkipped(1, NarrationError.TranslationFailed(1)),
          NarrationNote.PageSkipped(3, NarrationError.PageUnreadable(3, FailureReason.OCR_FAILED)),
        )
      assertEquals(expected, rig.engine.state.value.notes)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertTrue("longest silence ${rig.sinks.single().longestStarvedMs} ms", rig.sinks.single().longestStarvedMs < 300)
    }

  @Test
  fun ottomanReadingFailureIsNotReportedAsATranslationFailure() =
    runTest {
      val rig = Rig(this, List(3) { List(2) { 1000L } })
      rig.pages.failures = mapOf(1 to OttomanReadingFailedException("Ottoman engine cannot run"))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(6000)
      runCurrent()

      assertEquals(listOf(NarrationNote.PageSkipped(1, NarrationError.OttomanReadingFailed(1))), rig.engine.state.value.notes)
    }

  @Test
  fun threeFailedPagesInARowStopAfterCurrentAudio() =
    runTest {
      val rig = Rig(this, List(5) { List(3) { 1000L } })
      rig.pages.failures = (1..3).associateWith { TranslationFailedException("no sentence translated") }
      rig.assertStopsAfterPageZero(NarrationError.TranslationFailed(3))
      val skipped = (1..2).map { NarrationNote.PageSkipped(it, NarrationError.TranslationFailed(it)) }
      assertEquals(skipped, rig.engine.state.value.notes)
    }

  @Test
  fun missingPackOnThreePagesStopsWithMissingPack() =
    runTest {
      val rig = Rig(this, List(5) { List(3) { 1000L } })
      rig.pages.failures = (1..4).associateWith { MissingPackException(MissingPackKind.TRANSLATION, "en") }
      rig.assertStopsAfterPageZero(NarrationError.MissingPack(MissingPackKind.TRANSLATION, "en"))
    }

  @Test
  fun missingPackStopsAtTheFirstPageWithoutSkippingAny() =
    runTest {
      val rig = Rig(this, List(5) { List(2) { 1000L } })
      rig.pages.failures = (0..4).associateWith { MissingPackException(MissingPackKind.TRANSLATION, "de") }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3000)
      runCurrent()

      val state = rig.engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(NarrationError.MissingPack(MissingPackKind.TRANSLATION, "de"), state.error)
      assertEquals(emptyList<NarrationNote>(), state.notes)
      assertEquals(listOf(0), rig.pages.calls.map { it.page })
    }

  @Test
  fun startAfterFailedPagesReadsThosePagesAgain() =
    runTest {
      val rig = Rig(this, List(5) { List(2) { 1000L } })
      rig.pages.failures = (0..2).associateWith { TranslationFailedException("no sentence translated") }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(NarrationStatus.ERROR, rig.engine.state.value.status)

      rig.pages.failures = emptyMap()
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()

      assertEquals(id(0, 0), rig.changes.first().id)
      assertEquals(emptyList<NarrationNote>(), rig.engine.state.value.notes)
    }

  @Test
  fun unreadablePagesStopWithReason() =
    runTest {
      val rig = Rig(this, List(4) { List(3) { 1000L } })
      rig.pages.failures = (1..3).associateWith { PageExtractionException("ocr failed", reason = FailureReason.OCR_FAILED) }
      rig.assertStopsAfterPageZero(NarrationError.PageUnreadable(3, FailureReason.OCR_FAILED))
    }

  @Test
  fun endOfBookEnds() =
    runTest {
      val rig = Rig(this, List(2) { List(2) { 1000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(5000)
      runCurrent()

      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertEquals(listOf(id(0), id(1), id(0, 1), id(1, 1)), rig.changes.map { it.id })
      assertFalse(rig.sinks.single().playing)
      assertTrue(rig.engine.lookaheadFull.value)
      assertEquals(listOf(0, 1), rig.pages.calls.map { it.page })
    }

  @Test
  fun sleepTimerStopsAtSentenceEnd() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 2000L }))
      rig.engine.setSleepTimer(SleepTimer.AtTime(5000))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(9000)
      runCurrent()

      val sink = rig.sinks.single()
      rig.assertSleptBefore(id(3), rig.frames(0, 0..2))
      assertEquals("nothing of the next sentence was played", rig.frames(0, 0..2), sink.lastHead)
      assertEquals(id(2), rig.active())
      assertEquals(1, rig.positions.count { it == id(3) })

      rig.engine.play()
      advanceTimeBy(500)
      runCurrent()
      assertEquals(0, sink.flushes)
      assertEquals(listOf(tag(0), tag(1), tag(2), tag(3)), sink.tagsAfterFlush(0))
      assertEquals(id(3), rig.active())
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
    }

  @Test
  fun endOfPageFollowsANavigation() =
    runTest {
      val rig = Rig(this, List(3) { List(3) { 2000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      rig.engine.nextPage()
      advanceTimeBy(8000)
      runCurrent()

      assertEquals(listOf(id(0), id(0, 1), id(1, 1), id(2, 1)), rig.changes.map { it.id })
      rig.assertSleptBefore(id(0, 2), rig.frames(1, 0..2))
    }

  @Test
  fun endOfChapterIsDroppedWhenJumpingPastIt() =
    runTest {
      val rig = Rig(this, List(4) { List(2) { 1000L } })
      rig.engine.setSleepTimer(SleepTimer.EndOfChapter(0))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.seekTo(NarrationStart(2, null))
      advanceTimeBy(5000)
      runCurrent()

      assertNull(rig.engine.state.value.sleep)
      assertEquals(listOf(id(0), id(0, 2), id(1, 2), id(0, 3), id(1, 3)), rig.changes.map { it.id })
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun sleepEndOfPageAndEndOfChapter() =
    runTest {
      val page = Rig(this, List(3) { List(3) { 1000L } })
      page.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      page.engine.setSleepTimer(SleepTimer.EndOfPage)
      advanceTimeBy(6000)
      runCurrent()
      page.assertSleptBefore(id(0, 1), page.frames(0, 0..2))
      page.engine.stop()

      val chapter = Rig(this, List(4) { List(3) { 1000L } })
      chapter.engine.setSleepTimer(SleepTimer.EndOfChapter(1))
      chapter.engine.start(NarrationStart(0, null))
      advanceTimeBy(9000)
      runCurrent()
      chapter.assertSleptBefore(id(0, 2), chapter.frames(0, 0..2) + chapter.frames(1, 0..2))
    }

  @Test
  fun sentenceHeldBySleepIsNoLongerHeldAfterAMoveOrOncePlayed() =
    runTest {
      val rig = Rig(this, List(3) { List(3) { 1000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      advanceTimeBy(6000)
      runCurrent()
      rig.assertSleptBefore(id(0, 1), rig.frames(0, 0..2))

      rig.engine.previousSentence()
      advanceTimeBy(200)
      runCurrent()
      val moved = rig.engine.state.value
      assertEquals(NarrationStatus.PAUSED, moved.status)
      assertEquals(id(2), moved.seekTarget?.segmentId)
      assertFalse(moved.sleepHeld)

      rig.engine.nextSentence()
      advanceTimeBy(200)
      runCurrent()
      assertEquals(id(0, 1), rig.engine.state.value.seekTarget?.segmentId)
      assertFalse(rig.engine.state.value.sleepHeld)

      rig.engine.play()
      advanceTimeBy(500)
      runCurrent()
      val playing = rig.engine.state.value
      assertEquals(id(0, 1), playing.active?.segmentId)
      assertNull(playing.seekTarget)
      assertFalse(playing.sleepHeld)
    }

  @Test
  fun endOfPageSetAfterASleepStopReadsTheHeldPage() =
    runTest {
      val rig = Rig(this, List(3) { List(3) { 1000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      advanceTimeBy(6000)
      runCurrent()
      rig.assertSleptBefore(id(0, 1), rig.frames(0, 0..2))

      // The next page to hear is the held one: a new timer ends there, not at once.
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      rig.engine.play()
      advanceTimeBy(6000)
      runCurrent()

      assertEquals(listOf(id(0), id(1), id(2), id(0, 1), id(1, 1), id(2, 1)), rig.changes.map { it.id })
      rig.assertSleptBefore(id(0, 2), rig.frames(0, 0..2) + rig.frames(1, 0..2))
    }

  @Test
  fun endOfPageTakesThePageOfANewStart() =
    runTest {
      val rig = Rig(this, List(4) { List(2) { 1000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      rig.engine.stop()
      rig.engine.start(NarrationStart(2, null))
      advanceTimeBy(4000)
      runCurrent()

      assertEquals(listOf(id(0), id(0, 2), id(1, 2)), rig.changes.map { it.id })
      rig.assertSleptBefore(id(0, 3), rig.frames(2, 0..1))
    }

  @Test
  fun sourceChangeContinuesWithNextItemOfNewSource() =
    runTest {
      val rig = Rig(this, List(2) { List(4) { 2000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(id(1), rig.active())

      rig.engine.setPages(rig.source("alt", List(2) { List(5) { 1500L } }))
      advanceTimeBy(1500)
      runCurrent()
      val next = rig.engine.state.value.active!!
      assertEquals(id(2), next.segmentId)
      assertEquals(text(0, 2, "alt"), next.spokenText)
      assertEquals(0, rig.sinks.single().flushes)
      val boundary = rig.frames(0, 0..1)
      val change = rig.changes.last()
      assertTrue("new source heard at ${change.frame}", change.frame in boundary until boundary + rig.pollFrames)
    }

  @Test
  fun positionReportedOnEveryItemChangeAndPause() =
    runTest {
      val rig = Rig(this, List(2) { List(3) { 1000L } })
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2500)
      runCurrent()
      rig.engine.pause()
      runCurrent()
      assertEquals(listOf(id(0), id(1), id(2), id(2)), rig.positions)

      rig.engine.play()
      advanceTimeBy(5000)
      runCurrent()
      assertEquals(listOf(id(0), id(1), id(2), id(2), id(0, 1), id(1, 1), id(2, 1)), rig.positions)
    }

  @Test
  fun visiblePageIsNotStarvedByContinuousNarration() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val rig = Rig(this, List(4) { List(6) { 2000L } }, queue = queue)
      rig.synth.delayMs = { 300L }
      val playing =
        rig.engine.state
          .map { it.status == NarrationStatus.PLAYING || it.status == NarrationStatus.BUFFERING || it.status == NarrationStatus.PREPARING }
          .stateIn(backgroundScope, SharingStarted.Eagerly, false)
      NarrationWorkGate(queue).attach(backgroundScope, playing, rig.engine.readyAudioMs, rig.engine.lookaheadFull)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)

      // The visible page asks for one 800 ms job after another while narration keeps reading.
      val started = ArrayList<Long>()
      val visible =
        backgroundScope.launch {
          repeat(10) {
            val asked = testScheduler.currentTime
            queue.run(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE) {
              started += testScheduler.currentTime - asked
              delay(800)
            }
          }
        }
      advanceTimeBy(48_000)
      runCurrent()

      assertTrue("visible jobs done: ${started.size}", visible.isCompleted)
      assertTrue("waits $started", started.all { it <= 3000 })
      assertFalse("statuses ${rig.statuses}", NarrationStatus.BUFFERING in rig.statuses)
      assertTrue("longest silence ${rig.sinks.single().longestStarvedMs} ms", rig.sinks.single().longestStarvedMs < 300)
      assertEquals(24, rig.changes.size)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun nextPageLoadDoesNotStarveSynthesis() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val rig = Rig(this, List(3) { List(10) { 3000L } }, queue = queue)
      rig.synth.delayMs = { 300L }
      // A translated or scanned page holds the single queue slot for 12 s.
      rig.pages.delayMs = (1..2).associateWith { 12_000L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(100_000)
      runCurrent()

      assertEquals(30, rig.changes.size)
      assertFalse("statuses ${rig.statuses}", NarrationStatus.BUFFERING in rig.statuses)
      assertTrue("longest silence ${rig.sinks.single().longestStarvedMs} ms", rig.sinks.single().longestStarvedMs < 300)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun shortPageDoesNotDelayTheNextPage() =
    runTest {
      val queue = HeavyWorkQueue(StandardTestDispatcher(testScheduler))
      val rig = Rig(this, listOf(List(8) { 3000L }, List(1) { 2000L }, List(4) { 3000L }), queue = queue)
      rig.synth.delayMs = { 300L }
      rig.pages.delayMs = mapOf(2 to 5000L)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(45_000)
      runCurrent()

      assertEquals(13, rig.changes.size)
      assertFalse("statuses ${rig.statuses}", NarrationStatus.BUFFERING in rig.statuses)
      assertTrue("longest silence ${rig.sinks.single().longestStarvedMs} ms", rig.sinks.single().longestStarvedMs < 300)
    }

  @Test
  fun previousPageAcrossFailingPagesKeepsReading() =
    runTest {
      val rig = Rig(this, List(5) { List(3) { 2000L } })
      rig.pages.failures = (1..3).associateWith { TranslationFailedException("no sentence translated") }
      rig.engine.start(NarrationStart(4, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.previousPage()
      advanceTimeBy(500)
      runCurrent()

      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      assertNull(rig.engine.state.value.error)
      assertEquals(id(0, 0), rig.active())
    }

  @Test
  fun backwardWithNoReadablePageRestartsCurrentPage() =
    runTest {
      val rig = Rig(this, List(5) { List(3) { 2000L } })
      rig.pages.failures = (0..3).associateWith { TranslationFailedException("no sentence translated") }
      rig.engine.start(NarrationStart(4, null))
      advanceTimeBy(2500)
      runCurrent()
      assertEquals(id(1, 4), rig.active())

      rig.engine.previousPage()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      assertNull(rig.engine.state.value.error)
      assertEquals(id(0, 4), rig.active())
      assertEquals(1, rig.sinks.single().flushes)
      assertEquals(tag(0, 4), rig.sinks.single().tagsAfterFlush(1).first())

      rig.engine.seekTo(NarrationStart(4, null))
      advanceTimeBy(300)
      runCurrent()
      rig.engine.previousSentence()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      assertNull(rig.engine.state.value.error)
      assertEquals(id(0, 4), rig.active())
    }

  @Test
  fun sleepLimitHoldsAcrossSampleRateChange() =
    runTest {
      val rig = Rig(this, List(2) { List(2) { 1000L } })
      rig.tagging.rates = mapOf(text(0, 1) to 16_000)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(300)
      runCurrent()
      rig.engine.setSleepTimer(SleepTimer.EndOfPage)
      advanceTimeBy(4000)
      runCurrent()

      assertEquals(NarrationStatus.PAUSED, rig.engine.state.value.status)
      assertEquals(id(0, 1), rig.engine.state.value.seekTarget?.segmentId)
      assertEquals(listOf(id(0), id(1)), rig.changes.map { it.id })
      val rateChanged = rig.sinks[1]
      assertEquals(16_000, rateChanged.sampleRate)
      assertEquals("paused when the 16 kHz output drained", rateChanged.written, rateChanged.pausedHeads.last())
      assertTrue("no frame of page 1 played", rig.sinks.drop(2).all { it.lastHead == 0L })
    }

  @Test
  fun sleepLimitHoldsAfterOutputRebuild() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 2000L }))
      var failed = false
      rig.sinkWrap = { sink ->
        object : AudioSink by sink {
          override fun headFrames(): Long {
            if (!failed && testScheduler.currentTime >= 3200) {
              failed = true
              throw IllegalStateException("dead track")
            }
            return sink.headFrames()
          }
        }
      }
      rig.engine.setSleepTimer(SleepTimer.AtTime(3000))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(9000)
      runCurrent()

      assertEquals(NarrationStatus.PAUSED, rig.engine.state.value.status)
      assertEquals(2, rig.sinks.size)
      assertFalse("item 2 heard", rig.changes.any { it.id == id(2) })
      assertEquals(id(2), rig.positions.last())
    }

  private class Change(
    val id: String,
    val frame: Long,
  )

  private class PageCall(
    val page: Int,
    val priority: Int,
    val timeMs: Long,
    val active: String?,
    val readyMs: Long,
  )

  private inner class Rig(
    private val test: TestScope,
    pageDurations: List<List<Long>?>,
    private val queue: HeavyWorkQueue? = null,
  ) {
    val durations = HashMap<String, Long>()
    val tags = HashMap<String, Short>()
    val synth = FakeNarrationSynth(RATE) { t, s -> (durations.getValue(t) * RATE / 1000 / s).toInt() }
    val sinks = ArrayList<RecordingSink>()
    val positions = ArrayList<String>()
    val changes = ArrayList<Change>()
    val statuses = ArrayList<NarrationStatus>()
    val pollFrames = POLL_MS * RATE / 1000
    val pages: BookPages = source("", pageDurations)
    val tagging = TaggingSynth(synth, tags, queue)
    var sinkWrap: (RecordingSink) -> AudioSink = { it }
    val engine: NarrationEngine

    init {
      engine =
        NarrationEngine(
          scope = test.backgroundScope,
          dispatcher = StandardTestDispatcher(test.testScheduler),
          synth = tagging,
          sinkFactory = { rate ->
            val sink =
              RecordingSink(VirtualClockAudioSink(rate, rate / 2, VirtualClock { test.testScheduler.currentTime })) {
                test.testScheduler.currentTime
              }.also { sinks += it }
            sinkWrap(sink)
          },
          pages = pages,
          voice = NarrationVoice(null, null),
          speed = 1f,
          nowMs = { test.testScheduler.currentTime },
          config = EngineConfig(pollMs = POLL_MS),
          onPosition = { _, id -> onPosition(id) },
        )
      test.backgroundScope.launch(UnconfinedTestDispatcher(test.testScheduler)) {
        engine.state.collect { if (statuses.lastOrNull() != it.status) statuses += it.status }
      }
    }

    /** A page source whose items speak `"$prefix page p sentence k"`; null pages have no text. */
    fun source(
      prefix: String,
      pageDurations: List<List<Long>?>,
    ): BookPages {
      val scripts =
        pageDurations.mapIndexed { page, list ->
          if (list == null) {
            PageScript.NoText(page)
          } else {
            val items =
              list.mapIndexed { k, ms ->
                val spoken = text(page, k, prefix)
                durations[spoken] = ms
                tags[spoken] = tag(k, page)
                NarrationItem(id(k, page), page, k, spoken, "tr", emptyList())
              }
            PageScript.Items(page, items, emptyList())
          }
        }
      return BookPages(scripts, queue) { page, priority ->
        PageCall(page, priority, test.testScheduler.currentTime, engine.state.value.active?.segmentId, engine.readyAudioMs.value)
      }
    }

    private fun onPosition(id: String) {
      positions += id
      val state = engine.state.value
      if (state.status != NarrationStatus.PAUSED && changes.lastOrNull()?.id != id) {
        changes += Change(id, state.activeObservedFrame!!)
      }
    }

    fun active(): String? = engine.state.value.active?.segmentId

    fun frames(
      page: Int,
      range: IntRange,
    ): Long = range.sumOf { (durations.getValue(text(page, it)) * RATE / 1000).toInt().toLong() }

    fun assertStopsAfterPageZero(error: NarrationError) {
      engine.start(NarrationStart(0, null))
      test.advanceTimeBy(5000)
      test.runCurrent()
      val state = engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(error, state.error)
      assertEquals(listOf(id(0), id(1), id(2)), changes.map { it.id })
      val sink = sinks.single()
      assertEquals("all written audio played", sink.written, sink.lastHead)
      assertEquals(frames(0, 0..2), sink.written)
    }

    /** Paused by the sleep timer when the output drained at [boundary], before any frame of [next] played. */
    fun assertSleptBefore(
      next: String,
      boundary: Long,
    ) {
      val state = engine.state.value
      assertEquals(NarrationStatus.PAUSED, state.status)
      assertNull(state.sleep)
      assertEquals(next, positions.last())
      assertEquals(next, state.seekTarget?.segmentId)
      assertTrue("$next not marked as held by the sleep timer", state.sleepHeld)
      assertFalse("$next was highlighted", changes.any { it.id == next })
      assertEquals(boundary, sinks.last().pausedHeads.last())
    }
  }

  /** Replaces every sample with the item's tag; runs synthesis on [queue] when one is given. */
  private class TaggingSynth(
    private val inner: NarrationSynth,
    private val tags: Map<String, Short>,
    private val queue: HeavyWorkQueue?,
  ) : NarrationSynth {
    /** Output sample rate per text; others keep the inner rate. The duration is kept. */
    var rates: Map<String, Int> = emptyMap()

    override suspend fun synthesize(
      text: String,
      language: String,
      voice: NarrationVoice,
      speed: Float,
    ): List<PcmAudio> {
      val audio =
        if (queue == null) {
          inner.synthesize(text, language, voice, speed)
        } else {
          queue.run(HeavyWorkQueue.PRIORITY_NARRATION) { inner.synthesize(text, language, voice, speed) }
        }
      val tag = tags.getValue(text)
      val rate = rates[text]
      return audio.map { pcm ->
        val size = if (rate == null) pcm.pcmSamples.size else (pcm.pcmSamples.size.toLong() * rate / pcm.sampleRate).toInt()
        PcmAudio(rate ?: pcm.sampleRate, ShortArray(size) { tag })
      }
    }
  }

  private class BookPages(
    private val scripts: List<PageScript>,
    private val queue: HeavyWorkQueue?,
    private val describe: (page: Int, priority: Int) -> PageCall,
  ) : NarrationPages {
    var delayMs: Map<Int, Long> = emptyMap()
    var failures: Map<Int, Exception> = emptyMap()
    val calls = ArrayList<PageCall>()
    override val pageCount: Int get() = scripts.size

    override suspend fun page(
      pageIndex: Int,
      priority: Int,
    ): PageScript {
      calls += describe(pageIndex, priority)
      val load: suspend () -> PageScript = {
        delayMs[pageIndex]?.let { delay(it) }
        failures[pageIndex]?.let { throw it }
        scripts[pageIndex]
      }
      return if (queue == null) load() else queue.run(priority) { load() }
    }
  }

  /** Records what the engine does to the output, and how long the output ran out of audio while playing. */
  private class RecordingSink(
    private val inner: AudioSink,
    private val now: () -> Long,
  ) : AudioSink {
    override val sampleRate: Int get() = inner.sampleRate
    var playing = false
    var flushes = 0
    var written = 0L
    var lastHead = 0L
    var longestStarvedMs = 0L
    val pausedHeads = ArrayList<Long>()
    private val tagLog = ArrayList<Pair<Int, Short>>()
    private var starvedSince: Long? = null

    override fun write(
      pcm: ShortArray,
      offset: Int,
      length: Int,
    ): Int {
      val accepted = inner.write(pcm, offset, length)
      for (i in offset until offset + accepted) {
        if (tagLog.lastOrNull() != (flushes to pcm[i])) tagLog += flushes to pcm[i]
      }
      written += accepted
      return accepted
    }

    override fun play() {
      inner.play()
      playing = true
    }

    override fun pause() {
      endStarvation()
      inner.pause()
      if (playing) pausedHeads += lastHead
      playing = false
    }

    override fun flush() {
      check(!playing) { "flush while playing" }
      inner.flush()
      flushes++
      written = inner.headFrames()
      lastHead = written
    }

    override fun headFrames(): Long {
      val head = inner.headFrames()
      if (playing) {
        lastHead = head
        if (head >= written) {
          if (starvedSince == null) starvedSince = now()
        } else {
          endStarvation()
        }
      }
      return head
    }

    private fun endStarvation() {
      starvedSince?.let { longestStarvedMs = maxOf(longestStarvedMs, now() - it) }
      starvedSince = null
    }

    override fun release() = inner.release()

    fun tagsAfterFlush(flush: Int): List<Short> = tagLog.filter { it.first >= flush }.map { it.second }
  }

  private companion object {
    const val RATE = 22050
    const val POLL_MS = 50L

    fun text(
      page: Int,
      k: Int,
      prefix: String = "",
    ) = "${prefix}page $page sentence $k"

    fun id(
      k: Int,
      page: Int = 0,
    ) = "p$page:s$k"

    fun tag(
      k: Int,
      page: Int = 0,
    ): Short = (k + 1 + page * 100).toShort()
  }
}
