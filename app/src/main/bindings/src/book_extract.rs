//! Per-page text layout of a PDF for the book reader.
//!
//! Every coordinate is in PDF points with a top-left origin relative to the
//! visible page (the page bounds after CropBox and `/Rotate` are applied), so
//! the reader can map text positions onto a rendered page bitmap directly.

use std::collections::HashSet;
use std::panic::{AssertUnwindSafe, catch_unwind};

use mupdf::outline::Outline;
use mupdf::pdf::{PdfDocument, PdfObject};
use mupdf::text_page::{TextBlockType, TextCharFlags, TextLine, TextPageFlags};
use mupdf::{Document, MetadataName, Page, Rect};

/// Most levels a PDF outline may nest before it is left out. MuPDF loads the
/// outline with one native stack frame per level, which a hostile file nested
/// thousands of levels deep would overflow; no real book comes near this.
const OUTLINE_MAX_NESTING: usize = 32;
/// Most outline items a PDF may hold before its outline is left out. MuPDF
/// keeps every item in memory, so a file with millions of them must not reach it.
const OUTLINE_MAX_NODES: usize = 20_000;
/// Entries at this depth or deeper are not returned; the reader shows at most
/// four levels.
const OUTLINE_MAX_DEPTH: u32 = 16;
/// Most entries returned, twice what the reader's contents list shows.
const OUTLINE_MAX_ENTRIES: usize = 2_000;
/// Longest title returned, in characters.
const OUTLINE_MAX_TITLE_CHARS: usize = 512;

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LayoutLine {
    pub text: String,
    pub x0: f32,
    pub y0: f32,
    pub x1: f32,
    pub y1: f32,
    /// Median glyph size of the line, in points.
    pub font_size: f32,
    /// Median glyph baseline, in points from the top of the page.
    pub baseline: f32,
    /// Left edge of each character of `text`; one entry per `char`.
    pub char_x0: Vec<f32>,
    /// Right edge of each character of `text`; one entry per `char`.
    pub char_x1: Vec<f32>,
    /// Glyph size of each character of `text`, in points; one entry per `char`.
    /// A raised reference mark ("word²") is smaller than the line's `font_size`.
    pub char_size: Vec<f32>,
    /// Baseline of each character of `text`, in points from the top of the page;
    /// one entry per `char`. A raised mark sits above the line's `baseline`.
    pub char_baseline: Vec<f32>,
    /// Distinct source glyph ids (character codes or CIDs), in ascending order,
    /// of the glyphs on this line that the font maps to no character; each is
    /// written as U+FFFD in `text`. Lost letters are many different glyphs,
    /// while an ornament frame repeats one or two, which U+FFFD alone cannot show.
    pub unmapped_glyphs: Vec<u32>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct LayoutBlock {
    pub lines: Vec<LayoutLine>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PageLayout {
    pub page_index: u32,
    pub width_pt: f32,
    pub height_pt: f32,
    /// Share of the page area covered by images, in `[0, 1]`.
    pub image_coverage: f32,
    /// Pixels per point of the largest image on the page; 0 without images.
    pub image_px_per_pt: f32,
    pub blocks: Vec<LayoutBlock>,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum BookExtractError {
    #[error("{reason}")]
    Open { reason: String },
    #[error("password required")]
    NeedsPassword,
    #[error("page {index}: {reason}")]
    Page { index: u32, reason: String },
}

/// Returns the layout of each page in `indices`, in the same order.
///
/// The document is opened and closed within this call because
/// `mupdf::Document` cannot be shared across threads.
#[uniffi::export]
pub fn page_layouts(path: String, indices: Vec<u32>) -> Result<Vec<PageLayout>, BookExtractError> {
    guarded("page layouts", || page_layouts_unguarded(path, indices))
}

/// Runs `read` and turns a panic inside it into [`BookExtractError::Open`].
///
/// MuPDF reports damaged files as errors, but a malformed document can still make a Rust-side
/// wrapper panic; the panic must end as an unreadable file, never cross into the app.
pub fn guarded<T>(
    what: &str,
    read: impl FnOnce() -> Result<T, BookExtractError>,
) -> Result<T, BookExtractError> {
    catch_unwind(AssertUnwindSafe(read)).unwrap_or_else(|_| {
        Err(BookExtractError::Open {
            reason: format!("{what}: the document could not be read"),
        })
    })
}

fn page_layouts_unguarded(
    path: String,
    indices: Vec<u32>,
) -> Result<Vec<PageLayout>, BookExtractError> {
    let open_error = |e: mupdf::Error| BookExtractError::Open {
        reason: e.to_string(),
    };
    let doc = Document::open(path.as_str()).map_err(open_error)?;
    if doc.needs_password().map_err(open_error)? {
        return Err(BookExtractError::NeedsPassword);
    }
    let page_count = doc.page_count().map_err(open_error)?;
    indices
        .into_iter()
        .map(|index| {
            let page_error = |reason: String| BookExtractError::Page { index, reason };
            let page_no = i32::try_from(index)
                .ok()
                .filter(|&n| n < page_count)
                .ok_or_else(|| page_error(format!("out of range, page count is {page_count}")))?;
            let page = doc
                .load_page(page_no)
                .map_err(|e| page_error(e.to_string()))?;
            page_layout(&page, index).map_err(|e| page_error(e.to_string()))
        })
        .collect()
}

/// One table-of-contents entry that points at a page of the document.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct OutlineEntry {
    pub title: String,
    /// 0-based page the entry opens.
    pub page_index: u32,
    /// Nesting level; top-level entries are 0.
    pub depth: u32,
}

/// Returns the document outline flattened in reading (pre-)order.
///
/// Entries without an internal destination (no target, or an external link)
/// and entries pointing outside the document are left out; their children
/// keep their own depth. A document whose outline cannot be walked yields
/// no entries: `mupdf` panics on some malformed links, and a missing table
/// of contents must never stop the book from opening. A PDF outline nested
/// deeper than [`OUTLINE_MAX_NESTING`] or holding more than
/// [`OUTLINE_MAX_NODES`] items yields no entries either, so it never reaches
/// MuPDF's recursive loader. At most [`OUTLINE_MAX_ENTRIES`] entries less than
/// [`OUTLINE_MAX_DEPTH`] deep are returned, titles cut to
/// [`OUTLINE_MAX_TITLE_CHARS`] characters.
#[uniffi::export]
pub fn book_outline(path: String) -> Result<Vec<OutlineEntry>, BookExtractError> {
    guarded("outline", || book_outline_unguarded(path))
}

fn book_outline_unguarded(path: String) -> Result<Vec<OutlineEntry>, BookExtractError> {
    let open_error = |e: mupdf::Error| BookExtractError::Open {
        reason: e.to_string(),
    };
    let doc = Document::open(path.as_str()).map_err(open_error)?;
    if doc.needs_password().map_err(open_error)? {
        return Err(BookExtractError::NeedsPassword);
    }
    let page_count = u32::try_from(doc.page_count().map_err(open_error)?).unwrap_or(0);
    if doc.is_pdf() {
        let pdf = PdfDocument::try_from(doc).map_err(open_error)?;
        if !matches!(pdf_outline_within_limits(&pdf), Ok(true)) {
            return Ok(Vec::new());
        }
        return outline_entries(&pdf, page_count);
    }
    // Not reached in the app: mupdf is built without its EPUB/HTML handlers and import takes only
    // PDF files. Other formats would keep MuPDF's own nesting limits.
    outline_entries(&doc, page_count)
}

fn outline_entries(doc: &Document, page_count: u32) -> Result<Vec<OutlineEntry>, BookExtractError> {
    let outlines = match catch_unwind(AssertUnwindSafe(|| doc.outlines())) {
        Ok(Ok(outlines)) => outlines,
        Ok(Err(_)) | Err(_) => return Ok(Vec::new()),
    };
    let mut entries = Vec::new();
    flatten_outline(&outlines, 0, page_count, &mut entries);
    Ok(entries)
}

/// Title and author from the document information dictionary; `None` when absent or blank.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct BookMetadata {
    pub title: Option<String>,
    pub author: Option<String>,
}

/// Reads the document title and author. A value MuPDF cannot read is treated as absent: the
/// metadata only names the book and must never stop an import.
#[uniffi::export]
pub fn book_metadata(path: String) -> Result<BookMetadata, BookExtractError> {
    guarded("metadata", || book_metadata_unguarded(path))
}

fn book_metadata_unguarded(path: String) -> Result<BookMetadata, BookExtractError> {
    let open_error = |e: mupdf::Error| BookExtractError::Open {
        reason: e.to_string(),
    };
    let doc = Document::open(path.as_str()).map_err(open_error)?;
    if doc.needs_password().map_err(open_error)? {
        return Err(BookExtractError::NeedsPassword);
    }
    let read = |name: MetadataName| {
        doc.metadata(name)
            .ok()
            .map(|value| value.trim().to_owned())
            .filter(|value| !value.is_empty())
    };
    Ok(BookMetadata {
        title: read(MetadataName::Title),
        author: read(MetadataName::Author),
    })
}

/// True when the outline of `pdf` nests at most [`OUTLINE_MAX_NESTING`] levels
/// and holds at most [`OUTLINE_MAX_NODES`] items. Walks `/First` and `/Next`
/// with an explicit stack, as MuPDF does, and visits each object once, so a
/// cyclic outline ends.
fn pdf_outline_within_limits(pdf: &PdfDocument) -> Result<bool, mupdf::Error> {
    let Some(root) = pdf.catalog()?.get_dict("Outlines")? else {
        return Ok(true);
    };
    let mut stack: Vec<(PdfObject, usize)> = Vec::new();
    if let Some(first) = root.get_dict("First")? {
        stack.push((first, 1));
    }
    let mut seen = HashSet::new();
    let mut nodes = 0usize;
    while let Some((item, level)) = stack.pop() {
        if item.is_indirect()? && !seen.insert(item.as_indirect()?) {
            continue;
        }
        nodes += 1;
        if level > OUTLINE_MAX_NESTING || nodes > OUTLINE_MAX_NODES {
            return Ok(false);
        }
        if let Some(next) = item.get_dict("Next")? {
            stack.push((next, level));
        }
        if let Some(first) = item.get_dict("First")? {
            stack.push((first, level + 1));
        }
    }
    Ok(true)
}

/// Flattens `items` into `out` in reading (pre-)order without recursion; see
/// [`book_outline`] for the limits applied.
fn flatten_outline(items: &[Outline], depth: u32, page_count: u32, out: &mut Vec<OutlineEntry>) {
    let mut stack = vec![(items.iter(), depth)];
    while let Some((iter, level)) = stack.last_mut() {
        let level = *level;
        let Some(item) = iter.next() else {
            stack.pop();
            continue;
        };
        if out.len() == OUTLINE_MAX_ENTRIES {
            return;
        }
        if level >= OUTLINE_MAX_DEPTH {
            continue;
        }
        if let Some(dest) = item.dest.filter(|d| d.loc.page_number < page_count) {
            out.push(OutlineEntry {
                title: item.title.chars().take(OUTLINE_MAX_TITLE_CHARS).collect(),
                page_index: dest.loc.page_number,
                depth: level,
            });
        }
        stack.push((item.down.iter(), level + 1));
    }
}

fn page_layout(page: &Page, page_index: u32) -> Result<PageLayout, mupdf::Error> {
    let bounds = page.bounds()?;
    let width_pt = bounds.x1 - bounds.x0;
    let height_pt = bounds.y1 - bounds.y0;
    let flags = TextPageFlags::PRESERVE_LIGATURES
        | TextPageFlags::PRESERVE_WHITESPACE
        | TextPageFlags::ACCURATE_BBOXES
        | TextPageFlags::PRESERVE_IMAGES
        // A glyph without Unicode reports its source id, so distinct lost glyphs stay distinct.
        | TextPageFlags::USE_CID_FOR_UNKNOWN_UNICODE;
    let text_page = page.to_text_page(flags)?;

    let mut blocks = Vec::new();
    let mut image_area = 0.0f32;
    let mut largest_image: Option<(f32, f32)> = None; // (area, px per pt)
    for block in text_page.blocks() {
        match block.r#type() {
            TextBlockType::Text => {
                let lines: Vec<LayoutLine> = block
                    .lines()
                    .filter_map(|line| layout_line(&line, &bounds))
                    .collect();
                if !lines.is_empty() {
                    blocks.push(LayoutBlock { lines });
                }
            }
            TextBlockType::Image => {
                let r = block.bounds();
                let clipped_w = (r.x1.min(bounds.x1) - r.x0.max(bounds.x0)).max(0.0);
                let clipped_h = (r.y1.min(bounds.y1) - r.y0.max(bounds.y0)).max(0.0);
                image_area += clipped_w * clipped_h;
                let area = (r.x1 - r.x0) * (r.y1 - r.y0);
                let block_w = r.x1 - r.x0;
                if let Some(image) = block.image()
                    && block_w > 0.0
                    && largest_image.is_none_or(|(a, _)| area > a)
                {
                    largest_image = Some((area, image.width() as f32 / block_w));
                }
            }
            _ => {}
        }
    }

    let page_area = width_pt * height_pt;
    let image_coverage = if page_area > 0.0 {
        (image_area / page_area).min(1.0)
    } else {
        0.0
    };
    Ok(PageLayout {
        page_index,
        width_pt,
        height_pt,
        image_coverage,
        image_px_per_pt: largest_image.map_or(0.0, |(_, ratio)| ratio),
        blocks,
    })
}

