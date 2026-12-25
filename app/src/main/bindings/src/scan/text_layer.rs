//! Invisible text layer for searchable scanned pages.
//!
//! Every recognised word is drawn in text render mode 3 (neither filled nor
//! stroked) with a tiny embedded "glyphless" TrueType font, so the page looks
//! exactly like the scan while search, selection and copy find the words in
//! place. The font has two glyphs, `.notdef` and glyph 1, both a rectangle the
//! full height of the em: whatever glyph a reader picks for a code, the
//! character box covers the word box from the baseline to the top. Codes are
//! UTF-16 code units under `/Identity-H`, and the `ToUnicode` map sends each
//! code to the same code unit, so the extracted text is exactly the
//! recognised text (no case or form changes).

use std::fmt::Write as _;
use std::io::{self, Write};
use std::sync::OnceLock;

use translator::doc_align::{DocumentPoint, DocumentQuad};

use super::pdf_writer::{PdfStream, num};
use super::recognized::{RecognizedPage, RecognizedWord, TextDirection, WordLevel, rtl_reorder};

/// Font design units per em.
const UNITS_PER_EM: u16 = 1000;
/// Advance width of both glyphs in font units; `/DW` in the PDF matches it.
const ADVANCE: u16 = 500;
/// Resource name of the text layer font on every hybrid page.
pub(crate) const FONT_RESOURCE: &str = "/FTL";
/// Smallest horizontal scale, in percent, given to a space between words so
/// touching words still get a space character of non-zero width.
const MIN_SPACE_SCALE: f32 = 1.0;

/// The embedded glyphless font (a few hundred bytes, built once).
pub(crate) fn glyphless_font() -> &'static [u8] {
    static FONT: OnceLock<Vec<u8>> = OnceLock::new();
    FONT.get_or_init(build_glyphless_font)
}

/// Writes the font file, descriptor, CID font, `ToUnicode` map and `Type0`
/// font objects and returns the id of the `Type0` font that pages reference.
pub(crate) fn write_glyphless_font_objects(pdf: &mut PdfStream<impl Write>) -> io::Result<u32> {
    let file_id = pdf.reserve();
    let descriptor_id = pdf.reserve();
    let cid_font_id = pdf.reserve();
    let to_unicode_id = pdf.reserve();
    let type0_id = pdf.reserve();

    let font = glyphless_font();
    pdf.stream(file_id, &format!(" /Length1 {}", font.len()), font)?;
    let descriptor = format!(
        "<< /Type /FontDescriptor /FontName /GlyphLessFont /Flags 5 \
         /FontBBox [0 0 {ADVANCE} {UNITS_PER_EM}] /ItalicAngle 0 /Ascent {UNITS_PER_EM} \
         /Descent 0 /CapHeight {UNITS_PER_EM} /StemV 80 /FontFile2 {file_id} 0 R >>"
    );
    pdf.object(descriptor_id, descriptor.as_bytes())?;
    let cid_font = format!(
        "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /GlyphLessFont \
         /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> \
         /FontDescriptor {descriptor_id} 0 R /DW {ADVANCE} /CIDToGIDMap /Identity >>"
    );
    pdf.object(cid_font_id, cid_font.as_bytes())?;
    pdf.stream(to_unicode_id, "", to_unicode_cmap().as_bytes())?;
    let type0 = format!(
        "<< /Type /Font /Subtype /Type0 /BaseFont /GlyphLessFont /Encoding /Identity-H \
         /DescendantFonts [{cid_font_id} 0 R] /ToUnicode {to_unicode_id} 0 R >>"
    );
    pdf.object(type0_id, type0.as_bytes())?;
    Ok(type0_id)
}

/// Every two-byte code maps to the UTF-16 code unit with the same value.
///
/// A `bfrange` may vary only the last byte of its codes, so the map has one
/// range per high byte (`<XX00> <XXFF> <XX00>`), in blocks of at most 100
/// entries as the CMap format allows.
fn to_unicode_cmap() -> &'static str {
    static CMAP: OnceLock<String> = OnceLock::new();
    CMAP.get_or_init(|| {
        let mut cmap = String::from(
            "/CIDInit /ProcSet findresource begin\n\
             12 dict begin\n\
             begincmap\n\
             /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n\
             /CMapName /Adobe-Identity-UCS def\n\
             /CMapType 2 def\n\
             1 begincodespacerange\n\
             <0000> <FFFF>\n\
             endcodespacerange\n",
        );
        let highs: Vec<u16> = (0..=0xFF).collect();
        for block in highs.chunks(100) {
            let _ = writeln!(cmap, "{} beginbfrange", block.len());
            for high in block {
                let _ = writeln!(cmap, "<{high:02X}00> <{high:02X}FF> <{high:02X}00>");
            }
            cmap.push_str("endbfrange\n");
        }
        cmap.push_str(
            "endcmap\n\
             CMapName currentdict /CMap defineresource pop\n\
             end\n\
             end\n",
        );
        cmap
    })
}

