package dev.davidv.translator.library.translate

import dev.davidv.translator.library.text.FailureReason
import dev.davidv.translator.library.text.MissingPackKind
import org.junit.Assert.assertEquals
import org.junit.Test

class PaneModelsTest {
  @Test
  fun storedSettingDecides() {
    val settings = BookTextSettings("tr", translate = false, viewMode = ViewMode.ORIGINAL)
    assertEquals(ViewMode.ORIGINAL, effectiveViewMode(settings, PaneState.LanguageUnknown))
    assertEquals(ViewMode.PANE, effectiveViewMode(settings.copy(viewMode = ViewMode.PANE), PaneState.EmptyPage(0)))
  }

  @Test
  fun pageAloneWhileTheLanguageIsBeingWorkedOut() {
    assertEquals(ViewMode.ORIGINAL, effectiveViewMode(null, PaneState.Loading(0, LoadingStage.LANGUAGE)))
  }

  @Test
  fun bothPanelsWhenTheLanguageStepNeedsTheUser() {
    assertEquals(ViewMode.BOTH, effectiveViewMode(null, PaneState.LanguageUnknown))
    assertEquals(ViewMode.BOTH, effectiveViewMode(null, PaneState.MissingPack(0, MissingPackKind.OCR, null)))
    assertEquals(ViewMode.BOTH, effectiveViewMode(null, PaneState.Failed(0, FailureReason.INTERNAL, emptyList(), FailedStep.LANGUAGE)))
  }
}
