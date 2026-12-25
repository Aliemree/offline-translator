//! Streaming PDF writer for scanned pages.
//!
//! Pages are encoded one at a time and written straight to
//! `output_path + ".part"`; only object offsets and page object ids stay in
//! memory, so a long document costs about one page of memory. `finish` writes
//! the page tree, the document information, the cross-reference table and the
//! trailer, syncs the file and moves it into place. An existing file at the
//! output path is never replaced, and only one writer at a time may own a
//! partial file. Partial files left by a killed process are removed with
//! [`sweep_stale_parts`].
//!
//! Colour and gray pages are JPEG-encoded once for the chosen preset and
//! embedded unchanged with `/DCTDecode`. Bilevel pages are CCITT G4 at
//! 300 dpi. Processed pages count as 300 dpi, so the page size depends only
//! on the processed pixels, never on the preset.
//!
//! A `Hybrid` page draws the page image and, over it, the recognised words
//! as an invisible text layer (see [`super::text_layer`]); the layer's font
//! is written once per document. A hybrid page without a word to write is
//! written as an image page and reported as not searchable.
//!
//! A `Text` page shows the verified text of a page as visible text set in an
//! embedded system font ([`super::fonts`]) instead of the page image; the
//! original image may follow it as a page of its own. The font is subset to
//! the characters of every Text page of the document, given up front in
//! [`PdfMeta::text_glyphs`], and written once.
//!
//! The document information holds only the producer, the creation date, the
//! title, an optional subject and the origin. Nothing from the source
//! images (EXIF, GPS, XMP, file names) reaches the file.

use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::fs::{File, OpenOptions};
use std::io::{self, BufWriter, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};

use image::codecs::jpeg::JpegEncoder;
use image::{DynamicImage, ExtendedColorType, GrayImage, ImageEncoder, ImageReader, Limits};

use super::enhance::{MAX_LONG_SIDE, part_path};
use super::g4::encode_g4;
use super::recognized::RecognizedPage;
use super::text_layer::{
    FONT_RESOURCE, TEXT_FONT_RESOURCE, TEXT_FONT_SIZE, TextFont, has_writable_words, hybrid_ops,
    text_mode_ops, write_glyphless_font_objects,
};
use super::{CancelToken, PageEncoding, ScanError};

/// Resolution the processed pages are taken to have.
const PROCESSED_DPI: u32 = 300;
/// Decoder allocation ceiling for one processed page (RGB 2480 × 3508 is
/// about 26 MB).
const DECODE_ALLOC_LIMIT: u64 = 96 * 1024 * 1024;
const SINK_BUFFER: usize = 256 * 1024;
/// Suffix of the partial file next to a PDF being written.
const PART_SUFFIX: &str = ".pdf.part";

/// Partial files owned by open writers in this process, by canonical path;
/// the sweep leaves them alone.
fn live_parts() -> MutexGuard<'static, HashSet<PathBuf>> {
    static LIVE: OnceLock<Mutex<HashSet<PathBuf>>> = OnceLock::new();
    LIVE.get_or_init(Default::default)
        .lock()
        .unwrap_or_else(|e| e.into_inner())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum QualityPreset {
    Small,
    Balanced,
    High,
}

