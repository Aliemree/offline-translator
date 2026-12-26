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

package dev.davidv.translator.licenses

import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import dev.davidv.translator.R
import dev.davidv.translator.ui.theme.LocalAppSurfaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** Width at which the list and the selected license text sit side by side. */
private val TWO_PANE_MIN_WIDTH = 840.dp

const val LICENSES_LIST_TAG = "licenses-list"
const val LICENSE_TEXT_TAG = "license-text"
const val LICENSE_TEXT_LOADING_TAG = "license-text-loading"
const val LICENSES_ERROR_TAG = "licenses-error"

/**
 * Third-party license inventory. Everything is read from APK assets, so the screen works with no
 * network. Narrow windows show the list, then one license full screen; wide windows show both.
 * An entry whose license could not be verified says so in words, not only by colour.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(onBack: () -> Unit) {
  val assets = LocalContext.current.assets
  val items = remember(assets) { loadOrNull("index") { LicenseIndex.load(assets) } }
  var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
  val selected = items?.firstOrNull { it.id == selectedId }

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val twoPane = maxWidth >= TWO_PANE_MIN_WIDTH
    val showingDetailOnly = !twoPane && selected != null
    BackHandler(enabled = showingDetailOnly) { selectedId = null }

    Scaffold(
      containerColor = LocalAppSurfaces.current.screen,
      topBar = {
        TopAppBar(
          title = {
            Text(if (showingDetailOnly) selected!!.name else stringResource(R.string.licenses_title), maxLines = 2)
          },
          navigationIcon = {
            IconButton(onClick = { if (showingDetailOnly) selectedId = null else onBack() }) {
              Icon(
                painter = painterResource(id = R.drawable.arrow_back),
                contentDescription = stringResource(R.string.a11y_back),
              )
            }
          },
        )
      },
    ) { padding ->
      Box(modifier = Modifier.fillMaxSize().padding(padding)) {
        when {
          items == null -> LoadFailed(modifier = Modifier.fillMaxSize())
          twoPane ->
            Row(modifier = Modifier.fillMaxSize()) {
              LicenseList(
                items = items,
                selectedId = selectedId,
                onSelect = { selectedId = it.id },
                modifier = Modifier.width(380.dp).fillMaxHeight(),
              )
              VerticalDivider()
              if (selected != null) {
                LicenseText(item = selected, modifier = Modifier.weight(1f).fillMaxHeight())
              } else {
                Text(
                  text = stringResource(R.string.licenses_pick_one),
                  style = MaterialTheme.typography.bodyLarge,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.weight(1f).padding(24.dp),
                )
              }
            }
          showingDetailOnly -> LicenseText(item = selected!!, modifier = Modifier.fillMaxSize())
          else ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
              LicenseList(
                items = items,
                selectedId = null,
                onSelect = { selectedId = it.id },
                modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(),
              )
            }
        }
      }
    }
  }
}

@Composable
private fun LicenseList(
  items: List<LicenseItem>,
  selectedId: String?,
  onSelect: (LicenseItem) -> Unit,
  modifier: Modifier = Modifier,
) {
  LazyColumn(modifier = modifier.testTag(LICENSES_LIST_TAG), contentPadding = PaddingValues(vertical = 8.dp)) {
    item {
      Text(
        text = stringResource(R.string.licenses_intro),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
      )
    }
    itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
      if (index > 0) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
      LicenseRow(item = item, selected = item.id == selectedId, onClick = { onSelect(item) })
    }
  }
}

@Composable
private fun LicenseRow(
  item: LicenseItem,
  selected: Boolean,
  onClick: () -> Unit,
) {
  // The selected row is marked by bold primary text; the container colour only reinforces it.
  val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .background(background)
        .clickable(onClick = onClick)
        .testTag("license-row:${item.id}")
        .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    Text(
      text = item.name,
      style = MaterialTheme.typography.titleMedium,
      fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
      color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
    )
    if (showsLicenseName(item)) {
      Text(
        text = stringResource(R.string.licenses_license_label, item.license),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (!item.verified) {
      Text(
        text = stringResource(R.string.licenses_unverified),
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.error,
      )
    }
  }
}

@Composable
private fun LicenseText(
  item: LicenseItem,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val assets = context.assets
  // Configuration.locales needs API 24; ConfigurationCompat reads the locale on API 23 too.
  val language = (ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()).language
  // The crate list is close to 1 MB; reading and splitting it stays off the main thread.
  val load by
    produceState<TextLoad>(TextLoad.Loading, item.id) {
      value =
        withContext(Dispatchers.IO) {
          TextLoad.Done(loadOrNull(item.id) { paragraphsOf(LicenseIndex.loadText(assets, item)) })
        }
    }
  LazyColumn(
    modifier = modifier.testTag(LICENSE_TEXT_TAG),
    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    item {
      Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
          text = item.name,
          style = MaterialTheme.typography.titleLarge,
          modifier = Modifier.semantics { heading() },
        )
        if (showsLicenseName(item)) {
          Text(stringResource(R.string.licenses_license_label, item.license), style = MaterialTheme.typography.bodyLarge)
        }
        Text(
          text = stringResource(if (item.verified) R.string.licenses_verified else R.string.licenses_unverified),
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = if (item.verified) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
        Text(
          stringResource(R.string.licenses_source_label, item.source),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        item.noteFor(language)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
      }
    }
    when (val state = load) {
      TextLoad.Loading ->
        item {
          Box(modifier = Modifier.fillMaxWidth().padding(24.dp).testTag(LICENSE_TEXT_LOADING_TAG), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
          }
        }
      is TextLoad.Done -> if (state.paragraphs == null) item { LoadFailed() }
    }
    items((load as? TextLoad.Done)?.paragraphs.orEmpty()) { paragraph ->
      Text(text = paragraph, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
  }
}

/** Progress of reading one license text asset; [Done.paragraphs] is null when the asset failed. */
private sealed interface TextLoad {
  data object Loading : TextLoad

  data class Done(
    val paragraphs: List<String>?,
  ) : TextLoad
}

/** Splits a license text at blank lines so a long text becomes lazily laid out paragraphs. */
private fun paragraphsOf(text: String): List<String> =
  text
    .split(Regex("\n\\s*\n"))
    .map(String::trimEnd)
    .filter(String::isNotBlank)

/** Only a verified entry has a license name; an unverified one shows its status line alone. */
private fun showsLicenseName(item: LicenseItem): Boolean = item.verified && item.license.isNotBlank()

@Composable
private fun LoadFailed(modifier: Modifier = Modifier) {
  Text(
    text = stringResource(R.string.licenses_load_failed),
    style = MaterialTheme.typography.bodyLarge,
    color = MaterialTheme.colorScheme.error,
    modifier = modifier.padding(24.dp).testTag(LICENSES_ERROR_TAG),
  )
}

/**
 * Reads a bundled asset; a missing or corrupt asset is logged and returns null so the screen
 * shows an error line instead of an empty list. [what] names the asset (index or entry id).
 */
private inline fun <T> loadOrNull(
  what: String,
  read: () -> T,
): T? =
  try {
    read()
  } catch (e: Exception) {
    Log.e(LOG_TAG, "license asset unreadable: $what", e)
    null
  }

private const val LOG_TAG = "LicensesScreen"
