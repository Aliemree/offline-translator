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

import android.app.role.RoleManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.davidv.translator.AdvancedComponents
import dev.davidv.translator.AppSettings
import dev.davidv.translator.BackgroundMode
import dev.davidv.translator.BuildConfig
import dev.davidv.translator.CatalogRepository
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.FilePathManager
import dev.davidv.translator.HttpServerBindMode
import dev.davidv.translator.InferenceThreads
import dev.davidv.translator.Language
import dev.davidv.translator.LanguageCatalog
import dev.davidv.translator.PermissionHelper
import dev.davidv.translator.R
import dev.davidv.translator.ReadonlyModalOutputAlignment
import dev.davidv.translator.ReadonlyPopupSize
import dev.davidv.translator.Script
import dev.davidv.translator.StoredSource
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.accessibilityOverlay.isAccessibilityServiceOffered
import dev.davidv.translator.accessibilityOverlay.setAccessibilityServiceOffered
import dev.davidv.translator.inFlightProgress
import dev.davidv.translator.labelRes
import dev.davidv.translator.languageNameComparator
import dev.davidv.translator.library.narration.NarrationExitChoice
import dev.davidv.translator.library.narration.NarrationPreferences
import dev.davidv.translator.library.narration.ui.VoiceSettingsRoute
import dev.davidv.translator.library.scan.lexicon.UserLexicon
import dev.davidv.translator.localizedName
import dev.davidv.translator.singleScript
import dev.davidv.translator.ui.components.AppCard
import dev.davidv.translator.ui.theme.LocalAppSurfaces
import dev.davidv.translator.ui.theme.TranslatorTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.bindings.CatalogException
import uniffi.bindings.CpuCores
import uniffi.bindings.InferenceCpuProbe
import kotlin.math.roundToInt

private sealed interface CpuProbeState {
  data object NotRun : CpuProbeState

  data object Running : CpuProbeState

  data class Done(
    val probe: InferenceCpuProbe,
  ) : CpuProbeState

  data class Failed(
    val reason: String,
  ) : CpuProbeState
}

// Measured on demand rather than on opening settings: it saturates the
// performance cores for a fraction of a second.
@Composable
private fun CpuProbeRow(
  catalog: LanguageCatalog,
  inferenceThreads: InferenceThreads,
) {
  var state by remember(inferenceThreads) { mutableStateOf<CpuProbeState>(CpuProbeState.NotRun) }
  val scope = rememberCoroutineScope()
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(
      text =
        when (val current = state) {
          CpuProbeState.NotRun -> stringResource(R.string.settings_cpu_probe)
          CpuProbeState.Running -> stringResource(R.string.settings_cpu_probe_running)
          is CpuProbeState.Failed -> stringResource(R.string.settings_cpu_probe_failed, current.reason)
          is CpuProbeState.Done ->
            when (val probe = current.probe) {
              is InferenceCpuProbe.Measured ->
                stringResource(R.string.settings_cpu_probe_result, probe.gigaMacsPerSecond.roundToInt())
              InferenceCpuProbe.NoDotProduct -> stringResource(R.string.settings_cpu_probe_no_dot_product)
              InferenceCpuProbe.OtherArchitecture -> stringResource(R.string.settings_cpu_probe_other_architecture)
            }
        },
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.weight(1f).padding(end = 8.dp),
    )
    TextButton(
      enabled = state != CpuProbeState.Running,
      onClick = {
        state = CpuProbeState.Running
        scope.launch {
          state =
            try {
              CpuProbeState.Done(withContext(Dispatchers.Default) { catalog.probeInferenceCpu() })
            } catch (e: CatalogException) {
              CpuProbeState.Failed(e.message ?: e.toString())
            }
        }
      },
    ) {
      Text(stringResource(R.string.settings_cpu_probe_run))
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InferenceThreadsSetting(
  settings: AppSettings,
  catalog: LanguageCatalog,
  onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
) {
  val cpuCores = remember(catalog) { catalog.cpuCores() }
  var inferenceThreadsExpanded by remember { mutableStateOf(false) }
  val inferenceThreadOptions =
    listOf(InferenceThreads.Auto) + (1..cpuCores.total.toInt()).map { InferenceThreads.Fixed(it) }

  Text(
    text = stringResource(R.string.settings_inference_threads),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurface,
  )

  ExposedDropdownMenuBox(
    expanded = inferenceThreadsExpanded,
    onExpandedChange = { inferenceThreadsExpanded = it },
    modifier = Modifier.fillMaxWidth(),
  ) {
    OutlinedTextField(
      value = inferenceThreadsLabel(settings.inferenceThreads, cpuCores),
      onValueChange = {},
      readOnly = true,
      trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = inferenceThreadsExpanded) },
      modifier =
        Modifier
          .menuAnchor(MenuAnchorType.PrimaryNotEditable)
          .fillMaxWidth()
          .testTag("export-options:settings_inference_threads"),
      colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
    )
    ExposedDropdownMenu(
      expanded = inferenceThreadsExpanded,
      onDismissRequest = { inferenceThreadsExpanded = false },
    ) {
      inferenceThreadOptions.forEach { option ->
        DropdownMenuItem(
          text = { Text(inferenceThreadsLabel(option, cpuCores)) },
          onClick = {
            onSettingsChange { it.copy(inferenceThreads = option) }
            inferenceThreadsExpanded = false
          },
        )
      }
    }
  }

  CpuProbeRow(catalog = catalog, inferenceThreads = settings.inferenceThreads)
}