impl QualityPreset {
    /// Resolution and JPEG quality for colour and gray pages. Bilevel pages
    /// are always G4 at 300 dpi.
    fn jpeg_dpi_quality(self) -> (u32, u8) {
        match self {
            QualityPreset::Small => (150, 60),
            QualityPreset::Balanced => (200, 75),
            QualityPreset::High => (300, 85),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PdfPageMode {
    Image,
    Hybrid,
    Text,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PdfMeta {
    pub title: String,
    pub created_at_epoch_s: i64,
    /// `scan` or `handwriting`.
    pub origin: String,
    pub subject: Option<String>,
    /// Font file for `Text` pages ([`super::fonts::text_mode_font`]); a
    /// document without one has no `Text` page.
    #[uniffi(default = None)]
    pub text_font: Option<String>,
    /// Every character the document's `Text` pages show. The font is subset
    /// to these once, before the first `Text` page is written; a `Text`
    /// page with any other character is refused.
    #[uniffi(default = None)]
    pub text_glyphs: Option<String>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PdfPageInput {
    pub processed_path: String,
    pub encoding: PageEncoding,
    pub mode: PdfPageMode,
    pub verified: bool,
    pub recognizer: Option<String>,
    /// Recognised words for a `Hybrid` page, in processed-page pixels.
    #[uniffi(default = None)]
    pub recognized: Option<RecognizedPage>,
    /// Text of a `Text` page, paragraph by paragraph in reading order.
    #[uniffi(default = [])]
    pub text_paragraphs: Vec<String>,
    /// For a `Text` page: the page image follows the text as an `Image`
    /// page of its own. Other modes ignore it.
    #[uniffi(default = false)]
    pub append_original: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PageWriteResult {
    pub pdf_pages: u32,
    pub bytes: u64,
    pub searchable: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct PdfWriteSummary {
    pub page_count: u32,
    pub bytes: u64,
    pub searchable_pages: u32,
}

/// Byte sink under the PDF stream. `sync` flushes buffers and makes the
/// written bytes durable.
pub(crate) trait PdfSink: Write + Send {
    fn sync(&mut self) -> io::Result<()>;
}

impl PdfSink for BufWriter<File> {
    fn sync(&mut self) -> io::Result<()> {
        self.flush()?;
        self.get_ref().sync_all()
    }
}

/// Sequential PDF object writer. Object ids start at 1; the only state kept
/// is the byte offset of every object and the current position.
pub(crate) struct PdfStream<W: Write> {
    w: W,
    /// `offsets[id - 1]`; 0 marks an id that was reserved but never written.
    offsets: Vec<u64>,
    pos: u64,
}

impl<W: Write> PdfStream<W> {
    pub(crate) fn new(w: W) -> io::Result<Self> {
        let mut stream = Self {
            w,
            offsets: Vec::new(),
            pos: 0,
        };
        // The binary comment marks the file as binary for transfer tools.
        stream.put(b"%PDF-1.7\n%\xE2\xE3\xCF\xD3\n")?;
        Ok(stream)
    }

    pub(crate) fn reserve(&mut self) -> u32 {
        self.offsets.push(0);
        self.offsets.len() as u32
    }

    pub(crate) fn position(&self) -> u64 {
        self.pos
    }

    pub(crate) fn object(&mut self, id: u32, body: &[u8]) -> io::Result<()> {
        self.begin(id)?;
        self.put(body)?;
        self.put(b"\nendobj\n")
    }

    /// Writes a stream object; `dict` holds the dictionary entries without
    /// `/Length`, which is added here.
    pub(crate) fn stream(&mut self, id: u32, dict: &str, data: &[u8]) -> io::Result<()> {
        self.begin(id)?;
        self.put(format!("<<{dict} /Length {}>>\nstream\n", data.len()).as_bytes())?;
        self.put(data)?;
        self.put(b"\nendstream\nendobj\n")
    }

    /// Writes the cross-reference table and the trailer, flushes and returns
    /// the sink.
    pub(crate) fn finish(mut self, root: u32, info: u32) -> io::Result<W> {
        let xref = self.pos;
        let mut table = String::with_capacity(40 + 20 * self.offsets.len());
        let _ = write!(
            table,
            "xref\n0 {}\n0000000000 65535 f \n",
            self.offsets.len() + 1
        );
        for &offset in &self.offsets {
            if offset == 0 {
                table.push_str("0000000000 00000 f \n");
            } else {
                let _ = writeln!(table, "{offset:010} 00000 n ");
            }
        }
        let _ = write!(
            table,
            "trailer\n<< /Size {} /Root {root} 0 R /Info {info} 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            self.offsets.len() + 1
        );
        self.put(table.as_bytes())?;
        self.w.flush()?;
        Ok(self.w)
    }

    fn begin(&mut self, id: u32) -> io::Result<()> {
        let slot = self
            .offsets
            .get_mut(id.wrapping_sub(1) as usize)
            .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "unreserved object id"))?;
        *slot = self.pos;
        self.put(format!("{id} 0 obj\n").as_bytes())
    }

    fn put(&mut self, bytes: &[u8]) -> io::Result<()> {
        self.w.write_all(bytes)?;
        self.pos += bytes.len() as u64;
        Ok(())
    }
}

/// An open export: the stream into the `.part` file and the ids needed by
/// `finish`.
struct Session {
    stream: PdfStream<Box<dyn PdfSink>>,
    part: PathBuf,
    /// Canonical form of `part`, registered in [`live_parts`].
    live_key: PathBuf,
    output: PathBuf,
    meta: PdfMeta,
    preset: QualityPreset,
    catalog_id: u32,
    pages_id: u32,
    page_ids: Vec<u32>,
    /// Text layer font, written with the first hybrid page.
    font_id: Option<u32>,
    /// Text page font, written with the first text page.
    text_font: Option<EmbeddedTextFont>,
    searchable_pages: u32,
}

/// Writes a scanned document page by page. Dropping the writer before
/// `finish` removes the partial file.
///
/// Pages are encoded without holding the writer's lock, so `abort` and
/// `finish` return promptly while another thread encodes a page; a page
/// whose encoding ends after `abort` is refused. Pages appear in the order
/// their `add_page` calls complete, so callers add pages one at a time.
#[derive(uniffi::Object)]
pub struct ScanPdfWriter {
    state: Mutex<Option<Session>>,
}

impl std::fmt::Debug for ScanPdfWriter {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ScanPdfWriter").finish_non_exhaustive()
    }
}

#[uniffi::export]
impl ScanPdfWriter {
    /// Creates `output_path + ".part"` and writes the file header. Fails with
    /// `InvalidInput` when the output file already exists or another writer
    /// (or a killed export) holds the partial file.
    #[uniffi::constructor]
    pub fn create(
        output_path: String,
        meta: PdfMeta,
        preset: QualityPreset,
    ) -> Result<Arc<Self>, ScanError> {
        Self::create_with_sink(output_path, meta, preset, |file| Box::new(file))
    }

    /// Encodes one page and appends it. A cancelled or rejected page leaves
    /// the document unchanged; an I/O failure closes the writer and removes
    /// the partial file.
    pub fn add_page(
        &self,
        page: PdfPageInput,
        cancel: Arc<CancelToken>,
    ) -> Result<PageWriteResult, ScanError> {
        let preset = self
            .lock()
            .as_ref()
            .map(|session| session.preset)
            .ok_or_else(|| ScanError::invalid("writer is closed"))?;
        if page.mode == PdfPageMode::Text {
            return self.add_text_page(&page, preset, &cancel);
        }
        let encoded = encode_page(
            Path::new(&page.processed_path),
            page.encoding,
            preset,
            &cancel,
        )?;
        let text_layer = match (&page.mode, &page.recognized) {
            (PdfPageMode::Hybrid, Some(recognized)) => text_layer_ops(&encoded, recognized),
            _ => None,
        };
        cancel.check()?;
        let mut state = self.lock();
        let session = state
            .as_mut()
            .ok_or_else(|| ScanError::invalid("writer is closed"))?;
        let searchable = text_layer.is_some();
        match write_image_page(session, &encoded, &page, text_layer.as_deref()) {
            Ok(bytes) => Ok(PageWriteResult {
                pdf_pages: 1,
                bytes,
                searchable,
            }),
            Err(err) => {
                discard(state.take());
                Err(ScanError::io(err))
            }
        }
    }

    /// Completes the document and moves the partial file to the output path.
    /// The writer is closed afterwards, whatever the outcome, except when no
    /// page was added. A file that appeared at the output path meanwhile is
    /// kept and the export fails with `InvalidInput`.
    pub fn finish(&self) -> Result<PdfWriteSummary, ScanError> {
        let mut state = self.lock();
        match state.as_ref() {
            None => return Err(ScanError::invalid("writer is closed")),
            Some(session) if session.page_ids.is_empty() => {
                return Err(ScanError::invalid("document has no pages"));
            }
            Some(_) => {}
        }
        let session = state.take().expect("checked above");
        let part = session.part.clone();
        let live_key = session.live_key.clone();
        let result = finish_session(session);
        if result.is_err() {
            let _ = std::fs::remove_file(&part);
        }
        live_parts().remove(&live_key);
        result
    }

    /// Closes the writer and removes the partial file. Safe to call at any
    /// time, also after `finish`.
    pub fn abort(&self) {
        discard(self.lock().take());
    }
}

impl ScanPdfWriter {
    /// Writes a `Text` page: the paragraphs as visible text on as many pages
    /// of the processed page's size as they need, then, with
    /// `append_original`, the page image. Refused with `InvalidInput`, and
    /// the document left unchanged, when the document has no text font, the
    /// page has no text or shows a character missing from
    /// [`PdfMeta::text_glyphs`] or from the font itself.
    fn add_text_page(
        &self,
        page: &PdfPageInput,
        preset: QualityPreset,
        cancel: &CancelToken,
    ) -> Result<PageWriteResult, ScanError> {
        if page.text_paragraphs.iter().all(|p| p.trim().is_empty()) {
            return Err(ScanError::invalid("text page has no text"));
        }
        if self
            .lock()
            .as_ref()
            .is_some_and(|s| s.meta.text_font.is_none())
        {
            return Err(ScanError::invalid("text pages need a font"));
        }
        let path = Path::new(&page.processed_path);
        let original = if page.append_original {
            Some(encode_page(path, page.encoding, preset, cancel)?)
        } else {
            None
        };
        let (media_w, media_h) = match &original {
            Some(encoded) => (encoded.media_w, encoded.media_h),
            None => {
                let (w, h) = processed_dimensions(path)?;
                (points(w), points(h))
            }
        };
        cancel.check()?;
        let mut state = self.lock();
        let session = state
            .as_mut()
            .ok_or_else(|| ScanError::invalid("writer is closed"))?;
        if session.text_font.is_none() {
            match embed_text_font(&mut session.stream, &session.meta) {
                Ok(font) => session.text_font = Some(font),
                Err(TextFontError::Invalid(err)) => return Err(err),
                Err(TextFontError::Io(err)) => {
                    discard(state.take());
                    return Err(ScanError::io(err));
                }
            }
        }
        let font = session.text_font.as_ref().expect("embedded above");
        if !page
            .text_paragraphs
            .iter()
            .flat_map(|p| p.chars())
            .all(|c| c.is_whitespace() || font.glyphs.contains_key(&c))
        {
            return Err(ScanError::invalid(
                "text page holds characters not prepared",
            ));
        }
        let ops = text_mode_ops(&page.text_paragraphs, media_w as f32, media_h as f32, font);
        let result =
            write_text_pages(session, media_w, media_h, &ops, page).and_then(
                |bytes| match &original {
                    Some(encoded) => {
                        write_image_page(session, encoded, page, None).map(|more| bytes + more)
                    }
                    None => Ok(bytes),
                },
            );
        match result {
            Ok(bytes) => {
                session.searchable_pages += 1;
                Ok(PageWriteResult {
                    pdf_pages: (ops.len() + usize::from(original.is_some())) as u32,
                    bytes,
                    searchable: true,
                })
            }
            Err(err) => {
                discard(state.take());
                Err(ScanError::io(err))
            }
        }
    }

    /// [`ScanPdfWriter::create`] with a caller-chosen wrapper around the
    /// buffered file, used by tests to inject write failures.
    pub(crate) fn create_with_sink(
        output_path: String,
        meta: PdfMeta,
        preset: QualityPreset,
        wrap: impl FnOnce(BufWriter<File>) -> Box<dyn PdfSink>,
    ) -> Result<Arc<Self>, ScanError> {
        if meta.origin != "scan" && meta.origin != "handwriting" {
            return Err(ScanError::invalid("unknown origin"));
        }
        let output = PathBuf::from(output_path);
        if output.exists() {
            return Err(ScanError::invalid("output file already exists"));
        }
        let part = part_path(&output);
        let file = match OpenOptions::new().write(true).create_new(true).open(&part) {
            Ok(file) => file,
            Err(err) if err.kind() == io::ErrorKind::AlreadyExists => {
                return Err(ScanError::invalid("partial file already exists"));
            }
            Err(err) => return Err(ScanError::io(err)),
        };
        let live_key = std::fs::canonicalize(&part).unwrap_or_else(|_| part.clone());
        live_parts().insert(live_key.clone());
        let sink = wrap(BufWriter::with_capacity(SINK_BUFFER, file));
        let mut stream = match PdfStream::new(sink) {
            Ok(stream) => stream,
            Err(err) => {
                let _ = std::fs::remove_file(&part);
                live_parts().remove(&live_key);
                return Err(ScanError::io(err));
            }
        };
        let catalog_id = stream.reserve();
        let pages_id = stream.reserve();
        Ok(Arc::new(Self {
            state: Mutex::new(Some(Session {
                stream,
                part,
                live_key,
                output,
                meta,
                preset,
                catalog_id,
                pages_id,
                page_ids: Vec::new(),
                font_id: None,
                text_font: None,
                searchable_pages: 0,
            })),
        }))
    }

    fn lock(&self) -> MutexGuard<'_, Option<Session>> {
        self.state.lock().unwrap_or_else(|e| e.into_inner())
    }
}

impl Drop for ScanPdfWriter {
    fn drop(&mut self) {
        discard(self.lock().take());
    }
}

/// Closes the sink and removes the partial file of an unfinished session.
fn discard(session: Option<Session>) {
    if let Some(session) = session {
        let Session {
            stream,
            part,
            live_key,
            ..
        } = session;
        drop(stream);
        let _ = std::fs::remove_file(&part);
        live_parts().remove(&live_key);
    }
}

fn finish_session(mut session: Session) -> Result<PdfWriteSummary, ScanError> {
    let io = ScanError::io;
    let mut kids = String::with_capacity(session.page_ids.len() * 10);
    for id in &session.page_ids {
        let _ = write!(kids, "{id} 0 R ");
    }
    let count = session.page_ids.len() as u32;
    let pages = format!(
        "<< /Type /Pages /Kids [{}] /Count {count} >>",
        kids.trim_end()
    );
    session
        .stream
        .object(session.pages_id, pages.as_bytes())
        .map_err(io)?;
    let catalog = format!("<< /Type /Catalog /Pages {} 0 R >>", session.pages_id);
    session
        .stream
        .object(session.catalog_id, catalog.as_bytes())
        .map_err(io)?;
    let info_id = session.stream.reserve();
    session
        .stream
        .object(info_id, info_dictionary(&session.meta).as_bytes())
        .map_err(io)?;
    let catalog_id = session.catalog_id;
    let mut sink = session.stream.finish(catalog_id, info_id).map_err(io)?;
    sink.sync().map_err(io)?;
    drop(sink);
    let bytes = std::fs::metadata(&session.part).map_err(io)?.len();
    move_into_place(&session.part, &session.output)?;
    Ok(PdfWriteSummary {
        page_count: count,
        bytes,
        searchable_pages: session.searchable_pages,
    })
}

/// Moves the finished partial file to the output path without replacing an
/// existing file, then syncs the directory so the new name survives a power
/// loss.
fn move_into_place(part: &Path, output: &Path) -> Result<(), ScanError> {
    let exists = || ScanError::invalid("output file already exists");
    // A hard link fails atomically when the target exists. Storage without
    // hard links falls back to an existence check and a rename.
    match std::fs::hard_link(part, output) {
        Ok(()) => {
            let _ = std::fs::remove_file(part);
        }
        Err(err) if err.kind() == io::ErrorKind::AlreadyExists => return Err(exists()),
        Err(_) => {
            if output.exists() {
                return Err(exists());
            }
            std::fs::rename(part, output).map_err(ScanError::io)?;
        }
    }
    if let Some(dir) = output.parent() {
        let dir = if dir.as_os_str().is_empty() {
            Path::new(".")
        } else {
            dir
        };
        // Directory sync is not available on every platform; the file
        // itself is already durable.
        if let Ok(handle) = File::open(dir) {
            let _ = handle.sync_all();
        }
    }
    Ok(())
}

/// One page image ready for embedding.
pub(crate) struct EncodedPage {
    /// Pixel size of the embedded image.
    width: u32,
    height: u32,
    /// Page size in points, from the processed pixels at 300 dpi.
    media_w: f64,
    media_h: f64,
    kind: ImageKind,
    pub(crate) data: Vec<u8>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ImageKind {
    JpegGray,
    JpegRgb,
    G4,
}

/// Encodes a processed page with the preset. The returned bytes are exactly
/// what the PDF embeds.
pub(crate) fn encode_page(
    path: &Path,
    encoding: PageEncoding,
    preset: QualityPreset,
    cancel: &CancelToken,
) -> Result<EncodedPage, ScanError> {
    cancel.check()?;
    let image = decode_processed(path)?;
    cancel.check()?;
    let (w, h) = (image.width(), image.height());
    let media_w = points(w);
    let media_h = points(h);
    match encoding {
        PageEncoding::Bilevel => {
            let gray = into_gray(image);
            let data = encode_g4(&gray)?;
            Ok(EncodedPage {
                width: w,
                height: h,
                media_w,
                media_h,
                kind: ImageKind::G4,
                data,
            })
        }
        PageEncoding::Jpeg => {
            let (dpi, quality) = preset.jpeg_dpi_quality();
            let tw = scaled(w, dpi);
            let th = scaled(h, dpi);
            let (kind, raw, color) = match image {
                gray @ (DynamicImage::ImageLuma8(_)
                | DynamicImage::ImageLumaA8(_)
                | DynamicImage::ImageLuma16(_)
                | DynamicImage::ImageLumaA16(_)) => (
                    ImageKind::JpegGray,
                    downscale(into_gray(gray), tw, th).into_raw(),
                    ExtendedColorType::L8,
                ),
                other => {
                    let rgb = other.into_rgb8();
                    let rgb = if (tw, th) == rgb.dimensions() {
                        rgb
                    } else {
                        image::imageops::thumbnail(&rgb, tw, th)
                    };
                    (ImageKind::JpegRgb, rgb.into_raw(), ExtendedColorType::Rgb8)
                }
            };
            cancel.check()?;
            let mut data = Vec::new();
            JpegEncoder::new_with_quality(&mut data, quality)
                .write_image(&raw, tw, th, color)
                .map_err(|_| ScanError::invalid("page cannot be encoded"))?;
            Ok(EncodedPage {
                width: tw,
                height: th,
                media_w,
                media_h,
                kind,
                data,
            })
        }
    }
}

fn downscale(gray: GrayImage, tw: u32, th: u32) -> GrayImage {
    if (tw, th) == gray.dimensions() {
        gray
    } else {
        // Area averaging: no intermediate float buffer, unlike `resize`.
        image::imageops::thumbnail(&gray, tw, th)
    }
}

fn into_gray(image: DynamicImage) -> GrayImage {
    match image {
        DynamicImage::ImageLuma8(gray) => gray,
        other => other.into_luma8(),
    }
}

fn scaled(px: u32, dpi: u32) -> u32 {
    ((px as u64 * dpi as u64 + PROCESSED_DPI as u64 / 2) / PROCESSED_DPI as u64).max(1) as u32
}

fn points(px: u32) -> f64 {
    px as f64 * 72.0 / PROCESSED_DPI as f64
}

pub(crate) fn decode_processed(path: &Path) -> Result<DynamicImage, ScanError> {
    let mut reader = ImageReader::open(path)
        .map_err(ScanError::io)?
        .with_guessed_format()
        .map_err(ScanError::io)?;
    let mut limits = Limits::default();
    limits.max_image_width = Some(MAX_LONG_SIDE);
    limits.max_image_height = Some(MAX_LONG_SIDE);
    limits.max_alloc = Some(DECODE_ALLOC_LIMIT);
    reader.limits(limits);
    reader.decode().map_err(|err| match err {
        image::ImageError::IoError(e) => ScanError::io(e),
        image::ImageError::Limits(_) => ScanError::invalid("page exceeds decoder limits"),
        _ => ScanError::invalid("page cannot be decoded"),
    })
}

/// Text layer operators for `recognized` on this page, or `None` when the
/// recognition does not belong to a page of this size or has no word to
/// write (the page is then written as an image page).
fn text_layer_ops(page: &EncodedPage, recognized: &RecognizedPage) -> Option<Vec<u8>> {
    let same_page = recognized.width > 0
        && points(recognized.width) == page.media_w
        && points(recognized.height) == page.media_h;
    if !same_page || !has_writable_words(recognized) {
        return None;
    }
    let pt_per_px = 72.0 / PROCESSED_DPI as f32;
    Some(hybrid_ops(recognized, page.media_h as f32, pt_per_px))
}

/// Writes the image, content and page objects of one page and returns the
/// number of bytes written. With `text_layer`, the page is a hybrid page:
/// the operators are drawn after the image with the text layer font.
fn write_image_page(
    session: &mut Session,
    page: &EncodedPage,
    input: &PdfPageInput,
    text_layer: Option<&[u8]>,
) -> io::Result<u64> {
    let start = session.stream.position();
    let font_id = match (text_layer, session.font_id) {
        (Some(_), None) => {
            let id = write_glyphless_font_objects(&mut session.stream)?;
            session.font_id = Some(id);
            Some(id)
        }
        (Some(_), Some(id)) => Some(id),
        (None, _) => None,
    };
    let image_id = session.stream.reserve();
    let content_id = session.stream.reserve();
    let page_id = session.stream.reserve();

    let image_dict = match page.kind {
        ImageKind::JpegGray | ImageKind::JpegRgb => format!(
            " /Type /XObject /Subtype /Image /Width {} /Height {} /ColorSpace {} \
             /BitsPerComponent 8 /Filter /DCTDecode",
            page.width,
            page.height,
            if page.kind == ImageKind::JpegGray {
                "/DeviceGray"
            } else {
                "/DeviceRGB"
            }
        ),
        ImageKind::G4 => format!(
            " /Type /XObject /Subtype /Image /Width {w} /Height {h} /ColorSpace /DeviceGray \
             /BitsPerComponent 1 /Filter /CCITTFaxDecode \
             /DecodeParms << /K -1 /Columns {w} /Rows {h} /BlackIs1 false >>",
            w = page.width,
            h = page.height
        ),
    };
    session.stream.stream(image_id, &image_dict, &page.data)?;

    let (mw, mh) = (num(page.media_w), num(page.media_h));
    let mut content = format!("q {mw} 0 0 {mh} 0 0 cm /Im0 Do Q\n").into_bytes();
    if let Some(ops) = text_layer {
        content.extend_from_slice(ops);
    }
    session.stream.stream(content_id, "", &content)?;

    let (fonts, mode) = match font_id {
        Some(id) => (format!(" /Font << {FONT_RESOURCE} {id} 0 R >>"), "/Hybrid"),
        None => (String::new(), "/Image"),
    };
    let mut dict = format!(
        "<< /Type /Page /Parent {} 0 R /MediaBox [0 0 {mw} {mh}] \
         /Resources << /XObject << /Im0 {image_id} 0 R >>{fonts} >> /Contents {content_id} 0 R \
         /OkumaHaneMode {mode} /OkumaHaneVerified {}",
        session.pages_id, input.verified
    );
    if let Some(recognizer) = &input.recognizer {
        let _ = write!(dict, " /OkumaHaneRecognizer {}", text_string(recognizer));
    }
    dict.push_str(" >>");
    session.stream.object(page_id, dict.as_bytes())?;
    session.page_ids.push(page_id);
    if font_id.is_some() {
        session.searchable_pages += 1;
    }
    Ok(session.stream.position() - start)
}

/// Pixel size of a processed page, read from its header only.
fn processed_dimensions(path: &Path) -> Result<(u32, u32), ScanError> {
    ImageReader::open(path)
        .map_err(ScanError::io)?
        .with_guessed_format()
        .map_err(ScanError::io)?
        .into_dimensions()
        .map_err(|err| match err {
            image::ImageError::IoError(e) => ScanError::io(e),
            _ => ScanError::invalid("page cannot be decoded"),
        })
}

/// The Text page font as written into the document: the id of its `Type0`
/// font object and, per prepared character, its glyph code and advance.
struct EmbeddedTextFont {
    type0_id: u32,
    units_per_em: f32,
    /// Character → (glyph code in the embedded subset, advance in font units).
    glyphs: HashMap<char, (u16, u16)>,
}

impl TextFont for EmbeddedTextFont {
    fn width(&self, text: &str) -> f32 {
        let units: u32 = text
            .chars()
            .map(|c| self.glyphs.get(&c).map_or(0, |g| u32::from(g.1)))
            .sum();
        units as f32 * TEXT_FONT_SIZE / self.units_per_em
    }

    fn codes(&self, text: &str) -> String {
        let mut out = String::with_capacity(text.len() * 4);
        for c in text.chars() {
            let gid = self.glyphs.get(&c).map_or(0, |g| g.0);
            let _ = write!(out, "{gid:04X}");
        }
        out
    }
}

enum TextFontError {
    Invalid(ScanError),
    Io(io::Error),
}

/// Subsets the document's text font to [`PdfMeta::text_glyphs`] (and the
/// space), embeds it in a scratch document with the engine's embedder and
/// copies its objects, renumbered, into `stream`.
///
/// The characters are shaped one by one, separated by spaces, so the
/// subset keeps every character's own glyph and never a ligature in its
/// place.
fn embed_text_font(
    stream: &mut PdfStream<Box<dyn PdfSink>>,
    meta: &PdfMeta,
) -> Result<EmbeddedTextFont, TextFontError> {
    let invalid = |reason: &str| TextFontError::Invalid(ScanError::invalid(reason));
    let path = meta
        .text_font
        .as_deref()
        .ok_or_else(|| invalid("text pages need a font"))?;
    let mut chars: Vec<char> = meta
        .text_glyphs
        .as_deref()
        .unwrap_or_default()
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();
    chars.sort_unstable();
    chars.dedup();
    let mut shaped = String::from(" ");
    for c in &chars {
        shaped.push(*c);
        shaped.push(' ');
    }
    let metrics = translator::font_metrics::FontMetrics::from_file_for_text(path, 0, &shaped)
        .map_err(|_| invalid("text font cannot be read"))?;
    let units_per_em = f32::from(
        metrics
            .units_per_em()
            .ok_or_else(|| invalid("text font cannot be read"))?,
    );
    let mut scratch = lopdf::Document::new();
    let embedded = translator::pdf_font_embed::embed_font(&mut scratch, &metrics, 0)
        .ok_or_else(|| invalid("text font cannot be embedded"))?;
    let mut glyphs = HashMap::with_capacity(chars.len() + 1);
    // A character the font does not cover would be drawn as its empty .notdef box and drop out
    // of the extracted text, so it is left unprepared and a page showing it is refused.
    for c in chars.iter().copied().chain([' ']) {
        if !metrics.covers_char(c) {
            continue;
        }
        if let Some(info) = metrics.glyph_for(c) {
            let gid = embedded
                .gid_remap
                .get(&info.gid)
                .copied()
                .unwrap_or(info.gid);
            glyphs.insert(c, (gid, info.advance));
        }
    }
    let ids: HashMap<lopdf::ObjectId, u32> = scratch
        .objects
        .keys()
        .map(|key| (*key, stream.reserve()))
        .collect();
    for (key, object) in &scratch.objects {
        let id = ids[key];
        match object {
            lopdf::Object::Stream(s) => {
                let mut dict = String::new();
                for (name, value) in s.dict.iter() {
                    if name.as_slice() == b"Length" {
                        continue;
                    }
                    dict.push(' ');
                    pdf_name(name, &mut dict);
                    dict.push(' ');
                    pdf_object(value, &ids, &mut dict).map_err(invalid)?;
                }
                stream
                    .stream(id, &dict, &s.content)
                    .map_err(TextFontError::Io)?;
            }
            other => {
                let mut body = String::new();
                pdf_object(other, &ids, &mut body).map_err(invalid)?;
                stream
                    .object(id, body.as_bytes())
                    .map_err(TextFontError::Io)?;
            }
        }
    }
    let type0_id = *ids
        .get(&embedded.type0_id)
        .ok_or_else(|| invalid("text font cannot be embedded"))?;
    Ok(EmbeddedTextFont {
        type0_id,
        units_per_em,
        glyphs,
    })
}

/// Serializes a direct object of the scratch document, with references
/// renumbered through `ids`.
fn pdf_object(
    object: &lopdf::Object,
    ids: &HashMap<lopdf::ObjectId, u32>,
    out: &mut String,
) -> Result<(), &'static str> {
    use lopdf::Object;
    match object {
        Object::Null => out.push_str("null"),
        Object::Boolean(b) => out.push_str(if *b { "true" } else { "false" }),
        Object::Integer(i) => {
            let _ = write!(out, "{i}");
        }
        Object::Real(r) => out.push_str(&num(f64::from(*r))),
        Object::Name(name) => pdf_name(name, out),
        Object::String(bytes, _) => {
            out.push('<');
            for b in bytes {
                let _ = write!(out, "{b:02X}");
            }
            out.push('>');
        }
        Object::Array(items) => {
            out.push('[');
            for (i, item) in items.iter().enumerate() {
                if i > 0 {
                    out.push(' ');
                }
                pdf_object(item, ids, out)?;
            }
            out.push(']');
        }
        Object::Dictionary(dict) => {
            out.push_str("<<");
            for (name, value) in dict.iter() {
                out.push(' ');
                pdf_name(name, out);
                out.push(' ');
                pdf_object(value, ids, out)?;
            }
            out.push_str(" >>");
        }
        Object::Reference(id) => {
            let target = ids.get(id).ok_or("font object refers outside the font")?;
            let _ = write!(out, "{target} 0 R");
        }
        Object::Stream(_) => return Err("font stream inside an object"),
    }
    Ok(())
}

/// A PDF name: `/` and the bytes, those outside the regular printable range
/// written as `#xx`.
fn pdf_name(name: &[u8], out: &mut String) {
    out.push('/');
    for &b in name {
        let regular = (0x21..=0x7E).contains(&b) && !b"#()<>[]{}/%".contains(&b);
        if regular {
            out.push(b as char);
        } else {
            let _ = write!(out, "#{b:02X}");
        }
    }
}

/// Writes one PDF page per entry of `ops` with the Text page font and
/// returns the number of bytes written.
fn write_text_pages(
    session: &mut Session,
    media_w: f64,
    media_h: f64,
    ops: &[Vec<u8>],
    input: &PdfPageInput,
) -> io::Result<u64> {
    let start = session.stream.position();
    let font_id = session
        .text_font
        .as_ref()
        .map(|f| f.type0_id)
        .ok_or_else(|| io::Error::other("text font missing"))?;
    let (mw, mh) = (num(media_w), num(media_h));
    for content in ops {
        let content_id = session.stream.reserve();
        let page_id = session.stream.reserve();
        session.stream.stream(content_id, "", content)?;
        let mut dict = format!(
            "<< /Type /Page /Parent {} 0 R /MediaBox [0 0 {mw} {mh}] \
             /Resources << /Font << {TEXT_FONT_RESOURCE} {font_id} 0 R >> >> /Contents {content_id} 0 R \
             /OkumaHaneMode /Text /OkumaHaneVerified {}",
            session.pages_id, input.verified
        );
        if let Some(recognizer) = &input.recognizer {
            let _ = write!(dict, " /OkumaHaneRecognizer {}", text_string(recognizer));
        }
        dict.push_str(" >>");
        session.stream.object(page_id, dict.as_bytes())?;
        session.page_ids.push(page_id);
    }
    Ok(session.stream.position() - start)
}

fn info_dictionary(meta: &PdfMeta) -> String {
    let mut info = format!(
        "<< /Producer (OkumaHane) /CreationDate ({}) /Title {}",
        pdf_date(meta.created_at_epoch_s),
        text_string(&meta.title)
    );
    if let Some(subject) = &meta.subject {
        let _ = write!(info, " /Subject {}", text_string(subject));
    }
    let _ = write!(info, " /OkumaHaneOrigin {} >>", text_string(&meta.origin));
    info
}

/// A PDF text string as UTF-16BE with a byte order mark, hex-encoded, so
/// any Unicode text survives unchanged.
fn text_string(text: &str) -> String {
    let mut out = String::with_capacity(6 + text.len() * 4);
    out.push_str("<FEFF");
    for unit in text.encode_utf16() {
        let _ = write!(out, "{unit:04X}");
    }
    out.push('>');
    out
}

/// `D:YYYYMMDDHHmmSSZ` in UTC.
fn pdf_date(epoch_s: i64) -> String {
    let days = epoch_s.div_euclid(86_400);
    let secs = epoch_s.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "D:{y:04}{m:02}{d:02}{:02}{:02}{:02}Z",
        secs / 3600,
        secs % 3600 / 60,
        secs % 60
    )
}

/// Proleptic Gregorian date of a day count since 1970-01-01.
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    let y = yoe + era * 400 + i64::from(m <= 2);
    (y, m, d)
}

/// A number with at most four decimals and no trailing zeros.
pub(crate) fn num(v: f64) -> String {
    let s = format!("{v:.4}");
    let s = s.trim_end_matches('0').trim_end_matches('.');
    if s.is_empty() || s == "-" || s == "-0" {
        "0".to_string()
    } else {
        s.to_string()
    }
}

/// Removes the `*.pdf.part` files in `dir` that no open writer of this
/// process owns, such as those left when the process was killed during an
/// export. Returns how many files were removed; a missing directory counts
/// as empty.
#[uniffi::export]
pub fn sweep_stale_parts(dir: String) -> Result<u32, ScanError> {
    let entries = match std::fs::read_dir(&dir) {
        Ok(entries) => entries,
        Err(err) if err.kind() == io::ErrorKind::NotFound => return Ok(0),
        Err(err) => return Err(ScanError::io(err)),
    };
    let live = live_parts();
    let mut removed = 0;
    for entry in entries.flatten() {
        let path = std::fs::canonicalize(entry.path()).unwrap_or_else(|_| entry.path());
        let is_part = path
            .file_name()
            .and_then(|name| name.to_str())
            .is_some_and(|name| name.ends_with(PART_SUFFIX));
        let is_file = entry.file_type().is_ok_and(|t| t.is_file());
        if is_part && is_file && !live.contains(&path) && std::fs::remove_file(&path).is_ok() {
            removed += 1;
        }
    }
    Ok(removed)
}

/// Size in bytes of the page image the PDF would embed for this preset.
#[uniffi::export]
pub fn estimate_page_bytes(
    processed_path: String,
    encoding: PageEncoding,
    preset: QualityPreset,
) -> Result<u64, ScanError> {
    let cancel = CancelToken::default();
    let page = encode_page(Path::new(&processed_path), encoding, preset, &cancel)?;
    Ok(page.data.len() as u64)
}

/// Opens the PDF with MuPDF, checks the page count and that every page
/// loads, then renders pages at 72 dpi in order until one is not of a single
/// flat colour. Blank pages are valid content (an empty flyleaf), so only a
/// document whose pages all render flat is rejected.
#[uniffi::export]
pub fn verify_scan_pdf(path: String, expected_pages: u32) -> Result<(), ScanError> {
    use mupdf::{Colorspace, Document, Matrix};

    let pdf = |reason: &str| ScanError::Pdf {
        reason: reason.to_string(),
    };
    if expected_pages == 0 {
        return Err(ScanError::invalid("expected page count is zero"));
    }
    let doc = Document::open(path.as_str()).map_err(|_| pdf("cannot open"))?;
    let count = doc.page_count().map_err(|_| pdf("cannot count pages"))?;
    if count < 0 || count as u32 != expected_pages {
        return Err(ScanError::Pdf {
            reason: format!("page count {count}, expected {expected_pages}"),
        });
    }
    let mut pages = Vec::with_capacity(count as usize);
    for index in 0..count {
        let page = doc.load_page(index).map_err(|_| ScanError::Pdf {
            reason: format!("cannot load page {}", index + 1),
        })?;
        pages.push(page);
    }
    for (index, page) in pages.iter().enumerate() {
        let pixmap = page
            .to_pixmap(&Matrix::IDENTITY, &Colorspace::device_gray(), false, false)
            .map_err(|_| ScanError::Pdf {
                reason: format!("cannot render page {}", index + 1),
            })?;
        if !is_flat(&pixmap) {
            return Ok(());
        }
    }
    Err(pdf("every page is blank"))
}

/// True when the pixmap is empty or every sample has the same value.
fn is_flat(pixmap: &mupdf::Pixmap) -> bool {
    let (w, h) = (pixmap.width() as usize, pixmap.height() as usize);
    let stride = pixmap.stride() as usize;
    let samples = pixmap.samples();
    let first = samples.first().copied();
    w == 0
        || h == 0
        || (0..h).all(|y| {
            samples[y * stride..y * stride + w]
                .iter()
                .all(|&v| Some(v) == first)
        })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::scan::g4::tests::synthetic_bilevel;
    use crate::scan::g4::{decode_g4, encode_g4};
    use image::codecs::png::PngEncoder;
    use image::{Luma, Rgb, RgbImage};
    use mupdf::{Colorspace, Document, Matrix, MetadataName};
    use std::sync::atomic::{AtomicUsize, Ordering};

    fn temp_dir(tag: &str) -> PathBuf {
        static N: AtomicUsize = AtomicUsize::new(0);
        let dir = std::env::temp_dir().join(format!(
            "okumahane-pdfw-{tag}-{}-{}",
            std::process::id(),
            N.fetch_add(1, Ordering::Relaxed)
        ));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn meta(title: &str) -> PdfMeta {
        PdfMeta {
            title: title.to_string(),
            created_at_epoch_s: 1_798_034_700,
            origin: "scan".to_string(),
            subject: None,
            text_font: None,
            text_glyphs: None,
        }
    }

    fn page(path: &Path, encoding: PageEncoding) -> PdfPageInput {
        PdfPageInput {
            processed_path: path.to_string_lossy().into_owned(),
            encoding,
            mode: PdfPageMode::Image,
            verified: false,
            recognizer: None,
            recognized: None,
            text_paragraphs: Vec::new(),
            append_original: false,
        }
    }

    fn token() -> Arc<CancelToken> {
        CancelToken::new()
    }

    /// A gray page with dark text-like bars on light paper.
    fn gray_page(w: u32, h: u32) -> GrayImage {
        let bilevel = synthetic_bilevel(w, h);
        GrayImage::from_fn(w, h, |x, y| {
            if bilevel.get_pixel(x, y)[0] == 0 {
                Luma([40])
            } else {
                Luma([228 - ((x + y) % 9) as u8])
            }
        })
    }

    fn write_jpeg_gray(path: &Path, img: &GrayImage) {
        let mut out = Vec::new();
        JpegEncoder::new_with_quality(&mut out, 92)
            .write_image(
                img.as_raw(),
                img.width(),
                img.height(),
                ExtendedColorType::L8,
            )
            .unwrap();
        std::fs::write(path, out).unwrap();
    }

    fn write_jpeg_rgb(path: &Path, img: &RgbImage) {
        let mut out = Vec::new();
        JpegEncoder::new_with_quality(&mut out, 92)
            .write_image(
                img.as_raw(),
                img.width(),
                img.height(),
                ExtendedColorType::Rgb8,
            )
            .unwrap();
        std::fs::write(path, out).unwrap();
    }

    fn write_png_gray(path: &Path, img: &GrayImage) {
        let mut out = Vec::new();
        PngEncoder::new(&mut out)
            .write_image(
                img.as_raw(),
                img.width(),
                img.height(),
                ExtendedColorType::L8,
            )
            .unwrap();
        std::fs::write(path, out).unwrap();
    }

    fn render_gray(path: &Path, page_no: i32, dpi: f32) -> GrayImage {
        let doc = Document::open(path.to_str().unwrap()).unwrap();
        let scale = dpi / 72.0;
        let pixmap = doc
            .load_page(page_no)
            .unwrap()
            .to_pixmap(
                &Matrix::new_scale(scale, scale),
                &Colorspace::device_gray(),
                false,
                false,
            )
            .unwrap();
        let (w, h) = (pixmap.width(), pixmap.height());
        let stride = pixmap.stride() as usize;
        let samples = pixmap.samples();
        GrayImage::from_fn(w, h, |x, y| {
            Luma([samples[y as usize * stride + x as usize]])
        })
    }

    fn find(haystack: &[u8], needle: &[u8], from: usize) -> Option<usize> {
        haystack[from..]
            .windows(needle.len())
            .position(|w| w == needle)
            .map(|p| p + from)
    }

    /// Returns the data of the first stream whose dictionary contains
    /// `marker`.
    fn stream_with(pdf: &[u8], marker: &[u8]) -> Vec<u8> {
        let at = find(pdf, marker, 0).expect("marker present");
        let len_at = find(pdf, b"/Length ", at).unwrap() + 8;
        let len_end = find(pdf, b">>", len_at).unwrap();
        let len: usize = std::str::from_utf8(&pdf[len_at..len_end])
            .unwrap()
            .trim()
            .parse()
            .unwrap();
        let data = find(pdf, b"stream\n", len_end).unwrap() + 7;
        pdf[data..data + len].to_vec()
    }

    #[test]
    fn g4_round_trip_with_fax_and_mupdf() {
        let x = synthetic_bilevel(2480, 3508);
        assert!(decode_g4(&encode_g4(&x).unwrap(), 2480, 3508) == x);

        let dir = temp_dir("g4");
        let src = dir.join("page.png");
        write_png_gray(&src, &x);
        let out = dir.join("out.pdf");
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("G4"),
            QualityPreset::Balanced,
        )
        .unwrap();
        writer
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        writer.finish().unwrap();
        let rendered = render_gray(&out, 0, 300.0);
        assert_eq!(rendered.dimensions(), (2480, 3508));
        let mismatched = rendered
            .pixels()
            .zip(x.pixels())
            .filter(|(a, b)| a[0] != b[0])
            .count();
        assert_eq!(mismatched, 0, "MuPDF render differs from the page");
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn jpeg_embedded_as_is() {
        let dir = temp_dir("dct");
        let src = dir.join("page.jpg");
        write_jpeg_gray(&src, &gray_page(1240, 1754));
        for preset in [
            QualityPreset::Small,
            QualityPreset::Balanced,
            QualityPreset::High,
        ] {
            let out = dir.join(format!("{preset:?}.pdf"));
            let writer =
                ScanPdfWriter::create(out.to_string_lossy().into_owned(), meta("DCT"), preset)
                    .unwrap();
            writer
                .add_page(page(&src, PageEncoding::Jpeg), token())
                .unwrap();
            writer.finish().unwrap();
            let pdf = std::fs::read(&out).unwrap();
            let embedded = stream_with(&pdf, b"/DCTDecode");
            let expected = encode_page(&src, PageEncoding::Jpeg, preset, &CancelToken::default())
                .unwrap()
                .data;
            assert_eq!(
                estimate_page_bytes(
                    src.to_string_lossy().into_owned(),
                    PageEncoding::Jpeg,
                    preset
                )
                .unwrap(),
                embedded.len() as u64
            );
            assert!(embedded == expected, "{preset:?}: stream re-encoded");
            assert_eq!(&embedded[..2], &[0xFF, 0xD8]);
        }
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn preset_sets_embedded_resolution() {
        let dir = temp_dir("dpi");
        let src = dir.join("page.jpg");
        write_jpeg_gray(&src, &gray_page(1200, 1800));
        for (preset, w, h) in [
            (QualityPreset::Small, 600, 900),
            (QualityPreset::Balanced, 800, 1200),
            (QualityPreset::High, 1200, 1800),
        ] {
            let page =
                encode_page(&src, PageEncoding::Jpeg, preset, &CancelToken::default()).unwrap();
            assert_eq!((page.width, page.height), (w, h), "{preset:?}");
            assert_eq!(page.kind, ImageKind::JpegGray);
        }
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn mediabox_from_processed_pixels() {
        let dir = temp_dir("media");
        let src = dir.join("page.jpg");
        write_jpeg_gray(&src, &gray_page(2480, 3508));
        let bw = dir.join("page.png");
        write_png_gray(&bw, &synthetic_bilevel(2480, 3508));
        for preset in [
            QualityPreset::Small,
            QualityPreset::Balanced,
            QualityPreset::High,
        ] {
            let out = dir.join(format!("{preset:?}.pdf"));
            let writer =
                ScanPdfWriter::create(out.to_string_lossy().into_owned(), meta("Media"), preset)
                    .unwrap();
            writer
                .add_page(page(&src, PageEncoding::Jpeg), token())
                .unwrap();
            writer
                .add_page(page(&bw, PageEncoding::Bilevel), token())
                .unwrap();
            writer.finish().unwrap();
            let doc = Document::open(out.to_str().unwrap()).unwrap();
            for n in 0..2 {
                let b = doc.load_page(n).unwrap().bounds().unwrap();
                assert!(b.x0.abs() < 0.01 && b.y0.abs() < 0.01, "{preset:?}");
                assert!((b.x1 - 595.2).abs() < 0.01, "{preset:?} width {}", b.x1);
                assert!((b.y1 - 841.92).abs() < 0.01, "{preset:?} height {}", b.y1);
            }
            let pdf = std::fs::read(&out).unwrap();
            assert!(find(&pdf, b"/MediaBox [0 0 595.2 841.92]", 0).is_some());
        }
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn three_pages_open_in_mupdf_and_verify() {
        let dir = temp_dir("three");
        let gray = dir.join("gray.jpg");
        write_jpeg_gray(&gray, &gray_page(1240, 1754));
        let color = dir.join("color.jpg");
        let g = gray_page(1240, 1754);
        write_jpeg_rgb(
            &color,
            &RgbImage::from_fn(1240, 1754, |x, y| {
                let v = g.get_pixel(x, y)[0];
                Rgb([v, v.saturating_sub(20), v / 2 + 60])
            }),
        );
        let bw = dir.join("bw.png");
        write_png_gray(&bw, &synthetic_bilevel(1240, 1754));
        let out = dir.join("out.pdf");
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("Üç sayfa"),
            QualityPreset::Balanced,
        )
        .unwrap();
        let mut sum = 0;
        for (path, enc) in [
            (&gray, PageEncoding::Jpeg),
            (&color, PageEncoding::Jpeg),
            (&bw, PageEncoding::Bilevel),
        ] {
            let r = writer.add_page(page(path, enc), token()).unwrap();
            assert_eq!(r.pdf_pages, 1);
            assert!(!r.searchable);
            assert!(r.bytes > 0);
            sum += r.bytes;
        }
        let summary = writer.finish().unwrap();
        assert_eq!(summary.page_count, 3);
        assert_eq!(summary.searchable_pages, 0);
        assert_eq!(summary.bytes, std::fs::metadata(&out).unwrap().len());
        assert!(summary.bytes > sum);
        assert!(!part_path(&out).exists());
        let path = out.to_string_lossy().into_owned();
        verify_scan_pdf(path.clone(), 3).unwrap();
        assert!(matches!(
            verify_scan_pdf(path, 4),
            Err(ScanError::Pdf { .. })
        ));
        std::fs::remove_dir_all(dir).ok();
    }

    fn write_png_gray_alpha(path: &Path, img: &GrayImage) {
        let raw: Vec<u8> = img.as_raw().iter().flat_map(|&v| [v, 255]).collect();
        let mut out = Vec::new();
        PngEncoder::new(&mut out)
            .write_image(&raw, img.width(), img.height(), ExtendedColorType::La8)
            .unwrap();
        std::fs::write(path, out).unwrap();
    }

    fn write_png_gray16(path: &Path, img: &GrayImage) {
        let raw: Vec<u8> = img
            .as_raw()
            .iter()
            .flat_map(|&v| (u16::from(v) * 257).to_be_bytes())
            .collect();
        let mut out = Vec::new();
        PngEncoder::new(&mut out)
            .write_image(&raw, img.width(), img.height(), ExtendedColorType::L16)
            .unwrap();
        std::fs::write(path, out).unwrap();
    }

    fn write_pages(out: &Path, pages: &[PdfPageInput]) {
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("Sayfalar"),
            QualityPreset::Balanced,
        )
        .unwrap();
        for input in pages {
            writer.add_page(input.clone(), token()).unwrap();
        }
        writer.finish().unwrap();
    }

    #[test]
    fn verify_accepts_blank_first_page() {
        let dir = temp_dir("blank-first");
        let white = dir.join("white.png");
        write_png_gray(&white, &GrayImage::from_pixel(300, 400, Luma([255])));
        let text = dir.join("text.png");
        write_png_gray(&text, &synthetic_bilevel(300, 400));
        let out = dir.join("out.pdf");
        write_pages(
            &out,
            &[
                page(&white, PageEncoding::Bilevel),
                page(&white, PageEncoding::Bilevel),
                page(&text, PageEncoding::Bilevel),
            ],
        );
        verify_scan_pdf(out.to_string_lossy().into_owned(), 3).unwrap();
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn verify_rejects_document_with_only_blank_pages() {
        let dir = temp_dir("blank");
        let src = dir.join("white.png");
        write_png_gray(&src, &GrayImage::from_pixel(300, 400, Luma([255])));
        let out = dir.join("out.pdf");
        write_pages(
            &out,
            &[
                page(&src, PageEncoding::Bilevel),
                page(&src, PageEncoding::Bilevel),
            ],
        );
        assert!(matches!(
            verify_scan_pdf(out.to_string_lossy().into_owned(), 2),
            Err(ScanError::Pdf { .. })
        ));
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn gray_pages_with_alpha_or_16_bits_embed_as_gray() {
        let dir = temp_dir("gray-variants");
        let img = gray_page(600, 840);
        let la = dir.join("la.png");
        write_png_gray_alpha(&la, &img);
        let l16 = dir.join("l16.png");
        write_png_gray16(&l16, &img);
        let cancel = CancelToken::default();
        for src in [&la, &l16] {
            let encoded =
                encode_page(src, PageEncoding::Jpeg, QualityPreset::Balanced, &cancel).unwrap();
            assert_eq!(encoded.kind, ImageKind::JpegGray);
        }
        let out = dir.join("out.pdf");
        write_pages(
            &out,
            &[
                page(&la, PageEncoding::Jpeg),
                page(&l16, PageEncoding::Jpeg),
            ],
        );
        let bytes = std::fs::read(&out).unwrap();
        assert!(find(&bytes, b"/DeviceRGB", 0).is_none());
        verify_scan_pdf(out.to_string_lossy().into_owned(), 2).unwrap();
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn second_writer_for_the_same_path_is_rejected() {
        let dir = temp_dir("twice");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(400, 560));
        let out = dir.join("out.pdf");
        let path = out.to_string_lossy().into_owned();
        let first = ScanPdfWriter::create(path.clone(), meta("1"), QualityPreset::Small).unwrap();
        first
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        let second = ScanPdfWriter::create(path.clone(), meta("2"), QualityPreset::Small);
        assert!(matches!(second, Err(ScanError::InvalidInput { .. })));
        drop(second);
        assert!(part_path(&out).exists());
        first
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        assert_eq!(first.finish().unwrap().page_count, 2);
        verify_scan_pdf(path, 2).unwrap();
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn existing_output_is_never_replaced() {
        let dir = temp_dir("exists");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(400, 560));
        let out = dir.join("out.pdf");
        let path = out.to_string_lossy().into_owned();
        std::fs::write(&out, b"earlier export").unwrap();
        assert!(matches!(
            ScanPdfWriter::create(path.clone(), meta("A"), QualityPreset::Small),
            Err(ScanError::InvalidInput { .. })
        ));
        assert!(!part_path(&out).exists());
        std::fs::remove_file(&out).unwrap();

        // A file that appears at the output path while the export runs is
        // kept, and the export fails instead of replacing it.
        let writer = ScanPdfWriter::create(path.clone(), meta("B"), QualityPreset::Small).unwrap();
        writer
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        std::fs::write(&out, b"earlier export").unwrap();
        assert!(matches!(
            writer.finish(),
            Err(ScanError::InvalidInput { .. })
        ));
        assert_eq!(std::fs::read(&out).unwrap(), b"earlier export");
        assert!(!part_path(&out).exists());
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn sweep_removes_only_parts_of_dead_exports() {
        let dir = temp_dir("sweep");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(400, 560));
        let stale = dir.join("old.pdf.part");
        std::fs::write(&stale, b"%PDF-1.7 partial").unwrap();
        let other = dir.join("notes.part");
        std::fs::write(&other, b"not a pdf part").unwrap();
        let live_out = dir.join("live.pdf");
        let live = ScanPdfWriter::create(
            live_out.to_string_lossy().into_owned(),
            meta("L"),
            QualityPreset::Small,
        )
        .unwrap();
        live.add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();

        let removed = sweep_stale_parts(dir.to_string_lossy().into_owned()).unwrap();
        assert_eq!(removed, 1);
        assert!(!stale.exists());
        assert!(other.exists());
        assert!(src.exists());
        assert!(part_path(&live_out).exists());
        assert_eq!(live.finish().unwrap().page_count, 1);
        assert!(matches!(
            sweep_stale_parts(dir.join("missing").to_string_lossy().into_owned()),
            Ok(0)
        ));
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn abort_does_not_wait_for_a_page_being_encoded() {
        let dir = temp_dir("abort-busy");
        let src = dir.join("gray.png");
        write_png_gray(&src, &gray_page(2480, 3508));
        let started = std::time::Instant::now();
        estimate_page_bytes(
            src.to_string_lossy().into_owned(),
            PageEncoding::Jpeg,
            QualityPreset::High,
        )
        .unwrap();
        let encode_time = started.elapsed();

        let out = dir.join("out.pdf");
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("Busy"),
            QualityPreset::High,
        )
        .unwrap();
        let worker = {
            let writer = Arc::clone(&writer);
            let input = page(&src, PageEncoding::Jpeg);
            std::thread::spawn(move || writer.add_page(input, token()))
        };
        std::thread::sleep(encode_time / 4);
        let abort_started = std::time::Instant::now();
        writer.abort();
        let abort_time = abort_started.elapsed();
        let result = worker.join().unwrap();

        // The abort lands while the page is being encoded: it returns at
        // once, the page is refused and nothing remains on disk.
        assert!(
            matches!(result, Err(ScanError::InvalidInput { .. })),
            "{result:?}"
        );
        assert!(
            abort_time < encode_time / 2,
            "abort took {abort_time:?}, encoding takes {encode_time:?}"
        );
        assert!(!part_path(&out).exists());
        assert!(!out.exists());
        std::fs::remove_dir_all(dir).ok();
    }

    /// Inserts an APP1 Exif segment with camera and GPS tags after SOI.
    fn with_exif(jpeg: Vec<u8>) -> Vec<u8> {
        let payload = b"Exif\0\0MM\0*\0\0\0\x08Make=Phone Model=X GPSLatitude=41.0 XMP";
        let len = (payload.len() + 2) as u16;
        let mut out = Vec::with_capacity(jpeg.len() + payload.len() + 4);
        out.extend_from_slice(&jpeg[..2]);
        out.extend_from_slice(&[0xFF, 0xE1]);
        out.extend_from_slice(&len.to_be_bytes());
        out.extend_from_slice(payload);
        out.extend_from_slice(&jpeg[2..]);
        out
    }

    #[test]
    fn metadata_has_no_forbidden_fields() {
        let dir = temp_dir("meta").join("gizlidizin");
        std::fs::create_dir_all(&dir).unwrap();
        let src = dir.join("orig_1.jpg");
        write_jpeg_gray(&src, &gray_page(400, 560));
        let tagged = with_exif(std::fs::read(&src).unwrap());
        std::fs::write(&src, tagged).unwrap();
        assert!(ImageReader::open(&src).unwrap().decode().is_ok());

        let out = dir.join("out.pdf");
        let title = "Tarama 23 Ara 2026 14.05 — Çğış";
        let mut m = meta(title);
        m.subject = Some("Taranmış belge".to_string());
        let writer =
            ScanPdfWriter::create(out.to_string_lossy().into_owned(), m, QualityPreset::High)
                .unwrap();
        let mut input = page(&src, PageEncoding::Jpeg);
        input.verified = true;
        input.recognizer = Some("latin-v5".to_string());
        writer.add_page(input, token()).unwrap();
        writer.finish().unwrap();

        let pdf = std::fs::read(&out).unwrap();
        for forbidden in [
            &b"gizlidizin"[..],
            b"orig_1",
            b"Exif",
            b"GPS",
            b"Make",
            b"Model",
            b"/Author",
            b"XMP",
        ] {
            assert!(
                find(&pdf, forbidden, 0).is_none(),
                "{}",
                String::from_utf8_lossy(forbidden)
            );
        }
        for required in [
            &b"/Producer (OkumaHane)"[..],
            b"/CreationDate (D:20261223140500Z)",
            b"/OkumaHaneOrigin",
            b"/OkumaHaneMode /Image",
            b"/OkumaHaneVerified true",
            b"/OkumaHaneRecognizer",
        ] {
            assert!(
                find(&pdf, required, 0).is_some(),
                "{}",
                String::from_utf8_lossy(required)
            );
        }
        let doc = Document::open(out.to_str().unwrap()).unwrap();
        assert_eq!(doc.metadata(MetadataName::Title).unwrap(), title);
        assert_eq!(
            doc.metadata(MetadataName::Subject).unwrap(),
            "Taranmış belge"
        );
        assert_eq!(doc.metadata(MetadataName::Producer).unwrap(), "OkumaHane");
        std::fs::remove_dir_all(dir.parent().unwrap()).ok();
    }

    #[test]
    fn pdf_date_is_utc() {
        assert_eq!(pdf_date(0), "D:19700101000000Z");
        assert_eq!(pdf_date(1_798_034_700), "D:20261223140500Z");
        assert_eq!(pdf_date(951_782_400), "D:20000229000000Z");
        assert_eq!(pdf_date(-1), "D:19691231235959Z");
    }

    #[test]
    fn abort_and_drop_remove_part() {
        let dir = temp_dir("abort");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(400, 560));
        let out = dir.join("out.pdf");
        let part = part_path(&out);

        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("A"),
            QualityPreset::Small,
        )
        .unwrap();
        writer
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        assert!(part.exists());
        writer.abort();
        assert!(!part.exists());
        assert!(!out.exists());
        writer.abort();
        assert!(matches!(
            writer.add_page(page(&src, PageEncoding::Bilevel), token()),
            Err(ScanError::InvalidInput { .. })
        ));
        assert!(matches!(
            writer.finish(),
            Err(ScanError::InvalidInput { .. })
        ));

        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("B"),
            QualityPreset::Small,
        )
        .unwrap();
        writer
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        assert!(part.exists());
        drop(writer);
        assert!(!part.exists());
        assert!(!out.exists());
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn cancelled_add_page_keeps_writer_abortable() {
        let dir = temp_dir("cancel");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(400, 560));
        let out = dir.join("out.pdf");
        let part = part_path(&out);
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("C"),
            QualityPreset::Balanced,
        )
        .unwrap();
        let cancelled = token();
        cancelled.cancel();
        assert!(matches!(
            writer.add_page(page(&src, PageEncoding::Bilevel), cancelled),
            Err(ScanError::Cancelled)
        ));
        assert!(part.exists());
        writer.abort();
        assert!(!part.exists());

        // A cancelled page leaves the document intact: later pages still
        // produce a valid file.
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("D"),
            QualityPreset::Balanced,
        )
        .unwrap();
        let cancelled = token();
        cancelled.cancel();
        assert!(
            writer
                .add_page(page(&src, PageEncoding::Bilevel), cancelled)
                .is_err()
        );
        writer
            .add_page(page(&src, PageEncoding::Bilevel), token())
            .unwrap();
        assert_eq!(writer.finish().unwrap().page_count, 1);
        verify_scan_pdf(out.to_string_lossy().into_owned(), 1).unwrap();
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn text_mode_and_empty_documents_are_rejected() {
        let dir = temp_dir("modes");
        let src = dir.join("bw.png");
        write_png_gray(&src, &synthetic_bilevel(200, 280));
        let out = dir.join("out.pdf");
        let writer = ScanPdfWriter::create(
            out.to_string_lossy().into_owned(),
            meta("M"),
            QualityPreset::Balanced,
        )
        .unwrap();
        let mut input = page(&src, PageEncoding::Bilevel);
        input.mode = PdfPageMode::Text;
        assert!(matches!(
            writer.add_page(input, token()),
            Err(ScanError::InvalidInput { .. })
        ));
        assert!(matches!(
            writer.finish(),
            Err(ScanError::InvalidInput { .. })
        ));
        assert!(part_path(&out).exists());
        writer.abort();
        let mut bad = meta("O");
        bad.origin = "camera".to_string();
        assert!(matches!(
            ScanPdfWriter::create(
                out.to_string_lossy().into_owned(),
                bad,
                QualityPreset::Balanced
            ),
            Err(ScanError::InvalidInput { .. })
        ));
        std::fs::remove_dir_all(dir).ok();
    }

    /// Fails every write once `limit` bytes have passed through.
    struct FailAfter {
        inner: BufWriter<File>,
        left: usize,
    }

    impl Write for FailAfter {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            if buf.len() > self.left {
                return Err(io::Error::new(io::ErrorKind::StorageFull, "disk full"));
            }
            self.left -= buf.len();
            self.inner.write(buf)
        }

        fn flush(&mut self) -> io::Result<()> {
            self.inner.flush()
        }
    }

