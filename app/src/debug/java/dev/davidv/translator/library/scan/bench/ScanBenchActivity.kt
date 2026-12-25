package dev.davidv.translator.library.scan.bench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.os.Debug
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
import dev.davidv.translator.library.scan.session.AddPageResult
import dev.davidv.translator.library.scan.session.FilterJson
import dev.davidv.translator.library.scan.session.ScanKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.bindings.ColorMode
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.ProcessRequest
import uniffi.bindings.QualityPreset
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/**
 * Debug-only scanner benchmark on a synthetic 8 MP page photo (3264 × 2448: a printed page with
 * text lines, slightly turned, on a dark desk). It measures in milliseconds:
 *
 * - shutter to thumbnail: storing the capture as a page (metadata strip, file write and row) and
 *   decoding its thumbnail;
 * - outline detection with the classic detector;
 * - page processing in Color, Gray and Black and white;
 * - PDF writing per page (Balanced preset) and the PDF check;
 * - the live outline on a 640 × 480 RGBA camera-sized frame of the same scene: median and slowest
 *   of [LIVE_FRAMES] calls, and the PSS change per frame over them (a leak shows as a steady rise);
 *
 * and the peak rise of `Debug.getPss()` over the run, sampled every 100 ms: each sample reads the process's
 * memory maps, so sampling more often would slow the timed work itself. The session it makes is deleted again.
 * Results go to the screen and to logcat under [TAG]. The activity is not exported: after `adb root`, start it with
 * `adb shell am start -n <package>/dev.davidv.translator.library.scan.bench.ScanBenchActivity`
 * on a debug build. Emulator numbers describe the emulator, not a device.
 */