@Composable
private fun inferenceThreadsLabel(
  threads: InferenceThreads,
  cpuCores: CpuCores,
): String =
  when (threads) {
    InferenceThreads.Auto ->
      stringResource(R.string.settings_inference_threads_auto, cpuCores.performance.toInt(), cpuCores.total.toInt())
    is InferenceThreads.Fixed -> threads.threads.toString()
  }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageDropdown(
  label: String,
  selectedName: String?,
  availableLanguages: List<Language>,
  onLanguageSelected: (Language) -> Unit,
  onAutoSelected: (() -> Unit)? = null,
) {
  var expanded by remember { mutableStateOf(false) }
  val languagesByDisplayName =
    remember(availableLanguages) {
      availableLanguages.sortedWith(compareBy(languageNameComparator()) { it.localizedName() })
    }

  Text(
    text = label,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurface,
  )

  ExposedDropdownMenuBox(
    expanded = expanded,
    onExpandedChange = { expanded = it },
    modifier = Modifier.fillMaxWidth(),
  ) {
    OutlinedTextField(
      value = selectedName ?: stringResource(R.string.settings_no_languages_available),
      onValueChange = {},
      readOnly = true,
      trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
      modifier =
        Modifier
          .menuAnchor(MenuAnchorType.PrimaryNotEditable)
          .fillMaxWidth(),
      colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
    )
    ExposedDropdownMenu(
      expanded = expanded,
      onDismissRequest = { expanded = false },
    ) {
      if (onAutoSelected != null) {
        DropdownMenuItem(
          text = { Text(stringResource(R.string.langsel_auto)) },
          onClick = {
            onAutoSelected()
            expanded = false
          },
        )
      }
      languagesByDisplayName.forEach { language ->
        DropdownMenuItem(
          text = { Text(language.localizedName()) },
          onClick = {
            onLanguageSelected(language)
            expanded = false
          },
        )
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HttpServerOptions(
  settings: AppSettings,
  onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
) {
  Column(
    modifier = Modifier.fillMaxWidth().testTag("export-section:HttpServer"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    // Commit the port after a pause so per-keystroke edits don't rebind the
    // running server (and briefly try to bind partial numbers like "5").
    var portText by remember(settings.httpServerPort) { mutableStateOf(settings.httpServerPort.toString()) }
    LaunchedEffect(portText) {
      delay(500)
      portText.toIntOrNull()?.takeIf { it in 1..65535 }?.let { port ->
        if (port != settings.httpServerPort) onSettingsChange { it.copy(httpServerPort = port) }
      }
    }

    Text(
      text = stringResource(R.string.settings_http_server_port),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
    OutlinedTextField(
      value = portText,
      onValueChange = { input -> portText = input.filter { it.isDigit() }.take(5) },
      modifier = Modifier.fillMaxWidth(),
      singleLine = true,
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    )

    Text(
      text = stringResource(R.string.settings_http_server_bind),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
    )
    var bindExpanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
      expanded = bindExpanded,
      onExpandedChange = { bindExpanded = it },
      modifier = Modifier.fillMaxWidth(),
    ) {
      OutlinedTextField(
        value = stringResource(settings.httpServerBindMode.labelRes),
        onValueChange = {},
        readOnly = true,
        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = bindExpanded) },
        modifier =
          Modifier
            .menuAnchor(MenuAnchorType.PrimaryNotEditable)
            .fillMaxWidth(),
        colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
      )
      ExposedDropdownMenu(
        expanded = bindExpanded,
        onDismissRequest = { bindExpanded = false },
      ) {
        HttpServerBindMode.entries.forEach { mode ->
          DropdownMenuItem(
            text = { Text(stringResource(mode.labelRes)) },
            onClick = {
              onSettingsChange { it.copy(httpServerBindMode = mode) }
              bindExpanded = false
            },
          )
        }
      }
    }
  }
}

const val SETTINGS_ADVANCED_HEADER_TAG = "settings-advanced-header"
const val SETTINGS_UPSTREAM_EXTRAS_TAG = "settings-upstream-extras"
const val SETTINGS_SCREEN_TILE_SWITCH_TAG = "settings-screen-tile-switch"
const val SETTINGS_ASSISTANT_SWITCH_TAG = "settings-assistant-switch"
const val SETTINGS_ASSISTANT_ROLE_NOTE_TAG = "settings-assistant-role-note"
const val SETTINGS_BROWSER_SWITCH_TAG = "settings-browser-switch"
const val SETTINGS_HTTP_SERVER_SWITCH_TAG = "settings-http-server-switch"

/**
 * A setting that turns on or off. The whole row is one switch target of at least 56 dp, so a tap
 * on the label works as well as a tap on the switch, and TalkBack reads label, description and
 * state as one item.
 */
@Composable
private fun SwitchRow(
  title: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
  description: String? = null,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 56.dp)
        .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
      Text(text = title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
      if (description != null) {
        Text(text = description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    Switch(checked = checked, onCheckedChange = null)
  }
}

@Composable
private fun ExtrasGroupTitle(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.titleMedium,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 12.dp).semantics { heading() },
  )
}

/**
 * Tools inherited from the upstream translator: the web translator and open-link handler, screen
 * translation (tile, floating button, assistant) and the HTTP API server. Each is off on a new
 * install; the switches drive [dev.davidv.translator.AdvancedComponents] through the app effects.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpstreamExtras(
  settings: AppSettings,
  catalog: LanguageCatalog,
  adblockDownload: DownloadStatus?,
  adblockInstalled: Boolean,
  accessibilityServiceOffered: Boolean,
  onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
  onDownloadAdblockSupport: () -> Unit,
  onCancelAdblockDownload: () -> Unit,
  onDeleteAdblockSupport: () -> Unit,
  onRequestAssistantRole: () -> Unit,
) {
  val context = LocalContext.current
  Column(
    modifier = Modifier.fillMaxWidth().testTag(SETTINGS_UPSTREAM_EXTRAS_TAG),
    verticalArrangement = Arrangement.spacedBy(4.dp),
  ) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
    Text(
      text = stringResource(R.string.settings_advanced_note),
      style = MaterialTheme.typography.bodyLarge,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    ExtrasGroupTitle(stringResource(R.string.settings_web_translator))
    SwitchRow(
      title = stringResource(R.string.settings_register_browser),
      description = stringResource(R.string.settings_register_browser_desc),
      checked = settings.registerAsBrowser,
      onCheckedChange = { checked -> onSettingsChange { it.copy(registerAsBrowser = checked) } },
      modifier = Modifier.testTag(SETTINGS_BROWSER_SWITCH_TAG),
    )
    WebTranslatorAssetRow(
      label = stringResource(R.string.settings_adblock_support),
      secondaryLabel = formatSize(catalog.supportSizeBytesByKind("adblock")),
      installed = adblockInstalled,
      downloadStatus = adblockDownload,
      onDownload = onDownloadAdblockSupport,
      onDelete = onDeleteAdblockSupport,
      onCancel = onCancelAdblockDownload,
    )
    SwitchRow(
      title = stringResource(R.string.settings_clear_browsing),
      description = stringResource(R.string.settings_clear_browsing_desc),
      checked = settings.clearWebTranslatorDataOnClose,
      onCheckedChange = { enabled -> onSettingsChange { it.copy(clearWebTranslatorDataOnClose = enabled) } },
    )

    ExtrasGroupTitle(stringResource(R.string.settings_screen_translation))
    Text(
      text = stringResource(R.string.settings_screen_translation_desc),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SwitchRow(
      title = stringResource(R.string.settings_screen_tile),
      description = stringResource(R.string.settings_screen_tile_desc),
      checked = settings.liveScreenTileEnabled,
      onCheckedChange = { checked -> onSettingsChange { it.copy(liveScreenTileEnabled = checked) } },
      modifier = Modifier.testTag(SETTINGS_SCREEN_TILE_SWITCH_TAG),
    )
    if (accessibilityServiceOffered) {
      Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.settings_floating_button),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.settings_floating_button_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(
          onClick = {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
          },
          modifier = Modifier.heightIn(min = 48.dp),
        ) {
          Text(stringResource(R.string.common_manage))
        }
      }
    }
    SwitchRow(
      title = stringResource(R.string.settings_assistant_enable),
      description = stringResource(R.string.settings_assistant_enable_desc),
      checked = settings.assistantEnabled,
      onCheckedChange = { checked -> onSettingsChange { it.copy(assistantEnabled = checked) } },
      modifier = Modifier.testTag(SETTINGS_ASSISTANT_SWITCH_TAG),
    )
    // Turning the switch off removes the assistant components. Android may then move the role on
    // by itself a moment later, or keep it with the app until another assistant is chosen, in which
    // case a long press on Home does nothing. The note points to the only way out, the system's
    // assistant setting; the role is re-read for a few seconds after the switch changes so the note
    // never stays up after Android has already moved the role.
    var assistantRoleHeld by remember { mutableStateOf(assistantRoleHeldByApp(context)) }
    LaunchedEffect(settings.assistantEnabled) {
      repeat(ASSISTANT_ROLE_RECHECKS) {
        assistantRoleHeld = assistantRoleHeldByApp(context)
        delay(ASSISTANT_ROLE_RECHECK_MS)
      }
      assistantRoleHeld = assistantRoleHeldByApp(context)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
      val observer =
        LifecycleEventObserver { _, event ->
          if (event == Lifecycle.Event.ON_RESUME) assistantRoleHeld = assistantRoleHeldByApp(context)
        }
      lifecycleOwner.lifecycle.addObserver(observer)
      onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    if (!settings.assistantEnabled && assistantRoleHeld) {
      Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag(SETTINGS_ASSISTANT_ROLE_NOTE_TAG),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = stringResource(R.string.settings_assistant_role_still_held),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { openAssistantSettings(context) }, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_manage))
        }
      }
    }
    // The shortcut and its action only matter once the assistant components exist.
    if (settings.assistantEnabled) {
      Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.settings_shortcut),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
          )
          Text(
            text = stringResource(R.string.settings_shortcut_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(onClick = onRequestAssistantRole, modifier = Modifier.heightIn(min = 48.dp)) {
          Text(stringResource(R.string.common_manage))
        }
      }

      var assistantActionExpanded by remember { mutableStateOf(false) }
      Text(
        text = stringResource(R.string.settings_on_shortcut),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
      ExposedDropdownMenuBox(
        expanded = assistantActionExpanded,
        onExpandedChange = { assistantActionExpanded = it },
        modifier = Modifier.fillMaxWidth(),
      ) {
        OutlinedTextField(
          value = stringResource(settings.assistantAction.labelRes),
          onValueChange = {},
          readOnly = true,
          trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = assistantActionExpanded) },
          modifier =
            Modifier
              .menuAnchor(MenuAnchorType.PrimaryNotEditable)
              .fillMaxWidth(),
          colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
        )
        ExposedDropdownMenu(
          expanded = assistantActionExpanded,
          onDismissRequest = { assistantActionExpanded = false },
        ) {
          dev.davidv.translator.AssistantAction.entries.forEach { action ->
            DropdownMenuItem(
              text = { Text(stringResource(action.labelRes)) },
              onClick = {
                onSettingsChange { it.copy(assistantAction = action) }
                assistantActionExpanded = false
              },
            )
          }
        }
      }
    }

    ExtrasGroupTitle(stringResource(R.string.settings_http_server_title))
    SwitchRow(
      title = stringResource(R.string.settings_http_server),
      description = stringResource(R.string.settings_http_server_desc),
      checked = settings.httpServerEnabled,
      onCheckedChange = { checked -> onSettingsChange { it.copy(httpServerEnabled = checked) } },
      modifier = Modifier.testTag(SETTINGS_HTTP_SERVER_SWITCH_TAG),
    )
    if (settings.httpServerEnabled) {
      HttpServerOptions(settings = settings, onSettingsChange = onSettingsChange)
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
  settings: AppSettings,
  sourceLanguages: List<Language>,
  targetLanguages: List<Language>,
  catalog: LanguageCatalog,
  adblockDownload: DownloadStatus?,
  adblockInstalled: Boolean,
  onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
  onDefaultTargetLanguageSelected: (Language) -> Unit,
  onManageLanguages: () -> Unit,
  onDownloadAdblockSupport: () -> Unit,
  onCancelAdblockDownload: () -> Unit,
  onDeleteAdblockSupport: () -> Unit,
  onHowToUse: () -> Unit,
  onLicenses: () -> Unit = {},
) {
  val context = LocalContext.current
  var showPermissionDialog by remember { mutableStateOf(false) }
  var showNarrationSettings by rememberSaveable { mutableStateOf(false) }
  val accessibilityServiceShipped = BuildConfig.HAS_ACCESSIBILITY_SERVICE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
  var accessibilityServiceOffered by remember { mutableStateOf(accessibilityServiceShipped && isAccessibilityServiceOffered(context)) }

  val permissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissions ->
      val allGranted = permissions.values.all { it }
      if (allGranted) {
        onSettingsChange { it.copy(useExternalStorage = true) }
      } else {
        onSettingsChange { it.copy(useExternalStorage = false) }
      }
    }

  val manageStorageLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.StartActivityForResult(),
    ) { _ ->
      val gotPerms = PermissionHelper.hasExternalStoragePermission(context)
      onSettingsChange { it.copy(useExternalStorage = gotPerms) }
    }

  val assistantRoleLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.StartActivityForResult(),
    ) { _ -> }

  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
      if (granted) {
        onSettingsChange { it.copy(tapToTranslateEnabled = true) }
      }
    }
  Scaffold(
    containerColor = LocalAppSurfaces.current.screen,
    topBar = {
      TopAppBar(
        title = { Text(stringResource(R.string.settings_title)) },
      )
    },
  ) { paddingValues ->
    Column(
      modifier =
        Modifier
          .fillMaxSize()
          .padding(paddingValues)
          .padding(16.dp)
          .verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      // Languages Section
      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:Languages"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_languages),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
          )

          // Manage Languages Button
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.settings_language_packs),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.weight(1f).padding(end = 8.dp),
            )

            TextButton(
              onClick = onManageLanguages,
            ) {
              Text(stringResource(R.string.common_manage))
            }
          }
        }
      }

      // General Settings Section
      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:General"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_general),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
          )

          LanguageDropdown(
            label = stringResource(R.string.settings_default_from),
            selectedName =
              when (val source = settings.defaultSource) {
                StoredSource.Auto -> stringResource(R.string.langsel_auto)
                is StoredSource.Fixed -> catalog.languageByCode(source.code)?.localizedName()
              },
            availableLanguages = sourceLanguages,
            onLanguageSelected = { language ->
              onSettingsChange { it.copy(defaultSource = StoredSource.Fixed(language.code)) }
            },
            onAutoSelected = { onSettingsChange { it.copy(defaultSource = StoredSource.Auto) } }.takeUnless { settings.disableCLD },
          )

          LanguageDropdown(
            label = stringResource(R.string.settings_default_to),
            selectedName = catalog.languageByCode(settings.defaultTargetLanguageCode)?.localizedName(),
            availableLanguages = targetLanguages,
            onLanguageSelected = { language ->
              onDefaultTargetLanguageSelected(language)
            },
          )

          Text(
            text = stringResource(R.string.settings_font_size),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          var showExampleText by remember { mutableStateOf(false) }

          val fontSizeLabel = stringResource(R.string.settings_font_size)
          Slider(
            value = settings.fontFactor,
            onValueChange = { value ->
              onSettingsChange { it.copy(fontFactor = value) }
              showExampleText = true
            },
            valueRange = 1.0f..3.0f,
            steps = 3,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = fontSizeLabel },
          )

          LaunchedEffect(settings.fontFactor) {
            if (showExampleText) {
              delay(1500)
              showExampleText = false
            }
          }

          if (showExampleText) {
            Text(
              text = stringResource(R.string.settings_font_sample),
              style =
                MaterialTheme.typography.bodyLarge.copy(
                  fontSize = (MaterialTheme.typography.bodyLarge.fontSize * settings.fontFactor),
                  lineHeight = (MaterialTheme.typography.bodyLarge.lineHeight * settings.fontFactor),
                ),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 1,
              overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
          }

          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                  value = settings.tapToTranslateEnabled,
                  role = Role.Switch,
                  onValueChange = { checked ->
                    if (checked) {
                      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        androidx.core.content.ContextCompat.checkSelfPermission(
                          context,
                          android.Manifest.permission.POST_NOTIFICATIONS,
                        ) != android.content.pm.PackageManager.PERMISSION_GRANTED
                      ) {
                        notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                      } else {
                        onSettingsChange { it.copy(tapToTranslateEnabled = true) }
                      }
                    } else {
                      onSettingsChange { it.copy(tapToTranslateEnabled = false) }
                    }
                  },
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.settings_tap_notification),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
              Text(
                text = stringResource(R.string.settings_tap_notification_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }

            Switch(
              checked = settings.tapToTranslateEnabled,
              onCheckedChange = null,
            )
          }
        }
      }

      // Text to Speech Section
      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:Text to speech"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_tts_section),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
          )

          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                  value = settings.ttsReadUrlsAndHashtags,
                  role = Role.Switch,
                  onValueChange = { enabled ->
                    onSettingsChange { it.copy(ttsReadUrlsAndHashtags = enabled) }
                  },
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.settings_tts_read_urls_hashtags),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Switch(
              checked = settings.ttsReadUrlsAndHashtags,
              onCheckedChange = null,
            )
          }

          // Book narration voice and speed for every book without a choice of its own.
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { showNarrationSettings = true }
                .testTag("settings-narration"),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = stringResource(R.string.settings_narration),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )
          }

          NarrationExitSetting()
        }
      }

      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:Popup"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_popup_settings),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
          )

          Text(
            text = stringResource(R.string.settings_popup_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                  value = settings.onlyShowOutputOnReadonlyModal,
                  role = Role.Switch,
                  onValueChange = { checked ->
                    onSettingsChange { it.copy(onlyShowOutputOnReadonlyModal = checked) }
                  },
                ),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.settings_hide_input),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
              )
            }

            Switch(
              checked = settings.onlyShowOutputOnReadonlyModal,
              onCheckedChange = null,
            )
          }

          var readonlyModalAlignmentExpanded by remember { mutableStateOf(false) }

          Text(
            text = stringResource(R.string.settings_popup_position),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          ExposedDropdownMenuBox(
            expanded = readonlyModalAlignmentExpanded,
            onExpandedChange = { readonlyModalAlignmentExpanded = it },
            modifier = Modifier.fillMaxWidth(),
          ) {
            OutlinedTextField(
              value = stringResource(settings.readonlyModalOutputAlignment.labelRes),
              onValueChange = {},
              readOnly = true,
              trailingIcon = {
                ExposedDropdownMenuDefaults.TrailingIcon(expanded = readonlyModalAlignmentExpanded)
              },
              modifier =
                Modifier
                  .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                  .fillMaxWidth()
                  .testTag("export-options:settings_popup_position"),
              colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            )
            ExposedDropdownMenu(
              expanded = readonlyModalAlignmentExpanded,
              onDismissRequest = { readonlyModalAlignmentExpanded = false },
            ) {
              ReadonlyModalOutputAlignment.entries.forEach { alignment ->
                DropdownMenuItem(
                  text = { Text(stringResource(alignment.labelRes)) },
                  onClick = {
                    onSettingsChange { it.copy(readonlyModalOutputAlignment = alignment) }
                    readonlyModalAlignmentExpanded = false
                  },
                )
              }
            }
          }

          val popupSizeLabel =
            when (val size = settings.readonlyPopupSize) {
              is ReadonlyPopupSize.Fraction -> stringResource(R.string.settings_popup_size, (size.heightFactor * 100).roundToInt())
              ReadonlyPopupSize.Expanded -> stringResource(R.string.settings_popup_size_expanded)
            }
          Text(
            text = popupSizeLabel,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          Slider(
            value = settings.readonlyPopupSize.sliderPosition,
            onValueChange = { value ->
              val size = checkNotNull(ReadonlyPopupSize.fromSliderPosition(value)) { "slider produced $value" }
              onSettingsChange { it.copy(readonlyPopupSize = size) }
            },
            valueRange = ReadonlyPopupSize.SLIDER_RANGE,
            steps = ReadonlyPopupSize.SLIDER_STEPS,
            // The label above is a separate text; the slider carries it so a screen reader names it.
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = popupSizeLabel },
          )
        }
      }

      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:Images"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            text = stringResource(R.string.settings_ocr),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.primary,
          )

          // Background Mode
          var backgroundModeExpanded by remember { mutableStateOf(false) }

          Text(
            text = stringResource(R.string.settings_background_mode),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          ExposedDropdownMenuBox(
            expanded = backgroundModeExpanded,
            onExpandedChange = { backgroundModeExpanded = it },
            modifier = Modifier.fillMaxWidth(),
          ) {
            OutlinedTextField(
              value = stringResource(settings.backgroundMode.labelRes),
              onValueChange = {},
              readOnly = true,
              trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = backgroundModeExpanded) },
              modifier =
                Modifier
                  .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                  .fillMaxWidth()
                  .testTag("export-options:settings_background_mode"),
              colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            )
            ExposedDropdownMenu(
              expanded = backgroundModeExpanded,
              onDismissRequest = { backgroundModeExpanded = false },
            ) {
              BackgroundMode.entries.forEach { mode ->
                DropdownMenuItem(
                  text = { Text(stringResource(mode.labelRes)) },
                  onClick = {
                    onSettingsChange { it.copy(backgroundMode = mode) }
                    backgroundModeExpanded = false
                  },
                )
              }
            }
          }

          // Min Confidence Slider
          Text(
            text = stringResource(R.string.settings_min_confidence, settings.minConfidence),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          val minConfidenceLabel = stringResource(R.string.settings_min_confidence, settings.minConfidence)
          Slider(
            value = settings.minConfidence.toFloat(),
            onValueChange = { value ->
              onSettingsChange { it.copy(minConfidence = value.toInt()) }
            },
            valueRange = 70f..100f,
            steps = 5,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = minConfidenceLabel },
          )

          // Max Image Size Slider
          Text(
            text = stringResource(R.string.settings_max_image_size, settings.maxImageSize),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
          )

          val maxImageSizeLabel = stringResource(R.string.settings_max_image_size, settings.maxImageSize)
          Slider(
            value = settings.maxImageSize.toFloat(),
            onValueChange = { value ->
              onSettingsChange { it.copy(maxImageSize = value.toInt()) }
            },
            valueRange = 1300f..2000f,
            steps = 6,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = maxImageSizeLabel },
          )
        }
      }

      // Advanced Settings Section
      var advancedExpanded by rememberSaveable { mutableStateOf(false) }
      AppCard(
        modifier = Modifier.fillMaxWidth().testTag("export-section:Advanced"),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          // Clickable header
          Row(
            modifier =
              Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) { advancedExpanded = !advancedExpanded }
                .testTag(SETTINGS_ADVANCED_HEADER_TAG),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            // The subtitle names what sits inside, so a reader looking for the web translator
            // or the screen tile knows to open this card.
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = stringResource(R.string.settings_advanced),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.primary,
              )
              Text(
                text = stringResource(R.string.settings_advanced_contents),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }

            Icon(
              painter =
                painterResource(
                  id = if (advancedExpanded) R.drawable.expandless else R.drawable.expandmore,
                ),
              contentDescription = if (advancedExpanded) stringResource(R.string.a11y_collapse) else stringResource(R.string.a11y_expand),
              tint = MaterialTheme.colorScheme.primary,
            )
          }

          // Expandable content
          if (advancedExpanded) {
            InferenceThreadsSetting(settings = settings, catalog = catalog, onSettingsChange = onSettingsChange)

            // Catalog Index URL
            Text(
              text = stringResource(R.string.settings_catalog_url),
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
            )

            OutlinedTextField(
              value = settings.catalogIndexUrl,
              onValueChange = { url ->
                onSettingsChange { it.copy(catalogIndexUrl = url) }
              },
              modifier = Modifier.fillMaxWidth(),
              singleLine = true,
            )

            // External Storage Toggle
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.useExternalStorage,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      if (checked) {
                        if (PermissionHelper.hasExternalStoragePermission(context)) {
                          onSettingsChange { it.copy(useExternalStorage = true) }
                        } else if (PermissionHelper.needsSpecialPermissionIntent()) {
                          // Android 11+ - Show dialog first, then launch Settings
                          showPermissionDialog = true
                        } else {
                          // Android 10 and below - Request runtime permissions
                          val permissions = PermissionHelper.getExternalStoragePermissions()
                          if (permissions.isNotEmpty()) {
                            permissionLauncher.launch(permissions)
                          } else {
                            onSettingsChange { it.copy(useExternalStorage = true) }
                          }
                        }
                      } else {
                        onSettingsChange { it.copy(useExternalStorage = false) }
                      }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_external_storage),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.useExternalStorage,
                onCheckedChange = null,
              )
            }

            // Disable CLD Toggle
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.disableCLD,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(disableCLD = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_disable_autodetect),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.disableCLD,
                onCheckedChange = null,
              )
            }

            if (accessibilityServiceShipped) {
              Row(
                modifier =
                  Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                      value = accessibilityServiceOffered,
                      role = Role.Switch,
                      onValueChange = { checked ->
                        setAccessibilityServiceOffered(context, checked)
                        accessibilityServiceOffered = checked
                      },
                    ),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                  Text(
                    text = stringResource(R.string.settings_offer_accessibility_service),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                  )
                  Text(
                    text = stringResource(R.string.settings_offer_accessibility_service_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                  )
                }

                Switch(
                  checked = accessibilityServiceOffered,
                  onCheckedChange = null,
                )
              }
            }

            // Experimental screen-translate entry in the input source row
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.experimentalScreenTranslate,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(experimentalScreenTranslate = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_experimental_screen_translate),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.experimentalScreenTranslate,
                onCheckedChange = null,
              )
            }

            // Multiple target languages (tabbed output)
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.multiTargetEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(multiTargetEnabled = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_multi_target),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.multiTargetEnabled,
                onCheckedChange = null,
              )
            }

            // Show Transliteration for Output Toggle
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.enableOutputTransliteration,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(enableOutputTransliteration = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_translit_output),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.enableOutputTransliteration,
                onCheckedChange = null,
              )
            }

            // Show Transliteration on Input Toggle
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.showTransliterationOnInput,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(showTransliterationOnInput = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_translit_input),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.showTransliterationOnInput,
                onCheckedChange = null,
              )
            }

            // Add Spaces for Japanese Transliteration Toggle
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.addSpacesForJapaneseTransliteration,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(addSpacesForJapaneseTransliteration = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_translit_japanese_spaces),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )

              Switch(
                checked = settings.addSpacesForJapaneseTransliteration,
                onCheckedChange = null,
              )
            }

            // Translate images embedded in PDFs
            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.translatePdfImages,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(translatePdfImages = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_translate_pdf_images),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )
              Switch(
                checked = settings.translatePdfImages,
                onCheckedChange = null,
              )
            }

            Row(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .toggleable(
                    value = settings.liveCameraOverlayEnabled,
                    role = Role.Switch,
                    onValueChange = { checked ->
                      onSettingsChange { it.copy(liveCameraOverlayEnabled = checked) }
                    },
                  ),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically,
            ) {
              Text(
                text = stringResource(R.string.settings_camera_live_default),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
              )
              Switch(
                checked = settings.liveCameraOverlayEnabled,
                onCheckedChange = null,
              )
            }

            UpstreamExtras(
              settings = settings,
              catalog = catalog,
              adblockDownload = adblockDownload,
              adblockInstalled = adblockInstalled,
              accessibilityServiceOffered = accessibilityServiceOffered,
              onSettingsChange = onSettingsChange,
              onDownloadAdblockSupport = onDownloadAdblockSupport,
              onCancelAdblockDownload = onCancelAdblockDownload,
              onDeleteAdblockSupport = onDeleteAdblockSupport,
              onRequestAssistantRole = {
                // The settings flow writes component state asynchronously; the role picker lists
                // the app only once its interaction service is enabled, so sync before asking.
                AdvancedComponents.sync(context, settings)
                val roleRequest = assistantRoleRequest(context)
                if (roleRequest != null) {
                  assistantRoleLauncher.launch(roleRequest)
                } else {
                  openAssistantSettings(context)
                }
              },
            )
          }
        }
      }

      HandwritingDataCard()

      AboutCard(
        onHowToUse = onHowToUse,
        onLicenses = onLicenses,
        onGetHelp = {
          val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
          clipboard.setPrimaryClip(ClipData.newPlainText("App logs", captureAppLogs()))
          Toast.makeText(context, context.getString(R.string.settings_logs_copied), Toast.LENGTH_SHORT).show()
          context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/DavidVentura/offline-translator/issues")),
          )
        },
        onSupport = {
          context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://liberapay.com/DavidV/")),
          )
        },
      )
    }
  }

  // Permission explanation dialog
  if (showPermissionDialog) {
    AlertDialog(
      onDismissRequest = {
        showPermissionDialog = false
      },
      title = { Text(stringResource(R.string.settings_external_storage_perm_title)) },
      text = {
        Text(stringResource(R.string.settings_external_storage_perm_body))
      },
      confirmButton = {
        TextButton(
          onClick = {
            showPermissionDialog = false
            val intent = PermissionHelper.createManageStorageIntent(context)
            manageStorageLauncher.launch(intent)
          },
        ) {
          Text(stringResource(R.string.common_ok))
        }
      },
      dismissButton = {
        TextButton(
          onClick = {
            showPermissionDialog = false
          },
        ) {
          Text(stringResource(R.string.common_cancel))
        }
      },
    )
  }

  if (showNarrationSettings) {
    VoiceSettingsRoute(bookId = null, onDismiss = { showNarrationSettings = false })
  }
}

/**
 * The handwriting dictionary and correction memory, both only in the app's database on this device:
 * "Dictionary words" lists the dictionary and removes one word at a time (a word written wrongly as
 * a correction would otherwise stay a known word), "Delete handwriting data" removes both after a
 * confirmation.
 */
@Composable
private fun HandwritingDataCard() {
  val context = LocalContext.current
  val app = context.applicationContext as? TranslatorApplication
  val scope = rememberCoroutineScope()
  var confirming by rememberSaveable { mutableStateOf(false) }
  var showingWords by rememberSaveable { mutableStateOf(false) }
  val done = stringResource(R.string.settings_clear_handwriting_data_done)
  AppCard(modifier = Modifier.fillMaxWidth().testTag("settings-handwriting-data")) {
    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(
        text = stringResource(R.string.scan_kind_handwriting),
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
      )
      Text(
        text = stringResource(R.string.settings_clear_handwriting_data_desc),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      OutlinedButton(
        onClick = { showingWords = true },
        enabled = app != null,
        modifier = Modifier.heightIn(min = 48.dp).testTag("settings-handwriting-words"),
      ) {
        Text(stringResource(R.string.settings_handwriting_words))
      }
      OutlinedButton(
        onClick = { confirming = true },
        enabled = app != null,
        modifier = Modifier.heightIn(min = 48.dp).testTag("settings-clear-handwriting-data"),
      ) {
        Text(stringResource(R.string.settings_clear_handwriting_data))
      }
    }
  }
  if (showingWords && app != null) {
    HandwritingWordsDialog(app.handwritingWords, onDismiss = { showingWords = false })
  }
  if (confirming && app != null) {
    AlertDialog(
      onDismissRequest = { confirming = false },
      title = { Text(stringResource(R.string.settings_clear_handwriting_data)) },
      text = { Text(stringResource(R.string.settings_clear_handwriting_data_confirm)) },
      confirmButton = {
        TextButton(
          onClick = {
            confirming = false
            scope.launch {
              app.clearHandwritingData()
              Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
            }
          },
          modifier = Modifier.testTag("settings-clear-handwriting-confirm"),
        ) {
          Text(stringResource(R.string.settings_clear_handwriting_data_action))
        }
      },
      dismissButton = {
        TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.common_cancel)) }
      },
    )
  }
}

