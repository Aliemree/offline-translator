package dev.davidv.translator.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import uniffi.bindings.CancelToken
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.PageEncoding
import uniffi.bindings.ProcessRequest
import uniffi.bindings.QuadSource
import uniffi.bindings.detectPageQuad
import uniffi.bindings.processPage
import uniffi.translator_align.DocumentPoint
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Runs the native page detector and page processor of the packaged libbindings.so on a
 * synthetic photo: a tilted white sheet with dark text lines on a dark table. Proves that the
 * scan exports are present in the APK's library and give usable results on the device ABI.
 */
@RunWith(AndroidJUnit4::class)
class ScanNativeInstrumentedTest {
  private lateinit var dir: File

  private val corners =
    listOf(
      DocumentPoint(260f, 140f),
      DocumentPoint(1330f, 210f),
      DocumentPoint(1270f, 1080f),
      DocumentPoint(190f, 1010f),
    )

  @Before
  fun setUp() {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    dir = File(context.cacheDir, "scan-native-test").apply { mkdirs() }
  }

  @After
  fun tearDown() {
    dir.deleteRecursively()
  }

  @Test
  fun detectsTheSheetAndWritesGrayAndBilevelPages() {
    val photo = writeSyntheticPhoto(File(dir, "photo.jpg"))

    val started = System.nanoTime()
    val detection = detectPageQuad(null, photo.absolutePath, false)
    val detectMs = (System.nanoTime() - started) / 1_000_000
    val found =
      listOf(detection.quad.topLeft, detection.quad.topRight, detection.quad.bottomRight, detection.quad.bottomLeft)
    val worst = found.zip(corners).maxOf { (a, b) -> hypot(a.x - b.x, a.y - b.y) }
    Log.i(TAG, "detect source=${detection.source} quality=${detection.quality} worstCornerPx=$worst ms=$detectMs")
    assertEquals(QuadSource.CLASSIC, detection.source)
    assertTrue("corner off by $worst px", worst < 30f)

    for (mode in listOf(ColorMode.GRAY, ColorMode.BLACK_WHITE)) {
      val out = File(dir, "page-$mode.out")
      val t0 = System.nanoTime()
      val info =
        processPage(
          ProcessRequest(
            originalPath = photo.absolutePath,
            quad = detection.quad,
            rotationQuarters = 0u,
            mode = mode,
            params = FilterParams(0f, 1f, 0.5f, shadowRemoval = true, denoise = true, deskew = true),
            outputPath = out.absolutePath,
          ),
          CancelToken(),
        )
      val ms = (System.nanoTime() - t0) / 1_000_000
      Log.i(
        TAG,
        "process mode=$mode ${info.width}x${info.height} encoding=${info.encoding} " +
          "deskew=${info.deskewDegrees} bytes=${out.length()} ms=$ms",
      )
      val expected = if (mode == ColorMode.BLACK_WHITE) PageEncoding.BILEVEL else PageEncoding.JPEG
      assertEquals(expected, info.encoding)
      val page = BitmapFactory.decodeFile(out.absolutePath)
      assertNotNull("output does not decode", page)
      assertEquals(info.width, page.width.toUInt())
      assertEquals(info.height, page.height.toUInt())
      // The sheet is about 1080 x 870 px, so the page keeps a landscape shape near 1.24.
      val aspect = info.width.toFloat() / info.height.toFloat()
      assertTrue("aspect $aspect", abs(aspect - 1.24f) < 0.08f)
      assertTrue("no ink left on the page", darkShare(page) in 0.01f..0.4f)
      page.recycle()
    }
  }

  private fun writeSyntheticPhoto(file: File): File {
    val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(70, 52, 40))
    val sheet =
      Path().apply {
        moveTo(corners[0].x, corners[0].y)
        corners.drop(1).forEach { lineTo(it.x, it.y) }
        close()
      }
    canvas.drawPath(sheet, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(238, 234, 222) })
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30) }
    canvas.save()
    canvas.rotate(3.7f, corners[0].x, corners[0].y)
    for (line in 0 until 14) {
      val y = corners[0].y + 110f + line * 52f
      var x = corners[0].x + 90f
      for (word in 0 until 9) {
        val w = 40f + ((line * 7 + word * 13) % 5) * 14f
        canvas.drawRect(x, y, x + w, y + 22f, ink)
        x += w + 24f
      }
    }
    canvas.restore()
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    bitmap.recycle()
    return file
  }

  private fun darkShare(page: Bitmap): Float {
    val px = IntArray(page.width * page.height)
    page.getPixels(px, 0, page.width, 0, 0, page.width, page.height)
    return px.count { Color.red(it) < 100 }.toFloat() / px.size
  }

  private companion object {
    const val TAG = "ScanNative"
  }
}
