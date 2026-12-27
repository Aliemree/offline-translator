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

import androidx.annotation.StringRes

object Constants {
  const val DEFAULT_CATALOG_INDEX_URL = "https://offline-translator.davidv.dev/index_v7.json"
}

enum class AssistantAction(
  @StringRes val labelRes: Int,
) {
  STILL_IMAGE(R.string.assistant_action_still_image),
  LIVE_SCREEN(R.string.assistant_action_live_screen),
}

enum class HttpServerBindMode(
  @StringRes val labelRes: Int,
) {
  LOCALHOST(R.string.settings_http_server_bind_localhost),
  ALL_INTERFACES(R.string.settings_http_server_bind_all),
}

// Turkish is the reading language of this app; a language that is not installed falls back to
// English in every selection rule.
const val DEFAULT_TARGET_LANGUAGE_CODE = "tr"

data class AppSettings(
  val defaultTargetLanguageCode: String = DEFAULT_TARGET_LANGUAGE_CODE,
  // True once the user picked the default target in Settings; an automatic fallback leaves it
  // false so the target can still move to Turkish when that is installed later.
  val defaultTargetChosen: Boolean = false,
  val defaultSource: StoredSource = StoredSource.Auto,
  val catalogIndexUrl: String = Constants.DEFAULT_CATALOG_INDEX_URL,
  val backgroundMode: BackgroundMode = BackgroundMode.AUTO_DETECT,
  val minConfidence: Int = 75,
  val maxImageSize: Int = 1400,
  val disableCLD: Boolean = false,
  val experimentalScreenTranslate: Boolean = false,
  val enableOutputTransliteration: Boolean = true,
  val useExternalStorage: Boolean = false,
  val fontFactor: Float = 1.0f,
  val showTransliterationOnInput: Boolean = false,
  val onlyShowOutputOnReadonlyModal: Boolean = false,
  val readonlyModalOutputAlignment: ReadonlyModalOutputAlignment = ReadonlyModalOutputAlignment.MIDDLE,
  val readonlyPopupSize: ReadonlyPopupSize = ReadonlyPopupSize.DEFAULT,
  val mainInputSplit: InputSplit = InputSplit.DEFAULT,
  val overlayLanguages: OverlayLanguageMemory? = null,
  val lastMainPair: LanguagePairMemory? = null,
  val addSpacesForJapaneseTransliteration: Boolean = true,
  val turkishLettersForArabicTransliteration: Boolean = true,
  val ttsPlaybackSpeed: Float = 1.0f,
  val ttsPlaybackSpeedOverrides: Map<String, Float> = emptyMap(),
  val ttsVoiceOverrides: Map<String, String> = emptyMap(),
  val ttsReadUrlsAndHashtags: Boolean = false,
  val inferenceThreads: InferenceThreads = InferenceThreads.Auto,
  val tapToTranslateEnabled: Boolean = false,
  val clearWebTranslatorDataOnClose: Boolean = true,
  val translatePdfImages: Boolean = true,
  val liveCameraOverlayEnabled: Boolean = true,
  // Upstream extras under Settings > Advanced; each is off until the reader turns it on. A key
  // with no stored value reads as off, and SettingsManager stores a value only when it changes,
  // so after an update the browser handler, live screen tile and assistant role stay on only if
  // their key holds true. This is a privacy-first default; Advanced turns each one back on.
  val registerAsBrowser: Boolean = false,
  val liveScreenTileEnabled: Boolean = false,
  val assistantEnabled: Boolean = false,
  val assistantAction: AssistantAction = AssistantAction.STILL_IMAGE,
  val multiTargetEnabled: Boolean = false,
  val httpServerEnabled: Boolean = false,
  val httpServerPort: Int = 5000,
  val httpServerBindMode: HttpServerBindMode = HttpServerBindMode.LOCALHOST,
)

sealed interface StoredSource {
  data object Auto : StoredSource

  data class Fixed(
    val code: String,
  ) : StoredSource

  val encoded: String
    get() =
      when (this) {
        Auto -> AUTO
        is Fixed -> code
      }

  val fixedCode: String?
    get() = (this as? Fixed)?.code

  companion object {
    private const val AUTO = "auto"

    fun parse(encoded: String): StoredSource = if (encoded == AUTO) Auto else Fixed(encoded)
  }
}
