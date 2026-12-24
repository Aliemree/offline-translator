package dev.davidv.translator.library.scan.recognize

import dev.davidv.translator.library.scan.session.RecognitionStatus
import dev.davidv.translator.library.scan.session.ReviewState
import dev.davidv.translator.library.scan.session.ScanKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.bindings.PdfPageMode
import uniffi.bindings.WordLevel

class PdfModeRuleTest {
  private val printed = page(line(listOf("Bugün" to WordLevel.OK, "sabah" to WordLevel.OK)))

  private fun decide(
    status: RecognitionStatus,
    kind: ScanKind = ScanKind.DOCUMENT,
    recognized: uniffi.bindings.RecognizedPage? = printed,
    review: ReviewState = ReviewState.NOT_REVIEWED,
    override: PdfPageMode? = null,
    textModeAvailable: Boolean = true,
  ) = PdfModeRule.decide(status, kind, recognized, review, override, textModeAvailable)

  @Test
  fun pagesWithoutUsableRecognitionAreImages() {
    val cases =
      mapOf(
        RecognitionStatus.NONE to AutoReason.NO_RECOGNITION,
        RecognitionStatus.FAILED to AutoReason.FAILED,
        RecognitionStatus.CANCELLED to AutoReason.CANCELLED,
        RecognitionStatus.NO_PACK to AutoReason.NO_PACK,
        RecognitionStatus.NO_TEXT to AutoReason.NO_TEXT,
      )
    for ((status, reason) in cases) {
      for (kind in ScanKind.entries) {
        assertEquals("$status $kind", ModeDecision(PdfPageMode.IMAGE, reason, false), decide(status, kind, recognized = null))
      }
    }
  }

  @Test
  fun doneWithoutWritableWordsIsAnImageWithoutText() {
    val unreadable = page(line(listOf("??" to WordLevel.UNREADABLE)))
    assertEquals(ModeDecision(PdfPageMode.IMAGE, AutoReason.NO_TEXT, false), decide(RecognitionStatus.DONE, recognized = unreadable))
    assertEquals(ModeDecision(PdfPageMode.IMAGE, AutoReason.NO_TEXT, false), decide(RecognitionStatus.DONE, recognized = null))
    assertEquals(ModeDecision(PdfPageMode.IMAGE, AutoReason.NO_TEXT, false), decide(RecognitionStatus.DONE, recognized = page()))
  }

  @Test
  fun printedRecognitionIsHybrid() {
    assertEquals(ModeDecision(PdfPageMode.HYBRID, AutoReason.PRINTED_OK, false), decide(RecognitionStatus.DONE))
  }

  @Test
  fun handwritingRecognitionIsHybridWhetherReviewedOrNot() {
    for (review in listOf(ReviewState.NOT_REVIEWED, ReviewState.PARTIAL)) {
      assertEquals(
        ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_OK, false),
        decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(100, 0), review),
      )
    }
    // Reviewed but with too many flagged words left: Hybrid without a Text suggestion.
    assertEquals(
      ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_OK, false),
      decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(100, 10), ReviewState.REVIEWED),
    )
  }

  @Test
  fun reviewedWithTwoPercentFlagsSuggestsText() {
    val two = decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(100, 2), ReviewState.REVIEWED)
    assertEquals(ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_REVIEWED, true), two)

    val three = decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(100, 3), ReviewState.REVIEWED)
    assertEquals(PdfPageMode.HYBRID, three.mode)
    assertFalse(three.suggestText)

    val none = decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(40, 0), ReviewState.REVIEWED)
    assertEquals(ModeDecision(PdfPageMode.HYBRID, AutoReason.HANDWRITING_REVIEWED, true), none)

    // Text is never suggested where the PDF cannot be written in Text mode.
    val unavailable =
      decide(RecognitionStatus.DONE, ScanKind.HANDWRITING, pageWithFlags(100, 2), ReviewState.REVIEWED, textModeAvailable = false)
    assertEquals(PdfPageMode.HYBRID, unavailable.mode)
    assertFalse(unavailable.suggestText)
  }

  @Test
  fun overrideAlwaysWins() {
    for (status in RecognitionStatus.entries) {
      for (kind in ScanKind.entries) {
        for (review in ReviewState.entries) {
          for (override in PdfPageMode.entries) {
            val decision = decide(status, kind, printed, review, override, textModeAvailable = true)
            assertEquals("$status $kind $review $override", override, decision.mode)
          }
        }
      }
    }
  }

  @Test
  fun textOverrideRefusedWhenUnavailable() {
    val printedText = decide(RecognitionStatus.DONE, override = PdfPageMode.TEXT, textModeAvailable = false)
    assertEquals(ModeDecision(PdfPageMode.HYBRID, AutoReason.PRINTED_OK, false), printedText)

    val noText = decide(RecognitionStatus.FAILED, recognized = null, override = PdfPageMode.TEXT, textModeAvailable = false)
    assertEquals(ModeDecision(PdfPageMode.IMAGE, AutoReason.FAILED, false), noText)
  }

  @Test
  fun unverifiedHandwritingNeverAutoText() {
    val pages = listOf(null, page(), printed, pageWithFlags(100, 0), pageWithFlags(100, 2), pageWithFlags(100, 50))
    var checked = 0
    for (status in RecognitionStatus.entries) {
      for (kind in ScanKind.entries) {
        for (review in ReviewState.entries) {
          for (recognized in pages) {
            for (textModeAvailable in listOf(true, false)) {
              val decision = decide(status, kind, recognized, review, override = null, textModeAvailable = textModeAvailable)
              // No automatic decision picks Text; Text is only ever suggested.
              assertNotEquals("$status $kind $review", PdfPageMode.TEXT, decision.mode)
              if (kind == ScanKind.HANDWRITING && review != ReviewState.REVIEWED) assertFalse(decision.suggestText)
              checked++
            }
          }
        }
      }
    }
    assertTrue(checked > 100)
  }
}