/// Content stream operators that draw the readable words of `page`
/// invisibly over the page image.
///
/// `page_h_pt` is the page height in points and `pt_per_px` the size of one
/// processed-page pixel in points. Each word gets its own text matrix at the
/// bottom-left corner of its box (rotated with the box) and a horizontal
/// scale that makes the word exactly as wide as its box; a space character
/// fills the gap to the next written word of the line. `Unreadable` words are
/// left out. Right-to-left lines are written the way a page shows them: words
/// from left to right along the line and the characters of each word in
/// visual order (digit and Latin runs forward), so a reader's bidi pass
/// gives back one line in logical order.
pub(crate) fn hybrid_ops(page: &RecognizedPage, page_h_pt: f32, pt_per_px: f32) -> Vec<u8> {
    let mut ops = String::from("BT 3 Tr\n");
    for line in &page.lines {
        let rtl = line.direction == TextDirection::Rtl;
        let mut words: Vec<&RecognizedWord> = line.words.iter().filter(|w| writable(w)).collect();
        if rtl {
            sort_left_to_right(&mut words, &line.quad);
        }
        for (index, word) in words.iter().enumerate() {
            let Some(geometry) = WordGeometry::of(&word.quad, page_h_pt, pt_per_px) else {
                continue;
            };
            let codes = utf16_codes(&word.text, rtl);
            let natural =
                codes.len() as f32 * f32::from(ADVANCE) / f32::from(UNITS_PER_EM) * geometry.height;
            let scale = 100.0 * geometry.width / natural;
            let WordGeometry {
                ux,
                uy,
                x,
                y,
                height,
                ..
            } = geometry;
            let _ = writeln!(
                ops,
                "{FONT_RESOURCE} {} Tf {} Tz {} {} {} {} {} {} Tm <{}> Tj",
                num(f64::from(height)),
                num(f64::from(scale)),
                num(f64::from(ux)),
                num(f64::from(uy)),
                num(f64::from(-uy)),
                num(f64::from(ux)),
                num(f64::from(x)),
                num(f64::from(y)),
                hex(&codes)
            );
            if let Some(next) = words.get(index + 1)
                && let Some(next_geometry) = WordGeometry::of(&next.quad, page_h_pt, pt_per_px)
            {
                // The pen sits at the end of the word; the space reaches the
                // next word's start along this word's baseline.
                let end_x = x + ux * geometry.width;
                let end_y = y + uy * geometry.width;
                let gap = (next_geometry.x - end_x) * ux + (next_geometry.y - end_y) * uy;
                let space_natural = f32::from(ADVANCE) / f32::from(UNITS_PER_EM) * height;
                let space_scale = (100.0 * gap / space_natural).max(MIN_SPACE_SCALE);
                let _ = writeln!(ops, "{} Tz <0020> Tj", num(f64::from(space_scale)));
            }
        }
    }
    ops.push_str("ET\n");
    ops.into_bytes()
}

/// True when the page has at least one word the text layer would write.
pub(crate) fn has_writable_words(page: &RecognizedPage) -> bool {
    page.lines
        .iter()
        .flat_map(|line| &line.words)
        .any(|word| writable(word) && WordGeometry::of(&word.quad, 1.0, 1.0).is_some())
}

fn writable(word: &RecognizedWord) -> bool {
    word.level != WordLevel::Unreadable && !word.text.trim().is_empty()
}

/// Orders words by their position along the line's baseline, leftmost
/// first, so the space after each word spans a positive gap to the next.
fn sort_left_to_right(words: &mut [&RecognizedWord], line_quad: &DocumentQuad) {
    let Some(line) = WordGeometry::of(line_quad, 0.0, 1.0) else {
        return;
    };
    let along = |word: &RecognizedWord| {
        WordGeometry::of(&word.quad, 0.0, 1.0).map_or(0.0, |g| g.x * line.ux + g.y * line.uy)
    };
    words.sort_by(|a, b| along(a).total_cmp(&along(b)));
}

