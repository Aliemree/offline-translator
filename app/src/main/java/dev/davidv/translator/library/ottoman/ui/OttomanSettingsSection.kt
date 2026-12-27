package dev.davidv.translator.library.ottoman.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.davidv.translator.DownloadId
import dev.davidv.translator.DownloadRequest
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ottoman.LexiconState
import dev.davidv.translator.library.ottoman.OtaLayer
import dev.davidv.translator.library.ottoman.OttomanLexiconPack
import dev.davidv.translator.library.ottoman.OttomanPacks
import dev.davidv.translator.library.ottoman.OttomanPreferences
import dev.davidv.translator.ui.components.AppCard
import dev.davidv.translator.ui.screens.formatMegabytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * Settings > Ottoman Turkish: the layer a book opens in, the layer narration reads (present-day
 * or Latin-letter; the Turkish voice cannot read Arabic script), the size of
 * Arabic-script text with a sample at that size, the Ottoman packs ([packs]) and, after a
 * confirmation, deleting every correction and the user dictionary ([onClearFixes]). Every choice
 * is saved in [prefs] at once and takes effect the next time a book is opened.
 */
@Composable
fun OttomanSettingsSection(
  prefs: OttomanPreferences,
  onClearFixes: suspend () -> Unit,
  modifier: Modifier = Modifier,
  packs: @Composable () -> Unit = {},
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var defaultLayer by remember { mutableStateOf(prefs.defaultLayer) }
  var narrationLayer by remember { mutableStateOf(prefs.narrationLayer) }
  var fontScale by remember { mutableFloatStateOf(prefs.fontScale) }
  var confirming by rememberSaveable { mutableStateOf(false) }
  val done = stringResource(R.string.settings_ota_clear_done)
  Column(modifier.fillMaxWidth().testTag("settings-ottoman"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(
      stringResource(R.string.settings_ottoman),
      style = MaterialTheme.typography.headlineSmall,
      color = MaterialTheme.colorScheme.primary,
      modifier = Modifier.semantics { heading() },
    )
    Text(
      stringResource(R.string.settings_ota_next_open),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("settings-ota-next-open"),
    )
    Choice(
      title = stringResource(R.string.settings_ota_default_layer),
      options = listOf(OtaLayer.MODERN, OtaLayer.LATN, OtaLayer.ORIG),
      selected = defaultLayer,
      tag = "settings-ota-default",
    ) {
      defaultLayer = it
      prefs.defaultLayer = it
    }
    Choice(
      title = stringResource(R.string.settings_ota_narration_layer),
      options = listOf(OtaLayer.MODERN, OtaLayer.LATN),
      selected = narrationLayer,
      tag = "settings-ota-narration",
    ) {
      narrationLayer = it
      prefs.narrationLayer = it
    }
    val percent = (fontScale * 100).roundToInt()
    val sizeName = stringResource(R.string.settings_ota_font_size)
    val sizeValue = stringResource(R.string.settings_ota_font_size_value, percent)
    Text("$sizeName: $sizeValue", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    Slider(
      value = fontScale,
      onValueChange = { fontScale = OttomanPreferences.clampScale(it) },
      onValueChangeFinished = { prefs.fontScale = fontScale },
      valueRange = OttomanPreferences.MIN_FONT_SCALE..OttomanPreferences.MAX_FONT_SCALE,
      // Steps of 5 % from 100 % to 160 %; the default 115 % is one of them.
      steps = 11,
      modifier =
        Modifier.fillMaxWidth().testTag("settings-ota-font-size").semantics {
          contentDescription = sizeName
          stateDescription = sizeValue
        },
    )
    val body = MaterialTheme.typography.bodyLarge
    val size = body.fontSize * fontScale
    Text(
      stringResource(R.string.ota_font_sample),
      style =
        body.copy(
          fontSize = size,
          lineHeight = size * 1.6f,
          textDirection = TextDirection.Rtl,
          localeList = LocaleList("ar"),
        ),
      modifier = Modifier.fillMaxWidth().testTag("settings-ota-font-sample"),
    )
    packs()
    OutlinedButton(
      onClick = { confirming = true },
      modifier = Modifier.heightIn(min = 48.dp).testTag("settings-ota-clear"),
    ) {
      Text(stringResource(R.string.settings_ota_clear))
    }
  }
  if (confirming) {
    AlertDialog(
      onDismissRequest = { confirming = false },
      title = { Text(stringResource(R.string.settings_ota_clear)) },
      text = { Text(stringResource(R.string.settings_ota_clear_confirm)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirming = false
            scope.launch {
              onClearFixes()
              // The clearing may resume off the main thread; a toast needs a looper.
              withContext(Dispatchers.Main) { Toast.makeText(context, done, Toast.LENGTH_SHORT).show() }
            }
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("settings-ota-clear-confirm"),
        ) {
          Text(stringResource(R.string.settings_ota_clear_action))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirming = false }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
}

/** A titled group of radio rows, one per layer, each at least 48 dp high. */
@Composable
private fun Choice(
  title: String,
  options: List<OtaLayer>,
  selected: OtaLayer,
  tag: String,
  onSelect: (OtaLayer) -> Unit,
) {
  Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
  Column(Modifier.selectableGroup()) {
    for (layer in options) {
      Row(
        Modifier
          .fillMaxWidth()
          .heightIn(min = 48.dp)
          .selectable(selected = layer == selected, onClick = { onSelect(layer) }, role = Role.RadioButton)
          .testTag("$tag-${layer.name}"),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        RadioButton(selected = layer == selected, onClick = null)
        Text(otaLayerLabel(layer), modifier = Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
      }
    }
  }
}

/**
 * The Ottoman packs as Settings lists them: the dictionary (the language manager's row: size,
 * state, download or delete, sources and licence) with its data version when installed, the
 * printed-page recognizer (size, source, licence; download after a confirmation while it is
 * published and not installed, with progress and Cancel; delete after a confirmation). Rika
 * handwriting has no recognizer to install, so it has no row; the scanner says so where Ottoman
 * handwriting is chosen.
 */
@Composable
fun OttomanSettingsPacks(modifier: Modifier = Modifier) {
  val app = LocalContext.current.applicationContext as? TranslatorApplication ?: return
  val scope = rememberCoroutineScope()
  var version by remember { mutableStateOf<String?>(null) }
  var lexiconState by remember { mutableStateOf<LexiconState?>(null) }
  var recognizerInstalled by remember { mutableStateOf(false) }
  var confirmRecognizer by rememberSaveable { mutableStateOf(false) }
  var confirmDownload by rememberSaveable { mutableStateOf(false) }
  val downloads by app.downloadManager.state.collectAsState()
  val status = downloads[DownloadId.OttomanRecognizer]
  val krakenManifest = File(OttomanPacks.packDir(app.filesDir, OttomanPacks.KRAKEN_PACK_ID), OttomanPacks.PACK_MANIFEST)
  // Checked again whenever a download of the pack starts or ends.
  LaunchedEffect(status) { recognizerInstalled = withContext(Dispatchers.IO) { krakenManifest.isFile } }
  val size = formatMegabytes(OttomanPacks.KRAKEN_SIZE_BYTES)
  // The pack row has checked the files; the version comes from the manifest only, not from the
  // engine (opening Settings must not load the dictionary), and is read again after an install or
  // a delete.
  LaunchedEffect(lexiconState) {
    version =
      if (lexiconState == LexiconState.INSTALLED) {
        withContext(Dispatchers.IO) { OttomanPacks.lexiconDir(app.filesDir)?.let(OttomanLexiconPack::dataVersion) }
      } else {
        null
      }
  }
  Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Text(stringResource(R.string.settings_ota_packs), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
    OttomanLexiconPackSection(onState = { lexiconState = it })
    version?.let { Text(stringResource(R.string.settings_ota_pack_version, it), style = MaterialTheme.typography.bodyMedium) }
    PackRow(
      title = stringResource(R.string.settings_ota_pack_recognizer),
      body = stringResource(R.string.settings_ota_pack_recognizer_body, size),
      state =
        when {
          recognizerInstalled -> stringResource(R.string.settings_ota_pack_installed)
          status is DownloadStatus.Running -> stringResource(R.string.settings_ota_pack_progress, (status.fraction * 100).toInt(), size)
          status == DownloadStatus.Queued -> stringResource(R.string.settings_ota_pack_progress, 0, size)
          else -> stringResource(R.string.settings_ota_pack_not_installed)
        },
      tag = "settings-ota-recognizer",
      onDelete = if (recognizerInstalled) ({ confirmRecognizer = true }) else null,
      status = if (recognizerInstalled) null else status,
      onDownload = if (!recognizerInstalled && OttomanPacks.krakenReleased()) ({ confirmDownload = true }) else null,
      onCancel = { app.downloadManager.cancel(DownloadId.OttomanRecognizer) },
    )
  }
  if (confirmDownload) {
    AlertDialog(
      onDismissRequest = { confirmDownload = false },
      title = { Text(stringResource(R.string.settings_ota_pack_download_confirm)) },
      text = { Text(stringResource(R.string.home_download_confirm_body, size)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmDownload = false
            app.downloadManager.enqueue(DownloadRequest.OttomanRecognizer)
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("settings-ota-recognizer-download-confirm"),
        ) {
          Text(stringResource(R.string.home_download_confirm))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmDownload = false }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
  if (confirmRecognizer) {
    AlertDialog(
      onDismissRequest = { confirmRecognizer = false },
      title = { Text(stringResource(R.string.settings_ota_pack_recognizer)) },
      text = { Text(stringResource(R.string.settings_ota_pack_delete_confirm)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirmRecognizer = false
            scope.launch {
              withContext(Dispatchers.IO) { OttomanPacks.deleteKraken(app.filesDir) }
              recognizerInstalled = withContext(Dispatchers.IO) { krakenManifest.isFile }
            }
          },
          modifier = Modifier.heightIn(min = 48.dp).testTag("settings-ota-recognizer-delete-confirm"),
        ) {
          Text(stringResource(R.string.settings_ota_pack_delete))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmRecognizer = false }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }
}

/**
 * One pack: [title], [body], [state] and one action at a time. Delete when [onDelete] is set;
 * otherwise Cancel while [status] is running or queued, Try again after a failure (whose reason is
 * shown) and Download, each only when [onDownload] is set.
 */
@Composable
private fun PackRow(
  title: String,
  body: String,
  state: String,
  tag: String,
  onDelete: (() -> Unit)?,
  status: DownloadStatus? = null,
  onDownload: (() -> Unit)? = null,
  onCancel: () -> Unit = {},
) {
  val running = status is DownloadStatus.Running || status == DownloadStatus.Queued
  Column(Modifier.fillMaxWidth().testTag(tag), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(state, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("$tag-state"))
    if (running) {
      val fraction = (status as? DownloadStatus.Running)?.fraction ?: 0f
      LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    }
    if (status is DownloadStatus.Failed) {
      Text(
        if (status.secureConnection) stringResource(R.string.scan_pack_failed_secure) else status.reason,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag("$tag-error"),
      )
    }
    when {
      onDelete != null ->
        OutlinedButton(onClick = onDelete, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-delete")) {
          Text(stringResource(R.string.settings_ota_pack_delete))
        }
      running ->
        OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-cancel")) {
          Text(stringResource(R.string.common_cancel))
        }
      onDownload != null ->
        Button(onClick = onDownload, modifier = Modifier.heightIn(min = 48.dp).testTag("$tag-download")) {
          Text(stringResource(if (status is DownloadStatus.Failed) R.string.wordlist_retry else R.string.a11y_download))
        }
    }
  }
}

/** [OttomanSettingsSection] in a Settings card, bound to the app's preferences, corrections and packs. */
@Composable
fun OttomanSettingsCard(modifier: Modifier = Modifier) {
  val app = LocalContext.current.applicationContext as? TranslatorApplication ?: return
  val prefs = remember { OttomanPreferences.of(app) }
  AppCard(modifier = modifier.fillMaxWidth()) {
    OttomanSettingsSection(
      prefs = prefs,
      onClearFixes = { withContext(Dispatchers.IO) { app.ottomanFixes.clearAll() } },
      modifier = Modifier.padding(16.dp),
      packs = { OttomanSettingsPacks() },
    )
  }
}
