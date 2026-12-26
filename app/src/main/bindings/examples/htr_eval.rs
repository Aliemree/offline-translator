//! Handwriting recognition evaluation on a set of page photos with
//! line-by-line ground truth (the synthetic Turkish set of
//! `tools/eval/htr/make_synth.py`).
//!
//! Usage: htr_eval --set DIR --models DIR [--rec v5|v6small]
//!                 [--thresholds OK,UNREADABLE] [--tune] [--limit N]
//!                 [--lexicon WORDS.fst] [--allow-unlabelled] --out report.json
//!
//! Every `page_NNNN.jpg` (or `.png`) with a `page_NNNN.gt.txt` next to it is
//! processed as the scanner processes a colour page (`process_page`,
//! `ColorMode::Color`, the app's default filters) with the page quad from
//! the set's `manifest.json`. A set without `manifest.json` (an interrupted
//! generation, or photos with only ground truth) is refused unless
//! `--allow-unlabelled` is given; then, and for a page the manifest does not
//! list, the whole photo is the page quad and a warning goes to stderr,
//! then read with `recognize_handwriting_page`. `--rec v5` uses the Latin
//! PP-OCRv5 recognizer the app ships; `--rec v6small` swaps in
//! `PP-OCRv6_small_rec_int8.mnn` with its keys, on the same detector and the
//! same pipeline. All model files are looked up by name in `--models` (or a
//! folder up to three levels below it).
//!
//! Scores:
//! - `cer`, `wer`: recognized lines are paired with ground-truth lines in
//!   order by the alignment with the fewest character edits; a pair costs
//!   its edit distance, an unpaired line all of its characters (or words).
//!   Rates are edits over ground-truth characters (words) of the whole set.
//!   `cer_page` compares the page text with the lines joined by spaces.
//! - `confusion`: for ı/i, İ/I, ş/s, ç/c, ğ/g, ö/o, ü/u (capitals counted
//!   with their small letters, except the two capital i's), how many
//!   ground-truth Turkish letters were read as the plain letter and the
//!   reverse, from the character alignment of paired lines.
//! - `calibration`: share of correct words among the words left `Ok`; a
//!   recognized word is correct when the word alignment of its paired line
//!   pairs it with the same ground-truth word. `flag_rate` is the share of
//!   words marked `Check` or `Unreadable`, `unreadable_rate` of `Unreadable`.
//!   Levels come from `word_level` with the thresholds of the run. With
//!   `--lexicon` every word carries the word list evidence the app gives it
//!   with that list installed (`lexicon_evidence`, no user words), so the
//!   levels, `calibration` and `tune` measure the list's effect; the report
//!   then holds `lexicon` (word form count) and `lexicon_hit_rate`.
//! - `ms_per_page`: processing plus recognition, mean over the read pages
//!   after the first one read (that page also loads the models:
//!   `first_page_ms`).
//!
//! `--tune` adds `tune`: for every `Ok` threshold from 0.50 to 0.95 (step
//! 0.01) the precision of the unflagged words and the flag rate, the
//! smallest threshold whose precision reaches 0.95, and an `Unreadable`
//! threshold: the largest value below that `Ok` threshold under which at
//! most 20 % of the words are correct.
//!
//! The report holds numbers and file names only, never recognized or
//! ground-truth text. A null value always has a `<key>_reason` next to it;
//! a page that failed carries `error` (stage and error kind).

#[path = "common/metrics.rs"]
mod metrics;

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::Instant;

use bindings::book_ocr::LatinV5Models;
use bindings::scan::{
    CancelToken, ColorMode, FilterParams, HandwritingOptions, ProcessRequest, WordLevel, WordList,
    default_handwriting_options, lexicon_evidence, process_page, recognize_handwriting_page,
    word_level,
};
use serde_json::{Value, json};
use translator::doc_align::{DocumentPoint, DocumentQuad};

/// Precision the unflagged words must reach for `--tune` to accept an `Ok`
/// threshold.
const TARGET_PRECISION: f64 = 0.95;
/// Largest share of correct words under a suggested `Unreadable` threshold.
const UNREADABLE_MAX_CORRECT: f64 = 0.20;
/// `--tune` grid of `Ok` thresholds, in hundredths.
const TUNE_OK_RANGE: std::ops::RangeInclusive<u32> = 50..=95;
/// Lowest suggested `Unreadable` threshold, in hundredths.
const TUNE_UNREADABLE_MIN: u32 = 5;
const DETECTOR: &str = "PP-OCRv5_mobile_det_int8.mnn";

/// One recognized word as the evaluation scores it.
#[derive(Debug, Clone, PartialEq)]
struct HypWord {
    text: String,
    confidence: f32,
    gap_suspect: bool,
    /// Word list evidence; `None` without `--lexicon`.
    lexicon_hit: Option<bool>,
}

/// A recognized word with its outcome against the ground truth.
#[derive(Debug, Clone, Copy, PartialEq)]
struct WordScore {
    confidence: f32,
    gap_suspect: bool,
    lexicon_hit: Option<bool>,
    correct: bool,
}

/// Turkish letter against its plain Latin look-alike.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
struct PairCount {
    /// Ground-truth Turkish letters aligned with a hypothesis letter.
    turkish: usize,
    turkish_as_plain: usize,
    /// Ground-truth plain letters aligned with a hypothesis letter.
    plain: usize,
    plain_as_turkish: usize,
}

