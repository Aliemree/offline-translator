package dev.davidv.translator.library.narration.audio

/**
 * Maps output frame positions to the segment being heard.
 *
 * Each segment is marked once, at the cumulative frame where its first PCM sample was written, so
 * every frame from that mark up to the next mark belongs to it however many chunks it was written
 * in. Positions are in the frame domain of [AudioSink.headFrames], which is why lookups take the
 * playback head and never a synthesis position. Thread-safe: the writer marks while the UI polls.
 */
class FrameTimeline {
  private var ids = arrayOfNulls<String>(INITIAL_CAPACITY)
  private var starts = LongArray(INITIAL_CAPACITY)
  private var size = 0
  private var baseFrame = 0L

  /** Increases on every [reset], so a reader can tell marks of different output epochs apart. */
  @get:Synchronized
  var epoch: Int = 0
    private set

  /** Drops all marks and starts a new epoch whose marks begin at or after [baseFrame]. */
  @Synchronized
  fun reset(baseFrame: Long) {
    ids.fill(null, 0, size)
    size = 0
    this.baseFrame = baseFrame
    epoch++
  }

  /**
   * Records that [segmentId] starts at [startFrame].
   *
   * @throws IllegalArgumentException when [startFrame] is below the previous mark or the epoch base.
   */
  @Synchronized
  fun mark(
    segmentId: String,
    startFrame: Long,
  ) {
    val floor = if (size == 0) baseFrame else starts[size - 1]
    require(startFrame >= floor) { "Mark $startFrame is below $floor" }
    if (size == starts.size) {
      starts = starts.copyOf(size * 2)
      ids = ids.copyOf(size * 2)
    }
    ids[size] = segmentId
    starts[size] = startFrame
    size++
  }

  /** The segment heard at [headFrame], or null before the first mark of this epoch. */
  @Synchronized
  fun segmentAt(headFrame: Long): String? {
    val index = lastIndexAtOrBefore(headFrame)
    return if (index < 0) null else ids[index]
  }

  /** The first start frame recorded for [segmentId] in this epoch. */
  @Synchronized
  fun startOf(segmentId: String): Long? {
    for (i in 0 until size) {
      if (ids[i] == segmentId) return starts[i]
    }
    return null
  }

  /** Index of the last mark with start <= [frame], so equal starts resolve to the later mark. */
  private fun lastIndexAtOrBefore(frame: Long): Int {
    var low = 0
    var high = size - 1
    var found = -1
    while (low <= high) {
      val mid = (low + high) ushr 1
      if (starts[mid] <= frame) {
        found = mid
        low = mid + 1
      } else {
        high = mid - 1
      }
    }
    return found
  }

  private companion object {
    const val INITIAL_CAPACITY = 64
  }
}
