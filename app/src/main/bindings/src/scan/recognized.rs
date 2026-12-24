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
/// Two kinds of run keep their order: runs of Latin letters, ASCII digits,
/// spaces and the shared punctuation `: * . / % + -` (the RTL recognizer's
/// own visual-to-logical rule), and runs of Arabic-Indic or Extended
/// Arabic-Indic digits with a single separator (`. , : /`, U+066B, U+066C)
/// between two of them, as `book_ocr::restore_eastern_digit_runs` leaves
/// them; a dash between two such runs is a range and stays a unit of its
/// own. Every other character is a unit of its own; the units are then
/// reversed. Applied to a recognized line this gives back the order of the
/// recognizer's per-character firings, and numbers or Latin words inside an
/// Arabic or Ottoman line stay readable ("1290" and "١٢٩٠", not "0921").
pub(crate) fn rtl_reorder(text: &str) -> String {
    fn latin_run(c: char) -> bool {
        c.is_ascii_alphanumeric() || matches!(c, ' ' | ':' | '*' | '.' | '/' | '%' | '+' | '-')
    }
    fn eastern(c: char) -> bool {
        ('\u{0660}'..='\u{0669}').contains(&c) || ('\u{06F0}'..='\u{06F9}').contains(&c)
    }
    fn separator(c: char) -> bool {
        matches!(c, '.' | ',' | ':' | '/' | '\u{066B}' | '\u{066C}')
    }
    let chars: Vec<(usize, char)> = text.char_indices().collect();
    let end_of = |k: usize| chars.get(k).map_or(text.len(), |&(i, _)| i);
    let mut units: Vec<&str> = Vec::new();
    let mut k = 0;
    while k < chars.len() {
        let c = chars[k].1;
        let mut j = k + 1;
        if eastern(c) {
            while j < chars.len()
                && (eastern(chars[j].1)
                    || (separator(chars[j].1)
                        && chars.get(j + 1).is_some_and(|&(_, n)| eastern(n))))
            {
                j += 1;
            }
        } else if latin_run(c) {
            while j < chars.len() && latin_run(chars[j].1) {
                j += 1;
            }
        }
        units.push(&text[chars[k].0..end_of(j)]);
        k = j;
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
    fn eastern_arabic_digit_runs_keep_their_order() {
        assert_eq!(rtl_reorder("سنه ١٣٢٦"), "١٣٢٦ هنس");
        assert_eq!(rtl_reorder("سنه ۱۳۲۶"), "۱۳۲۶ هنس");
        assert_eq!(rtl_reorder("١٣٢٦٫٥"), "١٣٢٦٫٥");
        assert_eq!(rtl_reorder("ماده ١٢ و ٣"), "٣ و ١٢ هدام");
        // Engine output for a line fired as "١٢/٣ ماده", after the digit
        // runs are restored.
        assert_eq!(rtl_reorder("ماده ١٢/٣"), "١٢/٣ هدام");
        // A dash between two numbers splits them: the range "١٣٢٦-١٣٢٧" fires
        // as "١٣٢٧-١٣٢٦". ASCII ranges stay one run.
        assert_eq!(rtl_reorder("١٣٢٦-١٣٢٧"), "١٣٢٧-١٣٢٦");
        assert_eq!(rtl_reorder("1326-1327"), "1326-1327");
    }

    #[test]
    fn reorder_is_its_own_inverse() {
        for text in [
            "سنة 1290",
            "سنة1290",
            "كتاب PDF جديد",
            "a-b ك/2",
            "عثمانلى ۱۲۹۰",
            "سنه ١٣٢٦٫٥ و 1290",
            "١٢/٣ ٤٥",
            "سنه ١٣٢٦-١٣٢٧",
        ] {
            assert_eq!(rtl_reorder(&rtl_reorder(text)), text, "{text}");
        }
    }
}