    impl PdfSink for FailAfter {
        fn sync(&mut self) -> io::Result<()> {
            self.inner.sync()
        }
    }

    #[test]
    fn writer_io_error_removes_part() {
        let dir = temp_dir("io");
        let src = dir.join("gray.jpg");
        write_jpeg_gray(&src, &gray_page(600, 840));
        let out = dir.join("out.pdf");
        let part = part_path(&out);
        let writer = ScanPdfWriter::create_with_sink(
            out.to_string_lossy().into_owned(),
            meta("IO"),
            QualityPreset::Balanced,
            |inner| Box::new(FailAfter { inner, left: 4096 }),
        )
        .unwrap();
        assert!(part.exists());
        assert!(matches!(
            writer.add_page(page(&src, PageEncoding::Jpeg), token()),
            Err(ScanError::Io { .. })
        ));
        assert!(!part.exists());
        assert!(!out.exists());
        assert!(matches!(
            writer.finish(),
            Err(ScanError::InvalidInput { .. })
        ));
        std::fs::remove_dir_all(dir).ok();
    }

    #[test]
    fn stream_records_offsets() {
        let mut s = PdfStream::new(Vec::new()).unwrap();
        let a = s.reserve();
        let b = s.reserve();
        s.object(b, b"<< >>").unwrap();
        s.object(a, b"<< /Type /Catalog >>").unwrap();
        let header = 15;
        let bytes = s.finish(a, b).unwrap();
        let text = String::from_utf8_lossy(&bytes);
        assert!(text.starts_with("%PDF-1.7\n"));
        assert!(text.contains(&format!("{header:010} 00000 n \n")));
        assert!(text.ends_with("%%EOF\n"));
        assert!(PdfStream::new(Vec::new()).unwrap().object(9, b"").is_err());
    }

