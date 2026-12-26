package dev.davidv.translator.library.ottoman

import android.content.Context
import android.content.SharedPreferences

/**
 * The reader's Ottoman choices that hold for every book: the layer a book opens in before the user
 * picks one for it ([defaultLayer]), the layer narration reads ([narrationLayer], never the
 * original, which the Turkish voice cannot read), the size of Arabic-script text as a multiple of
 * body text ([fontScale], kept within [MIN_FONT_SCALE]..[MAX_FONT_SCALE]), whether the pane
 * shows the three layers one under another ([stacked]) and whether a page's notes are folded into
 * one row ([notesFolded], folded until the user opens them). A value stored by another build that this
 * build does not know reads as its default.
 */
class OttomanPreferences(
  private val prefs: SharedPreferences,
) {
  var defaultLayer: OtaLayer
    get() = OtaLayer.of(prefs.getString(KEY_DEFAULT_LAYER, null))
    set(value) = prefs.edit().putString(KEY_DEFAULT_LAYER, value.name).apply()

  var narrationLayer: OtaLayer
    get() = narratable(OtaLayer.entries.firstOrNull { it.name == prefs.getString(KEY_NARRATION_LAYER, null) })
    set(value) = prefs.edit().putString(KEY_NARRATION_LAYER, narratable(value).name).apply()

  var fontScale: Float
    get() = clampScale(prefs.getFloat(KEY_FONT_SCALE, DEFAULT_FONT_SCALE))
    set(value) = prefs.edit().putFloat(KEY_FONT_SCALE, clampScale(value)).apply()

  var stacked: Boolean
    get() = prefs.getBoolean(KEY_STACKED, false)
    set(value) = prefs.edit().putBoolean(KEY_STACKED, value).apply()

  var notesFolded: Boolean
    get() = prefs.getBoolean(KEY_NOTES_FOLDED, true)
    set(value) = prefs.edit().putBoolean(KEY_NOTES_FOLDED, value).apply()

  companion object {
    const val MIN_FONT_SCALE = 1f
    const val MAX_FONT_SCALE = 1.6f
    const val DEFAULT_FONT_SCALE = 1.15f

    /** Name of the preferences file; Ottoman choices are kept apart from the app's settings. */
    const val FILE = "ottoman_reader"

    /** The app's Ottoman preferences. */
    fun of(context: Context): OttomanPreferences = OttomanPreferences(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    /** The layer narration reads by default: the present-day draft. */
    val DEFAULT_NARRATION_LAYER = OtaLayer.MODERN

    private const val KEY_DEFAULT_LAYER = "ota_default_layer"
    private const val KEY_NARRATION_LAYER = "ota_narration_layer"
    private const val KEY_FONT_SCALE = "ota_font_scale"
    private const val KEY_STACKED = "ota_stacked"
    private const val KEY_NOTES_FOLDED = "ota_notes_folded"

    /** The size multiple within range; a value that is not a number reads as the default. */
    fun clampScale(value: Float): Float = if (value.isNaN()) DEFAULT_FONT_SCALE else value.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    private fun narratable(layer: OtaLayer?): OtaLayer = if (layer == null || layer == OtaLayer.ORIG) DEFAULT_NARRATION_LAYER else layer
  }
}