/// Pair name and the (Turkish, plain) letters it counts.
const PAIRS: [(&str, &[(char, char)]); 7] = [
    ("ı/i", &[('ı', 'i')]),
    ("İ/I", &[('İ', 'I')]),
    ("ş/s", &[('ş', 's'), ('Ş', 'S')]),
    ("ç/c", &[('ç', 'c'), ('Ç', 'C')]),
    ("ğ/g", &[('ğ', 'g'), ('Ğ', 'G')]),
    ("ö/o", &[('ö', 'o'), ('Ö', 'O')]),
    ("ü/u", &[('ü', 'u'), ('Ü', 'U')]),
];

type Confusion = BTreeMap<&'static str, PairCount>;

/// Edit counts and word outcomes of one page.
#[derive(Debug, Default)]
struct PageScore {
    char_edits: usize,
    gt_chars: usize,
    word_edits: usize,
    gt_words: usize,
    words: Vec<WordScore>,
    confusion: Confusion,
}

/// Word levels of a run summarised.
#[derive(Debug, Clone, Copy)]
struct LevelSummary {
    words: usize,
    unflagged: usize,
    /// NaN when no word is unflagged.
    calibration: f64,
    flag_rate: f64,
    unreadable_rate: f64,
}

#[derive(Debug, Clone)]
struct Tune {
    ok_threshold: Option<f32>,
    unreadable_threshold: Option<f32>,
    /// `(ok threshold, unflagged precision (NaN when none), flag rate)`.
    grid: Vec<(f32, f64, f64)>,
}

use metrics::levenshtein as distance;

/// Minimal alignment of two sequences, in order: `(Some, Some)` pairs,
/// `(Some, None)` items only in `a`, `(None, Some)` only in `b`. `cost(x, y)`
/// is the price of pairing; leaving an item unpaired costs `gap(item)`. Ties
/// prefer pairing. `metrics::align_chars` covers unit costs only; pairing
/// whole lines needs a per-item cost and a gap cost of the line length.
fn align<T, C, G>(a: &[T], b: &[T], cost: C, gap: G) -> Vec<(Option<usize>, Option<usize>)>
where
    C: Fn(&T, &T) -> usize,
    G: Fn(&T) -> usize,
{
    let mut d = vec![vec![0usize; b.len() + 1]; a.len() + 1];
    for i in 1..=a.len() {
        d[i][0] = d[i - 1][0] + gap(&a[i - 1]);
    }
    for j in 1..=b.len() {
        d[0][j] = d[0][j - 1] + gap(&b[j - 1]);
    }
    for i in 1..=a.len() {
        for j in 1..=b.len() {
            d[i][j] = (d[i - 1][j - 1] + cost(&a[i - 1], &b[j - 1]))
                .min(d[i - 1][j] + gap(&a[i - 1]))
                .min(d[i][j - 1] + gap(&b[j - 1]));
        }
    }
    let (mut i, mut j) = (a.len(), b.len());
    let mut out = Vec::new();
    while i > 0 || j > 0 {
        if i > 0 && j > 0 && d[i][j] == d[i - 1][j - 1] + cost(&a[i - 1], &b[j - 1]) {
            out.push((Some(i - 1), Some(j - 1)));
            i -= 1;
            j -= 1;
        } else if i > 0 && d[i][j] == d[i - 1][j] + gap(&a[i - 1]) {
            out.push((Some(i - 1), None));
            i -= 1;
        } else {
            out.push((None, Some(j - 1)));
            j -= 1;
        }
    }
    out.reverse();
    out
}

/// Adds the Turkish letter confusions of one aligned line pair to `table`.
fn add_confusion(table: &mut Confusion, gt: &str, hyp: &str) {
    for (name, _) in PAIRS {
        table.entry(name).or_default();
    }
    for (g, h) in metrics::align_chars(gt, hyp) {
        let (Some(g), Some(h)) = (g, h) else { continue };
        for (name, letters) in PAIRS {
            for &(turkish, plain) in letters {
                let count = table.get_mut(name).expect("every pair is present");
                if g == turkish {
                    count.turkish += 1;
                    count.turkish_as_plain += usize::from(h == plain);
                } else if g == plain {
                    count.plain += 1;
                    count.plain_as_turkish += usize::from(h == turkish);
                }
            }
        }
    }
}

/// Scores one page: ground-truth lines against recognized lines.
fn score_page(gt_lines: &[String], hyp_lines: &[Vec<HypWord>]) -> PageScore {
    let gt: Vec<Vec<char>> = gt_lines.iter().map(|l| l.chars().collect()).collect();
    let hyp_text: Vec<String> = hyp_lines
        .iter()
        .map(|words| {
            words
                .iter()
                .map(|w| w.text.as_str())
                .collect::<Vec<_>>()
                .join(" ")
        })
        .collect();
    let hyp: Vec<Vec<char>> = hyp_text.iter().map(|l| l.chars().collect()).collect();
    let pairs = align(&gt, &hyp, |a, b| distance(a, b), |l| l.len());
    let mut score = PageScore::default();
    for (name, _) in PAIRS {
        score.confusion.entry(name).or_default();
    }
    score.gt_chars = gt.iter().map(Vec::len).sum();
    score.gt_words = gt_lines.iter().map(|l| l.split_whitespace().count()).sum();
    for pair in pairs {
        match pair {
            (Some(i), Some(j)) => {
                score.char_edits += distance(&gt[i], &hyp[j]);
                let gt_words: Vec<&str> = gt_lines[i].split_whitespace().collect();
                let hyp_words: Vec<&str> = hyp_lines[j].iter().map(|w| w.text.as_str()).collect();
                score.word_edits += distance(&gt_words, &hyp_words);
                let mut correct = vec![false; hyp_words.len()];
                for p in align(&gt_words, &hyp_words, |a, b| usize::from(a != b), |_| 1) {
                    if let (Some(g), Some(h)) = p {
                        correct[h] = gt_words[g] == hyp_words[h];
                    }
                }
                for (word, ok) in hyp_lines[j].iter().zip(correct) {
                    score.words.push(WordScore {
                        confidence: word.confidence,
                        gap_suspect: word.gap_suspect,
                        lexicon_hit: word.lexicon_hit,
                        correct: ok,
                    });
                }
                add_confusion(&mut score.confusion, &gt_lines[i], &hyp_text[j]);
            }
            (Some(i), None) => {
                score.char_edits += gt[i].len();
                score.word_edits += gt_lines[i].split_whitespace().count();
            }
            (None, Some(j)) => {
                score.char_edits += hyp[j].len();
                score.word_edits += hyp_lines[j].len();
                score.words.extend(hyp_lines[j].iter().map(|w| WordScore {
                    confidence: w.confidence,
                    gap_suspect: w.gap_suspect,
                    lexicon_hit: w.lexicon_hit,
                    correct: false,
                }));
            }
            (None, None) => {}
        }
    }
    score
}

