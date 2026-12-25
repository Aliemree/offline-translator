package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The user guide's "Sık sorunlar" table quotes the messages the app shows, so a reader can search
 * the guide for the sentence on the screen. Every quoted message must therefore be the text (or a
 * part of the text) of a Turkish string the app ships; a changed string fails here until the guide
 * quotes the new text.
 */
class UserGuideMessagesTest {
  private fun file(path: String): File =
    listOf(path, "../$path", "app/$path").map(::File).firstOrNull(File::exists) ?: error("$path not found from ${File(".").absolutePath}")

  private fun turkishTexts(): List<String> {
    val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file("src/main/res/values-tr/strings.xml")).documentElement
    val out = ArrayList<String>()
    val children = root.childNodes
    for (i in 0 until children.length) {
      val node = children.item(i) as? Element ?: continue
      val items = node.getElementsByTagName("item")
      if (items.length == 0) out += node.textContent else (0 until items.length).forEach { out += items.item(it).textContent }
    }
    return out.map(::unescape)
  }

  // Android string escapes as they appear on screen.
  private fun unescape(text: String): String = text.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")

  // The quoted messages in the first column of the guide's "Sık sorunlar" table.
  private fun quotedProblemMessages(): List<String> {
    val lines = file("docs/KULLANIM.md").readLines()
    val start = lines.indexOfFirst { it.startsWith("## ") && it.contains("Sık sorunlar") }
    assertTrue("'Sık sorunlar' section not found in docs/KULLANIM.md", start >= 0)
    val section = lines.drop(start + 1).takeWhile { !it.startsWith("## ") }
    val quote = Regex("\"([^\"]+)\"")
    return section
      .filter { it.startsWith("|") && !it.startsWith("|---") }
      .map { row -> row.split("|")[1] }
      .flatMap { cell -> quote.findAll(cell).map { it.groupValues[1] }.toList() }
  }

  @Test
  fun everyMessageQuotedInTheGuideIsAnAppString() {
    val texts = turkishTexts()
    val quoted = quotedProblemMessages()
    assertTrue("too few quoted messages found: $quoted", quoted.size >= MIN_QUOTED)
    val unknown = quoted.filter { message -> texts.none { it.contains(message) } }
    assertEquals("messages quoted in the guide but not shown by the app", emptyList<String>(), unknown)
  }

  private companion object {
    const val MIN_QUOTED = 6
  }
}
