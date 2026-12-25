package dev.davidv.translator.library.scan.session

import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.data.ScanSessionEntity
import java.io.File

/**
 * Where the files of scan sessions live.
 *
 * A session's working files are under `root/<sessionId>/`: originals `orig_<id>.jpg`, processed
 * pages `proc_<id>_v<processedVersion>.(jpg|png)` (see [processedName]) and recognition results
 * `rec_<id>_v<processedVersion>.json` (see [recognitionName]). Once a session is exported
 * with "keep originals" its originals and recognition results move to `books/<bookId>_orig/` and
 * are deleted together with the book; its processed pages are not kept and are made again from
 * the originals when needed. [original] and [recognition] therefore resolve by the session's
 * book link, and during the move they find a file in whichever directory holds it.
 *
 * Every name must be a plain file name, so no lookup can leave these directories.
 */
class ScanFiles(
  val root: File,
  private val booksDir: File,
) {
  fun sessionDir(sessionId: String): File = File(root, plainName(sessionId))

  /**
   * Marker in a draft's directory that says its last export was cut off when the app's process
   * ended. It outlives later starts of the app until the export screen has told the user.
   */
  fun exportCutOffMarker(sessionId: String): File = File(sessionDir(sessionId), EXPORT_CUT_OFF_NAME)

  /** Directory of the originals kept with library book [bookId]. */
  fun originalsDir(bookId: String): File = File(booksDir, plainName(bookId) + ORIGINALS_SUFFIX)

  fun original(
    session: ScanSessionEntity,
    name: String,
  ): File = keptFile(session, name)

  fun processed(
    sessionId: String,
    name: String,
  ): File = File(sessionDir(sessionId), plainName(name))

  fun recognition(
    session: ScanSessionEntity,
    name: String,
  ): File = keptFile(session, name)

  /** Book ids that have an originals directory under the books directory. */
  internal fun originalsDirs(): List<Pair<String, File>> =
    booksDir
      .listFiles()
      .orEmpty()
      .filter { it.isDirectory && it.name.endsWith(ORIGINALS_SUFFIX) }
      .map { it.name.removeSuffix(ORIGINALS_SUFFIX) to it }

  private fun keptFile(
    session: ScanSessionEntity,
    name: String,
  ): File {
    val inSession = File(sessionDir(session.id), plainName(name))
    val bookId = session.bookId ?: return inSession
    val kept = File(originalsDir(bookId), plainName(name))
    return if (!kept.exists() && inSession.exists()) inSession else kept
  }

  companion object {
    const val ORIGINAL_PREFIX = "orig_"
    const val PROCESSED_PREFIX = "proc_"
    const val RECOGNITION_PREFIX = "rec_"
    const val PART_SUFFIX = ".part"
    const val ORIGINALS_SUFFIX = "_orig"
    const val EXPORT_CUT_OFF_NAME = "export_cut_off"

    /**
     * Name of the processed image of page [pageId] made with settings version [processedVersion].
     * Every processing run must write to a name of its own: a run whose settings went out of date
     * still finishes writing, and under a shared name it would overwrite the current result.
     */
    fun processedName(
      pageId: String,
      processedVersion: Int,
      extension: String,
    ): String = plainName("$PROCESSED_PREFIX${pageId}_v$processedVersion.$extension")

    /**
     * Name of the recognition of page [pageId] read from its processed image of settings version
     * [processedVersion]. A recognition is used only under the name of the current version, so
     * words read from an earlier image never land on a new one.
     */
    fun recognitionName(
      pageId: String,
      processedVersion: Int,
    ): String = plainName("$RECOGNITION_PREFIX${pageId}_v$processedVersion.json")

    /**
     * Whether [page] has finished recognized words stored under the name of its current processed
     * image, the only words the review and the exporter use.
     */
    fun hasCurrentRecognition(page: ScanPageEntity): Boolean =
      page.recognitionStatus == RecognitionStatus.DONE.name &&
        page.recognitionName == recognitionName(page.id, page.processedVersion)

    private fun plainName(name: String): String {
      require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name) {
        "Not a plain file name"
      }
      return name
    }
  }
}