/// Converts one text line; returns `None` for lines with no visible text.
fn layout_line(line: &TextLine, bounds: &Rect) -> Option<LayoutLine> {
    let (ox, oy) = (bounds.x0, bounds.y0);
    let mut text = String::new();
    let mut char_x0 = Vec::new();
    let mut char_x1 = Vec::new();
    let mut sizes = Vec::new();
    let mut baselines = Vec::new();
    let mut unmapped = std::collections::BTreeSet::new();
    for ch in line.chars() {
        let c = if ch
            .flags()
            .intersects(TextCharFlags::UNICODE_IS_CID | TextCharFlags::UNICODE_IS_GID)
        {
            // The value is the glyph's source id, not a character: the text keeps U+FFFD.
            unmapped.insert(unmapped_glyph_id(ch.char()));
            char::REPLACEMENT_CHARACTER
        } else {
            // Characters without a Unicode mapping are left out of both the
            // text and the position arrays so the two stay index-aligned.
            let Some(c) = ch.char() else { continue };
            c
        };
        let q = ch.quad();
        let xs = [q.ul.x, q.ur.x, q.ll.x, q.lr.x];
        text.push(c);
        char_x0.push(xs.iter().copied().fold(f32::INFINITY, f32::min) - ox);
        char_x1.push(xs.iter().copied().fold(f32::NEG_INFINITY, f32::max) - ox);
        sizes.push(ch.size());
        baselines.push(ch.origin().y - oy);
    }
    if text.trim().is_empty() {
        return None;
    }
    let r = line.bounds();
    Some(LayoutLine {
        text,
        x0: r.x0 - ox,
        y0: r.y0 - oy,
        x1: r.x1 - ox,
        y1: r.y1 - oy,
        font_size: median(&mut sizes.clone()),
        baseline: median(&mut baselines.clone()),
        char_x0,
        char_x1,
        char_size: sizes,
        char_baseline: baselines,
        unmapped_glyphs: unmapped.into_iter().collect(),
    })
}

