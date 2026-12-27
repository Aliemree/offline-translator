package dev.davidv.translator.library.narration

import dev.davidv.translator.PcmAudio
import dev.davidv.translator.library.narration.audio.AudioSink
import dev.davidv.translator.library.narration.testing.FakeNarrationSynth
import dev.davidv.translator.library.narration.testing.VirtualClock
import dev.davidv.translator.library.narration.testing.VirtualClockAudioSink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playback of one page through [NarrationEngine] against a virtual-clock output.
 *
 * Every sample of item k carries the value k + 1, so the item heard at any head frame can be read
 * back from the PCM the output received. Item k of the page is `p{page}:s{k}`; its boundary `B_k`
 * is the sum of the frames of the items written before it in the same output epoch.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NarrationEnginePlaybackTest {
  @Test
  fun highlightChangesExactlyAtFrameBoundaries() =
    runTest {
      val durations = listOf(1000L, 1500L, 700L, 2000L, 1200L, 900L)
      val rig = Rig(this, listOf(durations))
      rig.engine.start(NarrationStart(0, null))
      runCurrent()
      val start = rig.sinks.single().playedAt!!
      advanceTimeBy(durations.sum() + 1000)
      runCurrent()

      assertEquals((0..5).map { id(it) }, rig.changes.map { it.id })
      var boundary = 0L
      durations.indices.forEach { k ->
        val change = rig.changes[k]
        assertTrue("item $k seen at ${change.frame}, boundary $boundary", change.frame >= boundary)
        assertTrue("item $k seen at ${change.frame}, boundary $boundary", change.frame < boundary + rig.pollFrames)
        assertTrue("item $k seen at ${change.timeMs}", change.timeMs <= start + boundary * 1000 / RATE + POLL_MS)
        boundary += rig.frames(0, k, 1f)
      }
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertFalse(rig.sinks.single().playing)
    }

  @Test
  fun paragraphEndHoldsItsHighlightThroughTheParagraphPause() =
    runTest {
      val rig = Rig(this, listOf(listOf(1000L, 1000L)), paragraphEnds = setOf(0))
      rig.engine.start(NarrationStart(0, null))
      runCurrent()
      advanceTimeBy(4000)
      runCurrent()

      assertEquals(listOf(id(0), id(1)), rig.changes.map { it.id })
      val boundary = rig.frames(0, 0, 1f) + RATE * (NarrationPauses.PARAGRAPH_MS - NarrationPauses.SENTENCE_MS) / 1000
      val change = rig.changes[1]
      assertTrue("item 1 seen at ${change.frame}, boundary $boundary", change.frame >= boundary)
      assertTrue("item 1 seen at ${change.frame}, boundary $boundary", change.frame < boundary + rig.pollFrames)
    }

  @Test
  fun highlightIgnoresSynthesisCompletion() =
    runTest {
      val rig = Rig(this, listOf(listOf(1000L, 2000L, 1000L, 1000L)))
      rig.synth.delayMs = { if (it == text(0, 2)) 1500L else 0L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(6000)
      runCurrent()

      val done = rig.tagging.completed.single { it.text == text(0, 2) }
      val boundary = rig.frames(0, 0..1, 1f)
      assertTrue("item 2 synthesized at ${done.timeMs}", done.timeMs in 1000L until 3000L)
      val change = rig.changes.single { it.id == id(2) }
      assertTrue(change.frame >= boundary && change.frame < boundary + rig.pollFrames)
      assertTrue(change.timeMs >= 3000)
      assertEquals((0..3).map { id(it) }, rig.changes.map { it.id })
    }

  @Test
  fun pauseKeepsHeadAndHighlight() =
    runTest {
      val rig = Rig(this, listOf(listOf(2000L, 2000L, 2000L)))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2500)
      runCurrent()
      assertEquals(id(1), rig.engine.state.value.active?.segmentId)
      val callsBefore = rig.positions.size

      rig.engine.pause()
      runCurrent()
      val sink = rig.sinks.single()
      val head = sink.headFrames()
      assertEquals(NarrationStatus.PAUSED, rig.engine.state.value.status)
      assertEquals(callsBefore + 1, rig.positions.size)
      assertEquals(id(1), rig.positions.last())

      advanceTimeBy(5000)
      runCurrent()
      assertEquals(head, sink.headFrames())
      assertEquals(id(1), rig.engine.state.value.active?.segmentId)
      assertFalse(sink.playing)

      rig.engine.play()
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      assertEquals(head, sink.lastHead)
      advanceTimeBy(500)
      runCurrent()
      val expected = head + 500L * RATE / 1000
      assertTrue("head ${sink.lastHead}, expected $expected", sink.lastHead in expected - rig.pollFrames.toLong()..expected)
      assertEquals(id(1), rig.engine.state.value.active?.segmentId)
    }

  @Test
  fun seekFlushesAndRebuildsFromTarget() =
    runTest {
      val rig = Rig(this, listOf(List(6) { 1500L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2000)
      runCurrent()
      val epoch = rig.engine.timeline.epoch

      rig.engine.seekTo(NarrationStart(0, id(4)))
      advanceTimeBy(500)
      runCurrent()

      val sink = rig.sinks.single()
      assertEquals(1, sink.flushes)
      assertEquals(listOf(5.toShort()), sink.tagsAfterFlush(1).distinct().take(1))
      assertTrue(rig.engine.timeline.epoch > epoch)
      assertEquals(id(4), rig.engine.state.value.active?.segmentId)
      assertEquals(0L, rig.engine.state.value.activeObservedFrame)
    }

  @Test
  fun rebaseUsesDeviceHeadNotZero() =
    runTest {
      val rig = Rig(this, listOf(List(6) { 1500L }), resetHeadOnFlush = false)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3600)
      runCurrent()
      rig.engine.seekTo(NarrationStart(0, id(4)))
      runCurrent()
      val base = rig.sinks.single().headFrames()
      assertTrue(base > 0)
      advanceTimeBy(4000)
      runCurrent()

      val four = rig.changes.single { it.id == id(4) }
      val five = rig.changes.single { it.id == id(5) }
      val boundary = base + rig.frames(0, 4, 1f)
      assertTrue(four.frame >= base && four.frame < base + rig.pollFrames)
      assertTrue("item 5 at ${five.frame}, boundary $boundary", five.frame >= boundary && five.frame < boundary + rig.pollFrames)
    }

  @Test
  fun speedChangeDoesNotShiftBoundaries() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 3000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3200)
      runCurrent()
      assertEquals(id(1), rig.engine.state.value.active?.segmentId)

      rig.engine.setSpeed(2f)
      advanceTimeBy(8000)
      runCurrent()

      assertTrue(rig.synth.calls.contains(text(0, 2) to 2f))
      assertEquals(2f, rig.engine.state.value.speed)
      val boundaries =
        listOf(
          0L,
          rig.frames(0, 0, 1f),
          rig.frames(0, 0, 1f) + rig.frames(0, 1, 1f),
          rig.frames(0, 0, 1f) + rig.frames(0, 1, 1f) + rig.frames(0, 2, 2f),
          rig.frames(0, 0, 1f) + rig.frames(0, 1, 1f) + rig.frames(0, 2, 2f) + rig.frames(0, 3, 2f),
        )
      assertEquals((0..4).map { id(it) }, rig.changes.map { it.id })
      rig.changes.forEachIndexed { k, change ->
        assertTrue("item $k at ${change.frame}, boundary ${boundaries[k]}", change.frame >= boundaries[k])
        assertTrue("item $k at ${change.frame}, boundary ${boundaries[k]}", change.frame < boundaries[k] + rig.pollFrames)
      }
      assertEquals(rig.frames(0, 1, 1f), rig.sinks.single().framesOf(2))
      assertEquals(rig.frames(0, 2, 2f), rig.sinks.single().framesOf(3))
    }

  @Test
  fun speedChangesCoalesce() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 3000L }))
      rig.synth.delayMs = { 200L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(1200)
      runCurrent()
      val changedAt = currentTime
      val speeds = (1..10).map { 1f + it / 10f }
      for (speed in speeds) {
        rig.engine.setSpeed(speed)
        advanceTimeBy(5)
      }
      advanceTimeBy(15_000)
      runCurrent()

      val final = speeds.last()
      val after = rig.tagging.completed.filter { it.timeMs >= changedAt }
      assertTrue(after.isNotEmpty())
      assertTrue("completions after the change: $after", after.all { it.speed == final })
      assertEquals(listOf(final), after.filter { it.text == text(0, 2) }.map { it.speed })
      val sink = rig.sinks.single()
      assertEquals(rig.frames(0, 0, 1f), sink.framesOf(1))
      for (k in 1..4) assertEquals(rig.frames(0, k, final), sink.framesOf(k + 1))
    }

  @Test
  fun rapidSkipsLandOnFinalTarget() =
    runTest {
      val rig = Rig(this, listOf(List(8) { 2000L }))
      rig.synth.delayMs = { 200L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(id(0), rig.engine.state.value.active?.segmentId)

      val completedBefore = rig.tagging.completed.size
      repeat(5) {
        rig.engine.nextSentence()
        advanceTimeBy(2)
      }
      advanceTimeBy(1000)
      runCurrent()

      val sink = rig.sinks.single()
      assertEquals(id(5), rig.engine.state.value.active?.segmentId)
      for (k in 1..4) assertEquals("item $k written", 0L, sink.framesOf(k + 1))
      assertEquals(1, sink.flushes)
      assertEquals(6.toShort(), sink.tagsAfterFlush(1).first())
      val completed = rig.tagging.completed.drop(completedBefore).map { it.text }
      for (k in 1..4) assertFalse("item $k synthesized after the skips", completed.contains(text(0, k)))
    }

  @Test
  fun previousSentenceGoesBackOne() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 1000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3500)
      runCurrent()
      assertEquals(id(3), rig.engine.state.value.active?.segmentId)

      rig.engine.previousSentence()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(id(2), rig.engine.state.value.active?.segmentId)
      assertEquals(3.toShort(), rig.sinks.single().tagsAfterFlush(1).first())

      rig.engine.seekTo(NarrationStart(0, id(0)))
      advanceTimeBy(300)
      runCurrent()
      rig.engine.previousSentence()
      advanceTimeBy(300)
      runCurrent()
      val sink = rig.sinks.single()
      assertEquals(id(0), rig.engine.state.value.active?.segmentId)
      assertEquals(3, sink.flushes)
      assertEquals(1.toShort(), sink.tagsAfterFlush(3).first())
      assertTrue(sink.lastHead < 300L * RATE / 1000 + rig.pollFrames)
    }

  @Test
  fun previousSentenceAtPageStartGoesToPreviousPage() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 1000L }, List(3) { 1000L }))
      rig.engine.start(NarrationStart(1, null))
      advanceTimeBy(300)
      runCurrent()
      assertEquals(id(0, page = 1), rig.engine.state.value.active?.segmentId)

      rig.engine.previousSentence()
      advanceTimeBy(300)
      runCurrent()
      assertEquals(id(2, page = 0), rig.engine.state.value.active?.segmentId)
      advanceTimeBy(1000)
      runCurrent()
      assertEquals(id(0, page = 1), rig.engine.state.value.active?.segmentId)
    }

  @Test
  fun skipsDuringPageLoadAccumulate() =
    runTest {
      // Page 0 is long enough that page 2 is not prefetched before the jump, so the jump loads it.
      val rig = Rig(this, listOf(List(2) { 20_000L }, List(4) { 1000L }, List(4) { 1000L }))
      rig.pages.delayMs = mapOf(2 to 300L)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(id(0), rig.engine.state.value.active?.segmentId)

      rig.engine.seekTo(NarrationStart(2, null))
      advanceTimeBy(100)
      rig.engine.nextSentence()
      rig.engine.nextSentence()
      advanceTimeBy(600)
      runCurrent()

      val sink = rig.sinks.single()
      assertEquals(id(2, page = 2), rig.engine.state.value.active?.segmentId)
      assertEquals(1, sink.flushes)
      assertEquals(203.toShort(), sink.tagsAfterFlush(1).first())
      assertEquals(0L, sink.framesOf(201) + sink.framesOf(202))
    }

  @Test
  fun underrunShowsBufferingAndKeepsHighlight() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 1000L }))
      rig.synth.delayMs = { if (it == text(0, 3)) 5000L else 0L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(4000)
      runCurrent()
      assertEquals(NarrationStatus.BUFFERING, rig.engine.state.value.status)
      assertEquals(id(2), rig.engine.state.value.active?.segmentId)

      advanceTimeBy(1100)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      val boundary = rig.frames(0, 0..2, 1f)
      val change = rig.changes.single { it.id == id(3) }
      assertTrue(change.frame >= boundary && change.frame < boundary + rig.pollFrames)
      assertTrue(change.timeMs >= 5000)
    }

  @Test
  fun longItemChunksShareOneHighlight() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 1000L }))
      rig.synth.chunksPerItem = { if (it == text(0, 2)) 4 else 1 }
      rig.engine.start(NarrationStart(0, null))
      runCurrent()
      var seenTwo = 0
      repeat(120) {
        advanceTimeBy(POLL_MS)
        runCurrent()
        rig.assertHighlightMatchesHead()
        if (rig.engine.state.value.active?.segmentId == id(2)) seenTwo++
      }
      assertEquals((0..4).map { id(it) }, rig.changes.map { it.id })
      assertTrue(seenTwo >= 19)
      assertEquals(rig.frames(0, 0..1, 1f), rig.engine.timeline.startOf(id(2)))
    }

  @Test
  fun synthesisFailureSkipsWithNote() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 1000L }))
      rig.synth.failWhen = { it == text(0, 2) }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(6000)
      runCurrent()
      assertEquals(listOf(SkippedSegment(id(2), 0, SkipReason.SYNTHESIS)), rig.engine.state.value.skipped)
      assertEquals(listOf(0, 1, 3, 4).map { id(it) }, rig.changes.map { it.id })
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun threeConsecutiveFailuresStop() =
    runTest {
      val rig = Rig(this, listOf(List(6) { 1000L }))
      rig.synth.failWhen = { it in setOf(text(0, 1), text(0, 2), text(0, 3)) }
      rig.synth.delayMs = { 100L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      advanceTimeBy(1000)
      runCurrent()
      val state = rig.engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(NarrationError.RepeatedSynthesisFailure, state.error)
      assertEquals(listOf(id(0)), rig.changes.map { it.id })
      val sink = rig.sinks.single()
      assertFalse(sink.playing)
      assertEquals(rig.frames(0, 0, 1f), sink.written)
      val head = sink.headFrames()
      assertEquals(sink.written, head)
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(head, sink.headFrames())
    }

  @Test
  fun successfulItemResetsFailureCount() =
    runTest {
      val rig = Rig(this, listOf(List(7) { 500L }))
      rig.synth.failWhen = { it in setOf(text(0, 1), text(0, 2), text(0, 4), text(0, 5)) }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertEquals(listOf(0, 3, 6).map { id(it) }, rig.changes.map { it.id })
      assertEquals(4, rig.engine.state.value.skipped.size)
    }

  @Test
  fun emptySynthesisIsSkippedSilently() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 500L }))
      rig.tagging.silent = setOf(text(0, 1))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2000)
      runCurrent()
      assertEquals(listOf(0, 2).map { id(it) }, rig.changes.map { it.id })
      assertTrue(rig.engine.state.value.skipped.isEmpty())
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun noVoiceStopsWithNoVoiceError() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 500L }))
      rig.tagging.noVoice = true
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      val state = rig.engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(NarrationError.NoVoice("tr"), state.error)
      assertTrue(rig.sinks.isEmpty())
    }

  @Test
  fun sampleRateChangeOpensNewSinkAfterDrain() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 1000L }))
      rig.tagging.rates = mapOf(text(0, 3) to 16_000, text(0, 4) to 16_000)
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(6000)
      runCurrent()

      assertEquals(2, rig.sinks.size)
      val first = rig.sinks[0]
      val second = rig.sinks[1]
      assertEquals(RATE, first.sampleRate)
      assertEquals(16_000, second.sampleRate)
      assertEquals(rig.frames(0, 0..2, 1f), first.written)
      assertEquals(first.written, first.headAtRelease)
      for (k in 0..2) assertEquals(rig.frames(0, k, 1f), first.framesOf(k + 1))
      assertEquals(0L, second.framesOf(3))
      val three = rig.changes.single { it.id == id(3) }
      assertTrue(three.frame >= 0 && three.frame < POLL_MS * 16_000 / 1000)
      assertEquals(listOf(0, 1, 2, 3, 4).map { id(it) }, rig.changes.map { it.id })
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
    }

  @Test
  fun highlightNeverDriftsOverManySentences() =
    runTest {
      val durations = List(40) { 400L + (it * 337L) % 1900L }
      val rig = Rig(this, listOf(durations))
      rig.synth.chunksPerItem = { 1 + it.length % 3 }
      rig.engine.start(NarrationStart(0, null))
      runCurrent()
      var checks = 0
      var step = 0
      while (rig.engine.state.value.status != NarrationStatus.ENDED && step < 4000) {
        when (step) {
          200 -> rig.engine.setSpeed(1.5f)
          400 -> rig.engine.pause()
          440 -> rig.engine.play()
          600 -> rig.engine.setSpeed(0.8f)
        }
        advanceTimeBy(POLL_MS)
        runCurrent()
        if (rig.assertHighlightMatchesHead()) checks++
        step++
      }
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertEquals((0 until 40).map { id(it) }, rig.changes.map { it.id })
      assertTrue("checked $checks polls", checks > 500)
    }

  @Test
  fun readyAudioAndLookaheadAreReported() =
    runTest {
      val rig = Rig(this, listOf(List(6) { 2000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      assertTrue(rig.engine.lookaheadFull.value)
      val ready = rig.engine.readyAudioMs.value
      assertTrue("ready $ready", ready in 7000L..8000L)
      assertEquals(4, rig.synth.calls.size)
    }

  @Test
  fun setPagesContinuesAfterWrittenItemFromNewSource() =
    runTest {
      val rig = Rig(this, listOf(List(5) { 2000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(2500)
      runCurrent()
      assertEquals(id(1), rig.engine.state.value.active?.segmentId)

      val other = ListPages(listOf(List(5) { item(it, page = 0, spoken = "other $it") }))
      rig.durations.putAll((0 until 5).associate { "other $it" to 1000L })
      rig.tagging.tags.putAll((0 until 5).associate { "other $it" to (it + 11).toShort() })
      rig.engine.setPages(other)
      advanceTimeBy(5000)
      runCurrent()

      val sink = rig.sinks.single()
      assertEquals(0, sink.flushes)
      assertEquals(rig.frames(0, 1, 1f), sink.framesOf(2))
      assertEquals(0L, sink.framesOf(3))
      assertEquals(rig.durations.getValue("other 2") * RATE / 1000, sink.framesOf(13))
      assertEquals((0..4).map { id(it) }, rig.changes.map { it.id })
      assertEquals("other 4", rig.engine.state.value.active?.spokenText)
    }

  @Test
  fun stopReleasesOutputAndGoesIdle() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 1000L }))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      rig.engine.stop()
      runCurrent()
      assertEquals(NarrationStatus.IDLE, rig.engine.state.value.status)
      assertNull(rig.engine.state.value.active)
      assertTrue(rig.sinks.single().released)
    }

  @Test
  fun pauseAndPlayWhilePreparingKeepsReading() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 1000L }))
      rig.synth.delayMs = { if (it == text(0, 0)) 2000L else 0L }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(100)
      rig.engine.pause()
      runCurrent()
      rig.engine.play()
      runCurrent()
      assertEquals(NarrationStatus.PREPARING, rig.engine.state.value.status)
      advanceTimeBy(5000)
      runCurrent()
      assertEquals((0..2).map { id(it) }, rig.changes.map { it.id })
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)

      val seeking = Rig(this, listOf(List(6) { 1000L }))
      seeking.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      seeking.synth.delayMs = { if (it == text(0, 4)) 2000L else 0L }
      seeking.engine.seekTo(NarrationStart(0, id(4)))
      advanceTimeBy(100)
      seeking.engine.pause()
      runCurrent()
      seeking.engine.play()
      runCurrent()
      assertEquals(NarrationStatus.PREPARING, seeking.engine.state.value.status)
      advanceTimeBy(5000)
      runCurrent()
      assertEquals(listOf(0, 4, 5).map { id(it) }, seeking.changes.map { it.id })
      assertEquals(NarrationStatus.ENDED, seeking.engine.state.value.status)
    }

  @Test
  fun seekTargetIsExposedWhilePreparing() =
    runTest {
      val rig = Rig(this, listOf(List(6) { 1000L }))
      rig.synth.delayMs = { if (it == text(0, 0)) 200L else 0L }
      rig.engine.start(NarrationStart(0, null))
      runCurrent()
      assertEquals(NarrationStatus.PREPARING, rig.engine.state.value.status)
      assertEquals(id(0), rig.engine.state.value.seekTarget?.segmentId)
      advanceTimeBy(500)
      runCurrent()
      assertNull(rig.engine.state.value.seekTarget)

      rig.synth.delayMs = { if (it == text(0, 4)) 1000L else 0L }
      rig.engine.seekTo(NarrationStart(0, id(4)))
      advanceTimeBy(300)
      runCurrent()
      val preparing = rig.engine.state.value
      assertEquals(NarrationStatus.PREPARING, preparing.status)
      assertEquals(id(0), preparing.active?.segmentId)
      assertEquals(id(4), preparing.seekTarget?.segmentId)

      advanceTimeBy(1000)
      runCurrent()
      assertEquals(id(4), rig.engine.state.value.active?.segmentId)
      assertNull(rig.engine.state.value.seekTarget)
    }

  @Test
  fun sinkFailureRebuildsOnceAndContinues() =
    runTest {
      val rig = Rig(this, listOf(List(4) { 1000L }))
      rig.sinkWrap = { index, sink -> if (index == 0) FailingSink(sink, failWriteAt = 1800L * RATE / 1000) else sink }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(1500)
      runCurrent()
      assertEquals(2, rig.sinks.size)
      assertTrue(rig.sinks[0].released)
      assertEquals(2.toShort(), rig.sinks[1].tagsAfterFlush(0).first())
      advanceTimeBy(5000)
      runCurrent()
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertNull(rig.engine.state.value.error)
      assertEquals((0..3).map { id(it) }, rig.changes.map { it.id })
    }

  @Test
  fun sinkHeadFailureRebuildsOnceAndContinues() =
    runTest {
      val rig = Rig(this, listOf(List(4) { 1000L }))
      rig.sinkWrap = { index, sink -> if (index == 0) FailingSink(sink, failHeadRead = 30) else sink }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(8000)
      runCurrent()
      assertEquals(2, rig.sinks.size)
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertEquals((0..3).map { id(it) }, rig.changes.map { it.id })
    }

  @Test
  fun sinkFailingAgainStopsWithOutputError() =
    runTest {
      val rig = Rig(this, listOf(List(4) { 1000L }))
      rig.sinkWrap = { index, sink -> if (index == 0) FailingSink(sink, failWriteAt = 0) else error("no output") }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      val state = rig.engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(NarrationError.AudioOutputFailed, state.error)
      assertTrue(rig.sinks[0].released)
      advanceTimeBy(3000)
      runCurrent()
      assertEquals(NarrationStatus.ERROR, rig.engine.state.value.status)

      val always = Rig(this, listOf(List(4) { 1000L }))
      always.sinkWrap = { _, sink -> FailingSink(sink, failWriteAt = 0) }
      always.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      assertEquals(NarrationError.AudioOutputFailed, always.engine.state.value.error)
      assertEquals(2, always.sinks.size)
      assertFalse(always.sinks.any { it.playing })
    }

  @Test
  fun pauseFailureRebuildsAndResumesFromSentenceStart() =
    runTest {
      val rig = Rig(this, listOf(List(3) { 3000L }))
      rig.sinkWrap = { index, sink -> if (index == 0) FailingSink(sink, failPause = true) else sink }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(1000)
      runCurrent()
      rig.engine.pause()
      advanceTimeBy(2000)
      runCurrent()
      assertEquals(NarrationStatus.PAUSED, rig.engine.state.value.status)
      assertEquals(2, rig.sinks.size)
      assertFalse(rig.sinks[1].playing)

      rig.engine.play()
      advanceTimeBy(500)
      runCurrent()
      assertEquals(NarrationStatus.PLAYING, rig.engine.state.value.status)
      assertEquals(1.toShort(), rig.sinks[1].tagsAfterFlush(0).first())
      assertEquals(id(0), rig.engine.state.value.active?.segmentId)
      advanceTimeBy(10_000)
      runCurrent()
      assertEquals(NarrationStatus.ENDED, rig.engine.state.value.status)
      assertEquals((0..2).map { id(it) }, rig.changes.map { it.id })
    }

  @Test
  fun outputThatKeepsDyingStopsAfterBoundedRebuilds() =
    runTest {
      val rig = Rig(this, listOf(List(4) { 3000L }))
      rig.sinkWrap = { _, sink -> FailingSink(sink, failWriteAt = 800L * RATE / 1000) }
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(10_000)
      runCurrent()
      val state = rig.engine.state.value
      assertEquals(NarrationStatus.ERROR, state.status)
      assertEquals(NarrationError.AudioOutputFailed, state.error)
      assertEquals(4, rig.sinks.size)
      assertTrue(rig.sinks.all { it.released })
    }

  @Test
  fun sinkIsReleasedWhenParentScopeIsCancelled() =
    runTest {
      val parent = Job(backgroundScope.coroutineContext[Job])
      val rig = Rig(this, listOf(List(3) { 1000L }), parent = CoroutineScope(backgroundScope.coroutineContext + parent))
      rig.engine.start(NarrationStart(0, null))
      advanceTimeBy(500)
      runCurrent()
      parent.cancel()
      runCurrent()
      assertTrue(rig.sinks.single().released)
    }

  private class FailingSink(
    private val inner: AudioSink,
    private val failWriteAt: Long? = null,
    private val failHeadRead: Int? = null,
    private val failPause: Boolean = false,
  ) : AudioSink {
    private var written = 0L
    private var headReads = 0
    override val sampleRate: Int get() = inner.sampleRate

    override fun write(
      pcm: ShortArray,
      offset: Int,
      length: Int,
    ): Int {
      if (failWriteAt != null && written + length > failWriteAt) throw IllegalStateException("AudioTrack write failed: -6")
      return inner.write(pcm, offset, length).also { written += it }
    }

    override fun play() = inner.play()

    override fun pause() {
      if (failPause) throw IllegalStateException("pause on a dead track")
      inner.pause()
    }

    override fun flush() = inner.flush()

    override fun headFrames(): Long {
      if (++headReads == failHeadRead) throw IllegalStateException("dead track")
      return inner.headFrames()
    }

    override fun release() = inner.release()
  }

  private class Change(
    val id: String,
    val frame: Long,
    val timeMs: Long,
  )

  private class Completion(
    val text: String,
    val speed: Float,
    val timeMs: Long,
  )

  private inner class Rig(
    private val test: TestScope,
    pageDurations: List<List<Long>>,
    resetHeadOnFlush: Boolean = true,
    parent: CoroutineScope = test.backgroundScope,
    paragraphEnds: Set<Int> = emptySet(),
  ) {
    var sinkWrap: (index: Int, sink: RecordingSink) -> AudioSink = { _, sink -> sink }
    val durations = HashMap<String, Long>()
    val synth = FakeNarrationSynth(RATE) { t, s -> (durations.getValue(t) * RATE / 1000 / s).toInt() }
    val tagging = TaggingSynth(synth) { test.testScheduler.currentTime }
    val sinks = ArrayList<RecordingSink>()
    val positions = ArrayList<String>()
    val changes = ArrayList<Change>()
    val pollFrames = POLL_MS * RATE / 1000.0
    private val pageItems: List<List<NarrationItem>>
    val pages: ListPages
    val engine: NarrationEngine

    init {
      pageItems =
        pageDurations.mapIndexed { page, list ->
          list.mapIndexed { k, ms ->
            durations[text(page, k)] = ms
            tagging.tags[text(page, k)] = (k + 1 + page * 100).toShort()
            item(k, page).copy(endsParagraph = page == 0 && k in paragraphEnds)
          }
        }
      pages = ListPages(pageItems)
      engine =
        NarrationEngine(
          scope = parent,
          dispatcher = StandardTestDispatcher(test.testScheduler),
          synth = tagging,
          sinkFactory = { rate ->
            val sink =
              RecordingSink(
                VirtualClockAudioSink(rate, rate / 2, VirtualClock { test.testScheduler.currentTime }, resetHeadOnFlush),
              ) { test.testScheduler.currentTime }
            sinks += sink
            sinkWrap(sinks.size - 1, sink)
          },
          pages = this.pages,
          voice = NarrationVoice(null, null),
          speed = 1f,
          nowMs = { test.testScheduler.currentTime },
          config = EngineConfig(pollMs = POLL_MS),
          onPosition = { _, id -> onPosition(id) },
        )
    }

    private fun onPosition(id: String) {
      positions += id
      val state = engine.state.value
      if (state.status != NarrationStatus.PAUSED && changes.lastOrNull()?.id != id) {
        changes += Change(id, state.activeObservedFrame!!, test.testScheduler.currentTime)
      }
    }

    fun frames(
      page: Int,
      k: Int,
      speed: Float,
    ): Long = (durations.getValue(text(page, k)) * RATE / 1000 / speed).toInt().toLong()

    fun frames(
      page: Int,
      range: IntRange,
      speed: Float,
    ): Long = range.sumOf { frames(page, it, speed) }

    /** The highlighted item is the one whose PCM sits at the head; false when there is nothing to compare. */
    fun assertHighlightMatchesHead(): Boolean {
      val sink = sinks.lastOrNull() ?: return false
      if (!sink.playing) return false
      val tag = sink.tagAt(sink.lastHead) ?: return false
      val expected = tagging.tags.entries.single { it.value == tag }.key
      assertEquals("head ${sink.lastHead}", expected, engine.state.value.active?.spokenText)
      return true
    }
  }

  /** Replaces every sample with the item's tag and records completed syntheses. */
  private class TaggingSynth(
    private val inner: NarrationSynth,
    private val now: () -> Long,
  ) : NarrationSynth {
    val tags = HashMap<String, Short>()
    val completed = ArrayList<Completion>()
    var rates: Map<String, Int> = emptyMap()
    var silent: Set<String> = emptySet()
    var noVoice = false

    override suspend fun synthesize(
      text: String,
      language: String,
      voice: NarrationVoice,
      speed: Float,
    ): List<PcmAudio> {
      if (noVoice) throw NarrationSynthException(NarrationSynthException.Kind.NO_VOICE, "no voice for $language")
      val audio = inner.synthesize(text, language, voice, speed)
      completed += Completion(text, speed, now())
      if (text in silent) return emptyList()
      val tag = tags.getValue(text)
      val rate = rates[text]
      return audio.map { pcm ->
        val size = if (rate == null) pcm.pcmSamples.size else (pcm.pcmSamples.size.toLong() * rate / pcm.sampleRate).toInt()
        PcmAudio(rate ?: pcm.sampleRate, ShortArray(size) { tag })
      }
    }
  }

  /** Records what the engine does to the output; flushing while playing fails the test. */
  private class RecordingSink(
    private val inner: AudioSink,
    private val now: () -> Long,
  ) : AudioSink {
    override val sampleRate: Int get() = inner.sampleRate
    var playing = false
    var flushes = 0
    var written = 0L
    var lastHead = 0L
    var released = false
    var headAtRelease: Long? = null
    var playedAt: Long? = null
    private val tagLog = ArrayList<Pair<Int, Short>>()
    private val frameCounts = HashMap<Short, Long>()
    private var epoch = ShortArray(4096)
    private var epochSize = 0
    private var epochBase = 0L

    override fun write(
      pcm: ShortArray,
      offset: Int,
      length: Int,
    ): Int {
      val accepted = inner.write(pcm, offset, length)
      for (i in offset until offset + accepted) {
        val tag = pcm[i]
        if (epochSize == epoch.size) epoch = epoch.copyOf(epoch.size * 2)
        epoch[epochSize++] = tag
        frameCounts[tag] = (frameCounts[tag] ?: 0L) + 1
        if (tagLog.lastOrNull() != (flushes to tag)) tagLog += flushes to tag
      }
      written += accepted
      return accepted
    }

    override fun play() {
      inner.play()
      if (playedAt == null) playedAt = now()
      playing = true
    }

    override fun pause() {
      inner.pause()
      playing = false
    }

    override fun flush() {
      check(!playing) { "flush while playing" }
      inner.flush()
      flushes++
      epochSize = 0
      epochBase = inner.headFrames()
    }

    override fun headFrames(): Long {
      val head = inner.headFrames()
      if (playing) lastHead = head
      return head
    }

    override fun release() {
      headAtRelease = lastHead
      released = true
      inner.release()
    }

    fun framesOf(tag: Int): Long = frameCounts[tag.toShort()] ?: 0L

    /** Tags in write order, starting with the writes after flush number [flush]. */
    fun tagsAfterFlush(flush: Int): List<Short> = tagLog.filter { it.first >= flush }.map { it.second }

    fun tagAt(head: Long): Short? {
      if (epochSize == 0) return null
      val index = (head - epochBase).coerceIn(0L, epochSize - 1L).toInt()
      return epoch[index]
    }
  }

  private class ListPages(
    private val items: List<List<NarrationItem>>,
  ) : NarrationPages {
    var delayMs: Map<Int, Long> = emptyMap()
    override val pageCount: Int get() = items.size

    override suspend fun page(
      pageIndex: Int,
      priority: Int,
    ): PageScript {
      delayMs[pageIndex]?.let { delay(it) }
      return PageScript.Items(pageIndex, items[pageIndex], emptyList())
    }
  }

  private companion object {
    const val RATE = 22050
    const val POLL_MS = 50L

    fun text(
      page: Int,
      k: Int,
    ) = "page $page sentence $k"

    fun id(
      k: Int,
      page: Int = 0,
    ) = "p$page:s$k"

    fun item(
      k: Int,
      page: Int = 0,
      spoken: String = text(page, k),
    ) = NarrationItem(id(k, page), page, k, spoken, "tr", emptyList())
  }
}
