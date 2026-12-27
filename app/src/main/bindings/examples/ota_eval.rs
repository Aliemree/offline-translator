//! Ottoman recognition evaluation on a set of images with Arabic-script
//! ground truth.
//!
//! A set is a directory of `NAME.png` / `NAME.jpg` images (single lines or
//! whole single-column pages), each with a `NAME.gt.txt` ground truth next
//! to it, and an optional `manifest.json`. Pages with two or more text
//! columns are not supported: rows are grouped by height across the whole
//! page, so the lines of side-by-side columns would interleave. A manifest
//! with `"columns"` greater than 1 is refused. Images without ground truth
//! are counted as skipped. Both sides are compared after `eval_normalize`;
//! the report holds numbers and file names only, never recognized or
//! ground-truth text.
//!
//! Usage: ota_eval --set DIR --mode ocr|translit|e2e --models DIR [--lex DIR]
//!                 [--engine arabic-v5|ota-rec|baseline-ar|kraken] [--kraken DIR]
//!                 [--tune] [--latin-fold] [--scan]
//!                 [--limit N]
//!                 [--label synthetic|public-domain|nc-local] --out report.json
//!
//! `--engine baseline-ar` (default) reads every page the way the reader's
//! book OCR reads a page whose language is Arabic: the PP-OCRv5 detector
//! (`PP-OCRv5_mobile_det_int8.mnn`) with the `Still` profile, then the
//! Arabic recognizer (`arabic_PP-OCRv5_mobile_rec_infer_int8.mnn`,
//! `arabic_PP-OCRv5_keys.txt`) on every box, all from `--models`. The engine
//! is built directly with `PpocrEngine::load` because the catalog that
//! `ocr_page_lines` resolves the same files through exists only on a device.
//! Lines are read top to bottom (right to left within a row) and joined.
//! Arabic-Indic and Persian digit runs are put back in reading order with
//! `book_ocr::restore_eastern_digit_runs`, as the reader's OCR does;
//! `cer_unrestored_digits` keeps the rate without that step.
//!
//! `--engine arabic-v5` reads every image with `ota::ocr::recognize_ottoman_page`
//! (the Ottoman strip path) on the same detector and recognizer files. Its
//! words carry levels, so `calibration` (share of correct words among the
//! words left `Ok`) and `flag_rate` (share of words marked `Check` or
//! `Unreadable`) are measured: a hypothesis word is correct when the word
//! alignment pairs it with the same ground-truth word. `--tune` adds `tune`:
//! for every `Ok` threshold from 0.30 to 0.99 the unflagged precision and the
//! flag rate, and the lowest threshold whose precision reaches 0.95
//! (`null` when none does). The recognizer's own thresholds do not change.
//!
//! `--engine kraken` reads every image with
//! `ota::kraken::recognize_ottoman_page_kraken`: the same detector from
//! `--models`, and the Kraken recognizer from `--kraken DIR`, an unpacked
//! Kraken pack folder (`recognizer.mnn`, `codec.json`). Its words carry
//! levels too, so calibration, flag rate and `--tune` work as for
//! `arabic-v5`. With `--fallback` a page the Kraken path reads weakly is
//! read again by the strip path with the Arabic recognizer from `--models`,
//! as the app does; `fallback_pages` counts them and each `per_item` entry
//! says `read_by`. Each Kraken item also gives `lines` and `low_lines`
//! (lines below the low-line score, whose words are `Unreadable`, or
//! without words), and `line_boxes`: every line's bounds in reading order,
//! as numbers. Items of both the Kraken and the `arabic-v5` engine give
//! the page's `letters`, `readable_letters` (letters of words that are not
//! `Unreadable`) and `letters_outside_low_lines` (what the fallback
//! compares) under the item's `kraken` key. `missing_word_rate` is the share of
//! ground-truth words the word alignment pairs with no recognized word: the
//! words a reader never sees, which neither `calibration` nor `flag_rate`
//! counts. `per_work` groups the items by the file-name prefix before
//! `_p` (`mecelle_p040.png` → `mecelle`) with each group's CER and WER.
//!
//! Digits are compared as Arabic-Indic digits on both sides, so ground truth
//! typed with `0`–`9` matches a page printed with `٠`–`٩`. `digits` counts
//! the ground-truth digits and those the character alignment pairs with the
//! same digit in the hypothesis (`recall`): CER shows that numbers are
//! wrong, `digits.recall` how many of their digits survive at all.
//!
//! `eval_normalize` removes harakat (U+064B–U+065F, U+0670) on both sides,
//! so no rate here measures vowel marks; `gt_marks` counts the marks the
//! raw ground truth holds, to show how little a set exercises them, and
//! `hyp_marks` the marks the recognizer wrote. On a set whose ground truth
//! holds no marks every hypothesis mark is a false one. `vowelled_hyp_lines`
//! counts hypothesis lines in which at least 30% of the Arabic letters carry
//! a mark, the share at which language detection calls a sentence Arabic.
//!
//! `--scan` (OCR mode) treats every image as a phone photo and runs the
//! scanner first, as the app does with a captured Ottoman document: the page
//! is found with `detect_page_quad` (classic detector, no model), flattened
//! and cleaned with `process_page` in the document defaults (gray, light
//! sharpening, shadow and noise removal, deskew), and the processed page is
//! recognized. `scan` in the report counts the photos whose page fell back to
//! the whole frame; processing time is not in `ms_per_page`.
//!
//! A set whose manifest says `"label": "no-human-check"` (S3) has no usable
//! label of its own: pass `--label public-domain` (or the set's real label)
//! and the report adds the note that the ground truth is unchecked.
//!
//! Report fields: `cer`, `wer` (on normalized text; with `--latin-fold` also
//! circumflex-folded), `wer_joined` (as `wer`, but a run of adjacent words
//! that equals one word on the other side once its spaces are removed
//! counts as a match, so the ground truth's word-break convention does not
//! count as recognition error; `eval_normalize` already drops ZWNJ),
//! `cer_folded` (presentation forms and Latin circumflex
//! folded on both sides), `confusion` (substitutions inside the dot,
//! letter-shape and script-variant groups), `calibration` and `flag_rate` (null with a reason
//! when the engine reports no word-level flags), `ms_per_page` (detection
//! and recognition; image decoding and model loading, `load_ms`, are
//! excluded), `peak_rss_mb` (null when the platform does not report it),
//! `empty_hyp` (items whose recognized text is empty after normalization)
//! and `no_boxes` (items where the detector found no text box, a detection
//! failure rather than a recognition error; with `arabic-v5`, line boxes
//! after line repair), and `label`. Each `per_item`
//! entry holds `boxes` and `hyp_chars` next to its rates. The label comes
//! from `--label` or the set's `manifest.json`; without one the run stops,
//! so no number leaves without its provenance. `set` is the set folder's
//! name (after resolving `.` and `..`), or `unknown` when it has none.

// The report is one json! literal with more keys than the default macro depth allows.
#![recursion_limit = "256"]

//
// `--mode translit --lex DIR --set FILE.tsv` reads a word list with columns
// `arabic` and `latin` (header line first; S5a) through `OtaEngine` and
// compares each chosen reading with `latin`, lower-cased by Turkish rules.
// Report fields: `wrong_ok_rate` (share of OK words whose reading is wrong,
// compared circumflex- and apostrophe-folded; `_unfolded` without folding;
// `wrong_ok_of_all_words` over every word, since few words may be OK),
// `cer` / `cer_folded`, `word_accuracy` / `word_accuracy_folded`,
// `ok_rate`, `check_rate`, `guess_rate`, `coverage` (share read by the user
// list, a headword or a stem with suffixes; letter rules do not count),
// `by_source` (count and folded CER per source) and `gate` (wrong OK ≤ 5 %,
// folded CER target ≤ 8 %). `--models` is not needed.
//
// `--mode e2e --engine arabic-v5 --lex DIR --set DIR` reads every image of
// the set on the strip path, transliterates every recognized line (word
// levels passed on, so unreadable words show the placeholder `[?]`) and
// compares the Latin text with the `.gt.txt` Latin ground truth, both
// lower-cased by Turkish rules and punctuation-free; `cer_folded` also folds
// circumflexes and apostrophes.

#[path = "common/metrics.rs"]
mod metrics;

use std::collections::BTreeMap;
use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Instant;

use bindings::book_ocr::restore_eastern_digit_runs;
use bindings::ota::detect::QuoteKind;
use bindings::ota::engine::OtaEngine;
use bindings::ota::kraken::{
    KRAKEN_OCR_VERSION, KRAKEN_OK_THRESHOLD, is_low_line, recognize_ottoman_page_kraken_with_gaps,
    shown_letters,
};
use bindings::ota::normalize::{eval_normalize, fold_latin_circumflex, fold_presentation_forms};
use bindings::ota::ocr::{OK_THRESHOLD, OtaOcrModels, recognize_ottoman_page_with_gaps};
use bindings::ota::translit::{OcrWordSpan, OtaLevel, OtaSentence, OtaSource, OtaToken};
use bindings::scan::{
    CancelToken, ColorMode, FilterParams, ProcessRequest, QuadSource, RecognizedPage,
    RecognizedWord, WordLevel, detect_page_quad, process_page,
};
use serde_json::{Value, json};
use translator::PpocrScript;
use translator_ocr::ppocr::{PpocrEngine, PpocrProfile, PpocrRecognizerSpec};

const DETECTOR: &str = "PP-OCRv5_mobile_det_int8.mnn";
const ARABIC_REC: &str = "arabic_PP-OCRv5_mobile_rec_infer_int8.mnn";
const ARABIC_KEYS: &str = "arabic_PP-OCRv5_keys.txt";
/// File names inside an unpacked Kraken pack folder.
const KRAKEN_REC: &str = "recognizer.mnn";
const KRAKEN_CODEC: &str = "codec.json";
const LABELS: [&str; 5] = [
    "synthetic",
    "public-domain",
    "cc-by-sa",
    "apache-2.0",
    "nc-local",
];
const SYNTHETIC_NOTE: &str = "sentetik CER iyimserdir";
const NO_HUMAN_CHECK_NOTE: &str = "insan doğrulaması yok";
/// Calibration target of the `Ok` level: at least this share of unflagged
/// words is correct.
const CALIBRATION_TARGET: f64 = 0.95;
const TUNE_FROM: u32 = 30;
const TUNE_TO: u32 = 99;
/// S5a gate: at most this share of OK words may be wrong.
const WRONG_OK_GATE: f64 = 0.05;
/// S5a target for the folded word CER.
const CER_FOLDED_TARGET: f64 = 0.08;