/// UTF-16 code units of `text`; right-to-left words are put in visual order
/// first by [`rtl_reorder`].
fn utf16_codes(text: &str, rtl: bool) -> Vec<u16> {
    if rtl {
        rtl_reorder(text).encode_utf16().collect()
    } else {
        text.encode_utf16().collect()
    }
}

fn hex(codes: &[u16]) -> String {
    let mut out = String::with_capacity(codes.len() * 4);
    for code in codes {
        let _ = write!(out, "{code:04X}");
    }
    out
}

/// A word box in PDF user space (points, bottom-left origin): the baseline
/// direction `(ux, uy)` as a unit vector, the bottom-left corner and the
/// box size.
#[derive(Debug, Clone, Copy)]
struct WordGeometry {
    ux: f32,
    uy: f32,
    x: f32,
    y: f32,
    width: f32,
    height: f32,
}

impl WordGeometry {
    /// `None` for a degenerate box (no width or no height).
    fn of(quad: &DocumentQuad, page_h_pt: f32, pt_per_px: f32) -> Option<Self> {
        let to_pdf = |p: DocumentPoint| (p.x * pt_per_px, page_h_pt - p.y * pt_per_px);
        let (tlx, tly) = to_pdf(quad.top_left);
        let (trx, try_) = to_pdf(quad.top_right);
        let (blx, bly) = to_pdf(quad.bottom_left);
        let (brx, bry) = to_pdf(quad.bottom_right);
        // Average the two long edges and the two short edges so a slightly
        // skewed quad still gives one consistent box.
        let (ax, ay) = (
            (trx - tlx + brx - blx) * 0.5,
            (try_ - tly + bry - bly) * 0.5,
        );
        let width = ax.hypot(ay);
        let height = ((tlx - blx + trx - brx) * 0.5).hypot((tly - bly + try_ - bry) * 0.5);
        if !(width.is_finite() && height.is_finite()) || width <= 0.0 || height <= 0.0 {
            return None;
        }
        Some(Self {
            ux: ax / width,
            uy: ay / width,
            x: blx,
            y: bly,
            width,
            height,
        })
    }
}

/// Font size of Text pages, in points.
pub(crate) const TEXT_FONT_SIZE: f32 = 11.0;
/// Page margin of Text pages, in points.
pub(crate) const TEXT_MARGIN: f32 = 54.0;
/// Distance between two baselines, as a multiple of the font size.
const TEXT_LEADING: f32 = 1.4;
/// Extra space between paragraphs, as a multiple of the line distance.
const PARAGRAPH_GAP: f32 = 0.5;
/// Resource name of the Text page font.
pub(crate) const TEXT_FONT_RESOURCE: &str = "/FTX";

/// Widths and glyph codes of the embedded Text page font.
pub(crate) trait TextFont {
    /// Width of `text` at [`TEXT_FONT_SIZE`], in points.
    fn width(&self, text: &str) -> f32;
    /// `text` as the hex string of its glyph codes, for a `Tj` operand.
    fn codes(&self, text: &str) -> String;
}

/// Content streams of the Text pages that show `paragraphs` on pages of
/// `page_w` × `page_h` points: one stream per PDF page.
///
/// The text is visible, left-aligned and set in [`TEXT_FONT_SIZE`] between
/// margins of [`TEXT_MARGIN`] (less on a page too small for them).
/// Paragraphs follow each other in the given order with a half-line gap;
/// lines break between words, and a word wider than the text column breaks
/// between letters. Runs of white space become one space. Text that does
/// not fit continues on a new page of the same size. Empty paragraphs are
/// left out; with no text at all the result is empty.
pub(crate) fn text_mode_ops(
    paragraphs: &[String],
    page_w: f32,
    page_h: f32,
    font: &impl TextFont,
) -> Vec<Vec<u8>> {
    let margin = TEXT_MARGIN.min(page_w / 6.0).min(page_h / 6.0);
    let column = (page_w - 2.0 * margin).max(TEXT_FONT_SIZE);
    let line_h = TEXT_FONT_SIZE * TEXT_LEADING;
    let top = page_h - margin - TEXT_FONT_SIZE;

    let mut pages: Vec<Vec<u8>> = Vec::new();
    let mut ops = String::new();
    let mut y = top;
    let mut first = true;
    for paragraph in paragraphs {
        let lines = wrap(paragraph, column, font);
        if lines.is_empty() {
            continue;
        }
        if !first {
            y -= line_h * PARAGRAPH_GAP;
        }
        first = false;
        for line in lines {
            if y < margin && !ops.is_empty() {
                pages.push(page_ops(&ops));
                ops.clear();
                y = top;
            }
            let _ = writeln!(
                ops,
                "1 0 0 1 {} {} Tm <{}> Tj",
                num(f64::from(margin)),
                num(f64::from(y)),
                font.codes(&line)
            );
            y -= line_h;
        }
    }
    if !ops.is_empty() {
        pages.push(page_ops(&ops));
    }
    pages
}

