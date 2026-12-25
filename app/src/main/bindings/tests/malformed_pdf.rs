//! Damaged and hostile PDFs through the native book reader.
//!
//! The corpus matches `MalformedPdfCorpus` of the Android tests and is built here, so the
//! repository holds no PDF files. Every reader entry point must return, with a value or an
//! error, and never let a panic or a crash escape: a panic would abort the reader process.

#![cfg(feature = "pdf")]

use std::fmt::Write as _;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::path::PathBuf;

use bindings::book_extract::{book_metadata, book_outline, page_layouts};

const PAGE_TEXT: &str = "Bozuk dosya denemesi";
const LINK_URL: &str = "https://example.invalid/okumahane-link";
const EMBEDDED_NAME: &str = "okumahane-embedded-marker.txt";
const DEPTH: usize = 100_000;

struct OnePage<'a> {
    media_box: &'a str,
    extra_page_entry: String,
    annots: Option<&'a str>,
    content_length: Option<&'a str>,
    catalog_extra: &'a str,
    extra: Vec<String>,
    xref_shift: usize,
    content_prefix: &'a str,
    resources_extra: &'a str,
    content_stream: Option<Vec<u8>>,
    trailer_extra: String,
}

impl Default for OnePage<'_> {
    fn default() -> Self {
        OnePage {
            media_box: "[0 0 612 792]",
            extra_page_entry: String::new(),
            annots: None,
            content_length: None,
            catalog_extra: "",
            extra: Vec::new(),
            xref_shift: 0,
            content_prefix: "",
            resources_extra: "",
            content_stream: None,
            trailer_extra: String::new(),
        }
    }
}

/// Writes `objects` numbered from 1 with a cross-reference table; `xref_shift` moves every
/// offset and `trailer_extra` is added to the trailer dictionary. Bodies are raw bytes, so a
/// compressed stream keeps its binary content.
fn pdf_bytes(objects: &[Vec<u8>], xref_shift: usize, trailer_extra: &str) -> Vec<u8> {
    let mut out: Vec<u8> = b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n".to_vec();
    let mut offsets = Vec::new();
    for (i, body) in objects.iter().enumerate() {
        offsets.push(out.len());
        out.extend_from_slice(format!("{} 0 obj\n", i + 1).as_bytes());
        out.extend_from_slice(body);
        out.extend_from_slice(b"\nendobj\n");
    }
    let xref = out.len();
    let mut tail = format!("xref\n0 {}\n0000000000 65535 f \n", objects.len() + 1);
    for offset in offsets {
        writeln!(tail, "{:010} 00000 n ", offset + xref_shift).unwrap();
    }
    write!(
        tail,
        "trailer\n<< /Size {} /Root 1 0 R{trailer_extra} >>\nstartxref\n{}\n%%EOF\n",
        objects.len() + 1,
        xref + xref_shift
    )
    .unwrap();
    out.extend_from_slice(tail.as_bytes());
    out
}

/// [`pdf_bytes`] for text objects.
fn pdf(objects: &[String], xref_shift: usize) -> Vec<u8> {
    let bodies: Vec<Vec<u8>> = objects.iter().map(|o| o.as_bytes().to_vec()).collect();
    pdf_bytes(&bodies, xref_shift, "")
}

fn content() -> String {
    format!("BT /F1 24 Tf 72 700 Td ({PAGE_TEXT}) Tj ET")
}

fn one_page(p: OnePage) -> Vec<u8> {
    let font_id = 5 + p.extra.len();
    let content = format!("{}{}", p.content_prefix, content());
    let annots = p
        .annots
        .map(|a| format!(" /Annots {a}"))
        .unwrap_or_default();
    let page = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox {} /Contents 4 0 R /Resources << /Font << /F1 {font_id} 0 R >>{} >>{annots} {} >>",
        p.media_box, p.resources_extra, p.extra_page_entry
    );
    let length = p
        .content_length
        .map(str::to_owned)
        .unwrap_or_else(|| content.len().to_string());
    let stream = p.content_stream.unwrap_or_else(|| {
        format!("<< /Length {length} >>\nstream\n{content}\nendstream").into_bytes()
    });
    let mut objects = vec![
        format!("<< /Type /Catalog /Pages 2 0 R {}>>", p.catalog_extra).into_bytes(),
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec(),
        page.into_bytes(),
        stream,
    ];
    objects.extend(p.extra.into_iter().map(String::into_bytes));
    objects.push(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_vec());
    pdf_bytes(&objects, p.xref_shift, &p.trailer_extra)
}

