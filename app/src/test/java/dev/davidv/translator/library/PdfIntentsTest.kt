package dev.davidv.translator.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfIntentsTest {
  @Test
  fun declaredPdfTypeIsPdf() {
    assertTrue(looksLikePdf("application/pdf", null) { null })
  }

  @Test
  fun providerPdfTypeIsPdf() {
    assertTrue(looksLikePdf(null, "application/pdf") { null })
  }

  @Test
  fun typeComparisonIgnoresCase() {
    assertTrue(looksLikePdf("Application/PDF", null) { null })
  }

  @Test
  fun otherDocumentTypeIsNotPdfEvenWithPdfName() {
    assertFalse(looksLikePdf("application/epub+zip", null) { "kitap.pdf" })
    assertFalse(looksLikePdf(null, "text/plain") { "kitap.pdf" })
  }

  @Test
  fun untypedUriFallsBackToPdfDisplayName() {
    assertTrue(looksLikePdf(null, null) { "Kitap.PDF" })
    assertFalse(looksLikePdf(null, null) { "kitap.epub" })
    assertFalse(looksLikePdf(null, null) { null })
  }

  @Test
  fun octetStreamFallsBackToPdfDisplayName() {
    assertTrue(looksLikePdf("application/octet-stream", null) { "kitap.pdf" })
    assertTrue(looksLikePdf(null, "application/octet-stream") { "kitap.pdf" })
    assertFalse(looksLikePdf("application/octet-stream", null) { "kitap.bin" })
  }

  @Test
  fun displayNameIsReadOnlyWhenTypesAreInconclusive() {
    var queried = false
    looksLikePdf("application/pdf", null) {
      queried = true
      "kitap.pdf"
    }
    assertFalse(queried)
  }
}
