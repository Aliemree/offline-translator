package dev.davidv.translator.security

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * Damaged and hostile PDFs built in memory, so the repository holds no PDF files. The same corpus
 * is built by `app/src/main/bindings/tests/malformed_pdf.rs` for the native reader.
 *
 * Every entry ends with a unique comment line, so two runs never import identical bytes.
 */
object MalformedPdfCorpus {
  data class Entry(
    val name: String,
    val bytes: ByteArray,
  )

  /** Text drawn on the page of [VALID]; it sits inside the link rectangle of [LINKED]. */
  const val PAGE_TEXT = "Bozuk dosya denemesi"

  /** File name carried inside [ACTIVE]; it must never appear on disk. */
  const val EMBEDDED_NAME = "okumahane-embedded-marker.txt"

  /** Address of the link annotation in [LINKED] and of every action in [ACTIVE]. */
  const val LINK_URL = "https://example.invalid/okumahane-link"

  const val VALID = "valid"
  const val TRUNCATED = "truncated"
  const val BROKEN_XREF = "broken-xref"
  const val CYCLIC_PAGES = "cyclic-pages"
  const val HUGE_MEDIA_BOX = "huge-media-box"
  const val ZERO_PAGES = "zero-pages"
  const val DEEP_NESTING = "deep-nesting"
  const val HUGE_STREAM = "huge-stream"
  const val ACTIVE = "active-content"
  const val LINKED = "external-link"
  const val FLATE_BOMB = "flate-bomb"
  const val HUGE_IMAGE = "huge-image"
  const val ENCRYPTED = "encrypted"
  const val PAGE_TREE_DAG = "page-tree-dag"
  const val EXTREME_ASPECT = "extreme-aspect"

  /** Every damaged or hostile entry; [VALID] is excluded. */
  fun all(salt: String): List<Entry> =
    listOf(
      TRUNCATED,
      BROKEN_XREF,
      CYCLIC_PAGES,
      HUGE_MEDIA_BOX,
      ZERO_PAGES,
      DEEP_NESTING,
      HUGE_STREAM,
      ACTIVE,
      LINKED,
      FLATE_BOMB,
      HUGE_IMAGE,
      ENCRYPTED,
      PAGE_TREE_DAG,
      EXTREME_ASPECT,
    ).map { build(it, salt) }