    #[test]
    fn numbers_have_no_trailing_zeros() {
        assert_eq!(num(595.2), "595.2");
        assert_eq!(num(841.92), "841.92");
        assert_eq!(num(72.0), "72");
        assert_eq!(num(points(2480)), "595.2");
        assert_eq!(num(-0.0), "0");
        assert_eq!(num(-0.00001), "0");
        assert_eq!(num(-0.5), "-0.5");
    }

    mod text_layer {
        use super::*;
        use crate::scan::recognized::{RecognizedLine, RecognizedWord, TextDirection, WordLevel};
        use mupdf::text_page::TextPageFlags;
        use translator::doc_align::{DocumentPoint, DocumentQuad};

        /// Points per processed-page pixel.
        const PT: f32 = 72.0 / 300.0;
        const PAGE_W: u32 = 1200;
        const PAGE_H: u32 = 900;

        fn rect_quad(x0: f32, y0: f32, x1: f32, y1: f32) -> DocumentQuad {
            DocumentQuad::from_corners(
                [(x0, y0), (x1, y0), (x1, y1), (x0, y1)].map(|(x, y)| DocumentPoint { x, y }),
            )
        }

        /// A `w` × `h` box centred on `(cx, cy)`, turned `deg` degrees
        /// clockwise on screen (image y points down).
        fn turned_quad(cx: f32, cy: f32, w: f32, h: f32, deg: f32) -> DocumentQuad {
            let (s, c) = deg.to_radians().sin_cos();
            let at = |dx: f32, dy: f32| DocumentPoint {
                x: cx + dx * c - dy * s,
                y: cy + dx * s + dy * c,
            };
            let (hw, hh) = (w / 2.0, h / 2.0);
            DocumentQuad::from_corners([at(-hw, -hh), at(hw, -hh), at(hw, hh), at(-hw, hh)])
        }