fn page_ops(lines: &str) -> Vec<u8> {
    format!(
        "BT\n0 g 0 Tr\n{TEXT_FONT_RESOURCE} {} Tf\n{lines}ET\n",
        num(f64::from(TEXT_FONT_SIZE))
    )
    .into_bytes()
}

/// Lines of `paragraph` no wider than `column` points.
fn wrap(paragraph: &str, column: f32, font: &impl TextFont) -> Vec<String> {
    let mut lines = Vec::new();
    let mut line = String::new();
    for word in paragraph.split_whitespace() {
        let candidate = if line.is_empty() {
            word.to_string()
        } else {
            format!("{line} {word}")
        };
        if font.width(&candidate) <= column {
            line = candidate;
            continue;
        }
        if !line.is_empty() {
            lines.push(std::mem::take(&mut line));
        }
        if font.width(word) <= column {
            line = word.to_string();
            continue;
        }
        // A word longer than the column is cut between letters.
        for c in word.chars() {
            let mut next = line.clone();
            next.push(c);
            if !line.is_empty() && font.width(&next) > column {
                lines.push(std::mem::take(&mut line));
                line.push(c);
            } else {
                line = next;
            }
        }
    }
    if !line.is_empty() {
        lines.push(line);
    }
    lines
}

/// Builds the glyphless TrueType font: two glyphs, both a filled rectangle
/// `ADVANCE` wide and one em high, and the tables a TrueType font needs.
fn build_glyphless_font() -> Vec<u8> {
    let tables: [(&[u8; 4], Vec<u8>); 10] = [
        (b"OS/2", os2_table()),
        (b"cmap", cmap_table()),
        (b"glyf", glyf_table()),
        (b"head", head_table()),
        (b"hhea", hhea_table()),
        (b"hmtx", hmtx_table()),
        (b"loca", loca_table()),
        (b"maxp", maxp_table()),
        (b"name", name_table()),
        (b"post", post_table()),
    ];
    let count = tables.len() as u16;
    let mut font = Vec::with_capacity(640);
    font.extend_from_slice(&0x0001_0000u32.to_be_bytes());
    font.extend_from_slice(&count.to_be_bytes());
    // searchRange, entrySelector, rangeShift for 10 tables.
    font.extend_from_slice(&128u16.to_be_bytes());
    font.extend_from_slice(&3u16.to_be_bytes());
    font.extend_from_slice(&(count * 16 - 128).to_be_bytes());
    let mut offset = 12 + 16 * tables.len();
    let mut head_offset = 0;
    for (tag, data) in &tables {
        if *tag == b"head" {
            head_offset = offset;
        }
        font.extend_from_slice(*tag);
        font.extend_from_slice(&checksum(data).to_be_bytes());
        font.extend_from_slice(&(offset as u32).to_be_bytes());
        font.extend_from_slice(&(data.len() as u32).to_be_bytes());
        offset += data.len().next_multiple_of(4);
    }
    for (_, data) in &tables {
        font.extend_from_slice(data);
        font.resize(font.len().next_multiple_of(4), 0);
    }
    let adjustment = 0xB1B0_AFBAu32.wrapping_sub(checksum(&font));
    font[head_offset + 8..head_offset + 12].copy_from_slice(&adjustment.to_be_bytes());
    font
}

fn checksum(data: &[u8]) -> u32 {
    data.chunks(4).fold(0u32, |sum, chunk| {
        let mut word = [0u8; 4];
        word[..chunk.len()].copy_from_slice(chunk);
        sum.wrapping_add(u32::from_be_bytes(word))
    })
}

/// Appends big-endian 16-bit values.
fn be16(out: &mut Vec<u8>, values: &[u16]) {
    for value in values {
        out.extend_from_slice(&value.to_be_bytes());
    }
}

