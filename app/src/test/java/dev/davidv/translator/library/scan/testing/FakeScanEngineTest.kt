package dev.davidv.translator.library.scan.testing

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import uniffi.bindings.ColorMode
import uniffi.bindings.FilterParams
import uniffi.bindings.PageEncoding
import uniffi.bindings.PdfMeta
import uniffi.bindings.PdfPageInput
import uniffi.bindings.PdfPageMode
import uniffi.bindings.ProcessRequest
import uniffi.bindings.QuadSource
import uniffi.bindings.QualityPreset
import uniffi.bindings.ScanException
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FakeScanEngineTest {
  @get:Rule
  val tmp = TemporaryFolder()

  private fun jpeg(
    width: Int,
    height: Int,
  ): File =
    File(tmp.root, "orig.jpg").apply {
      outputStream().use { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

  @Test
  fun detectProcessWriteAndVerifyWithoutNativeCode() {
    val engine = FakeScanEngine()
    val original = jpeg(200, 100)

    val detection = engine.detectQuad(original.path, useModel = false)
    assertEquals(QuadSource.CLASSIC, detection.source)
    assertEquals(10f, detection.quad.topLeft.x)
    assertEquals(5f, detection.quad.topLeft.y)
    assertEquals(190f, detection.quad.bottomRight.x)
    assertEquals(95f, detection.quad.bottomRight.y)

    val output = File(tmp.root, "proc.jpg")
    val request =
      ProcessRequest(
        originalPath = original.path,
        quad = detection.quad,
        rotationQuarters = 0u,
        mode = ColorMode.GRAY,
        params = FilterParams(0f, 1f, 0.5f, true, false, true),
        outputPath = output.path,
      )
    val info = engine.processPage(request, engine.newCancelToken())
    assertEquals(200u, info.width)
    assertArrayEquals(original.readBytes(), output.readBytes())

    val cancelled = engine.newCancelToken().apply { cancel() }
    try {
      engine.processPage(request.copy(outputPath = File(tmp.root, "other.jpg").path), cancelled)
      fail("a cancelled token must stop processing")
    } catch (e: ScanException.Cancelled) {
      assertFalse(File(tmp.root, "other.jpg").exists())
    }

    val pdf = File(tmp.root, "out.pdf")
    val writer = engine.openWriter(pdf.path, PdfMeta("Başlık", 0, "scan", null), QualityPreset.BALANCED)
    writer.addPage(PdfPageInput(output.path, PageEncoding.JPEG, PdfPageMode.IMAGE, false, null), engine.newCancelToken())
    assertEquals(1u, writer.finish().pageCount)
    engine.verifyPdf(pdf.path, 1)
    try {
      engine.verifyPdf(pdf.path, 2)
      fail("a wrong page count must fail verification")
    } catch (e: ScanException.Pdf) {
      // Expected.
    }
    assertEquals(
      listOf("detect:orig.jpg", "process:orig.jpg", "process:orig.jpg", "open:out.pdf", "verify:out.pdf", "verify:out.pdf"),
      engine.calls,
    )
  }
}
