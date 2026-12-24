package dev.davidv.translator.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookTitleTest {
  @Test
  fun `document title wins over the file name`() {
    assertEquals(
      "Strange Case of Dr Jekyll and Mr Hyde",
      importTitle("Strange Case of Dr Jekyll and Mr Hyde", "en_jekyll_hyde_stevenson.pdf", "Kitap"),
    )
  }

  @Test
  fun `browser site suffix is dropped from the document title`() {
    assertEquals(
      "The Strange Case Of Dr. Jekyll And Mr. Hyde",
      cleanMetadataTitle("The Strange Case Of Dr. Jekyll And Mr. Hyde | Project Gutenberg"),
    )
  }

  @Test
  fun `placeholder and editor file titles are not used`() {
    assertNull(cleanMetadataTitle("Untitled"))
    assertNull(cleanMetadataTitle("   "))
    assertNull(cleanMetadataTitle(null))
    assertNull(cleanMetadataTitle("Microsoft Word - tez_son.docx"))
    assertNull(cleanMetadataTitle("12345"))
    assertEquals("Tez Raporu", cleanMetadataTitle("Microsoft Word - Tez Raporu"))
  }

  @Test
  fun `file name without a usable title becomes readable words`() {
    assertEquals("Jekyll Hyde Stevenson", importTitle(null, "en_jekyll_hyde_stevenson.pdf", "Kitap"))
    assertEquals("Jekyll Hyde Stevenson", importTitle("Untitled", "en_jekyll_hyde_stevenson.pdf", "Kitap"))
  }

  @Test
  fun `Turkish language prefix capitalizes with Turkish rules`() {
    assertEquals("İstanbul Hatıraları", humanizeFileName("tr_istanbul_hatıraları.pdf"))
  }

  @Test
  fun `short names keep a two-letter first word`() {
    assertEquals("My Book", humanizeFileName("my_book.pdf"))
  }

  @Test
  fun `names with their own capitals and spaces are kept`() {
    assertEquals("Aşk-ı Memnu", humanizeFileName("Aşk-ı Memnu.pdf"))
    assertEquals("McCarthy Yol", humanizeFileName("McCarthy_Yol.PDF"))
  }

  @Test
  fun `blank name falls back`() {
    assertEquals("Kitap", importTitle(null, null, "Kitap"))
    assertEquals("Kitap", importTitle(null, ".pdf", "Kitap"))
  }

  @Test
  fun `stored file-name titles display in readable form, real titles unchanged`() {
    assertEquals("Jekyll Hyde Stevenson", displayTitle("en_jekyll_hyde_stevenson"))
    assertEquals("Aşk-ı Memnu", displayTitle("Aşk-ı Memnu"))
    assertEquals("Yeni_Kitap Taslak", displayTitle("Yeni_Kitap Taslak"))
  }
}