/** The user's dictionary words with a remove button each; a word is removed at once. */
@Composable
private fun HandwritingWordsDialog(
  lexicon: UserLexicon,
  onDismiss: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var words by remember { mutableStateOf<List<String>?>(null) }
  LaunchedEffect(lexicon) { words = lexicon.written() }
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.settings_handwriting_words)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.settings_handwriting_words_desc), style = MaterialTheme.typography.bodyMedium)
        val list = words
        when {
          list == null -> Unit
          list.isEmpty() ->
            Text(
              stringResource(R.string.settings_handwriting_words_empty),
              style = MaterialTheme.typography.bodyLarge,
              modifier = Modifier.testTag("settings-handwriting-words-empty"),
            )
          else ->
            LazyColumn(Modifier.heightIn(max = 360.dp).testTag("settings-handwriting-words-list")) {
              items(list, key = { it }) { word ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                  Text(word, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                  IconButton(
                    onClick = {
                      scope.launch {
                        lexicon.remove(word)
                        words = lexicon.written()
                      }
                    },
                    modifier = Modifier.testTag("settings-handwriting-word-remove-$word"),
                  ) {
                    Icon(
                      painterResource(R.drawable.delete),
                      contentDescription = stringResource(R.string.settings_handwriting_word_remove, word),
                    )
                  }
                }
              }
            }
        }
      }
    },
    confirmButton = {
      TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.common_close)) }
    },
  )
}