fn level_of(word: &WordScore, options: HandwritingOptions) -> WordLevel {
    word_level(word.confidence, word.gap_suspect, word.lexicon_hit, options)
}

/// Levels of `words` under `options`, summarised.
fn summarize(words: &[WordScore], options: HandwritingOptions) -> LevelSummary {
    let levels: Vec<WordLevel> = words.iter().map(|w| level_of(w, options)).collect();
    let outcomes: Vec<(bool, bool)> = words
        .iter()
        .zip(&levels)
        .map(|(w, l)| (*l == WordLevel::Ok, w.correct))
        .collect();
    let n = words.len();
    let unflagged = levels.iter().filter(|l| **l == WordLevel::Ok).count();
    let unreadable = levels
        .iter()
        .filter(|l| **l == WordLevel::Unreadable)
        .count();
    let share = |k: usize| {
        if n == 0 {
            f64::NAN
        } else {
            k as f64 / n as f64
        }
    };
    LevelSummary {
        words: n,
        unflagged,
        calibration: metrics::calibration(&outcomes),
        flag_rate: share(n - unflagged),
        unreadable_rate: share(unreadable),
    }
}

fn hundredths(v: u32) -> f32 {
    v as f32 / 100.0
}

/// Threshold search of `--tune` (see the file header).
fn tune(words: &[WordScore], base: HandwritingOptions) -> Tune {
    let mut grid = Vec::new();
    let mut ok_threshold = None;
    for t in TUNE_OK_RANGE {
        let options = HandwritingOptions {
            ok_threshold: hundredths(t),
            unreadable_threshold: base.unreadable_threshold.min(hundredths(t)),
            ..base
        };
        let s = summarize(words, options);
        if ok_threshold.is_none() && s.calibration >= TARGET_PRECISION {
            ok_threshold = Some(hundredths(t));
        }
        grid.push((hundredths(t), s.calibration, s.flag_rate));
    }
    let ok_limit = ok_threshold.unwrap_or(base.ok_threshold);
    let mut unreadable_threshold = None;
    for u in TUNE_UNREADABLE_MIN.. {
        let u = hundredths(u);
        if u >= ok_limit {
            break;
        }
        let below: Vec<&WordScore> = words.iter().filter(|w| w.confidence < u).collect();
        if below.is_empty() {
            continue;
        }
        let correct = below.iter().filter(|w| w.correct).count();
        if correct as f64 / below.len() as f64 <= UNREADABLE_MAX_CORRECT {
            unreadable_threshold = Some(u);
        }
    }
    Tune {
        ok_threshold,
        unreadable_threshold,
        grid,
    }
}

// --- running the set -------------------------------------------------------

struct Args {
    set: PathBuf,
    models: PathBuf,
    rec: String,
    thresholds: Option<(f32, f32)>,
    tune: bool,
    limit: Option<usize>,
    lexicon: Option<PathBuf>,
    allow_unlabelled: bool,
    out: PathBuf,
}

const USAGE: &str = "usage: htr_eval --set DIR --models DIR [--rec v5|v6small] \
[--thresholds OK,UNREADABLE] [--tune] [--limit N] [--lexicon WORDS.fst] [--allow-unlabelled] \
--out report.json";

fn parse_args() -> Result<Args, String> {
    let mut set = None;
    let mut models = None;
    let mut out = None;
    let mut rec = "v5".to_string();
    let mut thresholds = None;
    let mut tune = false;
    let mut lexicon = None;
    let mut limit = None;
    let mut allow_unlabelled = false;
    let mut it = std::env::args().skip(1);
    while let Some(a) = it.next() {
        let mut value = |name: &str| it.next().ok_or(format!("{name} needs a value"));
        match a.as_str() {
            "--set" => set = Some(PathBuf::from(value("--set")?)),
            "--models" => models = Some(PathBuf::from(value("--models")?)),
            "--out" => out = Some(PathBuf::from(value("--out")?)),
            "--rec" => rec = value("--rec")?,
            "--tune" => tune = true,
            "--lexicon" => lexicon = Some(PathBuf::from(value("--lexicon")?)),
            "--allow-unlabelled" => allow_unlabelled = true,
            "--limit" => {
                limit = Some(
                    value("--limit")?
                        .parse()
                        .map_err(|e| format!("--limit: {e}"))?,
                )
            }
            "--thresholds" => {
                let v = value("--thresholds")?;
                let (ok, unreadable) = v
                    .split_once(',')
                    .ok_or("--thresholds needs OK,UNREADABLE")?;
                let ok: f32 = ok
                    .trim()
                    .parse()
                    .map_err(|e| format!("--thresholds: {e}"))?;
                let unreadable: f32 = unreadable
                    .trim()
                    .parse()
                    .map_err(|e| format!("--thresholds: {e}"))?;
                if !(0.0..=1.0).contains(&ok) || !(0.0..=ok).contains(&unreadable) {
                    return Err("--thresholds: need 0 <= UNREADABLE <= OK <= 1".into());
                }
                thresholds = Some((ok, unreadable));
            }
            other => return Err(format!("unknown argument {other}\n{USAGE}")),
        }
    }
    if rec != "v5" && rec != "v6small" {
        return Err(format!("--rec must be v5 or v6small, not {rec}"));
    }
    Ok(Args {
        set: set.ok_or(format!("--set is required\n{USAGE}"))?,
        models: models.ok_or(format!("--models is required\n{USAGE}"))?,
        out: out.ok_or(format!("--out is required\n{USAGE}"))?,
        rec,
        thresholds,
        tune,
        limit,
        lexicon,
        allow_unlabelled,
    })
}

