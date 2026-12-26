//! Document scanning: page corner detection, page processing, printed text
//! and handwriting recognition, PDF export with an optional text layer,
//! shared error and cancellation types.
//!
//! Everything here runs on the device. Inputs are files the app already holds
//! and outputs are files next to them; nothing is sent over a network.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

pub mod detect;
pub mod enhance;
pub mod fonts;
pub(crate) mod g4;
pub mod handwriting;
pub mod pdf_writer;
pub mod recognize;
pub mod recognized;
pub(crate) mod split;
#[cfg(any(test, feature = "scan-eval"))]
pub mod synth;
pub(crate) mod text_layer;
pub mod wordlist;

pub use detect::{QuadDetection, QuadSource, detect_page_quad, detect_quad_rgba};
pub use handwriting::{
    HANDWRITING_RECOGNIZER_ID, HandwritingOptions, default_handwriting_options, lexicon_evidence,
    recognize_handwriting_page, word_level,
};
pub use enhance::{
    ColorMode, FilterParams, MAX_LONG_SIDE, PageEncoding, ProcessRequest, ProcessedPageInfo,
    process_page,
};
pub use fonts::text_mode_font;
pub use pdf_writer::{
    PageWriteResult, PdfMeta, PdfPageInput, PdfPageMode, PdfWriteSummary, QualityPreset,
    ScanPdfWriter, estimate_page_bytes, sweep_stale_parts, verify_scan_pdf,
};
pub use recognize::{PRINTED_RECOGNIZER_ID, recognize_printed_page};
pub use recognized::{RecognizedLine, RecognizedPage, RecognizedWord, TextDirection, WordLevel};
pub use wordlist::{WordList, build_word_list};

/// Cooperative cancellation flag shared between the caller and a running scan
/// operation. Long operations poll it between stages and inside their row
/// loops, so a cancel takes effect within one stage's row batch.
#[derive(Debug, Default, uniffi::Object)]
pub struct CancelToken {
    cancelled: AtomicBool,
}

#[uniffi::export]
impl CancelToken {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }
}

impl CancelToken {
    /// Returns `Err(ScanError::Cancelled)` once the token has been cancelled.
    pub(crate) fn check(&self) -> Result<(), ScanError> {
        if self.is_cancelled() {
            Err(ScanError::Cancelled)
        } else {
            Ok(())
        }
    }
}

/// Errors shared by all scan entry points. Reasons carry error kinds and
/// sizes only, never document text or file names.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ScanError {
    #[error("cancelled")]
    Cancelled,
    #[error("io: {reason}")]
    Io { reason: String },
    #[error("invalid input: {reason}")]
    InvalidInput { reason: String },
    /// A recognition model is missing or cannot be loaded; fetching its pack
    /// again can fix it.
    #[error("model: {reason}")]
    Model { reason: String },
    /// Loaded models failed while they read a page (for example memory ran
    /// out); the pack is not the cause.
    #[error("engine: {reason}")]
    Engine { reason: String },
    #[error("pdf: {reason}")]
    Pdf { reason: String },
}

impl ScanError {
    pub(crate) fn io(err: std::io::Error) -> Self {
        ScanError::Io {
            reason: err.kind().to_string(),
        }
    }

    pub(crate) fn invalid(reason: impl Into<String>) -> Self {
        ScanError::InvalidInput {
            reason: reason.into(),
        }
    }
}