const BOMB_BYTES: usize = 128 << 20;
const DAG_LEVELS: u32 = 24;

/// Writes bits least significant first, as DEFLATE packs them.
struct Bits {
    out: Vec<u8>,
    acc: u32,
    n: u32,
}

impl Bits {
    fn put(&mut self, value: u32, count: u32) {
        self.acc |= value << self.n;
        self.n += count;
        while self.n >= 8 {
            self.out.push(self.acc as u8);
            self.acc >>= 8;
            self.n -= 8;
        }
    }

    /// A Huffman code, which DEFLATE stores most significant bit first.
    fn code(&mut self, code: u32, len: u32) {
        self.put(code.reverse_bits() >> (32 - len), len);
    }

    /// A literal byte below 144 in the fixed Huffman table.
    fn literal(&mut self, byte: u8) {
        self.code(0x30 + u32::from(byte), 8);
    }
}

/// A zlib stream of one fixed-Huffman block: [`BOMB_BYTES`] spaces as repeated 258-byte matches,
/// then `tail`. It inflates about a thousand times; no compression crate is needed.
fn zlib_bomb(tail: &[u8]) -> Vec<u8> {
    let matches = (BOMB_BYTES - 1) / 258;
    let mut bits = Bits {
        out: vec![0x78, 0x01],
        acc: 0,
        n: 0,
    };
    bits.put(1, 1); // final block
    bits.put(1, 2); // fixed Huffman codes
    bits.literal(b' ');
    for _ in 0..matches {
        bits.code(0xC5, 8); // length 258 (symbol 285)
        bits.code(0, 5); // distance 1
    }
    for &byte in tail {
        bits.literal(byte);
    }
    bits.code(0, 7); // end of block
    bits.put(0, 7); // pad to a byte boundary
    let mut out = bits.out;
    let (mut a, mut b) = (1u32, 0u32);
    let spaces = 1 + matches * 258;
    for _ in 0..spaces {
        a = (a + u32::from(b' ')) % 65521;
        b = (b + a) % 65521;
    }
    for &byte in tail {
        a = (a + u32::from(byte)) % 65521;
        b = (b + a) % 65521;
    }
    out.extend_from_slice(&((b << 16) | a).to_be_bytes());
    out
}

fn flate_bomb() -> Vec<u8> {
    let data = zlib_bomb(content().as_bytes());
    let mut stream = format!(
        "<< /Length {} /Filter /FlateDecode >>\nstream\n",
        data.len()
    )
    .into_bytes();
    stream.extend_from_slice(&data);
    stream.extend_from_slice(b"\nendstream");
    stream
}

