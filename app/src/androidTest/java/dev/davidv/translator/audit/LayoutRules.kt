package dev.davidv.translator.audit

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets

/**
 * Layout rules the screen matrix checks on a semantics tree (use the unmerged tree, so every text
 * is its own node). Each rule returns one line per offending node; an empty list passes.
 *
 * A node inside a scrolling container is reachable by scrolling, so only nodes the reader cannot
 * scroll to count as cut off or off the window. Positions are compared in screen pixels, so a
 * dialog or sheet window is checked against the same display and system bars as the screen.
 */
object LayoutRules {
  /** Pixels of rounding a node may lose to its parent's clip before it counts as cut off. */
  private const val TOLERANCE_PX = 2f

  /** A clickable node at least this share of the display in both directions is a scrim. */
  private const val SCRIM_SHARE = 0.9f

  /**
   * Text that does not fit: its layout overflows its bounds (lines or characters dropped, which
   * includes an ellipsis), or a part of the text node is clipped away by a parent that does not
   * scroll. Editable fields scroll their own text and are only checked for the second case.
   */
  fun clippedText(root: SemanticsNode): List<String> =
    root.descendants().filter { it.isText() }.mapNotNull { node ->
      val overflow =
        if (node.config.contains(SemanticsProperties.EditableText)) {
          null
        } else {
          val results = mutableListOf<TextLayoutResult>()
          node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
          // `didOverflowWidth` compares the text's size with the paragraph's full constraint width,
          // so it is true for every short text; the drawn line ends are compared instead.
          results.firstOrNull { r ->
            val widest = (0 until r.lineCount).maxOfOrNull { r.getLineRight(it) - r.getLineLeft(it) } ?: 0f
            r.multiParagraph.didExceedMaxLines ||
              r.didOverflowHeight ||
              (0 until r.lineCount).any { r.isLineEllipsized(it) } ||
              widest > r.size.width + TOLERANCE_PX
          }?.let {
              r ->
            if (r.multiParagraph.didExceedMaxLines || (0 until r.lineCount).any { r.isLineEllipsized(it) }) "satır sığmadı" else "taşıyor"
          }
        }
      val cut = !node.inScroller() && node.isPartlyClipped()
      when {
        overflow != null -> "kırpılmış metin (taşma): ${node.label()} $overflow"
        cut -> "kırpılmış metin (kesik): ${node.label()} ${node.visibleRect()} / ${node.size}"
        else -> null
      }
    }

  /**
   * Controls the reader cannot reach: a clickable node outside any scrolling container that is
   * partly clipped or reaches outside the [window] (display size in pixels).
   */
  fun offscreenPrimaryActions(
    root: SemanticsNode,
    window: IntSize,
  ): List<String> {
    val screen = Rect(0f, 0f, window.width.toFloat(), window.height.toFloat())
    return root.descendants().filter { it.isClickable() && !it.inScroller() }.mapNotNull { node ->
      val full = node.fullRectOnScreen()
      when {
        full.width <= 0f || full.height <= 0f -> null
        !screen.inflate(TOLERANCE_PX).containsRect(full) -> "eylem pencere dışında: ${node.label()} $full"
        node.isPartlyClipped() -> "eylem kesik: ${node.label()} ${node.visibleRect()} / ${node.size}"
        else -> null
      }
    }
  }

