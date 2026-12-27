package dev.davidv.translator.library.text

import android.os.Build
import androidx.annotation.RequiresApi

/**
 * The Unicode scripts the text code tells apart. [Character.UnicodeScript] needs API 24 and the app
 * runs on API 23, so [of] reads the script from API 24 on and from fixed code point ranges below it.
 * The two agree on every letter in the Basic Multilingual Plane (see UnicodeScriptsTest); the ranges
 * cover the Unicode 13 to 15 tables, since each JDK reads its own Unicode version.
 */
internal object UnicodeScripts {
  enum class Script { LATIN, HAN, HIRAGANA, KATAKANA, BOPOMOFO, HANGUL, ARABIC, THAI, LAO, KHMER, MYANMAR, OTHER }

  fun of(codePoint: Int): Script = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) fromScript(codePoint) else fromRanges(codePoint)

  @RequiresApi(Build.VERSION_CODES.N)
  internal fun fromScript(codePoint: Int): Script =
    when (Character.UnicodeScript.of(codePoint)) {
      Character.UnicodeScript.LATIN -> Script.LATIN
      Character.UnicodeScript.HAN -> Script.HAN
      Character.UnicodeScript.HIRAGANA -> Script.HIRAGANA
      Character.UnicodeScript.KATAKANA -> Script.KATAKANA
      Character.UnicodeScript.BOPOMOFO -> Script.BOPOMOFO
      Character.UnicodeScript.HANGUL -> Script.HANGUL
      Character.UnicodeScript.ARABIC -> Script.ARABIC
      Character.UnicodeScript.THAI -> Script.THAI
      Character.UnicodeScript.LAO -> Script.LAO
      Character.UnicodeScript.KHMER -> Script.KHMER
      Character.UnicodeScript.MYANMAR -> Script.MYANMAR
      else -> Script.OTHER
    }

  /**
   * The script of [codePoint] from fixed code point ranges, for API 23. Covers the tracked scripts in
   * the Basic Multilingual Plane and the main supplementary Han, kana and Arabic ranges.
   */
  internal fun fromRanges(codePoint: Int): Script {
    if (Character.getType(codePoint) == Character.UNASSIGNED.toInt()) return Script.OTHER
    return RANGES.firstOrNull { (_, ranges) -> ranges.any { codePoint in it } }?.first ?: Script.OTHER
  }

  private val RANGES: List<Pair<Script, List<IntRange>>> =
    listOf(
      Script.LATIN to
        listOf(
          0x0041..0x005A, 0x0061..0x007A, 0x00AA..0x00AA, 0x00BA..0x00BA, 0x00C0..0x00D6, 0x00D8..0x00F6,
          0x00F8..0x02B8, 0x02E0..0x02E4, 0x1D00..0x1D25, 0x1D2C..0x1D5C, 0x1D62..0x1D65, 0x1D6B..0x1D77,
          0x1D79..0x1DBE, 0x1E00..0x1EFF, 0x2071..0x2071, 0x207F..0x207F, 0x2090..0x209C, 0x212A..0x212B,
          0x2132..0x2132, 0x214E..0x214E, 0x2160..0x2188, 0x2C60..0x2C7F, 0xA722..0xA787, 0xA78B..0xA7FF,
          0xAB30..0xAB5A, 0xAB5C..0xAB64, 0xAB66..0xAB69, 0xFB00..0xFB06, 0xFF21..0xFF3A, 0xFF41..0xFF5A,
        ),
      Script.HAN to
        listOf(
          0x2E80..0x2FD5, 0x3005..0x3005, 0x3007..0x3007, 0x3021..0x3029, 0x3038..0x303B, 0x3400..0x4DBF,
          0x4E00..0x9FFF, 0xF900..0xFAFF, 0x20000..0x2FA1F, 0x30000..0x323AF,
        ),
      Script.HIRAGANA to listOf(0x3041..0x3096, 0x309D..0x309F, 0x1B001..0x1B11F, 0x1B132..0x1B132, 0x1B150..0x1B152),
      Script.KATAKANA to
        listOf(
          0x30A1..0x30FA, 0x30FD..0x30FF, 0x31F0..0x31FF, 0x32D0..0x32FE, 0x3300..0x3357, 0xFF66..0xFF6F,
          0xFF71..0xFF9D, 0x1AFF0..0x1AFFE, 0x1B000..0x1B000, 0x1B120..0x1B122, 0x1B155..0x1B155, 0x1B164..0x1B167,
        ),
      Script.BOPOMOFO to listOf(0x02EA..0x02EB, 0x3105..0x312F, 0x31A0..0x31BF),
      Script.HANGUL to
        listOf(
          0x1100..0x11FF, 0x302E..0x302F, 0x3131..0x318E, 0x3200..0x321E, 0x3260..0x327E, 0xA960..0xA97C,
          0xAC00..0xD7FB, 0xFFA0..0xFFDC,
        ),
      Script.ARABIC to
        listOf(
          0x0600..0x0604, 0x0606..0x060B, 0x060D..0x061A, 0x061C..0x061E, 0x0620..0x063F, 0x0641..0x064A,
          0x0656..0x066F, 0x0671..0x06DC, 0x06DE..0x06FF, 0x0750..0x077F, 0x0870..0x088E, 0x0890..0x0891,
          0x0898..0x08E1, 0x08E3..0x08FF, 0xFB50..0xFD3D, 0xFD40..0xFDFF, 0xFE70..0xFE74, 0xFE76..0xFEFC,
          0x10E60..0x10E7E, 0x10EC2..0x10EFF, 0x1EE00..0x1EEFF,
        ),
      Script.THAI to listOf(0x0E01..0x0E3A, 0x0E40..0x0E5B),
      Script.LAO to listOf(0x0E81..0x0EDF),
      Script.KHMER to listOf(0x1780..0x17FF, 0x19E0..0x19FF),
      Script.MYANMAR to listOf(0x1000..0x109F, 0xA9E0..0xA9FE, 0xAA60..0xAA7F),
    )
}
