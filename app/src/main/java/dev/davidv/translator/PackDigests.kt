package dev.davidv.translator

import android.content.res.AssetManager
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.IOException

private const val TAG = "PackDigests"
private val SHA256_HEX = Regex("^[0-9a-f]{64}$")

/**
 * SHA-256 digests of pack files as served, keyed by URL. A digest applies only while the catalog
 * still lists the same size for that URL, so a republished file of another size is treated as
 * unlisted rather than as tampered.
 */
class PackDigests(
  private val entries: Map<String, Entry>,
) {
  data class Entry(
    val sizeBytes: Long,
    val sha256: String,
  )

  fun expected(
    url: String,
    sizeBytes: Long,
  ): String? = entries[url]?.takeIf { it.sizeBytes == sizeBytes }?.sha256

  /** The size the table records for url, used when the caller has no catalog size of its own. */
  fun listedSize(url: String): Long? = entries[url]?.sizeBytes

  companion object {
    const val ASSET_NAME = "pack_digests.json"

    /** Throws IllegalArgumentException for a malformed table so a broken asset fails tests, not installs. */
    fun parse(json: String): PackDigests {
      val root = Json.parseToJsonElement(json).jsonObject
      require(root["version"]?.jsonPrimitive?.long == 1L) { "Unsupported pack digest table version" }
      val files = root["files"]?.jsonArray ?: throw IllegalArgumentException("Pack digest table has no files")
      val entries = LinkedHashMap<String, Entry>()
      for (element in files) {
        val file = element.jsonObject
        val url = file["url"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Digest row without url")
        val size = file["sizeBytes"]?.jsonPrimitive?.long ?: throw IllegalArgumentException("Digest row without size")
        val sha = file["sha256"]?.jsonPrimitive?.content ?: throw IllegalArgumentException("Digest row without sha256")
        require(SHA256_HEX.matches(sha)) { "Digest for $url is not 64 lowercase hex digits" }
        require(size > 0) { "Digest row for $url has no size" }
        require(entries.put(url, Entry(size, sha)) == null) { "Duplicate digest row for $url" }
      }
      return PackDigests(entries)
    }

    /** Reads the bundled table; see [loadOrEmpty] for what happens when it is missing or corrupt. */
    fun load(assets: AssetManager): PackDigests = loadOrEmpty { assets.open(ASSET_NAME).bufferedReader().use { it.readText() } }

    /**
     * An unreadable table yields an empty one, so every pack still installs after its catalog size
     * check and is logged as unverified; a broken asset must not stop downloads or the app.
     */
    fun loadOrEmpty(read: () -> String): PackDigests =
      try {
        parse(read())
      } catch (e: Exception) {
        Log.e(TAG, "Pack digest table unreadable; downloads stay unverified", e)
        PackDigests(emptyMap())
      }
  }
}

sealed interface DigestCheck {
  object Verified : DigestCheck

  object Unlisted : DigestCheck

  data class Mismatch(
    val expected: String,
    val actual: String,
  ) : DigestCheck
}

fun checkDigest(
  url: String,
  sizeBytes: Long,
  actualSha256: String,
  table: PackDigests,
): DigestCheck {
  val expected = table.expected(url, sizeBytes) ?: return DigestCheck.Unlisted
  return if (expected == actualSha256) DigestCheck.Verified else DigestCheck.Mismatch(expected, actualSha256)
}

/**
 * A downloaded archive could not be unpacked. Its bytes were already read in full from the
 * server, so an early end here is a damaged file and not a network failure.
 */
class PackArchiveException(
  message: String,
  cause: Throwable,
) : IOException(message, cause)

/** The downloaded bytes of url do not match the digest table; nothing was installed. */
class PackDigestMismatchException(
  val url: String,
) : IOException("Downloaded bytes of $url do not match the pack digest table")
