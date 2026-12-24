//! Recognition result of one processed page: lines of words with their boxes
//! in processed-page pixels. Printed, handwriting and Ottoman recognizers all
//! produce this shape, and the PDF text layer is written from it.

use translator::doc_align::DocumentQuad;

/// How far a recognised word can be trusted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum WordLevel {
    /// Read with enough confidence to be used as is.
    Ok,
    /// Readable but worth a look by the user.
    Check,
    /// Not readable; kept for its box only and never written to a text layer.
    Unreadable,
}

/// Reading direction of a line.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TextDirection {
    Ltr,
    Rtl,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RecognizedWord {
    /// Word text in logical (reading) order.
    pub text: String,
    /// Word box in processed-page pixels (top-left origin); `top_left` is the
    /// visual top-left corner of the upright word.
    pub quad: DocumentQuad,
    pub confidence: f32,
    pub level: WordLevel,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RecognizedLine {
    /// Words in logical (reading) order.
    pub words: Vec<RecognizedWord>,
    pub direction: TextDirection,
    /// Recognizer script slug, such as `latin` or `arabic`.
    pub script: String,
    pub line_confidence: f32,
    /// Line box in processed-page pixels.
    pub quad: DocumentQuad,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct RecognizedPage {
    pub recognizer_id: String,
    pub recognizer_version: String,
    /// Size of the processed page the boxes refer to, in pixels.
    pub width: u32,
    pub height: u32,
    /// Lines in recognition order.
    pub lines: Vec<RecognizedLine>,
}
