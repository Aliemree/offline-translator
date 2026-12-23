package dev.davidv.translator.library.translate

import org.junit.Assert.assertEquals
import org.junit.Test

class PanePacksTest {
  private val de = PackPart("de", 400)
  private val tr = PackPart("tr", 600)

  @Test
  fun noPartsIsAFailureNotAFinishedDownload() {
    assertEquals(PackProgress.Failed, aggregateProgress(emptyList()))
  }

  @Test
  fun aFailedPartFailsTheDownloadEvenWhileAnotherRuns() {
    val progress = aggregateProgress(listOf(de to PartState.Running(100, 400), tr to PartState.Failed))
    assertEquals(PackProgress.Failed, progress)
  }

  @Test
  fun everyPartDoneFinishesTheDownload() {
    assertEquals(PackProgress.Finished, aggregateProgress(listOf(de to PartState.Done, tr to PartState.Done)))
  }

  @Test
  fun aDonePartCountsInFullAndAWaitingPartAsNothing() {
    assertEquals(PackProgress.Running(0.4f), aggregateProgress(listOf(de to PartState.Done, tr to PartState.Waiting)))
    assertEquals(PackProgress.Running(0.7f), aggregateProgress(listOf(de to PartState.Done, tr to PartState.Running(300, 600))))
  }

  @Test
  fun progressStaysWithinZeroAndOne() {
    assertEquals(PackProgress.Running(1f), aggregateProgress(listOf(de to PartState.Running(900, 400))))
    assertEquals(PackProgress.Running(0f), aggregateProgress(listOf(PackPart("de", 0) to PartState.Waiting)))
  }

  @Test
  fun aFileSharedByTwoPlansIsCountedOnceInTheFirst() {
    val sizes =
      distinctPartSizes(
        listOf(
          listOf("de.bin" to 300L, "shared.bin" to 100L),
          listOf("tr.bin" to 500L, "shared.bin" to 100L),
        ),
      )
    assertEquals(listOf(400L, 500L), sizes)
  }
}
