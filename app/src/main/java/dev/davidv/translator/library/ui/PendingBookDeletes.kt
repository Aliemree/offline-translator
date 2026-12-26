package dev.davidv.translator.library.ui

import dev.davidv.translator.library.LibraryRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Books removed with undo whose removal still waits. Every screen that lists or opens books reads
 * the same [hidden] set, so a book waiting for removal is gone from the library list and from the
 * home screen's "Continue" card alike. [remove] deletes the book for good; it runs after
 * [windowMs] unless [undo] or [finish] comes first. A book stays in [hidden] until [remove] has
 * finished, and [keepForOpen] refuses a book whose removal already runs.
 */
class PendingBookDeletes(
  private val windowMs: Long,
  private val remove: suspend (String) -> Unit,
) {
  private val _hidden = MutableStateFlow<Set<String>>(emptySet())
  private val jobs = ConcurrentHashMap<String, Job>()

  // ConcurrentHashMap.newKeySet needs API 24.
  private val removing: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

  /** Ids of the books waiting for removal. */
  val hidden: StateFlow<Set<String>> = _hidden

  /** Whether [id] waits for removal. */
  fun isPending(id: String): Boolean = jobs.containsKey(id)

  /** Hides [id] and removes it in [scope] after the undo window; false when it already waits. */
  fun hide(
    id: String,
    scope: CoroutineScope,
  ): Boolean {
    if (jobs.containsKey(id)) return false
    _hidden.update { it + id }
    jobs[id] =
      scope.launch {
        delay(windowMs)
        commit(id)
      }
    return true
  }

  /** Keeps [id] when its removal still waits; true when it did. A book already removed stays removed. */
  fun undo(id: String): Boolean {
    jobs.remove(id)?.cancel() ?: return false
    _hidden.update { it - id }
    return true
  }

  /**
   * Called wherever a book is about to be opened: a removal of [id] that still waits is cancelled,
   * so the book stays. False when its removal already runs; the book is then going and must not
   * be opened.
   */
  fun keepForOpen(id: String): Boolean = undo(id) || id !in removing

  /** Removes [id] now, in [scope], when its removal still waits. */
  fun finish(
    id: String,
    scope: CoroutineScope,
  ) {
    val waiting = jobs[id] ?: return
    waiting.cancel()
    scope.launch { commit(id) }
  }

  // [removing] is set before the job is taken, so an open that comes after the job is gone
  // always sees the running removal.
  private suspend fun commit(id: String) {
    removing += id
    if (jobs.remove(id) == null) {
      removing -= id
      return
    }
    try {
      withContext(NonCancellable) { remove(id) }
    } finally {
      removing -= id
      _hidden.update { it - id }
    }
  }

  companion object {
    @Volatile private var shared: PendingBookDeletes? = null

    /** The one set of waiting removals of the app process, shared by the library and home screens. */
    fun shared(
      repository: LibraryRepository,
      windowMs: Long = LibraryViewModel.UNDO_WINDOW_MS,
    ): PendingBookDeletes =
      shared ?: synchronized(this) {
        shared ?: PendingBookDeletes(windowMs) { repository.delete(it) }.also { shared = it }
      }
  }
}