        fn word(text: &str, quad: DocumentQuad, level: WordLevel) -> RecognizedWord {
            RecognizedWord {
                text: text.to_string(),
                quad,
                confidence: 0.9,
                level,
            }
        }

        fn line(words: Vec<RecognizedWord>, direction: TextDirection) -> RecognizedLine {
            let quad = words.first().map(|w| w.quad.clone()).expect("a word");
            RecognizedLine {
                words,
                direction,
                script: "latin".into(),
                line_confidence: 0.9,
                quad,
            }
        }

        fn recognized(lines: Vec<RecognizedLine>) -> RecognizedPage {
            RecognizedPage {
                recognizer_id: "printed-ppocr".into(),
                recognizer_version: "test".into(),
                width: PAGE_W,
                height: PAGE_H,
                lines,
            }
        }

        /// Words laid out left to right on one line from `x`, each `w` px
        /// wide with `gap` px between them.
        fn row(texts: &[&str], x: f32, y: f32, w: f32, h: f32, gap: f32) -> Vec<RecognizedWord> {
            texts
                .iter()
                .enumerate()
                .map(|(i, t)| {
                    let x0 = x + i as f32 * (w + gap);
                    word(t, rect_quad(x0, y, x0 + w, y + h), WordLevel::Ok)
                })
                .collect()
        }

