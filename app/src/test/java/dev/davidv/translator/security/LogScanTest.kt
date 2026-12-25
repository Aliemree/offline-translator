package dev.davidv.translator.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Release logs never carry book, document or browsing content: a log or print call whose message
 * uses a value that names a title, URI, URL, path, file name, text, shared or translated content,
 * a query or an intent runs only inside an `if (BuildConfig.DEBUG)` branch. Logcat is readable
 * through bug reports and adb, so such a value there leaks what the user reads or opens.
 *
 * This is a name deny-list, not proof: a value held under an unrelated name still passes. It
 * catches the common shapes, and lengths and sizes (`text.length`, `textLength`) stay allowed.
 */
class LogScanTest {
  private val logCall =
    Regex("""\bLog\.(?:[vdiwe]|wtf|println)\(|(?<![\w.])println\(|\bSystem\.(?:out|err)\.print(?:ln)?\(""")
  private val stackTrace = Regex("""\.printStackTrace\(""")
  private val identifier = Regex("""[A-Za-z_][A-Za-z0-9_]*""")
  private val camelWord = Regex("""[A-Z]?[a-z0-9]+|[A-Z]+(?![a-z])""")
  private val debugCondition = Regex("""\bif\s*\(\s*BuildConfig\.DEBUG\s*\)""")

  private val sensitiveWords =
    setOf(
      "title", "titles", "uri", "uris", "url", "urls", "path", "paths", "text", "texts", "shared",
      "content", "contents", "query", "queries", "intent", "translated", "translation", "word", "words",
      "str", "prefix", "label",
    )

  /** Members that hold a file name, path or intent payload whatever the receiver is called. */
  private val sensitiveMembers =
    setOf("name", "absolutePath", "canonicalPath", "path", "data", "dataString", "extras", "sourceId", "src")

  private val measureWords = setOf("length", "size", "count")

  /**
   * Reviewed values that match the deny-list but never carry user content: language-pack and
   * catalog download URLs and the pack's install path inside app storage are the same for every
   * user, and the failure log needs them to identify the pack.
   */
  private val reviewedValues: Map<String, Set<String>> =
    mapOf(
      "dev/davidv/translator/PackDownloader.kt" to setOf("url"),
      "dev/davidv/translator/PackInstaller.kt" to setOf("installPath", "url"),
      "dev/davidv/translator/DownloadManager.kt" to setOf("url"),
      "dev/davidv/translator/MigrationGate.kt" to setOf("onnxPath"),
      // Language codes from the AIDL caller, not text.
      "dev/davidv/translator/AidlTranslationService.kt" to setOf("fromLanguageStr", "toLanguageStr"),
      // Fixed developer strings and pack download failures, passed through a `message` parameter.
      "dev/davidv/translator/ui/screens/LiveCameraScreen.kt" to setOf("message"),
      "dev/davidv/translator/library/memory/EngineMemoryGovernor.kt" to setOf("message"),
      "dev/davidv/translator/LanguageStateManager.kt" to setOf("message"),
    )

  /**
   * A whole object or message printed by name: `$message` prints a data class with all its fields
   * and `console.message()` prints page output. A property read on it (`message.mode`) and an
   * exception's `e.message` stay allowed.
   */
  private fun isWholeMessage(
    name: String,
    before: String,
    after: String,
  ): Boolean {
    if (camelWord.findAll(name).none { it.value.lowercase() == "message" }) return false
    return if (before.endsWith(".")) after.startsWith("(") else !after.startsWith(".") && !after.startsWith("?.")
  }

  /** True for names such as `bookTitle`, `sourceUri`, `fileName` or `text`; `context` and `textLength` are not. */
  internal fun isSensitiveName(name: String): Boolean {
    val words = camelWord.findAll(name).map { it.value.lowercase() }.toList()
    if (words.isEmpty() || words.last() in measureWords) return false
    if (words.any { it in sensitiveWords }) return true
    return words.zipWithNext().any { (a, b) -> a == "file" && b == "name" }
  }

