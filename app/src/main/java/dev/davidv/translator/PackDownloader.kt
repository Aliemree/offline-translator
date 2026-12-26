/*
 * Copyright (C) 2024 David V
 *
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

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import kotlin.math.max

private const val TAG = "PackDownloader"
internal const val COPY_BUFFER_BYTES = 16 * 1024
private const val MIN_PROGRESS_STEP_BYTES = 128L * 1024

/** Time to open a connection (DNS, TCP and TLS), in milliseconds. */
internal const val CONNECT_TIMEOUT_MS = 30_000

/** Longest wait for the next bytes of a download, in milliseconds. */
internal const val READ_TIMEOUT_MS = 60_000

/** One lock per target file, shared by every [PackDownloader] of the process. */
private val targetLocks = ConcurrentHashMap<String, Mutex>()

// Parallel downloads create shared staging parents at the same moment, and File.mkdirs on Android 6
// gives up when another thread wins that race, leaving the leaf uncreated.
internal fun ensureDirectory(dir: File) {
  if (dir.isDirectory) return
  dir.parentFile?.let(::ensureDirectory)
  if (!dir.mkdir() && !dir.isDirectory) throw IOException("Failed to create directory $dir")
}

/**
 * Fetches one file into a temporary sibling and moves it into place only after its served bytes
 * pass the digest table: a listed file must match its SHA-256, an unlisted one its catalog size.
 * A failed check leaves neither the temporary file nor a new target behind, so a retry starts clean.
 * A connection that is not set up within [connectTimeoutMs], or sends nothing for [readTimeoutMs],
 * ends the download with an exception.
 */
class PackDownloader internal constructor(
  digestSource: () -> PackDigests,
  private val connectTimeoutMs: Int,
  private val readTimeoutMs: Int,
) {
  // Read on the first download rather than at construction, keeping asset I/O off app start.
  private val digests by lazy(digestSource)

  constructor(digestSource: () -> PackDigests) : this(digestSource, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)

  constructor(digests: PackDigests) : this({ digests })

  // With expectedBytes, progress deltas add up to exactly expectedBytes once the file lands.
  suspend fun downloadFile(
    url: String,
    target: File,
    expectedBytes: Long = 0L,
    onProgress: (Long) -> Unit = {},
  ) {
    val reported = download(url, target, gunzip = false, expectedBytes = expectedBytes, onProgress = onProgress)
    if (expectedBytes > 0) onProgress(max(0L, expectedBytes - reported))
  }

  // Returns the bytes reported through onProgress, capped at expectedBytes when it is known. The
  // digest and the size check cover the bytes as served, before gzip decoding.
  suspend fun download(
    url: String,
    target: File,
    gunzip: Boolean,
    expectedBytes: Long,
    onProgress: (Long) -> Unit,
  ): Long =
    withContext(Dispatchers.IO) {
      target.parentFile?.let(::ensureDirectory)
      // Downloads with different ids can fetch the same file (an OCR repair and the OCR quality
      // pack); they run one after the other, so one never truncates the temporary file another is
      // writing and then installs it. ConcurrentMap.getOrPut resolves through putIfAbsent (API 1),
      // so every caller gets the one stored Mutex; computeIfAbsent needs API 24.
      val lock = targetLocks.getOrPut(target.canonicalPath) { Mutex() }
      lock.withLock { downloadUnlocked(url, target, gunzip, expectedBytes, onProgress) }
    }

  private suspend fun downloadUnlocked(
    url: String,
    target: File,
    gunzip: Boolean,
    expectedBytes: Long,
    onProgress: (Long) -> Unit,
  ): Long =
    withContext(Dispatchers.IO) {
      val tempFile = File(target.parentFile, "${target.name}.tmp")
      try {
        val digest = MessageDigest.getInstance("SHA-256")
        val progress = ProgressReporter(expectedBytes, onProgress)
        var served = 0L
        val connection =
          URL(url).openConnection().apply {
            // A stalled TLS handshake or a silent connection fails the download instead of
            // leaving it at the same progress forever; the user can then try again.
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
          }
        connection.getInputStream().use { raw ->
          val counted =
            CountingInputStream(DigestInputStream(raw, digest)) { bytes ->
              served += bytes
              progress.advance(bytes)
            }
          val decoded = if (gunzip) GZIPInputStream(counted) else counted
          try {
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            tempFile.outputStream().use { output ->
              while (true) {
                ensureActive()
                val read = decoded.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
              }
            }
            // Bytes after the gzip trailer are still part of the served file and of its digest.
            while (counted.read(buffer) != -1) ensureActive()
          } finally {
            decoded.close()
          }
        }
        progress.flush()
        verify(url, served, expectedBytes, digest.digest().toHex())
        if (!tempFile.renameTo(target)) {
          throw IOException("Failed to move $tempFile to $target")
        }
        progress.reported
      } finally {
        tempFile.delete()
      }
    }

  private fun verify(
    url: String,
    served: Long,
    expectedBytes: Long,
    actualSha256: String,
  ) {
    // Without a catalog size the table's own size selects the digest, so a listed file is never
    // installed unverified just because the caller did not pass a size.
    val size = if (expectedBytes > 0) expectedBytes else digests.listedSize(url) ?: served
    when (val check = checkDigest(url, size, actualSha256, digests)) {
      DigestCheck.Verified -> Unit
      DigestCheck.Unlisted -> {
        if (expectedBytes > 0 && served != expectedBytes) {
          throw IOException("$url is $served bytes, catalog says $expectedBytes")
        }
        Log.w(TAG, "pack digest unverified (doğrulanmadı): $url")
      }
      is DigestCheck.Mismatch -> {
        Log.e(TAG, "Pack digest mismatch for $url")
        throw PackDigestMismatchException(url)
      }
    }
  }
}

private fun ByteArray.toHex(): String {
  val out = StringBuilder(size * 2)
  for (byte in this) {
    val v = byte.toInt() and 0xff
    out.append(Character.forDigit(v shr 4, 16)).append(Character.forDigit(v and 0x0f, 16))
  }
  return out.toString()
}

private class ProgressReporter(
  private val expectedBytes: Long,
  private val onProgress: (Long) -> Unit,
) {
  private val step = max(MIN_PROGRESS_STEP_BYTES, expectedBytes / 20)
  private var read = 0L
  var reported = 0L
    private set

  fun advance(bytes: Int) {
    read += bytes
    if (read - reported > step) flush()
  }

  fun flush() {
    val target = if (expectedBytes > 0) minOf(read, expectedBytes) else read
    if (target <= reported) return
    onProgress(target - reported)
    reported = target
  }
}

private class CountingInputStream(
  private val inputStream: InputStream,
  private val onRead: (Int) -> Unit,
) : InputStream() {
  override fun read(): Int {
    val byte = inputStream.read()
    if (byte != -1) onRead(1)
    return byte
  }

  override fun read(
    b: ByteArray,
    off: Int,
    len: Int,
  ): Int {
    val bytesRead = inputStream.read(b, off, len)
    if (bytesRead > 0) onRead(bytesRead)
    return bytesRead
  }

  override fun close() = inputStream.close()
}
