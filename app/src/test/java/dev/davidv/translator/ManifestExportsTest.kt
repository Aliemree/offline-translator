package dev.davidv.translator

import android.content.ComponentName
import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The merged manifest closes the translation API to other apps and ships every upstream extra
 * switched off: the open-link handler, the screen translation tile and the assistant components
 * stay disabled until the reader turns them on under Settings > Advanced.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ManifestExportsTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val pm = context.packageManager

  private fun component(className: String) = ComponentName(context.packageName, className)

  private fun activity(className: String): ComponentInfo =
    pm.getActivityInfo(
      component(className),
      PackageManager.MATCH_DISABLED_COMPONENTS,
    )

  private fun service(className: String): ComponentInfo = pm.getServiceInfo(component(className), PackageManager.MATCH_DISABLED_COMPONENTS)

  private fun assertOffByDefault(info: ComponentInfo) {
    assertFalse("${info.name} is enabled in the manifest", info.enabled)
    assertEquals(
      "${info.name} has a runtime state before any setting changed it",
      PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
      pm.getComponentEnabledSetting(component(info.name)),
    )
  }

  @Test
  fun aidlServiceNotExported() {
    assertFalse("the translation API is reachable from other apps", service("dev.davidv.translator.AidlTranslationService").exported)
  }

  @Test
  fun browserAliasDisabledByDefault() {
    assertOffByDefault(activity("dev.davidv.translator.MainActivityBrowser"))
  }

  @Test
  fun screenTileDisabledByDefault() {
    assertOffByDefault(service("dev.davidv.translator.screenTranslate.LiveScreenTileService"))
  }

  @Test
  fun assistantDisabledByDefault() {
    listOf(
      "dev.davidv.translator.assistantOverlay.TranslatorVoiceInteractionService",
      "dev.davidv.translator.assistantOverlay.TranslatorVoiceInteractionSessionService",
      "dev.davidv.translator.assistantOverlay.TranslatorRecognitionService",
    ).forEach { assertOffByDefault(service(it)) }
  }
}