fn head_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(54);
    t.extend_from_slice(&0x0001_0000u32.to_be_bytes()); // version
    t.extend_from_slice(&0x0001_0000u32.to_be_bytes()); // fontRevision
    t.extend_from_slice(&0u32.to_be_bytes()); // checkSumAdjustment, set last
    t.extend_from_slice(&0x5F0F_3CF5u32.to_be_bytes()); // magicNumber
    be16(&mut t, &[0x000B, UNITS_PER_EM]); // flags, unitsPerEm
    t.extend_from_slice(&[0; 16]); // created, modified
    be16(&mut t, &[0, 0, ADVANCE, UNITS_PER_EM]); // xMin, yMin, xMax, yMax
    // macStyle, lowestRecPPEM, fontDirectionHint, indexToLocFormat (short),
    // glyphDataFormat.
    be16(&mut t, &[0, 8, 2, 0, 0]);
    t
}

fn hhea_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(36);
    t.extend_from_slice(&0x0001_0000u32.to_be_bytes());
    // ascender, descender, lineGap, advanceWidthMax, minLeftSideBearing,
    // minRightSideBearing, xMaxExtent, caretSlopeRise, caretSlopeRun,
    // caretOffset, four reserved, metricDataFormat, numberOfHMetrics.
    be16(
        &mut t,
        &[
            UNITS_PER_EM,
            0,
            0,
            ADVANCE,
            0,
            0,
            ADVANCE,
            1,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            2,
        ],
    );
    t
}

fn maxp_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(32);
    t.extend_from_slice(&0x0001_0000u32.to_be_bytes());
    // numGlyphs, maxPoints, maxContours, maxCompositePoints,
    // maxCompositeContours, maxZones, then eight zero limits.
    be16(&mut t, &[2, 4, 1, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0]);
    t
}

fn hmtx_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(8);
    be16(&mut t, &[ADVANCE, 0, ADVANCE, 0]);
    t
}

/// One rectangle contour, clockwise from the origin: (0,0), (0,em),
/// (advance,em), (advance,0), all on-curve, coordinates as 16-bit deltas.
fn rectangle_glyph() -> Vec<u8> {
    let mut g = Vec::with_capacity(36);
    // numberOfContours, xMin, yMin, xMax, yMax, endPtsOfContours[0],
    // instructionLength.
    be16(&mut g, &[1, 0, 0, ADVANCE, UNITS_PER_EM, 3, 0]);
    g.extend_from_slice(&[0x01; 4]);
    be16(&mut g, &[0, 0, ADVANCE, 0]);
    be16(&mut g, &[0, UNITS_PER_EM, 0, UNITS_PER_EM.wrapping_neg()]);
    g.resize(g.len().next_multiple_of(4), 0);
    g
}

fn glyf_table() -> Vec<u8> {
    let glyph = rectangle_glyph();
    let mut t = glyph.clone();
    t.extend_from_slice(&glyph);
    t
}

fn loca_table() -> Vec<u8> {
    let len = rectangle_glyph().len() as u16;
    let mut t = Vec::with_capacity(6);
    // Short offsets are stored divided by two.
    be16(&mut t, &[0, len / 2, len]);
    t
}

/// Format 4 subtable for Windows Unicode BMP that maps the space character
/// to glyph 1; the PDF selects glyphs through `/CIDToGIDMap`, not this table.
fn cmap_table() -> Vec<u8> {
    let mut sub = Vec::with_capacity(32);
    // format, length, language, segCountX2, searchRange, entrySelector,
    // rangeShift.
    be16(&mut sub, &[4, 32, 0, 4, 4, 1, 0]);
    be16(&mut sub, &[0x0020, 0xFFFF]); // endCode
    be16(&mut sub, &[0]); // reservedPad
    be16(&mut sub, &[0x0020, 0xFFFF]); // startCode
    be16(&mut sub, &[1u16.wrapping_sub(0x0020), 1]); // idDelta
    be16(&mut sub, &[0, 0]); // idRangeOffset
    let mut t = Vec::with_capacity(12 + sub.len());
    be16(&mut t, &[0, 1, 3, 1]); // version, numTables, platform, encoding
    t.extend_from_slice(&12u32.to_be_bytes());
    t.extend_from_slice(&sub);
    t
}

