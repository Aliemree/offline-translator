/*
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Guards `.github/test-assets.txt`, the pinned list of model files that CI downloads before it
 * builds the androidTest APK. Every row must be verifiable (HTTPS, size, SHA-256) and must land in
 * the androidTest assets folder under a name that folder's `.gitignore` excludes, so a downloaded
 * model can never be committed by accident.
 */
class TestAssetListTest {
  private data class Row(
    val line: Int,
    val sha256: String,
    val size: String,
    val url: String,
    val target: String,
  )

  @Test
  fun everyLineHasHttpsUrlSizeAndLowercaseSha256() {
    val rows = rows()
    assertTrue("test-assets.txt lists no file", rows.isNotEmpty())
    rows.forEach { row ->
      assertTrue("line ${row.line}: SHA-256 must be 64 lowercase hex digits", SHA256.matches(row.sha256))
      val size = row.size.toLongOrNull()
      assertTrue("line ${row.line}: size must be a positive byte count", size != null && size > 0)
      assertTrue("line ${row.line}: URL must use https://", row.url.startsWith("https://") && row.url.length > "https://".length)
    }
  }

  @Test
  fun targetsStayUnderIgnoredDir() {
    val patterns =
      repoFile("$ASSET_DIR/.gitignore")
        .readLines()
        .map(String::trim)
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("!") }
    rows().forEach { row ->
      assertTrue("line ${row.line}: target must be under $ASSET_DIR/", row.target.startsWith("$ASSET_DIR/"))
      val name = row.target.removePrefix("$ASSET_DIR/")
      assertTrue("line ${row.line}: target must be a plain file name", name.isNotEmpty() && '/' !in name && name != "..")
      assertTrue(
        "line ${row.line}: $name is not excluded by $ASSET_DIR/.gitignore",
        patterns.any { globToRegex(it).matches(name) },
      )
    }
  }

  @Test
  fun noDuplicateTargets() {
    val duplicates = rows().groupBy { it.target }.filterValues { it.size > 1 }.keys
    assertEquals("targets listed twice", emptySet<String>(), duplicates)
  }

  private fun rows(): List<Row> =
    repoFile(".github/test-assets.txt")
      .readLines()
      .mapIndexedNotNull { index, raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) return@mapIndexedNotNull null
        assertTrue("line ${index + 1}: '#' is allowed only at the start of a comment line", '#' !in line)
        val fields = line.split(Regex("\\s+"))
        assertEquals("line ${index + 1}: expected <sha256> <size> <url> <target>", 4, fields.size)
        Row(index + 1, fields[0], fields[1], fields[2], fields[3])
      }

  /** Unit tests run from the module directory; the repository root is accepted too. */
  private fun repoFile(path: String): File =
    listOf("../$path", path)
      .map(::File)
      .firstOrNull(File::isFile)
      ?: error("$path not found from ${File(".").absolutePath}")

  /** Supports the `*` and `?` wildcards used by the assets `.gitignore`. */
  private fun globToRegex(glob: String): Regex =
    Regex(
      glob.map { c ->
        when (c) {
          '*' -> "[^/]*"
          '?' -> "[^/]"
          else -> Regex.escape(c.toString())
        }
      }.joinToString(""),
    )

  private companion object {
    const val ASSET_DIR = "app/src/androidTest/assets"
    val SHA256 = Regex("[0-9a-f]{64}")
  }
}
