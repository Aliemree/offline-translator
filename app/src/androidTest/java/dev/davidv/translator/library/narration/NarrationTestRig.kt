package dev.davidv.translator.library.narration

import android.content.Context
import dev.davidv.translator.PcmAudio
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.ImportResult
import dev.davidv.translator.library.TestPdfs
import dev.davidv.translator.library.data.BookSettingsEntity
import dev.davidv.translator.library.data.OkumaHaneDatabase
import dev.davidv.translator.library.narration.audio.AudioSink
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Replaces every sample of a sentence with a tag that names it, keeping the chunk sizes of
 * [inner]. Tags are given in order of first synthesis, starting at 1, so the PCM written to a sink
 * tells which sentence each frame belongs to.
 */
class TaggingSynth(
  private val inner: NarrationSynth,
) : NarrationSynth {
  private val tags = LinkedHashMap<String, Short>()

  fun tagOf(text: String): Short? = synchronized(tags) { tags[text] }

  fun textOf(tag: Short): String? = synchronized(tags) { tags.entries.firstOrNull { it.value == tag }?.key }

  override suspend fun synthesize(
    text: String,
    language: String,
    voice: NarrationVoice,
    speed: Float,
  ): List<PcmAudio> {
    val tag = synchronized(tags) { tags.getOrPut(text) { (tags.size + 1).toShort() } }
    return inner.synthesize(text, language, voice, speed).map { chunk ->
      PcmAudio(chunk.sampleRate, ShortArray(chunk.pcmSamples.size) { tag })
    }
  }
}

/** Frames `[start, end)` of the output hold the sentence tagged [tag]. */
data class TaggedRange(
  val start: Long,
  val end: Long,
  val tag: Short,
)

/**
 * One read of the playback head. [epoch] counts the flushes before it; [tag] is the sentence whose
 * frame is at [head]; [activeBefore] is the spoken text of the sentence the narration state
 * highlighted when the read began, which the poll before it set.
 */
data class HeadRead(
  val epoch: Int,
  val head: Long,
  val written: Long,
  val playing: Boolean,
  val tag: Short?,
  val activeBefore: String?,
)

/** The sample value of audio no synth tagged: tags start at 1. */
private const val UNTAGGED: Short = 0

/**
 * Wraps a sink and records what was written where, in the head's own frame numbers, and every head
 * read. A flush starts a new epoch: the written frames are dropped and the next head read, which
 * the engine makes right after the flush, is where the new epoch's frames start.
 *
 * [active] reports the spoken text of the sentence the app highlights now; it is called at the
 * start of every head read and before every flush.
 */
class RecordingSink(
  private val inner: AudioSink,
  private val active: () -> String?,
) : AudioSink {
  override val sampleRate: Int get() = inner.sampleRate

  private val lock = Any()
  private val ranges = ArrayList<TaggedRange>()
  private val reads = ArrayList<HeadRead>()
  private var written = 0L
  private var epoch = 0
  private var awaitingBase = false
  private var playing = false

  /** The tagged ranges written since the last flush. */
  fun ranges(): List<TaggedRange> = synchronized(lock) { ranges.toList() }

  /** Every head read so far. */
  fun reads(): List<HeadRead> = synchronized(lock) { reads.toList() }

  fun epoch(): Int = synchronized(lock) { epoch }

  /** The head the last read returned, or 0 before any read. */
  fun lastHead(): Long = synchronized(lock) { reads.lastOrNull()?.head ?: 0L }

  // The tag of the frame at head: the frame about to play, or the last one written when the output has run dry.
  private fun tagAt(head: Long): Short? {
    val frame = if (head >= written) written - 1 else head
    return ranges.firstOrNull { frame >= it.start && frame < it.end }?.tag
  }

  /** The first frame of [tag] in the current epoch, or null when none was written. */
  fun startOf(tag: Short): Long? = synchronized(lock) { ranges.firstOrNull { it.tag == tag }?.start }

  override fun write(
    pcm: ShortArray,
    offset: Int,
    length: Int,
  ): Int {
    synchronized(lock) {
      val count = inner.write(pcm, offset, length)
      if (count > 0) {
        val last = ranges.lastOrNull()
        // Silence the engine adds after a paragraph's last sentence carries no tag; it belongs to
        // the sentence written just before it.
        val tag = if (pcm[offset] == UNTAGGED && last != null && last.end == written) last.tag else pcm[offset]
        if (last != null && last.tag == tag && last.end == written) {
          ranges[ranges.size - 1] = last.copy(end = written + count)
        } else {
          ranges += TaggedRange(written, written + count, tag)
        }
        written += count
      }
      return count
    }
  }

  override fun play() {
    synchronized(lock) {
      inner.play()
      playing = true
    }
  }

  override fun pause() {
    synchronized(lock) {
      inner.pause()
      playing = false
    }
  }

  override fun flush() {
    // A highlight change made by the last poll is recorded against the epoch it was made in.
    active()
    synchronized(lock) {
      inner.flush()
      ranges.clear()
      epoch++
      awaitingBase = true
    }
  }

  override fun headFrames(): Long {
    val before = active()
    synchronized(lock) {
      val head = inner.headFrames()
      if (awaitingBase) {
        awaitingBase = false
        written = head
      }
      reads += HeadRead(epoch, head, written, playing, tagAt(head), before)
      return head
    }
  }

  override fun release() {
    synchronized(lock) {
      inner.release()
      playing = false
    }
  }
}

