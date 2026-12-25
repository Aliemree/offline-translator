package dev.davidv.translator.security

import java.io.File

/**
 * Reads the app's shipped Kotlin and Java sources for the inventory tests. Gradle runs unit tests from the
 * module directory; IDE runs may start at the repository root, so both are tried.
 */
internal object SourceTree {
  val srcDir: File =
    listOf(File("src"), File("app/src"))
      .firstOrNull { File(it, "main/java").isDirectory }
      ?: error("app source directory not found from ${File(".").absolutePath}")

  /** Shipped source sets: main plus every flavour or build-type directory, never test code. */
  private val roots: List<File> =
    srcDir
      .listFiles()
      .orEmpty()
      .filter { it.isDirectory && it.name != "test" && it.name != "androidTest" }
      .map { File(it, "java") }
      .filter(File::isDirectory)

  /** Every shipped Kotlin or Java source, keyed by its package path with '/' separators. */
  val kotlinFiles: Map<String, String> by lazy { read(roots) }

  /** Shipped sources without the debug build type, i.e. what a release build compiles. */
  val releaseKotlinFiles: Map<String, String> by lazy { read(roots.filter { it.parentFile.name != "debug" }) }

  /** Fails on a package path present in two source sets, so neither copy drops out of a scan. */
  private fun read(dirs: List<File>): Map<String, String> {
    val files =
      dirs.flatMap { root ->
        root
          .walkTopDown()
          .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
          .map { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
          .toList()
      }
    val duplicates = files.groupBy({ it.first }, { it }).filterValues { it.size > 1 }.keys
    check(duplicates.isEmpty()) { "same package path in two source sets: $duplicates" }
    return files.toMap()
  }

  /** Source text with comments blanked, keeping offsets and line numbers unchanged. */
  fun withoutComments(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    var inString = false
    while (i < source.length) {
      val c = source[i]
      val next = if (i + 1 < source.length) source[i + 1] else '\u0000'
      when {
        inString -> {
          out.append(c)
          if (c == '\\' && i + 1 < source.length) {
            out.append(next)
            i++
          } else if (c == '"') {
            inString = false
          }
        }
        c == '\'' && (next == '\\' || (i + 2 < source.length && source[i + 2] == '\'')) -> {
          // Character literal such as '"' or '\'': copied whole so its quote does not open a string.
          val end = source.indexOf('\'', i + if (next == '\\') 3 else 2)
          val stop = if (end < 0) source.length - 1 else end
          out.append(source, i, stop + 1)
          i = stop + 1
          continue
        }
        c == '"' -> {
          inString = true
          out.append(c)
        }
        c == '/' && next == '/' -> {
          while (i < source.length && source[i] != '\n') {
            out.append(' ')
            i++
          }
          continue
        }
        c == '/' && next == '*' -> {
          while (i < source.length && !(source[i] == '*' && i + 1 < source.length && source[i + 1] == '/')) {
            out.append(if (source[i] == '\n') '\n' else ' ')
            i++
          }
          if (i < source.length) {
            out.append("  ")
            i += 2
          }
          continue
        }
        else -> out.append(c)
      }
      i++
    }
    return out.toString()
  }

  fun lineOf(
    source: String,
    offset: Int,
  ): Int = source.substring(0, offset).count { it == '\n' } + 1
}
