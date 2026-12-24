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

/// Visual (left-to-right) order of a right-to-left `text`, and the logical
/// order of a visual string: the same operation both ways.
///
/// Runs of Latin letters, digits, spaces and the shared punctuation
/// `: * . / % + -` keep their order; every other character is a unit of its
/// own; the units are then reversed. This is the rule the RTL recognizer uses
/// to turn its visual output into logical text, so applying it again gives
/// back the order of the recognizer's per-character firings, and numbers or
/// Latin words inside an Arabic or Ottoman line stay readable ("1290", not
/// "0921").
pub(crate) fn rtl_reorder(text: &str) -> String {
    fn keeps_order(c: char) -> bool {
        c.is_ascii_alphanumeric() || matches!(c, ' ' | ':' | '*' | '.' | '/' | '%' | '+' | '-')
    }
    let mut units: Vec<&str> = Vec::new();
    let mut run_start: Option<usize> = None;
    for (i, c) in text.char_indices() {
        if keeps_order(c) {
            run_start.get_or_insert(i);
            continue;
        }
        if let Some(start) = run_start.take() {
            units.push(&text[start..i]);
        }
        units.push(&text[i..i + c.len_utf8()]);
    }
    if let Some(start) = run_start {
        units.push(&text[start..]);
    }
    units.into_iter().rev().collect()
}

#[cfg(test)]
mod tests {
    use super::rtl_reorder;

    #[test]
    fn rtl_letters_reverse_and_numbers_keep_their_order() {
        assert_eq!(rtl_reorder("كتاب"), "باتك");
        assert_eq!(rtl_reorder("1290"), "1290");
        assert_eq!(rtl_reorder("PDF"), "PDF");
        assert_eq!(rtl_reorder("سنة1290"), "1290ةنس");
        assert_eq!(rtl_reorder("كتاب جديد"), "ديدج باتك");
    }

    #[test]
    fn reorder_is_its_own_inverse() {
        for text in [
            "سنة 1290",
            "سنة1290",
            "كتاب PDF جديد",
            "a-b ك/2",
            "عثمانلى ۱۲۹۰",
        ] {
            assert_eq!(rtl_reorder(&rtl_reorder(text)), text, "{text}");
        }
    }
}