/** A highlight change: [segmentId] became the highlighted sentence at head [observedFrame] in [epoch]. */
data class HighlightChange(
  val segmentId: String,
  val spokenText: String,
  val observedFrame: Long,
  val epoch: Int,
)

/**
 * Records every highlight change of the app's narration at the head read after it, so a change is
 * paired with the ranges of the epoch it was observed in. Narration sentences last at least eight
 * polls, so no change can be missed between two reads.
 */
class HighlightRecorder(
  private val session: NarrationSession,
) {
  private val lock = Any()
  private val changes = ArrayList<HighlightChange>()
  private val boundaries = ArrayList<Pair<HighlightChange, Long?>>()

  @Volatile var sink: RecordingSink? = null

  /** Every change with the first frame of its sentence in that epoch (null when none was written). */
  fun changes(): List<Pair<HighlightChange, Long?>> = synchronized(lock) { boundaries.toList() }

  /** Called at the start of every head read; returns the sentence highlighted now. */
  fun observe(synth: TaggingSynth): String? {
    val snapshot = session.state.value.snapshot
    val active = snapshot.active ?: return null
    val frame = snapshot.activeObservedFrame ?: return active.segmentId
    val output = sink ?: return active.segmentId
    synchronized(lock) {
      val last = changes.lastOrNull()
      val epoch = output.epoch()
      if (last == null || last.segmentId != active.segmentId || last.observedFrame != frame) {
        val change = HighlightChange(active.segmentId, active.spokenText, frame, epoch)
        changes += change
        boundaries += change to synth.tagOf(active.spokenText)?.let(output::startOf)
      }
    }
    return active.spokenText
  }
}

/** A generated Turkish book imported into the app's library, with Turkish narration settings. */
object NarrationBooks {
  /**
   * Ten sentences on two pages. The sixth sentence starts on the first page and ends on the second,
   * so narration of the first page ends with it and the second page starts after it.
   */
  val PAGES =
    listOf(
      "Sabah erkenden liman sessizdi. Balıkçılar ağlarını topladı. Kayıklar iskelede sallanıyordu.\n\n" +
        "Yaşlı fener tepede duruyordu. Martılar fenerin üstünde dönüyordu. Kuzeyden gelen serin rüzgâr da",
      "akşama kadar kıyı boyunca esiyordu. Pazar meydanına ışık vurdu. Fırıncı sıcak ekmeği sattı.\n\n" +
        "Çocuklar okula koştu. Nehir yavaşça yükseldi.",
    )

  /** The first word of each sentence in reading order. */
  val STARTS = listOf("Sabah", "Balıkçılar", "Kayıklar", "Yaşlı", "Martılar", "Kuzeyden", "Pazar", "Fırıncı", "Çocuklar", "Nehir")

  /** Sentences that start on the first page. */
  const val FIRST_PAGE_SENTENCES = 6

  /** The sentence synthesized in four chunks. */
  const val CHUNKED_START = "Yaşlı"

  fun import(
    context: Context,
    app: TranslatorApplication,
    tempFiles: MutableList<File>,
  ): String =
    runBlocking {
      val pdf = TestPdfs.textPages(context, PAGES).also { tempFiles += it }
      val result = app.library.import({ pdf.inputStream() }, "Anlatim.pdf", pdf.length(), "Başlıksız")
      val id = (result as ImportResult.Imported).bookId
      OkumaHaneDatabase.get(context).bookSettingsDao().upsert(BookSettingsEntity(id, "tr", translate = false, viewMode = null))
      id
    }

  /** The index in [STARTS] of the sentence [spokenText] speaks, or -1. */
  fun indexOf(spokenText: String): Int = STARTS.indexOfFirst { spokenText.trim().startsWith(it) }
}