        struct Written {
            dir: PathBuf,
            out: PathBuf,
            pages: Vec<PageWriteResult>,
            summary: PdfWriteSummary,
        }

        impl Drop for Written {
            fn drop(&mut self) {
                std::fs::remove_dir_all(&self.dir).ok();
            }
        }

        /// Writes one PDF page per entry from the same processed page.
        fn write(tag: &str, pages: Vec<(PdfPageMode, Option<RecognizedPage>)>) -> Written {
            let dir = temp_dir(tag);
            let src = dir.join("page.png");
            write_png_gray(&src, &synthetic_bilevel(PAGE_W, PAGE_H));
            let out = dir.join("out.pdf");
            let writer = ScanPdfWriter::create(
                out.to_string_lossy().into_owned(),
                meta("T"),
                QualityPreset::Balanced,
            )
            .unwrap();
            let pages = pages
                .into_iter()
                .map(|(mode, rec)| {
                    let mut input = page(&src, PageEncoding::Bilevel);
                    input.mode = mode;
                    input.recognized = rec;
                    writer.add_page(input, token()).unwrap()
                })
                .collect();
            let summary = writer.finish().unwrap();
            Written {
                dir,
                out,
                pages,
                summary,
            }
        }

        fn hybrid(tag: &str, rec: RecognizedPage) -> Written {
            write(tag, vec![(PdfPageMode::Hybrid, Some(rec))])
        }

