//! Builds the n-gram language model `langid.bin` of the Ottoman lexicon
//! pack, and measures detection with it.
//!
//! Build: ota_langid_build --train DIR --out langid.bin [--smoothing 0.5]
//!
//! `DIR` holds one folder per class, `ota`, `fa`, `ar` and `ur`; every
//! `*.txt` file under a folder is training text of that class. The model
//! keeps n-gram statistics only, no text. Next to `--out` the tool writes
//! `<out>.json`: file name, size, SHA-256, the weight scale the pack
//! manifest must list (`langidScale` in the builder's `sources.json`), and
//! the n-gram and byte counts per class. The same JSON goes to stdout.
//!
//! Measure: ota_langid_build --measure SET.tsv --model langid.bin [--dump ROWS.tsv]
//!
//! `SET.tsv` rows are `label<TAB>name<TAB>text` (`#` lines are comments;
//! label one of Ottoman, Persian, Arabic, Urdu). The tool prints, per
//! expected label, how many rows the rules alone and the rules with the
//! model label correctly, as undecided, and wrongly, as JSON, plus every
//! wrong row's name. The scale comes from `<model>.json`. It also measures
//! the sentence quote path (`classify_sentence` against
//! `classify_sentence_with_model`): per expected label, how many rows each
//! makes an Arabic quote, a Persian quote or no quote, and per source (the
//! row name up to its second `-`) how many Ottoman rows the model turns
//! into quotes, with their names. `--dump` writes one line per row: name,
//! expected label, rule label, model class, model margin (nats per n-gram),
//! the combined label, the rule quote kind, the Arabic/Persian cue words of
//! a rule-undecided sentence (`-` when decided) and the combined quote kind.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use bindings::ota::detect::{
    OtaLabel, QuoteKind, classify_sentence, classify_sentence_with_model, detect_ottoman,
    detect_with_model, undecided_sentence_cues,
};
use bindings::ota::langid::{CLASSES, LangId, LangIdTrainer};
use sha2::{Digest, Sha256};

const CLASS_DIRS: [&str; 4] = ["ota", "fa", "ar", "ur"];

fn main() -> ExitCode {
    let argv: Vec<String> = std::env::args().skip(1).collect();
    let result = if argv.iter().any(|a| a == "--measure") {
        measure(&argv)
    } else {
        build(&argv)
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("ota_langid_build: {e}");
            ExitCode::FAILURE
        }
    }
}

fn flags(argv: &[String]) -> Result<BTreeMap<String, String>, String> {
    let mut out = BTreeMap::new();
    let mut it = argv.iter();
    while let Some(flag) = it.next() {
        let value = it.next().ok_or_else(|| format!("{flag} needs a value"))?;
        if ![
            "--train",
            "--out",
            "--smoothing",
            "--measure",
            "--model",
            "--dump",
        ]
        .contains(&flag.as_str())
        {
            return Err(format!("unknown argument {flag}"));
        }
        out.insert(flag.clone(), value.clone());
    }
    Ok(out)
}

fn text_files(dir: &Path, out: &mut Vec<PathBuf>) -> Result<(), String> {
    let entries = fs::read_dir(dir).map_err(|e| format!("{}: {e}", dir.display()))?;
    for entry in entries {
        let path = entry.map_err(|e| e.to_string())?.path();
        if path.is_dir() {
            text_files(&path, out)?;
        } else if path.extension().is_some_and(|x| x == "txt") {
            out.push(path);
        }
    }
    Ok(())
}