/** What leaving a book being narrated does: ask, keep playing or stop; stored with the narration preferences. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NarrationExitSetting() {
  val context = LocalContext.current
  val prefs = remember(context) { NarrationPreferences(context) }
  var choice by remember { mutableStateOf(prefs.exitChoice) }
  var expanded by remember { mutableStateOf(false) }
  Text(
    text = stringResource(R.string.settings_narration_exit),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurface,
  )
  ExposedDropdownMenuBox(
    expanded = expanded,
    onExpandedChange = { expanded = it },
    modifier = Modifier.fillMaxWidth(),
  ) {
    OutlinedTextField(
      value = stringResource(choice.labelRes()),
      onValueChange = {},
      readOnly = true,
      trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
      modifier =
        Modifier
          .menuAnchor(MenuAnchorType.PrimaryNotEditable)
          .fillMaxWidth()
          .testTag("settings-narration-exit"),
      colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
    )
    ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
      NarrationExitChoice.entries.forEach { option ->
        DropdownMenuItem(
          text = { Text(stringResource(option.labelRes())) },
          onClick = {
            prefs.exitChoice = option
            choice = option
            expanded = false
          },
          modifier = Modifier.testTag("settings-narration-exit-${option.name}"),
        )
      }
    }
  }
}

private fun NarrationExitChoice.labelRes(): Int =
  when (this) {
    NarrationExitChoice.ASK -> R.string.settings_narration_exit_ask
    NarrationExitChoice.CONTINUE -> R.string.settings_narration_exit_continue
    NarrationExitChoice.STOP -> R.string.settings_narration_exit_stop
  }

@Composable
private fun AboutCard(
  onHowToUse: () -> Unit,
  onLicenses: () -> Unit,
  onGetHelp: () -> Unit,
  onSupport: () -> Unit,
) {
  val context = LocalContext.current
  val versionName =
    remember {
      runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
      }.getOrNull() ?: "unknown"
    }

  AppCard(
    modifier = Modifier.fillMaxWidth().testTag("export-section:About"),
  ) {
    Column(modifier = Modifier.padding(vertical = 16.dp)) {
      Text(
        text = stringResource(R.string.settings_about),
        style = MaterialTheme.typography.headlineSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
      )

      AboutNavRow(label = stringResource(R.string.howto_title), iconRes = R.drawable.question, onClick = onHowToUse)
      AboutNavRow(
        label = stringResource(R.string.licenses_title),
        iconRes = R.drawable.dictionary_book,
        onClick = onLicenses,
        modifier = Modifier.testTag(SETTINGS_LICENSES_ROW_TAG),
      )
      AboutNavRow(label = stringResource(R.string.settings_about_get_help), iconRes = R.drawable.info, onClick = onGetHelp)
      AboutNavRow(label = stringResource(R.string.settings_about_support), iconRes = R.drawable.heart, onClick = onSupport)

      Text(
        text = stringResource(R.string.settings_version, versionName),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
      )
    }
  }
}

@Composable
private fun AboutNavRow(
  label: String,
  iconRes: Int,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier =
      modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .clickable(onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      painter = painterResource(id = iconRes),
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.size(24.dp),
    )
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(start = 16.dp),
    )
  }
}

private fun captureAppLogs(): String =
  runCatching {
    val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "threadtime", "-t", "2000"))
    process.inputStream.bufferedReader().use { it.readText() }
  }.getOrElse { "Failed to read logs: ${it.message}" }

@Composable
private fun WebTranslatorAssetRow(
  label: String,
  secondaryLabel: String?,
  installed: Boolean,
  downloadStatus: DownloadStatus?,
  onDownload: () -> Unit,
  onDelete: () -> Unit,
  onCancel: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(
      modifier = Modifier.weight(1f),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      secondaryLabel?.let { size ->
        Text(
          text = size,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    SupportActionButton(
      downloadStatus = downloadStatus,
      installed = installed,
      onDownload = onDownload,
      onDelete = onDelete,
      onCancel = onCancel,
    )
  }
}

@Composable
private fun SupportActionButton(
  downloadStatus: DownloadStatus?,
  installed: Boolean,
  onDownload: () -> Unit,
  onDelete: () -> Unit,
  onCancel: () -> Unit,
) {
  val inFlightProgress = downloadStatus.inFlightProgress
  if (inFlightProgress != null) {
    Box(
      contentAlignment = Alignment.Center,
      modifier = Modifier.size(40.dp),
    ) {
      val animatedProgress by animateFloatAsState(
        targetValue = inFlightProgress,
        animationSpec = tween(durationMillis = 300),
        label = "adblock-progress",
      )
      CircularProgressIndicator(
        progress = { animatedProgress },
        modifier = Modifier.size(32.dp),
      )
      IconButton(
        onClick = onCancel,
        modifier = Modifier.size(32.dp),
      ) {
        Icon(
          painter = painterResource(id = R.drawable.cancel),
          contentDescription = stringResource(R.string.a11y_cancel_download),
        )
      }
    }
    return
  }

  IconButton(
    onClick = if (installed) onDelete else onDownload,
    modifier = Modifier.size(40.dp),
  ) {
    Icon(
      painter =
        painterResource(
          id =
            when {
              installed -> R.drawable.delete
              downloadStatus is DownloadStatus.Failed -> R.drawable.refresh
              else -> R.drawable.add
            },
        ),
      contentDescription =
        when {
          installed -> stringResource(R.string.a11y_delete)
          downloadStatus is DownloadStatus.Failed -> stringResource(R.string.a11y_retry_download)
          else -> stringResource(R.string.a11y_download)
        },
    )
  }
}

private fun formatSize(sizeBytes: Long): String {
  val units = listOf("B", "KB", "MB", "GB")
  var size = sizeBytes.toDouble()
  var unitIndex = 0
  while (size >= 1024 && unitIndex < units.lastIndex) {
    size /= 1024
    unitIndex++
  }
  return if (unitIndex == 0) {
    "${size.toLong()} ${units[unitIndex]}"
  } else {
    "%.1f %s".format(size, units[unitIndex])
  }
}

private fun assistantRoleRequest(context: Context): Intent? {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
  if (getConfiguredAssistant(context).isNullOrBlank()) return null
  val roleManager = context.getSystemService(RoleManager::class.java) ?: return null
  if (!roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) || roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)) return null
  return roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
}

/** Whether Android currently gives the assistant role to this app. */
private fun assistantRoleHeldByApp(context: Context): Boolean {
  val roleHeld =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      context.getSystemService(RoleManager::class.java)?.let { roles ->
        roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)
      }
    } else {
      null
    }
  return assistantHeldBy(context.packageName, roleHeld, getConfiguredAssistant(context))
}