  fun build(
    name: String,
    salt: String,
  ): Entry {
    val bytes =
      when (name) {
        VALID -> onePage()
        TRUNCATED -> onePage().let { it.copyOf(it.size / 2) }
        BROKEN_XREF -> onePage(xrefShift = 7)
        CYCLIC_PAGES ->
          pdf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            // The page tree lists itself and its parent as kids.
            "<< /Type /Pages /Kids [2 0 R 3 0 R] /Count 2 >>",
            "<< /Type /Pages /Parent 2 0 R /Kids [2 0 R 3 0 R] /Count 2 >>",
          )
        HUGE_MEDIA_BOX -> onePage(mediaBox = "[0 0 200000 200000]")
        ZERO_PAGES -> pdf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [] /Count 0 >>")
        DEEP_NESTING -> onePage(extraPageEntry = "/Deep ${"[".repeat(DEPTH)}${"]".repeat(DEPTH)}")
        HUGE_STREAM -> onePage(contentLength = "99999999999")
        ACTIVE -> active()
        LINKED -> onePage(annots = "[5 0 R]", extra = listOf(linkAnnotation()))
        // 128 MiB of spaces before the text, compressed to about 128 KiB.
        FLATE_BOMB -> onePage(contentStream = flateBomb())
        // A 100 000 x 100 000 image backed by four bytes, drawn over the whole page.
        HUGE_IMAGE ->
          onePage(
            contentPrefix = "q 612 0 0 792 0 0 cm /Im1 Do Q ",
            resourcesExtra = " /XObject << /Im1 5 0 R >>",
            extra =
              listOf(
                "<< /Type /XObject /Subtype /Image /Width 100000 /Height 100000 /ColorSpace /DeviceGray " +
                  "/BitsPerComponent 8 /Length 4 >>\nstream\n\u0000\u0000\u0000\u0000\nendstream",
              ),
          )
        // Standard security handler whose user password is not empty, so the file needs a password.
        ENCRYPTED ->
          onePage(
            extra = listOf("<< /Filter /Standard /V 1 /R 2 /O <${"ab".repeat(32)}> /U <${"cd".repeat(32)}> /P -44 >>"),
            trailerExtra = " /Encrypt 5 0 R /ID [<${"01".repeat(16)}> <${"01".repeat(16)}>]",
          )
        PAGE_TREE_DAG -> pageTreeDag()
        EXTREME_ASPECT -> onePage(mediaBox = "[0 0 3 14400]")
        else -> error("unknown corpus entry $name")
      }
    return Entry(name, bytes + "\n% $salt-$name\n".toByteArray(Charsets.ISO_8859_1))
  }

  private const val DEPTH = 100_000

  private fun content() = "BT /F1 24 Tf 72 700 Td ($PAGE_TEXT) Tj ET"

  private const val BOMB_BYTES = 128 shl 20
  private const val DAG_LEVELS = 24

  /** A content stream that inflates to [BOMB_BYTES] spaces followed by the page text; bytes as Latin-1. */
  private fun flateBomb(): String {
    val deflater = Deflater(Deflater.BEST_COMPRESSION)
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    val spaces = ByteArray(1 shl 20) { ' '.code.toByte() }

    fun drain() {
      while (!deflater.needsInput()) {
        val n = deflater.deflate(buffer)
        if (n == 0) break
        out.write(buffer, 0, n)
      }
    }
    repeat(BOMB_BYTES / spaces.size) {
      deflater.setInput(spaces)
      drain()
    }
    deflater.setInput(content().toByteArray(Charsets.ISO_8859_1))
    drain()
    deflater.finish()
    while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
    deflater.end()
    val data = String(out.toByteArray(), Charsets.ISO_8859_1)
    return "<< /Length ${data.length} /Filter /FlateDecode >>\nstream\n$data\nendstream"
  }

  /**
   * A page tree of [DAG_LEVELS] levels in which every node lists the same child twice, so one page
   * object stands for 2^[DAG_LEVELS] pages.
   */
  private fun pageTreeDag(): ByteArray {
    val firstNode = 2
    val pageId = firstNode + DAG_LEVELS
    val nodes =
      (0 until DAG_LEVELS).map { level ->
        val child = if (level == DAG_LEVELS - 1) pageId else firstNode + level + 1
        "<< /Type /Pages /Kids [$child 0 R $child 0 R] /Count ${1L shl (DAG_LEVELS - level)} >>"
      }
    val page =
      "<< /Type /Page /Parent ${pageId - 1} 0 R /MediaBox [0 0 612 792] /Contents ${pageId + 1} 0 R " +
        "/Resources << /Font << /F1 ${pageId + 2} 0 R >> >> >>"
    val stream = "<< /Length ${content().length} >>\nstream\n${content()}\nendstream"
    return pdf(
      listOf("<< /Type /Catalog /Pages $firstNode 0 R >>") + nodes + page + stream +
        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
      0,
    )
  }

  private fun linkAnnotation() = "<< /Type /Annot /Subtype /Link /Rect [0 0 612 792] /Border [0 0 0] /A << /S /URI /URI ($LINK_URL) >> >>"

  /** Catalog 1, pages 2, page 3, content 4, then [extra] objects from 5 on, font last. */
  private fun onePage(
    mediaBox: String = "[0 0 612 792]",
    extraPageEntry: String = "",
    annots: String? = null,
    contentLength: String? = null,
    catalogExtra: String = "",
    extra: List<String> = emptyList(),
    xrefShift: Int = 0,
    contentPrefix: String = "",
    resourcesExtra: String = "",
    contentStream: String? = null,
    trailerExtra: String = "",
  ): ByteArray {
    val fontId = 5 + extra.size
    val content = contentPrefix + content()
    val page =
      "<< /Type /Page /Parent 2 0 R /MediaBox $mediaBox /Contents 4 0 R " +
        "/Resources << /Font << /F1 $fontId 0 R >>$resourcesExtra >>" +
        (annots?.let { " /Annots $it" } ?: "") +
        " $extraPageEntry >>"
    val stream = contentStream ?: "<< /Length ${contentLength ?: content.length} >>\nstream\n$content\nendstream"
    return pdf(
      listOf(
        "<< /Type /Catalog /Pages 2 0 R $catalogExtra>>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        page,
        stream,
      ) + extra + "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
      xrefShift,
      trailerExtra,
    )
  }

  /** JavaScript open action, a launch action, an embedded file and a URI action on one page. */
  private fun active(): ByteArray {
    val js = "<< /S /JavaScript /JS (app.launchURL\\(\"$LINK_URL\", true\\); this.exportDataObject\\({cName: \"$EMBEDDED_NAME\", nLaunch: 2}\\);) >>"
    val launch = "<< /Type /Annot /Subtype /Link /Rect [0 0 612 792] /A << /S /Launch /F ($EMBEDDED_NAME) /NewWindow true >> >>"
    val embedded = "<< /Type /EmbeddedFile /Length 11 >>\nstream\nhello world\nendstream"
    val fileSpec = "<< /Type /Filespec /F ($EMBEDDED_NAME) /UF ($EMBEDDED_NAME) /EF << /F 7 0 R >> >>"
    return onePage(
      annots = "[6 0 R]",
      catalogExtra = "/OpenAction 5 0 R /AA << /WC 5 0 R >> /Names << /EmbeddedFiles << /Names [($EMBEDDED_NAME) 8 0 R] >> /JavaScript << /Names [(run) 5 0 R] >> >> ",
      extra = listOf(js, launch, embedded, fileSpec),
    )
  }

  private fun pdf(vararg objects: String): ByteArray = pdf(objects.toList(), 0)

  /**
   * Writes [objects] (Latin-1 text) numbered from 1 with a cross-reference table; [xrefShift]
   * moves every offset and [trailerExtra] is added to the trailer dictionary.
   */
  private fun pdf(
    objects: List<String>,
    xrefShift: Int,
    trailerExtra: String = "",
  ): ByteArray {
    val out = ByteArrayOutputStream()

    fun write(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
    write("%PDF-1.7\n%âãÏÓ\n")
    val offsets =
      objects.mapIndexed { index, body ->
        val offset = out.size()
        write("${index + 1} 0 obj\n$body\nendobj\n")
        offset
      }
    val xref = out.size()
    write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
    offsets.forEach { write("%010d 00000 n \n".format(it + xrefShift)) }
    write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R$trailerExtra >>\nstartxref\n${xref + xrefShift}\n%%EOF\n")
    return out.toByteArray()
  }
}
