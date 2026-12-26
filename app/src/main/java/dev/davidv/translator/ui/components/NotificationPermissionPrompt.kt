package dev.davidv.translator.ui.components

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.davidv.translator.AppSettings
import dev.davidv.translator.DownloadStatus
import dev.davidv.translator.MainThreadPolicy
import dev.davidv.translator.R
import dev.davidv.translator.inFlightProgress
import kotlinx.coroutines.flow.StateFlow

private const val PREFS = "notification_prompt"
private const val KEY_ASKED = "asked"

/**
 * Whether to ask for the notification permission now: from Android 13, while it is not granted,
 * only once, and only when a notification matters (a pack download or the API server).
 */
internal fun shouldAskNotificationPermission(
  sdk: Int,
  granted: Boolean,
  asked: Boolean,
  downloading: Boolean,
  serverOn: Boolean,
): Boolean = sdk >= Build.VERSION_CODES.TIRAMISU && !granted && !asked && (downloading || serverOn)

private fun notificationsGranted(context: Context): Boolean =
  Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

/**
 * Explains, at the first download or server start, why notifications help and then shows the
 * system request. Downloads and the server run either way; without the permission only their
 * notification stays hidden. Asked once: the answer is remembered.
 */
@Composable
fun NotificationPermissionPrompt(
  downloads: StateFlow<Map<*, DownloadStatus>>,
  settings: StateFlow<AppSettings>,
) {
  val context = LocalContext.current
  // A small preference file read on the first frame of every start, like the other start-up preferences.
  val prefs = remember { MainThreadPolicy.allowStartupReads { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) } }
  var asked by remember { mutableStateOf(MainThreadPolicy.allowStartupReads { prefs.getBoolean(KEY_ASKED, false) }) }
  val current by downloads.collectAsState()
  val appSettings by settings.collectAsState()
  val markAsked = {
    asked = true
    prefs.edit { putBoolean(KEY_ASKED, true) }
  }
  val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
  // Once the question is up it stays until answered, even when a short download ends first.
  var prompting by remember { mutableStateOf(false) }
  val askNow =
    shouldAskNotificationPermission(
      sdk = Build.VERSION.SDK_INT,
      granted = notificationsGranted(context),
      asked = asked,
      downloading = current.values.any { it.inFlightProgress != null },
      serverOn = appSettings.httpServerEnabled,
    )
  LaunchedEffect(askNow) { if (askNow) prompting = true }
  if (!prompting || asked) return
  AlertDialog(
    onDismissRequest = markAsked,
    modifier = Modifier.testTag("notification-permission-prompt"),
    title = { Text(stringResource(R.string.notification_prompt_title)) },
    text = { Text(stringResource(R.string.notification_prompt_body)) },
    confirmButton = {
      TextButton(onClick = {
        markAsked()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) request.launch(Manifest.permission.POST_NOTIFICATIONS)
      }) { Text(stringResource(R.string.notification_prompt_allow)) }
    },
    dismissButton = {
      TextButton(onClick = markAsked) { Text(stringResource(R.string.notification_prompt_later)) }
    },
  )
}
