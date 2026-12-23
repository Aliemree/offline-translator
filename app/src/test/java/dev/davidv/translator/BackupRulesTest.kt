package dev.davidv.translator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Imported books and the library database hold personal content, so both backup rule files
 * exclude them from every backup path: cloud backup and device transfer on Android 12 and later,
 * Auto Backup on Android 11 and earlier.
 */
class BackupRulesTest {
  private val personalData =
    setOf(
      "database" to "okumahane.db",
      "database" to "okumahane.db-wal",
      "database" to "okumahane.db-shm",
      "database" to "okumahane.db-journal",
      "file" to "books/",
    )

  @Test
  fun dataExtractionRulesExcludeBooksFromCloudBackupAndDeviceTransfer() {
    val root = parse("data_extraction_rules.xml")
    assertEquals("data-extraction-rules", root.tagName)
    for (section in listOf("cloud-backup", "device-transfer")) {
      val elements = root.getElementsByTagName(section)
      assertEquals("one <$section> section", 1, elements.length)
      val rules = elements.item(0) as Element
      assertTrue("<$section> must include nothing explicitly", rules.getElementsByTagName("include").length == 0)
      assertEquals(section, personalData, excludes(rules))
    }
  }

  @Test
  fun fullBackupContentExcludesBooks() {
    val root = parse("backup_rules.xml")
    assertEquals("full-backup-content", root.tagName)
    assertTrue("<full-backup-content> must include nothing explicitly", root.getElementsByTagName("include").length == 0)
    assertEquals(personalData, excludes(root))
  }

  private fun excludes(rules: Element): Set<Pair<String, String>> {
    val nodes = rules.getElementsByTagName("exclude")
    return (0 until nodes.length).mapTo(HashSet()) { i ->
      val exclude = nodes.item(i) as Element
      exclude.getAttribute("domain") to exclude.getAttribute("path")
    }
  }

  /** Unit tests run from the module directory; the repository root is accepted too. */
  private fun parse(name: String): Element {
    val file =
      listOf("src/main/res/xml/$name", "app/src/main/res/xml/$name")
        .map(::File)
        .firstOrNull(File::isFile)
        ?: error("$name not found from ${File(".").absolutePath}")
    return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
  }
}