/// `name` in `dir` or in a folder up to three levels below it.
fn find_model(dir: &Path, name: &str, depth: usize) -> Option<PathBuf> {
    let direct = dir.join(name);
    if direct.is_file() {
        return Some(direct);
    }
    if depth == 0 {
        return None;
    }
    let mut subdirs: Vec<PathBuf> = std::fs::read_dir(dir)
        .ok()?
        .filter_map(|e| e.ok().map(|e| e.path()))
        .filter(|p| p.is_dir())
        .collect();
    subdirs.sort();
    subdirs.iter().find_map(|d| find_model(d, name, depth - 1))
}

fn models_for(dir: &Path, rec: &str) -> Result<LatinV5Models, String> {
    let (recognizer, keys) = match rec {
        "v6small" => ("PP-OCRv6_small_rec_int8.mnn", "PP-OCRv6_small_keys.txt"),
        _ => (
            "latin_PP-OCRv5_mobile_rec_infer_int8.mnn",
            "latin_PP-OCRv5_keys.txt",
        ),
    };
    let find = |name: &str| {
        find_model(dir, name, 3)
            .map(|p| p.to_string_lossy().into_owned())
            .ok_or(format!("{name} not found under {}", dir.display()))
    };
    Ok(LatinV5Models {
        detector_path: find(DETECTOR)?,
        recognizer_path: find(recognizer)?,
        keys_path: find(keys)?,
    })
}

/// Page images that have ground truth, sorted by name.
fn pages(set: &Path) -> Result<Vec<(PathBuf, PathBuf)>, String> {
    let mut out = Vec::new();
    for entry in std::fs::read_dir(set).map_err(|e| format!("{}: {e}", set.display()))? {
        let path = entry.map_err(|e| e.to_string())?.path();
        let ext = path.extension().and_then(|e| e.to_str()).unwrap_or("");
        if ext != "jpg" && ext != "png" {
            continue;
        }
        let gt = path.with_extension("gt.txt");
        if gt.is_file() {
            out.push((path, gt));
        }
    }
    out.sort();
    Ok(out)
}

fn quad_from_manifest(item: &Value) -> Option<DocumentQuad> {
    let corners: Vec<DocumentPoint> = item
        .get("quad")?
        .as_array()?
        .iter()
        .map(|p| {
            Some(DocumentPoint {
                x: p.get(0)?.as_f64()? as f32,
                y: p.get(1)?.as_f64()? as f32,
            })
        })
        .collect::<Option<_>>()?;
    let [top_left, top_right, bottom_right, bottom_left] = corners.try_into().ok()?;
    Some(DocumentQuad {
        top_left,
        top_right,
        bottom_right,
        bottom_left,
    })
}

fn frame_quad(path: &Path) -> Result<DocumentQuad, String> {
    let (w, h) = image::image_dimensions(path).map_err(|e| format!("image size: {e}"))?;
    let (w, h) = (w as f32, h as f32);
    let p = |x, y| DocumentPoint { x, y };
    Ok(DocumentQuad {
        top_left: p(0.0, 0.0),
        top_right: p(w, 0.0),
        bottom_right: p(w, h),
        bottom_left: p(0.0, h),
    })
}

/// The scanner's default colour-page filters.
fn params() -> FilterParams {
    FilterParams {
        brightness: 0.0,
        contrast: 1.0,
        sharpness: 0.5,
        shadow_removal: true,
        denoise: true,
        deskew: true,
    }
}

/// Recognized lines of one page with each word's raw confidence and letter
/// gap flag, plus the processing and recognition times.
fn read_page(
    image: &Path,
    quad: DocumentQuad,
    processed: &Path,
    models: &LatinV5Models,
    base: HandwritingOptions,
    lexicon: Option<&WordList>,
) -> Result<(Vec<Vec<HypWord>>, f64, f64), String> {
    let start = Instant::now();
    process_page(
        ProcessRequest {
            original_path: image.to_string_lossy().into_owned(),
            quad,
            rotation_quarters: 0,
            mode: ColorMode::Color,
            params: params(),
            output_path: processed.to_string_lossy().into_owned(),
        },
        CancelToken::new(),
    )
    .map_err(|e| format!("process_page: {e}"))?;
    let processed_at = Instant::now();
    // Both thresholds at -1: a word list shift moves a confidence by at most
    // 0.10, so no word can fall under them and a word is `Check` only for a
    // suspect letter gap. `confidence` is the raw score, so the run's own
    // levels are derived from it with `word_level`.
    let raw = HandwritingOptions {
        ok_threshold: -1.0,
        unreadable_threshold: -1.0,
        ..base
    };
    let page = recognize_handwriting_page(
        models.clone(),
        processed.to_string_lossy().into_owned(),
        raw,
        None,
        Vec::new(),
        CancelToken::new(),
    )
    .map_err(|e| format!("recognize_handwriting_page: {e}"))?;
    let done = Instant::now();
    let no_user_words = std::collections::HashSet::new();
    let lines = page
        .lines
        .into_iter()
        .map(|line| {
            line.words
                .into_iter()
                .map(|w| HypWord {
                    gap_suspect: w.level != WordLevel::Ok,
                    confidence: w.confidence,
                    lexicon_hit: lexicon_evidence(&w.text, &no_user_words, lexicon),
                    text: w.text,
                })
                .collect::<Vec<_>>()
        })
        .filter(|words| !words.is_empty())
        .collect();
    Ok((
        lines,
        (processed_at - start).as_secs_f64() * 1000.0,
        (done - processed_at).as_secs_f64() * 1000.0,
    ))
}

