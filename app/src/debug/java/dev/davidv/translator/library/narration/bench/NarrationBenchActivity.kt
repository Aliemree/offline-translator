package dev.davidv.translator.library.narration.bench

import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.library.narration.EngineConfig
import dev.davidv.translator.library.narration.NarrationEngine
import dev.davidv.translator.library.narration.NarrationItem
import dev.davidv.translator.library.narration.NarrationPages
import dev.davidv.translator.library.narration.NarrationStart
import dev.davidv.translator.library.narration.NarrationStatus
import dev.davidv.translator.library.narration.NarrationSynth
import dev.davidv.translator.library.narration.NarrationVoice
import dev.davidv.translator.library.narration.PageScript
import dev.davidv.translator.library.narration.audio.AudioSink
import dev.davidv.translator.library.narration.audio.AudioTrackSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Debug-only narration benchmark. With the installed Turkish voice it reads a fixed text of
 * [SENTENCES] and reports:
 *
 * - model load: the first synthesis of a sentence minus the second synthesis of the same sentence;
 * - TTFA: synthesis time of one short sentence with the model loaded;
 * - RTF: total synthesis time of all sentences divided by the duration of the audio they produce;
 * - the change of `Debug.getPss()` across the synthesis steps;
 * - `PowerManager.getCurrentThermalStatus()` (API 29+);
 * - the page transition gap: milliseconds the output ran dry between the last sentence of the
 *   first page becoming the highlighted sentence and the first sentence of the second page doing
 *   so, measured on the real [NarrationEngine] and [AudioTrackSink] over two pages of ten sentences.
 *
 * It starts once when created and again from its button; results go to the screen and to logcat
 * under [TAG]. The activity is not exported: start it with `adb root` and `am start`, or through
 * the instrumented launcher in `NarrationRealAudioTest`.
 */
class NarrationBenchActivity : ComponentActivity() {
  private lateinit var output: TextView
  private var run: Job? = null

