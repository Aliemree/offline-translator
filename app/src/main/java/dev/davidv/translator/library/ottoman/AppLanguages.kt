package dev.davidv.translator.library.ottoman

import java.util.Locale

/**
 * Source languages that the app itself supports and the upstream catalog does not list. They are
 * added to the catalog codes that language detection and the source-language choice accept.
 */
object AppLanguages {
  /** Ottoman Turkish in Arabic script (ISO 639-2 "ota"). */
  const val OTTOMAN = "ota"

  val ALL: Set<String> = setOf(OTTOMAN)

  /** True for [OTTOMAN] in any letter case; a null or other code is false. */
  fun isOttoman(code: String?): Boolean = code?.trim()?.lowercase(Locale.ROOT) == OTTOMAN
}