/// Scratch folder of one run, removed on normal exit and on every error
/// path; a folder left by an interrupted run is removed when the next run
/// starts.
struct WorkDir(PathBuf);

impl WorkDir {
    fn create(path: PathBuf) -> Result<Self, String> {
        if path.is_dir() {
            std::fs::remove_dir_all(&path).map_err(|e| format!("{}: {e}", path.display()))?;
        }
        std::fs::create_dir_all(&path).map_err(|e| format!("{}: {e}", path.display()))?;
        Ok(Self(path))
    }
}

impl Drop for WorkDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// A finite number, or null with a reason under `<key>_reason`.
fn put_number(map: &mut serde_json::Map<String, Value>, key: &str, v: f64, reason: &str) {
    if v.is_finite() {
        map.insert(key.into(), json!(v));
        map.insert(format!("{key}_reason"), Value::Null);
    } else {
        map.insert(key.into(), Value::Null);
        map.insert(format!("{key}_reason"), json!(reason));
    }
}

/// A threshold as the shortest decimal that reads back as the same `f32`
/// (0.76, not 0.7599999904632568).
fn decimal(v: f32) -> f64 {
    v.to_string().parse().unwrap_or(f64::NAN)
}

fn ratio(a: usize, b: usize) -> f64 {
    if b == 0 {
        f64::NAN
    } else {
        a as f64 / b as f64
    }
}

fn mean(values: &[f64]) -> f64 {
    if values.is_empty() {
        f64::NAN
    } else {
        values.iter().sum::<f64>() / values.len() as f64
    }
}

