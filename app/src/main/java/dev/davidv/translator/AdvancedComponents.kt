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

package dev.davidv.translator

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * Upstream extras that the manifest ships disabled. Each one is a set of components that Android
 * offers to the user or binds from the system only while enabled: the open-link handler shows in
 * the browser chooser, the tile in the quick settings list, the assistant in the assistant picker.
 * [component] is the class relative to the code package; [companions] are switched with it.
 */
enum class AdvancedFeature(
  val component: String,
  val companions: List<String> = emptyList(),
) {
  BROWSER(".MainActivityBrowser"),
  SCREEN_TILE(".screenTranslate.LiveScreenTileService"),

  // The session and recognition services belong to the assistant; the system binds them only
  // for the selected assistant, so they follow the interaction service.
  ASSISTANT(
    ".assistantOverlay.TranslatorVoiceInteractionService",
    listOf(
      ".assistantOverlay.TranslatorVoiceInteractionSessionService",
      ".assistantOverlay.TranslatorRecognitionService",
    ),
  ),
  ;

  /** Fully qualified class names of every component of this feature. */
  val classNames: List<String>
    get() = (listOf(component) + companions).map { CODE_PACKAGE + it }

  fun isOn(settings: AppSettings): Boolean =
    when (this) {
      BROWSER -> settings.registerAsBrowser
      SCREEN_TILE -> settings.liveScreenTileEnabled
      ASSISTANT -> settings.assistantEnabled
    }

  private companion object {
    // Classes keep the code package, which differs from the application id; it is read from a
    // class in that package so a namespace change moves every component name with it.
    val CODE_PACKAGE: String = MainActivity::class.java.name.substringBeforeLast('.')
  }
}

/** Keeps the enabled state of the [AdvancedFeature] components equal to the reader's settings. */
object AdvancedComponents {
  /**
   * Enables the components of every feature switched on in [settings] and disables the rest.
   * Only components whose state differs are written, so a start with unchanged settings does not
   * make the system refresh its tile, chooser or assistant lists.
   */
  fun sync(
    context: Context,
    settings: AppSettings,
  ) {
    val pm = context.packageManager
    AdvancedFeature.entries.forEach { feature ->
      val desired =
        if (feature.isOn(settings)) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
      feature.classNames.forEach { className ->
        val name = ComponentName(context.packageName, className)
        if (pm.getComponentEnabledSetting(name) != desired) {
          pm.setComponentEnabledSetting(name, desired, PackageManager.DONT_KILL_APP)
        }
      }
    }
  }

  /** Whether the system currently offers [feature]: its main component is enabled. */
  fun isEnabled(
    context: Context,
    feature: AdvancedFeature,
  ): Boolean {
    val pm = context.packageManager
    val name = ComponentName(context.packageName, feature.classNames.first())
    return when (pm.getComponentEnabledSetting(name)) {
      PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
      PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> manifestEnabled(pm, name, feature)
      else -> false
    }
  }

  private fun manifestEnabled(
    pm: PackageManager,
    name: ComponentName,
    feature: AdvancedFeature,
  ): Boolean =
    when (feature) {
      AdvancedFeature.BROWSER -> pm.getActivityInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS).enabled
      AdvancedFeature.SCREEN_TILE, AdvancedFeature.ASSISTANT -> pm.getServiceInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS).enabled
    }
}