fn name_table() -> Vec<u8> {
    let family: Vec<u8> = "GlyphLess"
        .encode_utf16()
        .flat_map(u16::to_be_bytes)
        .collect();
    let mut t = Vec::with_capacity(18 + family.len());
    // format, count, stringOffset; one record: platform 3, encoding 1,
    // language en-US, nameID 1 (family), length, offset.
    be16(&mut t, &[0, 1, 18, 3, 1, 0x0409, 1, family.len() as u16, 0]);
    t.extend_from_slice(&family);
    t
}

fn post_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(32);
    t.extend_from_slice(&0x0003_0000u32.to_be_bytes()); // version 3: no names
    t.extend_from_slice(&[0; 28]); // italicAngle .. maxMemType1
    t
}

fn os2_table() -> Vec<u8> {
    let mut t = Vec::with_capacity(96);
    // version, xAvgCharWidth, usWeightClass, usWidthClass, fsType, then the
    // subscript, superscript and strikeout metrics, sFamilyClass.
    be16(
        &mut t,
        &[4, ADVANCE, 400, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
    );
    t.extend_from_slice(&[0; 10]); // panose
    t.extend_from_slice(&[0; 16]); // ulUnicodeRange1..4
    t.extend_from_slice(b"NONE"); // achVendID
    // fsSelection (regular), usFirstCharIndex, usLastCharIndex,
    // sTypoAscender, sTypoDescender, sTypoLineGap, usWinAscent, usWinDescent.
    be16(
        &mut t,
        &[0x0040, 0x0020, 0xFFFF, UNITS_PER_EM, 0, 0, UNITS_PER_EM, 0],
    );
    t.extend_from_slice(&[0; 8]); // ulCodePageRange1..2
    // sxHeight, sCapHeight, usDefaultChar, usBreakChar, usMaxContext.
    be16(&mut t, &[UNITS_PER_EM, UNITS_PER_EM, 0, 0x0020, 1]);
    t
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn glyphless_font_parses_and_is_small() {
        let font = glyphless_font();
        assert!(font.len() <= 1024, "font is {} bytes", font.len());
        let face = ttf_parser::Face::parse(font, 0).expect("font parses");
        assert_eq!(face.number_of_glyphs(), 2);
        assert_eq!(face.units_per_em(), UNITS_PER_EM);
        for id in [0, 1] {
            let gid = ttf_parser::GlyphId(id);
            assert_eq!(face.glyph_hor_advance(gid), Some(ADVANCE));
            let bbox = face.glyph_bounding_box(gid).expect("glyph has an outline");
            assert_eq!(
                (bbox.x_min, bbox.y_min, bbox.x_max, bbox.y_max),
                (0, 0, ADVANCE as i16, UNITS_PER_EM as i16)
            );
        }
        assert_eq!(face.glyph_index(' '), Some(ttf_parser::GlyphId(1)));
        // The whole-file checksum with the adjustment applied is the magic
        // value every TrueType file must sum to.
        assert_eq!(checksum(font), 0xB1B0_AFBA);
    }

    #[test]
    fn to_unicode_ranges_vary_only_the_last_byte() {
        let cmap = to_unicode_cmap();
        let ranges: Vec<&str> = cmap
            .lines()
            .filter(|l| l.len() == 20 && l.starts_with('<'))
            .collect();
        assert_eq!(ranges.len(), 256);
        assert_eq!(ranges[0], "<0000> <00FF> <0000>");
        assert_eq!(ranges[0x01], "<0100> <01FF> <0100>");
        assert_eq!(ranges[0xFF], "<FF00> <FFFF> <FF00>");
        let counts: Vec<&str> = cmap
            .lines()
            .filter(|l| l.ends_with("beginbfrange"))
            .collect();
        assert_eq!(
            counts,
            ["100 beginbfrange", "100 beginbfrange", "56 beginbfrange"]
        );
        assert!(cmap.starts_with("/CIDInit /ProcSet findresource begin\n12 dict begin\n"));
        assert!(
            cmap.ends_with("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        );
    }

    fn quad(x0: f32, y0: f32, x1: f32, y1: f32) -> DocumentQuad {
        DocumentQuad::from_corners(
            [(x0, y0), (x1, y0), (x1, y1), (x0, y1)].map(|(x, y)| DocumentPoint { x, y }),
        )
    }

    #[test]
    fn ops_place_each_word_and_space_on_its_box() {
        use super::super::recognized::RecognizedLine;
        let word = |text: &str, q: DocumentQuad, level: WordLevel| RecognizedWord {
            text: text.to_string(),
            quad: q,
            confidence: 0.9,
            level,
        };
        let page = RecognizedPage {
            recognizer_id: "printed-ppocr".into(),
            recognizer_version: "test".into(),
            width: 1000,
            height: 1000,
            lines: vec![RecognizedLine {
                words: vec![
                    word("ab", quad(100.0, 100.0, 300.0, 150.0), WordLevel::Ok),
                    word("x", quad(320.0, 100.0, 340.0, 150.0), WordLevel::Unreadable),
                    word("cd", quad(400.0, 100.0, 600.0, 150.0), WordLevel::Check),
                ],
                direction: TextDirection::Ltr,
                script: "latin".into(),
                line_confidence: 0.9,
                quad: quad(100.0, 100.0, 600.0, 150.0),
            }],
        };
        let ops = String::from_utf8(hybrid_ops(&page, 500.0, 0.5)).unwrap();
        // Box 100 pt wide, 25 pt high; two glyphs of 12.5 pt natural width.
        assert!(
            ops.contains("/FTL 25 Tf 400 Tz 1 0 0 1 50 425 Tm <00610062> Tj"),
            "{ops}"
        );
        // The space spans the 50 pt gap to the next written word.
        assert!(ops.contains("400 Tz <0020> Tj"), "{ops}");
        assert!(
            ops.contains("/FTL 25 Tf 400 Tz 1 0 0 1 200 425 Tm <00630064> Tj"),
            "{ops}"
        );
        assert!(!ops.contains("<0078>"), "{ops}");
        assert!(ops.starts_with("BT 3 Tr\n") && ops.ends_with("ET\n"));
    }

    /// Every character is 5 pt wide; codes are the characters themselves.
    struct FixedFont;

    impl TextFont for FixedFont {
        fn width(&self, text: &str) -> f32 {
            text.chars().count() as f32 * 5.0
        }
        fn codes(&self, text: &str) -> String {
            text.to_string()
        }
    }

    fn shown(pages: &[Vec<u8>]) -> Vec<Vec<String>> {
        pages
            .iter()
            .map(|p| {
                String::from_utf8_lossy(p)
                    .lines()
                    .filter_map(|l| {
                        l.split_once('<')
                            .map(|(_, r)| r.trim_end_matches("> Tj").to_string())
                    })
                    .collect()
            })
            .collect()
    }

    #[test]
    fn text_wraps_between_words_and_keeps_paragraph_order() {
        // 300 pt page: margins of 50 pt (a sixth of the width) leave a 200 pt
        // column, 40 characters.
        let paragraphs = vec![
            "Birinci   paragraf kısa.".to_string(),
            "   ".to_string(),
            "İkinci paragraf bir satıra sığmayacak kadar uzun yazılmıştır.".to_string(),
        ];
        let pages = text_mode_ops(&paragraphs, 300.0, 400.0, &FixedFont);
        assert_eq!(
            shown(&pages),
            vec![vec![
                "Birinci paragraf kısa.".to_string(),
                "İkinci paragraf bir satıra sığmayacak".to_string(),
                "kadar uzun yazılmıştır.".to_string(),
            ]]
        );
        let ops = String::from_utf8_lossy(&pages[0]);
        assert!(ops.starts_with("BT\n0 g 0 Tr\n/FTX 11 Tf\n"), "{ops}");
        // First baseline one font size below the top margin.
        assert!(ops.contains("1 0 0 1 50 339 Tm"), "{ops}");
    }

    #[test]
    fn long_words_break_and_overflow_starts_a_new_page() {
        let word = "a".repeat(50);
        let pages = text_mode_ops(&[word], 300.0, 400.0, &FixedFont);
        assert_eq!(shown(&pages), vec![vec!["a".repeat(40), "a".repeat(10)]]);
        // 400 pt page: one-line paragraphs 23.1 pt apart from 339 down to 50,
        // 13 a page.
        let many: Vec<String> = (0..25).map(|i| format!("satır{i}")).collect();
        let pages = text_mode_ops(&many, 300.0, 400.0, &FixedFont);
        assert_eq!(pages.len(), 2);
        let all: Vec<String> = shown(&pages).concat();
        assert_eq!(all, many);
        assert!(text_mode_ops(&["  ".to_string()], 300.0, 400.0, &FixedFont).is_empty());
    }
}
