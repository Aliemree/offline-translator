package dev.davidv.translator.library.scan.recognize

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.longOrNull
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

/**
 * The stored form of a recognized page (`rec_<page>_v<version>.json` in the session directory).
 * Every recognition file is written and read through this object only, so its layout has one
 * definition:
 *
 * `{"recognizer","version","width","height","lines":[{"direction","script","confidence","quad",
 * "words":[{"text","quad","confidence","level"}]}]}`, quads as `[x0,y0,x1,y1,x2,y2,x3,y3]` from the
 * top-left corner clockwise, in processed-page pixels.
 *
 * Text is stored as UTF-8 text and floats as their shortest exact decimal form, so a round trip
 * returns an equal page. Fields this version does not know are ignored, and a word level it does
 * not know reads as [WordLevel.CHECK]: a newer file never makes a doubtful word look certain.
 */
object RecognizedPageJson {
  private val json = Json { ignoreUnknownKeys = true }

  fun encode(page: RecognizedPage): String =
    JsonObject(
      mapOf(
        RECOGNIZER to JsonPrimitive(page.recognizerId),
        VERSION to JsonPrimitive(page.recognizerVersion),
        WIDTH to JsonPrimitive(page.width.toLong()),
        HEIGHT to JsonPrimitive(page.height.toLong()),
        LINES to JsonArray(page.lines.map(::encodeLine)),
      ),
    ).toString()

  /** The page in [text]; throws [IllegalArgumentException] when it is not a complete recognition file. */
  fun decode(text: String): RecognizedPage {
    val root =
      try {
        json.parseToJsonElement(text)
      } catch (e: SerializationException) {
        throw IllegalArgumentException("recognition file is not JSON", e)
      }
    require(root is JsonObject) { "recognition file is not an object" }
    return RecognizedPage(
      recognizerId = root.string(RECOGNIZER),
      recognizerVersion = root.string(VERSION),
      width = root.dimension(WIDTH),
      height = root.dimension(HEIGHT),
      lines = root.array(LINES).map { decodeLine(it.obj()) },
    )
  }

  private fun encodeLine(line: RecognizedLine): JsonObject =
    JsonObject(
      mapOf(
        DIRECTION to JsonPrimitive(line.direction.name),
        SCRIPT to JsonPrimitive(line.script),
        CONFIDENCE to JsonPrimitive(line.lineConfidence),
        QUAD to encodeQuad(line.quad),
        WORDS to JsonArray(line.words.map(::encodeWord)),
      ),
    )

  private fun encodeWord(word: RecognizedWord): JsonObject =
    JsonObject(
      mapOf(
        TEXT to JsonPrimitive(word.text),
        QUAD to encodeQuad(word.quad),
        CONFIDENCE to JsonPrimitive(word.confidence),
        LEVEL to JsonPrimitive(word.level.name),
      ),
    )

  private fun encodeQuad(quad: DocumentQuad): JsonArray =
    JsonArray(
      listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft).flatMap { listOf(JsonPrimitive(it.x), JsonPrimitive(it.y)) },
    )

  private fun decodeLine(line: JsonObject): RecognizedLine =
    RecognizedLine(
      words = line.array(WORDS).map { decodeWord(it.obj()) },
      direction = if (line.string(DIRECTION) == TextDirection.RTL.name) TextDirection.RTL else TextDirection.LTR,
      script = line.string(SCRIPT),
      lineConfidence = line.float(CONFIDENCE),
      quad = decodeQuad(line.array(QUAD)),
    )

  private fun decodeWord(word: JsonObject): RecognizedWord =
    RecognizedWord(
      text = word.string(TEXT),
      quad = decodeQuad(word.array(QUAD)),
      confidence = word.float(CONFIDENCE),
      level = WordLevel.entries.firstOrNull { it.name == word.string(LEVEL) } ?: WordLevel.CHECK,
    )

  private fun decodeQuad(array: JsonArray): DocumentQuad {
    require(array.size == QUAD_NUMBERS) { "a quad has $QUAD_NUMBERS numbers" }
    val v = array.map { (it as? JsonPrimitive)?.floatOrNull?.takeIf(Float::isFinite) ?: throw IllegalArgumentException("bad quad number") }
    return DocumentQuad(DocumentPoint(v[0], v[1]), DocumentPoint(v[2], v[3]), DocumentPoint(v[4], v[5]), DocumentPoint(v[6], v[7]))
  }

  private fun JsonElement.obj(): JsonObject = this as? JsonObject ?: throw IllegalArgumentException("expected an object")

  private fun JsonObject.string(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: throw IllegalArgumentException("missing $key")

  private fun JsonObject.float(key: String): Float =
    (get(key) as? JsonPrimitive)?.floatOrNull ?: throw IllegalArgumentException("missing $key")

  private fun JsonObject.array(key: String): JsonArray = get(key) as? JsonArray ?: throw IllegalArgumentException("missing $key")

  private fun JsonObject.dimension(key: String): UInt {
    val value = (get(key) as? JsonPrimitive)?.longOrNull ?: throw IllegalArgumentException("missing $key")
    require(value in 0..UInt.MAX_VALUE.toLong()) { "$key out of range" }
    return value.toUInt()
  }

  private const val QUAD_NUMBERS = 8
  private const val RECOGNIZER = "recognizer"
  private const val VERSION = "version"
  private const val WIDTH = "width"
  private const val HEIGHT = "height"
  private const val LINES = "lines"
  private const val DIRECTION = "direction"
  private const val SCRIPT = "script"
  private const val CONFIDENCE = "confidence"
  private const val QUAD = "quad"
  private const val WORDS = "words"
  private const val TEXT = "text"
  private const val LEVEL = "level"
}
