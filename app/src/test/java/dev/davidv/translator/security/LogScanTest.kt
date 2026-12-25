package dev.davidv.translator.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release logs never carry book or document content: a `Log` call whose message uses a value
 * named after a title, URI, file name or text runs only under `BuildConfig.DEBUG`. Logcat is
 * readable through bug reports and adb, so a book title or a shared file's URI there leaks what
 * the user reads. Lengths and sizes of such values (`text.length`) are allowed.
 */
class LogScanTest {
  private val logCall = Regex("""\bLog\.[vdiwe]\(""")
  private val identifier = Regex("""[A-Za-z_][A-Za-z0-9_]*""")
  private val camelWord = Regex("""[A-Z]?[a-z0-9]+|[A-Z]+(?![a-z])""")

  /** True for names such as `bookTitle`, `sourceUri`, `fileName` or `text`; `context` is not. */
  internal fun isSensitiveName(name: String): Boolean {
    val words = camelWord.findAll(name).map { it.value.lowercase() }.toList()
    if (words.any { it == "title" || it == "uri" || it == "text" }) return true
    return words.zipWithNext().any { (a, b) -> a == "file" && b == "name" }
  }

  /** Sensitive names used as values in [arguments], ignoring words inside string literals. */
  internal fun sensitiveNames(arguments: String): List<String> {
    // Interpolations stay; plain literal text is dropped.
    val expressions = StringBuilder()
    Regex("""\$\{([^}]*)\}|\$([A-Za-z_][A-Za-z0-9_.?]*)""").findAll(arguments).forEach {
      expressions.append(it.groupValues[1].ifEmpty { it.groupValues[2] }).append(' ')
    }
    expressions.append(Regex(""""(?:[^"\\]|\\.)*"""").replace(arguments, " "))
    val code = expressions.toString()
    return identifier
      .findAll(code)
      .filter { isSensitiveName(it.value) }
      .filterNot { match ->
        val after = code.substring(match.range.last + 1).trimStart()
        after.startsWith(".length") || after.startsWith("?.length") || after.startsWith(".size") ||
          after.startsWith("?.size")
      }.map { it.value }
      .toList()
  }

  private fun argumentsAt(
    code: String,
    open: Int,
  ): String {
    var depth = 0
    var i = open
    while (i < code.length) {
      when (code[i]) {
        '(' -> depth++
        ')' -> {
          depth--
          if (depth == 0) return code.substring(open + 1, i)
        }
      }
      i++
    }
    return code.substring(open + 1)
  }

  /** True when the call sits on a `BuildConfig.DEBUG` line or inside a block opened by one. */
  private fun debugOnly(
    code: String,
    at: Int,
  ): Boolean {
    val lineStart = code.lastIndexOf('\n', at - 1) + 1
    if ("BuildConfig.DEBUG" in code.substring(lineStart, at)) return true
    var depth = 0
    var i = at
    while (i > 0) {
      i--
      when (code[i]) {
        '}' -> depth++
        '{' ->
          if (depth == 0) {
            val start = code.lastIndexOf('\n', i - 1) + 1
            if ("BuildConfig.DEBUG" in code.substring(start, i)) return true
          } else {
            depth--
          }
      }
    }
    return false
  }

  @Test
  fun releaseLogsNeverIncludeTitleUriOrText() {
    val offenders =
      SourceTree.releaseKotlinFiles.flatMap { (path, text) ->
        val code = SourceTree.withoutComments(text)
        logCall.findAll(code).mapNotNull { match ->
          val args = argumentsAt(code, match.range.last)
          // The first argument is the tag.
          val message = args.substringAfter(',', "")
          val names = sensitiveNames(message)
          if (names.isEmpty() || debugOnly(code, match.range.first)) {
            null
          } else {
            "$path:${SourceTree.lineOf(code, match.range.first)} $names"
          }
        }
      }
    assertTrue(
      "Release log lines that print a title, URI, file name or text (drop the value or guard with BuildConfig.DEBUG):\n" +
        offenders.joinToString("\n"),
      offenders.isEmpty(),
    )
  }

  @Test
  fun scannerSeesNamesButNotLengthsOrLiterals() {
    assertEquals(listOf("uri"), sensitiveNames("\"Selected URI: \$uri\""))
    assertEquals(listOf("bookTitle"), sensitiveNames("\"open \${bookTitle}\""))
    assertEquals(listOf("fileName"), sensitiveNames("\"Cancelled \${request.fileName}\""))
    assertEquals(listOf("sourceUri"), sensitiveNames("\"crop: \" + sourceUri, e"))
    assertEquals(emptyList<String>(), sensitiveNames("\"Translating \${text.length} chars\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"len:\${textToTranslate?.length ?: -1}\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"Text too long, uri missing\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"ready \$context\""))
  }
}
