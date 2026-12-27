package dev.davidv.translator.security

import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Checks the merged manifest against the component and permission tables recorded in
 * DECISIONS. Any component another app can reach and any permission the app holds needs a
 * written reason; a new one fails here until it is reviewed and added to both tables.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManifestInventoryTest {
  /** An exported component and the permission a caller must hold, or null when any app may call it. */
  private class Exported(
    val permission: String?,
    val reason: String,
  )

  private val exportedDecisions: Map<String, Exported> =
    mapOf(
      "dev.davidv.translator.MainActivity" to Exported(null, "launcher; shared images and documents, opened PDFs (size and MIME checked)"),
      "dev.davidv.translator.ProcessTextActivity" to Exported(null, "text selection menu, shared text, translate intent"),
      "dev.davidv.translator.MainActivityBrowser" to Exported(null, "open-link handler; disabled until switched on in Settings > Advanced"),
      "dev.davidv.translator.TranslatorTtsDataActivity" to Exported(null, "system TTS engine contract"),
      "dev.davidv.translator.TranslatorTtsSettingsRelayActivity" to Exported(null, "system TTS engine settings entry"),
      "dev.davidv.translator.TranslatorTtsService" to Exported(null, "system TTS engine contract"),
      "dev.davidv.translator.BootReceiver" to
        Exported(null, "ignores every action but BOOT_COMPLETED; restores the user's settings effects"),
      "dev.davidv.translator.QuickTranslateTileService" to Exported(BIND_TILE, "quick settings tile"),
      "dev.davidv.translator.screenTranslate.LiveScreenTileService" to Exported(BIND_TILE, "screen translation tile; disabled until switched on in Settings > Advanced"),
      "dev.davidv.translator.library.narration.media.NarrationService" to
        Exported(null, "narration media session; untrusted controllers get only the page commands"),
      "androidx.media3.session.MediaButtonReceiver" to Exported(null, "headset play while the app is not running"),
      "dev.davidv.translator.assistantOverlay.TranslatorVoiceInteractionService" to
        Exported("android.permission.BIND_VOICE_INTERACTION", "assistant; only the system binds; disabled until switched on in Settings > Advanced"),
      "dev.davidv.translator.assistantOverlay.TranslatorVoiceInteractionSessionService" to
        Exported("android.permission.BIND_VOICE_INTERACTION", "assistant session; only the system binds; disabled until switched on in Settings > Advanced"),
      "dev.davidv.translator.assistantOverlay.TranslatorRecognitionService" to
        Exported("android.permission.BIND_SPEECH_RECOGNITION_SERVICE", "assistant speech recognition; system bound; disabled until switched on in Settings > Advanced"),
      "dev.davidv.translator.accessibilityOverlay.TranslatorAccessibilityService" to
        Exported("android.permission.BIND_ACCESSIBILITY_SERVICE", "tap-to-translate accessibility service (full flavour)"),
      "androidx.media3.session.BluetoothValidationActivity" to
        Exported("android.permission.BLUETOOTH_PRIVILEGED", "Media3 library; system Bluetooth only"),
      "androidx.profileinstaller.ProfileInstallReceiver" to Exported("android.permission.DUMP", "baseline profile installer; shell only"),
      "androidx.activity.ComponentActivity" to Exported(null, "debug build only: Compose test host"),
      "androidx.compose.ui.tooling.PreviewActivity" to Exported(null, "debug build only: Compose preview host"),
    )

  /** A requested permission and the source that needs it: package path and a token in that file. */
  private class PermissionUse(
    val file: String,
    val token: String,
    val askedWhen: String,
  )

  private val permissionUses: Map<String, PermissionUse> =
    mapOf(
      "android.permission.INTERNET" to
        PermissionUse("dev/davidv/translator/PackDownloader.kt", "openConnection(", "install-time; used only after a user tap"),
      "android.permission.FOREGROUND_SERVICE" to
        PermissionUse("dev/davidv/translator/DownloadService.kt", "startForeground(", "install-time"),
      "android.permission.FOREGROUND_SERVICE_DATA_SYNC" to
        PermissionUse("dev/davidv/translator/DownloadService.kt", "FOREGROUND_SERVICE_TYPE_DATA_SYNC", "install-time"),
      "android.permission.FOREGROUND_SERVICE_SPECIAL_USE" to
        PermissionUse("dev/davidv/translator/DocumentTranslationService.kt", "FOREGROUND_SERVICE_TYPE_SPECIAL_USE", "install-time"),
      "android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" to
        PermissionUse(
          "dev/davidv/translator/screenTranslate/ScreenTranslateService.kt",
          "FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION",
          "install-time; the capture itself needs the system consent dialog",
        ),
      "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" to
        PermissionUse("dev/davidv/translator/library/narration/media/NarrationService.kt", "MediaSessionService", "install-time"),
      "android.permission.WRITE_EXTERNAL_STORAGE" to
        PermissionUse(
          "dev/davidv/translator/PermissionHelper.kt",
          "Manifest.permission.WRITE_EXTERNAL_STORAGE",
          "user turns on external storage in Settings (Android 9 and older)",
        ),
      "android.permission.READ_EXTERNAL_STORAGE" to
        PermissionUse(
          "dev/davidv/translator/PermissionHelper.kt",
          "Manifest.permission.READ_EXTERNAL_STORAGE",
          "user turns on external storage in Settings (Android 12 and older)",
        ),
      "android.permission.MANAGE_EXTERNAL_STORAGE" to
        PermissionUse(
          "dev/davidv/translator/PermissionHelper.kt",
          "ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
          "user turns on external storage in Settings; OkumaHane flows never ask",
        ),
      "android.permission.SYSTEM_ALERT_WINDOW" to
        PermissionUse(
          "dev/davidv/translator/screenTranslate/ScreenCaptureRequestActivity.kt",
          "ACTION_MANAGE_OVERLAY_PERMISSION",
          "user starts screen translation",
        ),
      "android.permission.POST_NOTIFICATIONS" to
        PermissionUse(
          "dev/davidv/translator/library/scan/export/ExportSheet.kt",
          "Manifest.permission.POST_NOTIFICATIONS",
          "user starts a long export or turns on tap-to-translate",
        ),
      "android.permission.RECEIVE_BOOT_COMPLETED" to
        PermissionUse("dev/davidv/translator/BootReceiver.kt", "BootReceiver", "install-time"),
      "android.permission.CAMERA" to
        PermissionUse(
          "dev/davidv/translator/ui/components/CameraPermissionGate.kt",
          "Manifest.permission.CAMERA",
          "user opens a camera screen",
        ),
    )

  /** androidx.core declares `<applicationId>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` for its own receivers. */
  private val dynamicReceiverUse =
    PermissionUse(
      "dev/davidv/translator/library/narration/focus/BecomingNoisyReceiver.kt",
      "RECEIVER_NOT_EXPORTED",
      "never (signature permission of the app itself)",
    )

  /** Files that may ask the user for a permission; each request follows a user action. */
  private val permissionRequestSites: Map<String, String> =
    mapOf(
      "dev/davidv/translator/ui/components/CameraPermissionGate.kt" to "camera screen entry",
      "dev/davidv/translator/ui/screens/SettingsScreen.kt" to "storage and tap-to-translate switches",
      "dev/davidv/translator/library/scan/export/ExportSheet.kt" to "export button",
      "dev/davidv/translator/PermissionHelper.kt" to "storage switch in Settings",
      "dev/davidv/translator/screenTranslate/ScreenCaptureRequestActivity.kt" to "screen translation start",
      "dev/davidv/translator/ui/components/NotificationPermissionPrompt.kt" to "Allow button after a user-started download",
    )

  private val context: Context = ApplicationProvider.getApplicationContext()

  private val packageInfo =
    context.packageManager.getPackageInfo(
      context.packageName,
      PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
        PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS,
    )

  private fun componentsWithPermission(): List<Pair<ComponentInfo, String?>> =
    packageInfo.activities.orEmpty().map { it to it.permission } +
      packageInfo.services.orEmpty().map { it to it.permission } +
      packageInfo.receivers.orEmpty().map { it to it.permission } +
      packageInfo.providers.orEmpty().map { it to it.readPermission }

  @Test
  fun exportedComponentsMatchDecisionTable() {
    val exported = componentsWithPermission().filter { (info, _) -> info.exported }
    assertTrue("no exported component found; the merged manifest was not read", exported.isNotEmpty())
    val undecided = exported.map { it.first.name }.filterNot(exportedDecisions::containsKey)
    assertTrue("Exported components without a decision (add to DECISIONS and this table): $undecided", undecided.isEmpty())
    val wrongPermission =
      exported
        .filter { (info, permission) -> exportedDecisions.getValue(info.name).permission != permission }
        .map { (info, permission) -> "${info.name}: manifest $permission, decision ${exportedDecisions.getValue(info.name).permission}" }
    assertTrue("Exported components whose caller permission differs from the decision: $wrongPermission", wrongPermission.isEmpty())
  }

  @Test
  fun everyPermissionHasDocumentedUser() {
    val requested = packageInfo.requestedPermissions.orEmpty().toList()
    assertTrue("no requested permission found; the merged manifest was not read", requested.isNotEmpty())
    val problems =
      requested.mapNotNull { permission ->
        val use =
          permissionUses[permission]
            ?: dynamicReceiverUse.takeIf { permission.endsWith(".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION") }
            ?: return@mapNotNull "$permission: no documented user"
        val source = SourceTree.kotlinFiles[use.file] ?: return@mapNotNull "$permission: ${use.file} is missing"
        if (use.token in SourceTree.withoutComments(source)) null else "$permission: '${use.token}' not found in ${use.file}"
      }
    assertTrue("Permissions without a documented user:\n${problems.joinToString("\n")}", problems.isEmpty())
    assertFalse("FLASHLIGHT is not needed: the torch goes through CameraX", "android.permission.FLASHLIGHT" in requested)
  }

  @Test
  fun noPermissionRequestedAtStartup() {
    val request =
      Regex(
        """RequestPermission\(|RequestMultiplePermissions\(|\brequestPermissions\(|ACTION_MANAGE_[A-Z_]*PERMISSION""",
      )
    val sites =
      SourceTree.kotlinFiles
        .filter { (_, text) -> request.containsMatchIn(SourceTree.withoutComments(text)) }
        .keys
    val unexpected = sites - permissionRequestSites.keys
    assertTrue("Permission requests outside the reviewed user-action sites: $unexpected", unexpected.isEmpty())
    val stale = permissionRequestSites.keys - sites
    assertTrue("Reviewed permission request sites that no longer ask (remove from the table): $stale", stale.isEmpty())
    val startup =
      listOf(
        "dev/davidv/translator/TranslatorApplication.kt",
        "dev/davidv/translator/MainActivity.kt",
        "dev/davidv/translator/ui/screens/TranslatorApp.kt",
      )
    assertEquals("startup code asks for a permission", emptyList<String>(), startup.filter { it in sites })
  }

  @Test
  fun fileProviderSharesOnlyTheScratchDirectory() {
    val file = File(SourceTree.srcDir, "main/res/xml/file_paths.xml")
    assertTrue("FileProvider paths file not found at ${file.path}", file.isFile)
    val xml = file.readText().replace(Regex("""<!--[\s\S]*?-->"""), "")
    val entries = Regex("""<([a-z-]+-path)\b[^>]*>""").findAll(xml).map { it.value }.toList()
    assertEquals("FileProvider shares one cache-path entry only", 1, entries.size)
    val scratchOnly = Regex("""<cache-path\b[^>]*\bpath="okumahane-tmp/"""")
    assertTrue("FileProvider shares something other than okumahane-tmp/: $entries", scratchOnly.containsMatchIn(entries.single()))
    val provider = packageInfo.providers.orEmpty().single { it.name == "androidx.core.content.FileProvider" }
    assertFalse("FileProvider is exported", provider.exported)
    assertTrue("FileProvider must grant URIs one at a time", provider.grantUriPermissions)
  }

  private companion object {
    const val BIND_TILE = "android.permission.BIND_QUICK_SETTINGS_TILE"
  }
}
