package dev.davidv.translator.library

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Writes PDFs with a table of contents (outline), which the platform [android.graphics.pdf.PdfDocument]
 * cannot produce. Each page is A4 and shows "Sayfa N" in large type, so a jump is visible on screen.
 */
object OutlinedPdf {
  /** One outline entry: [pageIndex] is 0-based, [depth] 0 for a top-level entry. */
  data class Entry(
    val title: String,
    val pageIndex: Int,
    val depth: Int = 0,
  )

  private const val WIDTH = 595
  private const val HEIGHT = 842

  /**
   * A PDF of [pages] pages with [outline] as its table of contents; an empty [outline] gives a PDF
   * without one. An entry's parent is the nearest earlier entry one level up.
   */
  fun create(
    context: Context,
    pages: Int,
    outline: List<Entry>,
  ): File {
    val file = File(context.cacheDir, "outlined-${UUID.randomUUID()}.pdf")
    // The comment makes every file unique, so the library never refuses one as already imported.
    file.writeBytes(bytes(pages, outline, comment = UUID.randomUUID().toString()))
    return file
  }

  fun bytes(
    pages: Int,
    outline: List<Entry>,
    comment: String = "",
  ): ByteArray {
    // Object numbers: 1 catalog, 2 page tree, 3 font, 4 outline root, then a page and its
    // content stream per page, then one object per outline entry.
    val pageObj = { i: Int -> 5 + 2 * i }
    val contentObj = { i: Int -> 6 + 2 * i }
    val itemObj = { i: Int -> 5 + 2 * pages + i }
    val objects = sortedMapOf<Int, ByteArray>()
    val withOutline = outline.isNotEmpty()
    objects[1] =
      ("<< /Type /Catalog /Pages 2 0 R" + (if (withOutline) " /Outlines 4 0 R /PageMode /UseOutlines" else "") + " >>").ascii()
    objects[2] = "<< /Type /Pages /Kids [${(0 until pages).joinToString(" ") { "${pageObj(it)} 0 R" }}] /Count $pages >>".ascii()
    objects[3] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".ascii()
    for (i in 0 until pages) {
      objects[pageObj(i)] =
        (
          "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $WIDTH $HEIGHT] " +
            "/Resources << /Font << /F1 3 0 R >> >> /Contents ${contentObj(i)} 0 R >>"
        ).ascii()
      val stream = "BT /F1 48 Tf 72 700 Td (Sayfa ${i + 1}) Tj ET"
      objects[contentObj(i)] = "<< /Length ${stream.length} >>\nstream\n$stream\nendstream".ascii()
    }
    if (withOutline) {
      val parents =
        outline.indices.map { i ->
          val depth = outline[i].depth
          if (depth == 0) null else (i - 1 downTo 0).first { outline[it].depth == depth - 1 }
        }
      val children = { parent: Int? -> outline.indices.filter { parents[it] == parent } }
      val top = children(null)
      objects[4] = "<< /Type /Outlines /First ${itemObj(top.first())} 0 R /Last ${itemObj(top.last())} 0 R /Count ${top.size} >>".ascii()
      outline.forEachIndexed { i, entry ->
        val siblings = children(parents[i])
        val at = siblings.indexOf(i)
        val kids = children(i)
        val dict = StringBuilder()
        dict.append("<< /Title <${utf16Hex(entry.title)}> /Parent ${parents[i]?.let(itemObj) ?: 4} 0 R")
        dict.append(" /Dest [${pageObj(entry.pageIndex)} 0 R /XYZ null null null]")
        if (at > 0) dict.append(" /Prev ${itemObj(siblings[at - 1])} 0 R")
        if (at < siblings.size - 1) dict.append(" /Next ${itemObj(siblings[at + 1])} 0 R")
        if (kids.isNotEmpty()) dict.append(" /First ${itemObj(kids.first())} 0 R /Last ${itemObj(kids.last())} 0 R /Count -${kids.size}")
        dict.append(" >>")
        objects[itemObj(i)] = dict.toString().ascii()
      }
    }
    val out = ByteArrayOutputStream()
    out.write("%PDF-1.4\n%$comment\n".ascii())
    val offsets = IntArray(objects.lastKey() + 1)
    for ((number, body) in objects) {
      offsets[number] = out.size()
      out.write("$number 0 obj\n".ascii())
      out.write(body)
      out.write("\nendobj\n".ascii())
    }
    val xref = out.size()
    val table = StringBuilder("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
    for (number in 1 until offsets.size) {
      val line = if (number in objects) String.format(Locale.ROOT, "%010d 00000 n \n", offsets[number]) else "0000000000 65535 f \n"
      table.append(line)
    }
    table.append("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    out.write(table.toString().ascii())
    return out.toByteArray()
  }

  private fun String.ascii(): ByteArray = toByteArray(Charsets.ISO_8859_1)

  /** A PDF text string in UTF-16BE with its byte-order mark, as hex. */
  private fun utf16Hex(text: String): String =
    "FEFF" + text.toByteArray(Charsets.UTF_16BE).joinToString("") { String.format(Locale.ROOT, "%02X", it.toInt() and 0xFF) }
}