fn build(argv: &[String]) -> Result<(), String> {
    let f = flags(argv)?;
    let train = PathBuf::from(f.get("--train").ok_or("--train is required")?);
    let out = PathBuf::from(f.get("--out").ok_or("--out is required")?);
    let smoothing: f64 = f
        .get("--smoothing")
        .map_or(Ok(0.5), |s| s.parse())
        .map_err(|_| "--smoothing is not a number")?;
    let mut trainer = LangIdTrainer::new();
    let mut bytes_per_class = [0u64; 4];
    let mut files_per_class = [0usize; 4];
    for (c, dir) in CLASS_DIRS.iter().enumerate() {
        let mut files = Vec::new();
        text_files(&train.join(dir), &mut files)?;
        files.sort();
        for path in &files {
            let text = fs::read_to_string(path).map_err(|e| format!("{}: {e}", path.display()))?;
            bytes_per_class[c] += text.len() as u64;
            trainer.add(CLASSES[c], &text);
        }
        files_per_class[c] = files.len();
    }
    let model = trainer
        .build(smoothing)
        .ok_or("a class has no training text, or the smoothing is not positive")?;
    let bytes = model.to_bytes();
    fs::write(&out, &bytes).map_err(|e| format!("{}: {e}", out.display()))?;
    let sha: String = Sha256::digest(&bytes)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    let totals = trainer.totals();
    let per_class: serde_json::Map<String, serde_json::Value> = CLASS_DIRS
        .iter()
        .enumerate()
        .map(|(c, dir)| {
            (
                dir.to_string(),
                serde_json::json!({
                    "files": files_per_class[c],
                    "bytes": bytes_per_class[c],
                    "ngrams": totals[c],
                }),
            )
        })
        .collect();
    let summary = serde_json::json!({
        "file": out.file_name().and_then(|n| n.to_str()).unwrap_or(""),
        "size": bytes.len(),
        "sha256": sha,
        "langidScale": model.scale(),
        "smoothing": smoothing,
        "classes": per_class,
    });
    let text = serde_json::to_string_pretty(&summary).map_err(|e| e.to_string())? + "\n";
    let sidecar = sidecar_path(&out);
    fs::write(&sidecar, &text).map_err(|e| format!("{}: {e}", sidecar.display()))?;
    print!("{text}");
    Ok(())
}

fn sidecar_path(model: &Path) -> PathBuf {
    let mut name = model.as_os_str().to_owned();
    name.push(".json");
    PathBuf::from(name)
}

fn open_model(path: &Path) -> Result<LangId, String> {
    let sidecar = sidecar_path(path);
    let summary: serde_json::Value = serde_json::from_slice(
        &fs::read(&sidecar).map_err(|e| format!("{}: {e}", sidecar.display()))?,
    )
    .map_err(|e| format!("{}: {e}", sidecar.display()))?;
    let scale = summary
        .get("langidScale")
        .and_then(serde_json::Value::as_f64)
        .ok_or("the model summary has no langidScale")? as f32;
    let bytes = fs::read(path).map_err(|e| format!("{}: {e}", path.display()))?;
    LangId::from_bytes(&bytes, scale).map_err(|e| e.to_string())
}

#[derive(Default)]
struct Tally {
    rows: usize,
    rule_right: usize,
    rule_undecided: usize,
    rule_wrong: usize,
    model_right: usize,
    model_undecided: usize,
    model_wrong: usize,
    rule_quotes: BTreeMap<String, usize>,
    model_quotes: BTreeMap<String, usize>,
}

/// Ottoman rows of one source and how many of them the model alone turns
/// into quotes.
#[derive(Default)]
struct QuoteSource {
    rows: usize,
    false_quotes: Vec<String>,
}

/// Source of a row: its name up to the second `-` (`ia-intibah`, `s1-kanun1876`).
fn source_of(name: &str) -> String {
    name.splitn(3, '-').take(2).collect::<Vec<_>>().join("-")
}