  /**
   * Controls and text under a system bar: a clickable or text node whose visible part overlaps the
   * status bar, the navigation bar or a display cutout band given by [insets] on a display of
   * [window] pixels. Content in a scrolling container may pass under the bottom and side bars
   * (it scrolls out from under them) but not under the status bar.
   */
  fun underSystemBars(
    root: SemanticsNode,
    insets: Insets,
    window: IntSize,
  ): List<String> {
    val w = window.width.toFloat()
    val h = window.height.toFloat()
    val top = Rect(0f, 0f, w, insets.top.toFloat())
    val others =
      listOf(
        Rect(0f, h - insets.bottom, w, h),
        Rect(0f, 0f, insets.left.toFloat(), h),
        Rect(w - insets.right, 0f, w, h),
      )
    return root.descendants().filter { it.isClickable() || it.isText() }.mapNotNull { node ->
      val visible = node.visibleRectOnScreen()
      if (visible.width <= TOLERANCE_PX || visible.height <= TOLERANCE_PX) return@mapNotNull null
      // A scrim behind a dialog or sheet covers the whole display on purpose.
      if (visible.width >= w * SCRIM_SHARE && visible.height >= h * SCRIM_SHARE) return@mapNotNull null
      val bands = if (node.inScroller()) listOf(top) else listOf(top) + others
      val hit = bands.firstOrNull { band -> band.width > 0f && band.height > 0f && overlaps(band, visible) }
      hit?.let { "sistem çubuğu altında: ${node.label()} $visible" }
    }
  }

  private fun overlaps(
    a: Rect,
    b: Rect,
  ): Boolean {
    val i = a.intersect(b)
    return i.width > TOLERANCE_PX && i.height > TOLERANCE_PX
  }

  /** True when [other] lies wholly inside this rectangle. */
  internal fun Rect.containsRect(other: Rect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

  internal fun SemanticsNode.descendants(): List<SemanticsNode> {
    val out = mutableListOf<SemanticsNode>()
    val stack = ArrayDeque(listOf(this))
    while (stack.isNotEmpty()) {
      val node = stack.removeLast()
      out += node
      node.children.forEach { stack.addLast(it) }
    }
    return out
  }

  private fun SemanticsNode.isText(): Boolean =
    !config.getOrNull(SemanticsProperties.Text).isNullOrEmpty() || config.contains(SemanticsProperties.EditableText)

  private fun SemanticsNode.isClickable(): Boolean = config.contains(SemanticsActions.OnClick)

  /** True when an ancestor scrolls, so a clipped or off-window part comes into view by scrolling. */
  internal fun SemanticsNode.inScroller(): Boolean {
    var node = parent
    while (node != null) {
      val c = node.config
      if (c.contains(SemanticsActions.ScrollBy) ||
        c.contains(SemanticsProperties.VerticalScrollAxisRange) ||
        c.contains(SemanticsProperties.HorizontalScrollAxisRange)
      ) {
        return true
      }
      node = node.parent
    }
    return false
  }

  /** Part of the node is drawn, part of it is cut away by a parent's clip. */
  private fun SemanticsNode.isPartlyClipped(): Boolean {
    val visible = boundsInWindow
    if (visible.width <= 0f || visible.height <= 0f) return false
    return visible.width + TOLERANCE_PX < size.width || visible.height + TOLERANCE_PX < size.height
  }

  /** The window offset on the screen: zero for the activity, the dialog's position for a dialog. */
  private fun SemanticsNode.windowOffset(): Offset = positionOnScreen - positionInWindow

  private fun SemanticsNode.visibleRect(): Rect = boundsInWindow

  private fun SemanticsNode.visibleRectOnScreen(): Rect = boundsInWindow.translate(windowOffset())

  /** The whole node on the screen, clipped or not. */
  private fun SemanticsNode.fullRectOnScreen(): Rect =
    Rect(positionOnScreen, androidx.compose.ui.geometry.Size(size.width.toFloat(), size.height.toFloat()))

  internal fun SemanticsNode.label(): String {
    val c = config
    val text =
      c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        ?: c.getOrNull(SemanticsProperties.EditableText)?.text
    val description = c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ")
    val tag = c.getOrNull(SemanticsProperties.TestTag)
    return listOfNotNull(tag?.let { "#$it" }, text?.take(60)?.let { "\"$it\"" }, description?.take(60)?.let { "[$it]" })
      .ifEmpty { listOf("düğüm $id") }
      .joinToString(" ")
  }
}
