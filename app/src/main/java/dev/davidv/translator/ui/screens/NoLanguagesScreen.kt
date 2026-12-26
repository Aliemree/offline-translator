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

package dev.davidv.translator.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.davidv.translator.AppSettings
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadManager
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.Feature
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageMetadataManager
import dev.davidv.translator.LanguageStateManager
import dev.davidv.translator.R
import dev.davidv.translator.adblock.AdblockManager
import dev.davidv.translator.inFlightProgress
import dev.davidv.translator.localizedName
import dev.davidv.translator.ui.theme.AppLayout
import dev.davidv.translator.ui.theme.LayoutDensity
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale
import kotlin.math.roundToInt

/** Largest share of the setup screen's height the prompt and the pack hint take above the list. */
private const val SETUP_HEADER_MAX_SHARE = 0.45f

/**
 * Language whose pack the setup screen offers first: the UI language, unless it is English
 * (built in) or a translation pack is already installed. Null when nothing should be offered.
 */
internal fun setupSuggestion(
  uiLanguageCode: String,
  languages: List<Language>,
  hasLanguages: Boolean,
): Language? = if (hasLanguages) null else languages.firstOrNull { it.code == uiLanguageCode && !it.isEnglish }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NoLanguagesScreen(
  settingsManager: dev.davidv.translator.SettingsManager,
  onDone: () -> Unit,
  onSettings: () -> Unit,
  onLibrary: () -> Unit,
  languageStateManager: LanguageStateManager,
  languageMetadataManager: dev.davidv.translator.LanguageMetadataManager,
  downloadManager: DownloadManager,
) {
  val state by languageStateManager.languageState.collectAsState()
  val catalog by languageStateManager.catalog.collectAsState()
  val downloads by downloadManager.state.collectAsState()
  val context = LocalContext.current
  val dimens = AppLayout.dimens
  val uiLanguage = Locale.getDefault().language
  val suggested = setupSuggestion(uiLanguage, catalog.languageList, state.hasLanguages)
  // The UI language stays first in the list after its pack is installed, so the list does not jump.
  val pinned = setupSuggestion(uiLanguage, catalog.languageList, hasLanguages = false)
  // While the keyboard is up the filter results need every row the screen has left.
  val imeVisible = WindowInsets.isImeVisible
  val hint: @Composable (Modifier) -> Unit = { modifier ->
    if (!state.hasLanguages) {
      SetupHint(
        suggested = suggested,
        sizeBytes = suggested?.let { catalog.sizeBytesForFeature(it.code, Feature.CORE) } ?: 0L,
        downloading = suggested != null && downloads[DownloadId.Core(suggested)].inFlightProgress != null,
        onDownload = { suggested?.let { downloadManager.enqueue(DownloadRequest.Core(it)) } },
        modifier = modifier,
      )
    }
  }
  // Books are read without any language pack, so the library is reachable before setup.
  val libraryButton: @Composable () -> Unit = {
    IconButton(onClick = onLibrary) {
      Icon(
        painterResource(id = R.drawable.chrome_reader_mode),
        contentDescription = stringResource(R.string.library_title),
      )
    }
  }
  val settingsButton: @Composable () -> Unit = {
    IconButton(onClick = onSettings) {
      Icon(
        painterResource(id = R.drawable.settings),
        contentDescription = stringResource(R.string.a11y_settings),
      )
    }
  }
  val prompt: @Composable (Modifier) -> Unit = { modifier ->
    Text(
      text = stringResource(R.string.nolang_prompt),
      style =
        when (AppLayout.density) {
          LayoutDensity.Regular -> MaterialTheme.typography.bodyLarge
          LayoutDensity.Compact -> MaterialTheme.typography.bodySmall
        },
      textAlign = TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = modifier,
    )
  }

  // A tiny screen can't afford a 64 dp bar, a bottom button and a prompt
  // above the list, so Done joins the short top bar and the prompt scrolls
  // away as the list's first item.
  when (AppLayout.density) {
    LayoutDensity.Regular ->
      Scaffold(
        topBar = {
          TopAppBar(
            title = { Text(stringResource(R.string.nolang_title)) },
            actions = {
              libraryButton()
              settingsButton()
            },
          )
        },
        bottomBar = {
          Button(
            onClick = onDone,
            enabled = state.hasLanguages,
            modifier =
              Modifier
                .fillMaxWidth()
                .padding(8.dp)
                .navigationBarsPadding(),
          ) {
            Text(stringResource(R.string.common_done))
          }
        },
      ) { paddingValues ->
        BoxWithConstraints(
          modifier =
            Modifier
              .fillMaxSize()
              .padding(paddingValues)
              // The list pads itself above the keyboard; the bottom bar it covers is not extra room.
              .consumeWindowInsets(paddingValues)
              .padding(horizontal = dimens.setupHorizontalPadding),
        ) {
          val headerMaxHeight = maxHeight * SETUP_HEADER_MAX_SHARE
          Column(Modifier.fillMaxSize()) {
            if (!imeVisible) {
              // The prompt and the pack hint take at most part of the height and scroll there, so
              // on a short window (a phone held sideways, large text) the filter field and the
              // list below keep their room.
              Column(Modifier.heightIn(max = headerMaxHeight).verticalScroll(rememberScrollState())) {
                prompt(Modifier.padding(top = 16.dp, bottom = 8.dp))
                hint(Modifier.padding(bottom = 8.dp))
              }
            }

            LanguageAssetManagerScreen(
              context = context,
              languageStateManager = languageStateManager,
              languageMetadataManager = languageMetadataManager,
              settingsManager = settingsManager,
              downloadManager = downloadManager,
              pinnedLanguageCode = pinned?.code,
            )
          }
        }
      }

    LayoutDensity.Compact ->
      Scaffold(
        topBar = {
          TopAppBar(
            title = {
              Text(
                stringResource(R.string.nolang_title),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            },
            actions = {
              TextButton(onClick = onDone, enabled = state.hasLanguages) {
                Text(stringResource(R.string.common_done))
              }
              libraryButton()
              settingsButton()
            },
            expandedHeight = 40.dp,
          )
        },
      ) { paddingValues ->
        Column(
          modifier =
            Modifier
              .fillMaxSize()
              .padding(paddingValues)
              .consumeWindowInsets(paddingValues)
              .padding(horizontal = dimens.setupHorizontalPadding),
        ) {
          LanguageAssetManagerScreen(
            context = context,
            languageStateManager = languageStateManager,
            languageMetadataManager = languageMetadataManager,
            settingsManager = settingsManager,
            downloadManager = downloadManager,
            listHeader = {
              Column {
                prompt(Modifier.fillMaxWidth().padding(vertical = 4.dp))
                hint(Modifier.padding(bottom = 4.dp))
              }
            },
            pinnedLanguageCode = pinned?.code,
          )
        }
      }
  }
}

/**
 * Says why "Done" is still off and offers the pack that turns it on: English is built in, so a
 * reader who downloads only English still has nothing to translate into.
 */
@Composable
private fun SetupHint(
  suggested: Language?,
  sizeBytes: Long,
  downloading: Boolean,
  onDownload: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    shape = MaterialTheme.shapes.medium,
    modifier = modifier.fillMaxWidth().testTag("setup-hint"),
  ) {
    BoxWithConstraints {
      val message: @Composable (Modifier) -> Unit = { textModifier ->
        Text(
          text =
            if (suggested != null) {
              stringResource(R.string.nolang_hint_suggested, suggested.localizedName())
            } else {
              stringResource(R.string.nolang_hint_generic)
            },
          style = MaterialTheme.typography.bodyLarge,
          modifier = textModifier,
        )
      }
      val button: @Composable () -> Unit = {
        if (suggested != null) {
          Button(
            onClick = onDownload,
            enabled = !downloading,
            modifier = Modifier.heightIn(min = 48.dp).testTag("setup-hint-download"),
          ) {
            Text(
              if (downloading) {
                stringResource(R.string.nolang_hint_downloading, suggested.localizedName())
              } else {
                stringResource(R.string.nolang_hint_download, suggested.localizedName(), formatMegabytes(sizeBytes))
              },
            )
          }
        }
      }
      // Side by side when the line is long enough to read; stacked on a phone in portrait.
      if (maxWidth >= 600.dp) {
        Row(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          message(Modifier.weight(1f))
          button()
        }
      } else {
        Column(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
          horizontalAlignment = Alignment.End,
        ) {
          message(Modifier.fillMaxWidth())
          button()
        }
      }
    }
  }
}

