package dev.davidv.translator.library.text

import java.util.Locale

/**
 * Language codes in the catalog's form: lowercase, `_` between subtags ("zh_hant"). Tags from
 * other sources ("zh-Hant", "pt-BR", the legacy "iw") are mapped to that form, so a script or
 * variant that the catalog keeps apart is never collapsed into its primary language.
 */
object LanguageCodes {
  private val aliases =
    mapOf(
      "pt_br" to "pt",
      "zh_hans" to "zh",
      "zh_tw" to "zh_hant",
      "zh_hk" to "zh_hant",
    )

  /** Retired ISO 639 codes and their current form, applied to the primary subtag. */
  private val primaryAliases =
    mapOf(
      "iw" to "he",
      "ji" to "yi",
      "in" to "id",
      "fil" to "tl",
    )

  /**
   * [tag] in catalog form: "zh-Hant" becomes "zh_hant", "iw" becomes "he", "pt-BR" becomes "pt";
   * a blank or missing tag becomes null. The result is not checked against a catalog.
   */
  fun canonical(tag: String?): String? {
    val code =
      tag
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.replace('-', '_')
        ?.takeIf { it.isNotEmpty() && !it.startsWith('_') }
        ?: return null
    val primary = primary(code)
    val renamed = primaryAliases[primary]?.let { it + code.removePrefix(primary) } ?: code
    return aliases[renamed] ?: renamed
  }

  /** The primary subtag of a catalog-form code: "zh_hant" gives "zh". */
  fun primary(code: String): String = code.substringBefore('_')

  /**
   * [tag] as a code of [catalog]: the longest leading part of its canonical form that the catalog
   * lists ("zh_hant_tw" gives "zh_hant", "tr_tr" gives "tr"), or null when the catalog lists none.
   */
  fun toCatalog(
    tag: String?,
    catalog: Set<String>,
  ): String? {
    val code = canonical(tag) ?: return null
    val parts = code.split('_')
    for (length in parts.size downTo 1) {
      val candidate = canonical(parts.take(length).joinToString("_")) ?: continue
      if (candidate in catalog) return candidate
    }
    return null
  }
}