/**
 * Decides who holds the assistant: the role manager's answer when it gives one (API 29+),
 * otherwise the package of the component stored in the secure "assistant" setting.
 */
internal fun assistantHeldBy(
  packageName: String,
  roleHeld: Boolean?,
  configuredAssistant: String?,
): Boolean = roleHeld ?: (configuredAssistant?.substringBefore('/') == packageName)

private fun getConfiguredAssistant(context: Context): String? =
  Settings.Secure
    .getString(context.contentResolver, ASSISTANT_SETTING)
    ?.takeIf { it.isNotBlank() }

private fun openAssistantSettings(context: Context) {
  val settingsIntents =
    listOf(
      Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
      Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
      Intent(Settings.ACTION_SETTINGS),
    )

  settingsIntents
    .firstOrNull { intent ->
      intent.resolveActivity(context.packageManager) != null
    }?.let { intent ->
      context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

private const val ASSISTANT_SETTING = "assistant"
private const val ASSISTANT_ROLE_RECHECKS = 10
private const val ASSISTANT_ROLE_RECHECK_MS = 1_000L

const val SETTINGS_LICENSES_ROW_TAG = "settings-licenses"

private fun previewLanguage(
  code: String,
  name: String,
) = Language(
  code = code,
  displayName = name,
  shortDisplayName = name,
  script = Script.LATIN,
  writingSystem = singleScript(Script.LATIN),
  dictionaryCode = code,
)

@Composable
private fun previewCatalog(context: Context): LanguageCatalog =
  remember {
    CatalogRepository.open(context, FilePathManager(context, MutableStateFlow(AppSettings()))).catalog.value
  }

@Preview(showBackground = true)
@Composable
fun SettingsScreenPreview() {
  val context = LocalContext.current
  val previewLangs =
    listOf(
      previewLanguage("en", "English"),
      previewLanguage("es", "Spanish"),
      previewLanguage("fr", "French"),
    )
  TranslatorTheme {
    SettingsScreen(
      settings = AppSettings(),
      sourceLanguages = previewLangs,
      targetLanguages = previewLangs,
      catalog = previewCatalog(context),
      adblockDownload = null,
      adblockInstalled = false,
      onSettingsChange = {},
      onDefaultTargetLanguageSelected = {},
      onManageLanguages = {},
      onDownloadAdblockSupport = {},
      onCancelAdblockDownload = {},
      onDeleteAdblockSupport = {},
      onHowToUse = {},
    )
  }
}

@Preview(
  showBackground = true,
  uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES,
)
@Composable
fun SettingsScreenDarkPreview() {
  val context = LocalContext.current
  val previewLangs =
    listOf(
      previewLanguage("en", "English"),
      previewLanguage("es", "Spanish"),
      previewLanguage("fr", "French"),
    )
  TranslatorTheme {
    SettingsScreen(
      settings = AppSettings(fontFactor = 3.0f),
      sourceLanguages = previewLangs,
      targetLanguages = previewLangs,
      catalog = previewCatalog(context),
      adblockDownload = null,
      adblockInstalled = true,
      onSettingsChange = {},
      onDefaultTargetLanguageSelected = {},
      onManageLanguages = {},
      onDownloadAdblockSupport = {},
      onCancelAdblockDownload = {},
      onDeleteAdblockSupport = {},
      onHowToUse = {},
    )
  }
}
