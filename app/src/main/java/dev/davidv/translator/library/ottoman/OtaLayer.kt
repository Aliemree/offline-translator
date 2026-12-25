package dev.davidv.translator.library.ottoman

/**
 * The layer the pane shows for an Ottoman book: the original in Arabic script ([ORIG]), the
 * Latin-letter reading ([LATN]) or the present-day Turkish draft ([MODERN]). The names are the
 * values stored in `book_settings.otaLayer`.
 */
enum class OtaLayer {
  ORIG,
  LATN,
  MODERN,
  ;

  companion object {
    /** The layer a book shows before the user picks one: the Latin-letter reading. */
    val DEFAULT = LATN

    /** The stored layer [name], or [DEFAULT] for null and for a name this build does not know. */
    fun of(name: String?): OtaLayer = entries.firstOrNull { it.name == name } ?: DEFAULT
  }
}
