/*
 * Copyright (C) 2024 David V
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.uppercaseForUi

// The shared skeleton for the input and output cards: a header row with the
// source/target language label on the left and a tools cluster on the right, a
// body that fills the remaining height, and an optional footer separated from
// the body by a subtle gutter line (used by the input card for its source row).
@Composable
fun TranslationCard(
  label: String,
  modifier: Modifier = Modifier,
  tools: @Composable RowScope.() -> Unit,
  footer: (@Composable () -> Unit)? = null,
  labelContent: (@Composable () -> Unit)? = null,
  body: @Composable () -> Unit,
) {
  val dimens = AppLayout.dimens
  AppCard(modifier = modifier) {
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .padding(
            start = dimens.cardPaddingStart,
            end = dimens.cardPaddingEnd,
            top = dimens.cardPaddingTop,
            bottom = dimens.cardPaddingBottom,
          ),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = dimens.cardHeaderMinHeight),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        if (labelContent != null) {
          Box(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            labelContent()
          }
        } else {
          Text(
            text = label.uppercaseForUi(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
          )
        }
        Row(
          modifier = Modifier.overlapPadding(slotOverflow(dimens.toolButtonSize).coerceAtMost(dimens.cardPaddingTop)),
          horizontalArrangement = Arrangement.spacedBy(2.dp),
          verticalAlignment = Alignment.CenterVertically,
          content = tools,
        )
      }

      Box(
        modifier =
          Modifier
            .fillMaxWidth()
            .weight(1f)
            .padding(end = dimens.cardBodyPaddingEnd, top = dimens.cardBodyPaddingTop),
      ) {
        body()
      }

      if (footer != null) {
        HorizontalDivider(
          modifier = Modifier.padding(end = 12.dp, top = 4.dp, bottom = 4.dp),
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
        // The inset follows the pill buttons, which fill most of the footer. A tool button that is
        // larger than a pill (40 dp against 36 dp at the regular density) is drawn half the size
        // difference (2 dp) past the footer box at top and bottom, still inside the divider gap and
        // the card padding. Sizing the inset by that button instead would take 4 dp from the body,
        // which clips the detected-language line on a phone at font scale 2.0.
        Box(modifier = Modifier.overlapPadding(slotOverflow(ActionPillButtonSize).coerceAtMost(dimens.cardPaddingBottom))) {
          footer()
        }
      }
    }
  }
}

/** How far a 48 dp touch slot reaches past a button drawn at [drawn] size, on each side. */
private fun slotOverflow(drawn: Dp): Dp = ((MIN_TOUCH_SLOT - drawn) / 2).coerceAtLeast(0.dp)

private val MIN_TOUCH_SLOT = 48.dp

/**
 * Lays the content out [inset] shorter at the top and at the bottom and draws it [inset] higher, so
 * the 48 dp touch slots of a button row reach into the card padding around it. The row then takes
 * the height of the button whose overflow [inset] is, and that button and the card padding stay
 * where they are; a larger drawn button in the same row reaches past the row by half the size
 * difference, a smaller one stays centred inside it.
 */
private fun Modifier.overlapPadding(inset: Dp): Modifier =
  layout { measurable, constraints ->
    val px = inset.roundToPx()
    val placeable = measurable.measure(constraints)
    val height = (placeable.height - 2 * px).coerceAtLeast(0)
    layout(placeable.width, height) { placeable.place(0, -px) }
  }