fn measure(argv: &[String]) -> Result<(), String> {
    let f = flags(argv)?;
    let set = PathBuf::from(f.get("--measure").ok_or("--measure is required")?);
    let model = open_model(Path::new(f.get("--model").ok_or("--model is required")?))?;
    let text = fs::read_to_string(&set).map_err(|e| format!("{}: {e}", set.display()))?;
    let mut tallies: BTreeMap<String, Tally> = BTreeMap::new();
    let mut wrong: Vec<serde_json::Value> = Vec::new();
    let mut sources: BTreeMap<String, QuoteSource> = BTreeMap::new();
    let mut dump =
        String::from("name\texpected\trule\tmodel\tmargin\tcombined\truleQuote\tcues\tquote\n");
    for row in text
        .lines()
        .filter(|r| !r.trim().is_empty() && !r.starts_with('#'))
    {
        let cols: Vec<&str> = row.splitn(3, '\t').collect();
        let [expected, name, body] = cols[..] else {
            return Err(format!("row without three columns: {row}"));
        };
        let rule = detect_ottoman(body.to_string()).label;
        let both = detect_with_model(body, Some(&model)).label;
        let (class, margin) = model.classify(body);
        let rule_quote = classify_sentence(body.to_string());
        let quote = classify_sentence_with_model(body, Some(&model));
        let cues = undecided_sentence_cues(body).map_or("-".to_string(), |n| n.to_string());
        dump.push_str(&format!(
            "{name}\t{expected}\t{rule:?}\t{class:?}\t{margin:.4}\t{both:?}\t{rule_quote:?}\t{cues}\t{quote:?}\n"
        ));
        if expected == "Ottoman" {
            let src = sources.entry(source_of(name)).or_default();
            src.rows += 1;
            if quote != QuoteKind::None && rule_quote == QuoteKind::None {
                src.false_quotes.push(name.to_string());
            }
        }
        let t = tallies.entry(expected.to_string()).or_default();
        t.rows += 1;
        *t.rule_quotes.entry(format!("{rule_quote:?}")).or_default() += 1;
        *t.model_quotes.entry(format!("{quote:?}")).or_default() += 1;
        let judge = |label: OtaLabel| {
            if format!("{label:?}") == expected {
                0
            } else if label == OtaLabel::Undecided {
                1
            } else {
                2
            }
        };
        match judge(rule) {
            0 => t.rule_right += 1,
            1 => t.rule_undecided += 1,
            _ => t.rule_wrong += 1,
        }
        match judge(both) {
            0 => t.model_right += 1,
            1 => t.model_undecided += 1,
            _ => {
                t.model_wrong += 1;
                wrong.push(serde_json::json!({
                    "name": name, "expected": expected,
                    "rule": format!("{rule:?}"), "got": format!("{both:?}"),
                }));
            }
        }
    }
    let table: serde_json::Map<String, serde_json::Value> = tallies
        .iter()
        .map(|(label, t)| {
            (
                label.clone(),
                serde_json::json!({
                    "rows": t.rows,
                    "rules": { "right": t.rule_right, "undecided": t.rule_undecided, "wrong": t.rule_wrong },
                    "rulesWithModel": { "right": t.model_right, "undecided": t.model_undecided, "wrong": t.model_wrong },
                    "quotes": { "rules": t.rule_quotes, "rulesWithModel": t.model_quotes },
                }),
            )
        })
        .collect();
    if let Some(path) = f.get("--dump") {
        fs::write(path, dump).map_err(|e| format!("{path}: {e}"))?;
    }
    let ottoman_quotes: serde_json::Map<String, serde_json::Value> = sources
        .iter()
        .map(|(source, q)| {
            (
                source.clone(),
                serde_json::json!({
                    "rows": q.rows,
                    "modelQuotes": q.false_quotes.len(),
                    "names": q.false_quotes,
                }),
            )
        })
        .collect();
    let out = serde_json::json!({
        "set": set.display().to_string(),
        "labels": table,
        "wrong": wrong,
        "ottomanModelQuotes": ottoman_quotes,
    });
    println!(
        "{}",
        serde_json::to_string_pretty(&out).map_err(|e| e.to_string())?
    );
    Ok(())
}
