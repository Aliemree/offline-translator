package dev.davidv.translator.library.reader

import android.app.ActivityManager
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfPageSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

private const val DOUBLE_TAP_ZOOM = 2f
private const val ZOOM_EPSILON = 0.01f
private const val REGION_SETTLE_MS = 150L
private const val PREFETCH_DELAY_MS = 100L
private const val LAYOUT_WAIT_MS = 500L

/** Scroll position that keeps the gesture focus fixed, applied once the new zoom is composed. */
private data class ZoomAnchor(
  val pageIndex: Int,
  val offsetPx: Int,
  val scrollXPx: Int,
)

private data class HighResRequest(
  val region: PageRegion,
  val sizePx: IntSize,
)

/**
 * Continuous vertical document with whole-document zoom between [MIN_ZOOM] and [MAX_ZOOM].
 *
 * The [LazyColumn] owns vertical scrolling and composes only the pages near the viewport. A pinch
 * only scales the drawn layer, which costs no layout or rendering per frame; when the fingers
 * lift, the scale becomes the layout zoom (page width = viewport width x zoom, scrolled
 * horizontally) and both scroll positions move so the focus point stays put.
 *
 * Base page bitmaps are rendered at viewport width only. Above 1x, each visible page also gets a
 * screen-resolution render of its visible part once scrolling has been still for
 * [REGION_SETTLE_MS], which keeps text sharp without full-page bitmaps larger than the screen.
 *
 * The zoom, list and horizontal scroll states live above the viewport-size guard, so a viewport
 * that briefly measures zero never resets them. The list is moved to the saved page and offset
 * once, when the viewport first has a size; the flag recording that is saveable, so a
 * configuration change restores the list itself instead. Positions are reported only after that
 * move, so the first reported position is never a spurious (0, 0).
 */
@Composable
internal fun ZoomableDocument(
  document: PdfDocumentHandle,
  pageSizes: List<PdfPageSize>,
  initialPageIndex: Int,
  initialOffsetFraction: Float,
  nightMode: Boolean,
  pageRequests: Flow<Int>,
  onVisiblePositionChanged: (Int, Float) -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val cache =
    remember(document) {
      val memoryClass = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 0
      PageBitmapCache(pageCacheBudgetBytes(memoryClass))
    }
  val gapPx = with(LocalDensity.current) { PAGE_GAP_DP.dp.roundToPx() }
  val onPosition by rememberUpdatedState(onVisiblePositionChanged)
  var zoom by rememberSaveable { mutableFloatStateOf(MIN_ZOOM) }
  val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState(initialPageIndex) }
  var restored by rememberSaveable { mutableStateOf(false) }
  val hScroll = rememberScrollState()

  BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
    val viewportW = constraints.maxWidth
    val viewportH = constraints.maxHeight
    // Page heights, the initial scroll offset and every render are derived from the viewport, so
    // nothing is composed or rendered until it has a real size.
    if (viewportW <= 0 || viewportH <= 0) return@BoxWithConstraints
    val pageWidthPx = (viewportW * zoom).roundToInt()
    var gestureScale by remember { mutableFloatStateOf(1f) }
    var gestureFocus by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember { mutableStateOf<ZoomAnchor?>(null) }
    var highRes by remember { mutableStateOf<Map<Int, HighResRequest>>(emptyMap()) }

    fun heightAt(
      index: Int,
      widthPx: Int,
    ): Int = pageHeightPx(pageSizes[index], widthPx.toFloat()).roundToInt()

    fun commitZoom(
      target: Float,
      focus: Offset,
    ) {
      gestureScale = 1f
      val old = zoom
      val new = clampZoom(target)
      if (abs(new - old) < ZOOM_EPSILON) return
      val items = listState.layoutInfo.visibleItemsInfo
      val item = items.lastOrNull { it.offset <= focus.y } ?: items.firstOrNull()
      if (item != null) {
        val (x, y) = zoomAnchoredScroll(old, new, focus.x, focus.y, hScroll.value.toFloat(), -item.offset.toFloat())
        // The anchored offset is relative to the anchor page's top; a negative one starts on an earlier page.
        val newWidth = (viewportW * new).roundToInt()
        var index = item.index
        var offset = y.roundToInt()
        while (offset < 0 && index > 0) {
          index--
          offset += heightAt(index, newWidth) + gapPx
        }
        // Zooming out can move the anchored position past the new scroll range; the layout clamps
        // there anyway, so the target is clamped first and the layer translation never overshoots.
        val maxScrollX = (newWidth - viewportW).coerceAtLeast(0)
        anchor = ZoomAnchor(index, offset.coerceAtLeast(0), x.roundToInt().coerceIn(0, maxScrollX))
      }
      zoom = new
    }

    // Runs after the new zoom is composed and before it is laid out, so the vertical position is
    // right in the first frame. The horizontal maximum is only known after layout; until then the
    // layer translation below shows the target position.
    LaunchedEffect(zoom) {
      val target = anchor ?: return@LaunchedEffect
      listState.scrollToItem(target.pageIndex, target.offsetPx)
      withTimeoutOrNull(LAYOUT_WAIT_MS) { snapshotFlow { hScroll.maxValue }.first { it >= target.scrollXPx } }
      hScroll.scrollTo(target.scrollXPx)
      anchor = null
    }

    // The saved offset is a fraction of the page height, which needs the viewport width.
    LaunchedEffect(listState) {
      if (restored) return@LaunchedEffect
      val initialHeight = pageHeightPx(pageSizes[initialPageIndex], viewportW.toFloat())
      listState.scrollToItem(initialPageIndex, scrollOffsetFor(initialOffsetFraction, initialHeight))
      restored = true
    }

    LaunchedEffect(listState, viewportW) {
      snapshotFlow { restored }.first { it }
      snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
        .distinctUntilChanged()
        .collect { (index, offset) ->
          val height = heightAt(index, (viewportW * zoom).roundToInt()).toFloat()
          onPosition(index, pageOffsetFraction(offset, height))
        }
    }

    LaunchedEffect(listState, pageRequests) {
      pageRequests.collect { listState.scrollToItem(it) }
    }

    LaunchedEffect(zoom, viewportW, viewportH) {
      if (zoom <= MIN_ZOOM + ZOOM_EPSILON) {
        highRes = emptyMap()
        return@LaunchedEffect
      }
      snapshotFlow { visibleHighRes(listState, hScroll, pageWidthPx, viewportW, viewportH) }
        .distinctUntilChanged()
        .collectLatest {
          delay(REGION_SETTLE_MS)
          highRes = it
        }
    }

    // Neighbouring pages are rendered into the cache after the visible ones have been queued.
    LaunchedEffect(listState, document, viewportW) {
      snapshotFlow { listState.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { it.first().index to it.last().index } }
        .filterNotNull()
        .distinctUntilChanged()
        .collectLatest { (first, last) ->
          delay(PREFETCH_DELAY_MS)
          for (page in listOf(last + 1, first - 1)) {
            if (page !in pageSizes.indices) continue
            val key = PageBitmapKey(page, viewportW)
            if (cache.get(key) == null) {
              val bitmap = renderOrNull { document.renderPage(page, viewportW) } ?: continue
              cache.put(key, bitmap)
            }
          }
        }
    }

    Box(
      Modifier
        .fillMaxSize()
        .testTag("reader-document")
        .pointerInput(viewportW, viewportH, pageSizes) {
          detectPinch(
            onScale = { scale, focus ->
              gestureScale = clampZoom(zoom * scale) / zoom
              gestureFocus = focus
            },
            onEnd = { commitZoom(zoom * gestureScale, gestureFocus) },
          )
        }.pointerInput(viewportW, viewportH, pageSizes) {
          detectTapGestures(
            onDoubleTap = { focus -> commitZoom(if (zoom > MIN_ZOOM + ZOOM_EPSILON) MIN_ZOOM else DOUBLE_TAP_ZOOM, focus) },
          )
        }.horizontalScroll(hScroll),
    ) {
      LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(PAGE_GAP_DP.dp),
        modifier =
          Modifier
            .fillMaxHeight()
            .graphicsLayer {
              scaleX = gestureScale
              scaleY = gestureScale
              if (size.width > 0f && size.height > 0f) {
                transformOrigin = TransformOrigin((gestureFocus.x + hScroll.value) / size.width, gestureFocus.y / size.height)
              }
              translationX = anchor?.let { (hScroll.value - it.scrollXPx).toFloat() } ?: 0f
            },
      ) {
        items(count = pageSizes.size, key = { it }) { index ->
          val request = highRes[index]
          PdfPageView(
            document = document,
            pageIndex = index,
            size = pageSizes[index],
            pageWidthPx = pageWidthPx,
            cache = cache,
            highRes = request?.region,
            highResSizePx = request?.sizePx,
            highlights = emptyList(),
            nightMode = nightMode,
            baseWidthPx = viewportW,
          )
        }
      }
    }
  }
}

