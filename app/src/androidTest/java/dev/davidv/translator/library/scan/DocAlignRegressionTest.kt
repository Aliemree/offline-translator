package dev.davidv.translator.library.scan

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.davidv.translator.R
import dev.davidv.translator.TranslatorApplication
import dev.davidv.translator.ui.components.DocAlignActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

/**
 * Behavior of the corner editor screen end to end: corner drag, confirm with a warped output,
 * cancel and the switch to the rectangular crop.
 */
@RunWith(AndroidJUnit4::class)
class DocAlignRegressionTest {
  @get:Rule
  val compose = createEmptyComposeRule()

  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var input: File
  private lateinit var output: File
  private var scenario: ActivityScenario<DocAlignActivity>? = null

  @Before
  fun writeSyntheticPage() {
    val dir = File(context.cacheDir, "docalign-regression").apply { mkdirs() }
    input = File(dir, "page.jpg")
    output = File(dir, "out.jpg")
    output.delete()
    val bitmap = Bitmap.createBitmap(IMAGE_W, IMAGE_H, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.rgb(96, 72, 48))
    canvas.drawRect(150f, 100f, 1050f, 800f, Paint().apply { color = Color.WHITE })
    val ink = Paint().apply { color = Color.BLACK }
    for (row in 0 until 8) canvas.drawRect(200f, 160f + row * 80f, 1000f, 190f + row * 80f, ink)
    input.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    bitmap.recycle()
  }

  @After
  fun cleanUp() {
    scenario?.close()
    File(context.cacheDir, "docalign-regression").deleteRecursively()
  }

  private fun launch(): ActivityScenario<DocAlignActivity> {
    val intent =
      Intent(context, DocAlignActivity::class.java)
        .putExtra(DocAlignActivity.EXTRA_INPUT_URI, Uri.fromFile(input))
        .putExtra(DocAlignActivity.EXTRA_OUTPUT_URI, Uri.fromFile(output))
    return ActivityScenario.launchActivityForResult<DocAlignActivity>(intent).also { scenario = it }
  }

  private fun okLabel() = context.getString(R.string.common_ok).uppercase()

  private fun cancelLabel() = context.getString(R.string.common_cancel).uppercase()

  private fun awaitEditorReady() {
    compose.waitUntil(20_000) {
      runCatching { compose.onNodeWithText(okLabel()).assertIsEnabled() }.isSuccess
    }
  }

  /** The detector finds no document when its model pack is absent; corner 0 then sits at the image origin. */
  private fun assumeFullImageStart() {
    val bitmap = BitmapFactory.decodeFile(input.path)
    val catalog = (context.applicationContext as TranslatorApplication).catalogRepository.catalog.value
    val detected = runCatching { catalog.detectDocumentQuad(bitmap) }.getOrNull()
    bitmap.recycle()
    assumeTrue("document detector model installed", detected == null)
  }

  @Test
  fun cornerDragMovesQuadAndConfirmWritesWarpedImage() {
    assumeFullImageStart()
    val scenario = launch()
    awaitEditorReady()

    val editor = compose.onNodeWithTag("docalign-editor")
    val bounds = editor.fetchSemanticsNode().boundsInRoot

    fun drag(
      from: Offset,
      by: Offset,
    ) {
      // The editor applies each move to the corners of the last composition, so a move is
      // injected only after the previous one has been composed. The first move after the
      // touch-down only establishes the gesture and moves nothing, hence one extra step.
      val steps = 20
      val step = Offset(by.x / steps, by.y / steps)
      editor.performTouchInput { down(from) }
      repeat(steps + 1) {
        editor.performTouchInput { moveBy(step) }
        compose.waitForIdle()
      }
      editor.performTouchInput { up() }
      compose.waitForIdle()
    }

    val pad = 24f * context.resources.displayMetrics.density
    val canvasW = bounds.width - 2 * pad
    val canvasH = bounds.height - 2 * pad
    val scale = minOf(canvasW / IMAGE_W, canvasH / IMAGE_H)
    val originX = pad + (canvasW - IMAGE_W * scale) / 2f
    val originY = pad + (canvasH - IMAGE_H * scale) / 2f
    val start = Offset(originX, originY)
    val bottomLeft = Offset(originX, originY + IMAGE_H * scale)
    val delta = Offset(IMAGE_W * scale * 0.25f, 0f)

    // Moving both left corners inward by the same amount narrows the top and bottom edges only.
    drag(start, delta)
    drag(bottomLeft, delta)
    compose.waitForIdle()
    compose.onNodeWithText(okLabel()).performClick()

    val result = scenario.result
    assertEquals(Activity.RESULT_OK, result.resultCode)
    assertNotNull(result.resultData?.data)
    assertEquals(Uri.fromFile(output), result.resultData.data)

    val expectedW = (IMAGE_W - delta.x / scale).roundToInt()
    val expectedH = IMAGE_H
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(output.path, options)
    assertEquals(expectedW.toDouble(), options.outWidth.toDouble(), 2.0)
    assertEquals(expectedH.toDouble(), options.outHeight.toDouble(), 2.0)
  }

  @Test
  fun cornerHandlesExposeLabelsAndMinimumTouchTargets() {
    assumeFullImageStart()
    launch()
    awaitEditorReady()

    val labels =
      listOf(
        R.string.a11y_quad_corner_top_left,
        R.string.a11y_quad_corner_top_right,
        R.string.a11y_quad_corner_bottom_right,
        R.string.a11y_quad_corner_bottom_left,
      ).map { context.getString(it) }
    labels.forEachIndexed { index, label ->
      compose
        .onNodeWithTag("quad-corner-$index")
        .assertContentDescriptionEquals(label)
        .assertWidthIsAtLeast(48.dp)
        .assertHeightIsAtLeast(48.dp)
    }
  }

  @Test
  fun cancelReturnsCanceled() {
    val scenario = launch()
    compose.onNodeWithText(cancelLabel()).performClick()
    assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
    assertEquals(false, output.exists())
  }

  @Test
  fun switchToRectReturnsSwitchResult() {
    val scenario = launch()
    compose.onNodeWithTag("docalign-switch-rect").performClick()
    assertEquals(DocAlignActivity.RESULT_SWITCH_TO_RECT, scenario.result.resultCode)
  }

  private companion object {
    const val IMAGE_W = 1200
    const val IMAGE_H = 900
  }
}
