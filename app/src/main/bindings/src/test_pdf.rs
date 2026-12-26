//! Minimal synthetic PDF writer for host tests.
//!
//! Produces small, valid PDF files with Helvetica text (Turkish letters
//! mapped through a `/Differences` encoding) and optional uncompressed
//! grayscale images, so extraction tests never depend on real books.

use std::fmt::Write as _;
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};

pub(crate) struct TestPage {
    /// MediaBox `[x0, y0, x1, y1]` in PDF points.
    pub media: [f32; 4],
    /// Optional CropBox `[x0, y0, x1, y1]` in PDF points.
    pub crop: Option<[f32; 4]>,
    /// Value of `/Rotate`; 0 omits the key.
    pub rotate: i32,
    /// `(x, y, font size, text)`; `x`/`y` are the baseline origin in PDF
    /// user space (bottom-left origin).
    pub texts: Vec<(f32, f32, f32, &'static str)>,
    /// `(pixel width, pixel height, placement [x0, y0, x1, y1] in points)`.
    pub image: Option<(u32, u32, [f32; 4])>,
}

impl TestPage {
    pub fn a4() -> Self {
        Self {
            media: [0.0, 0.0, 595.0, 842.0],
            crop: None,
            rotate: 0,
            texts: Vec::new(),
            image: None,
        }
    }
}

/// Glyph names placed at codes 128.. so the Turkish letters below render
/// with the standard Helvetica font and extract back to their Unicode form.
/// The font uses WinAnsiEncoding as its base so that ASCII bytes such as
/// `'` map to their ASCII glyphs rather than StandardEncoding's curly quotes.
const TURKISH_CODES: [(char, u8); 10] = [
    ('ş', 128),
    ('Ş', 129),
    ('ğ', 130),
    ('Ğ', 131),
    ('ı', 132),
    ('İ', 133),
    ('ç', 134),
    ('Ç', 135),
    ('ö', 136),
    ('ü', 137),
];

fn encode_text(text: &str) -> String {
    let mut hex = String::with_capacity(text.len() * 2);
    for ch in text.chars() {
        let code = if ch.is_ascii() && !ch.is_ascii_control() {
            ch as u8
        } else {
            TURKISH_CODES
                .iter()
                .find(|(c, _)| *c == ch)
                .map(|(_, code)| *code)
                .unwrap_or_else(|| panic!("test PDF writer cannot encode {ch:?}"))
        };
        write!(hex, "{code:02X}").unwrap();
    }
    hex
}

/// Emits the outline root `root` and one item object per `outline` entry,
/// linked through `/Parent`, `/First`/`/Last` and `/Prev`/`/Next`. Runs in
/// time linear in the outline, so tests can write very deep or very long ones.
fn write_outline(
    w: &mut Writer,
    root: usize,
    items: &[usize],
    outline: &[(&str, u32, u32)],
    page_nums: &[(usize, usize, Option<usize>)],
) {
    // Parent of each entry as an index into `outline`; `None` is the root.
    // `open[d]` is the latest entry at depth `d`, the parent of a next entry at `d + 1`.
    let mut parents: Vec<Option<usize>> = Vec::with_capacity(outline.len());
    let mut open: Vec<usize> = Vec::new();
    for (i, &(_, _, depth)) in outline.iter().enumerate() {
        let depth = depth as usize;
        assert!(
            depth <= open.len(),
            "outline entry {i} at depth {depth} has no parent"
        );
        parents.push(depth.checked_sub(1).map(|d| open[d]));
        open.truncate(depth);
        open.push(i);
    }
    let mut top: Vec<usize> = Vec::new();
    let mut kids: Vec<Vec<usize>> = vec![Vec::new(); outline.len()];
    for (i, parent) in parents.iter().enumerate() {
        match parent {
            Some(p) => kids[*p].push(i),
            None => top.push(i),
        }
    }
    // Subtree sizes, children before parents: entries come in pre-order.
    let mut descendants = vec![0usize; outline.len()];
    for i in (0..outline.len()).rev() {
        if let Some(p) = parents[i] {
            descendants[p] += descendants[i] + 1;
        }
    }
    let siblings_of = |i: usize| -> &Vec<usize> {
        match parents[i] {
            Some(p) => &kids[p],
            None => &top,
        }
    };

    w.object(
        root,
        format!(
            "<< /Type /Outlines /First {} 0 R /Last {} 0 R /Count {} >>",
            items[top[0]],
            items[*top.last().unwrap()],
            outline.len()
        )
        .as_bytes(),
    );
    for (i, &(title, page, _)) in outline.iter().enumerate() {
        let parent_obj = parents[i].map_or(root, |p| items[p]);
        let target = match page_nums.get(page as usize) {
            Some((page_obj, _, _)) => format!("{page_obj} 0 R"),
            None => page.to_string(),
        };
        let mut dict = format!(
            "<< /Title <{}> /Parent {parent_obj} 0 R /Dest [{target} /XYZ null null null]",
            utf16_hex(title)
        );
        let siblings = siblings_of(i);
        // Siblings are in pre-order, so a binary search finds `i` among them.
        let at = siblings.binary_search(&i).unwrap();
        if at > 0 {
            write!(dict, " /Prev {} 0 R", items[siblings[at - 1]]).unwrap();
        }
        if let Some(&next) = siblings.get(at + 1) {
            write!(dict, " /Next {} 0 R", items[next]).unwrap();
        }
        if let (Some(&first), Some(&last)) = (kids[i].first(), kids[i].last()) {
            write!(
                dict,
                " /First {} 0 R /Last {} 0 R /Count {}",
                items[first], items[last], descendants[i]
            )
            .unwrap();
        }
        dict.push_str(" >>");
        w.object(items[i], dict.as_bytes());
    }
}

fn rect(r: [f32; 4]) -> String {
    format!("[{} {} {} {}]", r[0], r[1], r[2], r[3])
}

struct Writer {
    out: Vec<u8>,
    offsets: Vec<usize>,
}

impl Writer {
    /// Reserves the next object number; objects must be emitted in this order.
    fn reserve(&mut self) -> usize {
        self.offsets.push(0);
        self.offsets.len()
    }