/** Screen-resolution render requests for the visible part of every visible page. */
private fun visibleHighRes(
  listState: LazyListState,
  hScroll: ScrollState,
  pageWidthPx: Int,
  viewportW: Int,
  viewportH: Int,
): Map<Int, HighResRequest> =
  listState.layoutInfo.visibleItemsInfo
    .mapNotNull { item ->
      val region =
        visibleRegion(
          pageTopPx = item.offset.toFloat(),
          pageHeightPx = item.size.toFloat(),
          pageWidthPx = pageWidthPx.toFloat(),
          viewportWidthPx = viewportW.toFloat(),
          viewportHeightPx = viewportH.toFloat(),
          horizontalScrollPx = hScroll.value.toFloat(),
        ) ?: return@mapNotNull null
      val width = ((region.right - region.left) * pageWidthPx).roundToInt()
      val height = ((region.bottom - region.top) * item.size).roundToInt()
      if (width <= 0 || height <= 0) null else item.index to HighResRequest(region, IntSize(width, height))
    }.toMap()

/**
 * Reports two-finger scaling relative to the gesture start and the end of the gesture.
 *
 * Runs in the initial pass and consumes every change once two fingers are down, so the list and
 * the horizontal scroll never move during a pinch. Single-finger input is left untouched.
 */
private suspend fun PointerInputScope.detectPinch(
  onScale: (scale: Float, focus: Offset) -> Unit,
  onEnd: () -> Unit,
) {
  awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    var pinching = false
    var scale = 1f
    do {
      val event = awaitPointerEvent(PointerEventPass.Initial)
      if (event.changes.count { it.pressed } >= 2) {
        pinching = true
        scale *= event.calculateZoom()
        onScale(scale, event.calculateCentroid(useCurrent = true))
      }
      if (pinching) event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
    if (pinching) onEnd()
  }
}
