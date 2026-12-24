package dev.davidv.translator.library.scan.session

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * The stored form of a page outline (`scan_pages.quadJson`): corners in pixels of the upright
 * original, `{"tl":[x,y],"tr":[x,y],"br":[x,y],"bl":[x,y]}`. Coordinates round-trip exactly,
 * because every float is written as the double of the same value.
 */
object QuadJson {
  fun encode(quad: DocumentQuad): String =
    JSONObject()
      .put(TOP_LEFT, point(quad.topLeft))
      .put(TOP_RIGHT, point(quad.topRight))
      .put(BOTTOM_RIGHT, point(quad.bottomRight))
      .put(BOTTOM_LEFT, point(quad.bottomLeft))
      .toString()

  /** The outline in [json], or null when it is not a complete outline of finite coordinates. */
  fun decode(json: String): DocumentQuad? {
    try {
      val root = JSONObject(json)
      return DocumentQuad(
        topLeft = point(root.getJSONArray(TOP_LEFT)) ?: return null,
        topRight = point(root.getJSONArray(TOP_RIGHT)) ?: return null,
        bottomRight = point(root.getJSONArray(BOTTOM_RIGHT)) ?: return null,
        bottomLeft = point(root.getJSONArray(BOTTOM_LEFT)) ?: return null,
      )
    } catch (_: JSONException) {
      return null
    }
  }

  private fun point(point: DocumentPoint): JSONArray = JSONArray().put(point.x.toDouble()).put(point.y.toDouble())

  private fun point(array: JSONArray): DocumentPoint? {
    if (array.length() != 2) return null
    val x = array.getDouble(0).toFloat()
    val y = array.getDouble(1).toFloat()
    return if (x.isFinite() && y.isFinite()) DocumentPoint(x, y) else null
  }

  private const val TOP_LEFT = "tl"
  private const val TOP_RIGHT = "tr"
  private const val BOTTOM_RIGHT = "br"
  private const val BOTTOM_LEFT = "bl"
}

/** `scan_pages.quadSource` of an outline the user set or confirmed after changing it. */
const val QUAD_SOURCE_USER = "USER"
