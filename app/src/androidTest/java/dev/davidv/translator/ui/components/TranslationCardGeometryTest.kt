package dev.davidv.translator.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.davidv.translator.ui.theme.LayoutDensity
import dev.davidv.translator.ui.theme.LocalLayoutDensity
import dev.davidv.translator.ui.theme.TranslatorTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The 48 dp touch slots of the card's button rows reach into the card padding, but the drawn
 * content keeps it: the label and the drawn header buttons start at least the top padding below the
 * card edge, and the drawn footer pill buttons end at least the bottom padding above it while a
 * larger tool button in the footer reaches only half the size difference into that padding. The
 * body is empty, so the header has no text below it to rest on.
 */
@RunWith(AndroidJUnit4::class)
class TranslationCardGeometryTest {
  @get:Rule
  val compose = createAndroidComposeRule<ComponentActivity>()

  @Test
  fun regularCardKeepsItsPadding() = assertPaddingKept(LayoutDensity.Regular)

  @Test
  fun compactCardKeepsItsPadding() = assertPaddingKept(LayoutDensity.Compact)

  private fun assertPaddingKept(density: LayoutDensity) {
    val dimens = density.dimens
    compose.setContent {
      TranslatorTheme {
        CompositionLocalProvider(LocalLayoutDensity provides density) {
          TranslationCard(
            label = "Source",
            modifier = Modifier.size(width = 360.dp, height = 300.dp).testTag(CARD),
            tools = { DrawnButton(dimens.toolButtonSize, HEADER_TOOL) },
            footer = {
              Row {
                DrawnButton(ActionPillButtonSize, FOOTER_PILL)
                DrawnButton(dimens.toolButtonSize, FOOTER_TOOL)
              }
            },
          ) {
            Text(text = "")
          }
        }
      }
    }

    val card = compose.onNodeWithTag(CARD).getUnclippedBoundsInRoot()
    val label = compose.onNodeWithText("SOURCE").getUnclippedBoundsInRoot()
    val headerTool = compose.onNodeWithTag(HEADER_TOOL).getUnclippedBoundsInRoot()
    val pill = compose.onNodeWithTag(FOOTER_PILL).getUnclippedBoundsInRoot()
    val footerTool = compose.onNodeWithTag(FOOTER_TOOL).getUnclippedBoundsInRoot()

    assertAtLeast("$density label below card top", label.top - card.top, dimens.cardPaddingTop)
    assertAtLeast("$density header button below card top", headerTool.top - card.top, dimens.cardPaddingTop)
    assertAtLeast("$density footer pill above card bottom", card.bottom - pill.bottom, dimens.cardPaddingBottom)
    // The footer inset follows the pill buttons, so a larger tool button reaches half the size
    // difference into the bottom padding and no further.
    val toolOverhang = ((dimens.toolButtonSize - ActionPillButtonSize) / 2).coerceAtLeast(0.dp)
    assertAtLeast("$density footer tool above card bottom", card.bottom - footerTool.bottom, dimens.cardPaddingBottom - toolOverhang)
  }

  private fun assertAtLeast(
    what: String,
    actual: Dp,
    min: Dp,
  ) {
    // Bounds come back rounded to whole pixels, so allow one pixel's worth of rounding.
    assertTrue("$what: $actual < $min", actual >= min - 0.5.dp)
  }

  private companion object {
    const val CARD = "geometry-card"
    const val HEADER_TOOL = "geometry-header-tool"
    const val FOOTER_PILL = "geometry-footer-pill"
    const val FOOTER_TOOL = "geometry-footer-tool"
  }
}

/** A button-shaped box: a 48 dp touch slot around a drawn area of [drawn], tagged on the drawn area. */
@Composable
private fun DrawnButton(
  drawn: Dp,
  tag: String,
) {
  Box(modifier = Modifier.minimumInteractiveComponentSize().size(drawn).testTag(tag))
}