  /**
   * [code] with string literal text blanked to spaces, keeping offsets. Interpolated expressions
   * stay; `$name` keeps only the name, because Kotlin ends that form at the first dot, so
   * `"$text.length"` prints the text and is not a length.
   */
  internal fun codeOnly(code: String): String {
    val out = StringBuilder(code)
    var i = 0

    fun blank(
      from: Int,
      to: Int,
    ) {
      for (k in from until minOf(to, code.length)) if (out[k] != '\n') out[k] = ' '
    }

    // Returns the index just past the closing quote of the literal starting at [start].
    fun literal(start: Int): Int {
      val raw = code.startsWith("\"\"\"", start)
      val quote = if (raw) "\"\"\"" else "\""
      var j = start + quote.length
      blank(start, j)
      while (j < code.length) {
        when {
          code.startsWith(quote, j) -> {
            blank(j, j + quote.length)
            return j + quote.length
          }
          !raw && code[j] == '\\' -> {
            blank(j, j + 2)
            j += 2
          }
          code.startsWith("\${", j) -> {
            blank(j, j + 2)
            j += 2
            var depth = 1
            while (j < code.length && depth > 0) {
              when (code[j]) {
                '"' -> {
                  j = literal(j)
                  continue
                }
                '{' -> depth++
                '}' -> depth--
              }
              if (depth == 0) blank(j, j + 1)
              j++
            }
          }
          code[j] == '$' && j + 1 < code.length && (code[j + 1].isLetter() || code[j + 1] == '_') -> {
            blank(j, j + 1)
            j++
            while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '_')) j++
          }
          else -> {
            blank(j, j + 1)
            j++
          }
        }
      }
      return j
    }

    while (i < code.length) {
      val c = code[i]
      when {
        c == '\'' && i + 2 < code.length && (code[i + 1] == '\\' || code[i + 2] == '\'') -> {
          val end = code.indexOf('\'', i + if (code[i + 1] == '\\') 3 else 2)
          val stop = if (end < 0) code.length else end + 1
          blank(i, stop)
          i = stop
        }
        c == '"' -> i = literal(i)
        else -> i++
      }
    }
    return out.toString()
  }

  /** Sensitive values used in [arguments], a log message's source text. */
  internal fun sensitiveNames(arguments: String): List<String> {
    val code = codeOnly(arguments)
    return identifier
      .findAll(code)
      .filter { match ->
        val before = code.substring(0, match.range.first).trimEnd()
        val after = code.substring(match.range.last + 1).trimStart()
        val member = before.endsWith(".") && match.value in sensitiveMembers
        member || isSensitiveName(match.value) || isWholeMessage(match.value, before, after)
      }.filterNot { match ->
        val after = code.substring(match.range.last + 1).trimStart().removePrefix("?").removePrefix("!!")
        // `value::class` prints the type name, never the value.
        after.startsWith("::class") || measureWords.any { after.startsWith(".$it") && !after.startsWith(".${it}Of") }
      }.map { it.value }
      .toList()
  }

  /** Range of the argument list whose `(` is at [open], found on literal-free [code]. */
  private fun argumentsAt(
    code: String,
    open: Int,
  ): IntRange {
    var depth = 0
    var i = open
    while (i < code.length) {
      when (code[i]) {
        '(' -> depth++
        ')' -> {
          depth--
          if (depth == 0) return open + 1 until i
        }
      }
      i++
    }
    return open + 1 until code.length
  }

  /**
   * True when the call at [at] runs only in debug builds: it follows `if (BuildConfig.DEBUG)` on
   * the same line with no `else` in between, or sits in a block opened directly by that condition.
   * A negated condition or an `else` branch is release code.
   */
  internal fun debugOnly(
    code: String,
    at: Int,
  ): Boolean {
    val lineStart = code.lastIndexOf('\n', at - 1) + 1
    val line = code.substring(lineStart, at)
    val inline = debugCondition.findAll(line).lastOrNull()
    if (inline != null && !Regex("""\belse\b""").containsMatchIn(line.substring(inline.range.last + 1))) return true
    var depth = 0
    var i = at
    while (i > 0) {
      i--
      when (code[i]) {
        '}' -> depth++
        '{' ->
          if (depth == 0) {
            val opener = code.substring(maxOf(0, i - 200), i)
            if (Regex("""\bif\s*\(\s*BuildConfig\.DEBUG\s*\)\s*$""").containsMatchIn(opener)) return true
          } else {
            depth--
          }
      }
    }
    return false
  }

  /** Offending log calls in one source file, as `line [names]`. */
  internal fun offenders(
    source: String,
    reviewed: Set<String> = emptySet(),
  ): List<String> {
    val code = codeOnly(SourceTree.withoutComments(source))
    val raw = SourceTree.withoutComments(source)
    val logs =
      logCall.findAll(code).mapNotNull { match ->
        val args = argumentsAt(code, match.range.last)
        // Log.x takes the tag (Log.println also the priority) first; println prints its only argument.
        val skip =
          if (match.value == "Log.println(") {
            2
          } else if (match.value.startsWith("Log.")) {
            1
          } else {
            0
          }
        var from = args.first
        repeat(skip) { from = code.indexOf(',', from).let { if (it < 0 || it > args.last) args.last + 1 else it + 1 } }
        val message = raw.substring(from, args.last + 1)
        val names = sensitiveNames(message) - reviewed
        if (names.isEmpty() || debugOnly(code, match.range.first)) null else "${SourceTree.lineOf(code, match.range.first)} $names"
      }
    val traces =
      stackTrace.findAll(code).mapNotNull { match ->
        if (debugOnly(code, match.range.first)) null else "${SourceTree.lineOf(code, match.range.first)} [printStackTrace]"
      }
    return (logs + traces).toList()
  }

  @Test
  fun releaseLogsNeverIncludeContent() {
    val found =
      SourceTree.releaseKotlinFiles.flatMap { (path, text) ->
        offenders(text, reviewedValues[path].orEmpty()).map { "$path:$it" }
      }
    assertTrue(
      "Release log lines that print a title, URI, URL, path, file name, text or intent " +
        "(drop the value, log a length or id, or wrap in if (BuildConfig.DEBUG)):\n" + found.joinToString("\n"),
      found.isEmpty(),
    )
  }

  @Test
  fun reviewedValuesStillExist() {
    val stale =
      reviewedValues.flatMap { (path, names) ->
        val source = SourceTree.releaseKotlinFiles[path] ?: return@flatMap listOf("$path missing")
        val used = offenders(source).joinToString(" ")
        names.filterNot { Regex("""\b$it\b""").containsMatchIn(used) }.map { "$path: $it" }
      }
    assertEquals("Reviewed log values no longer logged (remove them from reviewedValues)", emptyList<String>(), stale)
  }

  @Test
  fun scannerSeesNamesButNotLengthsOrLiterals() {
    assertEquals(listOf("uri"), sensitiveNames("\"Selected URI: \$uri\""))
    assertEquals(listOf("bookTitle"), sensitiveNames("\"open \${bookTitle}\""))
    assertEquals(listOf("fileName"), sensitiveNames("\"Cancelled \${request.fileName}\""))
    assertEquals(listOf("sourceUri"), sensitiveNames("\"crop: \" + sourceUri, e"))
    assertEquals(listOf("path"), sensitiveNames("\"Translated document to \$path\""))
    assertEquals(listOf("translated"), sensitiveNames("\"translated text: \${result.result.translated}\""))
    assertEquals(listOf("intent"), sensitiveNames("\"Got intent \$intent\""))
    assertEquals(listOf("shared", "url"), sensitiveNames("\"query: \$shared at url=\$url\""))
    assertEquals(listOf("name"), sensitiveNames("\"No document title for \${file.name}\", e"))
    assertEquals(listOf("absolutePath"), sensitiveNames("\"at \${dir.absolutePath}\""))
    assertEquals(listOf("text"), sensitiveNames("\"\$text.length\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"Translating \${text.length} chars\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"len:\${textToTranslate?.length ?: -1}\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"Text too long, uri missing (\$textLength)\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"ready \$context\""))
    assertEquals(emptyList<String>(), sensitiveNames("\"brace { in text ( \$count\""))
  }

  @Test
  fun scannerCatchesKnownLeakShapes() {
    // A data class printed whole carries its fields: paths, file names, URIs and reading text.
    assertEquals(listOf("1 [message]"), offenders("Log.d(T, \"Handle: \$message\")\n"))
    assertEquals(emptyList<String>(), offenders("Log.d(T, \"Handle: \${message::class.simpleName}\")\n"))
    // WebView console output and its script URL.
    assertEquals(
      listOf("1 [message, sourceId]"),
      offenders("Log.i(T, \"\${message.message()} (\${message.sourceId()}:\${message.lineNumber()})\")\n"),
    )
    // Exception text and a field of the message stay allowed.
    assertEquals(emptyList<String>(), offenders("Log.w(T, \"failed: \${e.message}\")\n"))
    assertEquals(emptyList<String>(), offenders("Log.d(T, \"mode \${message.newLaunchMode}\")\n"))
    // A dictionary result names the word the user tapped.
    assertEquals(listOf("1 [foundWord]"), offenders("Log.d(T, \"From lookup got \$foundWord\")\n"))
    assertEquals(listOf("1 [str]"), offenders("Log.d(T, \"lookup \$str\")\n"))
    assertEquals(listOf("1 [forcedPrefix]"), offenders("Log.d(T, \"steer \$forcedPrefix\")\n"))
  }

  @Test
  fun debugGuardMustBeThePositiveCondition() {
    val guarded = "fun a() {\n  if (BuildConfig.DEBUG) {\n    Log.d(T, \"\$uri\")\n  }\n}\n"
    val inline = "fun a() {\n  if (BuildConfig.DEBUG) Log.d(T, \"\$uri\")\n}\n"
    val negated = "fun a() {\n  if (!BuildConfig.DEBUG) {\n    Log.i(T, \"\$uri\")\n  }\n}\n"
    val elseBranch = "fun a() {\n  if (BuildConfig.DEBUG) Log.d(T, \"x\") else Log.i(T, \"\$uri\")\n}\n"
    val elseBlock = "fun a() {\n  if (BuildConfig.DEBUG) {\n    Log.d(T, \"x\")\n  } else {\n    Log.i(T, \"\$uri\")\n  }\n}\n"
    val mentioned = "fun a() {\n  val d = BuildConfig.DEBUG; Log.i(T, \"\$uri\")\n}\n"
    assertEquals(emptyList<String>(), offenders(guarded))
    assertEquals(emptyList<String>(), offenders(inline))
    assertEquals(listOf("3 [uri]"), offenders(negated))
    assertEquals(listOf("2 [uri]"), offenders(elseBranch))
    assertEquals(listOf("5 [uri]"), offenders(elseBlock))
    assertEquals(listOf("2 [uri]"), offenders(mentioned))
  }

  @Test
  fun scannerCoversWtfPrintlnAndStackTraces() {
    assertEquals(listOf("1 [uri]"), offenders("Log.wtf(T, \"\$uri\")\n"))
    assertEquals(listOf("1 [uri]"), offenders("Log.println(Log.INFO, T, \"\$uri\")\n"))
    assertEquals(listOf("1 [text]"), offenders("println(\"got \$text\")\n"))
    assertEquals(listOf("1 [printStackTrace]"), offenders("e.printStackTrace()\n"))
    assertFalse(offenders("Log.d(T, \"paren ) inside \$count\")\n").isNotEmpty())
  }
}