class ScanBenchActivity : ComponentActivity() {
  private lateinit var output: TextView
  private var run: Job? = null
  private var pssBase = 0L
  private var pssPeak = 0L

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = getString(R.string.scan_bench_title)
    val padding = (16 * resources.displayMetrics.density).toInt()
    output = TextView(this).apply { typeface = Typeface.MONOSPACE }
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
    output.text = getString(R.string.bench_running)
    run =
      lifecycleScope.launch {
        val text =
          try {
            withContext(Dispatchers.Default) { measure() }
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
            Log.w(TAG, "Scan benchmark failed", e)
            getString(R.string.bench_error, e.javaClass.simpleName)
          }
        text.lines().forEach { Log.i(TAG, it) }
        output.text = text
      }
  }

  @Synchronized
  private fun samplePss() {
    pssPeak = maxOf(pssPeak, Debug.getPss())
  }

  private suspend fun measure(): String {
    val app = application as TranslatorApplication
    val repo = app.scanRepository
    val engine = app.scanEngine
    repo.awaitStartupRepair()
    val photo = withContext(Dispatchers.Default) { syntheticPhoto() }
    pssBase = Debug.getPss()
    pssPeak = pssBase
    // Native work frees its buffers before returning, so the peak is sampled while it runs.
    val sampler =
      lifecycleScope.launch(Dispatchers.IO) {
        while (true) {
          samplePss()
          delay(PSS_SAMPLE_MS)
        }
      }
    val lines = StringBuilder()
    lines.appendLine("device=${android.os.Build.MODEL} api=${android.os.Build.VERSION.SDK_INT} photo=${PHOTO_W}x$PHOTO_H")
    val session = repo.createSession(ScanKind.DOCUMENT, "bench")
    try {
      val t0 = SystemClock.elapsedRealtime()
      val added = repo.addCapturedPage(session.id) { it.writeBytes(photo) }
      val page = (added as? AddPageResult.Added)?.page ?: error("capture not stored: $added")
      val stored = SystemClock.elapsedRealtime()
      val original = repo.files.original(session, page.originalName)
      val thumb = BitmapFactory.decodeFile(original.path, BitmapFactory.Options().apply { inSampleSize = 8 })
      val shown = SystemClock.elapsedRealtime()
      thumb?.recycle()
      samplePss()
      lines.appendLine("shutter_to_thumbnail_ms=${shown - t0} (store=${stored - t0} thumb=${shown - stored})")

      val (detectMs, detection) = timed { engine.detectQuad(original.path, false) }
      lines.appendLine("detect_ms=$detectMs quality=${detection.quality} source=${detection.source}")

      val outputs = ArrayList<Pair<File, PageEncoding>>()
      for (mode in listOf(ColorMode.COLOR, ColorMode.GRAY, ColorMode.BLACK_WHITE)) {
        val out =
          File(repo.files.sessionDir(session.id), "bench_${mode.name.lowercase()}.${if (mode == ColorMode.BLACK_WHITE) "png" else "jpg"}")
        val request = ProcessRequest(original.path, detection.quad, 0u, mode, FilterJson.DEFAULT, out.path)
        val (ms, info) = timed { engine.processPage(request, engine.newCancelToken()) }
        outputs += out to info.encoding
        lines.appendLine("process_${mode.name.lowercase()}_ms=$ms size=${info.width}x${info.height} bytes=${out.length()}")
      }

      val pdf = File(repo.files.sessionDir(session.id), "bench.pdf")
      val writer = engine.openWriter(pdf.path, PdfMeta("bench", 0, "scan", null), QualityPreset.BALANCED)
      val token = engine.newCancelToken()
      for ((file, encoding) in outputs) {
        val (ms, _) = timed { writer.addPage(PdfPageInput(file.path, encoding, PdfPageMode.IMAGE, false, null), token) }
        lines.appendLine("pdf_page_${file.nameWithoutExtension.removePrefix("bench_")}_ms=$ms")
      }
      val (finishMs, summary) = timed { writer.finish() }
      val (verifyMs, _) = timed { engine.verifyPdf(pdf.path, outputs.size) }
      lines.appendLine("pdf_finish_ms=$finishMs verify_ms=$verifyMs pdf_bytes=${summary.bytes}")

      val frame = liveFrame(photo)
      engine.detectLiveQuad(frame, LIVE_W, LIVE_H)
      val pssBefore = Debug.getPss()
      val liveMs = LongArray(LIVE_FRAMES)
      var live = engine.detectLiveQuad(frame, LIVE_W, LIVE_H)
      for (i in 0 until LIVE_FRAMES) {
        val start = SystemClock.elapsedRealtimeNanos()
        live = engine.detectLiveQuad(frame, LIVE_W, LIVE_H)
        liveMs[i] = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
        samplePss()
      }
      val pssAfter = Debug.getPss()
      liveMs.sort()
      lines.appendLine(
        "live_detect_${LIVE_W}x${LIVE_H}_median_ms=${liveMs[LIVE_FRAMES / 2]} max_ms=${liveMs.last()} " +
          "frames=$LIVE_FRAMES quality=${live.quality} source=${live.source}",
      )
      lines.appendLine("live_pss_change_per_frame_kb=${(pssAfter - pssBefore) / LIVE_FRAMES} (pss $pssBefore→$pssAfter kb)")
      samplePss()
      lines.appendLine("pss_peak_rise_kb=${pssPeak - pssBase} (sampled every $PSS_SAMPLE_MS ms)")
    } finally {
      sampler.cancel()
      repo.deleteDraft(session.id)
    }
    return lines.toString().trimEnd()
  }

  private inline fun <T> timed(block: () -> T): Pair<Long, T> {
    samplePss()
    val start = SystemClock.elapsedRealtime()
    val value = block()
    val ms = SystemClock.elapsedRealtime() - start
    samplePss()
    return ms to value
  }

  /** The bench photo scaled to a 640 × 480 RGBA frame, the size the live analysis gets. */
  private fun liveFrame(photo: ByteArray): ByteArray {
    val full = BitmapFactory.decodeByteArray(photo, 0, photo.size, BitmapFactory.Options().apply { inSampleSize = 4 })
    val scaled = Bitmap.createScaledBitmap(full, LIVE_W, LIVE_H, true)
    if (scaled !== full) full.recycle()
    val buffer = java.nio.ByteBuffer.allocate(LIVE_W * LIVE_H * 4)
    scaled.copyPixelsToBuffer(buffer)
    scaled.recycle()
    return buffer.array()
  }

  /** A JPEG of a white page with grey text lines, turned 4 degrees, on a dark brown desk. */
  private fun syntheticPhoto(): ByteArray {
    val bitmap = Bitmap.createBitmap(PHOTO_W, PHOTO_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(70, 52, 40))
    canvas.save()
    canvas.rotate(4f, PHOTO_W / 2f, PHOTO_H / 2f)
    val pageW = PHOTO_H * 0.62f
    val pageH = PHOTO_H * 0.86f
    val left = (PHOTO_W - pageW) / 2f
    val top = (PHOTO_H - pageH) / 2f
    canvas.drawRect(left, top, left + pageW, top + pageH, Paint().apply { color = Color.rgb(242, 240, 232) })
    val ink = Paint().apply { color = Color.rgb(40, 40, 40) }
    val random = Random(7)
    var y = top + pageH * 0.08f
    while (y < top + pageH * 0.92f) {
      var x = left + pageW * 0.08f
      while (x < left + pageW * 0.88f) {
        val word = pageW * (0.03f + random.nextFloat() * 0.07f)
        canvas.drawRect(x, y, minOf(x + word, left + pageW * 0.92f), y + pageH * 0.012f, ink)
        x += word + pageW * 0.015f
      }
      y += pageH * 0.03f
    }
    canvas.restore()
    val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
    bitmap.recycle()
    return bytes
  }

  private companion object {
    const val TAG = "ScanBench"
    const val PHOTO_W = 3264
    const val PHOTO_H = 2448
    const val PSS_SAMPLE_MS = 100L
    const val LIVE_W = 640
    const val LIVE_H = 480
    const val LIVE_FRAMES = 50
  }
}