  /** The last finished report, or null while none has finished. */
  @Volatile
  var report: BenchReport? = null
    private set

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.bench_title)
    val padding = (PADDING_DP * resources.displayMetrics.density).toInt()
    output =
      TextView(this).apply {
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
      }
    val button = Button(this).apply { text = getString(R.string.bench_run) }
    button.setOnClickListener { start() }
    val column =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(padding, padding, padding, padding)
        addView(button)
        addView(output)
      }
    setContentView(ScrollView(this).apply { addView(column) })
    if (savedInstanceState == null) start()
  }

  private fun start() {
    if (run?.isActive == true) return
    report = null
    output.text = getString(R.string.bench_running)
    run =
      lifecycleScope.launch {
        val result =
          try {
            withContext(Dispatchers.Default) { measure() }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Narration benchmark failed", e)
            BenchReport(error = e.toString())
          }
        val text = format(result)
        Log.i(TAG, text)
        output.text = text
        report = result
      }
  }

  private suspend fun measure(): BenchReport {
    val app = application as TranslatorApplication
    app.narrationHost()
    if (!app.narrationHasVoice(LANGUAGE)) return BenchReport(error = getString(R.string.bench_no_voice))
    app.pauseNarration()
    val resolved = app.speechService.resolveVoice(LANGUAGE)
    val voice = NarrationVoice(resolved.packId, resolved.voiceName)
    val synth = app.narrationSynth()

    val pssBefore = Debug.getPss()
    val cold = timed { synth.synthesize(SENTENCES[0], LANGUAGE, voice, 1f) }.first
    val warm = timed { synth.synthesize(SENTENCES[0], LANGUAGE, voice, 1f) }.first
    val ttfa = timed { synth.synthesize(SHORT_SENTENCE, LANGUAGE, voice, 1f) }.first

    var synthMs = 0L
    var audioMs = 0L
    for (sentence in SENTENCES) {
      val (ms, audio) = timed { synth.synthesize(sentence, LANGUAGE, voice, 1f) }
      synthMs += ms
      audioMs += audio.sumOf { it.pcmSamples.size.toLong() * MILLIS_PER_SECOND / it.sampleRate }
    }
    val pssAfter = Debug.getPss()

    val thermal =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus
      } else {
        null
      }
    return BenchReport(
      modelLoadMs = cold - warm,
      ttfaMs = ttfa,
      rtf = if (audioMs > 0) synthMs.toDouble() / audioMs else null,
      pssDeltaKb = pssAfter - pssBefore,
      thermalStatus = thermal,
      pageGapMs = pageTransitionGapMs(synth, voice),
    )
  }

  /**
   * Plays two pages of [SENTENCES] through a [NarrationEngine] on the real audio output and returns
   * the time the output ran dry while the engine moved from the first page to the second, or null
   * when narration did not reach the second page.
   */
  private suspend fun pageTransitionGapMs(
    synth: NarrationSynth,
    voice: NarrationVoice,
  ): Long? {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var meter: StarvationMeter? = null
    var lastOfFirstPage: Long? = null
    var firstOfSecondPage: Long? = null
    val pages = BenchPages(SENTENCES.chunked(SENTENCES.size / 2))
    val engine =
      NarrationEngine(
        scope = scope,
        dispatcher = NarrationEngine.confinedDispatcher(),
        synth = synth,
        sinkFactory = { rate -> StarvationMeter(AudioTrackSink(rate)).also { meter = it } },
        pages = pages,
        voice = voice,
        speed = 1f,
        nowMs = SystemClock::elapsedRealtime,
        config = EngineConfig(),
        onPosition = { page, segmentId ->
          val starved = meter?.starvedMs ?: 0L
          if (segmentId == pages.lastId(0) && lastOfFirstPage == null) lastOfFirstPage = starved
          if (page == 1 && firstOfSecondPage == null) firstOfSecondPage = starved
        },
      )
    try {
      engine.start(NarrationStart(0, null))
      withTimeoutOrNull(PLAYBACK_TIMEOUT_MS) {
        engine.state.first { it.status == NarrationStatus.ENDED || it.status == NarrationStatus.ERROR }
      }
    } finally {
      // The release runs on the engine's own scope, so the scope is cancelled once it has run.
      engine.release()
      withTimeoutOrNull(RELEASE_TIMEOUT_MS) { engine.state.first { it.status == NarrationStatus.IDLE } }
      scope.cancel()
    }
    val from = lastOfFirstPage ?: return null
    val to = firstOfSecondPage ?: return null
    return to - from
  }

  private fun format(report: BenchReport): String {
    report.error?.let { return getString(R.string.bench_error, it) }
    val none = getString(R.string.bench_none)
    return listOf(
      getString(R.string.bench_model_load, report.modelLoadMs ?: 0L),
      getString(R.string.bench_ttfa, report.ttfaMs ?: 0L),
      getString(R.string.bench_rtf, report.rtf?.let { String.format(Locale.ROOT, "%.3f", it) } ?: none),
      getString(R.string.bench_pss, report.pssDeltaKb ?: 0L),
      getString(R.string.bench_thermal, report.thermalStatus?.toString() ?: none),
      getString(R.string.bench_page_gap, report.pageGapMs?.toString() ?: none),
      getString(R.string.bench_device, Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT),
    ).joinToString("\n")
  }

  override fun onDestroy() {
    run?.cancel()
    super.onDestroy()
  }

  /** Results of one benchmark run; [error] is set instead when it could not run. */
  data class BenchReport(
    val modelLoadMs: Long? = null,
    val ttfaMs: Long? = null,
    val rtf: Double? = null,
    val pssDeltaKb: Long? = null,
    val thermalStatus: Int? = null,
    val pageGapMs: Long? = null,
    val error: String? = null,
  )

  /** The benchmark text as narration pages, one sentence per item. */
  private class BenchPages(
    private val texts: List<List<String>>,
  ) : NarrationPages {
    override val pageCount: Int get() = texts.size

    fun lastId(page: Int): String = id(page, texts[page].size - 1)

    override suspend fun page(
      pageIndex: Int,
      priority: Int,
    ): PageScript =
      PageScript.Items(
        pageIndex,
        texts[pageIndex].mapIndexed { index, text -> NarrationItem(id(pageIndex, index), pageIndex, index, text, LANGUAGE, emptyList()) },
        emptyList(),
      )

    private fun id(
      page: Int,
      index: Int,
    ) = "p$page:s$index"
  }

  /**
   * Counts the wall-clock time the output has nothing left to play while it is playing: from a head
   * read that finds every written frame played until the next write. The engine calls it from its
   * own dispatcher; its state is guarded anyway, so a read from another thread sees a consistent count.
   */
  private class StarvationMeter(
    private val inner: AudioSink,
  ) : AudioSink by inner {
    private var written = 0L
    private var dryFromMs: Long? = null
    private var playing = false

    /** Total milliseconds the output ran dry so far, the current dry spell included. */
    val starvedMs: Long
      @Synchronized get() = closedMs + (dryFromMs?.let { SystemClock.elapsedRealtime() - it } ?: 0L)

    private var closedMs = 0L

    @Synchronized
    override fun write(
      pcm: ShortArray,
      offset: Int,
      length: Int,
    ): Int {
      val count = inner.write(pcm, offset, length)
      if (count > 0) {
        written += count
        endDrySpell()
      }
      return count
    }

    @Synchronized
    override fun play() {
      inner.play()
      playing = true
    }

    @Synchronized
    override fun pause() {
      inner.pause()
      playing = false
      endDrySpell()
    }

    @Synchronized
    override fun flush() {
      inner.flush()
      endDrySpell()
    }

    @Synchronized
    override fun headFrames(): Long {
      val head = inner.headFrames()
      if (playing && head >= written && dryFromMs == null) dryFromMs = SystemClock.elapsedRealtime()
      return head
    }

    @Synchronized
    private fun endDrySpell() {
      dryFromMs?.let { closedMs += SystemClock.elapsedRealtime() - it }
      dryFromMs = null
    }
  }

  private inline fun <T> timed(block: () -> T): Pair<Long, T> {
    val start = SystemClock.elapsedRealtime()
    val result = block()
    return (SystemClock.elapsedRealtime() - start) to result
  }

  companion object {
    const val TAG = "NarrationBench"
    private const val LANGUAGE = "tr"
    private const val PADDING_DP = 16
    private const val MILLIS_PER_SECOND = 1_000L
    private const val PLAYBACK_TIMEOUT_MS = 180_000L
    private const val RELEASE_TIMEOUT_MS = 5_000L
    private const val SHORT_SENTENCE = "Merhaba."

    /** Twenty plain Turkish sentences without numbers or abbreviations, so normalization does not change them. */
    val SENTENCES =
      listOf(
        "Sabah erkenden liman sessizdi.",
        "Balıkçılar ağlarını dikkatle topladı.",
        "Kayıklar iskelede hafifçe sallanıyordu.",
        "Yaşlı fener tepede yalnız duruyordu.",
        "Martılar fenerin üstünde dönüp duruyordu.",
        "Kuzeyden gelen rüzgâr kıyı boyunca esti.",
        "Pazar meydanına ilk ışık vurdu.",
        "Fırıncı sıcak ekmeği erken gelenlere sattı.",
        "Çocuklar okula koşarak gitti.",
        "Nehir öğleden sonra yavaşça yükseldi.",
        "Köprünün altında küçük bir sandal bekliyordu.",
        "Öğretmen tahtaya yeni bir şiir yazdı.",
        "Kütüphanede herkes sessizce kitap okuyordu.",
        "Akşam olunca sokak lambaları yandı.",
        "Bahçedeki kediler gölgede uyukladı.",
        "Uzak dağların üstünde bulutlar toplandı.",
        "Pencereden içeri serin bir hava girdi.",
        "Yolcular istasyonda treni bekledi.",
        "Gece yarısı şehir derin bir uykuya daldı.",
        "Ertesi gün yağmur bütün gün yağdı.",
      )
  }
}
