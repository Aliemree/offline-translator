//! What the Rust side may write to logcat.
//!
//! Logcat leaves the device through bug reports, `adb logcat` and the
//! Settings "copy app logs" action, so it must never carry book, screen or
//! OCR text. Some upstream crates log such text at `info` (for example the
//! `[screen-box]` line in `translator_live::live_screen`, which prints the
//! first characters of every recognised block). That code cannot be edited
//! here, so the logger filter keeps those targets out instead.
//!
//! The APK's `libbindings.so` is always built with `cargo ndk build
//! --release`, for debug and release APKs alike; only a dev-profile build
//! (`debug_assertions` on) gets the verbose filter.

use std::fmt::Display;
use std::panic::Location;

/// Filter for dev-profile builds: `info` everywhere so on-device debugging
/// keeps timing and pipeline lines, including text-bearing ones.
pub(crate) const DEBUG_FILTER: &str = "info,translator=info,bindings=info";

/// Filter for every APK build: failures only. `translator_live` is named
/// on its own so its text-bearing `info` lines stay out even if the default
/// level is raised.
pub(crate) const RELEASE_FILTER: &str = "warn,translator_live=warn";

/// The `android_logger` filter string; `debug` is `cfg!(debug_assertions)`.
pub(crate) fn filter_spec(debug: bool) -> &'static str {
    if debug { DEBUG_FILTER } else { RELEASE_FILTER }
}

/// The global `log` ceiling; `debug` is `cfg!(debug_assertions)`.
pub(crate) fn max_level(debug: bool) -> log::LevelFilter {
    if debug {
        log::LevelFilter::Info
    } else {
        log::LevelFilter::Warn
    }
}

