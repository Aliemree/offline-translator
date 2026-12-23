package dev.davidv.translator.library.scan.session

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.bindings.ColorMode

class ScanDefaultsTest {
  @Test
  fun documentDefaultsToGrayPrintedRecognizerWithoutOriginals() {
    assertEquals(ScanDefaults(ColorMode.GRAY, "printed-ppocr", false), scanDefaults(ScanKind.DOCUMENT))
  }

  @Test
  fun handwritingDefaultsToColorHandwritingRecognizerKeepingOriginals() {
    assertEquals(ScanDefaults(ColorMode.COLOR, "handwriting-tr", true), scanDefaults(ScanKind.HANDWRITING))
  }
}
