package dev.davidv.translator

import java.net.URI
import java.net.URISyntaxException

/** Whether [url] can be the catalog index address: an http(s) address with a host, ending in .json. */
fun isValidCatalogUrl(url: String): Boolean {
  val uri =
    try {
      URI(url.trim())
    } catch (e: URISyntaxException) {
      return false
    }
  val scheme = uri.scheme?.lowercase()
  return (scheme == "https" || scheme == "http") &&
    !uri.host.isNullOrEmpty() &&
    uri.path.orEmpty().lowercase().endsWith(".json")
}
