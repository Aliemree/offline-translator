//! Font for Text-mode PDF pages.
//!
//! A Text page shows the verified text of a scanned page as ordinary,
//! visible text, so the font must be embedded in the PDF. Only fonts the
//! device ships under a licence that allows embedding are used: Roboto
//! (Apache-2.0) and Noto Sans / Noto Serif (SIL OFL-1.1). No font is
//! downloaded or bundled; without one of these files Text mode is off.

use translator::font_metrics::FontMetrics;

/// System font files Text pages may embed, in order of preference.
pub const TEXT_FONT_CANDIDATES: [&str; 4] = [
    "/system/fonts/Roboto-Regular.ttf",
    "/system/fonts/RobotoStatic-Regular.ttf",
    "/system/fonts/NotoSans-Regular.ttf",
    "/system/fonts/NotoSerif-Regular.ttf",
];

/// Letters a Text-mode font must draw: every Turkish letter outside ASCII.
pub const REQUIRED_LETTERS: &str = "çğıİöşüÇĞÖŞÜ";

/// The first permitted system font that draws every Turkish letter, or
/// `None` when the device has none of them; Text mode is then unavailable.
#[uniffi::export]
pub fn text_mode_font() -> Option<String> {
    text_mode_font_from(&TEXT_FONT_CANDIDATES)
}

/// The first of `candidates` that is a readable font file covering
/// [`REQUIRED_LETTERS`].
pub(crate) fn text_mode_font_from(candidates: &[&str]) -> Option<String> {
    candidates
        .iter()
        .find(|path| {
            std::path::Path::new(path).is_file()
                && FontMetrics::from_file_for_text(path, 0, REQUIRED_LETTERS)
                    .is_ok_and(|metrics| metrics.covers_text(REQUIRED_LETTERS))
        })
        .map(|path| (*path).to_string())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A font on the build machine that draws Turkish letters, standing in
    /// for the device's system fonts: the Roboto Regular (Apache-2.0) that
    /// the MuPDF source checkout carries for HarfBuzz, present wherever the
    /// engine is built, else a system font of the host.
    pub(crate) fn host_font() -> String {
        let mut candidates: Vec<String> = Vec::new();
        let homes = [
            std::env::var("CARGO_HOME").ok(),
            std::env::var("HOME").ok().map(|h| format!("{h}/.cargo")),
        ];
        for home in homes.into_iter().flatten() {
            let Ok(checkouts) = std::fs::read_dir(format!("{home}/git/checkouts")) else {
                continue;
            };
            for checkout in checkouts.flatten() {
                if !checkout
                    .file_name()
                    .to_string_lossy()
                    .starts_with("mupdf-rs-")
                {
                    continue;
                }
                for rev in std::fs::read_dir(checkout.path())
                    .into_iter()
                    .flatten()
                    .flatten()
                {
                    let font = rev
                        .path()
                        .join("mupdf-sys/mupdf/thirdparty/harfbuzz/perf/fonts/Roboto-Regular.ttf");
                    candidates.push(font.to_string_lossy().into_owned());
                }
            }
        }
        candidates.extend(
            [
                "/System/Library/Fonts/Supplemental/Arial.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            ]
            .map(String::from),
        );
        let refs: Vec<&str> = candidates.iter().map(String::as_str).collect();
        text_mode_font_from(&refs).expect("a host font that draws Turkish letters")
    }

    #[test]
    fn first_covering_candidate_is_chosen() {
        let font = host_font();
        let missing = "/nonexistent/font.ttf";
        assert_eq!(
            text_mode_font_from(&[missing, font.as_str()]),
            Some(font.clone())
        );
    }

    #[test]
    fn no_candidate_means_no_font() {
        assert_eq!(text_mode_font_from(&["/nonexistent/a.ttf"]), None);
        // A file that is not a font is never chosen.
        let not_font =
            std::env::temp_dir().join(format!("okumahane-notfont-{}", std::process::id()));
        std::fs::write(&not_font, b"not a font").unwrap();
        assert_eq!(text_mode_font_from(&[not_font.to_str().unwrap()]), None);
        std::fs::remove_file(not_font).ok();
    }
}
