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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.davidv.translator.library.pdf.PageRegion
import dev.davidv.translator.library.pdf.PdfDocumentHandle
import dev.davidv.translator.library.pdf.PdfPageSize
import dev.davidv.translator.library.pdf.RenderKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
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

/** Shortest sideways swipe that turns a page. */
private val SWIPE_MIN_DISTANCE = 80.dp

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
 * Continuous vertical document with whole-document zoom.
 *
 * [fitMode] sets each page's width at zoom 1: the viewport width, or the width at which the whole
 * page fits the viewport. The zoom multiplies that width, from 1 up to the zoom at which the
 * widest page is [MAX_ZOOM] viewport widths wide. Pages narrower than the document are centred.
 * Changing [fitMode] resets the zoom to 1 and keeps the first visible page at the same fraction
 * of its height.
 *
 * The [LazyColumn] owns vertical scrolling and composes only the pages near the viewport. A pinch
 * only scales the drawn layer, which costs no layout or rendering per frame; when the fingers
 * lift, the scale becomes the layout zoom (page width = zoom-1 width x zoom, scrolled
 * horizontally) and both scroll positions move so the focus point stays put.
 *
 * Base page bitmaps are rendered at the zoom-1 page width only. Above 1x, each visible page also
 * gets a screen-resolution render of its visible part once scrolling has been still for
 * [REGION_SETTLE_MS], which keeps text sharp without full-page bitmaps larger than the screen.
 *
 * The zoom, list and horizontal scroll states live above the viewport-size guard, so a viewport
 * that briefly measures zero never resets them. The list is moved to the saved page and offset
 * once, when the viewport first has a size; the flag recording that is saveable, so a
 * configuration change restores the list itself instead. Positions are reported only after that
 * move, so the first reported position is never a spurious (0, 0).
 *
 * [pageRequest] is scrolled to once the list is in place and then reported with
 * [onPageRequestApplied]; while one is pending no position is reported, so the list position
 * left from before (for example while the document was hidden) never overrides the request.
 *
 * [highlights] are boxes in PDF points per page index. Each target from [focusRequests] that is
 * not already wholly on screen is scrolled to a third of the way down the viewport and centred
 * horizontally at the current zoom (see [focusScroll]).
 *
 * [narrationHighlights] are the narrated sentence's boxes, drawn in their own color.
 *
 * A single tap on a page reports the page and the tapped point in PDF points to [onPageTap]. At
 * zoom 1 a one-finger sideways swipe reports a page step to [onPageSwipe] (see [swipePageStep]).
 *
 * [onUserScroll] runs when the user moves the document: a finger drag, a pinch or a double-tap
 * zoom, and any scroll the document did not start itself, such as a screen reader's scroll
 * action, a mouse wheel or a keyboard. Scrolls the document makes itself (restoring, zoom and
 * mode anchors, page requests, focus targets) are marked while they run and never call it.
 */
