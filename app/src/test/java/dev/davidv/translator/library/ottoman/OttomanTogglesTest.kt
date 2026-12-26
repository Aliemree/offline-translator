package dev.davidv.translator.library.ottoman

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OttomanTogglesTest {
  @Test
  fun kefYeHeVariants() {
    // كه "ki": Arabic kaf and keheh, final he and ta marbuta are read alike in Ottoman print.
    val ki = OttomanToggles.variants("كه")
    assertEquals(listOf("که", "كة", "کة"), ki)
    // Final dotless ya and Persian ye.
    assertTrue("ی" in OttomanToggles.variants("ى"))
    assertTrue("ى" in OttomanToggles.variants("ی"))
    assertFalse("كه" in ki)
  }

  @Test
  fun dotGroupVariants() {
    val variants = OttomanToggles.variants("بن")
    // One change first, left to right, then two changes.
    assertEquals(
      listOf(
        "تن",
        "ثن",
        "نن",
        "ین",
        "بب",
        "بت",
        "بث",
        "بی",
      ),
      variants.take(8),
    )
    assertEquals(5 * 5 - 1, variants.size)
    assertEquals(variants.size, variants.toSet().size)
    // A letter outside every group has no variants.
    assertEquals(emptyList<String>(), OttomanToggles.variants("ال"))
  }

  @Test
  fun capped() {
    val word = "بتثنبتثن"
    val all = OttomanToggles.variants(word)
    assertEquals(64, all.size)
    assertFalse(word in all)
    assertEquals(all.take(10), OttomanToggles.variants(word, max = 10))
    assertEquals(emptyList<String>(), OttomanToggles.variants(word, max = 0))
  }
}