/// A page tree of [`DAG_LEVELS`] levels in which every node lists the same child twice.
fn page_tree_dag() -> Vec<u8> {
    let first_node = 2;
    let page_id = first_node + DAG_LEVELS;
    let mut objects = vec![format!("<< /Type /Catalog /Pages {first_node} 0 R >>")];
    for level in 0..DAG_LEVELS {
        let child = if level == DAG_LEVELS - 1 {
            page_id
        } else {
            first_node + level + 1
        };
        objects.push(format!(
            "<< /Type /Pages /Kids [{child} 0 R {child} 0 R] /Count {} >>",
            1u64 << (DAG_LEVELS - level)
        ));
    }
    objects.push(format!(
        "<< /Type /Page /Parent {} 0 R /MediaBox [0 0 612 792] /Contents {} 0 R /Resources << /Font << /F1 {} 0 R >> >> >>",
        page_id - 1,
        page_id + 1,
        page_id + 2
    ));
    let content = content();
    objects.push(format!(
        "<< /Length {} >>\nstream\n{content}\nendstream",
        content.len()
    ));
    objects.push("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_owned());
    pdf(&objects, 0)
}

fn link_annotation() -> String {
    format!(
        "<< /Type /Annot /Subtype /Link /Rect [0 0 612 792] /Border [0 0 0] /A << /S /URI /URI ({LINK_URL}) >> >>"
    )
}

fn active() -> Vec<u8> {
    let js = format!(
        "<< /S /JavaScript /JS (app.launchURL\\(\"{LINK_URL}\", true\\); this.exportDataObject\\({{cName: \"{EMBEDDED_NAME}\", nLaunch: 2}}\\);) >>"
    );
    let launch = format!(
        "<< /Type /Annot /Subtype /Link /Rect [0 0 612 792] /A << /S /Launch /F ({EMBEDDED_NAME}) /NewWindow true >> >>"
    );
    let embedded =
        "<< /Type /EmbeddedFile /Length 11 >>\nstream\nhello world\nendstream".to_owned();
    let file_spec = format!(
        "<< /Type /Filespec /F ({EMBEDDED_NAME}) /UF ({EMBEDDED_NAME}) /EF << /F 7 0 R >> >>"
    );
    let catalog = format!(
        "/OpenAction 5 0 R /AA << /WC 5 0 R >> /Names << /EmbeddedFiles << /Names [({EMBEDDED_NAME}) 8 0 R] >> /JavaScript << /Names [(run) 5 0 R] >> >> "
    );
    one_page(OnePage {
        annots: Some("[6 0 R]"),
        catalog_extra: &catalog,
        extra: vec![js, launch, embedded, file_spec],
        ..Default::default()
    })
}

fn corpus() -> Vec<(&'static str, Vec<u8>)> {
    let valid = one_page(OnePage::default());
    vec![
        ("truncated", valid[..valid.len() / 2].to_vec()),
        (
            "broken-xref",
            one_page(OnePage {
                xref_shift: 7,
                ..Default::default()
            }),
        ),
        (
            "cyclic-pages",
            pdf(
                &[
                    "<< /Type /Catalog /Pages 2 0 R >>".to_owned(),
                    "<< /Type /Pages /Kids [2 0 R 3 0 R] /Count 2 >>".to_owned(),
                    "<< /Type /Pages /Parent 2 0 R /Kids [2 0 R 3 0 R] /Count 2 >>".to_owned(),
                ],
                0,
            ),
        ),
        (
            "huge-media-box",
            one_page(OnePage {
                media_box: "[0 0 200000 200000]",
                ..Default::default()
            }),
        ),
        (
            "zero-pages",
            pdf(
                &[
                    "<< /Type /Catalog /Pages 2 0 R >>".to_owned(),
                    "<< /Type /Pages /Kids [] /Count 0 >>".to_owned(),
                ],
                0,
            ),
        ),
        (
            "deep-nesting",
            one_page(OnePage {
                extra_page_entry: format!("/Deep {}{}", "[".repeat(DEPTH), "]".repeat(DEPTH)),
                ..Default::default()
            }),
        ),
        (
            "huge-stream",
            one_page(OnePage {
                content_length: Some("99999999999"),
                ..Default::default()
            }),
        ),
        ("active-content", active()),
        (
            "external-link",
            one_page(OnePage {
                annots: Some("[5 0 R]"),
                extra: vec![link_annotation()],
                ..Default::default()
            }),
        ),
        (
            "flate-bomb",
            one_page(OnePage {
                content_stream: Some(flate_bomb()),
                ..Default::default()
            }),
        ),
        (
            "huge-image",
            one_page(OnePage {
                content_prefix: "q 612 0 0 792 0 0 cm /Im1 Do Q ",
                resources_extra: " /XObject << /Im1 5 0 R >>",
                extra: vec![
                    "<< /Type /XObject /Subtype /Image /Width 100000 /Height 100000 /ColorSpace /DeviceGray /BitsPerComponent 8 /Length 4 >>\nstream\n\0\0\0\0\nendstream".to_owned(),
                ],
                ..Default::default()
            }),
        ),
        (
            "encrypted",
            one_page(OnePage {
                extra: vec![format!(
                    "<< /Filter /Standard /V 1 /R 2 /O <{}> /U <{}> /P -44 >>",
                    "ab".repeat(32),
                    "cd".repeat(32)
                )],
                trailer_extra: format!(
                    " /Encrypt 5 0 R /ID [<{0}> <{0}>]",
                    "01".repeat(16)
                ),
                ..Default::default()
            }),
        ),
        ("page-tree-dag", page_tree_dag()),
        (
            "extreme-aspect",
            one_page(OnePage {
                media_box: "[0 0 3 14400]",
                ..Default::default()
            }),
        ),
    ]
}

fn write_corpus() -> Vec<(&'static str, PathBuf)> {
    // Tests run in parallel; each gets its own directory so none reads a file another is writing.
    static CALLS: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
    let call = CALLS.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let dir =
        std::env::temp_dir().join(format!("okumahane-malformed-{}-{call}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    corpus()
        .into_iter()
        .map(|(name, bytes)| {
            let path = dir.join(format!("{name}.pdf"));
            std::fs::write(&path, bytes).unwrap();
            (name, path)
        })
        .collect()
}

#[test]
fn every_reader_entry_point_returns_for_every_corpus_file() {
    for (name, path) in write_corpus() {
        let p = path.to_string_lossy().into_owned();
        let layouts = catch_unwind(AssertUnwindSafe(|| page_layouts(p.clone(), vec![0, 1])));
        assert!(layouts.is_ok(), "{name}: page_layouts panicked");
        let outline = catch_unwind(AssertUnwindSafe(|| book_outline(p.clone())));
        assert!(outline.is_ok(), "{name}: book_outline panicked");
        let metadata = catch_unwind(AssertUnwindSafe(|| book_metadata(p.clone())));
        assert!(metadata.is_ok(), "{name}: book_metadata panicked");
    }
}

#[test]
fn an_encrypted_book_needs_a_password() {
    let files = write_corpus();
    let (_, path) = files.iter().find(|(n, _)| *n == "encrypted").unwrap();
    let result = page_layouts(path.to_string_lossy().into_owned(), vec![0]);
    assert!(
        matches!(
            result,
            Err(bindings::book_extract::BookExtractError::NeedsPassword)
        ),
        "encrypted: {:?}",
        result.err()
    );
}

#[test]
fn damage_that_cannot_be_repaired_is_an_error() {
    let files = write_corpus();
    for name in ["zero-pages", "cyclic-pages"] {
        let (_, path) = files.iter().find(|(n, _)| *n == name).unwrap();
        let result = page_layouts(path.to_string_lossy().into_owned(), vec![0]);
        assert!(result.is_err(), "{name}: page 0 must not be read");
    }
}

#[test]
fn readable_pages_keep_their_text() {
    let files = write_corpus();
    for name in [
        "broken-xref",
        "huge-media-box",
        "external-link",
        "active-content",
        "flate-bomb",
    ] {
        let (_, path) = files.iter().find(|(n, _)| *n == name).unwrap();
        let pages = page_layouts(path.to_string_lossy().into_owned(), vec![0])
            .unwrap_or_else(|e| panic!("{name}: {e}"));
        let text: String = pages[0]
            .blocks
            .iter()
            .flat_map(|b| b.lines.iter().map(|l| l.text.as_str()))
            .collect();
        assert!(text.contains("Bozuk"), "{name}: page text lost: {text:?}");
    }
}

/// A panic inside the reader becomes an error value instead of crossing the FFI boundary.
#[test]
fn a_panic_inside_the_reader_is_an_error() {
    let result = bindings::book_extract::guarded(
        "test",
        || -> Result<(), bindings::book_extract::BookExtractError> {
            panic!("simulated reader panic")
        },
    );
    assert!(matches!(
        result,
        Err(bindings::book_extract::BookExtractError::Open { .. })
    ));
}