@Composable
internal fun ZoomableDocument(
  document: PdfDocumentHandle,
  pageSizes: List<PdfPageSize>,
  initialPageIndex: Int,
  initialOffsetFraction: Float,
  nightMode: Boolean,
  fitMode: FitMode,
  pageRequest: PageRequest?,
  onPageRequestApplied: (PageRequest) -> Unit,
  onVisiblePositionChanged: (Int, Float) -> Unit,
  modifier: Modifier = Modifier,
  highlights: Map<Int, List<PdfRect>> = emptyMap(),
  focusRequests: Flow<FocusTarget> = emptyFlow(),
  onUserScroll: () -> Unit = {},
  narrationHighlights: Map<Int, List<PdfRect>> = emptyMap(),
  onPageRendered: () -> Unit = {},
  onPageTap: (pageIndex: Int, xPt: Float, yPt: Float) -> Unit = { _, _, _ -> },
  onPageSwipe: (step: Int) -> Unit = {},
) {
  val context = LocalContext.current
  val cache =
    remember(document) {
      val memoryClass = context.getSystemService(ActivityManager::class.java)?.memoryClass ?: 0
      PageBitmapCache(pageCacheBudgetBytes(memoryClass))
    }
  val gapPx = with(LocalDensity.current) { PAGE_GAP_DP.dp.roundToPx() }
  val onPosition by rememberUpdatedState(onVisiblePositionChanged)
  val onRequestApplied by rememberUpdatedState(onPageRequestApplied)
  val pendingRequest by rememberUpdatedState(pageRequest)
  val userScroll by rememberUpdatedState(onUserScroll)
  val ownScrolls = remember { OwnScrolls() }
  var zoom by rememberSaveable { mutableFloatStateOf(MIN_ZOOM) }
  val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState(initialPageIndex) }
  var restored by rememberSaveable { mutableStateOf(false) }
  val hScroll = rememberScrollState()
  // The mode the layout uses. It follows [fitMode] once the scroll position for the new mode is
  // known; after recreation it starts equal to [fitMode], which the saved zoom belongs to.
  var layoutMode by remember { mutableStateOf(fitMode) }

  BoxWithConstraints(modifier.fillMaxSize().clipToBounds()) {
    val viewportW = constraints.maxWidth
    val viewportH = constraints.maxHeight
    // Page heights, the initial scroll offset and every render are derived from the viewport, so
    // nothing is composed or rendered until it has a real size.
    if (viewportW <= 0 || viewportH <= 0) return@BoxWithConstraints
    val widestFitWidth =
      remember(pageSizes, viewportW, viewportH, layoutMode) {
        pageSizes.maxOfOrNull { fitWidthPx(layoutMode, it, viewportW, viewportH) } ?: viewportW
      }
    val maxZoom = maxZoomFor(widestFitWidth, viewportW)
    val documentWidth = documentWidthPx(widestFitWidth, zoom, viewportW)
    var gestureScale by remember { mutableFloatStateOf(1f) }
    var gestureFocus by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember { mutableStateOf<ZoomAnchor?>(null) }
    var highRes by remember { mutableStateOf<Map<Int, HighResRequest>>(emptyMap()) }
    // Pages on screen are drawn first; others composed ahead of the scroll are drawn as prefetches.
    // Before the first layout every composed page counts as visible.
    val onScreen by remember(listState) { derivedStateOf { listState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.index } } }

    fun fitWidthAt(
      index: Int,
      mode: FitMode = layoutMode,
    ): Int = fitWidthPx(mode, pageSizes[index], viewportW, viewportH)

    fun widthAt(
      index: Int,
      z: Float = zoom,
      mode: FitMode = layoutMode,
    ): Int = (fitWidthAt(index, mode) * z).roundToInt()

    fun heightAt(
      index: Int,
      z: Float = zoom,
      mode: FitMode = layoutMode,
    ): Int = pageHeightPx(pageSizes[index], widthAt(index, z, mode).toFloat()).roundToInt()

    fun commitZoom(
      target: Float,
      focus: Offset,
    ) {
      gestureScale = 1f
      val old = zoom
      val new = clampZoom(target, maxZoom)
      if (abs(new - old) < ZOOM_EPSILON) return
      val items = listState.layoutInfo.visibleItemsInfo
      val item = items.lastOrNull { it.offset <= focus.y } ?: items.firstOrNull()
      if (item != null) {
        val (_, y) = zoomAnchoredScroll(old, new, focus.x, focus.y, hScroll.value.toFloat(), -item.offset.toFloat())
        val x =
          centredZoomScrollX(
            scrollX = hScroll.value.toFloat(),
            focusX = focus.x,
            oldDocumentWidthPx = documentWidthPx(widestFitWidth, old, viewportW),
            oldPageWidthPx = widthAt(item.index, old),
            newDocumentWidthPx = documentWidthPx(widestFitWidth, new, viewportW),
            newPageWidthPx = widthAt(item.index, new),
            viewportWidthPx = viewportW,
          )
        // The anchored offset is relative to the anchor page's top; a negative one starts on an earlier page.
        var index = item.index
        var offset = y.roundToInt()
        while (offset < 0 && index > 0) {
          index--
          offset += heightAt(index, new) + gapPx
        }
        // The horizontal target is already clamped to the new scroll range, so the layer
        // translation never overshoots where the layout ends up.
        anchor = ZoomAnchor(index, offset.coerceAtLeast(0), x.roundToInt())
      }
      zoom = new
    }

    // The first visible page keeps its offset fraction across a mode change; the anchor moves the
    // list there once the new layout is composed, as after a zoom.
    LaunchedEffect(fitMode) {
      if (fitMode == layoutMode) return@LaunchedEffect
      val index = listState.firstVisibleItemIndex
      val fraction = pageOffsetFraction(listState.firstVisibleItemScrollOffset, heightAt(index).toFloat())
      gestureScale = 1f
      anchor = ZoomAnchor(index, scrollOffsetFor(fraction, heightAt(index, MIN_ZOOM, fitMode).toFloat()), 0)
      zoom = MIN_ZOOM
      layoutMode = fitMode
    }

    // Runs after the new zoom or mode is composed and before it is laid out, so the vertical
    // position is right in the first frame. The horizontal maximum is only known after layout;
    // until then the layer translation below shows the target position.
    LaunchedEffect(zoom, layoutMode) {
      val target = anchor ?: return@LaunchedEffect
      ownScrolls.run { listState.scrollToItem(target.pageIndex, target.offsetPx) }
      withTimeoutOrNull(LAYOUT_WAIT_MS) { snapshotFlow { hScroll.maxValue }.first { it >= target.scrollXPx } }
      ownScrolls.run { hScroll.scrollTo(target.scrollXPx) }
      anchor = null
    }

    // The saved offset is a fraction of the page height, which needs the viewport size.
    LaunchedEffect(listState) {
      if (restored) return@LaunchedEffect
      val initialHeight = pageHeightPx(pageSizes[initialPageIndex], widthAt(initialPageIndex).toFloat())
      ownScrolls.run { listState.scrollToItem(initialPageIndex, scrollOffsetFor(initialOffsetFraction, initialHeight)) }
      restored = true
    }

    // While a zoom or mode anchor is pending the list still holds the old layout's offset, so
    // nothing is reported until the anchored position is in place.
    LaunchedEffect(listState, viewportW, viewportH) {
      snapshotFlow { restored }.first { it }
      snapshotFlow {
        if (anchor != null || pendingRequest != null) null else listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
      }
        .filterNotNull()
        .distinctUntilChanged()
        .collect { (index, offset) ->
          onPosition(index, pageOffsetFraction(offset, heightAt(index).toFloat()))
        }
    }

    LaunchedEffect(listState, pageRequest, restored) {
      val request = pageRequest ?: return@LaunchedEffect
      if (!restored) return@LaunchedEffect
      ownScrolls.run { listState.scrollToItem(request.pageIndex) }
      onRequestApplied(request)
    }

    // Restarted with the zoom and layout, so the page width and document width it uses are current.
    LaunchedEffect(listState, focusRequests, viewportW, viewportH, zoom, layoutMode, documentWidth) {
      snapshotFlow { restored }.first { it }
      focusRequests.collect { target ->
        val page = target.pageIndex
        if (page !in pageSizes.indices) return@collect
        val pageWidth = widthAt(page)
        val pageLeft = centeredLeftPx(documentWidth, pageWidth) - hScroll.value
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == page }
        val visible =
          item != null &&
            rectInViewport(
              target.rect,
              pageSizes[page],
              pageWidth.toFloat(),
              item.offset.toFloat(),
              pageLeft.toFloat(),
              viewportW.toFloat(),
              viewportH.toFloat(),
            )
        if (visible) return@collect
        val scroll = focusScroll(target.rect, pageSizes[page], pageWidth.toFloat(), viewportW.toFloat(), viewportH.toFloat())
        ownScrolls.run {
          listState.scrollToItem(page, scroll.itemOffsetPx)
          hScroll.scrollTo((centeredLeftPx(documentWidth, pageWidth) + scroll.horizontalPx).coerceIn(0, hScroll.maxValue))
        }
      }
    }

    // A scroll in progress that the document did not start is the user's, whatever its input.
    LaunchedEffect(listState, hScroll) {
      snapshotFlow { (listState.isScrollInProgress || hScroll.isScrollInProgress) && ownScrolls.idle }
        .distinctUntilChanged()
        .collect { if (it) userScroll() }
    }

    LaunchedEffect(zoom, viewportW, viewportH, layoutMode, pageSizes) {
      if (zoom <= MIN_ZOOM + ZOOM_EPSILON) {
        highRes = emptyMap()
        return@LaunchedEffect
      }
      snapshotFlow { visibleHighRes(listState, hScroll, documentWidth, viewportW, viewportH) { widthAt(it) } }
        .distinctUntilChanged()
        .collectLatest {
          delay(REGION_SETTLE_MS)
          highRes = it
        }
    }

    // Neighbouring pages are rendered into the cache after the visible ones have been queued, as
    // prefetches: they never go before a visible page, and a heavy document skips them.
    LaunchedEffect(listState, document, viewportW, viewportH, layoutMode) {
      snapshotFlow { listState.layoutInfo.visibleItemsInfo.takeIf { it.isNotEmpty() }?.let { it.first().index to it.last().index } }
        .filterNotNull()
        .distinctUntilChanged()
        .collectLatest { (first, last) ->
          delay(PREFETCH_DELAY_MS)
          for (page in listOf(last + 1, first - 1)) {
            if (page !in pageSizes.indices) continue
            val width = fitWidthAt(page)
            val key = PageBitmapKey(page, width)
            if (cache.get(key) == null) {
              val bitmap = renderOrNull { document.renderPage(page, width, RenderKind.PREFETCH, visible = false) } ?: continue
              cache.put(key, bitmap)
            }
          }
        }
    }

    val pageSwipe by rememberUpdatedState(onPageSwipe)
    // Read at tap time, so a tap after a zoom maps through the zoom then in effect.
    val pageTap by rememberUpdatedState { tap: Offset ->
      val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { tap.y >= it.offset && tap.y < it.offset + it.size }
      if (item != null) {
        val pageWidth = widthAt(item.index)
        val pageLeft = centeredLeftPx(documentWidth, pageWidth)
        val (x, y) = pagePointAt(tap.x, tap.y, item.offset, pageLeft, hScroll.value, pageWidth, pageSizes[item.index])
        onPageTap(item.index, x, y)
      }
    }

    Box(
      Modifier
        .fillMaxSize()
        .testTag("reader-document")
        .onUserDrag { userScroll() }
        // At zoom 1 nothing scrolls sideways, so a sideways swipe turns the page as in a book.
        .onPageSwipe(with(LocalDensity.current) { SWIPE_MIN_DISTANCE.toPx() }) { step ->
          if (zoom <= MIN_ZOOM + ZOOM_EPSILON) pageSwipe(step)
        }
        .pointerInput(viewportW, viewportH, pageSizes, layoutMode) {
          detectPinch(
            onScale = { scale, focus ->
              gestureScale = clampZoom(zoom * scale, maxZoom) / zoom
              gestureFocus = focus
            },
            onEnd = { commitZoom(zoom * gestureScale, gestureFocus) },
          )
        }.pointerInput(viewportW, viewportH, pageSizes, layoutMode) {
          detectTapGestures(
            onDoubleTap = { focus ->
              userScroll()
              commitZoom(if (zoom > MIN_ZOOM + ZOOM_EPSILON) MIN_ZOOM else DOUBLE_TAP_ZOOM, focus)
            },
            onTap = { tap -> pageTap(tap) },
          )
        }.horizontalScroll(hScroll),
    ) {
      LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(PAGE_GAP_DP.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
          Modifier
            .fillMaxHeight()
            // A fixed width keeps the horizontal scroll range stable when pages of different widths
            // scroll in and out of view.
            .layout { measurable, constraints ->
              val placeable = measurable.measure(constraints.copy(minWidth = documentWidth, maxWidth = documentWidth))
              layout(placeable.width, placeable.height) { placeable.place(0, 0) }
            }.graphicsLayer {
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
            pageWidthPx = widthAt(index),
            cache = cache,
            highRes = request?.region,
            highResSizePx = request?.sizePx,
            highlights = highlights[index].orEmpty(),
            narrationHighlights = narrationHighlights[index].orEmpty(),
            nightMode = nightMode,
            baseWidthPx = fitWidthAt(index),
            visible = onScreen.isEmpty() || index in onScreen,
            onRendered = onPageRendered,
          )
        }
      }
    }
  }
}

