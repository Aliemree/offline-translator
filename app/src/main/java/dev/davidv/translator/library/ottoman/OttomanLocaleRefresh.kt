package dev.davidv.translator.library.ottoman

import java.util.Locale

/**
 * Keeps Ottoman text that holds words in the app's language current when the UI locale changes:
 * the [lexicon] engine is opened again, so its unreadable-word placeholder is read in the new
 * language, and the cached [layers], whose key has no locale, are dropped. Each provider gives
 * null while its object has not been made; nothing then needs refreshing. The first locale seen
 * only sets the baseline.
 */
class OttomanLocaleRefresh(
  private val lexicon: () -> OttomanLexicon?,
  private val layers: () -> OttomanLayers?,
) {
  private var last: Locale? = null

  /** Records [locale] as the UI locale and refreshes when it differs from the one seen before. */
  @Synchronized
  fun onLocale(locale: Locale?) {
    val previous = last
    last = locale
    if (previous == null || locale == null || previous == locale) return
    lexicon()?.reload()
    layers()?.trim()
  }
}
