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

package dev.davidv.translator.licenses

import android.content.res.AssetManager
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One third-party component and the license it ships under.
 *
 * [verified] is true only when the license was read from the component's own source (its
 * LICENSE file, published POM, crate manifest or model card). An unverified component stays in
 * the list with [verified] false so the user sees it; it is never hidden, and its [license] is
 * empty because no license name could be confirmed.
 *
 * [note] is Turkish and [noteEn] English; [noteFor] picks the one matching the UI language.
 *
 * [text] names the license text asset `licenses/<text>.txt`; several components with the same
 * unchanged license text share one asset. [artifacts] lists the Gradle runtime coordinates the
 * component covers as `group:artifact` patterns where `*` matches any run of characters.
 * [natives] names the native libraries (`lib*.so`) in the APK that the component accounts for.
 */
@Serializable
data class LicenseItem(
  val id: String,
  val name: String,
  val license: String,
  val source: String,
  val verified: Boolean,
  val note: String? = null,
  @SerialName("note_en") val noteEn: String? = null,
  val text: String = id,
  val artifacts: List<String> = emptyList(),
  val natives: List<String> = emptyList(),
) {
  /** The note in Turkish when [language] is `tr`, otherwise the English note when there is one. */
  fun noteFor(language: String): String? = if (language == "tr") note else noteEn ?: note
}

@Serializable
private data class LicenseIndexFile(
  val version: Int,
  val items: List<LicenseItem>,
)

/** Reads the bundled license inventory; everything comes from APK assets, so it works offline. */
object LicenseIndex {
  const val INDEX_PATH = "licenses/index.json"

  private val json = Json { ignoreUnknownKeys = true }

  fun load(assets: AssetManager): List<LicenseItem> = parse(assets.open(INDEX_PATH).bufferedReader().use { it.readText() })

  fun parse(text: String): List<LicenseItem> = json.decodeFromString(LicenseIndexFile.serializer(), text).items

  fun textPath(item: LicenseItem): String = "licenses/${item.text}.txt"

  fun loadText(
    assets: AssetManager,
    item: LicenseItem,
  ): String = assets.open(textPath(item)).bufferedReader().use { it.readText() }

  /** The item whose [LicenseItem.artifacts] pattern matches [coordinate] (`group:artifact`), if any. */
  fun ownerOf(
    items: List<LicenseItem>,
    coordinate: String,
  ): LicenseItem? = items.firstOrNull { item -> item.artifacts.any { pattern -> matches(pattern, coordinate) } }

  internal fun matches(
    pattern: String,
    coordinate: String,
  ): Boolean {
    val regex = pattern.split('*').joinToString(".*") { Regex.escape(it) }
    return Regex(regex).matches(coordinate)
  }
}
