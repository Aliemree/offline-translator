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
 * The word list the recognizer and the review screen read, opened from [baseDir] on the first lookup
 * and kept in memory while the installed file stays the same. A new download (another modification
 * time or size) is opened again; a deleted file gives null at once. A file that does not open as a
 * word list also gives null, so recognition goes on without the list, and [diskState] reports it as
 * [WordListDisk.DAMAGED]. That verdict is kept for the file's modification time and size, so a
 * damaged file is read once, not on every lookup.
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
  /** Identifies one installed file: a new download changes at least one of these. */
  private data class Stamp(
    val modified: Long,
    val length: Long,
  )

  private class Handle(
    val stamp: Stamp,
    val list: WordListInterface,
  ) {
    var leases = 0
    var retired = false
  }

  private var cached: Handle? = null
  private var verified: Stamp? = null
  private var damaged: Stamp? = null
  private val leased = IdentityHashMap<WordListInterface, Handle>()
  private val diskFlow = MutableStateFlow<WordListDisk?>(null)

  /**
   * The installed list's state as of the last check ([installed], [refresh], [usableBytes], a lease
   * or [delete]); null before the first check. Screens read this instead of the disk.
   */
  val diskState: StateFlow<WordListDisk?> = diskFlow.asStateFlow()

  /**
   * True when the installed list opens and lookups use it. The first check reads the file into
   * memory and keeps it there for lookups, so call it off the main thread.
   */
  fun installed(): Boolean = usableBytes() > 0

  /**
   * Checks the disk again for [diskState] and returns the state; call it off the main thread.
   *
   * With [verify] false only the file is checked: a file not yet known to be damaged counts as
   * [WordListDisk.USABLE] until a lookup or a verifying refresh opens it. With [verify] true a file
   * not yet checked is opened and closed at once, so its verdict is known; the verdict is kept for
   * the file's modification time and size. Neither leaves a list open in memory.
   */
  fun refresh(verify: Boolean = true): WordListDisk {
    while (true) {
      val (file, stamp) =
        synchronized(this) {
          val file = installedFile() ?: return WordListDisk.ABSENT
          val stamp = stampOf(file)
          known(stamp)?.let { return it }
          if (!verify) return WordListDisk.USABLE.also { diskFlow.value = it }
          file to stamp
        }
      // The file is read outside the lock, so a lookup or a memory trim does not wait for it.
      val opened =
        try {
          (open(file.path) as? AutoCloseable)?.close()
          true
        } catch (e: Exception) {
          Log.w(TAG, "word list did not open: ${e.javaClass.simpleName}")
          false
        }
      synchronized(this) {
        val now = installedFile() ?: return WordListDisk.ABSENT
        // A file replaced during the check is checked again.
        if (stampOf(now) == stamp) {
          if (opened) verified = stamp else damaged = stamp
          return (if (opened) WordListDisk.USABLE else WordListDisk.DAMAGED).also { diskFlow.value = it }
        }
      }
    }
  }

  /**
   * The check the app runs on every cold start: it reads only the file's size and modification
   * time, never the list itself, so a start with the list installed costs no 16 MB read.
   */
  fun checkAtStartUp(): WordListDisk = refresh(verify = false)

  /**
   * The word list lookup of the review suggestions. Each word takes one lease through [withList],
   * which is the store's only open path, so there is no separate [installed] check that takes the
   * lock and may read the file first. Without a usable list every word is simply not listed.
   */
  fun suggestionLookup(): WordLookup = WordLookup { word -> withList { list -> list?.contains(word) ?: false } }

  /**
   * Size in bytes of the list lookups use, 0 when none is installed or the installed file does not
   * open. The recognizer's version carries it, so a page is marked as read with the list only when
   * the list really took part.
   */
  fun usableBytes(): Long = if (current(lease = false) != null) sizeBytes else 0L

  /** Leases the list, or null when none is usable; every non-null lease goes back through [done]. */
  fun acquire(): WordListInterface? = current(lease = true)?.list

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
    return TurkishWordListPack.delete(baseDir()).also { current(lease = false) }
  }

  /**
   * The opened list for the file on disk now, opening it when needed, with a lease taken when
   * [lease] is set; updates [diskState]. The file is read outside the lock, so a memory trim or
   * another lookup of an opened list does not wait for the read.
   */
  private fun current(lease: Boolean): Handle? {
    while (true) {
      val (file, stamp) =
        synchronized(this) {
          val file = installedFile() ?: return null
          val stamp = stampOf(file)
          cached?.let { handle ->
            if (handle.stamp == stamp) {
              diskFlow.value = WordListDisk.USABLE
              return handle.also { if (lease) lease(it) }
            }
          }
          release()
          if (damaged == stamp) {
            diskFlow.value = WordListDisk.DAMAGED
            return null
          }
          file to stamp
        }
      val list =
        try {
          open(file.path)
        } catch (e: Exception) {
          Log.w(TAG, "word list did not open: ${e.javaClass.simpleName}")
          null
        }
      synchronized(this) {
        val now = installedFile()
        // A file replaced or deleted during the read is looked at again.
        if (now == null || stampOf(now) != stamp) {
          (list as? AutoCloseable)?.close()
          if (now == null) return null
          continue
        }
        if (list == null) {
          damaged = stamp
          diskFlow.value = WordListDisk.DAMAGED
          return null
        }
        // Another lookup opened the same file meanwhile; its copy is used and this one closed.
        val opened = cached?.takeIf { it.stamp == stamp }
        if (opened != null) (list as? AutoCloseable)?.close()
        val handle =
          opened ?: Handle(stamp, list).also {
            release()
            cached = it
          }
        verified = stamp
        diskFlow.value = WordListDisk.USABLE
        return handle.also { if (lease) lease(it) }
      }
    }
  }

  private fun lease(handle: Handle) {
    handle.leases++
    leased[handle.list] = handle
  }

  /** The installed file, or null after dropping the opened list and reporting [WordListDisk.ABSENT]. */
  private fun installedFile(): File? =
    TurkishWordListPack.installed(baseDir(), sizeBytes) ?: run {
      release()
      diskFlow.value = WordListDisk.ABSENT
      null
    }

  private fun stampOf(file: File) = Stamp(file.lastModified(), file.length())

  /** The verdict already known for [stamp] without reading the file, or null; updates [diskState]. */
  private fun known(stamp: Stamp): WordListDisk? {
    val state =
      when (stamp) {
        cached?.stamp, verified -> WordListDisk.USABLE
        damaged -> WordListDisk.DAMAGED
        else -> return null
      }
    diskFlow.value = state
    return state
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
