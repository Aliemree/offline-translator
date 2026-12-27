package dev.davidv.translator.library.translate

import android.icu.text.Transliterator
import android.os.Build
import android.util.Log
import dev.davidv.translator.library.text.UnicodeScripts

/**
 * Brings Chinese text into the script of the model that translates it. A book or a page often
 * mixes both scripts (a Wikisource page in traditional characters with a simplified menu line),
 * and a model leaves the characters of the other script untranslated ("参阅维基百:中国哲学").
 * The conversion uses the system's ICU transliterators, available from Android 10 (API 29);
 * on older systems the text is passed on unchanged.
 */
internal object ChineseScript {
  private const val TAG = "ChineseScript"
  private const val TO_TRADITIONAL = "Hans-Hant"
  private const val TO_SIMPLIFIED = "Hant-Hans"

  private val traditional by lazy { transliterator(TO_TRADITIONAL) }
  private val simplified by lazy { transliterator(TO_SIMPLIFIED) }

  /**
   * [text] in the script of the model for [code] (catalog form): traditional for "zh_hant",
   * simplified for "zh". Text without Han characters, any other code, and any failure of the
   * converter give [text] back.
   */
  fun forModel(
    text: String,
    code: String,
  ): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || text.none(::isHan)) return text
    val converter =
      when (code) {
        TRADITIONAL_CODE -> traditional
        SIMPLIFIED_CODE -> simplified
        else -> null
      } ?: return text
    return synchronized(converter) { converter.transliterate(text) }
  }

  private fun transliterator(id: String): Transliterator? =
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Transliterator.getInstance(id) else null
    } catch (e: IllegalArgumentException) {
      Log.w(TAG, "No $id transliterator on this system", e)
      null
    }

  private fun isHan(c: Char): Boolean = UnicodeScripts.of(c.code) == UnicodeScripts.Script.HAN

  private const val TRADITIONAL_CODE = "zh_hant"
  private const val SIMPLIFIED_CODE = "zh"
}
