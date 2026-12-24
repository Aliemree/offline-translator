package dev.davidv.translator.security

import java.io.ByteArrayOutputStream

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

  /** Every damaged or hostile entry; [VALID] is excluded. */
  fun all(salt: String): List<Entry> =
    listOf(TRUNCATED, BROKEN_XREF, CYCLIC_PAGES, HUGE_MEDIA_BOX, ZERO_PAGES, DEEP_NESTING, HUGE_STREAM, ACTIVE, LINKED)
      .map { build(it, salt) }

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
        else -> error("unknown corpus entry $name")
      }
    return Entry(name, bytes + "\n% $salt-$name\n".toByteArray(Charsets.ISO_8859_1))
  }

  private const val DEPTH = 100_000

  private fun content() = "BT /F1 24 Tf 72 700 Td ($PAGE_TEXT) Tj ET"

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
  ): ByteArray {
    val fontId = 5 + extra.size
    val content = content()
    val page =
      "<< /Type /Page /Parent 2 0 R /MediaBox $mediaBox /Contents 4 0 R " +
        "/Resources << /Font << /F1 $fontId 0 R >> >>" +
        (annots?.let { " /Annots $it" } ?: "") +
        " $extraPageEntry >>"
    val stream = "<< /Length ${contentLength ?: content.length} >>\nstream\n$content\nendstream"
    return pdf(
      listOf(
        "<< /Type /Catalog /Pages 2 0 R $catalogExtra>>",
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        page,
        stream,
      ) + extra + "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
      xrefShift,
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

  /** Writes [objects] numbered from 1 with a cross-reference table; [xrefShift] moves every offset. */
  private fun pdf(
    objects: List<String>,
    xrefShift: Int,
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
    write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n${xref + xrefShift}\n%%EOF\n")
    return out.toByteArray()
  }
}