/**
 * Screen-resolution render requests for the visible part of every visible page. Each page is
 * centred in a document [documentWidthPx] wide, so its own horizontal scroll is the document's
 * minus the page's left edge.
 */
private fun visibleHighRes(
  listState: LazyListState,
  hScroll: ScrollState,
  documentWidthPx: Int,
  viewportW: Int,
  viewportH: Int,
  pageWidthAt: (Int) -> Int,
): Map<Int, HighResRequest> =
  listState.layoutInfo.visibleItemsInfo
    .mapNotNull { item ->
      val pageWidthPx = pageWidthAt(item.index)
      val pageLeftPx = centeredLeftPx(documentWidthPx, pageWidthPx)
      val region =
        visibleRegion(
          pageTopPx = item.offset.toFloat(),
          pageHeightPx = item.size.toFloat(),
          pageWidthPx = pageWidthPx.toFloat(),
          viewportWidthPx = viewportW.toFloat(),
          viewportHeightPx = viewportH.toFloat(),
          horizontalScrollPx = (hScroll.value - pageLeftPx).toFloat(),
        ) ?: return@mapNotNull null
      val width = ((region.right - region.left) * pageWidthPx).roundToInt()
      val height = ((region.bottom - region.top) * item.size).roundToInt()
      if (width <= 0 || height <= 0) null else item.index to HighResRequest(region, IntSize(width, height))
    }.toMap()

