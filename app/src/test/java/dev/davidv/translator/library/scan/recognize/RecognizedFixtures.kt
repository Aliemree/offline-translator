package dev.davidv.translator.library.scan.recognize

import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/** An upright box from ([left], [top]) of [width] x [height] pixels. */
internal fun box(
  left: Float,
  top: Float,
  width: Float,
  height: Float,
): DocumentQuad =
  DocumentQuad(
    topLeft = DocumentPoint(left, top),
    topRight = DocumentPoint(left + width, top),
    bottomRight = DocumentPoint(left + width, top + height),
    bottomLeft = DocumentPoint(left, top + height),
  )

/** One line of [words] laid out left to right, 60 px per word, on row [row]. */
internal fun line(
  words: List<Pair<String, WordLevel>>,
  row: Int = 0,
  direction: TextDirection = TextDirection.LTR,
  script: String = "latin",
): RecognizedLine {
  val top = 40f + row * 50f
  val recognized =
    words.mapIndexed { index, (text, level) ->
      RecognizedWord(text, box(20f + index * 60f, top, 55f, 30f), if (level == WordLevel.OK) 0.95f else 0.4f, level)
    }
  return RecognizedLine(recognized, direction, script, 0.9f, box(20f, top, 60f * words.size, 30f))
}

internal fun page(
  vararg lines: RecognizedLine,
  width: Int = 1240,
  height: Int = 1754,
): RecognizedPage = RecognizedPage("printed-ppocr", "test", width.toUInt(), height.toUInt(), lines.toList())

/** A page of [total] words of which [flagged] are CHECK (alternating with UNREADABLE). */
internal fun pageWithFlags(
  total: Int,
  flagged: Int,
): RecognizedPage {
  val words =
    List(total) { index ->
      val level =
        when {
          index >= flagged -> WordLevel.OK
          index % 2 == 0 -> WordLevel.CHECK
          else -> WordLevel.UNREADABLE
        }
      "kelime$index" to level
    }
  return page(*words.chunked(10).mapIndexed { row, chunk -> line(chunk, row) }.toTypedArray())
}