/// The line the panic hook logs. A panic message can quote user text (a
/// failed `str` slice prints the whole string), so the message is included
/// only when `include_message` is set.
pub(crate) fn panic_record(
    location: Option<&Location<'_>>,
    message: &dyn Display,
    include_message: bool,
) -> String {
    let at = location.map_or_else(
        || "unknown location".to_string(),
        |at| format!("{}:{}", at.file(), at.line()),
    );
    if include_message {
        format!("rust panic at {at}: {message}")
    } else {
        format!("rust panic at {at}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use log::{Level, Metadata};

    fn enabled(spec: &str, target: &str, level: Level) -> bool {
        let filter = env_filter::Builder::new().parse(spec).build();
        filter.enabled(&Metadata::builder().target(target).level(level).build())
    }

    /// The `[screen-box]` line (and every other `info` line) of the live
    /// screen pipeline carries recognised and translated text.
    #[test]
    fn release_filter_drops_translator_live_info() {
        for target in ["translator_live", "translator_live::live_screen"] {
            assert!(!enabled(RELEASE_FILTER, target, Level::Info), "{target}");
            assert!(!enabled(RELEASE_FILTER, target, Level::Debug), "{target}");
        }
    }

    /// The release filter names the live target explicitly, so raising the
    /// default level later does not reopen it.
    #[test]
    fn release_filter_pins_translator_live_by_target() {
        let raised = RELEASE_FILTER.replacen("warn", "info", 1);
        assert!(
            RELEASE_FILTER
                .split(',')
                .any(|d| d == "translator_live=warn"),
            "{RELEASE_FILTER}"
        );
        assert!(!enabled(
            &raised,
            "translator_live::live_screen",
            Level::Info
        ));
    }

    #[test]
    fn release_filter_drops_info_everywhere_and_keeps_failures() {
        for target in [
            "bindings::uniffi_catalog",
            "translator_pdf::pdf_image_translate",
            "xml5ever",
        ] {
            assert!(!enabled(RELEASE_FILTER, target, Level::Info), "{target}");
        }
        for target in ["bindings", "translator_live::live_screen", "translator_tts"] {
            assert!(enabled(RELEASE_FILTER, target, Level::Warn), "{target}");
            assert!(enabled(RELEASE_FILTER, target, Level::Error), "{target}");
        }
    }

    #[test]
    fn release_ceiling_is_warn() {
        assert_eq!(max_level(false), log::LevelFilter::Warn);
        assert_eq!(filter_spec(false), RELEASE_FILTER);
    }

    #[test]
    fn debug_build_keeps_info() {
        assert_eq!(max_level(true), log::LevelFilter::Info);
        assert_eq!(filter_spec(true), DEBUG_FILTER);
        assert!(enabled(
            DEBUG_FILTER,
            "bindings::uniffi_catalog",
            Level::Info
        ));
    }

    #[test]
    fn release_panic_record_keeps_location_and_drops_message() {
        let at = Location::caller();
        let secret = "byte index 5 is not a char boundary of `Sevgili Ayşe`";
        let line = panic_record(Some(at), &secret, false);
        assert!(!line.contains("Ayşe"), "{line}");
        assert!(
            line.contains(at.file()) && line.contains(&at.line().to_string()),
            "{line}"
        );
        assert!(panic_record(Some(at), &secret, true).contains("Ayşe"));
        assert!(!panic_record(None, &secret, false).contains("Ayşe"));
    }

    /// Words that name a value holding book, screen, OCR or user text.
    const TEXT_WORDS: &[&str] = &[
        "text",
        "texts",
        "txt",
        "label",
        "labels",
        "title",
        "word",
        "words",
        "line",
        "lines",
        "content",
        "query",
        "translated",
        "translation",
        "source",
        "sentence",
        "block",
        "uri",
        "url",
        "path",
        "file",
        "name",
    ];

    /// Reviewed values that match [`TEXT_WORDS`] but never hold user text:
    /// fixed system font locations on the device.
    const REVIEWED: &[(&str, &str)] = &[
        ("android_font_provider.rs", "FONTS_XML_PATH"),
        ("android_font_provider.rs", "path"),
    ];

    /// Identifiers a macro call prints: tokens outside string literals plus
    /// the expressions inside `{...}` placeholders of its literals.
    fn printed_identifiers(args: &str) -> Vec<String> {
        let mut code = String::new();
        let mut chars = args.chars().peekable();
        while let Some(c) = chars.next() {
            if c != '"' {
                code.push(c);
                continue;
            }
            code.push(' ');
            while let Some(c) = chars.next() {
                match c {
                    '\\' => {
                        chars.next();
                    }
                    '"' => break,
                    '{' if chars.peek() == Some(&'{') => {
                        chars.next();
                    }
                    '{' => {
                        code.push(' ');
                        for c in chars.by_ref() {
                            if c == '}' {
                                break;
                            }
                            code.push(if c == ':' { ' ' } else { c });
                        }
                        code.push(' ');
                    }
                    _ => {}
                }
            }
            code.push(' ');
        }
        let mut out = Vec::new();
        let mut current = String::new();
        for c in code.chars().chain(std::iter::once(' ')) {
            if c.is_alphanumeric() || c == '_' {
                current.push(c);
            } else if !current.is_empty() {
                out.push(std::mem::take(&mut current));
            }
        }
        out
    }

    fn names_text(identifier: &str) -> bool {
        identifier
            .split('_')
            .any(|part| TEXT_WORDS.contains(&part.to_lowercase().as_str()))
    }

    /// `warn!`/`error!` calls in this crate reach release logcat; their
    /// arguments as written, with the file name and line.
    fn release_log_calls() -> Vec<(String, usize, String)> {
        fn walk(dir: &std::path::Path, out: &mut Vec<std::path::PathBuf>) {
            for entry in std::fs::read_dir(dir).unwrap() {
                let path = entry.unwrap().path();
                if path.is_dir() {
                    walk(&path, out);
                } else if path.extension().is_some_and(|e| e == "rs") {
                    out.push(path);
                }
            }
        }
        let mut files = Vec::new();
        walk(
            &std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src"),
            &mut files,
        );
        let mut calls = Vec::new();
        for file in files {
            let source = std::fs::read_to_string(&file).unwrap();
            let name = file.file_name().unwrap().to_string_lossy().into_owned();
            for macro_name in ["warn!(", "error!("] {
                for (at, _) in source.match_indices(macro_name) {
                    let before = &source[..at];
                    // `xwarn!(` is another macro; `"warn!(` is this scanner's own needle.
                    if before.ends_with(|c: char| c.is_alphanumeric() || c == '_' || c == '"') {
                        continue;
                    }
                    let line_start = before.rfind('\n').map_or(0, |i| i + 1);
                    if source[line_start..at].trim_start().starts_with("//") {
                        continue;
                    }
                    let open = at + macro_name.len() - 1;
                    let mut depth = 0;
                    let mut end = source.len();
                    let mut in_str = false;
                    let mut escaped = false;
                    for (i, c) in source[open..].char_indices() {
                        if in_str {
                            match (escaped, c) {
                                (true, _) => escaped = false,
                                (false, '\\') => escaped = true,
                                (false, '"') => in_str = false,
                                _ => {}
                            }
                            continue;
                        }
                        match c {
                            '"' => in_str = true,
                            '(' => depth += 1,
                            ')' => {
                                depth -= 1;
                                if depth == 0 {
                                    end = open + i;
                                    break;
                                }
                            }
                            _ => {}
                        }
                    }
                    let line = before.matches('\n').count() + 1;
                    calls.push((name.clone(), line, source[open + 1..end].to_string()));
                }
            }
        }
        calls
    }

    #[test]
    fn scanner_reads_placeholders_and_skips_literal_words() {
        assert_eq!(printed_identifiers(r#""cannot read text: {e}""#), ["e"]);
        assert_eq!(printed_identifiers(r#""block {txt:?} {{x}}""#), ["txt"]);
        assert_eq!(
            printed_identifiers(r#""at {}", label.len()"#),
            ["label", "len"]
        );
        assert!(names_text("block_text"));
        assert!(!names_text("language_code"));
    }

    /// Release-visible log calls in this crate do not print a value named
    /// like text, a path or a URI. A name list, not a proof: content held
    /// under an unrelated name passes.
    #[test]
    fn release_log_calls_print_no_text_values() {
        let calls = release_log_calls();
        assert!(calls.len() >= 5, "scanner found only {} calls", calls.len());
        let offenders: Vec<String> = calls
            .iter()
            .flat_map(|(file, line, args)| {
                printed_identifiers(args)
                    .into_iter()
                    .filter(|id| names_text(id))
                    .filter(|id| !REVIEWED.contains(&(file.as_str(), id.as_str())))
                    .map(move |id| format!("{file}:{line} {id}"))
            })
            .collect();
        assert!(
            offenders.is_empty(),
            "text-bearing release log values:\n{}",
            offenders.join("\n")
        );
    }

    #[test]
    fn reviewed_values_are_still_logged() {
        let calls = release_log_calls();
        for (file, id) in REVIEWED {
            assert!(
                calls
                    .iter()
                    .any(|(f, _, args)| f == file
                        && printed_identifiers(args).iter().any(|i| i == id)),
                "{file}: {id} no longer logged; remove it from REVIEWED"
            );
        }
    }
}
