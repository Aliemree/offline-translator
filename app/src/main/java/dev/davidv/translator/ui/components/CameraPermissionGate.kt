package dev.davidv.translator.ui.components

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.davidv.translator.R

/** What the camera gate shows for the current permission state. */
enum class CameraPermissionUi {
  /** Never asked: the system dialog is shown, with the explanation behind it. */
  REQUEST,

  /** Denied, and the system will still show its dialog: explanation, "Allow" and "Open settings". */
  RATIONALE,

  /** Denied and the system no longer asks: explanation and "Open settings" only. */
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

internal const val CAMERA_PERMISSION_PREFS = "camera_permission"
private const val KEY_ASKED = "asked"

/** Reads the camera permission state; without an activity in [context] no rationale can be shown. */
internal fun readCameraPermissionUi(context: Context): CameraPermissionUi {
  val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
  val rationale = context.findActivity()?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.CAMERA) } ?: false
  val asked = context.getSharedPreferences(CAMERA_PERMISSION_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ASKED, false)
  return cameraPermissionUi(granted, rationale, asked)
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
 * first time the gate is shown, never earlier. Otherwise [rationale] is shown with "Allow" while
 * the system can still ask, and "Open settings"; [onGallery], when given, stays available in every
 * denied state so pages can still be added without the camera. The state is read again whenever
 * the screen resumes, so a permission granted in system settings takes effect on return.
 */
@Composable
fun CameraPermissionGate(
  rationale: String,
  modifier: Modifier = Modifier,
  onGallery: (() -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  val context = LocalContext.current
  var ui by remember { mutableStateOf(readCameraPermissionUi(context)) }
  val launcher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
      markCameraPermissionAsked(context)
      ui = readCameraPermissionUi(context)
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
      launcher.launch(Manifest.permission.CAMERA)
    }
  }
  CameraPermissionGateContent(
    ui = ui,
    rationale = rationale,
    onAllow = { launcher.launch(Manifest.permission.CAMERA) },
    onOpenSettings = {
      try {
        context.startActivity(appSettingsIntent(context))
      } catch (_: ActivityNotFoundException) {
        // Some builds ship without the per-app settings page; the explanation stays on screen.
      }
    },
    onGallery = onGallery,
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
  content: @Composable () -> Unit,
) {
  if (ui == CameraPermissionUi.GRANTED) {
    Box(modifier) { content() }
    return
  }
  Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
      Text(
        text = rationale,
        style = MaterialTheme.typography.bodyLarge,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 4.dp),
      )
      val buttonModifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
      if (ui != CameraPermissionUi.SETTINGS_ONLY) {
        Button(onClick = onAllow, modifier = buttonModifier) {
          Text(stringResource(R.string.camera_permission_allow), textAlign = TextAlign.Center)
        }
      }
      if (ui != CameraPermissionUi.REQUEST) {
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
}
