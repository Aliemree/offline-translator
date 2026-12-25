package dev.davidv.translator.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.davidv.translator.R
import dev.davidv.translator.errors.UserError

/** What the camera gate shows for the current permission state. */
enum class CameraPermissionUi {
  /** Never asked: the system dialog is shown, with the explanation behind it. */
  REQUEST,

  /** Denied, and the system will still show its dialog: explanation, "Allow" and "Open settings". */
  RATIONALE,

  /**
   * Asked before and no rationale: either denied for good or the dialog was dismissed, which
   * Android reports the same way. Explanation, "Allow" and "Open settings"; "Allow" goes on to
   * Settings only when the system denies without showing its dialog.
   */
  SETTINGS_ONLY,

  /** Granted: the gated content. */
  GRANTED,
}

/**
 * Android reports "rationale = false" both before the first request and after a permanent denial;
 * [askedBefore] tells the two apart.
 */
fun cameraPermissionUi(
  granted: Boolean,
  shouldShowRationale: Boolean,
  askedBefore: Boolean,
): CameraPermissionUi =
  when {
    granted -> CameraPermissionUi.GRANTED
    shouldShowRationale -> CameraPermissionUi.RATIONALE
    askedBefore -> CameraPermissionUi.SETTINGS_ONLY
    else -> CameraPermissionUi.REQUEST
  }

/** Buttons the gate offers besides the gallery. */
enum class CameraGateAction { ALLOW, OPEN_SETTINGS }

fun cameraGateActions(ui: CameraPermissionUi): List<CameraGateAction> =
  when (ui) {
    CameraPermissionUi.GRANTED -> emptyList()
    CameraPermissionUi.REQUEST -> listOf(CameraGateAction.ALLOW)
    CameraPermissionUi.RATIONALE, CameraPermissionUi.SETTINGS_ONLY -> listOf(CameraGateAction.ALLOW, CameraGateAction.OPEN_SETTINGS)
  }

/** A denial faster than this came from the system without a dialog: the permission is denied for good. */
internal const val IMMEDIATE_DENIAL_MS = 500L

internal const val CAMERA_PERMISSION_PREFS = "camera_permission"
private const val KEY_ASKED = "asked"

/**
 * Reads the camera permission state; without an activity in [context] no rationale can be shown.
 * Seeing the permission granted clears the "asked" flag: a one-time or later revoked grant lets
 * the system ask again, so it must not be mistaken for a permanent denial.
 */
internal fun readCameraPermissionUi(context: Context): CameraPermissionUi {
  val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
  val prefs = context.getSharedPreferences(CAMERA_PERMISSION_PREFS, Context.MODE_PRIVATE)
  if (granted) {
    if (prefs.getBoolean(KEY_ASKED, false)) prefs.edit().remove(KEY_ASKED).apply()
    return CameraPermissionUi.GRANTED
  }
  val rationale = context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } ?: false
  return cameraPermissionUi(false, rationale, prefs.getBoolean(KEY_ASKED, false))
}

/**
 * Records the answer to a camera request launched [elapsedMs] ago. Returns true when the user
 * tapped "Allow" ([fromUserTap]) and the system denied at once without a dialog and without a
 * rationale: only Settings can grant the permission then.
 */
internal fun cameraPermissionResult(
  context: Context,
  granted: Boolean,
  elapsedMs: Long,
  fromUserTap: Boolean,
): Boolean {
  markCameraPermissionAsked(context)
  if (granted || !fromUserTap || elapsedMs >= IMMEDIATE_DENIAL_MS) return false
  return readCameraPermissionUi(context) == CameraPermissionUi.SETTINGS_ONLY
}

/** Records that the system camera dialog has been answered once, so a later silent denial means "permanent". */
internal fun markCameraPermissionAsked(context: Context) {
  context.getSharedPreferences(CAMERA_PERMISSION_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ASKED, true).apply()
}

/** This app's system settings page, where a permanently denied permission can be turned on. */
internal fun appSettingsIntent(context: Context): Intent =
  Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private tailrec fun Context.findActivity(): Activity? =
  when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
  }

/**
 * Shows [content] only while the camera permission is granted. The permission is requested the
 * first time the gate is shown, never earlier. Otherwise [rationale] is shown with "Allow" and,
 * once asked, "Open settings"; "Allow" opens Settings itself only when the system denies without a
 * dialog. [onGallery], when given, stays available in every denied state so pages can still be
 * added without the camera. [onBack], when given, adds a labelled "Back" button to every denied
 * state, so a screen that has no other controls before the permission is granted is never a dead
 * end without the system back gesture. The state is read again whenever
 * the screen resumes, so a permission granted in system settings takes effect on return.
 */
