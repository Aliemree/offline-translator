package dev.davidv.translator.library

import java.util.Locale

private val WEB_TITLE_SEPARATOR = Regex("\\s+[|·]\\s+")
private val WHITESPACE = Regex("\\s+")
private val FILE_SEPARATORS = Regex("_+|(?<=[a-z0-9])-(?=[a-z0-9])")
private val EDITOR_FILE_SUFFIX = Regex("\\.(pdf|docx?|odt|rtf|txt|indd|qxd|tex|html?)$", RegexOption.IGNORE_CASE)
private val PLACEHOLDER_TITLES = setOf("untitled", "unknown", "title", "document", "belge", "başlıksız", "adsız")
private val ISO_LANGUAGES: Set<String> = Locale.getISOLanguages().toSet()
private const val MAX_TITLE_CHARS = 160

/** The frame Project Gutenberg sets around a title: "The Project Gutenberg eBook of <title>, by <author>". */
private val GUTENBERG_PREFIX = Regex("^The Project Gutenberg e-?Book,? of\\s+", RegexOption.IGNORE_CASE)
private val GUTENBERG_AUTHOR = Regex(",?\\s+by\\s+[^,]+$")

/** Directional marks that a title may carry at its ends. */
private const val DIRECTION_MARKS = "\u200E\u200F\u061C"

/**
 * Title stored for a newly imported book: the document's own title when it has a usable one,
 * otherwise a readable form of the file name, otherwise [fallback].
 */
fun importTitle(
  metadataTitle: String?,
  displayName: String?,
  fallback: String,
): String = cleanMetadataTitle(metadataTitle) ?: humanizeFileName(displayName).ifBlank { fallback }

/**
 * Title as shown on screen. A title that still looks like a file name (one word joined by
 * underscores, as stored for books imported before titles were cleaned) is shown in its
 * readable form; any other title is shown as stored.
 */
fun displayTitle(stored: String): String {
  val trimmed = withoutGutenbergFrame(stored.trim())
  return if (looksLikeFileName(trimmed)) humanizeFileName(trimmed).ifBlank { trimmed } else trimmed
}

/**
 * The document title, or null when it is missing or carries no name: a placeholder such as
 * "Untitled", or an editor file name such as "report.docx". A trailing web site name after a
 * " | " separator, as printed by browsers ("Title | Project Gutenberg"), is dropped.
 */
internal fun cleanMetadataTitle(raw: String?): String? {
  val collapsed = raw?.replace(WHITESPACE, " ")?.trim().orEmpty()
  val withoutSite = collapsed.split(WEB_TITLE_SEPARATOR).first().trim()
  val withoutEditor = withoutGutenbergFrame(withoutSite.removePrefix("Microsoft Word - ").trim())
  return withoutEditor.takeIf { title ->
    title.length >= 2 &&
      title.lowercase(Locale.ROOT) !in PLACEHOLDER_TITLES &&
      !EDITOR_FILE_SUFFIX.containsMatchIn(title) &&
      title.any(Char::isLetter)
  }?.take(MAX_TITLE_CHARS)
}

/**
 * Readable title from a file name: no extension, separators as spaces, a leading language code
 * such as "en_" dropped when at least two words follow, and every word capitalized when the
 * name has no capitals of its own. "en_jekyll_hyde_stevenson.pdf" becomes
 * "Jekyll Hyde Stevenson".
 */
internal fun humanizeFileName(fileName: String?): String {
  val base = fileName?.trim().orEmpty().replace(EDITOR_FILE_SUFFIX, "")
  val words = base.split(FILE_SEPARATORS).flatMap { it.split(WHITESPACE) }.filter { it.isNotBlank() }
  if (words.isEmpty()) return ""
  val prefix = words.first().lowercase(Locale.ROOT)
  val hasLanguagePrefix = words.size >= 3 && prefix.length == 2 && prefix in ISO_LANGUAGES
  val titleWords = if (hasLanguagePrefix) words.drop(1) else words
  val locale = if (hasLanguagePrefix && prefix in setOf("tr", "az")) Locale.forLanguageTag(prefix) else Locale.ROOT
  val capitalize = titleWords.none { word -> word.any(Char::isUpperCase) }
  return titleWords.joinToString(" ") { word ->
    if (capitalize) word.replaceFirstChar { it.titlecase(locale) } else word
  }
}

/**
 * [title] without the Project Gutenberg frame: the "The Project Gutenberg eBook of" prefix and,
 * only after that prefix, the closing ", by <author>". Any other title is returned as it is.
 */
internal fun withoutGutenbergFrame(title: String): String {
  val prefix = GUTENBERG_PREFIX.find(title) ?: return title
  val rest = title.substring(prefix.range.last + 1)
  val short = rest.replace(GUTENBERG_AUTHOR, "").trim { it.isWhitespace() || it in DIRECTION_MARKS }
  return short.ifBlank { title }
}

private fun looksLikeFileName(title: String): Boolean = title.isNotEmpty() && title.none(Char::isWhitespace) && '_' in title