        /// Characters of the first page, line by line, with their quads.
        fn chars(path: &Path, flags: TextPageFlags) -> Vec<Vec<(char, mupdf::Quad)>> {
            chars_at(path, 0, flags)
        }

        fn chars_at(
            path: &Path,
            page_no: i32,
            flags: TextPageFlags,
        ) -> Vec<Vec<(char, mupdf::Quad)>> {
            let doc = Document::open(path.to_str().unwrap()).unwrap();
            let text_page = doc.load_page(page_no).unwrap().to_text_page(flags).unwrap();
            let mut lines = Vec::new();
            for block in text_page.blocks() {
                for l in block.lines() {
                    lines.push(
                        l.chars()
                            .filter_map(|c| c.char().map(|ch| (ch, c.quad())))
                            .collect(),
                    );
                }
            }
            lines
        }

        fn text(path: &Path, flags: TextPageFlags) -> String {
            text_at(path, 0, flags)
        }

        fn text_at(path: &Path, page_no: i32, flags: TextPageFlags) -> String {
            chars_at(path, page_no, flags)
                .iter()
                .map(|l| l.iter().map(|(c, _)| *c).collect::<String>())
                .collect::<Vec<_>>()
                .join("\n")
        }

        /// Extracted words with the bounding box `[x0, y0, x1, y1]` of their
        /// character quads, in points with a top-left origin.
        fn words(path: &Path) -> Vec<(String, [f32; 4])> {
            let mut out = Vec::new();
            for l in chars(path, TextPageFlags::ACCURATE_BBOXES) {
                let mut current: Option<(String, [f32; 4])> = None;
                for (c, q) in l.into_iter().chain([(
                    ' ',
                    mupdf::Quad::new(
                        mupdf::Point::new(0.0, 0.0),
                        mupdf::Point::new(0.0, 0.0),
                        mupdf::Point::new(0.0, 0.0),
                        mupdf::Point::new(0.0, 0.0),
                    ),
                )]) {
                    if c.is_whitespace() {
                        out.extend(current.take());
                        continue;
                    }
                    let (text, b) = current.get_or_insert_with(|| {
                        (String::new(), [f32::MAX, f32::MAX, f32::MIN, f32::MIN])
                    });
                    text.push(c);
                    for p in [q.ul, q.ur, q.ll, q.lr] {
                        b[0] = b[0].min(p.x);
                        b[1] = b[1].min(p.y);
                        b[2] = b[2].max(p.x);
                        b[3] = b[3].max(p.y);
                    }
                }
            }
            out
        }

        fn quad_box_pt(q: &DocumentQuad) -> [f32; 4] {
            let mut b = [f32::MAX, f32::MAX, f32::MIN, f32::MIN];
            for p in q.corners() {
                b[0] = b[0].min(p.x * PT);
                b[1] = b[1].min(p.y * PT);
                b[2] = b[2].max(p.x * PT);
                b[3] = b[3].max(p.y * PT);
            }
            b
        }

        fn iou(a: [f32; 4], b: [f32; 4]) -> f32 {
            let w = (a[2].min(b[2]) - a[0].max(b[0])).max(0.0);
            let h = (a[3].min(b[3]) - a[1].max(b[1])).max(0.0);
            let inter = w * h;
            let area = |r: [f32; 4]| (r[2] - r[0]) * (r[3] - r[1]);
            inter / (area(a) + area(b) - inter)
        }

        #[test]
        fn turkish_text_round_trips_through_mupdf() {
            let input = ["ılık", "İstanbul", "ŞĞÜÇÖ", "çarşıya"];
            let rec = recognized(vec![line(
                row(&input, 60.0, 100.0, 220.0, 60.0, 40.0),
                TextDirection::Ltr,
            )]);
            let w = hybrid("tr", rec);
            let extracted = text(&w.out, TextPageFlags::ACCURATE_BBOXES);
            assert_eq!(extracted.trim(), "ılık İstanbul ŞĞÜÇÖ çarşıya");
            assert!(extracted.contains('\u{0131}') && extracted.contains('\u{0130}'));
            assert!(!extracted.contains("Istanbul") && !extracted.contains("i\u{0307}"));
        }

        #[test]
        fn words_extract_separately() {
            let rec = recognized(vec![line(
                row(&["Bugün", "sabah"], 100.0, 200.0, 300.0, 70.0, 60.0),
                TextDirection::Ltr,
            )]);
            let w = hybrid("sep", rec);
            assert_eq!(
                text(&w.out, TextPageFlags::ACCURATE_BBOXES).trim(),
                "Bugün sabah"
            );
            // The space is a character of the layer, not one a reader infers
            // from the gap.
            assert_eq!(
                text(
                    &w.out,
                    TextPageFlags::ACCURATE_BBOXES | TextPageFlags::INHIBIT_SPACES
                )
                .trim(),
                "Bugün sabah"
            );
        }

        #[test]
        fn unreadable_word_absent_from_layer() {
            let mut words = row(&["bir", "xq#", "kelime"], 100.0, 200.0, 200.0, 60.0, 40.0);
            words[1].level = WordLevel::Unreadable;
            let w = hybrid("unread", recognized(vec![line(words, TextDirection::Ltr)]));
            assert_eq!(
                text(&w.out, TextPageFlags::ACCURATE_BBOXES).trim(),
                "bir kelime"
            );
        }

        #[test]
        fn extracted_word_boxes_match_ocr_boxes() {
            let straight = row(&["Bugün", "sabah"], 100.0, 200.0, 300.0, 70.0, 60.0);
            let tilted = vec![
                word(
                    "erken",
                    turned_quad(300.0, 500.0, 280.0, 70.0, 2.0),
                    WordLevel::Ok,
                ),
                word(
                    "kalktım",
                    // Next along the same 2° baseline.
                    turned_quad(
                        300.0 + 360.0 * 2f32.to_radians().cos(),
                        500.0 + 360.0 * 2f32.to_radians().sin(),
                        380.0,
                        70.0,
                        2.0,
                    ),
                    WordLevel::Ok,
                ),
            ];
            let input: Vec<RecognizedWord> = straight.iter().chain(&tilted).cloned().collect();
            let rec = recognized(vec![
                line(straight, TextDirection::Ltr),
                line(tilted, TextDirection::Ltr),
            ]);
            let w = hybrid("boxes", rec);
            let found = words(&w.out);
            assert_eq!(
                found.iter().map(|(t, _)| t.as_str()).collect::<Vec<_>>(),
                ["Bugün", "sabah", "erken", "kalktım"]
            );
            for (want, (text, got)) in input.iter().zip(&found) {
                let expected = quad_box_pt(&want.quad);
                let overlap = iou(expected, *got);
                assert!(
                    overlap >= 0.8,
                    "{text}: IoU {overlap:.3}, expected {expected:?}, extracted {got:?}"
                );
            }
        }

        #[test]
        fn render_is_pixel_identical_with_and_without_layer() {
            let rec = recognized(vec![line(
                row(
                    &["Bugün", "sabah", "çarşıya"],
                    100.0,
                    200.0,
                    300.0,
                    70.0,
                    60.0,
                ),
                TextDirection::Ltr,
            )]);
            let w = write(
                "pix",
                vec![(PdfPageMode::Image, None), (PdfPageMode::Hybrid, Some(rec))],
            );
            assert_eq!(
                w.pages.iter().map(|p| p.searchable).collect::<Vec<_>>(),
                [false, true]
            );
            let image = render_gray(&w.out, 0, 150.0);
            let hybrid = render_gray(&w.out, 1, 150.0);
            assert_eq!(image.dimensions(), hybrid.dimensions());
            assert!(image == hybrid, "the text layer changed rendered pixels");
        }

        #[test]
        fn arabic_rtl_word_round_trips_in_logical_order() {
            let mut l = line(
                vec![word(
                    "كتاب",
                    rect_quad(400.0, 300.0, 700.0, 380.0),
                    WordLevel::Ok,
                )],
                TextDirection::Rtl,
            );
            l.script = "arabic".into();
            let w = hybrid("rtl", recognized(vec![l]));
            assert_eq!(text(&w.out, TextPageFlags::ACCURATE_BBOXES).trim(), "كتاب");
        }

        /// One right-to-left line whose words, in logical order, sit from
        /// the right end of the line leftwards.
        fn rtl_line(words: &[&str]) -> RecognizedLine {
            let mut placed: Vec<RecognizedWord> = row(words, 100.0, 300.0, 250.0, 80.0, 60.0);
            placed.reverse();
            for (w, text) in placed.iter_mut().zip(words) {
                w.text = text.to_string();
            }
            let mut l = line(placed, TextDirection::Rtl);
            l.script = "arabic".into();
            l
        }

        #[test]
        fn multi_word_rtl_line_extracts_as_one_line_in_logical_order() {
            let w = hybrid("rtl2", recognized(vec![rtl_line(&["كتاب", "جديد"])]));
            assert_eq!(
                text(&w.out, TextPageFlags::ACCURATE_BBOXES).trim(),
                "كتاب جديد"
            );
        }

        /// Digit and Latin runs keep their own order and stay on the
        /// Arabic line. MuPDF lists the runs of a mixed line from left to
        /// right (it applies no right-to-left base direction to the line),
        /// so only the runs, not their order, are checked here; readers
        /// with a full bidi pass give the logical order.
        #[test]
        fn digits_and_latin_in_rtl_line_keep_their_order() {
            for (tag, words, runs) in [
                ("rtl-year", vec!["سنة", "1290"], vec!["1290", "سنة"]),
                ("rtl-latin", vec!["ملف", "PDF"], vec!["PDF", "ملف"]),
                (
                    "rtl-three",
                    vec!["كتاب", "سنة", "1290"],
                    vec!["1290", "كتاب سنة"],
                ),
            ] {
                let w = hybrid(tag, recognized(vec![rtl_line(&words)]));
                let extracted = text(&w.out, TextPageFlags::ACCURATE_BBOXES);
                let extracted = extracted.trim();
                assert!(!extracted.contains('\n'), "{tag}: {extracted:?}");
                for run in &runs {
                    assert!(extracted.contains(run), "{tag}: {run} in {extracted:?}");
                }
                assert!(!extracted.contains("0921") && !extracted.contains("FDP"));
            }
            let w = hybrid("rtl-mixed", recognized(vec![rtl_line(&["سنة1290"])]));
            let extracted = text(&w.out, TextPageFlags::ACCURATE_BBOXES);
            assert!(
                extracted.contains("1290") && extracted.contains("سنة"),
                "{extracted:?}"
            );
        }

