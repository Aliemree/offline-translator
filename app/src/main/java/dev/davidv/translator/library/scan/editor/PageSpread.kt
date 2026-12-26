package dev.davidv.translator.library.scan.editor

import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad
import kotlin.math.hypot

/**
 * Two facing book pages photographed as one: an outline that, turned as the page is shown, is
 * clearly wider than tall. A single book or document page is upright (about 0.7), a spread about
 * 1.4; a landscape document page is as wide as a spread, so the editor offers the split and never
 * splits by itself.
 */
object PageSpread {
  /** Width to height at and above which an outline is offered as two pages. */
  const val MIN_RATIO = 1.15f

  /**
   * Whether [quad] (pixels of the upright original), shown turned [rotation] quarter turns
   * clockwise, has the shape of two facing pages.
   */
  fun looksLikeSpread(
    quad: DocumentQuad,
    rotation: Int,
  ): Boolean {
    val (tl, tr, br, bl) = shown(quad, rotation)
    val width = (distance(tl, tr) + distance(bl, br)) / 2f
    val height = (distance(tl, bl) + distance(tr, br)) / 2f
    return height > 0f && width / height >= MIN_RATIO
  }

  /**
   * The outlines of the left and the right page of [quad] as shown turned [rotation] quarter turns
   * clockwise, split at the middle of its top and bottom edges, each in pixels of the upright
   * original like [quad].
   */
  fun split(
    quad: DocumentQuad,
    rotation: Int,
  ): Pair<DocumentQuad, DocumentQuad> {
    val (tl, tr, br, bl) = shown(quad, rotation)
    val top = middle(tl, tr)
    val bottom = middle(bl, br)
    return stored(listOf(tl, top, bottom, bl), rotation) to stored(listOf(top, tr, br, bottom), rotation)
  }

  /** The whole upright original of [width] x [height] pixels as an outline. */
  fun whole(
    width: Int,
    height: Int,
  ): DocumentQuad {
    val w = width.toFloat()
    val h = height.toFloat()
    return DocumentQuad(DocumentPoint(0f, 0f), DocumentPoint(w, 0f), DocumentPoint(w, h), DocumentPoint(0f, h))
  }

  /**
   * The corners of [quad] in the order they are shown after [rotation] clockwise quarter turns:
   * top left, top right, bottom right, bottom left. A clockwise turn brings the stored bottom left
   * corner to the top left.
   */
  private fun shown(
    quad: DocumentQuad,
    rotation: Int,
  ): List<DocumentPoint> {
    val corners = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
    val turns = rotation.mod(4)
    return List(4) { corners[(it - turns).mod(4)] }
  }

  /** The stored outline whose corners, shown after [rotation] turns, are [shown]. */
  private fun stored(
    shown: List<DocumentPoint>,
    rotation: Int,
  ): DocumentQuad {
    val turns = rotation.mod(4)
    val corners = List(4) { shown[(it + turns).mod(4)] }
    return DocumentQuad(corners[0], corners[1], corners[2], corners[3])
  }

  private fun middle(
    a: DocumentPoint,
    b: DocumentPoint,
  ): DocumentPoint = DocumentPoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)

  private fun distance(
    a: DocumentPoint,
    b: DocumentPoint,
  ): Float = hypot(a.x - b.x, a.y - b.y)
}
