//! Memory bound of the streaming scan PDF writer.
//!
//! A counting global allocator records the live heap and its peak while 300
//! A4 pages are written, so the test proves that memory does not grow with
//! the page count. It is a separate test binary because the allocator is
//! process-wide.

#![cfg(feature = "scan")]

use std::alloc::{GlobalAlloc, Layout, System};
use std::sync::atomic::{AtomicUsize, Ordering};

use bindings::scan::{
    CancelToken, PageEncoding, PdfMeta, PdfPageInput, PdfPageMode, QualityPreset, ScanPdfWriter,
    verify_scan_pdf,
};
use image::codecs::jpeg::JpegEncoder;
use image::{ExtendedColorType, GrayImage, ImageEncoder, Luma};

struct Counting;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for Counting {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let p = unsafe { System.alloc(layout) };
        if !p.is_null() {
            grow(layout.size());
        }
        p
    }

    unsafe fn alloc_zeroed(&self, layout: Layout) -> *mut u8 {
        let p = unsafe { System.alloc_zeroed(layout) };
        if !p.is_null() {
            grow(layout.size());
        }
        p
    }

    unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
        unsafe { System.dealloc(ptr, layout) };
        LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
    }

    unsafe fn realloc(&self, ptr: *mut u8, layout: Layout, new_size: usize) -> *mut u8 {
        let p = unsafe { System.realloc(ptr, layout, new_size) };
        if !p.is_null() {
            LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
            grow(new_size);
        }
        p
    }
}

fn grow(size: usize) {
    let live = LIVE.fetch_add(size, Ordering::Relaxed) + size;
    PEAK.fetch_max(live, Ordering::Relaxed);
}

#[global_allocator]
static ALLOCATOR: Counting = Counting;

const MB: usize = 1024 * 1024;

/// Gray A4 page at 300 dpi with text-like dark bars on light paper.
fn gray_page() -> GrayImage {
    let (w, h) = (2480, 3508);
    GrayImage::from_fn(w, h, |x, y| {
        let line = (y / 58) % 2 == 0 && (y % 58) < 30;
        let word = ((x / 37) * 7 + y / 58) % 5 != 0;
        let inside = x > 240 && x < w - 240 && y > 290 && y < h - 290;
        if inside && line && word && (x + y) % 3 != 0 {
            Luma([35])
        } else {
            Luma([226 - ((x ^ y) % 7) as u8])
        }
    })
}

#[test]
fn three_hundred_pages_peak_is_bounded() {
    let dir = std::env::temp_dir().join(format!("okumahane-pdfmem-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let src = dir.join("page.jpg");
    {
        let page = gray_page();
        let mut jpeg = Vec::new();
        JpegEncoder::new_with_quality(&mut jpeg, 92)
            .write_image(page.as_raw(), 2480, 3508, ExtendedColorType::L8)
            .unwrap();
        std::fs::write(&src, jpeg).unwrap();
    }
    let out = dir.join("out.pdf");
    let writer = ScanPdfWriter::create(
        out.to_string_lossy().into_owned(),
        PdfMeta {
            title: "Bellek".to_string(),
            created_at_epoch_s: 1_798_034_700,
            origin: "scan".to_string(),
            subject: None,
        },
        QualityPreset::Balanced,
    )
    .unwrap();
    let cancel = CancelToken::new();
    let input = PdfPageInput {
        processed_path: src.to_string_lossy().into_owned(),
        encoding: PageEncoding::Jpeg,
        mode: PdfPageMode::Image,
        verified: false,
        recognizer: None,
    };

    let baseline = LIVE.load(Ordering::Relaxed);
    let mut peaks = Vec::with_capacity(300);
    for _ in 0..300 {
        PEAK.store(LIVE.load(Ordering::Relaxed), Ordering::Relaxed);
        writer.add_page(input.clone(), cancel.clone()).unwrap();
        peaks.push(PEAK.load(Ordering::Relaxed));
    }
    let summary = writer.finish().unwrap();
    assert_eq!(summary.page_count, 300);

    let growth = peaks[1..].iter().max().unwrap() - baseline;
    let p10 = peaks[9];
    let p300 = peaks[299];
    eprintln!(
        "baseline {} KB, max per-page peak growth {:.1} MB, page 10 peak {} KB, page 300 peak {} KB, file {:.1} MB",
        baseline / 1024,
        growth as f64 / MB as f64,
        p10 / 1024,
        p300 / 1024,
        summary.bytes as f64 / MB as f64
    );
    assert!(growth < 50 * MB, "peak growth {growth} bytes");
    assert!(p10.abs_diff(p300) < MB, "page 10 {p10} vs page 300 {p300}");

    verify_scan_pdf(out.to_string_lossy().into_owned(), 300).unwrap();
    std::fs::remove_dir_all(dir).ok();
}