    fn object(&mut self, num: usize, body: &[u8]) {
        self.offsets[num - 1] = self.out.len();
        self.out
            .extend_from_slice(format!("{num} 0 obj\n").as_bytes());
        self.out.extend_from_slice(body);
        self.out.extend_from_slice(b"\nendobj\n");
    }

    fn stream(&mut self, num: usize, dict: &str, data: &[u8]) {
        let mut body = format!("<< {dict} /Length {} >>\nstream\n", data.len()).into_bytes();
        body.extend_from_slice(data);
        body.extend_from_slice(b"\nendstream");
        self.object(num, &body);
    }
}

/// Writes `pages` to a uniquely named file under the system temp directory
/// and returns its path. The caller owns the file.
pub(crate) fn write_test_pdf(pages: &[TestPage]) -> PathBuf {
    write_pdf(pages, &[])
}

/// Like [`write_test_pdf`], with a document outline. `outline` lists
/// `(title, page index, depth)` in reading (pre-)order; an entry's parent is
/// the nearest earlier entry one level shallower. Titles are written as
/// UTF-16BE so any Unicode title round-trips. An entry whose page index is
/// not a page of the file names that page by number instead of by object;
/// MuPDF then cannot load the outline at all.
pub(crate) fn write_test_pdf_with_outline(
    pages: &[TestPage],
    outline: &[(&str, u32, u32)],
) -> PathBuf {
    write_pdf(pages, outline)
}

/// Writes one A4 page that draws each of `lines` (ASCII capitals)
/// in a font whose `/Differences` names glyphs no Unicode table knows and that
/// has no `/ToUnicode` map, as a PDF with a broken font map does: every capital
/// is a distinct glyph that extracts to no character. The caller owns the file.
pub(crate) fn write_unmapped_glyph_pdf(lines: &[&str]) -> PathBuf {
    let mut w = Writer {
        out: b"%PDF-1.4\n%\xE2\xE3\xCF\xD3\n".to_vec(),
        offsets: Vec::new(),
    };
    let catalog = w.reserve();
    let pages_obj = w.reserve();
    let font = w.reserve();
    let page = w.reserve();
    let content = w.reserve();
    w.object(
        catalog,
        format!("<< /Type /Catalog /Pages {pages_obj} 0 R >>").as_bytes(),
    );
    w.object(
        pages_obj,
        format!("<< /Type /Pages /Kids [{page} 0 R] /Count 1 >>").as_bytes(),
    );
    let names: String = (b'A'..=b'Z')
        .map(|c| format!(" /zq{}", (c - b'A') as u32 + 1))
        .collect();
    w.object(
        font,
        format!(
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica \
             /Encoding << /Type /Encoding /Differences [65{names}] >> >>"
        )
        .as_bytes(),
    );
    w.object(
        page,
        format!(
            "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox [0 0 595 842] \
             /Resources << /Font << /F1 {font} 0 R >> >> /Contents {content} 0 R >>"
        )
        .as_bytes(),
    );
    let mut text = String::new();
    for (i, line) in lines.iter().enumerate() {
        assert!(
            line.bytes().all(|b| b.is_ascii_uppercase()),
            "unmapped glyph lines hold only capitals: {line:?}"
        );
        writeln!(
            text,
            "BT /F1 18 Tf 72 {} Td ({line}) Tj ET",
            700 - 30 * i as i32
        )
        .unwrap();
    }
    w.stream(content, "", text.as_bytes());
    finish(w, catalog)
}

fn utf16_hex(text: &str) -> String {
    let mut hex = String::from("FEFF");
    for unit in text.encode_utf16() {
        write!(hex, "{unit:04X}").unwrap();
    }
    hex
}

fn write_pdf(pages: &[TestPage], outline: &[(&str, u32, u32)]) -> PathBuf {
    let mut w = Writer {
        out: b"%PDF-1.4\n%\xE2\xE3\xCF\xD3\n".to_vec(),
        offsets: Vec::new(),
    };
    let catalog = w.reserve();
    let pages_obj = w.reserve();
    let font = w.reserve();
    let page_nums: Vec<(usize, usize, Option<usize>)> = pages
        .iter()
        .map(|p| {
            let page = w.reserve();
            let content = w.reserve();
            let image = p.image.map(|_| w.reserve());
            (page, content, image)
        })
        .collect();
    let outline_root = (!outline.is_empty()).then(|| w.reserve());
    let items: Vec<usize> = outline.iter().map(|_| w.reserve()).collect();

    match outline_root {
        Some(root) => w.object(
            catalog,
            format!("<< /Type /Catalog /Pages {pages_obj} 0 R /Outlines {root} 0 R >>").as_bytes(),
        ),
        None => w.object(
            catalog,
            format!("<< /Type /Catalog /Pages {pages_obj} 0 R >>").as_bytes(),
        ),
    }
    if let Some(root) = outline_root {
        write_outline(&mut w, root, &items, outline, &page_nums);
    }
    let kids: Vec<String> = page_nums
        .iter()
        .map(|(p, _, _)| format!("{p} 0 R"))
        .collect();
    w.object(
        pages_obj,
        format!(
            "<< /Type /Pages /Kids [{}] /Count {} >>",
            kids.join(" "),
            pages.len()
        )
        .as_bytes(),
    );
    w.object(
        font,
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica \
          /Encoding << /BaseEncoding /WinAnsiEncoding /Differences [128 /scedilla /Scedilla /gbreve /Gbreve \
          /dotlessi /Idotaccent /ccedilla /Ccedilla /odieresis /udieresis] >> >>",
    );

    for (page, (page_num, content_num, image_num)) in pages.iter().zip(&page_nums) {
        let mut dict = format!(
            "<< /Type /Page /Parent {pages_obj} 0 R /MediaBox {} \
             /Resources << /Font << /F1 {font} 0 R >>",
            rect(page.media)
        );
        if let Some(image_num) = image_num {
            write!(dict, " /XObject << /Im1 {image_num} 0 R >>").unwrap();
        }
        dict.push_str(" >>");
        if let Some(crop) = page.crop {
            write!(dict, " /CropBox {}", rect(crop)).unwrap();
        }
        if page.rotate != 0 {
            write!(dict, " /Rotate {}", page.rotate).unwrap();
        }
        write!(dict, " /Contents {content_num} 0 R >>").unwrap();
        w.object(*page_num, dict.as_bytes());

        let mut content = String::new();
        if let Some((_, _, [x0, y0, x1, y1])) = page.image {
            writeln!(
                content,
                "q {} 0 0 {} {x0} {y0} cm /Im1 Do Q",
                x1 - x0,
                y1 - y0
            )
            .unwrap();
        }
        for (x, y, size, text) in &page.texts {
            writeln!(
                content,
                "BT /F1 {size} Tf {x} {y} Td <{}> Tj ET",
                encode_text(text)
            )
            .unwrap();
        }
        w.stream(*content_num, "", content.as_bytes());

        if let (Some(image_num), Some((px_w, px_h, _))) = (image_num, page.image) {
            let pixels: Vec<u8> = (0..px_w as usize * px_h as usize)
                .map(|i| (i % 251) as u8)
                .collect();
            w.stream(
                *image_num,
                &format!(
                    "/Type /XObject /Subtype /Image /Width {px_w} /Height {px_h} \
                     /ColorSpace /DeviceGray /BitsPerComponent 8"
                ),
                &pixels,
            );
        }
    }

    finish(w, catalog)
}

/// Appends the cross-reference table and trailer, and writes the file under a
/// unique name in the system temp directory.
fn finish(mut w: Writer, catalog: usize) -> PathBuf {
    let xref_offset = w.out.len();
    let mut xref = format!("xref\n0 {}\n0000000000 65535 f \n", w.offsets.len() + 1);
    for offset in &w.offsets {
        writeln!(xref, "{offset:010} 00000 n ").unwrap();
    }
    write!(
        xref,
        "trailer\n<< /Size {} /Root {catalog} 0 R >>\nstartxref\n{xref_offset}\n%%EOF\n",
        w.offsets.len() + 1
    )
    .unwrap();
    w.out.extend_from_slice(xref.as_bytes());

    static COUNTER: AtomicUsize = AtomicUsize::new(0);
    let path = std::env::temp_dir().join(format!(
        "bindings-test-{}-{}.pdf",
        std::process::id(),
        COUNTER.fetch_add(1, Ordering::Relaxed)
    ));
    std::fs::write(&path, &w.out).expect("write test PDF");
    path
}
