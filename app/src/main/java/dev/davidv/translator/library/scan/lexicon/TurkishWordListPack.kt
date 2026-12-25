package dev.davidv.translator.library.scan.lexicon

import android.util.Log
import dev.davidv.translator.PackDownloader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uniffi.bindings.WordListInterface
import java.io.File

/**
 * The optional Turkish word list of the handwriting recognizer: every word form of the hunspell-tr
 * dictionary (MIT, built on the TS Corpus word list, CC BY 4.0), folded and stored as an `fst` set. With it installed, a recognized word found in
 * the list is trusted more, a word missing from it is flagged sooner, and the review screen offers
 * listed forms with Turkish letters (`cars` → `çarşı`).
 *
 * The file is only downloaded when the user asks for it, from the project's own release, and the
 * download is checked against the digest table before it is moved into place. Without it every
 * handwriting feature works; only this evidence is missing.
 */
object TurkishWordListPack {
  /**
   * True once the release file at [URL] is published and a fresh download of it has matched the
   * digest table. Until then the app offers no download (it could only fail) and shows the list only
   * when one is already on the device, so it can be deleted. This changes in the commit that records
   * the upload.
   */
  const val RELEASED = false

  const val PACK_ID = "okumahane-wordlist-tr-v1"
  const val URL = "https://github.com/Aliemree/offline-translator/releases/download/wordlist-tr-v1/tr_words_v1.fst"
  const val SIZE_BYTES: Long = 16_050_330L
  const val INSTALL_PATH = "okumahane/wordlist/tr_words_v1.fst"

  /** The installed list under [baseDir], or null unless it is on disk at [sizeBytes]. */
  fun installed(
    baseDir: File,
    sizeBytes: Long = SIZE_BYTES,
  ): File? = File(baseDir, INSTALL_PATH).takeIf { it.isFile && it.length() == sizeBytes }

  /**
   * Downloads the list into [baseDir] through [downloader], which verifies the served bytes against
   * the digest table and moves the file into place only when they match. [url] and [sizeBytes] are
   * the release file's; tests pass a local copy.
   */
  suspend fun download(
    downloader: PackDownloader,
    baseDir: File,
    onProgress: (Long) -> Unit,
    url: String = URL,
    sizeBytes: Long = SIZE_BYTES,
  ) = downloader.downloadFile(url, File(baseDir, INSTALL_PATH), sizeBytes, onProgress)

  /** Removes the installed list; returns true when no list file is left. */
  fun delete(baseDir: File): Boolean {
    val file = File(baseDir, INSTALL_PATH)
    return !file.exists() || file.delete()
  }
}

/**
 * The word list the recognizer and the review screen read, opened from [baseDir] on first use and
 * kept in memory while the installed file stays the same. A new download (another modification time)
 * is opened again; a deleted file gives null at once. A file that does not open as a word list also
 * gives null, so recognition goes on without the list. [release] drops the opened list (about the
 * file's size in native memory) when the system asks the app to trim memory; the next lookup opens
 * it again.
 */
class TurkishWordListStore(
  private val baseDir: () -> File,
  private val open: (String) -> WordListInterface,
  private val sizeBytes: Long = TurkishWordListPack.SIZE_BYTES,
) {
  private var cached: Pair<Long, WordListInterface>? = null
  private val installedFlow = MutableStateFlow<Boolean?>(null)

  /**
   * Whether the list is on disk, as of the last [installed], [refresh] or [delete]; null before the
   * first check. Screens read this instead of the disk.
   */
  val installedState: StateFlow<Boolean?> = installedFlow.asStateFlow()

  /** True when the list is on disk at its release size; [installedState] follows the answer. */
  fun installed(): Boolean = (TurkishWordListPack.installed(baseDir(), sizeBytes) != null).also { installedFlow.value = it }

  /** Checks the disk again for [installedState]; call it off the main thread. */
  fun refresh(): Boolean = installed()

  /**
   * Size in bytes of the list lookups use, 0 when none is installed or the installed file does not
   * open. The recognizer's version carries it, so a page is marked as read with the list only when
   * the list really took part.
   */
  fun usableBytes(): Long = if (get() != null) sizeBytes else 0L

  @Synchronized
  fun get(): WordListInterface? {
    val file = TurkishWordListPack.installed(baseDir(), sizeBytes)
    if (file == null) {
      cached = null
      return null
    }
    val stamp = file.lastModified()
    cached?.let { (openedStamp, list) -> if (openedStamp == stamp) return list }
    return try {
      open(file.path).also { cached = stamp to it }
    } catch (e: Exception) {
      Log.w(TAG, "word list did not open: ${e.javaClass.simpleName}")
      cached = null
      null
    }
  }

  /**
   * Forgets the opened list. A lookup already holding it finishes normally; the native memory is
   * freed once no caller holds it any more.
   */
  @Synchronized
  fun release() {
    cached = null
  }

  /** Removes the installed list and forgets the opened one. */
  @Synchronized
  fun delete(): Boolean {
    cached = null
    return TurkishWordListPack.delete(baseDir()).also { installed() }
  }

  private companion object {
    const val TAG = "TurkishWordList"
  }
}
