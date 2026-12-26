//! Builds the Turkish word list pack (`tr_words_v1.fst`) from word forms.
//!
//! Usage: wordlist_fst <words.txt | -> <out.fst> [--expect WORD,WORD,...] [--min N]
//!
//! Reads one word form per line (UTF-8), folds every form with the rule the
//! app uses for lookups (`build_word_list`: edge punctuation removed, `I` →
//! `ı`, `İ` → `i`, lower case, then `â` → `a`, `î` → `i`, `û` → `u`), drops empty keys, sorts the keys by
//! their bytes, keeps each once and writes an `fst` set. Folding happens here
//! rather than in the shell, because `LC_ALL=C` tools cannot lower-case the
//! Turkish capitals.
//!
//! The output is written to `<out.fst>.part` and renamed into place only
//! after it opens as a word list, holds at least `--min` forms (default 1)
//! and contains every `--expect` word; on any failure no output is left.
//! Prints the form count and the file size.

use std::io::{BufRead, BufReader, Read};
use std::path::PathBuf;
use std::process::ExitCode;

use bindings::scan::{WordList, build_word_list};

const USAGE: &str =
    "usage: wordlist_fst <words.txt | -> <out.fst> [--expect WORD,WORD,...] [--min N]";

struct Args {
    input: String,
    output: PathBuf,
    expect: Vec<String>,
    min: u64,
}

fn parse_args() -> Result<Args, String> {
    let mut positional = Vec::new();
    let mut expect = Vec::new();
    let mut min = 1u64;
    let mut it = std::env::args().skip(1);
    while let Some(a) = it.next() {
        match a.as_str() {
            "--expect" => {
                let v = it.next().ok_or("--expect needs a value")?;
                expect.extend(
                    v.split(',')
                        .map(str::trim)
                        .filter(|w| !w.is_empty())
                        .map(String::from),
                );
            }
            "--min" => {
                min = it
                    .next()
                    .ok_or("--min needs a value")?
                    .parse()
                    .map_err(|e| format!("--min: {e}"))?;
            }
            _ => positional.push(a),
        }
    }
    let [input, output]: [String; 2] = positional.try_into().map_err(|_| USAGE.to_string())?;
    Ok(Args {
        input,
        output: PathBuf::from(output),
        expect,
        min,
    })
}

fn read_words(input: &str) -> Result<Vec<String>, String> {
    let reader: Box<dyn Read> = if input == "-" {
        Box::new(std::io::stdin())
    } else {
        Box::new(std::fs::File::open(input).map_err(|e| format!("{input}: {e}"))?)
    };
    BufReader::new(reader)
        .lines()
        .map(|l| l.map_err(|e| format!("{input}: {e}")))
        .collect()
}

fn run(args: Args) -> Result<(), String> {
    let words = read_words(&args.input)?;
    let bytes = build_word_list(&words).map_err(|e| format!("build: {e}"))?;
    let part = args.output.with_extension("fst.part");
    std::fs::write(&part, &bytes).map_err(|e| format!("{}: {e}", part.display()))?;
    let checked = (|| {
        let list = WordList::open(part.to_string_lossy().into_owned())
            .map_err(|e| format!("reopen: {e}"))?;
        if list.len() < args.min {
            return Err(format!(
                "{} forms, fewer than --min {}",
                list.len(),
                args.min
            ));
        }
        let missing: Vec<&str> = args
            .expect
            .iter()
            .filter(|w| !list.contains(w.to_string()))
            .map(String::as_str)
            .collect();
        if !missing.is_empty() {
            return Err(format!("missing expected words: {}", missing.join(",")));
        }
        Ok(list.len())
    })();
    let forms = match checked {
        Ok(forms) => forms,
        Err(e) => {
            let _ = std::fs::remove_file(&part);
            return Err(e);
        }
    };
    std::fs::rename(&part, &args.output).map_err(|e| {
        let _ = std::fs::remove_file(&part);
        format!("{}: {e}", args.output.display())
    })?;
    println!("forms={forms} bytes={}", bytes.len());
    Ok(())
}

fn main() -> ExitCode {
    match parse_args().and_then(run) {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("wordlist_fst: {e}");
            ExitCode::FAILURE
        }
    }
}
