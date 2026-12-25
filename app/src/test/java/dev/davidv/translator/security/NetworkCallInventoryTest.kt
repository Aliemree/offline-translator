package dev.davidv.translator.security

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place in the app's Kotlin sources that opens a network connection, starts a server or
 * points a web view at a URL is listed here with its purpose and trigger. A new call site that is
 * not listed fails the build, so each network path is reviewed and recorded in DECISIONS before it
 * ships. A listed entry that no longer matches any source also fails, keeping the list exact.
 */
class NetworkCallInventoryTest {
  private class Entry(
    val file: String,
    val pattern: String,
    val purpose: String,
    val trigger: String,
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
      Entry("dev/davidv/translator/ui/components/SamplePlayer.kt", "HttpURLConnection", "same sample download", "user tap"),
      Entry(
        "dev/davidv/translator/LegacyTrustAnchors.kt",
        "HttpsURLConnection",
        "installs bundled root certificates for old Android versions; opens no connection",
        "none (configuration only)",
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

  private fun hits(): Set<Pair<String, String>> =
    SourceTree.kotlinFiles
      .flatMap { (path, text) ->
        val code = SourceTree.withoutComments(text)
        patterns.filter { (_, regex) -> regex.containsMatchIn(code) }.map { (name, _) -> path to name }
      }.toSet()

  @Test
  fun everyNetworkCallIsInventoried() {
    val found = hits()
    val listed = inventory.map { it.file to it.pattern }.toSet()
    val unlisted = (found - listed).sortedBy { it.toString() }
    val stale = (listed - found).sortedBy { it.toString() }
    assertTrue(
      "Network call sites missing from the inventory (record purpose and trigger in DECISIONS): $unlisted",
      unlisted.isEmpty(),
    )
    assertTrue("Inventory entries that no longer match any source: $stale", stale.isEmpty())
    assertTrue(inventory.all { it.purpose.isNotBlank() && it.trigger.isNotBlank() })
  }
}
