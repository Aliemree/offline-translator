package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackDigestsTest {
  private val url = "https://offline-translator.davidv.dev/support/1/docaligner_lcnet050.mnn"
  private val hex = "0123456789abcdef".repeat(4)
  private val table =
    PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":1760380,"sha256":"$hex"}]}""")

  @Test
  fun parsesTableAndMatchesBySize() {
    assertEquals(hex, table.expected(url, 1760380))
    assertNull(table.expected(url, 1))
  }

  @Test
  fun unknownUrlIsUnlisted() {
    assertNull(table.expected("https://example.invalid/other.bin", 1760380))
    assertEquals(DigestCheck.Unlisted, checkDigest("https://example.invalid/other.bin", 1760380, hex, table))
    assertEquals(DigestCheck.Unlisted, checkDigest(url, 5, hex, table))
  }

  @Test
  fun matchingDigestIsVerified() {
    assertEquals(DigestCheck.Verified, checkDigest(url, 1760380, hex, table))
  }

  @Test
  fun mismatchCarriesBothDigests() {
    val actual = "f".repeat(64)
    val check = checkDigest(url, 1760380, actual, table)
    assertTrue(check is DigestCheck.Mismatch)
    check as DigestCheck.Mismatch
    assertEquals(hex, check.expected)
    assertEquals(actual, check.actual)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsMalformedHex() {
    PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":1,"sha256":"${"a".repeat(63)}"}]}""")
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsUppercaseHex() {
    PackDigests.parse("""{"version":1,"files":[{"url":"$url","sizeBytes":1,"sha256":"${"A".repeat(64)}"}]}""")
  }
}
