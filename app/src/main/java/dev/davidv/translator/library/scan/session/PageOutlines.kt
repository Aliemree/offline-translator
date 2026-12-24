package dev.davidv.translator.library.scan.session

import android.graphics.BitmapFactory
import android.util.Log
import dev.davidv.translator.library.data.ScanPageEntity
import dev.davidv.translator.library.scan.engine.ScanEngine
import dev.davidv.translator.library.translate.HeavyWorkQueue
import dev.davidv.translator.library.translate.WorkPriority
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.bindings.QuadDetection
import uniffi.bindings.QuadSource
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import uniffi.translator_align.QuadQuality
import java.io.File

/** What [PageOutlines.findAndStore] did with a page. */
sealed interface OutlineResult {
  /** The outline [detection] of photo [image] was stored; [page] is the updated row. */
  data class Stored(
    val detection: QuadDetection,
    val page: ScanPageEntity,
    val image: File,
  ) : OutlineResult

  /** Nothing was stored: the page is gone, already has an outline, or has a new photo. */
  data object Skipped : OutlineResult

  /** The photo could not be read, so not even a starting outline could be made. */
  data object Unreadable : OutlineResult
}

/**
 * True when the stored outline of this page should be looked at by the user before it is trusted:
 * a detector outline graded Weak or Bad, or the fallback outline, that the user has not set or
 * confirmed ([QUAD_SOURCE_USER]).
 */
fun ScanPageEntity.outlineNeedsCheck(): Boolean {
  val source = quadSource ?: return false
  if (source == QUAD_SOURCE_USER) return false
  return source == QuadSource.FALLBACK.name || quadQuality == QuadQuality.WEAK.name || quadQuality == QuadQuality.BAD.name
}

/**
 * Finds page outlines with [engine] on the heavy-work queue and stores them, with their grade, in the page row. Used
 * by the scanner and by the page editor, so a page whose detection was cut short by a closed
 * scanner still gets an outline. [useModel] says whether the learned detector may run.
 */
class PageOutlines(
  private val repo: ScanRepository,
  private val engine: ScanEngine,
  private val heavy: HeavyWorkQueue,
  private val useModel: () -> Boolean,
) {
  /**
   * Finds the outline of [page]'s photo and stores it, unless the user set an outline meanwhile
   * or the photo was replaced. A detector failure stores the fallback outline ([insetOutline]),
   * which the user is asked to check. Storage errors are thrown. The search waits on the queue at
   * [priority]: the scanner's photo just taken is on screen, the editor's backlog is not.
   */
  suspend fun findAndStore(
    page: ScanPageEntity,
    priority: WorkPriority = WorkPriority(HeavyWorkQueue.PRIORITY_VISIBLE_PAGE),
  ): OutlineResult {
    val session = repo.session(page.sessionId) ?: return OutlineResult.Skipped
    val image = repo.files.original(session, page.originalName)
    val detection =
      try {
        val model = useModel()
        heavy.run(priority) { engine.detectQuad(image.path, model) }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        // Any detector failure, a native one included, leaves the corners to the user.
        Log.w(TAG, "Outline detection failed: ${e.javaClass.simpleName}")
        withContext(Dispatchers.IO) { insetOutline(image) } ?: return OutlineResult.Unreadable
      }
    val stored =
      repo.updatePage(page.id) {
        // An outline found on a photo that has since been replaced does not describe the page.
        if (it.quadSource != null || it.originalName != page.originalName) {
          null
        } else {
          it.copy(
            quadJson = QuadJson.encode(detection.quad),
            quadSource = detection.source.name,
            quadQuality = detection.quality.name,
            processedName = null,
            processedVersion = it.processedVersion + 1,
          )
        }
      } ?: return OutlineResult.Skipped
    return OutlineResult.Stored(detection, stored, image)
  }

  companion object {
    private const val TAG = "PageOutlines"
    private const val INSET = 0.05f

    /**
     * The outline 5 % inside the image edges, graded bad: what the user starts from when no
     * detector could read the image. Null when the image size cannot be read.
     */
    fun insetOutline(image: File): QuadDetection? {
      val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeFile(image.path, options)
      if (options.outWidth <= 0 || options.outHeight <= 0) return null
      val width = options.outWidth.toFloat()
      val height = options.outHeight.toFloat()
      val dx = width * INSET
      val dy = height * INSET
      val quad =
        DocumentQuad(
          topLeft = DocumentPoint(dx, dy),
          topRight = DocumentPoint(width - dx, dy),
          bottomRight = DocumentPoint(width - dx, height - dy),
          bottomLeft = DocumentPoint(dx, height - dy),
        )
      return QuadDetection(quad, QuadSource.FALLBACK, QuadQuality.BAD)
    }
  }
}