        #[test]
        fn hybrid_without_words_falls_back_to_image() {
            let mut unreadable = row(&["xq"], 100.0, 200.0, 200.0, 60.0, 0.0);
            unreadable[0].level = WordLevel::Unreadable;
            let mut other_size = recognized(vec![line(
                row(&["kelime"], 100.0, 200.0, 200.0, 60.0, 0.0),
                TextDirection::Ltr,
            )]);
            other_size.width = PAGE_W * 2;
            other_size.height = PAGE_H * 2;
            let w = write(
                "fallback",
                vec![
                    (PdfPageMode::Hybrid, None),
                    (
                        PdfPageMode::Hybrid,
                        Some(recognized(vec![line(unreadable, TextDirection::Ltr)])),
                    ),
                    (PdfPageMode::Hybrid, Some(recognized(Vec::new()))),
                    (PdfPageMode::Hybrid, Some(other_size)),
                ],
            );
            assert!(w.pages.iter().all(|p| !p.searchable));
            assert_eq!(w.summary.searchable_pages, 0);
            let bytes = std::fs::read(&w.out).unwrap();
            let pdf = String::from_utf8_lossy(&bytes);
            assert_eq!(pdf.matches("/OkumaHaneMode /Image").count(), 4);
            assert!(!pdf.contains("/Font"), "no font without a text layer");
            for page in 0..4 {
                assert_eq!(text_at(&w.out, page, TextPageFlags::ACCURATE_BBOXES), "");
            }
        }

        #[test]
        fn font_is_written_once_per_document() {
            let rec = || {
                recognized(vec![line(
                    row(&["iki", "sayfa"], 100.0, 200.0, 200.0, 60.0, 40.0),
                    TextDirection::Ltr,
                )])
            };
            let w = write(
                "font",
                vec![
                    (PdfPageMode::Hybrid, Some(rec())),
                    (PdfPageMode::Hybrid, Some(rec())),
                ],
            );
            assert_eq!(w.summary.searchable_pages, 2);
            let bytes = std::fs::read(&w.out).unwrap();
            let pdf = String::from_utf8_lossy(&bytes);
            assert_eq!(pdf.matches("/FontFile2").count(), 1);
            assert_eq!(pdf.matches("/OkumaHaneMode /Hybrid").count(), 2);
            verify_scan_pdf(w.out.to_string_lossy().into_owned(), 2).unwrap();
        }
    }

    mod text_mode {
        use super::*;
        use crate::scan::fonts::{TEXT_FONT_CANDIDATES, tests::host_font, text_mode_font_from};
        use mupdf::TextPageFlags;

        const W: u32 = 2480;
        const H: u32 = 3508;

        fn text_of(path: &Path, page_no: i32) -> String {
            let doc = Document::open(path.to_str().unwrap()).unwrap();
            let page = doc.load_page(page_no).unwrap();
            let text = page.to_text_page(TextPageFlags::empty()).unwrap();
            let mut out = String::new();
            for block in text.blocks() {
                for line in block.lines() {
                    for c in line.chars() {
                        out.push(c.char().unwrap_or(' '));
                    }
                    out.push(' ');
                }
            }
            out.split_whitespace().collect::<Vec<_>>().join(" ")
        }

        fn text_meta(font: Option<String>, glyphs: &str) -> PdfMeta {
            let mut m = meta("Mektup");
            m.origin = "handwriting".to_string();
            m.text_font = font;
            m.text_glyphs = Some(glyphs.to_string());
            m
        }

        fn text_page(src: &Path, paragraphs: &[&str], append: bool) -> PdfPageInput {
            let mut input = page(src, PageEncoding::Bilevel);
            input.mode = PdfPageMode::Text;
            input.verified = true;
            input.text_paragraphs = paragraphs.iter().map(|p| p.to_string()).collect();
            input.append_original = append;
            input
        }

        struct Doc {
            dir: PathBuf,
            src: PathBuf,
            out: PathBuf,
        }

        impl Drop for Doc {
            fn drop(&mut self) {
                std::fs::remove_dir_all(&self.dir).ok();
            }
        }

        fn doc(tag: &str) -> Doc {
            let dir = temp_dir(tag);
            let src = dir.join("page.png");
            write_png_gray(&src, &synthetic_bilevel(W, H));
            let out = dir.join("out.pdf");
            Doc { dir, src, out }
        }

        fn create(d: &Doc, m: PdfMeta) -> Arc<ScanPdfWriter> {
            ScanPdfWriter::create(
                d.out.to_string_lossy().into_owned(),
                m,
                QualityPreset::Balanced,
            )
            .unwrap()
        }

        #[test]
        fn text_mode_extracts_verified_text_in_order() {
            let d = doc("text-order");
            let paragraphs = [
                "Sevgili annem, bugün çarşıya gittik.",
                "Öğleden sonra İzmir'e döndük; yağmur şiddetliydi.",
            ];
            let writer = create(&d, text_meta(Some(host_font()), &paragraphs.concat()));
            let result = writer
                .add_page(text_page(&d.src, &paragraphs, false), token())
                .unwrap();
            assert_eq!(result.pdf_pages, 1);
            assert!(result.searchable);
            let summary = writer.finish().unwrap();
            assert_eq!(summary.page_count, 1);
            assert_eq!(summary.searchable_pages, 1);
            assert_eq!(text_of(&d.out, 0), paragraphs.join(" "));
            let bytes = std::fs::read(&d.out).unwrap();
            let pdf = String::from_utf8_lossy(&bytes);
            assert!(pdf.contains("/OkumaHaneMode /Text /OkumaHaneVerified true"));
            // The page keeps the processed page's size: 2480 x 3508 px at 300 dpi.
            assert!(
                pdf.contains("/MediaBox [0 0 595.2 841.92]"),
                "{}",
                &pdf[..400.min(pdf.len())]
            );
            // Visible text: the page renders dark pixels where the image page would be blank.
            let rendered = render_gray(&d.out, 0, 100.0);
            assert!(rendered.pixels().any(|p| p[0] < 100));
        }

        #[test]
        fn text_mode_followed_by_original_page_when_appended() {
            let d = doc("text-append");
            let writer = create(&d, text_meta(Some(host_font()), "Kısa bir not."));
            let result = writer
                .add_page(text_page(&d.src, &["Kısa bir not."], true), token())
                .unwrap();
            assert_eq!(result.pdf_pages, 2);
            let summary = writer.finish().unwrap();
            assert_eq!(summary.page_count, 2);
            assert_eq!(text_of(&d.out, 0), "Kısa bir not.");
            assert_eq!(text_of(&d.out, 1), "");
            let bytes = std::fs::read(&d.out).unwrap();
            let pdf = String::from_utf8_lossy(&bytes);
            assert_eq!(pdf.matches("/OkumaHaneMode /Text").count(), 1);
            assert_eq!(pdf.matches("/OkumaHaneMode /Image").count(), 1);
            assert_eq!(pdf.matches("/CCITTFaxDecode").count(), 1);
            verify_scan_pdf(d.out.to_string_lossy().into_owned(), 2).unwrap();
        }

        #[test]
        fn text_mode_refused_without_font() {
            let d = doc("text-nofont");
            let font = text_mode_font_from(&["/nonexistent/Roboto-Regular.ttf"]);
            assert_eq!(font, None);
            let writer = create(&d, text_meta(font, "Metin"));
            assert!(matches!(
                writer.add_page(text_page(&d.src, &["Metin"], true), token()),
                Err(ScanError::InvalidInput { .. })
            ));
            // The document is unchanged and still takes an image page.
            writer
                .add_page(page(&d.src, PageEncoding::Bilevel), token())
                .unwrap();
            assert_eq!(writer.finish().unwrap().page_count, 1);
            // The device candidates are the permitted system fonts only.
            assert!(
                TEXT_FONT_CANDIDATES
                    .iter()
                    .all(|p| p.starts_with("/system/fonts/"))
            );
        }

        #[test]
        fn text_page_with_unprepared_characters_or_no_text_is_refused() {
            let d = doc("text-unprepared");
            let writer = create(&d, text_meta(Some(host_font()), "abc"));
            assert!(matches!(
                writer.add_page(text_page(&d.src, &["abç"], false), token()),
                Err(ScanError::InvalidInput { .. })
            ));
            assert!(matches!(
                writer.add_page(text_page(&d.src, &["  "], false), token()),
                Err(ScanError::InvalidInput { .. })
            ));
            writer
                .add_page(text_page(&d.src, &["cab"], false), token())
                .unwrap();
            assert_eq!(writer.finish().unwrap().page_count, 1);
            assert_eq!(text_of(&d.out, 0), "cab");
        }

        #[test]
        fn text_page_with_a_character_the_font_lacks_is_refused() {
            let d = doc("text-uncovered");
            // U+1F600 and U+E000 (private use) are in no text font.
            let writer = create(&d, text_meta(Some(host_font()), "abc\u{1F600}\u{E000}"));
            for text in ["ab\u{1F600}", "c\u{E000}"] {
                assert!(matches!(
                    writer.add_page(text_page(&d.src, &[text], false), token()),
                    Err(ScanError::InvalidInput { .. })
                ));
            }
            writer
                .add_page(text_page(&d.src, &["cab"], false), token())
                .unwrap();
            assert_eq!(writer.finish().unwrap().page_count, 1);
            assert_eq!(text_of(&d.out, 0), "cab");
        }

        #[test]
        fn text_font_objects_written_once_for_many_pages() {
            let d = doc("text-once");
            // 'Ğ' and 'ş' appear only on the third page.
            let pages = [
                vec!["Birinci sayfa."],
                vec!["İkinci sayfa."],
                vec!["Ğ harfi ve şapka."],
            ];
            let all: String = pages.iter().flatten().copied().collect();
            let writer = create(&d, text_meta(Some(host_font()), &all));
            for paragraphs in &pages {
                writer
                    .add_page(text_page(&d.src, paragraphs, false), token())
                    .unwrap();
            }
            // A hybrid page beside them keeps its own glyphless font.
            let mut hybrid = page(&d.src, PageEncoding::Bilevel);
            hybrid.mode = PdfPageMode::Hybrid;
            writer.add_page(hybrid, token()).unwrap();
            assert_eq!(writer.finish().unwrap().page_count, 4);
            let bytes = std::fs::read(&d.out).unwrap();
            let pdf = String::from_utf8_lossy(&bytes);
            assert_eq!(
                pdf.matches("/FontFile2").count(),
                1,
                "one embedded text font"
            );
            assert_eq!(pdf.matches("/Subtype /Type0").count(), 1);
            for (i, paragraphs) in pages.iter().enumerate() {
                assert_eq!(text_of(&d.out, i as i32), paragraphs.join(" "));
            }
            // The embedded font is a subset of the font file.
            let font_bytes = std::fs::metadata(host_font()).unwrap().len();
            let at = pdf.find("/Length1 ").unwrap() + 9;
            let embedded: u64 = pdf[at..]
                .split(|c: char| !c.is_ascii_digit())
                .next()
                .unwrap()
                .parse()
                .unwrap();
            assert!(embedded < font_bytes / 4, "{embedded} vs {font_bytes}");
        }

        #[test]
        fn unverified_subject_written_when_given() {
            let d = doc("subject");
            let mut m = text_meta(None, "");
            m.subject =
                Some("Metin katmanı otomatik el yazısı tanımadır; doğrulanmadı.".to_string());
            let writer = create(&d, m);
            writer
                .add_page(page(&d.src, PageEncoding::Bilevel), token())
                .unwrap();
            writer.finish().unwrap();
            let doc = Document::open(d.out.to_str().unwrap()).unwrap();
            assert_eq!(
                doc.metadata(MetadataName::Subject).unwrap(),
                "Metin katmanı otomatik el yazısı tanımadır; doğrulanmadı."
            );
            let d2 = doc_without_subject();
            let doc2 = Document::open(d2.out.to_str().unwrap()).unwrap();
            assert_eq!(doc2.metadata(MetadataName::Subject).unwrap(), "");
        }

        fn doc_without_subject() -> Doc {
            let d = doc("nosubject");
            let writer = create(&d, meta("S"));
            writer
                .add_page(page(&d.src, PageEncoding::Bilevel), token())
                .unwrap();
            writer.finish().unwrap();
            d
        }
    }
}