fn run(args: Args) -> Result<(), String> {
    let models = models_for(&args.models, &args.rec)?;
    let word_list = match &args.lexicon {
        Some(path) => Some(
            WordList::open(path.to_string_lossy().into_owned())
                .map_err(|e| format!("{}: {e}", path.display()))?,
        ),
        None => None,
    };
    let mut options = default_handwriting_options();
    if let Some((ok, unreadable)) = args.thresholds {
        options.ok_threshold = ok;
        options.unreadable_threshold = unreadable;
    }
    let manifest_path = args.set.join("manifest.json");
    let manifest: Option<Value> = match std::fs::read_to_string(&manifest_path) {
        Ok(s) => Some(serde_json::from_str(&s).map_err(|e| format!("manifest.json: {e}"))?),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound && args.allow_unlabelled => {
            eprintln!(
                "htr_eval: warning: no manifest.json in {}: the whole photo is used as the page quad",
                args.set.display()
            );
            None
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
            return Err(format!(
                "{}: missing; the set is incomplete or unlabelled (regenerate it, \
                 or pass --allow-unlabelled to use the whole photo as the page quad)",
                manifest_path.display()
            ));
        }
        Err(e) => return Err(format!("{}: {e}", manifest_path.display())),
    };
    let items: BTreeMap<String, Value> = manifest
        .as_ref()
        .and_then(|m| m.get("items"))
        .and_then(Value::as_array)
        .map(|items| {
            items
                .iter()
                .filter_map(|i| Some((i.get("image")?.as_str()?.to_string(), i.clone())))
                .collect()
        })
        .unwrap_or_default();
    let label = manifest
        .as_ref()
        .and_then(|m| m.get("label"))
        .and_then(Value::as_str)
        .unwrap_or("unlabelled")
        .to_string();
    let mut list = pages(&args.set)?;
    if let Some(limit) = args.limit {
        list.truncate(limit);
    }
    if list.is_empty() {
        return Err(format!("{}: no page with ground truth", args.set.display()));
    }
    let work = WorkDir::create(args.out.with_extension("work"))?;
    let processed = work.0.join("processed.jpg");

    let mut total = PageScore::default();
    let (mut page_chars, mut page_char_edits) = (0usize, 0usize);
    let mut per_page = Vec::new();
    let mut page_ms = Vec::new();
    // Time of the first page read; it includes loading the models and is
    // kept out of `page_ms`.
    let mut first_ms: Option<f64> = None;
    let mut process_ms = Vec::new();
    let mut recognize_ms = Vec::new();
    let mut failed = 0usize;
    let (mut lines_gt, mut lines_hyp) = (0usize, 0usize);
    for (n, (image, gt_path)) in list.iter().enumerate() {
        let name = image
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        // A page whose ground truth or size cannot be read fails like a page
        // whose processing fails: counted in `failed_pages`, the run goes on.
        let gt: Vec<String> = match std::fs::read_to_string(gt_path) {
            Ok(text) => text
                .lines()
                .map(|l| l.trim().to_string())
                .filter(|l| !l.is_empty())
                .collect(),
            Err(e) => {
                failed += 1;
                let error = format!("ground truth: {:?}", e.kind());
                eprintln!("{name}: {error}");
                per_page.push(json!({"image": name, "error": error}));
                continue;
            }
        };
        let quad = match items.get(&name).and_then(quad_from_manifest) {
            Some(q) => Ok(q),
            None => {
                if manifest.is_some() {
                    eprintln!(
                        "{name}: warning: not in manifest.json, whole photo used as the page quad"
                    );
                }
                frame_quad(image)
            }
        };
        let read = quad.and_then(|quad| {
            read_page(
                image,
                quad,
                &processed,
                &models,
                options,
                word_list.as_deref(),
            )
        });
        let (hyp, error, ms) = match read {
            Ok((hyp, p, r)) => {
                process_ms.push(p);
                recognize_ms.push(r);
                if first_ms.is_none() {
                    first_ms = Some(p + r);
                } else {
                    page_ms.push(p + r);
                }
                (hyp, None, p + r)
            }
            Err(e) => {
                failed += 1;
                // The error names a stage and a kind; it never holds text.
                eprintln!("{name}: {e}");
                (Vec::new(), Some(e), f64::NAN)
            }
        };
        let score = score_page(&gt, &hyp);
        let gt_page = gt.join(" ");
        let hyp_page = hyp
            .iter()
            .map(|l| {
                l.iter()
                    .map(|w| w.text.as_str())
                    .collect::<Vec<_>>()
                    .join(" ")
            })
            .collect::<Vec<_>>()
            .join(" ");
        let gt_chars: Vec<char> = gt_page.chars().collect();
        let hyp_chars: Vec<char> = hyp_page.chars().collect();
        page_chars += gt_chars.len();
        page_char_edits += distance(&gt_chars, &hyp_chars);
        lines_gt += gt.len();
        lines_hyp += hyp.len();
        let mut row = serde_json::Map::new();
        row.insert("image".into(), json!(name));
        put_number(
            &mut row,
            "cer",
            ratio(score.char_edits, score.gt_chars),
            "no ground-truth text",
        );
        put_number(
            &mut row,
            "wer",
            ratio(score.word_edits, score.gt_words),
            "no ground-truth text",
        );
        row.insert("lines_gt".into(), json!(gt.len()));
        row.insert("lines_hyp".into(), json!(hyp.len()));
        row.insert("words".into(), json!(score.words.len()));
        put_number(&mut row, "ms", ms, "page failed");
        if let Some(error) = error {
            row.insert("error".into(), json!(error));
        }
        per_page.push(Value::Object(row));
        total.char_edits += score.char_edits;
        total.gt_chars += score.gt_chars;
        total.word_edits += score.word_edits;
        total.gt_words += score.gt_words;
        total.words.extend(score.words);
        for (k, v) in score.confusion {
            let t = total.confusion.entry(k).or_default();
            t.turkish += v.turkish;
            t.turkish_as_plain += v.turkish_as_plain;
            t.plain += v.plain;
            t.plain_as_turkish += v.plain_as_turkish;
        }
        if (n + 1) % 25 == 0 {
            eprintln!(
                "{}/{} pages, cer so far {:.4}",
                n + 1,
                list.len(),
                ratio(total.char_edits, total.gt_chars)
            );
        }
    }
    drop(work);

    let summary = summarize(&total.words, options);
    let mut report = serde_json::Map::new();
    report.insert("label".into(), json!(label));
    report.insert(
        "set".into(),
        json!(
            args.set
                .canonicalize()
                .ok()
                .and_then(|p| p.file_name().map(|n| n.to_string_lossy().into_owned()))
                .unwrap_or_else(|| "unknown".into())
        ),
    );
    report.insert("rec".into(), json!(args.rec));
    if let Some(list) = &word_list {
        let evidence: Vec<bool> = total.words.iter().filter_map(|w| w.lexicon_hit).collect();
        let hits = evidence.iter().filter(|&&hit| hit).count();
        report.insert("lexicon".into(), json!(list.len()));
        report.insert(
            "lexicon_hit_rate".into(),
            if evidence.is_empty() {
                Value::Null
            } else {
                json!(hits as f64 / evidence.len() as f64)
            },
        );
        if evidence.is_empty() {
            report.insert(
                "lexicon_hit_rate_reason".into(),
                json!("no word with letters"),
            );
        }
    }
    report.insert(
        "thresholds".into(),
        json!({"ok": decimal(options.ok_threshold), "unreadable": decimal(options.unreadable_threshold),
               "gap_factor": decimal(options.gap_factor)}),
    );
    report.insert("pages".into(), json!(list.len()));
    report.insert("failed_pages".into(), json!(failed));
    report.insert("lines_gt".into(), json!(lines_gt));
    report.insert("lines_hyp".into(), json!(lines_hyp));
    put_number(
        &mut report,
        "cer",
        ratio(total.char_edits, total.gt_chars),
        "no ground-truth text",
    );
    put_number(
        &mut report,
        "wer",
        ratio(total.word_edits, total.gt_words),
        "no ground-truth text",
    );
    put_number(
        &mut report,
        "cer_page",
        ratio(page_char_edits, page_chars),
        "no ground-truth text",
    );
    report.insert("words".into(), json!(summary.words));
    report.insert("unflagged".into(), json!(summary.unflagged));
    put_number(
        &mut report,
        "calibration",
        summary.calibration,
        "no word left unflagged",
    );
    put_number(
        &mut report,
        "flag_rate",
        summary.flag_rate,
        "no word recognized",
    );
    put_number(
        &mut report,
        "unreadable_rate",
        summary.unreadable_rate,
        "no word recognized",
    );
    let confusion: serde_json::Map<String, Value> = total
        .confusion
        .iter()
        .map(|(k, v)| {
            (
                k.to_string(),
                json!({"turkish": v.turkish, "turkish_as_plain": v.turkish_as_plain,
                       "plain": v.plain, "plain_as_turkish": v.plain_as_turkish}),
            )
        })
        .collect();
    report.insert("confusion".into(), Value::Object(confusion));
    put_number(
        &mut report,
        "ms_per_page",
        mean(&page_ms),
        "fewer than two pages read",
    );
    put_number(
        &mut report,
        "first_page_ms",
        first_ms.unwrap_or(f64::NAN),
        "no page read",
    );
    put_number(&mut report, "process_ms", mean(&process_ms), "no page read");
    put_number(
        &mut report,
        "recognize_ms",
        mean(&recognize_ms),
        "no page read",
    );
    if args.tune {
        let t = tune(&total.words, options);
        let mut tune_map = serde_json::Map::new();
        tune_map.insert("target_precision".into(), json!(TARGET_PRECISION));
        tune_map.insert(
            "unreadable_max_correct".into(),
            json!(UNREADABLE_MAX_CORRECT),
        );
        put_number(
            &mut tune_map,
            "ok_threshold",
            t.ok_threshold.map_or(f64::NAN, decimal),
            "no threshold in 0.50-0.95 reaches the target precision",
        );
        put_number(
            &mut tune_map,
            "unreadable_threshold",
            t.unreadable_threshold.map_or(f64::NAN, decimal),
            "no threshold below the Ok threshold leaves at most 20 % correct words",
        );
        let grid: Vec<Value> = t
            .grid
            .iter()
            .map(|(ok, precision, flag)| {
                let mut row = serde_json::Map::new();
                row.insert("ok".into(), json!(decimal(*ok)));
                put_number(&mut row, "precision", *precision, "no word left unflagged");
                put_number(&mut row, "flag_rate", *flag, "no word recognized");
                Value::Object(row)
            })
            .collect();
        tune_map.insert("grid".into(), Value::Array(grid));
        report.insert("tune".into(), Value::Object(tune_map));
    }
    report.insert("per_page".into(), Value::Array(per_page));
    let text =
        serde_json::to_string_pretty(&Value::Object(report.clone())).map_err(|e| e.to_string())?;
    if let Some(parent) = args.out.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("{}: {e}", parent.display()))?;
    }
    std::fs::write(&args.out, text + "\n").map_err(|e| format!("{}: {e}", args.out.display()))?;
    println!(
        "rec {} pages {} failed {} cer {:.4} wer {:.4} calibration {:?} flag_rate {:?} ms/page {:?}",
        args.rec,
        list.len(),
        failed,
        ratio(total.char_edits, total.gt_chars),
        ratio(total.word_edits, total.gt_words),
        report.get("calibration"),
        report.get("flag_rate"),
        report.get("ms_per_page"),
    );
    if let Some(t) = report.get("tune") {
        println!(
            "tune ok_threshold {} unreadable_threshold {}",
            t["ok_threshold"], t["unreadable_threshold"]
        );
    }
    Ok(())
}