/// Letters that differ only by dots or a small stroke, after `eval_normalize`
/// (which already merges `ك` into `ک` and `ي`/`ى` into `ی`), and the
/// script-variant groups: the Urdu and Kurdish/Persian forms `ہ`, `ھ`, `ە`
/// and `ے` look like `ه` and `ی` in Naskh and are in the Arabic recognizer's
/// key set, so a shift to them shows up here instead of only in `cer`. A
/// letter can belong to several groups; each group counts on its own.
const CONFUSION_GROUPS: [(&str, &[char]); 14] = [
    ("ب/ت/ث/ن/ی", &['ب', 'ت', 'ث', 'ن', 'ی']),
    ("ج/چ/ح/خ", &['ج', 'چ', 'ح', 'خ']),
    ("د/ذ", &['د', 'ذ']),
    ("ر/ز/ژ", &['ر', 'ز', 'ژ']),
    ("س/ش", &['س', 'ش']),
    ("ص/ض", &['ص', 'ض']),
    ("ط/ظ", &['ط', 'ظ']),
    ("ع/غ", &['ع', 'غ']),
    ("ف/ق", &['ف', 'ق']),
    ("ک/گ/ڭ", &['ک', 'گ', 'ڭ']),
    ("ه/ة", &['ه', 'ة']),
    ("و/ۋ", &['و', 'ۋ']),
    ("ه/ہ/ھ/ە", &['ه', 'ہ', 'ھ', 'ە']),
    ("ی/ے", &['ی', 'ے']),
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Mode {
    Ocr,
    Translit,
    E2e,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Engine {
    BaselineAr,
    ArabicV5,
    OtaRec,
    Kraken,
}

#[derive(Debug)]
struct Args {
    set: PathBuf,
    mode: Mode,
    models: PathBuf,
    lex: Option<PathBuf>,
    /// Unpacked Kraken pack folder (`--engine kraken`).
    kraken: Option<PathBuf>,
    /// Weak Kraken pages are read again by the strip path (`--engine kraken`).
    fallback: bool,
    /// Run the scanner (page detection and processing) on each image first.
    scan: bool,
    engine: Engine,
    latin_fold: bool,
    tune: bool,
    label: Option<String>,
    /// Read only the first N items of the set (by file name).
    limit: Option<usize>,
    out: PathBuf,
}

fn parse_args(argv: &[String]) -> Result<Args, String> {
    let mut set = None;
    let mut mode = None;
    let mut models = None;
    let mut lex = None;
    let mut kraken = None;
    let mut fallback = false;
    let mut scan = false;
    let mut engine = Engine::BaselineAr;
    let mut latin_fold = false;
    let mut tune = false;
    let mut label = None;
    let mut limit = None;
    let mut out = None;
    let mut it = argv.iter();
    while let Some(a) = it.next() {
        let mut value = |name: &str| it.next().cloned().ok_or(format!("{name} needs a value"));
        match a.as_str() {
            "--set" => set = Some(PathBuf::from(value("--set")?)),
            "--models" => models = Some(PathBuf::from(value("--models")?)),
            "--lex" => lex = Some(PathBuf::from(value("--lex")?)),
            "--kraken" => kraken = Some(PathBuf::from(value("--kraken")?)),
            "--out" => out = Some(PathBuf::from(value("--out")?)),
            "--latin-fold" => latin_fold = true,
            "--fallback" => fallback = true,
            "--scan" => scan = true,
            "--tune" => tune = true,
            "--limit" => {
                let v = value("--limit")?;
                limit = Some(
                    v.parse::<usize>()
                        .ok()
                        .filter(|&n| n > 0)
                        .ok_or(format!("--limit needs a positive number, got {v}"))?,
                );
            }
            "--mode" => {
                mode = Some(match value("--mode")?.as_str() {
                    "ocr" => Mode::Ocr,
                    "translit" => Mode::Translit,
                    "e2e" => Mode::E2e,
                    other => return Err(format!("--mode: unknown value {other}")),
                })
            }
            "--engine" => {
                engine = match value("--engine")?.as_str() {
                    "baseline-ar" => Engine::BaselineAr,
                    "arabic-v5" => Engine::ArabicV5,
                    "ota-rec" => Engine::OtaRec,
                    "kraken" => Engine::Kraken,
                    other => return Err(format!("--engine: unknown value {other}")),
                }
            }
            "--label" => {
                let v = value("--label")?;
                if !LABELS.contains(&v.as_str()) {
                    return Err(format!("--label must be one of {LABELS:?}, got {v}"));
                }
                label = Some(v);
            }
            other => return Err(format!("unknown argument {other}")),
        }
    }
    Ok(Args {
        set: set.ok_or("--set is required")?,
        mode: mode.ok_or("--mode is required")?,
        models: models.unwrap_or_default(),
        lex,
        kraken,
        fallback,
        scan,
        engine,
        latin_fold,
        tune,
        label,
        limit,
        out: out.ok_or("--out is required")?,
    })
}

/// Runs the scanner on the phone photo at `photo` as the app does with a
/// captured document: page found by the classic detector, then flattened and
/// cleaned in the document defaults into `dir`. Returns the processed page
/// and whether the page fell back to the whole frame.
fn scan_photo(photo: &Path, dir: &Path) -> Result<(PathBuf, bool), String> {
    std::fs::create_dir_all(dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    let detection = detect_page_quad(None, photo.to_string_lossy().into_owned(), false)
        .map_err(|e| format!("{}: detect_page_quad: {e}", photo.display()))?;
    let name = photo
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    let output = dir.join(format!("{name}.processed.jpg"));
    process_page(
        ProcessRequest {
            original_path: photo.to_string_lossy().into_owned(),
            quad: detection.quad,
            rotation_quarters: 0,
            mode: ColorMode::Gray,
            params: FilterParams {
                brightness: 0.0,
                contrast: 1.0,
                sharpness: 0.5,
                shadow_removal: true,
                denoise: true,
                deskew: true,
            },
            output_path: output.to_string_lossy().into_owned(),
        },
        CancelToken::new(),
    )
    .map_err(|e| format!("{}: process_page: {e}", photo.display()))?;
    Ok((output, detection.source == QuadSource::Fallback))
}

/// Scratch directory of the processed pages of a `--scan` run, removed with
/// everything in it when dropped (also on an early error return), so no
/// processed copy of a corpus photo outlives the run.
struct ScratchDir(PathBuf);

impl Drop for ScratchDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Rejects the modes and engines whose recognizer or lexicon this build does
/// not contain, so a run can never report a number it did not measure.
fn check_available(args: &Args) -> Result<(), String> {
    if args.mode != Mode::Translit && args.models.as_os_str().is_empty() {
        return Err("--models is required".into());
    }
    if args.scan && args.mode != Mode::Ocr {
        return Err("--scan applies to --mode ocr only".into());
    }
    if args.fallback && (args.mode != Mode::Ocr || args.engine != Engine::Kraken) {
        return Err("--fallback applies to --mode ocr --engine kraken only".into());
    }
    match args.mode {
        Mode::Ocr => {}
        Mode::Translit => {
            if args.lex.is_none() {
                return Err("--mode translit needs --lex (an unpacked lexicon pack)".into());
            }
            return Ok(());
        }
        Mode::E2e => {
            if args.lex.is_none() {
                return Err("--mode e2e needs --lex (an unpacked lexicon pack)".into());
            }
            if args.engine != Engine::ArabicV5 {
                return Err("--mode e2e needs word levels; use --engine arabic-v5".into());
            }
            if args.tune {
                return Err("--tune applies to --mode ocr only".into());
            }
            return Ok(());
        }
    }
    match args.engine {
        Engine::BaselineAr if args.tune => {
            Err("--tune needs word confidences; use --engine arabic-v5".into())
        }
        Engine::BaselineAr | Engine::ArabicV5 => Ok(()),
        Engine::Kraken if args.kraken.is_none() => {
            Err("--engine kraken needs --kraken (an unpacked Kraken pack folder)".into())
        }
        Engine::Kraken => Ok(()),
        Engine::OtaRec => Err(
            "--engine ota-rec needs the fine-tuned Ottoman recognizer, which this build does not contain; use baseline-ar"
                .into(),
        ),
    }
}

struct Item {
    image: PathBuf,
    gt: PathBuf,
}

/// Images with a `.gt.txt` next to them, sorted by file name, plus the
/// number of images without ground truth.
fn list_items(set: &Path) -> Result<(Vec<Item>, usize), String> {
    let mut items = Vec::new();
    let mut skipped = 0;
    let entries = std::fs::read_dir(set).map_err(|e| format!("{}: {e}", set.display()))?;
    let mut paths: Vec<PathBuf> = entries.filter_map(|e| e.ok().map(|e| e.path())).collect();
    paths.sort();
    for image in paths {
        let ext = image
            .extension()
            .and_then(|e| e.to_str())
            .map(str::to_ascii_lowercase);
        if !matches!(ext.as_deref(), Some("png" | "jpg" | "jpeg")) {
            continue;
        }
        let Some(stem) = image.file_stem().and_then(|s| s.to_str()) else {
            continue;
        };
        let gt = image.with_file_name(format!("{stem}.gt.txt"));
        if gt.is_file() {
            items.push(Item { image, gt });
        } else {
            skipped += 1;
        }
    }
    Ok((items, skipped))
}

/// Label and notes for the report. `--label` wins; otherwise the manifest's
/// `label` is used when it is one of `LABELS`. A manifest that marks its
/// ground truth as unchecked (`"label": "no-human-check"` or
/// `"humanCheck": false`) adds that note.
fn provenance(set: &Path, cli_label: Option<&str>) -> Result<(String, Vec<&'static str>), String> {
    let manifest: Option<Value> = std::fs::read_to_string(set.join("manifest.json"))
        .ok()
        .map(|text| serde_json::from_str(&text))
        .transpose()
        .map_err(|e| format!("manifest.json: {e}"))?;
    let manifest_label = manifest
        .as_ref()
        .and_then(|m| m.get("label"))
        .and_then(Value::as_str);
    let columns = manifest
        .as_ref()
        .and_then(|m| m.get("columns"))
        .and_then(Value::as_u64);
    if let Some(n) = columns.filter(|&n| n > 1) {
        return Err(format!(
            "manifest.json: {n} columns; ota_eval reads single-column pages only"
        ));
    }
    let label = match cli_label {
        Some(l) => l.to_string(),
        None => match manifest_label {
            Some(l) if LABELS.contains(&l) => l.to_string(),
            _ => {
                return Err(format!(
                    "no label: pass --label {LABELS:?} or put one in {}/manifest.json",
                    set.display()
                ));
            }
        },
    };
    let mut notes = Vec::new();
    if label == "synthetic" {
        notes.push(SYNTHETIC_NOTE);
    }
    let unchecked = manifest_label == Some("no-human-check")
        || manifest
            .as_ref()
            .and_then(|m| m.get("humanCheck"))
            .and_then(Value::as_bool)
            == Some(false);
    if unchecked {
        notes.push(NO_HUMAN_CHECK_NOTE);
    }
    Ok((label, notes))
}

fn load_baseline(models: &Path) -> Result<PpocrEngine, String> {
    for name in [DETECTOR, ARABIC_REC, ARABIC_KEYS] {
        let path = models.join(name);
        if !path.is_file() {
            return Err(format!("model file missing: {}", path.display()));
        }
    }
    let threads = std::thread::available_parallelism().unwrap_or(NonZeroUsize::MIN);
    PpocrEngine::load(
        &models.join(DETECTOR),
        None,
        None,
        vec![PpocrRecognizerSpec {
            script: PpocrScript::Arabic,
            model_path: models.join(ARABIC_REC),
            keys_path: models.join(ARABIC_KEYS),
        }],
        threads,
        None,
    )
    .map_err(|e| format!("loading the Arabic OCR engine: {e}"))
}

/// Recognized text in reading order with the digit runs restored, the same
/// text without that step, and the number of detected boxes.
fn recognize_baseline(
    engine: &PpocrEngine,
    image: &image::DynamicImage,
) -> Result<(String, String, usize), String> {
    let boxes = engine
        .detect_only_image(image, PpocrProfile::Still)
        .map_err(|e| format!("detection: {e}"))?;
    let scripts = vec![PpocrScript::Arabic; boxes.len()];
    let lines = engine
        .recognize_text_in_boxes_image(image, &boxes, &scripts, PpocrProfile::Still, None)
        .map_err(|e| format!("recognition: {e}"))?;
    let raw = reading_order_text(
        lines
            .iter()
            .map(|l| (l.rect.top, l.rect.bottom, l.rect.right, l.text.clone()))
            .collect(),
    );
    let text = reading_order_text(
        lines
            .into_iter()
            .map(|l| {
                (
                    l.rect.top,
                    l.rect.bottom,
                    l.rect.right,
                    restore_eastern_digit_runs(&l.text),
                )
            })
            .collect(),
    );
    Ok((text, raw, boxes.len()))
}

/// The detector from `models` and the Kraken recognizer and codec from the
/// unpacked pack folder `pack`.
fn kraken_models(models: &Path, pack: &Path) -> Result<OtaOcrModels, String> {
    let files = [
        models.join(DETECTOR),
        pack.join(KRAKEN_REC),
        pack.join(KRAKEN_CODEC),
    ];
    if let Some(missing) = files.iter().find(|p| !p.is_file()) {
        return Err(format!("model file missing: {}", missing.display()));
    }
    let [detector, recognizer, keys] = files.map(|p| p.to_string_lossy().into_owned());
    Ok(OtaOcrModels {
        detector,
        recognizer,
        keys,
    })
}

/// Work of an item: its file-name prefix before `_p`, or the whole stem.
fn work_of(file: &str) -> &str {
    let stem = file.rsplit_once('.').map_or(file, |(s, _)| s);
    stem.rsplit_once("_p").map_or(stem, |(w, _)| w)
}

fn ota_models(models: &Path) -> Result<OtaOcrModels, String> {
    for name in [DETECTOR, ARABIC_REC, ARABIC_KEYS] {
        let path = models.join(name);
        if !path.is_file() {
            return Err(format!("model file missing: {}", path.display()));
        }
    }
    let path = |name: &str| models.join(name).to_string_lossy().into_owned();
    Ok(OtaOcrModels {
        detector: path(DETECTOR),
        recognizer: path(ARABIC_REC),
        keys: path(ARABIC_KEYS),
    })
}

/// A recognized word as the evaluation scores it.
#[derive(Debug, Clone)]
struct EvalWord {
    text: String,
    level: WordLevel,
    confidence: f32,
    gap_suspect: bool,
}

/// Page text (lines in the recognizer's reading order, words in logical
/// order) and every word with its level, confidence and suspect-gap flag
/// (`gaps[l][w]` for `page.lines[l].words[w]`).
fn page_text(page: &RecognizedPage, gaps: &[Vec<bool>]) -> (String, Vec<EvalWord>) {
    let text = page
        .lines
        .iter()
        .map(|l| {
            l.words
                .iter()
                .map(|w| w.text.as_str())
                .collect::<Vec<_>>()
                .join(" ")
        })
        .filter(|l| !l.trim().is_empty())
        .collect::<Vec<_>>()
        .join("\n");
    let words = page
        .lines
        .iter()
        .enumerate()
        .flat_map(|(l, line)| {
            line.words
                .iter()
                .enumerate()
                .map(move |(w, word)| EvalWord {
                    text: word.text.clone(),
                    level: word.level,
                    confidence: word.confidence,
                    gap_suspect: gaps.get(l).and_then(|g| g.get(w)).copied().unwrap_or(false),
                })
        })
        .collect();
    (text, words)
}

/// Ground-truth digits and how many of them the character alignment pairs
/// with the same digit in `hyp`. Both sides are normalized text.
fn digit_matches(gt: &str, hyp: &str) -> (usize, usize) {
    let is_digit = |c: char| {
        c.is_ascii_digit()
            || ('\u{0660}'..='\u{0669}').contains(&c)
            || ('\u{06F0}'..='\u{06F9}').contains(&c)
    };
    let total = gt.chars().filter(|&c| is_digit(c)).count();
    let matched = metrics::align_chars(gt, hyp)
        .into_iter()
        .filter(|pair| matches!(pair, (Some(g), Some(h)) if g == h && is_digit(*g)))
        .count();
    (total, matched)
}

/// Letter counts of a read page: all letters, the letters of words that are
/// not `Unreadable` and the letters of lines that are not low
/// (`shown_letters`, the Kraken path's fallback comparison).
fn page_letters(page: &RecognizedPage) -> Value {
    let letters = |w: &RecognizedWord| w.text.chars().filter(|c| c.is_alphabetic()).count();
    let words = || page.lines.iter().flat_map(|l| &l.words);
    json!({
        "letters": words().map(letters).sum::<usize>(),
        "readable_letters": page
            .lines
            .iter()
            .flat_map(|l| &l.words)
            .filter(|w| w.level != WordLevel::Unreadable)
            .map(letters)
            .sum::<usize>(),
        "letters_outside_low_lines": shown_letters(&page.lines),
    })
}

/// Each line's bounds in page pixels (left, top, right, bottom, rounded),
/// in reading order, and whether it has words: the line order a reader
/// gets, without text.
fn line_boxes_of(page: &RecognizedPage) -> Value {
    page.lines
        .iter()
        .map(|l| {
            let q = &l.quad;
            let xs = [
                q.top_left.x,
                q.top_right.x,
                q.bottom_right.x,
                q.bottom_left.x,
            ];
            let ys = [
                q.top_left.y,
                q.top_right.y,
                q.bottom_right.y,
                q.bottom_left.y,
            ];
            let min = |v: [f32; 4]| v.iter().copied().fold(f32::MAX, f32::min).round();
            let max = |v: [f32; 4]| v.iter().copied().fold(f32::MIN, f32::max).round();
            json!([min(xs), min(ys), max(xs), max(ys), !l.words.is_empty()])
        })
        .collect()
}

/// Harakat in raw ground truth: the marks `eval_normalize` removes.
fn mark_count(raw: &str) -> usize {
    raw.chars().filter(|c| is_harakat(*c)).count()
}

fn is_harakat(c: char) -> bool {
    ('\u{064B}'..='\u{065F}').contains(&c) || c == '\u{0670}'
}

/// Lines of `raw` in which at least 30% of the Arabic letters are followed
/// by a vowel mark.
fn vowelled_lines(raw: &str) -> usize {
    raw.lines()
        .filter(|line| {
            let chars: Vec<char> = line.chars().collect();
            let letters: Vec<usize> = (0..chars.len())
                .filter(|&i| {
                    chars[i].is_alphabetic()
                        && ('\u{0600}'..='\u{06FF}').contains(&chars[i])
                        && !is_harakat(chars[i])
                })
                .collect();
            let marked = letters
                .iter()
                .filter(|&&i| chars.get(i + 1).is_some_and(|c| is_harakat(*c)))
                .count();
            !letters.is_empty() && marked * 10 >= letters.len() * 3
        })
        .count()
}

/// Whether each hypothesis word is correct: a minimal word alignment pairs it
/// with an equal ground-truth word. `gt` is normalized text; `hyp` holds
/// normalized single words in reading order.
fn word_correctness(gt: &str, hyp: &[String]) -> Vec<bool> {
    align_words(gt, hyp).0
}

/// Number of ground-truth words the word alignment of [`word_correctness`]
/// pairs with no hypothesis word.
fn missing_words(gt: &str, hyp: &[String]) -> usize {
    align_words(gt, hyp).1
}

/// Word alignment of `hyp` to `gt`: each hypothesis word's correctness and
/// the number of ground-truth words left without a hypothesis word.
fn align_words(gt: &str, hyp: &[String]) -> (Vec<bool>, usize) {
    let g: Vec<&str> = gt.split_whitespace().collect();
    let (n, m) = (g.len(), hyp.len());
    let mut d = vec![vec![0usize; m + 1]; n + 1];
    for (i, row) in d.iter_mut().enumerate() {
        row[0] = i;
    }
    for j in 0..=m {
        d[0][j] = j;
    }
    for i in 1..=n {
        for j in 1..=m {
            let sub = d[i - 1][j - 1] + usize::from(g[i - 1] != hyp[j - 1]);
            d[i][j] = sub.min(d[i - 1][j] + 1).min(d[i][j - 1] + 1);
        }
    }
    let mut correct = vec![false; m];
    let mut missing = 0;
    let (mut i, mut j) = (n, m);
    while i > 0 && j > 0 {
        let same = g[i - 1] == hyp[j - 1];
        if d[i][j] == d[i - 1][j - 1] + usize::from(!same) {
            correct[j - 1] = same;
            i -= 1;
            j -= 1;
        } else if d[i][j] == d[i - 1][j] + 1 {
            missing += 1;
            i -= 1;
        } else {
            j -= 1;
        }
    }
    (correct, missing + i)
}

/// Calibration (share of correct words among `Ok` words) and flag rate
/// (share of words not `Ok`) over `(level, confidence, correct)` entries.
fn word_flags(words: &[(WordLevel, f32, bool)]) -> (f64, f64) {
    let pairs: Vec<(bool, bool)> = words
        .iter()
        .map(|(level, _, correct)| (*level == WordLevel::Ok, *correct))
        .collect();
    let flagged = pairs.iter().filter(|(ok, _)| !ok).count();
    let flag_rate = if words.is_empty() {
        f64::NAN
    } else {
        flagged as f64 / words.len() as f64
    };
    (metrics::calibration(&pairs), flag_rate)
}

/// A recognized word for threshold tuning. `gap_suspect` words stay flagged
/// at every threshold, as the recognizer keeps them `Check`.
#[derive(Debug, Clone, Copy)]
struct ScoredWord {
    confidence: f32,
    gap_suspect: bool,
    correct: bool,
}

fn precision_at(words: &[ScoredWord], threshold: f32) -> (f64, f64) {
    let pairs: Vec<(bool, bool)> = words
        .iter()
        .map(|w| (!w.gap_suspect && w.confidence >= threshold, w.correct))
        .collect();
    let flagged = pairs.iter().filter(|(ok, _)| !ok).count();
    let flag_rate = if words.is_empty() {
        f64::NAN
    } else {
        flagged as f64 / words.len() as f64
    };
    (metrics::calibration(&pairs), flag_rate)
}

/// Unflagged precision and flag rate per candidate `Ok` threshold, and the
/// lowest threshold whose precision reaches `CALIBRATION_TARGET`; `current`
/// is the engine's own `Ok` threshold.
fn tune_report(words: &[ScoredWord], current_threshold: f32) -> Value {
    let mut curve = Vec::new();
    let mut suggested: Option<(f32, f64, f64)> = None;
    for step in TUNE_FROM..=TUNE_TO {
        let t = step as f32 / 100.0;
        let (precision, flag_rate) = precision_at(words, t);
        if suggested.is_none() && precision >= CALIBRATION_TARGET {
            suggested = Some((t, precision, flag_rate));
        }
        curve.push(json!({
            "ok_threshold": t,
            "calibration": finite_or_null(precision),
            "flag_rate": finite_or_null(flag_rate),
        }));
    }
    let (current, current_flags) = precision_at(words, current_threshold);
    json!({
        "target": CALIBRATION_TARGET,
        "words": words.len(),
        "current_ok_threshold": current_threshold,
        "calibration_at_current": finite_or_null(current),
        "flag_rate_at_current": finite_or_null(current_flags),
        "suggested_ok_threshold": suggested.map(|s| json!(s.0)).unwrap_or(Value::Null),
        "calibration_at_suggestion": suggested.map(|s| finite_or_null(s.1)).unwrap_or(Value::Null),
        "flag_rate_at_suggestion": suggested.map(|s| finite_or_null(s.2)).unwrap_or(Value::Null),
        "curve": curve,
    })
}

/// Joins recognized lines, given as `(top, bottom, right, text)`, top to
/// bottom; lines whose vertical centres lie within half a line height of
/// each other form one row, read right to left. Blank lines are dropped.
fn reading_order_text(lines: Vec<(u32, u32, u32, String)>) -> String {
    let mut lines: Vec<(u32, u32, u32, String)> = lines
        .into_iter()
        .filter(|l| !l.3.trim().is_empty())
        .collect();
    let centre = |l: &(u32, u32, u32, String)| (l.0 + l.1) as f32 / 2.0;
    lines.sort_by(|a, b| centre(a).total_cmp(&centre(b)));
    let mut rows: Vec<Vec<(u32, u32, u32, String)>> = Vec::new();
    for line in lines {
        let height = line.1.saturating_sub(line.0).max(1) as f32;
        match rows.last_mut() {
            Some(row) if (centre(&line) - centre(&row[0])).abs() < height / 2.0 => row.push(line),
            _ => rows.push(vec![line]),
        }
    }
    rows.into_iter()
        .map(|mut row| {
            row.sort_by(|a, b| b.2.cmp(&a.2));
            row.into_iter().map(|l| l.3).collect::<Vec<_>>().join(" ")
        })
        .collect::<Vec<_>>()
        .join("\n")
}

/// Per group: ground-truth letters of the group, and how often one was read
/// as another letter of the same group (`"ت→ن": n`).
#[derive(Debug, Default, Clone, PartialEq)]
struct GroupConfusion {
    gt: usize,
    confused: usize,
    pairs: BTreeMap<String, usize>,
}

fn add_confusion(groups: &mut BTreeMap<&'static str, GroupConfusion>, gt: &str, hyp: &str) {
    let pairs = metrics::align_chars(gt, hyp);
    for (name, letters) in CONFUSION_GROUPS {
        let entry = groups.entry(name).or_default();
        for &(g, h) in &pairs {
            let Some(g) = g else { continue };
            if !letters.contains(&g) {
                continue;
            }
            entry.gt += 1;
            if let Some(h) = h
                && h != g
                && letters.contains(&h)
            {
                entry.confused += 1;
                *entry.pairs.entry(format!("{g}→{h}")).or_default() += 1;
            }
        }
    }
}

/// Peak resident set of this process in MiB, as the kernel reports it:
/// `VmHWM` on Linux, `ru_maxrss` (bytes) on macOS; `None` elsewhere.
fn peak_rss_mb() -> Option<f64> {
    #[cfg(target_os = "linux")]
    {
        let status = std::fs::read_to_string("/proc/self/status").ok()?;
        let line = status.lines().find(|l| l.starts_with("VmHWM:"))?;
        let kb: f64 = line.split_whitespace().nth(1)?.parse().ok()?;
        Some(kb / 1024.0)
    }
    #[cfg(target_os = "macos")]
    {
        #[repr(C)]
        struct RUsage {
            times: [i64; 4],
            maxrss: i64,
            rest: [i64; 13],
        }
        unsafe extern "C" {
            fn getrusage(who: i32, usage: *mut RUsage) -> i32;
        }
        let mut usage = RUsage {
            times: [0; 4],
            maxrss: 0,
            rest: [0; 13],
        };
        // SAFETY: `usage` matches the 64-bit macOS `struct rusage` layout
        // (two timevals, fourteen longs) and outlives the call; 0 is
        // RUSAGE_SELF.
        let rc = unsafe { getrusage(0, &mut usage) };
        (rc == 0).then(|| usage.maxrss as f64 / (1024.0 * 1024.0))
    }
    #[cfg(not(any(target_os = "linux", target_os = "macos")))]
    {
        None
    }
}

fn finite_or_null(x: f64) -> Value {
    if x.is_finite() { json!(x) } else { Value::Null }
}

fn mean(values: &[f64]) -> f64 {
    if values.is_empty() {
        f64::NAN
    } else {
        values.iter().sum::<f64>() / values.len() as f64
    }
}

enum Recognizer {
    Baseline(PpocrEngine),
    Strip(OtaOcrModels),
    Kraken(OtaOcrModels, Option<OtaOcrModels>),
}

fn run(args: &Args) -> Result<Value, String> {
    check_available(args)?;
    match args.mode {
        Mode::Ocr => {}
        Mode::Translit => return run_translit(args),
        Mode::E2e => return run_e2e(args),
    }
    let (label, notes) = provenance(&args.set, args.label.as_deref())?;
    let (items, skipped) = list_items(&args.set)?;
    if items.is_empty() {
        return Err(format!("{}: no image with a .gt.txt", args.set.display()));
    }
    let t_load = Instant::now();
    let engine = match args.engine {
        Engine::BaselineAr => Recognizer::Baseline(load_baseline(&args.models)?),
        Engine::Kraken => Recognizer::Kraken(
            kraken_models(
                &args.models,
                args.kraken.as_deref().unwrap_or(Path::new("")),
            )?,
            if args.fallback {
                Some(ota_models(&args.models)?)
            } else {
                None
            },
        ),
        _ => Recognizer::Strip(ota_models(&args.models)?),
    };
    let load_ms = t_load.elapsed().as_secs_f64() * 1000.0;
    let mut hyps_unrestored = Vec::new();
    let mut flagged_words: Vec<(WordLevel, f32, bool)> = Vec::new();
    let mut scored_words: Vec<ScoredWord> = Vec::new();
    let (mut digits_total, mut digits_matched, mut gt_marks) = (0usize, 0usize, 0usize);
    let (mut hyp_marks, mut vowelled_hyp_lines) = (0usize, 0usize);

    let (mut gts, mut hyps) = (Vec::new(), Vec::new());
    let (mut gts_folded, mut hyps_folded) = (Vec::new(), Vec::new());
    let mut confusion = BTreeMap::new();
    let mut times = Vec::new();
    let mut per_item = Vec::new();
    let (mut empty_hyp, mut no_boxes) = (0usize, 0usize);
    let (mut gt_words, mut missing) = (0usize, 0usize);
    let mut fallback_pages = 0usize;
    let scan_dir =
        ScratchDir(std::env::temp_dir().join(format!("ota_eval_scan_{}", std::process::id())));
    let mut scan_fallback_quads = 0usize;
    for item in &items {
        let scanned;
        let image_path: &Path = if args.scan {
            let (path, whole_frame) = scan_photo(&item.image, &scan_dir.0)?;
            scan_fallback_quads += usize::from(whole_frame);
            scanned = path;
            &scanned
        } else {
            &item.image
        };
        let gt_raw =
            std::fs::read_to_string(&item.gt).map_err(|e| format!("{}: {e}", item.gt.display()))?;
        let t;
        let mut kraken_stats = Value::Null;
        let (hyp_raw, boxes, words) = match &engine {
            Recognizer::Baseline(engine) => {
                let image = image::open(image_path)
                    .map_err(|e| format!("{}: {e}", item.image.display()))?;
                t = Instant::now();
                let (text, unrestored, boxes) = recognize_baseline(engine, &image)?;
                hyps_unrestored.push(eval_normalize(&unrestored));
                (text, boxes, Vec::new())
            }
            Recognizer::Strip(models) => {
                t = Instant::now();
                let (page, gaps) = recognize_ottoman_page_with_gaps(
                    models.clone(),
                    image_path.to_string_lossy().into_owned(),
                    "ottoman-print".to_string(),
                    &CancelToken::new(),
                )
                .map_err(|e| format!("{}: {e}", item.image.display()))?;
                kraken_stats = page_letters(&page);
                let (text, words) = page_text(&page, &gaps);
                (text, page.lines.len(), words)
            }
            Recognizer::Kraken(models, fallback) => {
                t = Instant::now();
                let (page, gaps) = recognize_ottoman_page_kraken_with_gaps(
                    models.clone(),
                    fallback.clone(),
                    image_path.to_string_lossy().into_owned(),
                    "ottoman-print".to_string(),
                    &CancelToken::new(),
                )
                .map_err(|e| format!("{}: {e}", item.image.display()))?;
                let by_kraken = page.recognizer_version.starts_with(KRAKEN_OCR_VERSION);
                fallback_pages += usize::from(!by_kraken);
                let low = page.lines.iter().filter(|l| is_low_line(l)).count();
                let page_words: Vec<&RecognizedWord> =
                    page.lines.iter().flat_map(|l| &l.words).collect();
                let flagged = page_words
                    .iter()
                    .filter(|w| w.level != WordLevel::Ok)
                    .count();
                let letters = page_letters(&page);
                kraken_stats = json!({
                    "letters": letters["letters"],
                    "readable_letters": letters["readable_letters"],
                    "letters_outside_low_lines": letters["letters_outside_low_lines"],
                    "read_by": if by_kraken { "kraken" } else { "fallback" },
                    "lines": page.lines.len(),
                    "low_lines": low,
                    "words": page_words.len(),
                    "flagged_words": flagged,
                    "mean_line_score": mean(&page.lines.iter().map(|l| l.line_confidence as f64).collect::<Vec<_>>()),
                    "line_boxes": line_boxes_of(&page),
                });
                let (text, words) = page_text(&page, &gaps);
                (text, page.lines.len(), words)
            }
        };
        let ms = t.elapsed().as_secs_f64() * 1000.0;
        times.push(ms);
        let mut gt = eval_normalize(&gt_raw);
        let mut hyp = eval_normalize(&hyp_raw);
        if args.latin_fold {
            gt = fold_latin_circumflex(&gt);
            hyp = fold_latin_circumflex(&hyp);
        }
        add_confusion(&mut confusion, &gt, &hyp);
        let (n_digits, n_matched) = digit_matches(&gt, &hyp);
        digits_total += n_digits;
        digits_matched += n_matched;
        gt_marks += mark_count(&gt_raw);
        let item_hyp_marks = mark_count(&hyp_raw);
        hyp_marks += item_hyp_marks;
        vowelled_hyp_lines += vowelled_lines(&hyp_raw);
        let mut item_words: Vec<(String, &EvalWord)> = Vec::new();
        for word in &words {
            let mut norm = eval_normalize(&word.text);
            if args.latin_fold {
                norm = fold_latin_circumflex(&norm);
            }
            for token in norm.split_whitespace() {
                item_words.push((token.to_string(), word));
            }
        }
        let tokens: Vec<String> = item_words.iter().map(|w| w.0.clone()).collect();
        let item_missing = missing_words(&gt, &tokens);
        gt_words += gt.split_whitespace().count();
        missing += item_missing;
        for ((_, w), correct) in item_words.iter().zip(word_correctness(&gt, &tokens)) {
            flagged_words.push((w.level, w.confidence, correct));
            scored_words.push(ScoredWord {
                confidence: w.confidence,
                gap_suspect: w.gap_suspect,
                correct,
            });
        }
        let hyp_chars = char_count(&hyp);
        empty_hyp += usize::from(hyp_chars == 0);
        no_boxes += usize::from(boxes == 0);
        per_item.push(json!({
            "file": item.image.file_name().and_then(|n| n.to_str()).unwrap_or(""),
            "cer": finite_or_null(metrics::cer(&gt, &hyp)),
            "wer": finite_or_null(metrics::wer(&gt, &hyp)),
            "wer_joined": finite_or_null(metrics::wer_joined(&gt, &hyp)),
            "boxes": boxes,
            "hyp_chars": hyp_chars,
            "missing_gt_words": item_missing,
            "hyp_marks": item_hyp_marks,
            "kraken_reason": if kraken_stats.is_null() { json!("Kraken statistics exist only for --engine kraken") } else { Value::Null },
            "kraken": kraken_stats,
            "ms": ms,
        }));
        gts_folded.push(fold_latin_circumflex(&eval_normalize(
            &fold_presentation_forms(&gt_raw),
        )));
        hyps_folded.push(fold_latin_circumflex(&eval_normalize(
            &fold_presentation_forms(&hyp_raw),
        )));
        gts.push(gt);
        hyps.push(hyp);
    }
    let cer = set_rate(&gts, &hyps, metrics::cer, char_count);
    let wer = set_rate(&gts, &hyps, metrics::wer, word_count);
    let wer_joined = set_rate(&gts, &hyps, metrics::wer_joined, word_count);
    let cer_folded = set_rate(&gts_folded, &hyps_folded, metrics::cer, char_count);
    let strip = matches!(engine, Recognizer::Strip(_) | Recognizer::Kraken(..));
    let engine_name = match engine {
        Recognizer::Baseline(_) => "baseline-ar",
        Recognizer::Strip(_) => "arabic-v5",
        Recognizer::Kraken(_, None) => "kraken",
        Recognizer::Kraken(_, Some(_)) => "kraken+fallback",
    };
    let mut works: BTreeMap<String, (Vec<String>, Vec<String>)> = BTreeMap::new();
    for ((item, g), h) in items.iter().zip(&gts).zip(&hyps) {
        let file = item
            .image
            .file_name()
            .and_then(|n| n.to_str())
            .unwrap_or("");
        let entry = works.entry(work_of(file).to_string()).or_default();
        entry.0.push(g.clone());
        entry.1.push(h.clone());
    }
    let per_work: BTreeMap<String, Value> = works
        .into_iter()
        .map(|(work, (g, h))| {
            let value = json!({
                "items": g.len(),
                "cer": finite_or_null(set_rate(&g, &h, metrics::cer, char_count)),
                "wer": finite_or_null(set_rate(&g, &h, metrics::wer, word_count)),
            });
            (work, value)
        })
        .collect();
    let no_flags = "baseline-ar reports line confidence only, no word-level flags";
    let (calibration, flag_rate) = word_flags(&flagged_words);
    let flag_value = |v: f64| {
        if strip {
            finite_or_null(v)
        } else {
            Value::Null
        }
    };
    let flag_reason = |v: f64| {
        if !strip {
            json!(no_flags)
        } else if v.is_finite() {
            Value::Null
        } else {
            json!("no word to score: none left Ok, or none recognized")
        }
    };
    let cer_unrestored = if strip {
        Value::Null
    } else {
        finite_or_null(set_rate(&gts, &hyps_unrestored, metrics::cer, char_count))
    };
    let cer_unrestored_reason = if strip {
        json!("the strip path orders digits from the firings; there is no unrestored text")
    } else {
        Value::Null
    };
    let (tune, tune_reason) = if !args.tune {
        (Value::Null, json!("--tune not given"))
    } else if !strip {
        (
            Value::Null,
            json!("baseline-ar reports line confidence only, no word-level flags"),
        )
    } else {
        let threshold = if engine_name.starts_with("kraken") {
            KRAKEN_OK_THRESHOLD
        } else {
            OK_THRESHOLD
        };
        (tune_report(&scored_words, threshold), Value::Null)
    };
    let digit_recall = if digits_total == 0 {
        f64::NAN
    } else {
        digits_matched as f64 / digits_total as f64
    };
    Ok(json!({
        "set": set_name(&args.set),
        "mode": "ocr",
        "engine": engine_name,
        "label": label,
        "notes": notes,
        "items": items.len(),
        "skipped_without_gt": skipped,
        "gt_chars": gts.iter().map(|g| char_count(g)).sum::<usize>(),
        "latin_fold": args.latin_fold,
        "lex": Value::Null,
        "lex_reason": if args.lex.is_some() { "--lex given but unused: ocr mode reads no lexicon" } else { "ocr mode reads no lexicon" },
        "cer": finite_or_null(cer),
        "wer": finite_or_null(wer),
        "wer_joined": finite_or_null(wer_joined),
        "cer_folded": finite_or_null(cer_folded),
        "cer_unrestored_digits": cer_unrestored,
        "cer_unrestored_digits_reason": cer_unrestored_reason,
        "digits": {
            "gt": digits_total,
            "matched": digits_matched,
            "recall": finite_or_null(digit_recall),
            "recall_reason": if digits_total == 0 { json!("no digit in the ground truth") } else { Value::Null },
        },
        "gt_marks": gt_marks,
        "hyp_marks": hyp_marks,
        "vowelled_hyp_lines": vowelled_hyp_lines,
        "empty_hyp": empty_hyp,
        "no_boxes": no_boxes,
        "no_boxes_rate": no_boxes as f64 / items.len() as f64,
        "confusion": confusion_json(&confusion),
        "calibration": flag_value(calibration),
        "calibration_reason": flag_reason(calibration),
        "flag_rate": flag_value(flag_rate),
        "flag_rate_reason": flag_reason(flag_rate),
        "words": flagged_words.len(),
        "gt_words": gt_words,
        "missing_word_rate": finite_or_null(if gt_words == 0 { f64::NAN } else { missing as f64 / gt_words as f64 }),
        "missing_word_rate_reason": if gt_words == 0 { json!("no word in the ground truth") } else { Value::Null },
        "fallback_pages": fallback_pages,
        "scan": if args.scan { json!({ "photos": items.len(), "whole_frame_quads": scan_fallback_quads }) } else { Value::Null },
        "scan_reason": if args.scan { Value::Null } else { json!("--scan not given") },
        "tune": tune,
        "tune_reason": tune_reason,
        "ms_per_page": finite_or_null(mean(&times)),
        "load_ms": load_ms,
        "peak_rss_mb": peak_rss_mb().map(finite_or_null).unwrap_or(Value::Null),
        "peak_rss_mb_reason": if peak_rss_mb().is_some() { Value::Null } else { json!("peak memory is read on Linux and macOS only") },
        "per_work": per_work,
        "per_item": per_item,
    }))
}

/// Error rate over the whole set: each item's rate weighted by its
/// ground-truth length, i.e. summed edit distances over summed length. An
/// item with empty ground truth adds the length of its hypothesis as errors.
fn set_rate(
    gts: &[String],
    hyps: &[String],
    metric: fn(&str, &str) -> f64,
    weight: fn(&str) -> usize,
) -> f64 {
    let total: usize = gts.iter().map(|g| weight(g)).sum();
    let errors: f64 = gts
        .iter()
        .zip(hyps)
        .map(|(g, h)| match weight(g) {
            0 => weight(h) as f64,
            w => metric(g, h) * w as f64,
        })
        .sum();
    if total == 0 {
        return if errors == 0.0 { 0.0 } else { 1.0 };
    }
    errors / total as f64
}

/// Folder name of the set only, so a report never carries a local path.
fn set_name(set: &Path) -> String {
    // Only a path ending in `.` or `..` has no name of its own; any other path
    // keeps the name the user gave, even when it is a symlink.
    let resolved = match set.file_name() {
        Some(_) => set.to_path_buf(),
        None => std::fs::canonicalize(set).unwrap_or_else(|_| set.to_path_buf()),
    };
    resolved
        .file_name()
        .and_then(|n| n.to_str())
        .filter(|n| !n.is_empty())
        .unwrap_or("unknown")
        .to_string()
}

fn char_count(s: &str) -> usize {
    s.chars().count()
}

fn word_count(s: &str) -> usize {
    s.split_whitespace().count()
}

fn confusion_json(groups: &BTreeMap<&'static str, GroupConfusion>) -> Value {
    let mut out = serde_json::Map::new();
    for (name, g) in groups {
        out.insert(
            (*name).to_string(),
            json!({
                "gt": g.gt,
                "confused": g.confused,
                "rate": finite_or_null(if g.gt == 0 { f64::NAN } else { g.confused as f64 / g.gt as f64 }),
                "pairs": g.pairs,
            }),
        );
    }
    Value::Object(out)
}

/// Lower case by Turkish rules (`I` → `ı`, `İ` → `i`).
fn turkish_lower(s: &str) -> String {
    s.chars()
        .flat_map(|c| match c {
            'I' => vec!['ı'],
            'İ' => vec!['i'],
            c => c.to_lowercase().collect(),
        })
        .collect()
}

/// Reading as compared without folding: Turkish lower case, words joined
/// by single spaces.
fn latin_plain(s: &str) -> String {
    turkish_lower(s)
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// [`latin_plain`] with circumflexes and apostrophes dropped, which sources
/// mark inconsistently (itilâf / itilaf, sanʼat / san'at / sanat).
fn latin_folded(s: &str) -> String {
    fold_latin_circumflex(&latin_plain(s))
        .chars()
        .filter(|c| !matches!(c, '\'' | '’' | '‘' | 'ʼ' | 'ʻ'))
        .collect()
}

/// Latin text without punctuation, for comparing whole lines.
fn latin_words(s: &str) -> String {
    let kept: String = turkish_lower(s)
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || matches!(c, '\'' | '’' | 'ʼ' | '-') {
                c
            } else {
                ' '
            }
        })
        .collect();
    kept.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn source_name(s: OtaSource) -> &'static str {
    match s {
        OtaSource::Lexicon => "lexicon",
        OtaSource::Morph => "morph",
        OtaSource::Rule => "rule",
        OtaSource::User => "user",
        OtaSource::Quote => "quote",
        OtaSource::Number => "number",
        OtaSource::Punct => "punct",
    }
}

fn open_engine(lex: &Path) -> Result<std::sync::Arc<OtaEngine>, String> {
    OtaEngine::open(lex.to_string_lossy().into_owned())
        .map_err(|e| format!("{}: {e}", lex.display()))
}

#[derive(Default)]
struct SourceTally {
    words: usize,
    gt_chars: usize,
    edits_folded: usize,
}

/// `--mode translit`: S5a-style word list through the transliteration
/// engine. The report holds numbers only, never a word.
fn run_translit(args: &Args) -> Result<Value, String> {
    let label = args
        .label
        .clone()
        .ok_or("--mode translit needs --label (the word list has no manifest)")?;
    let lex = args.lex.as_ref().ok_or("--mode translit needs --lex")?;
    let text =
        std::fs::read_to_string(&args.set).map_err(|e| format!("{}: {e}", args.set.display()))?;
    let mut lines = text.lines();
    let header: Vec<&str> = lines.next().unwrap_or("").split('\t').collect();
    let col = |name: &str| {
        header
            .iter()
            .position(|h| h.trim() == name)
            .ok_or(format!("{}: no '{name}' column", args.set.display()))
    };
    let (ar_col, lat_col) = (col("arabic")?, col("latin")?);
    let engine = open_engine(lex)?;
    let (mut gts, mut hyps, mut gts_f, mut hyps_f) = (vec![], vec![], vec![], vec![]);
    let (mut ok, mut check, mut guess, mut covered) = (0usize, 0usize, 0usize, 0usize);
    let (mut ok_wrong, mut ok_wrong_unfolded) = (0usize, 0usize);
    let (mut correct, mut correct_f, mut skipped) = (0usize, 0usize, 0usize);
    let mut by_source: BTreeMap<&'static str, SourceTally> = BTreeMap::new();
    let t = Instant::now();
    for row in lines.filter(|l| !l.trim().is_empty()) {
        if args.limit.is_some_and(|n| gts.len() >= n) {
            break;
        }
        let cols: Vec<&str> = row.split('\t').collect();
        let (Some(arabic), Some(latin)) = (cols.get(ar_col), cols.get(lat_col)) else {
            skipped += 1;
            continue;
        };
        if arabic.trim().is_empty() || latin.trim().is_empty() {
            skipped += 1;
            continue;
        }
        // A list entry is a word, never a quotation.
        let s = engine.sentence(arabic.trim().to_string(), vec![], vec![], true);
        let words: Vec<&OtaToken> = s
            .tokens
            .iter()
            .filter(|t| t.source != OtaSource::Punct)
            .collect();
        let hyp = words
            .iter()
            .map(|t| {
                t.latin
                    .get(t.chosen as usize)
                    .map_or("", |c| c.text.as_str())
            })
            .collect::<Vec<_>>()
            .join(" ");
        let level = words
            .iter()
            .map(|t| t.level)
            .max()
            .unwrap_or(OtaLevel::Guess);
        let source = words.first().map_or(OtaSource::Rule, |t| t.source);
        let (gt, hyp) = (latin_plain(latin), latin_plain(&hyp));
        let (gt_f, hyp_f) = (latin_folded(latin), latin_folded(&hyp));
        let right = gt == hyp;
        let right_f = gt_f == hyp_f;
        correct += usize::from(right);
        correct_f += usize::from(right_f);
        match level {
            OtaLevel::Ok => {
                ok += 1;
                ok_wrong += usize::from(!right_f);
                ok_wrong_unfolded += usize::from(!right);
            }
            OtaLevel::Check => check += 1,
            OtaLevel::Guess => guess += 1,
        }
        if matches!(
            source,
            OtaSource::Lexicon | OtaSource::Morph | OtaSource::User
        ) {
            covered += 1;
        }
        let tally = by_source.entry(source_name(source)).or_default();
        tally.words += 1;
        tally.gt_chars += char_count(&gt_f);
        let gt_chars: Vec<char> = gt_f.chars().collect();
        let hyp_chars: Vec<char> = hyp_f.chars().collect();
        tally.edits_folded += metrics::levenshtein(&gt_chars, &hyp_chars);
        gts.push(gt);
        hyps.push(hyp);
        gts_f.push(gt_f);
        hyps_f.push(hyp_f);
    }
    let n = gts.len();
    if n == 0 {
        return Err(format!(
            "{}: no word with a Latin reading",
            args.set.display()
        ));
    }
    let rate = |a: usize, b: usize| {
        if b == 0 {
            Value::Null
        } else {
            finite_or_null(a as f64 / b as f64)
        }
    };
    let cer = set_rate(&gts, &hyps, metrics::cer, char_count);
    let cer_folded = set_rate(&gts_f, &hyps_f, metrics::cer, char_count);
    let wrong_ok = if ok == 0 {
        f64::NAN
    } else {
        ok_wrong as f64 / ok as f64
    };
    let sources: serde_json::Map<String, Value> = by_source
        .iter()
        .map(|(name, t)| {
            (
                name.to_string(),
                json!({
                    "words": t.words,
                    "cer_folded": rate(t.edits_folded, t.gt_chars),
                }),
            )
        })
        .collect();
    let passed = ok > 0 && wrong_ok <= WRONG_OK_GATE;
    Ok(json!({
        "set": args.set.file_stem().and_then(|s| s.to_str()).unwrap_or("unknown"),
        "mode": "translit",
        "label": label,
        "notes": [NO_HUMAN_CHECK_NOTE],
        "items": n,
        "skipped": skipped,
        "lex": engine.lexicon_version(),
        "ok_words": ok,
        "wrong_ok_rate": finite_or_null(wrong_ok),
        "wrong_ok_rate_unfolded": rate(ok_wrong_unfolded, ok),
        "wrong_ok_of_all_words": rate(ok_wrong, n),
        "wrong_ok_reason": if ok == 0 { json!("no word was read OK") } else { Value::Null },
        "cer": finite_or_null(cer),
        "cer_folded": finite_or_null(cer_folded),
        "word_accuracy": rate(correct, n),
        "word_accuracy_folded": rate(correct_f, n),
        "ok_rate": rate(ok, n),
        "check_rate": rate(check, n),
        "guess_rate": rate(guess, n),
        "coverage": rate(covered, n),
        "by_source": sources,
        "gate": {
            "wrong_ok_max": WRONG_OK_GATE,
            "cer_folded_target": CER_FOLDED_TARGET,
            "wrong_ok_passed": passed,
            "cer_folded_met": cer_folded <= CER_FOLDED_TARGET,
            "passed": passed,
        },
        "ms_total": t.elapsed().as_secs_f64() * 1000.0,
    }))
}

/// Recognized line as one sentence for the engine: words joined by single
/// spaces, each word's level as a UTF-16 span.
fn line_sentence(words: &[RecognizedWord]) -> (String, Vec<OcrWordSpan>) {
    let mut text = String::new();
    let mut spans = Vec::new();
    let mut at = 0u32;
    for w in words.iter().filter(|w| !w.text.trim().is_empty()) {
        if !text.is_empty() {
            text.push(' ');
            at += 1;
        }
        let len = w.text.encode_utf16().count() as u32;
        text.push_str(&w.text);
        spans.push(OcrWordSpan {
            start: at,
            end: at + len,
            level: w.level,
        });
        at += len;
    }
    (text, spans)
}

/// The sentence's Latin text with the capital the engine gave its first
/// word undone (Turkish İ → i, I → ı), unless the chosen reading itself is
/// capitalised (a name).
fn lower_line_start(s: &OtaSentence) -> String {
    let first = s
        .tokens
        .iter()
        .zip(&s.latin_ranges)
        .find(|(t, r)| t.source != OtaSource::Punct && r.end > r.start);
    let Some((t, r)) = first else {
        return s.latin.clone();
    };
    let reading = t
        .latin
        .get(t.chosen as usize)
        .map_or("", |c| c.text.as_str());
    if r.start != 0
        || reading.chars().next().is_some_and(char::is_uppercase)
        || !matches!(
            t.source,
            OtaSource::Lexicon | OtaSource::Morph | OtaSource::Rule | OtaSource::User
        )
    {
        return s.latin.clone();
    }
    let mut chars = s.latin.chars();
    let Some(c) = chars.next() else {
        return String::new();
    };
    let lower: String = match c {
        'İ' => "i".to_string(),
        'I' => "ı".to_string(),
        c => c.to_lowercase().collect(),
    };
    lower + chars.as_str()
}

/// `--mode e2e`: page image → strip-path recognition → transliteration,
/// compared with Latin ground truth. Numbers only in the report.
fn run_e2e(args: &Args) -> Result<Value, String> {
    let (label, notes) = provenance(&args.set, args.label.as_deref())?;
    let lex = args.lex.as_ref().ok_or("--mode e2e needs --lex")?;
    let (mut items, skipped) = list_items(&args.set)?;
    if let Some(n) = args.limit {
        items.truncate(n);
    }
    if items.is_empty() {
        return Err(format!("{}: no image with a .gt.txt", args.set.display()));
    }
    let models = ota_models(&args.models)?;
    let engine = open_engine(lex)?;
    let (mut gts, mut hyps, mut gts_f, mut hyps_f) = (vec![], vec![], vec![], vec![]);
    let mut times = Vec::new();
    let mut per_item = Vec::new();
    let mut levels: BTreeMap<&'static str, usize> = BTreeMap::new();
    let mut word_levels: BTreeMap<&'static str, usize> = BTreeMap::new();
    let mut sources: BTreeMap<&'static str, usize> = BTreeMap::new();
    // Lines copied as an Arabic or Persian quotation instead of read.
    let (mut lines_read, mut quote_lines) = (0usize, 0usize);
    for item in &items {
        let gt_raw =
            std::fs::read_to_string(&item.gt).map_err(|e| format!("{}: {e}", item.gt.display()))?;
        let t = Instant::now();
        let (page, _gaps) = recognize_ottoman_page_with_gaps(
            models.clone(),
            item.image.to_string_lossy().into_owned(),
            "ottoman-print".to_string(),
            &CancelToken::new(),
        )
        .map_err(|e| format!("{}: {e}", item.image.display()))?;
        let mut latin: Vec<String> = Vec::new();
        for line in &page.lines {
            let (text, spans) = line_sentence(&line.words);
            if text.is_empty() {
                continue;
            }
            let s = engine.sentence(text, spans, vec![], false);
            lines_read += 1;
            if s.quote != QuoteKind::None {
                quote_lines += 1;
            }
            for tok in &s.tokens {
                let level = match tok.level {
                    OtaLevel::Ok => "ok",
                    OtaLevel::Check => "check",
                    OtaLevel::Guess => "guess",
                };
                *sources.entry(source_name(tok.source)).or_default() += 1;
                *levels.entry(level).or_default() += 1;
                if !matches!(tok.source, OtaSource::Punct | OtaSource::Number) {
                    *word_levels.entry(level).or_default() += 1;
                }
            }
            // A recognized line is not a sentence: the engine's capital
            // stands only where the previous line ended one.
            let continues = latin
                .last()
                .is_some_and(|prev| !prev.trim_end().ends_with(['.', '!', '?', ':']));
            latin.push(if continues {
                lower_line_start(&s)
            } else {
                s.latin
            });
        }
        let ms = t.elapsed().as_secs_f64() * 1000.0;
        times.push(ms);
        let hyp_raw = latin.join(" ");
        let (gt, hyp) = (latin_words(&gt_raw), latin_words(&hyp_raw));
        let (gt_f, hyp_f) = (latin_folded(&gt), latin_folded(&hyp));
        per_item.push(json!({
            "file": item.image.file_name().and_then(|n| n.to_str()).unwrap_or(""),
            "cer": finite_or_null(metrics::cer(&gt, &hyp)),
            "cer_folded": finite_or_null(metrics::cer(&gt_f, &hyp_f)),
            "lines": page.lines.len(),
            "ms": ms,
        }));
        gts.push(gt);
        hyps.push(hyp);
        gts_f.push(gt_f);
        hyps_f.push(hyp_f);
    }
    let tokens: usize = levels.values().sum();
    let words: usize = word_levels.values().sum();
    let share = |m: &BTreeMap<&'static str, usize>, n: usize| -> serde_json::Map<String, Value> {
        m.iter()
            .map(|(k, v)| (k.to_string(), finite_or_null(*v as f64 / n.max(1) as f64)))
            .collect()
    };
    Ok(json!({
        "set": set_name(&args.set),
        "mode": "e2e",
        "engine": "arabic-v5",
        "label": label,
        "notes": notes,
        "items": items.len(),
        "skipped_without_gt": skipped,
        "lex": engine.lexicon_version(),
        "gt_chars": gts.iter().map(|g| char_count(g)).sum::<usize>(),
        "cer": finite_or_null(set_rate(&gts, &hyps, metrics::cer, char_count)),
        "wer": finite_or_null(set_rate(&gts, &hyps, metrics::wer, word_count)),
        "cer_folded": finite_or_null(set_rate(&gts_f, &hyps_f, metrics::cer, char_count)),
        "wer_folded": finite_or_null(set_rate(&gts_f, &hyps_f, metrics::wer, word_count)),
        "tokens": tokens,
        "token_levels": share(&levels, tokens),
        "token_sources": share(&sources, tokens),
        "word_tokens": words,
        "word_levels": share(&word_levels, words),
        "lines_read": lines_read,
        "quote_lines": quote_lines,
        "ms_per_page": finite_or_null(mean(&times)),
        "peak_rss_mb": peak_rss_mb().map(finite_or_null).unwrap_or(Value::Null),
        "peak_rss_mb_reason": if peak_rss_mb().is_some() { Value::Null } else { json!("peak memory is read on Linux and macOS only") },
        "per_item": per_item,
    }))
}

fn main() -> ExitCode {
    let argv: Vec<String> = std::env::args().skip(1).collect();
    let args = match parse_args(&argv) {
        Ok(a) => a,
        Err(e) => {
            eprintln!("ota_eval: {e}");
            return ExitCode::from(2);
        }
    };
    match run(&args) {
        Ok(report) => {
            let text = serde_json::to_string_pretty(&report).expect("report serializes");
            if let Err(e) = std::fs::write(&args.out, text) {
                eprintln!("ota_eval: {}: {e}", args.out.display());
                return ExitCode::from(1);
            }
            if args.mode == Mode::Translit {
                println!(
                    "{} words, label {}: wrong OK {} CER {} CER(folded) {} OK {} CHECK {} GUESS {} coverage {} gate {}",
                    report["items"],
                    report["label"],
                    report["wrong_ok_rate"],
                    report["cer"],
                    report["cer_folded"],
                    report["ok_rate"],
                    report["check_rate"],
                    report["guess_rate"],
                    report["coverage"],
                    report["gate"]["passed"],
                );
                return ExitCode::SUCCESS;
            }
            if args.mode == Mode::E2e {
                println!(
                    "{} items, label {}: CER {} WER {} CER(folded) {} WER(folded) {} word levels {} quote lines {}/{} ms/page {}",
                    report["items"],
                    report["label"],
                    report["cer"],
                    report["wer"],
                    report["cer_folded"],
                    report["wer_folded"],
                    report["word_levels"],
                    report["quote_lines"],
                    report["lines_read"],
                    report["ms_per_page"],
                );
                return ExitCode::SUCCESS;
            }
            println!(
                "{} items, label {}: CER {} WER {} WER(joined) {} CER(folded) {} calibration {} flag rate {} ms/page {}{}",
                report["items"],
                report["label"],
                report["cer"],
                report["wer"],
                report["wer_joined"],
                report["cer_folded"],
                report["calibration"],
                report["flag_rate"],
                report["ms_per_page"],
                report["notes"]
                    .as_array()
                    .map(|n| n
                        .iter()
                        .filter_map(Value::as_str)
                        .map(|s| format!(" — {s}"))
                        .collect::<String>())
                    .unwrap_or_default()
            );
            ExitCode::SUCCESS
        }
        Err(e) => {
            eprintln!("ota_eval: {e}");
            ExitCode::from(1)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn argv(s: &str) -> Vec<String> {
        s.split_whitespace().map(String::from).collect()
    }

    #[test]
    fn unavailable_modes_and_engines_are_rejected() {
        for line in [
            "--set s --mode translit --models m --out o",
            "--set s --mode e2e --models m --out o",
            "--set s --mode e2e --lex l --models m --out o",
            "--set s --mode e2e --engine arabic-v5 --lex l --out o",
            "--set s --mode ocr --out o",
            "--set s --mode ocr --engine ota-rec --models m --out o",
        ] {
            let args = parse_args(&argv(line)).expect("parses");
            assert!(check_available(&args).is_err(), "{line}");
        }
        let args = parse_args(&argv("--set s --mode ocr --models m --out o")).expect("parses");
        assert_eq!(args.engine, Engine::BaselineAr);
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode ocr --engine arabic-v5 --tune --models m --out o",
        ))
        .expect("parses");
        assert_eq!(args.engine, Engine::ArabicV5);
        assert!(args.tune);
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode ocr --engine kraken --tune --models m --kraken k --out o",
        ))
        .expect("parses");
        assert_eq!(args.engine, Engine::Kraken);
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode ocr --engine kraken --models m --out o",
        ))
        .expect("parses");
        assert!(check_available(&args).is_err());
        // Only the strip path reports word confidences to tune.
        let args =
            parse_args(&argv("--set s --mode ocr --tune --models m --out o")).expect("parses");
        assert!(check_available(&args).is_err());
        assert!(parse_args(&argv("--set s --mode ocr --models m --out o --label mine")).is_err());
    }

    #[test]
    fn scan_applies_to_ocr_only() {
        let args = parse_args(&argv(
            "--set s --mode ocr --engine arabic-v5 --scan --models m --out o",
        ))
        .expect("parses");
        assert!(args.scan);
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode e2e --engine arabic-v5 --scan --lex l --models m --out o",
        ))
        .expect("parses");
        assert!(check_available(&args).is_err());
    }

    #[test]
    fn scratch_dir_is_removed_with_its_pages_when_dropped() {
        let dir =
            std::env::temp_dir().join(format!("ota_eval_scratch_test_{}", std::process::id()));
        std::fs::create_dir_all(dir.join("sub")).expect("dir");
        std::fs::write(dir.join("sub/page.processed.jpg"), b"x").expect("page");
        drop(ScratchDir(dir.clone()));
        assert!(!dir.exists());
    }

    #[test]
    fn scan_photo_flattens_the_page_found_on_the_desk() {
        // A light page on a dark desk: the scanner finds it and writes the flattened page.
        let dir = std::env::temp_dir().join(format!("ota_eval_scan_test_{}", std::process::id()));
        std::fs::create_dir_all(&dir).expect("dir");
        let photo = dir.join("desk.jpg");
        let mut image = image::RgbImage::from_pixel(800, 1000, image::Rgb([60, 45, 35]));
        for y in 150..850 {
            for x in 150..650 {
                image.put_pixel(x, y, image::Rgb([240, 238, 230]));
            }
        }
        image.save(&photo).expect("photo");
        let (processed, whole_frame) = scan_photo(&photo, &dir.join("out")).expect("scans");
        assert!(!whole_frame);
        let page = image::open(&processed).expect("processed page");
        // The page is about 500 x 700 px; the desk around it is cut away.
        assert!(
            page.width() < 700 && page.height() < 900,
            "{}x{}",
            page.width(),
            page.height()
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn work_is_the_file_name_prefix() {
        assert_eq!(work_of("mecelle_p040.png"), "mecelle");
        assert_eq!(work_of("rubab_p060.jpg"), "rubab");
        assert_eq!(work_of("line07.png"), "line07");
    }

    /// Re-measures S3 through the real Kraken path with the app's fallback
    /// when the set and models are on this machine: `OTA_S3` (set folder),
    /// `OTA_MODELS` (detector and Arabic recognizer folder) and `OTA_KRAKEN`
    /// (unpacked pack folder). Set CER must be at most 0.08, and the CER of
    /// every work at most 0.10: the set gate alone lets the easy Mecelle
    /// pages carry the verse of Rübâb (0.083 on the Mac, 0.095 on the
    /// emulator).
    #[test]
    #[ignore = "needs the S3 set and the Kraken pack on disk"]
    fn kraken_reads_s3_within_the_gate() {
        let var = |k: &str| std::env::var(k).unwrap_or_else(|_| panic!("{k} is not set"));
        let args = Args {
            set: PathBuf::from(var("OTA_S3")),
            mode: Mode::Ocr,
            models: PathBuf::from(var("OTA_MODELS")),
            lex: None,
            kraken: Some(PathBuf::from(var("OTA_KRAKEN"))),
            fallback: true,
            scan: false,
            engine: Engine::Kraken,
            latin_fold: false,
            tune: false,
            label: Some("public-domain".to_string()),
            limit: None,
            out: PathBuf::new(),
        };
        let report = run(&args).expect("runs");
        let cer = report["cer"].as_f64().expect("cer");
        assert!(cer <= 0.08, "S3 CER {cer}");
        let works = report["per_work"].as_object().expect("per_work");
        assert!(!works.is_empty());
        for (work, stats) in works {
            let work_cer = stats["cer"].as_f64().expect("work cer");
            assert!(work_cer <= 0.10, "{work} CER {work_cer}");
        }
        assert_eq!(report["engine"], "kraken+fallback");
    }

    #[test]
    fn translit_and_e2e_need_their_inputs_only() {
        let args =
            parse_args(&argv("--set s.tsv --mode translit --lex l --out o")).expect("parses");
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode e2e --engine arabic-v5 --lex l --models m --limit 5 --out o",
        ))
        .expect("parses");
        assert_eq!(args.limit, Some(5));
        assert!(check_available(&args).is_ok());
        assert!(parse_args(&argv("--set s --mode ocr --models m --limit 0 --out o")).is_err());
    }

    #[test]
    fn latin_comparison_folds_case_circumflex_and_apostrophe() {
        assert_eq!(latin_plain(" İtilâf  Işık "), "itilâf ışık");
        assert_eq!(latin_folded("San'at İtilâf"), "sanat itilaf");
        assert_eq!(
            latin_words("Kitap, kalem; (devlet-i aliyye)."),
            "kitap kalem devlet-i aliyye"
        );
    }

    #[test]
    fn line_sentence_spans_are_utf16_word_bounds() {
        use translator::doc_align::{DocumentPoint, DocumentQuad};
        let p = DocumentPoint { x: 0.0, y: 0.0 };
        let word = |text: &str, level| RecognizedWord {
            text: text.to_string(),
            quad: DocumentQuad {
                top_left: p,
                top_right: p,
                bottom_right: p,
                bottom_left: p,
            },
            confidence: 1.0,
            level,
        };
        let (text, spans) = line_sentence(&[
            word("کتاب", WordLevel::Ok),
            word(" ", WordLevel::Ok),
            word("قلم", WordLevel::Unreadable),
        ]);
        assert_eq!(text, "کتاب قلم");
        assert_eq!(spans.len(), 2);
        assert_eq!(
            (spans[1].start, spans[1].end, spans[1].level),
            (5, 8, WordLevel::Unreadable)
        );
    }

    #[test]
    fn continued_line_loses_only_the_engine_capital() {
        use bindings::ota::translit::{OtaCandidate, TextRange};
        let sentence = |latin: &str, reading: &str| {
            let n = latin.split(' ').next().unwrap().encode_utf16().count() as u32;
            OtaSentence {
                tokens: vec![OtaToken {
                    index: 0,
                    src_start: 0,
                    src_end: 4,
                    form: String::new(),
                    latin: vec![OtaCandidate {
                        text: reading.to_string(),
                        score: 1.0,
                        stem: None,
                        suffixes: vec![],
                        lex_id: None,
                    }],
                    chosen: 0,
                    source: OtaSource::Lexicon,
                    level: OtaLevel::Ok,
                    ocr_level: WordLevel::Ok,
                }],
                latin: latin.to_string(),
                latin_ranges: vec![TextRange {
                    token: 0,
                    start: 0,
                    end: n,
                }],
                modern: latin.to_string(),
                modern_ranges: vec![],
                modern_replaced: vec![],
                quote: QuoteKind::None,
            }
        };
        assert_eq!(lower_line_start(&sentence("İş kitap", "iş")), "iş kitap");
        assert_eq!(lower_line_start(&sentence("Işık", "ışık")), "ışık");
        assert_eq!(
            lower_line_start(&sentence("Ahmed geldi", "Ahmed")),
            "Ahmed geldi"
        );
    }

    #[test]
    fn hypothesis_words_are_correct_only_where_they_align_to_the_same_word() {
        let hyp = ["سنه", "١٣٢٦", "کناب", "جدید", "زائد"].map(String::from);
        assert_eq!(
            word_correctness("سنه ١٣٢٦ کتاب جدید", &hyp),
            vec![true, true, false, true, false]
        );
        assert_eq!(word_correctness("", &hyp[..1]), vec![false]);
        assert!(word_correctness("سنه", &[]).is_empty());
    }

    #[test]
    fn vowelled_lines_need_marks_on_three_letters_in_ten() {
        // "كَتَبَ" all three letters marked; "كتاب" none; "كِتاب" one of four.
        assert_eq!(vowelled_lines("كَتَبَ\nكتاب\nكِتاب"), 1);
        // One of six letters marked, then two of six.
        assert_eq!(vowelled_lines("كِتابلر"), 0);
        assert_eq!(vowelled_lines("كِتَابلر"), 1);
        assert_eq!(mark_count("كَتَبَ"), 3);
        assert_eq!(vowelled_lines("Société ١٢"), 0);
    }

    #[test]
    fn missing_words_are_ground_truth_words_without_a_hypothesis_word() {
        let hyp = ["سنه", "کناب"].map(String::from);
        // جدید and ١٣٢٦ are not read at all; کتاب is read wrong.
        assert_eq!(missing_words("سنه ١٣٢٦ کتاب جدید", &hyp), 2);
        assert_eq!(missing_words("سنه کتاب", &[]), 2);
        assert_eq!(missing_words("", &hyp), 0);
        assert_eq!(
            missing_words("سنه", &["سنه".to_string(), "زائد".to_string()]),
            0
        );
    }

    #[test]
    fn fallback_is_a_kraken_ocr_option_only() {
        let args = parse_args(&argv(
            "--set s --mode ocr --engine kraken --fallback --models m --kraken k --out o",
        ))
        .expect("parses");
        assert!(args.fallback);
        assert!(check_available(&args).is_ok());
        let args = parse_args(&argv(
            "--set s --mode ocr --engine arabic-v5 --fallback --models m --out o",
        ))
        .expect("parses");
        assert!(check_available(&args).is_err());
    }

    #[test]
    fn tune_suggests_the_lowest_threshold_meeting_the_target() {
        // Below 0.70 half the words are wrong; from 0.70 every word is right.
        let mut words = Vec::new();
        for i in 0..20 {
            words.push(ScoredWord {
                confidence: 0.70 + i as f32 * 0.01,
                gap_suspect: false,
                correct: true,
            });
            words.push(ScoredWord {
                confidence: 0.505 + (i % 10) as f32 * 0.01,
                gap_suspect: false,
                correct: i % 2 == 0,
            });
        }
        // A suspect gap stays flagged whatever its confidence.
        words.push(ScoredWord {
            confidence: 0.99,
            gap_suspect: true,
            correct: false,
        });
        let report = tune_report(&words, OK_THRESHOLD);
        let t = report["suggested_ok_threshold"]
            .as_f64()
            .expect("threshold");
        assert!((t - 0.60).abs() < 1e-6, "{report}");
        assert!(report["calibration_at_suggestion"].as_f64().unwrap() >= 0.95);
        assert!((report["calibration_at_current"].as_f64().unwrap() - 1.0).abs() < 1e-9);
        // Nothing meets the target: no suggestion, never a made-up one.
        let wrong = vec![ScoredWord {
            confidence: 0.9,
            gap_suspect: false,
            correct: false,
        }];
        assert!(tune_report(&wrong, OK_THRESHOLD)["suggested_ok_threshold"].is_null());
    }

    #[test]
    fn digit_recall_counts_digits_that_survive_in_order() {
        // "ماده ١٢٣ سنه ١٣٢٦": one number lost, one read with a digit dropped.
        let (total, matched) = digit_matches("ماده ١٢٣ سنه ١٣٢٦", "ماده سنه ١٣٢");
        assert_eq!((total, matched), (7, 3));
        // Reversed digits do not count as matched in full.
        let (total, matched) = digit_matches("١٣٢٦", "٦٢٣١");
        assert_eq!(total, 4);
        assert!(matched < 4, "{matched}");
        assert_eq!(digit_matches("کتاب", "کتاب"), (0, 0));
    }

    #[test]
    fn marks_are_counted_on_raw_ground_truth() {
        assert_eq!(mark_count("دَوْلَتِ عَلِيَّه"), 8);
        assert_eq!(mark_count("دولت علیه"), 0);
        assert_eq!(mark_count("\u{0670}"), 1);
    }

    #[test]
    fn page_words_carry_their_gap_flags() {
        use bindings::scan::{RecognizedLine, RecognizedWord, TextDirection};
        use translator::doc_align::{DocumentPoint, DocumentQuad};
        let quad = DocumentQuad::from_corners([DocumentPoint { x: 0.0, y: 0.0 }; 4]);
        let word = |text: &str, confidence: f32, level| RecognizedWord {
            text: text.to_string(),
            quad: quad.clone(),
            confidence,
            level,
        };
        let line = |words| RecognizedLine {
            words,
            direction: TextDirection::Rtl,
            script: "Arab".to_string(),
            line_confidence: 0.7,
            quad: quad.clone(),
        };
        let page = RecognizedPage {
            recognizer_id: "ottoman-print".to_string(),
            recognizer_version: "test".to_string(),
            width: 10,
            height: 10,
            lines: vec![
                line(vec![word("کتاب", 0.7, WordLevel::Check)]),
                line(vec![
                    word("سنه", 0.9, WordLevel::Ok),
                    word("جدید", 0.6, WordLevel::Check),
                ]),
            ],
        };
        let (text, words) = page_text(&page, &[vec![false], vec![false, true]]);
        assert_eq!(text, "کتاب\nسنه جدید");
        let flags: Vec<bool> = words.iter().map(|w| w.gap_suspect).collect();
        // A gap-suspect word below the Ok threshold is told apart from a
        // plain low-confidence one.
        assert_eq!(flags, [false, false, true]);
    }

    #[test]
    fn word_flags_follow_the_levels() {
        let words = vec![
            (WordLevel::Ok, 0.9, true),
            (WordLevel::Check, 0.6, false),
            (WordLevel::Unreadable, 0.2, false),
            (WordLevel::Ok, 0.95, false),
        ];
        let (calibration, flag_rate) = word_flags(&words);
        assert!((calibration - 0.5).abs() < 1e-9);
        assert!((flag_rate - 0.5).abs() < 1e-9);
    }

    #[test]
    fn confusion_counts_dot_group_substitution() {
        let mut groups = BTreeMap::new();
        add_confusion(&mut groups, "کتاب", "کناب");
        let dots = &groups["ب/ت/ث/ن/ی"];
        assert_eq!(dots.gt, 2);
        assert_eq!(dots.confused, 1);
        assert_eq!(dots.pairs.get("ت→ن"), Some(&1));
        assert_eq!(groups["ک/گ/ڭ"].gt, 1);
        assert_eq!(groups["ک/گ/ڭ"].confused, 0);
        let mut groups = BTreeMap::new();
        add_confusion(&mut groups, "شرح", "سزخ");
        assert_eq!(groups["س/ش"].pairs.get("ش→س"), Some(&1));
        assert_eq!(groups["ر/ز/ژ"].pairs.get("ر→ز"), Some(&1));
        assert_eq!(groups["ج/چ/ح/خ"].pairs.get("ح→خ"), Some(&1));
        // A substitution across groups is not a dot confusion.
        let mut groups = BTreeMap::new();
        add_confusion(&mut groups, "ب", "و");
        assert_eq!(groups["ب/ت/ث/ن/ی"].confused, 0);
    }

    #[test]
    fn confusion_counts_script_variant_shift() {
        let mut groups = BTreeMap::new();
        add_confusion(&mut groups, "خانه بی", "خانہ بے");
        let heh = &groups["ه/ہ/ھ/ە"];
        assert_eq!(heh.gt, 1);
        assert_eq!(heh.confused, 1);
        assert_eq!(heh.pairs.get("ه→ہ"), Some(&1));
        assert_eq!(groups["ی/ے"].pairs.get("ی→ے"), Some(&1));
        // ه→ہ is not a ه/ة confusion; ی→ے is not a dot confusion.
        assert_eq!(groups["ه/ة"].confused, 0);
        assert_eq!(groups["ب/ت/ث/ن/ی"].confused, 0);
    }

    #[test]
    fn set_name_resolves_dot_paths() {
        let cwd = std::env::current_dir().unwrap();
        let expected = cwd.file_name().unwrap().to_str().unwrap().to_string();
        assert_eq!(set_name(Path::new(".")), expected);
        let parent = cwd.parent().unwrap().file_name().unwrap().to_str().unwrap();
        assert_eq!(set_name(&cwd.join("..")), parent);
        assert_eq!(set_name(Path::new("/")), "unknown");
    }

    #[cfg(unix)]
    #[test]
    fn set_name_keeps_the_given_symlink_name() {
        let dir = std::env::temp_dir().join(format!("ota_eval_set_name_{}", std::process::id()));
        let target = dir.join("target_set");
        let link = dir.join("given_set");
        std::fs::create_dir_all(&target).unwrap();
        let _ = std::fs::remove_file(&link);
        std::os::unix::fs::symlink(&target, &link).unwrap();
        let name = set_name(&link);
        std::fs::remove_dir_all(&dir).unwrap();
        assert_eq!(name, "given_set");
    }

    #[test]
    fn set_total_weights_items_by_length() {
        let v = |xs: &[&str]| xs.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        // 1 error in 4 letters plus 0 errors in 1 letter: 1 / 5.
        let rate = set_rate(
            &v(&["کتاب", "و"]),
            &v(&["کناب", "و"]),
            metrics::cer,
            char_count,
        );
        assert!((rate - 0.2).abs() < 1e-12);
        let rate = set_rate(
            &v(&["کتاب خانه", "و"]),
            &v(&["کناب خانه", "و"]),
            metrics::wer,
            word_count,
        );
        assert!((rate - 1.0 / 3.0).abs() < 1e-12);
        // An item without ground-truth text counts its hypothesis as errors.
        let rate = set_rate(
            &v(&["کتاب", ""]),
            &v(&["کتاب", "ب"]),
            metrics::cer,
            char_count,
        );
        assert!((rate - 0.25).abs() < 1e-12);
    }

    #[test]
    fn reading_order_is_right_to_left_then_top_to_bottom() {
        let line = |top, bottom, right, text: &str| (top, bottom, right, text.to_string());
        // Two boxes on one row (the right one first) and one row below.
        let lines = vec![
            line(100, 140, 300, "سفلی"),
            line(10, 50, 150, "صول"),
            line(12, 48, 400, "صاغ"),
            line(60, 90, 200, "  "),
        ];
        assert_eq!(reading_order_text(lines), "صاغ صول\nسفلی");
    }

    #[test]
    fn digits_and_decomposed_hamza_compare_equal() {
        let gt = eval_normalize("سنه 1293 خانه\u{0654}");
        let hyp = eval_normalize("سنه ١٢٩٣ خانۀ");
        assert_eq!(metrics::cer(&gt, &hyp), 0.0);
    }

    #[test]
    fn multi_column_sets_and_local_paths_stay_out() {
        let dir = std::env::temp_dir().join(format!("ota_eval_cols_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(
            dir.join("manifest.json"),
            r#"{"label":"public-domain","columns":2}"#,
        )
        .unwrap();
        assert!(provenance(&dir, None).is_err());
        std::fs::write(
            dir.join("manifest.json"),
            r#"{"label":"public-domain","columns":1}"#,
        )
        .unwrap();
        assert!(provenance(&dir, None).is_ok());
        assert_eq!(set_name(&dir), dir.file_name().unwrap().to_str().unwrap());
        assert!(!set_name(&dir).contains('/'));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn label_is_required_and_notes_follow_it() {
        let dir = std::env::temp_dir().join(format!("ota_eval_label_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        assert!(provenance(&dir, None).is_err());
        let (label, notes) = provenance(&dir, Some("synthetic")).unwrap();
        assert_eq!(label, "synthetic");
        assert_eq!(notes, vec![SYNTHETIC_NOTE]);
        std::fs::write(dir.join("manifest.json"), r#"{"label":"no-human-check"}"#).unwrap();
        assert!(provenance(&dir, None).is_err());
        let (label, notes) = provenance(&dir, Some("public-domain")).unwrap();
        assert_eq!(label, "public-domain");
        assert_eq!(notes, vec![NO_HUMAN_CHECK_NOTE]);
        std::fs::write(dir.join("manifest.json"), r#"{"label":"nc-local"}"#).unwrap();
        assert_eq!(provenance(&dir, None).unwrap().0, "nc-local");
        std::fs::remove_dir_all(&dir).unwrap();
    }

    /// Every line group of the S1 source text (Vikikaynak transcriptions of
    /// public-domain Ottoman documents, tuning text of the rules) is Ottoman.
    #[test]
    fn every_s1_group_is_ottoman() {
        use bindings::ota::detect::{OtaLabel, detect_ottoman};
        let path = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../../../tools/eval/ota/texts_pd_ota.txt");
        let text = std::fs::read_to_string(&path).unwrap_or_else(|e| panic!("{path:?}: {e}"));
        let mut groups: Vec<(String, String)> = Vec::new();
        for line in text.lines() {
            if let Some(head) = line.strip_prefix("## ") {
                let id = head.split('|').next().unwrap_or("").trim().to_string();
                groups.push((id, String::new()));
            } else if !line.starts_with('#')
                && let Some((_, body)) = groups.last_mut()
            {
                body.push_str(line);
                body.push('\n');
            }
        }
        assert!(groups.len() >= 4, "{}", groups.len());
        for (id, body) in &groups {
            let d = detect_ottoman(body.clone());
            assert_eq!(d.label, OtaLabel::Ottoman, "{id}: {d:?}");
        }
        // Page-sized windows of 100 words, at offsets 0 and 50: a window may
        // stay Undecided but never gets a Persian, Arabic or Urdu label.
        for (id, body) in &groups {
            let tokens: Vec<&str> = body.split_whitespace().collect();
            for offset in [0, 50] {
                for (k, window) in tokens.get(offset..).unwrap_or(&[]).chunks(100).enumerate() {
                    let d = detect_ottoman(window.join(" "));
                    assert!(
                        matches!(d.label, OtaLabel::Ottoman | OtaLabel::Undecided),
                        "{id} offset {offset} window {k}: {d:?}"
                    );
                }
            }
        }
    }
}
