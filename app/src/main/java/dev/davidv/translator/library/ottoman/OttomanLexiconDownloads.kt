package dev.davidv.translator.library.ottoman

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Why the last lexicon download or check failed, as the language manager names it. */
enum class LexiconFailure {
  /** The pack's files did not match its manifest; it was removed. */
  CORRUPT,

  /** The pack is in a format this app cannot read. */
  UNSUPPORTED,

  /** The download itself failed (network, size or digest of the zip). */
  DOWNLOAD,
}

/** The lexicon pack's download: [progress] while one runs, [failure] of the last one. */
data class LexiconDownload(
  val progress: Float? = null,
  val failure: LexiconFailure? = null,
)

/**
 * Downloads, checks and deletes the Ottoman lexicon pack under [baseDir] in the app's [scope], so a
 * download goes on when the language manager is left and only Cancel stops it. Each install or
 * removal is told to open readers through [changes].
 */
class OttomanLexiconDownloads(
  private val scope: CoroutineScope,
  private val baseDir: File,
  private val download: suspend (url: String, target: File, expectedBytes: Long, onProgress: (Long) -> Unit) -> Unit,
  private val changes: OttomanLexiconChanges,
  private val released: () -> Boolean = { OttomanPacks.lexiconReleased() },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val expectedSha256: String = OttomanPacks.LEX_SHA256,
) {
  private val _state = MutableStateFlow(LexiconDownload())
  val state: StateFlow<LexiconDownload> = _state.asStateFlow()

  private var job: Job? = null

  /** Starts a download unless one runs; nothing happens while the pack is not published. */
  @Synchronized
  fun start() {
    if (job?.isActive == true || !released()) return
    _state.value = LexiconDownload(progress = 0f)
    job =
      scope.launch(ioDispatcher) {
        var done = 0L
        var failure: LexiconFailure? = null
        try {
          OttomanPacks.downloadLexicon(download, baseDir, { delta ->
            done += delta
            _state.value = LexiconDownload(progress = (done.toFloat() / OttomanPacks.LEX_SIZE_BYTES).coerceIn(0f, 1f))
          }, released = true, expectedSha256 = expectedSha256)
        } catch (e: CancellationException) {
          throw e
        } catch (e: LexiconPackException) {
          Log.w(TAG, "Lexicon pack did not check out after download")
          failure = if (e.state == LexiconState.UNSUPPORTED) LexiconFailure.UNSUPPORTED else LexiconFailure.CORRUPT
        } catch (e: Exception) {
          Log.w(TAG, "Lexicon download failed", e)
          failure = LexiconFailure.DOWNLOAD
        } finally {
          _state.value = LexiconDownload(failure = failure)
          changes.changed()
        }
      }
  }

  /** Stops a running download; what was fetched is removed. */
  @Synchronized
  fun cancel() {
    job?.cancel()
  }

  /** Removes the pack and tells open readers. */
  suspend fun delete() {
    withContext(ioDispatcher) { OttomanPacks.deleteLexicon(baseDir) }
    _state.value = LexiconDownload()
    changes.changed()
  }

  /**
   * The pack's state on disk. A pack whose files no longer match its manifest is removed at once
   * and reported as [LexiconFailure.CORRUPT]; the state is then [LexiconState.MISSING].
   */
  suspend fun check(): LexiconState {
    val found = withContext(ioDispatcher) { OttomanPacks.lexiconState(baseDir) }
    if (found != LexiconState.CORRUPT) return found
    withContext(ioDispatcher) { OttomanPacks.deleteLexicon(baseDir) }
    _state.value = LexiconDownload(failure = LexiconFailure.CORRUPT)
    changes.changed()
    return LexiconState.MISSING
  }

  private companion object {
    const val TAG = "OttomanLexicon"
  }
}
