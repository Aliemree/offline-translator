package dev.davidv.translator.library.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.davidv.translator.R

/** How the three quick actions are laid out. */
enum class QuickActionsLayout {
  /** One fixed row of icon + label buttons above the two panes. */
  Strip,

  /** Three equal tiles, icon above label, on one narrow column. */
  Tiles,

  /** One full-width row per action, for large type on a narrow column. */
  Rows,
}

private data class QuickAction(
  @DrawableRes val icon: Int,
  @StringRes val label: Int,
  val tag: String,
  val enabled: Boolean,
  val onClick: () -> Unit,
)

/**
 * The home screen's three ways to bring something to read: add a PDF, scan a printed document,
 * photograph handwriting. Every action is a real button with its visible text as its name and
 * at least 56 dp tall.
 */
@Composable
fun QuickActions(
  layout: QuickActionsLayout,
  onAddBook: () -> Unit,
  onScanDocument: () -> Unit,
  onHandwriting: () -> Unit,
  modifier: Modifier = Modifier,
  addEnabled: Boolean = true,
) {
  val actions =
    listOf(
      QuickAction(R.drawable.add_material, R.string.home_add_book, "home-add-book", addEnabled, onAddBook),
      QuickAction(R.drawable.document_scanner, R.string.home_scan_document, "home-scan-document", true, onScanDocument),
      QuickAction(R.drawable.draw, R.string.home_handwriting, "home-scan-handwriting", true, onHandwriting),
    )
  when (layout) {
    QuickActionsLayout.Strip ->
      Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        actions.forEach { action ->
          ActionSurface(action, Modifier.weight(1f).heightIn(min = 56.dp)) {
            Row(
              Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.Center,
            ) {
              Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(28.dp))
              Spacer(Modifier.width(10.dp))
              Text(stringResource(action.label), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
          }
        }
      }
    QuickActionsLayout.Tiles ->
      Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        actions.forEach { action ->
          ActionSurface(action, Modifier.weight(1f).heightIn(min = 96.dp)) {
            Column(
              Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.Center,
            ) {
              Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(32.dp))
              Spacer(Modifier.height(8.dp))
              Text(stringResource(action.label), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
            }
          }
        }
      }
    QuickActionsLayout.Rows ->
      Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        actions.forEach { action ->
          ActionSurface(action, Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
              Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(28.dp))
              Spacer(Modifier.width(16.dp))
              Text(stringResource(action.label), style = MaterialTheme.typography.titleMedium)
            }
          }
        }
      }
  }
}

@Composable
private fun ActionSurface(
  action: QuickAction,
  modifier: Modifier,
  content: @Composable () -> Unit,
) {
  Surface(
    onClick = action.onClick,
    enabled = action.enabled,
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    modifier = modifier.semantics { role = Role.Button }.testTag(action.tag),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) { content() }
  }
}
