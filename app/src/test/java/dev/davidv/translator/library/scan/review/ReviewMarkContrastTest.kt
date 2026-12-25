package dev.davidv.translator.library.scan.review

import androidx.compose.ui.graphics.Color
import dev.davidv.translator.ui.theme.AA_LARGE
import dev.davidv.translator.ui.theme.AA_TEXT
import dev.davidv.translator.ui.theme.DarkColorScheme
import dev.davidv.translator.ui.theme.LightColorScheme
import dev.davidv.translator.ui.theme.contrastRatio
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * WCAG contrast of the review marks: the white "?" and "!" in their badges (text, 4.5:1), and the
 * underline, frame and badge on a white page image and on the text pane of either theme
 * (graphics, 3:1).
 */
class ReviewMarkContrastTest {
  private fun check(
    name: String,
    fg: Color,
    bg: Color,
    minimum: Double,
  ) {
    val ratio = contrastRatio(fg, bg)
    assertTrue(String.format(Locale.ROOT, "%s: %.2f:1 < %.1f:1", name, ratio, minimum), ratio >= minimum)
  }

  @Test
  fun badgeLettersAreReadable() {
    check("white ? on check", Color.White, CHECK_COLOR, AA_TEXT)
    check("white ! on unreadable", Color.White, UNREADABLE_COLOR, AA_TEXT)
  }

  @Test
  fun marksStandOutOnThePageAndThePane() {
    val backgrounds =
      listOf(
        "white page" to Color.White,
        "light pane" to LightColorScheme.surface,
        "dark pane" to DarkColorScheme.surface,
      )
    for ((where, bg) in backgrounds) {
      check("check mark on $where", CHECK_COLOR, bg, AA_LARGE)
      check("unreadable mark on $where", UNREADABLE_COLOR, bg, AA_LARGE)
    }
  }
}