/** Pack size in rounded binary megabytes; every screen that offers a pack shows it this way. */
internal fun formatMegabytes(sizeBytes: Long): String {
  val mib = sizeBytes / (1024f * 1024f)
  return if (mib < 1f) "<1 MB" else "${mib.roundToInt()} MB"
}

@Composable
private fun NoLanguagesScreenPreviewContent() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val appSettingsFlow = MutableStateFlow(AppSettings())
  val settingsManager = dev.davidv.translator.SettingsManager(context)
  val filePathManager = FilePathManager(context, appSettingsFlow)
  val catalogRepository = CatalogRepository.open(context, filePathManager)
  val downloadManager =
    DownloadManager(context, scope, catalogRepository, filePathManager, settingsManager, AdblockManager(filePathManager))
  val languagesFlow = kotlinx.coroutines.flow.MutableStateFlow<List<Language>>(emptyList())
  TranslatorTheme {
    NoLanguagesScreen(
      settingsManager = settingsManager,
      onDone = {},
      onSettings = {},
      onLibrary = {},
      downloadManager = downloadManager,
      languageStateManager = LanguageStateManager(scope, catalogRepository),
      languageMetadataManager = LanguageMetadataManager(context, languagesFlow),
    )
  }
}

@Preview(showBackground = true)
@Composable
fun NoLanguagesScreenPreview() {
  NoLanguagesScreenPreviewContent()
}

@Preview(showBackground = true, widthDp = 240, heightDp = 296)
@Composable
fun NoLanguagesScreenCompactPreview() {
  NoLanguagesScreenPreviewContent()
}
