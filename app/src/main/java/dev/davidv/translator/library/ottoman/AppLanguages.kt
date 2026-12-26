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

  /** Turkish, the scanner's default language; the catalog lists it, so it is not in [ALL]. */
  const val TURKISH = "tr"

  /** True for [OTTOMAN] in any letter case; a null or other code is false. */
  fun isOttoman(code: String?): Boolean = code?.trim()?.lowercase(Locale.ROOT) == OTTOMAN

  /** True for [TURKISH] in any letter case; a null or other code is false. */
  fun isTurkish(code: String?): Boolean = code?.trim()?.lowercase(Locale.ROOT) == TURKISH

  /**
   * The catalog language whose OCR reads [code]: Ottoman Turkish is printed in Arabic script and
   * the catalog has no Ottoman OCR pack, so it is read with the Arabic recognizer ("ar"). Any other
   * code, and null, is returned unchanged.
   */
  fun ocrLanguage(code: String?): String? = if (isOttoman(code)) ARABIC else code

  private const val ARABIC = "ar"
}
