package dev.davidv.translator.library.scan.recognize

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import uniffi.bindings.RecognizedLine
import uniffi.bindings.RecognizedPage
import uniffi.bindings.RecognizedWord
import uniffi.bindings.TextDirection
import uniffi.bindings.WordLevel
import uniffi.translator_align.DocumentPoint
import uniffi.translator_align.DocumentQuad

class RecognizedPageJsonTest {
  @Test
  fun roundTripKeepsTurkishAndQuads() {
    // A tilted quad with fractional corners: every coordinate must come back as the same float.
    val tilted =
      DocumentQuad(
        topLeft = DocumentPoint(101.25f, 40.125f),
        topRight = DocumentPoint(260.333f, 44.7f),
        bottomRight = DocumentPoint(259.9f, 75.01f),
        bottomLeft = DocumentPoint(100.5f, 70.0001f),
      )
    val original =
      RecognizedPage(
        recognizerId = "printed-ppocr",
        recognizerVersion = "latin-v5:7340032",
        width = 2480u,
        height = 3508u,
        lines =
          listOf(
            RecognizedLine(
              words =
                listOf(
                  RecognizedWord("Bugün", tilted, 0.97f, WordLevel.OK),
                  RecognizedWord("çarşıya", box(270f, 41f, 180f, 33f), 0.91f, WordLevel.OK),
                  RecognizedWord("ĞÜŞİÖÇ ığüşöç", box(460f, 41f, 220f, 33f), 0.88f, WordLevel.OK),
                ),
              direction = TextDirection.LTR,
              script = "latin",
              lineConfidence = 0.93f,
              quad = box(100f, 40f, 600f, 36f),
            ),
          ),
      )

    val json = RecognizedPageJson.encode(original)

    assertEquals(original, RecognizedPageJson.decode(json))
    // The text is stored as text, not as escapes the next reader must undo.
    assertEquals(true, json.contains("çarşıya"))
  }

  @Test
  fun levelsAndDirectionPreserved() {
    val original =
      page(
        line(listOf("Tamam" to WordLevel.OK, "bak" to WordLevel.CHECK, "#" to WordLevel.UNREADABLE)),
        line(
          listOf("كتاب" to WordLevel.OK, "سنة" to WordLevel.CHECK, "1290" to WordLevel.OK),
          row = 1,
          direction = TextDirection.RTL,
          script = "arabic",
        ),
      )

    val decoded = RecognizedPageJson.decode(RecognizedPageJson.encode(original))

    assertEquals(original, decoded)
    assertEquals(listOf(WordLevel.OK, WordLevel.CHECK, WordLevel.UNREADABLE), decoded.lines[0].words.map { it.level })
    assertEquals(TextDirection.RTL, decoded.lines[1].direction)
    assertEquals(listOf("كتاب", "سنة", "1290"), decoded.lines[1].words.map { it.text })
    assertEquals("arabic", decoded.lines[1].script)
  }

  @Test
  fun unknownFieldsIgnored() {
    val original = page(line(listOf("Merhaba" to WordLevel.OK, "dünya" to WordLevel.CHECK)))
    val root = Json.parseToJsonElement(RecognizedPageJson.encode(original)).jsonObject
    // A file written by a newer app version: extra fields at every level, an unknown word level.
    val lines = root.getValue("lines").jsonArray
    val firstLine = lines[0].jsonObject
    val words = firstLine.getValue("words").jsonArray
    val newerWord = JsonObject(words[1].jsonObject + mapOf("level" to JsonPrimitive("DOUBTFUL"), "alternatives" to JsonArray(emptyList())))
    val newerLine = JsonObject(firstLine + mapOf("words" to JsonArray(listOf(words[0], newerWord)), "baseline" to JsonPrimitive(12)))
    val newer =
      JsonObject(root + mapOf("lines" to JsonArray(listOf(newerLine)), "engine" to JsonObject(mapOf("threads" to JsonPrimitive(4)))))

    val decoded = RecognizedPageJson.decode(newer.toString())

    assertEquals(original.lines[0].words[0], decoded.lines[0].words[0])
    // A level this version does not know is shown for checking, never taken as read correctly.
    assertEquals(WordLevel.CHECK, decoded.lines[0].words[1].level)
    assertEquals("dünya", decoded.lines[0].words[1].text)
  }

  @Test
  fun damagedFileIsRejected() {
    assertThrows(IllegalArgumentException::class.java) { RecognizedPageJson.decode("{\"lines\":") }
    assertThrows(IllegalArgumentException::class.java) { RecognizedPageJson.decode("{\"width\":10}") }
    assertThrows(IllegalArgumentException::class.java) { RecognizedPageJson.decode("[]") }
  }
}