@Composable
fun CameraPermissionGate(
  rationale: String,
  modifier: Modifier = Modifier,
  onGallery: (() -> Unit)? = null,
  onBack: (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  val context = LocalContext.current
  var ui by remember { mutableStateOf(readCameraPermissionUi(context)) }
  val openSettings = {
    try {
      context.startActivity(appSettingsIntent(context))
    } catch (_: ActivityNotFoundException) {
      // Some builds ship without the per-app settings page; the explanation stays on screen.
    }
  }
  var launchedAt by remember { mutableLongStateOf(0L) }
  var launchedByTap by remember { mutableStateOf(false) }
  val launcher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      val elapsed = SystemClock.elapsedRealtime() - launchedAt
      if (cameraPermissionResult(context, granted, elapsed, launchedByTap)) openSettings()
      ui = readCameraPermissionUi(context)
    }

  fun request(byTap: Boolean) {
    launchedAt = SystemClock.elapsedRealtime()
    launchedByTap = byTap
    launcher.launch(Manifest.permission.CAMERA)
  }
  val lifecycleOwner = LocalLifecycleOwner.current
  DisposableEffect(lifecycleOwner) {
    val observer =
      LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) ui = readCameraPermissionUi(context)
      }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }
  // Saved across recreation so a rotation while the system dialog is up does not ask twice.
  var requested by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    if (ui == CameraPermissionUi.REQUEST && !requested) {
      requested = true
      request(byTap = false)
    }
  }
  CameraPermissionGateContent(
    ui = ui,
    rationale = rationale,
    onAllow = { request(byTap = true) },
    onOpenSettings = openSettings,
    onGallery = onGallery,
    onBack = onBack,
    modifier = modifier,
    content = content,
  )
}

/** Stateless body of [CameraPermissionGate] for a given [ui] state. */
@Composable
internal fun CameraPermissionGateContent(
  ui: CameraPermissionUi,
  rationale: String,
  onAllow: () -> Unit,
  onOpenSettings: () -> Unit,
  onGallery: (() -> Unit)?,
  modifier: Modifier = Modifier,
  onBack: (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  if (ui == CameraPermissionUi.GRANTED) {
    Box(modifier) { content() }
    return
  }
  // Back sits in its own row above the scroll area, so a long explanation at a large font size
  // can never cover it or take its taps.
  Column(modifier.fillMaxSize()) {
    if (onBack != null) {
      TextButton(
        onClick = onBack,
        modifier =
          Modifier
            .statusBarsPadding()
            .padding(8.dp)
            .heightIn(min = 48.dp),
      ) {
        Icon(painter = painterResource(R.drawable.arrow_back), contentDescription = null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.a11y_back), style = MaterialTheme.typography.titleMedium)
      }
    }
    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
      GateExplanation(rationale, ui, onAllow, onOpenSettings, onGallery)
    }
  }
}

/** The centered, scrollable explanation and the permission, settings and gallery actions. */
@Composable
private fun GateExplanation(
  rationale: String,
  ui: CameraPermissionUi,
  onAllow: () -> Unit,
  onOpenSettings: () -> Unit,
  onGallery: (() -> Unit)?,
) {
  Column(
    modifier =
      Modifier
        .widthIn(max = 600.dp)
        .fillMaxWidth()
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    // After a refusal the gate first says so, in the catalog's words, before explaining again.
    if (ui == CameraPermissionUi.RATIONALE || ui == CameraPermissionUi.SETTINGS_ONLY) {
      Text(
        text = stringResource(UserError.CAMERA_DENIED.message),
        style = MaterialTheme.typography.titleMedium,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { heading() },
      )
    }
    Text(
      text = rationale,
      style = MaterialTheme.typography.bodyLarge,
      textAlign = TextAlign.Center,
      color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.padding(bottom = 4.dp),
    )
    val buttonModifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    val actions = cameraGateActions(ui)
    if (CameraGateAction.ALLOW in actions) {
      Button(onClick = onAllow, modifier = buttonModifier) {
        Text(stringResource(R.string.camera_permission_allow), textAlign = TextAlign.Center)
      }
    }
    if (CameraGateAction.OPEN_SETTINGS in actions) {
      OutlinedButton(onClick = onOpenSettings, modifier = buttonModifier) {
        Text(stringResource(R.string.camera_open_settings), textAlign = TextAlign.Center)
      }
    }
    if (onGallery != null) {
      OutlinedButton(onClick = onGallery, modifier = buttonModifier) {
        Text(stringResource(R.string.scan_pick_from_gallery), textAlign = TextAlign.Center)
      }
    }
  }
}