fn main() -> ExitCode {
    match parse_args().and_then(run) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("htr_eval: {e}");
            ExitCode::FAILURE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn close(a: f64, b: f64) -> bool {
        (a - b).abs() < 1e-12
    }

    fn words(line: &str) -> Vec<HypWord> {
        line.split_whitespace()
            .map(|w| HypWord {
                text: w.to_string(),
                confidence: 0.9,
                gap_suspect: false,
                lexicon_hit: None,
            })
            .collect()
    }

    fn page(gt: &[&str], hyp: &[&str]) -> PageScore {
        let gt: Vec<String> = gt.iter().map(|s| s.to_string()).collect();
        let hyp: Vec<Vec<HypWord>> = hyp.iter().map(|l| words(l)).collect();
        score_page(&gt, &hyp)
    }

    fn rates(s: &PageScore) -> (f64, f64) {
        (
            ratio(s.char_edits, s.gt_chars),
            ratio(s.word_edits, s.gt_words),
        )
    }

    #[test]
    fn cer_wer_known_values() {
        // One dotless i read as i: one edit in seven characters, one wrong
        // word in two.
        let (cer, wer) = rates(&page(&["ılık su"], &["ilık su"]));
        assert!(
            close(cer, 1.0 / 7.0) && close(wer, 1.0 / 2.0),
            "{cer} {wer}"
        );
        // Both dotless i's read as i: two edits, still one wrong word.
        let (cer, wer) = rates(&page(&["ılık su"], &["ilik su"]));
        assert!(
            close(cer, 2.0 / 7.0) && close(wer, 1.0 / 2.0),
            "{cer} {wer}"
        );
        let (cer, wer) = rates(&page(&["ılık su"], &["ılık su"]));
        assert!(close(cer, 0.0) && close(wer, 0.0));
        // Lines pair in order; a missing line costs all of its characters
        // and words.
        let (cer, wer) = rates(&page(&["bir iki", "üç dört"], &["bir iki"]));
        assert!(
            close(cer, 7.0 / 14.0) && close(wer, 2.0 / 4.0),
            "{cer} {wer}"
        );
        let s = page(&["bir iki", "üç dört"], &["üç dört"]);
        assert_eq!((s.char_edits, s.word_edits), (7, 2));
        // An extra recognized line costs its characters; its words are wrong.
        let s = page(&["bir"], &["bir", "xy"]);
        assert_eq!((s.char_edits, s.word_edits), (2, 1));
        assert_eq!(
            s.words.iter().map(|w| w.correct).collect::<Vec<_>>(),
            vec![true, false]
        );
        // Nothing recognized: every character is an edit.
        let (cer, wer) = rates(&page(&["ab cd"], &[]));
        assert!(close(cer, 1.0) && close(wer, 1.0));
    }

    #[test]
    fn turkish_confusion_counts_dotless_i() {
        let s = page(&["ılık"], &["ilik"]);
        let i = s.confusion["ı/i"];
        assert_eq!(
            i,
            PairCount {
                turkish: 2,
                turkish_as_plain: 2,
                plain: 0,
                plain_as_turkish: 0
            }
        );
        let s = page(&["ilik"], &["ılık"]);
        assert_eq!(s.confusion["ı/i"].plain, 2);
        assert_eq!(s.confusion["ı/i"].plain_as_turkish, 2);
        // Capitals count with their small letters; the capital i's are
        // their own pair, and a deletion is not a confusion.
        let s = page(&["Şiş İz"], &["Sis Iz"]);
        assert_eq!(s.confusion["ş/s"].turkish, 2);
        assert_eq!(s.confusion["ş/s"].turkish_as_plain, 2);
        assert_eq!(s.confusion["İ/I"].turkish_as_plain, 1);
        assert_eq!(s.confusion["ı/i"].plain, 1);
        assert_eq!(s.confusion["ı/i"].plain_as_turkish, 0);
        let s = page(&["ğö"], &["ö"]);
        assert_eq!(s.confusion["ğ/g"].turkish, 0);
        assert_eq!(s.confusion["ö/o"].turkish, 1);
        assert_eq!(s.confusion.len(), 7);
    }

    fn scored(confidence: f32, gap_suspect: bool, correct: bool, n: usize) -> Vec<WordScore> {
        vec![
            WordScore {
                confidence,
                gap_suspect,
                lexicon_hit: None,
                correct,
            };
            n
        ]
    }

    fn opts(ok: f32, unreadable: f32) -> HandwritingOptions {
        HandwritingOptions {
            ok_threshold: ok,
            unreadable_threshold: unreadable,
            ..default_handwriting_options()
        }
    }

    #[test]
    fn calibration_counts_only_unflagged_words() {
        let mut w = Vec::new();
        w.extend(scored(0.95, false, true, 3)); // Ok, correct
        w.extend(scored(0.90, false, false, 1)); // Ok, wrong
        w.extend(scored(0.95, true, false, 2)); // Check (letter gap)
        w.extend(scored(0.60, false, true, 2)); // Check
        w.extend(scored(0.20, false, false, 2)); // Unreadable
        let s = summarize(&w, opts(0.80, 0.45));
        assert_eq!((s.words, s.unflagged), (10, 4));
        assert!(close(s.calibration, 3.0 / 4.0));
        assert!(close(s.flag_rate, 6.0 / 10.0));
        assert!(close(s.unreadable_rate, 2.0 / 10.0));
        // Correct words that were flagged do not raise calibration.
        let s = summarize(&scored(0.5, false, true, 4), opts(0.80, 0.45));
        assert!(s.calibration.is_nan());
        assert!(close(s.flag_rate, 1.0));
        // Word outcomes come from the word alignment of each line pair.
        let s = page(&["bir iki üç"], &["bir ikı üç"]);
        assert_eq!(
            s.words.iter().map(|w| w.correct).collect::<Vec<_>>(),
            vec![true, false, true]
        );
    }

    #[test]
    fn tune_picks_smallest_threshold_meeting_target() {
        let mut w = Vec::new();
        w.extend(scored(0.97, false, true, 10));
        w.extend(scored(0.90, false, true, 19));
        w.extend(scored(0.90, false, false, 1));
        w.extend(scored(0.75, false, true, 3));
        w.extend(scored(0.75, false, false, 3));
        w.extend(scored(0.70, false, true, 2));
        w.extend(scored(0.60, false, false, 4));
        w.extend(scored(0.30, false, false, 5));
        w.extend(scored(0.30, false, true, 1));
        // Gap-suspect words are never `Ok`, whatever their confidence.
        w.extend(scored(0.99, true, false, 5));
        let t = tune(&w, opts(0.80, 0.45));
        // From 0.76 up only the 0.90 and 0.97 words are `Ok`: 29 of 30
        // correct. At 0.75 the 0.75 words join: 32 of 36.
        assert_eq!(t.ok_threshold, Some(0.76));
        // Below 0.70: 1 correct in 10 words; at 0.71 the two correct 0.70
        // words join: 3 in 12.
        assert_eq!(t.unreadable_threshold, Some(0.70));
        assert_eq!(t.grid.len(), 46);
        assert_eq!(t.grid[0].0, 0.50);
        assert_eq!(t.grid[45].0, 0.95);
        let at = |x: f32| t.grid.iter().find(|g| g.0 == x).unwrap();
        assert!(close(at(0.76).1, 29.0 / 30.0));
        assert!(close(at(0.75).1, 32.0 / 36.0));
        // No threshold reaches the target: none is proposed.
        let t = tune(&scored(0.9, false, false, 5), opts(0.80, 0.45));
        assert_eq!(t.ok_threshold, None);
        assert!(t.grid.iter().all(|g| g.1 == 0.0 || g.1.is_nan()));
    }

    #[test]
    fn work_dir_clears_a_leftover_folder_and_is_removed_on_drop() {
        let path = std::env::temp_dir().join(format!("htr_eval_work_{}", std::process::id()));
        std::fs::create_dir_all(&path).unwrap();
        std::fs::write(path.join("processed.jpg"), b"stale").unwrap();
        let work = WorkDir::create(path.clone()).unwrap();
        assert!(path.is_dir());
        assert!(!path.join("processed.jpg").exists());
        drop(work);
        assert!(!path.exists());
    }
}