/// The source glyph id of a glyph without a Unicode value, from the `char` mupdf-rs gives for it.
/// mupdf-rs exposes the raw value only as a `char`, so an id in the surrogate range
/// 0xD800..=0xDFFF comes back as `None`; all such glyphs count as the one kind
/// [`SURROGATE_GLYPH_ID`]. A line of them then still counts as unmapped glyphs, though as fewer
/// kinds than it holds.
fn unmapped_glyph_id(value: Option<char>) -> u32 {
    value.map_or(SURROGATE_GLYPH_ID, |c| c as u32)
}

/// Glyph id that stands for every source id in the surrogate range (see [`unmapped_glyph_id`]).
const SURROGATE_GLYPH_ID: u32 = 0xD800;

fn median(values: &mut [f32]) -> f32 {
    values.sort_by(f32::total_cmp);
    let mid = values.len() / 2;
    if values.len() % 2 == 0 {
        (values[mid - 1] + values[mid]) / 2.0
    } else {
        values[mid]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_pdf::{
        TestPage, write_test_pdf, write_test_pdf_with_outline, write_unmapped_glyph_pdf,
    };

    fn layouts(pages: &[TestPage], indices: Vec<u32>) -> Vec<PageLayout> {
        let path = write_test_pdf(pages);
        let result = page_layouts(path.to_string_lossy().into_owned(), indices);
        std::fs::remove_file(&path).ok();
        result.expect("page_layouts")
    }

    fn single_line(page: &PageLayout) -> &LayoutLine {
        let lines: Vec<&LayoutLine> = page.blocks.iter().flat_map(|b| &b.lines).collect();
        assert_eq!(lines.len(), 1, "expected one line, got {lines:?}");
        lines[0]
    }

    fn a4_with(text: &'static str) -> TestPage {
        TestPage {
            texts: vec![(72.0, 700.0, 12.0, text)],
            ..TestPage::a4()
        }
    }

    fn close(actual: f32, expected: f32, tolerance: f32) -> bool {
        (actual - expected).abs() <= tolerance
    }

    #[test]
    fn extracts_turkish_glyph_names() {
        let pages = layouts(&[a4_with("Kışın İstanbul'da güneş.")], vec![0]);
        assert_eq!(single_line(&pages[0]).text, "Kışın İstanbul'da güneş.");
    }

    fn unmapped_layout(lines: &[&str]) -> PageLayout {
        let path = write_unmapped_glyph_pdf(lines);
        let result = page_layouts(path.to_string_lossy().into_owned(), vec![0]);
        std::fs::remove_file(&path).ok();
        result.expect("page_layouts").remove(0)
    }

    #[test]
    fn glyphs_without_unicode_keep_their_source_ids() {
        // Lost letters of a font without a map are many different glyphs, all
        // written as U+FFFD; their ids tell them apart.
        let page = unmapped_layout(&["ABCDEFG"]);
        let line = single_line(&page);
        assert_eq!(line.text, "\u{FFFD}".repeat(7));
        assert_eq!(line.char_x0.len(), line.text.chars().count());
        assert_eq!(line.unmapped_glyphs, vec![65, 66, 67, 68, 69, 70, 71]);
    }

    #[test]
    fn repeated_unmapped_ornament_is_one_glyph_id() {
        let page = unmapped_layout(&["ABABABABAB"]);
        let line = single_line(&page);
        assert_eq!(line.unmapped_glyphs, vec![65, 66]);
    }

    #[test]
    fn surrogate_range_glyph_ids_still_count_as_one_kind() {
        assert_eq!(unmapped_glyph_id(Some('A')), 65);
        assert_eq!(unmapped_glyph_id(None), SURROGATE_GLYPH_ID);
    }

    #[test]
    fn mapped_text_has_no_unmapped_glyphs() {
        let pages = layouts(&[a4_with("Kışın İstanbul")], vec![0]);
        assert!(single_line(&pages[0]).unmapped_glyphs.is_empty());
    }

    #[test]
    fn char_x_arrays_align_with_scalars() {
        let pages = layouts(&[a4_with("Şöyle çığlık Ğ ü")], vec![0]);
        let line = single_line(&pages[0]);
        let n = line.text.chars().count();
        assert_eq!(line.char_x0.len(), n);
        assert_eq!(line.char_x1.len(), n);
        assert!(
            line.char_x0.windows(2).all(|w| w[0] <= w[1]),
            "char_x0 must be non-decreasing: {:?}",
            line.char_x0
        );
        for (a, b) in line.char_x0.iter().zip(&line.char_x1) {
            for x in [*a, *b] {
                assert!(
                    x >= line.x0 - 0.5 && x <= line.x1 + 0.5,
                    "{x} outside [{}, {}]",
                    line.x0,
                    line.x1
                );
            }
        }
    }

    #[test]
    fn per_char_size_and_baseline_align_with_scalars() {
        let pages = layouts(&[a4_with("Kışın İstanbul")], vec![0]);
        let line = single_line(&pages[0]);
        let n = line.text.chars().count();
        assert_eq!(line.char_size.len(), n);
        assert_eq!(line.char_baseline.len(), n);
        assert!(
            line.char_size.iter().all(|s| close(*s, 12.0, 0.5)),
            "{line:?}"
        );
        assert!(
            line.char_baseline.iter().all(|b| close(*b, 142.0, 1.0)),
            "{line:?}"
        );
    }

    #[test]
    fn raised_footnote_mark_reports_its_own_size_and_baseline() {
        // "guild" at 12 pt with a 7 pt "2" raised 4 pt, drawn right after the word.
        let page = TestPage {
            texts: vec![
                (72.0, 700.0, 12.0, "guild"),
                (98.7, 704.0, 7.0, "2"),
                (103.0, 700.0, 12.0, " rules"),
            ],
            ..TestPage::a4()
        };
        let pages = layouts(&[page], vec![0]);
        let lines: Vec<&LayoutLine> = pages[0].blocks.iter().flat_map(|b| &b.lines).collect();
        let line = lines
            .iter()
            .find(|l| l.text.contains('2'))
            .unwrap_or_else(|| panic!("no line holds the mark: {lines:?}"));
        let mark = line.text.chars().position(|c| c == '2').unwrap();
        let first = line.text.chars().position(|c| c == 'g').unwrap();
        assert!(close(line.char_size[mark], 7.0, 0.5), "{line:?}");
        assert!(close(line.char_size[first], 12.0, 0.5), "{line:?}");
        assert!(
            line.char_baseline[first] - line.char_baseline[mark] >= 3.0,
            "{line:?}"
        );
        // The line median still describes the body text.
        assert!(close(line.font_size, 12.0, 0.5), "{line:?}");
    }

    #[test]
    fn coordinates_are_top_left_points() {
        let pages = layouts(&[a4_with("Merhaba dünya")], vec![0]);
        let line = single_line(&pages[0]);
        assert!(line.y0 < 142.0 && 142.0 < line.y1, "{line:?}");
        assert!(close(line.x0, 72.0, 1.0), "{line:?}");
    }

    #[test]
    fn font_size_and_baseline_reported() {
        let pages = layouts(&[a4_with("Merhaba dünya")], vec![0]);
        let line = single_line(&pages[0]);
        assert!(close(line.font_size, 12.0, 0.5), "{line:?}");
        assert!(close(line.baseline, 142.0, 1.0), "{line:?}");
    }

    #[test]
    fn cropbox_origin_is_subtracted() {
        let page = TestPage {
            media: [0.0, 0.0, 600.0, 800.0],
            crop: Some([50.0, 50.0, 550.0, 750.0]),
            texts: vec![(100.0, 400.0, 12.0, "Kenar")],
            ..TestPage::a4()
        };
        let pages = layouts(&[page], vec![0]);
        assert!(close(pages[0].width_pt, 500.0, 0.01), "{:?}", pages[0]);
        assert!(close(pages[0].height_pt, 700.0, 0.01), "{:?}", pages[0]);
        assert!(
            close(single_line(&pages[0]).x0, 50.0, 1.0),
            "{:?}",
            pages[0]
        );
    }

    #[test]
    fn rotated_page_reports_rotated_size() {
        let page = TestPage {
            rotate: 90,
            ..a4_with("Yan")
        };
        let pages = layouts(&[page], vec![0]);
        assert!(close(pages[0].width_pt, 842.0, 1.0), "{:?}", pages[0]);
        assert!(close(pages[0].height_pt, 595.0, 1.0), "{:?}", pages[0]);
    }

    #[test]
    fn image_coverage_and_resolution() {
        let page = TestPage {
            media: [0.0, 0.0, 500.0, 500.0],
            image: Some((1000, 1000, [50.0, 50.0, 450.0, 450.0])),
            ..TestPage::a4()
        };
        let pages = layouts(&[page], vec![0]);
        assert!(close(pages[0].image_coverage, 0.64, 0.02), "{:?}", pages[0]);
        assert!(close(pages[0].image_px_per_pt, 2.5, 0.05), "{:?}", pages[0]);
        assert!(pages[0].blocks.is_empty(), "{:?}", pages[0]);
    }

    #[test]
    fn empty_page_has_no_blocks() {
        let pages = layouts(&[TestPage::a4()], vec![0]);
        assert!(pages[0].blocks.is_empty());
        assert_eq!(pages[0].image_coverage, 0.0);
    }

    #[test]
    fn returns_requested_pages_in_order() {
        let pages = layouts(&[a4_with("Bir"), a4_with("İki"), a4_with("üç")], vec![2, 0]);
        let order: Vec<u32> = pages.iter().map(|p| p.page_index).collect();
        assert_eq!(order, vec![2, 0]);
        assert_eq!(single_line(&pages[0]).text, "üç");
        assert_eq!(single_line(&pages[1]).text, "Bir");
    }

    #[test]
    fn invalid_index_is_page_error() {
        let path = write_test_pdf(&[TestPage::a4()]);
        let result = page_layouts(path.to_string_lossy().into_owned(), vec![5]);
        std::fs::remove_file(&path).ok();
        assert!(
            matches!(result, Err(BookExtractError::Page { index: 5, .. })),
            "{result:?}"
        );
    }

    #[test]
    fn missing_file_is_open_error() {
        let path = std::env::temp_dir().join("bindings-test-does-not-exist.pdf");
        let result = page_layouts(path.to_string_lossy().into_owned(), vec![0]);
        assert!(
            matches!(result, Err(BookExtractError::Open { .. })),
            "{result:?}"
        );
    }

    fn outline_of(pages: usize, outline: &[(&str, u32, u32)]) -> Vec<(String, u32, u32)> {
        let pages: Vec<TestPage> = (0..pages).map(|_| TestPage::a4()).collect();
        let path = write_test_pdf_with_outline(&pages, outline);
        let result = book_outline(path.to_string_lossy().into_owned());
        std::fs::remove_file(&path).ok();
        result
            .expect("book_outline")
            .into_iter()
            .map(|e| (e.title, e.page_index, e.depth))
            .collect()
    }

    fn owned(entries: &[(&str, u32, u32)]) -> Vec<(String, u32, u32)> {
        entries
            .iter()
            .map(|&(t, p, d)| (t.to_string(), p, d))
            .collect()
    }

    #[test]
    fn outline_flattens_in_order_with_depth() {
        let outline = [("Bir", 0, 0), ("Alt", 1, 1), ("İki", 2, 0)];
        assert_eq!(outline_of(3, &outline), owned(&outline));
    }

    #[test]
    fn no_outline_is_empty() {
        assert!(outline_of(2, &[]).is_empty());
    }

    fn entry(title: &str, page: u32, down: Vec<Outline>) -> Outline {
        use mupdf::document::Location;
        use mupdf::link::LinkDestination;
        Outline {
            title: title.to_string(),
            uri: Some(format!("#page={}", page + 1)),
            dest: Some(LinkDestination {
                loc: Location {
                    chapter: 0,
                    page_in_chapter: page,
                    page_number: page,
                },
                kind: mupdf::DestinationKind::Fit,
            }),
            down,
        }
    }

    #[test]
    fn out_of_range_entry_dropped() {
        // A dropped entry's children keep their own depth.
        let tree = vec![
            entry("Bir", 0, vec![]),
            entry("Kayıp", 9, vec![entry("Alt", 1, vec![])]),
            entry("İki", 1, vec![]),
        ];
        let mut out = Vec::new();
        flatten_outline(&tree, 0, 2, &mut out);
        let flat: Vec<(String, u32, u32)> = out
            .into_iter()
            .map(|e| (e.title, e.page_index, e.depth))
            .collect();
        assert_eq!(flat, owned(&[("Bir", 0, 0), ("Alt", 1, 1), ("İki", 1, 0)]));
    }

    #[test]
    fn entry_without_destination_dropped() {
        let mut external = entry("Web", 0, vec![entry("Alt", 1, vec![])]);
        external.dest = None;
        let mut out = Vec::new();
        flatten_outline(&[external], 0, 2, &mut out);
        let flat: Vec<(String, u32, u32)> = out
            .into_iter()
            .map(|e| (e.title, e.page_index, e.depth))
            .collect();
        assert_eq!(flat, owned(&[("Alt", 1, 1)]));
    }

    #[test]
    fn deeply_nested_outline_is_left_out_without_a_crash() {
        // Each entry opens the next one level down; MuPDF would recurse once per level.
        let outline: Vec<(&str, u32, u32)> = (0..100_000).map(|d| ("x", 0, d)).collect();
        assert!(outline_of(1, &outline).is_empty());
    }

    #[test]
    fn outline_nested_to_the_limit_is_read_to_the_depth_kept() {
        let outline: Vec<(&str, u32, u32)> = (0..OUTLINE_MAX_NESTING as u32)
            .map(|d| ("x", 0, d))
            .collect();
        let depths: Vec<u32> = outline_of(1, &outline).into_iter().map(|e| e.2).collect();
        assert_eq!(depths, (0..OUTLINE_MAX_DEPTH).collect::<Vec<_>>());
    }

    #[test]
    fn outline_with_too_many_items_is_left_out() {
        let outline: Vec<(&str, u32, u32)> = (0..=OUTLINE_MAX_NODES).map(|_| ("x", 0, 0)).collect();
        assert!(outline_of(1, &outline).is_empty());
    }

    #[test]
    fn long_outline_is_cut_and_long_titles_are_shortened() {
        let long_title = "ş".repeat(OUTLINE_MAX_TITLE_CHARS * 4);
        let mut outline: Vec<(&str, u32, u32)> = vec![(long_title.as_str(), 0, 0)];
        outline.extend((1..OUTLINE_MAX_ENTRIES * 2).map(|_| ("x", 0, 0)));
        let entries = outline_of(1, &outline);
        assert_eq!(entries.len(), OUTLINE_MAX_ENTRIES);
        assert_eq!(entries[0].0, "ş".repeat(OUTLINE_MAX_TITLE_CHARS));
    }

    #[test]
    fn unloadable_outline_is_empty() {
        // MuPDF refuses an outline that names a page past the end of the file.
        assert!(outline_of(2, &[("Bir", 0, 0), ("Kayıp", 9, 0)]).is_empty());
    }

    #[test]
    fn outline_missing_file_is_open_error() {
        let path = std::env::temp_dir().join("bindings-test-outline-does-not-exist.pdf");
        let result = book_outline(path.to_string_lossy().into_owned());
        assert!(
            matches!(result, Err(BookExtractError::Open { .. })),
            "{result:?}"
        );
    }

    /// Appends an incremental update that gives the file an information dictionary.
    fn with_info(path: &std::path::Path, info: &str) {
        let mut bytes = std::fs::read(path).unwrap();
        let text = String::from_utf8_lossy(&bytes).into_owned();
        let prev: usize = text
            .rsplit("startxref\n")
            .next()
            .and_then(|tail| tail.lines().next())
            .and_then(|n| n.trim().parse().ok())
            .unwrap();
        let size: usize = text
            .rsplit("/Size ")
            .next()
            .and_then(|tail| tail.split_whitespace().next())
            .and_then(|n| n.parse().ok())
            .unwrap();
        let object = bytes.len();
        bytes.extend_from_slice(format!("{size} 0 obj\n{info}\nendobj\n").as_bytes());
        let xref = bytes.len();
        bytes.extend_from_slice(
            format!(
                "xref\n{size} 1\n{object:010} 00000 n \ntrailer\n<< /Size {} /Root 1 0 R /Info {size} 0 R /Prev {prev} >>\nstartxref\n{xref}\n%%EOF\n",
                size + 1
            )
            .as_bytes(),
        );
        std::fs::write(path, bytes).unwrap();
    }

    fn metadata_of(info: Option<&str>) -> BookMetadata {
        let path = write_test_pdf(&[a4_with("Metin")]);
        if let Some(info) = info {
            with_info(&path, info);
        }
        let result = book_metadata(path.to_string_lossy().into_owned());
        std::fs::remove_file(&path).ok();
        result.expect("book_metadata")
    }

    #[test]
    fn metadata_reads_title_and_author() {
        let meta = metadata_of(Some(
            "<< /Title (Strange Case of Dr Jekyll and Mr Hyde) /Author (Robert Louis Stevenson) >>",
        ));
        assert_eq!(
            meta.title.as_deref(),
            Some("Strange Case of Dr Jekyll and Mr Hyde")
        );
        assert_eq!(meta.author.as_deref(), Some("Robert Louis Stevenson"));
    }

    #[test]
    fn metadata_reads_utf16_title() {
        // "Aşk-ı Memnu" as UTF-16BE with a byte order mark.
        let meta = metadata_of(Some(
            "<< /Title <FEFF0041015F006B002D01310020004D0065006D006E0075> >>",
        ));
        assert_eq!(meta.title.as_deref(), Some("Aşk-ı Memnu"));
        assert_eq!(meta.author, None);
    }

    #[test]
    fn metadata_absent_or_blank_is_none() {
        assert_eq!(
            metadata_of(None),
            BookMetadata {
                title: None,
                author: None
            }
        );
        assert_eq!(metadata_of(Some("<< /Title (   ) >>")).title, None);
    }
}
