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

/** Every surface that starts a translation and therefore needs a target language. */
enum class TranslationEntry {
  MAIN,
  PROCESS_TEXT,
  SHARE_IMAGE,
  CAMERA,
  TILE,
  BUBBLE,
  AIDL,
  ACCESSIBILITY,
  SCREEN,
  BROWSER_READER,
  ASSISTANT,
}

/**
 * The target a translation entry starts on: the user's chosen default while it is installed;
 * otherwise the app default (Turkish, then English, then the first installed target). Every entry
 * resolves through this one rule, so the stored default can lag the installed packs without any
 * surface opening on a stale target. With no target installed the stored default is returned
 * unchanged. All entries currently share the rule; [entry] names the caller so a surface can be
 * given its own rule here without changing its call site. A target an AIDL caller names is not
 * resolved here: the service keeps it even when it is not installed and reports that error.
 */
fun defaultTargetFor(
  @Suppress("UNUSED_PARAMETER") entry: TranslationEntry,
  settings: AppSettings,
  availability: LanguageAvailabilityState,
): String {
  if (availability.targetLanguages().isEmpty()) return settings.defaultTargetLanguageCode
  return usableDefaults(settings, availability).defaultTargetLanguageCode
}

/**
 * The target the user prefers before installed packs are considered: the chosen default, else the
 * app default. Used where a fallback is picked among several candidates and the English fallback
 * of [defaultTargetFor] must not outrank the user's favourites.
 */
fun preferredTargetCode(settings: AppSettings): String =
  if (settings.defaultTargetChosen) settings.defaultTargetLanguageCode else DEFAULT_TARGET_LANGUAGE_CODE

/** The entry an intent delivered to [ProcessTextActivity] stands for. */
fun processTextEntry(action: String?): TranslationEntry =
  if (action == TapToTranslateNotification.ACTION_OPEN_POPUP) TranslationEntry.TILE else TranslationEntry.PROCESS_TEXT

/** The entry a [MainActivity] launch stands for. */
fun mainActivityEntry(
  action: String?,
  sharedImage: Boolean,
): TranslationEntry =
  when {
    sharedImage -> TranslationEntry.SHARE_IMAGE
    action == MainActivity.ACTION_OPEN_LIVE_CAMERA -> TranslationEntry.CAMERA
    else -> TranslationEntry.MAIN
  }