/**
 * Counts the scrolls a component starts itself, so a scroll observed while none runs is known to
 * come from the user. The count drops one frame after a scroll ends, so an observer reading the
 * scroll state and the count together never sees the end of an own scroll as a user's.
 */
internal class OwnScrolls {
  private var running by mutableIntStateOf(0)

  val idle: Boolean get() = running == 0

  suspend fun <T> run(scroll: suspend () -> T): T {
    running++
    try {
      return scroll()
    } finally {
      // A cancelled caller gets no frame; the count still drops.
      try {
        withFrameNanos { }
      } finally {
        running--
      }
    }
  }
}

/**
 * Reports a one-finger sideways swipe: [onSwipe] gets +1 for a swipe to the left (the next page)
 * and -1 for one to the right, as [swipePageStep] decides from the finger's whole path. Observes
 * in the initial pass and consumes nothing, so scrolling, taps and pinches work as before.
 */
internal fun Modifier.onPageSwipe(
  minDistancePx: Float,
  onSwipe: (Int) -> Unit,
): Modifier =
  pointerInput(minDistancePx) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      var last = down.position
      var fingers = 1
      while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        fingers = maxOf(fingers, event.changes.count { it.pressed })
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) break
        last = change.position
      }
      if (fingers == 1) {
        val step = swipePageStep(last.x - down.position.x, last.y - down.position.y, minDistancePx)
        if (step != 0) onSwipe(step)
      }
    }
  }

/**
 * The page step of a swipe that moved ([dx], [dy]): +1 for a mostly sideways move at least
 * [minDistancePx] to the left, -1 for one to the right, else 0. A move with more than half as
 * much vertical travel is a scroll, not a page turn.
 */
internal fun swipePageStep(
  dx: Float,
  dy: Float,
  minDistancePx: Float,
): Int =
  when {
    abs(dx) < minDistancePx || abs(dy) * 2 > abs(dx) -> 0
    dx < 0 -> 1
    else -> -1
  }

/**
 * Calls [onDrag] once per gesture in which a finger moves farther than the touch slop or a second
 * finger comes down, which is how a user scroll, fling or pinch starts. It watches the initial
 * pass and consumes nothing, so the scrolling and zooming below it work as before; taps and long
 * presses do not call it.
 */
internal fun Modifier.onUserDrag(onDrag: () -> Unit): Modifier =
  pointerInput(Unit) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      val slop = viewConfiguration.touchSlop
      while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (!change.pressed) break
        if (event.changes.count { it.pressed } >= 2 || (change.position - down.position).getDistance() > slop) {
          onDrag()
          break
        }
      }
    }
  }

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
