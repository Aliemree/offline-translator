package dev.davidv.translator.security

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place in the app's Kotlin sources that opens a network connection, starts a server or
 * points a web view at a URL is listed here with its purpose and trigger. A new call site that is
 * not listed fails the build, so each network path is reviewed and recorded in DECISIONS before it
 * ships. Each entry pins how many times its pattern occurs in the file, so a second call added to
 * an already listed file fails too, and an entry that no longer matches fails, keeping the list exact.
 */
class NetworkCallInventoryTest {
  private class Entry(
    val file: String,
    val pattern: String,
    val purpose: String,
    val trigger: String,
    val count: Int = 1,
  )

  private val patterns =
    listOf(
      "URL(" to Regex("""\bURL\("""),
      "HttpURLConnection" to Regex("""\bHttpURLConnection\b"""),
      "HttpsURLConnection" to Regex("""\bHttpsURLConnection\b"""),
      "OkHttp" to Regex("""\bOkHttp"""),
      "openConnection(" to Regex("""\bopenConnection\("""),
      "Socket(" to Regex("""\b(Server)?Socket\("""),
      "DatagramSocket" to Regex("""\bDatagramSocket\b"""),
      "startHttpServer(" to Regex("""\bstartHttpServer\("""),
      "loadUrl(" to Regex("""\.loadUrl\("""),
      "loadDataWithBaseURL(" to Regex("""\.loadDataWithBaseURL\("""),
      "DownloadManager.Request" to Regex("""\bDownloadManager\.Request\b"""),
    )

  private val inventory =
    listOf(
      Entry(
        "dev/davidv/translator/PackDownloader.kt",
        "URL(",
        "catalog index, language/voice/OCR/support packs (adblock list included) from the fork release",
        "user taps download, refresh, repair or upgrade",
      ),
      Entry("dev/davidv/translator/PackDownloader.kt", "openConnection(", "same download as above", "user tap"),
      Entry(
        "dev/davidv/translator/ui/components/SamplePlayer.kt",
        "URL(",
        "voice sample before a voice pack is installed",
        "user taps play on a voice sample",
      ),
      Entry("dev/davidv/translator/ui/components/SamplePlayer.kt", "openConnection(", "same sample download", "user tap"),
      Entry("dev/davidv/translator/ui/components/SamplePlayer.kt", "HttpURLConnection", "same sample download", "user tap", 2),
      Entry(
        "dev/davidv/translator/LegacyTrustAnchors.kt",
        "HttpsURLConnection",
        "installs bundled root certificates for old Android versions; opens no connection",
        "none (configuration only)",
        2,
      ),
      Entry(
        "dev/davidv/translator/TranslationApiService.kt",
        "startHttpServer(",
        "LibreTranslate-compatible HTTP server, localhost by default",
        "user turns the server on under Settings > Advanced (off by default)",
      ),
      Entry(
        "dev/davidv/translator/browser/BrowserActivity.kt",
        "loadUrl(",
        "web translator page",
        "user opens a link in the app's browser",
      ),
      Entry(
        "dev/davidv/translator/browser/ReaderController.kt",
        "loadUrl(",
        "returns the web translator to the original page",
        "user leaves reader view in the browser",
      ),
      Entry(
        "dev/davidv/translator/browser/ReaderController.kt",
        "loadDataWithBaseURL(",
        "shows the extracted article with its page as base URL",
        "user turns on reader view in the browser",
      ),
    )

  /** Occurrences of each pattern per shipped source file. */
  private fun hits(): Map<Pair<String, String>, Int> =
    SourceTree.kotlinFiles
      .flatMap { (path, text) ->
        val code = SourceTree.withoutComments(text)
        patterns.mapNotNull { (name, regex) ->
          regex.findAll(code).count().takeIf { it > 0 }?.let { (path to name) to it }
        }
      }.toMap()

  @Test
  fun everyNetworkCallIsInventoried() {
    val found = hits()
    val listed = inventory.associate { (it.file to it.pattern) to it.count }
    val unlisted = (found.keys - listed.keys).sortedBy { it.toString() }
    val stale = (listed.keys - found.keys).sortedBy { it.toString() }
    val changed =
      (found.keys intersect listed.keys)
        .filter { found[it] != listed[it] }
        .map { "$it: source ${found[it]}, inventory ${listed[it]}" }
    assertTrue(
      "Network call sites missing from the inventory (record purpose and trigger in DECISIONS): $unlisted",
      unlisted.isEmpty(),
    )
    assertTrue("Inventory entries that no longer match any source: $stale", stale.isEmpty())
    assertTrue("Network call counts differ from the inventory (review the new call site): $changed", changed.isEmpty())
    assertTrue(inventory.all { it.purpose.isNotBlank() && it.trigger.isNotBlank() })
  }
}
