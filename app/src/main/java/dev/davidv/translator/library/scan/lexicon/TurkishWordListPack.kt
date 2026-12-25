package dev.davidv.translator.library.scan.lexicon

import android.util.Log
import dev.davidv.translator.PackDownloader
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uniffi.bindings.WordListInterface
import java.io.File
import java.util.IdentityHashMap

/**
 * The optional Turkish word list of the handwriting recognizer: every word form of the hunspell-tr
 * dictionary (Turkish Data Depository, MIT), folded and stored as an `fst` set. With it installed, a recognized word found in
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

/** What the installed word list file gives lookups. */
enum class WordListDisk {
  /** No list file at the release size. */
  ABSENT,

  /** The file opens as a word list and lookups use it. */
  USABLE,

  /** The file is there at the release size but does not open (damaged); lookups go on without it. */
  DAMAGED,
}

/**
 * The word list the recognizer and the review screen read, opened from [baseDir] on first use and
 * kept in memory while the installed file stays the same. A new download (another modification time)
 * is opened again; a deleted file gives null at once. A file that does not open as a word list also
 * gives null, so recognition goes on without the list, and [diskState] reports it as
 * [WordListDisk.DAMAGED].
 *
 * Callers lease the list with [acquire] and hand it back with [done] (or use [withList]). A list
 * that is replaced, deleted or dropped by [release] is closed as soon as no lease holds it, so its
 * native memory (about the file's size) is freed at once rather than at some later garbage
 * collection. A lookup that holds a lease finishes normally.
 */
class TurkishWordListStore(
  private val baseDir: () -> File,
  private val open: (String) -> WordListInterface,
  private val sizeBytes: Long = TurkishWordListPack.SIZE_BYTES,
) {
  private class Handle(
    val stamp: Long,
    val list: WordListInterface,
  ) {
    var leases = 0
    var retired = false
  }

  private var cached: Handle? = null
  private val leased = IdentityHashMap<WordListInterface, Handle>()
  private val diskFlow = MutableStateFlow<WordListDisk?>(null)

  /**
   * The installed list's state as of the last check ([installed], [refresh], [usableBytes], a lease
   * or [delete]); null before the first check. Screens read this instead of the disk.
   */
  val diskState: StateFlow<WordListDisk?> = diskFlow.asStateFlow()

  /**
   * True when the installed list opens and lookups use it. The first check reads the file into
   * memory, so call it off the main thread.
   */
  fun installed(): Boolean = usableBytes() > 0

  /** Checks the disk again for [diskState]; call it off the main thread. */
  fun refresh(): WordListDisk =
    synchronized(this) {
      current()
      diskFlow.value ?: WordListDisk.ABSENT
    }

  /**
   * Size in bytes of the list lookups use, 0 when none is installed or the installed file does not
   * open. The recognizer's version carries it, so a page is marked as read with the list only when
   * the list really took part.
   */
  fun usableBytes(): Long = if (synchronized(this) { current() } != null) sizeBytes else 0L

  /** Leases the list, or null when none is usable; every non-null lease goes back through [done]. */
  @Synchronized
  fun acquire(): WordListInterface? {
    val handle = current() ?: return null
    handle.leases++
    leased[handle.list] = handle
    return handle.list
  }

  /** Hands back a lease from [acquire]; null is ignored. */
  @Synchronized
  fun done(list: WordListInterface?) {
    val handle = list?.let { leased[it] } ?: return
    handle.leases--
    if (handle.leases == 0) {
      leased.remove(list)
      if (handle.retired) close(handle)
    }
  }

  /** Runs [block] with a leased list (null when none is usable) and hands the lease back after it. */
  inline fun <T> withList(block: (WordListInterface?) -> T): T {
    val list = acquire()
    try {
      return block(list)
    } finally {
      done(list)
    }
  }

  /**
   * Drops the opened list when the system asks the app to trim memory; it is closed now or when the
   * last lease ends, and the next lookup opens the file again.
   */
  @Synchronized
  fun release() {
    cached?.let(::retire)
    cached = null
  }

  /** Removes the installed list and drops the opened one. */
  @Synchronized
  fun delete(): Boolean {
    release()
    return TurkishWordListPack.delete(baseDir()).also { current() }
  }

  /** The opened list for the file on disk now, opening it when needed; updates [diskState]. */
  private fun current(): Handle? {
    val file = TurkishWordListPack.installed(baseDir(), sizeBytes)
    if (file == null) {
      release()
      diskFlow.value = WordListDisk.ABSENT
      return null
    }
    val stamp = file.lastModified()
    cached?.let { handle ->
      if (handle.stamp == stamp) {
        diskFlow.value = WordListDisk.USABLE
        return handle
      }
    }
    release()
    return try {
      Handle(stamp, open(file.path)).also {
        cached = it
        diskFlow.value = WordListDisk.USABLE
      }
    } catch (e: Exception) {
      Log.w(TAG, "word list did not open: ${e.javaClass.simpleName}")
      diskFlow.value = WordListDisk.DAMAGED
      null
    }
  }

  private fun retire(handle: Handle) {
    handle.retired = true
    if (handle.leases == 0) close(handle)
  }

  private fun close(handle: Handle) {
    (handle.list as? AutoCloseable)?.close()
  }

  private companion object {
    const val TAG = "TurkishWordList"
  }
}
