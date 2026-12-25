package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Turkish is the app's main language, so every text the app can show has a Turkish entry: the
 * keys OkumaHane's own screens use, and every other translatable key in the English file,
 * upstream screens included. A Turkish entry keeps the English entry's format arguments, so a
 * formatted message never crashes or drops a value in Turkish.
 */
class StringCoverageTest {
  private fun file(path: String): File =
    listOf(path, "app/$path").map(::File).firstOrNull(File::exists) ?: error("$path not found from ${File(".").absolutePath}")

  private class Entry(
    val translatable: Boolean,
    val texts: List<String>,
  )

  // Strings, plurals and arrays by name; a plural or array keeps the text of every item.
  private fun entries(path: String): Map<String, Entry> {
    val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file(path)).documentElement
    val out = LinkedHashMap<String, Entry>()
    val children = root.childNodes
    for (i in 0 until children.length) {
      val node = children.item(i) as? Element ?: continue
      if (node.tagName !in RESOURCE_TAGS) continue
      val items = node.getElementsByTagName("item")
      val texts = if (items.length == 0) listOf(node.textContent) else (0 until items.length).map { items.item(it).textContent }
      out[node.getAttribute("name")] = Entry(node.getAttribute("translatable") != "false", texts)
    }
    return out
  }

  private val english by lazy { entries("src/main/res/values/strings.xml") }
  private val turkish by lazy { entries("src/main/res/values-tr/strings.xml") }

  // The string and plural keys named in OkumaHane's own source folders.
  private fun keysUsedByOkumaHaneScreens(): Set<String> {
    val base = file("src/main/java/dev/davidv/translator")
    val reference = Regex("""R\.(?:string|plurals)\.(\w+)""")
    return OKUMAHANE_FOLDERS
      .map { File(base, it) }
      .filter(File::isDirectory)
      .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }
      .flatMap { source -> reference.findAll(source.readText()).map { it.groupValues[1] }.toList() }
      .toSortedSet()
  }

  @Test
  fun everyKeyUsedByOkumaHaneScreensHasTurkish() {
    val used = keysUsedByOkumaHaneScreens()
    assertTrue("no OkumaHane string references found", used.size > MIN_EXPECTED_KEYS)
    val missing = used.filter { key -> english[key]?.translatable != false && key !in turkish }
    assertEquals("OkumaHane keys without Turkish", emptyList<String>(), missing)
    val unknown = used.filter { it !in english }
    assertEquals("keys missing from values/strings.xml", emptyList<String>(), unknown)
  }

  @Test
  fun upstreamMissingTurkishKeysListed() {
    val missing = english.filter { (key, entry) -> entry.translatable && key !in turkish }.keys.toList()
    assertEquals("translatable keys without a Turkish entry", emptyList<String>(), missing)
  }

  @Test
  fun turkishKeepsTheEnglishFormatArguments() {
    val mismatched =
      turkish.mapNotNull { (key, tr) ->
        val en = english[key] ?: return@mapNotNull null
        val enArgs = en.texts.flatMap(::formatArguments).toSet()
        val trArgs = tr.texts.flatMap(::formatArguments).toSet()
        key.takeIf { enArgs != trArgs }
      }
    assertEquals("Turkish entries whose format arguments differ from English", emptyList<String>(), mismatched)
  }

  @Test
  fun formatArgumentsIncludeWidthAndPrecision() {
    assertEquals(listOf("%1\$.1f", "%.0f", "%2\$s", "%05d", "%x"), formatArguments("%1\$.1f %.0f %2\$s %05d %x"))
    assertEquals(listOf("%1\$d"), formatArguments("%%%1\$d / 100% done"))
  }

  // The format arguments of [text], with their position, flags, width and precision; an escaped
  // percent sign ("%%") is not one. A space flag is left out so plain text such as "50% done"
  // does not read as an argument.
  private fun formatArguments(text: String): List<String> = PLACEHOLDER.findAll(text.replace("%%", "")).map { it.value }.toList()

  private companion object {
    val PLACEHOLDER = Regex("""%(\d+\$)?[-#+0,(]*\d*(\.\d+)?[sdfx]""")
    val RESOURCE_TAGS = setOf("string", "plurals", "string-array")
    val OKUMAHANE_FOLDERS = listOf("library", "errors", "storage", "licenses")
    const val MIN_EXPECTED_KEYS = 100
  }
}
