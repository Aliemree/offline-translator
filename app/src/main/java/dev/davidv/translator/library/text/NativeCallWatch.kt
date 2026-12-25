package dev.davidv.translator.library.text

import android.graphics.Bitmap
import java.io.File

/**
 * Observes one native text call (extraction, outline, OCR) for its real lifetime.
 *
 * [started] runs on the thread that makes the native call, right before it; [ended] runs on the
 * same thread once the call returns or throws. A call that is refused or dropped before it starts
 * reports neither. A caller that stops waiting (time limit, interruption) does not end the watch:
 * native code cannot be stopped, so the watch stays open until the native call itself returns.
 */
interface NativeCallWatch {
  fun started()

  /** [completed] is true when the native call returned a result, false when it threw. */
  fun ended(completed: Boolean)
}

/** Runs [block] on this thread between [NativeCallWatch.started] and [NativeCallWatch.ended]. */
internal fun <T> NativeCallWatch.around(block: () -> T): T {
  started()
  var completed = false
  try {
    return block().also { completed = true }
  } finally {
    ended(completed)
  }
}

/**
 * [BookEngine.pageLayouts] under [watch]. A [TimeLimitedBookEngine] reports the watch from its
 * worker thread, so it outlives a caller that timed out; any other engine runs the call on this
 * thread and reports around it.
 */
fun BookEngine.watchedPageLayouts(
  file: File,
  indices: List<Int>,
  watch: NativeCallWatch?,
): List<RawPageLayout> =
  when {
    watch == null -> pageLayouts(file, indices)
    this is TimeLimitedBookEngine -> pageLayouts(file, indices, watch)
    else -> watch.around { pageLayouts(file, indices) }
  }

/** [BookEngine.outline] under [watch]; see [watchedPageLayouts]. */
fun BookEngine.watchedOutline(
  file: File,
  watch: NativeCallWatch?,
): List<BookOutlineEntry> =
  when {
    watch == null -> outline(file)
    this is TimeLimitedBookEngine -> outline(file, watch)
    else -> watch.around { outline(file) }
  }

/** [BookEngine.ocrLines] under [watch]; see [watchedPageLayouts]. */
fun BookEngine.watchedOcrLines(
  bitmap: Bitmap,
  languageCode: String?,
  models: OcrModelPaths?,
  watch: NativeCallWatch?,
): List<OcrTextLine> =
  when {
    watch == null -> ocrLines(bitmap, languageCode, models)
    this is TimeLimitedBookEngine -> ocrLines(bitmap, languageCode, models, watch)
    else -> watch.around { ocrLines(bitmap, languageCode, models) }
  }
