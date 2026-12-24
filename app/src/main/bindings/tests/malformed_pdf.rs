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
        }
    }
}

/// Writes `objects` numbered from 1 with a cross-reference table; `xref_shift` moves every offset.
fn pdf(objects: &[String], xref_shift: usize) -> Vec<u8> {
    let mut out = String::from("%PDF-1.7\n%\u{e2}\u{e3}\u{cf}\u{d3}\n");
    // Offsets count bytes; every object body is ASCII, only the binary comment is not.
    let header_extra = out.len() - out.chars().count();
    let mut offsets = Vec::new();
    for (i, body) in objects.iter().enumerate() {
        offsets.push(out.len() - header_extra);
        write!(out, "{} 0 obj\n{body}\nendobj\n", i + 1).unwrap();
    }
    let xref = out.len() - header_extra;
    write!(out, "xref\n0 {}\n0000000000 65535 f \n", objects.len() + 1).unwrap();
    for offset in offsets {
        writeln!(out, "{:010} 00000 n ", offset + xref_shift).unwrap();
    }
    write!(
        out,
        "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{}\n%%EOF\n",
        objects.len() + 1,
        xref + xref_shift
    )
    .unwrap();
    // Latin-1 encoding of the header comment, as the Kotlin corpus writes it.
    out.chars().map(|c| c as u32 as u8).collect()
}

fn one_page(p: OnePage) -> Vec<u8> {
    let font_id = 5 + p.extra.len();
    let content = format!("BT /F1 24 Tf 72 700 Td ({PAGE_TEXT}) Tj ET");
    let annots = p
        .annots
        .map(|a| format!(" /Annots {a}"))
        .unwrap_or_default();
    let page = format!(
        "<< /Type /Page /Parent 2 0 R /MediaBox {} /Contents 4 0 R /Resources << /Font << /F1 {font_id} 0 R >> >>{annots} {} >>",
        p.media_box, p.extra_page_entry
    );
    let length = p
        .content_length
        .map(str::to_owned)
        .unwrap_or_else(|| content.len().to_string());
    let stream = format!("<< /Length {length} >>\nstream\n{content}\nendstream");
    let mut objects = vec![
        format!("<< /Type /Catalog /Pages 2 0 R {}>>", p.catalog_extra),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_owned(),
        page,
        stream,
    ];
    objects.extend(p.extra);
    objects.push("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_owned());
    pdf(&objects, p.xref_shift)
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
    ]
}

fn write_corpus() -> Vec<(&'static str, PathBuf)> {
    let dir = std::env::temp_dir().join(format!("okumahane-malformed-{}", std::process::id()));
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
