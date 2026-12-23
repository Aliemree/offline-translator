//! Scan-quality evaluation on the synthetic photo set.
//!
//! For every seed: generate a synthetic phone photo, find the page with
//! `detect_page_quad` (classic detector, no model), measure the corner error
//! against the ground truth, process the page in black-and-white with the
//! true quad (F-measure against the clean render) and with the detected quad
//! (bytes per page). Prints a per-category table and writes `report.json`.
//! Detection time covers decoding the photo and finding the quad; it depends
//! on the build profile and the machine.
//!
//! Besides the `count` photos of the seed rotation, `--tight N` photos
//! (default `count / 8`, rounded up) show a page that fills the frame with
//! a printed table, box or figure on it. Their page sides lie outside the
//! photo, so they are scored by the share of the visible page the detected
//! quad keeps, not by corner error.
//!
//! Usage: scan_eval --count N --seed S --out DIR [--tight N] [--write-jpegs DIR] [--assert-targets]
//!
//! `--assert-targets` exits with status 1 when, over the seed rotation, the
//! median corner error is above 1.5 % of the diagonal, the 95th percentile
//! above 4 %, or more than 5 % of the photos fall back to the whole frame;
//! or when any photo whose page fills the frame loses more than 2 % of the
//! visible page.

use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use bindings::scan::synth::{
    SynthCategory, SynthPhoto, corner_error, f_measure, kept_fraction, synth_scan_photo,
    synth_scan_photo_as,
};
use bindings::scan::{
    CancelToken, ColorMode, FilterParams, ProcessRequest, QuadSource, detect_page_quad,
    process_page,
};
use translator::doc_align::DocumentQuad;

/// A photo counts as a success when its worst corner is within this share of
/// the diagonal and the detector did not fall back to the whole frame; a
/// photo whose page fills the frame counts as a success when the detected
/// quad keeps `TIGHT_MIN_KEPT` of the visible page.
const SUCCESS_FRACTION: f32 = 0.02;
const TIGHT_MIN_KEPT: f32 = 0.98;
const TARGET_MEDIAN_PERCENT: f32 = 1.5;
const TARGET_P95_PERCENT: f32 = 4.0;
const TARGET_FALLBACK_SHARE: f32 = 0.05;

struct Args {
    count: u64,
    seed: u64,
    out: PathBuf,
    jpegs: Option<PathBuf>,
    tight: Option<u64>,
    assert_targets: bool,
}

fn parse_args() -> Result<Args, String> {
    let mut args = Args {
        count: 40,
        seed: 1,
        out: PathBuf::new(),
        jpegs: None,
        tight: None,
        assert_targets: false,
    };
    let mut it = std::env::args().skip(1);
    while let Some(a) = it.next() {
        let mut value = |name: &str| it.next().ok_or(format!("{name} needs a value"));
        match a.as_str() {
            "--count" => {
                args.count = value("--count")?
                    .parse()
                    .map_err(|e| format!("--count: {e}"))?
            }
            "--seed" => {
                args.seed = value("--seed")?
                    .parse()
                    .map_err(|e| format!("--seed: {e}"))?
            }
            "--out" => args.out = PathBuf::from(value("--out")?),
            "--tight" => {
                args.tight = Some(
                    value("--tight")?
                        .parse()
                        .map_err(|e| format!("--tight: {e}"))?,
                )
            }
            "--write-jpegs" => args.jpegs = Some(PathBuf::from(value("--write-jpegs")?)),
            "--assert-targets" => args.assert_targets = true,
            other => return Err(format!("unknown argument {other}")),
        }
    }
    if args.out.as_os_str().is_empty() {
        return Err("--out DIR is required".into());
    }
    Ok(args)
}

struct Sample {
    category: SynthCategory,
    truth: [[f32; 2]; 4],
    found: [[f32; 2]; 4],
    error_px: f32,
    error_percent: f32,
    /// Share of the visible page inside the detected quad.
    kept: f32,
    source: QuadSource,
    quality: String,
    f_measure: Option<f64>,
    bw_bytes: u64,
    detect_ms: f32,
}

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

fn process(input: &str, quad: &DocumentQuad, output: &Path) -> Result<(), String> {
    process_page(
        ProcessRequest {
            original_path: input.to_string(),
            quad: quad.clone(),
            rotation_quarters: 0,
            mode: ColorMode::BlackWhite,
            params: params(),
            output_path: output.to_string_lossy().into_owned(),
        },
        CancelToken::new(),
    )
    .map(|_| ())
    .map_err(|e| format!("process_page: {e}"))
}

fn evaluate(name: &str, photo: &SynthPhoto, input: &str, work: &Path) -> Result<Sample, String> {
    let (w, h) = photo.rgb.dimensions();
    let diag = ((w as f32).powi(2) + (h as f32).powi(2)).sqrt();
    let started = std::time::Instant::now();
    let found =
        detect_page_quad(None, input.to_string(), false).map_err(|e| format!("detect: {e}"))?;
    let detect_ms = started.elapsed().as_secs_f32() * 1000.0;
    let error_px = corner_error(&photo.truth, &found.quad);
    let kept = kept_fraction(&photo.truth, &found.quad, w, h);

    let detected_out = work.join(format!("{name}-detected.png"));
    process(input, &found.quad, &detected_out)?;
    let bw_bytes = std::fs::metadata(&detected_out)
        .map_err(|e| e.to_string())?
        .len();

    // Pixel comparison needs every printed pixel visible in the photo.
    let f_measure = if photo.category.flat_and_whole() {
        let truth_out = work.join(format!("{name}-truth.png"));
        process(input, &photo.truth, &truth_out)?;
        let processed = image::ImageReader::open(&truth_out)
            .and_then(|r| r.with_guessed_format())
            .map_err(|e| e.to_string())?
            .decode()
            .map_err(|e| e.to_string())?
            .into_luma8();
        let _ = std::fs::remove_file(&truth_out);
        Some(f_measure(&photo.clean, &processed))
    } else {
        None
    };
    let _ = std::fs::remove_file(&detected_out);
    let corners = |q: &DocumentQuad| q.corners().map(|p| [p.x, p.y]);
    Ok(Sample {
        category: photo.category,
        truth: corners(&photo.truth),
        found: corners(&found.quad),
        error_px,
        error_percent: error_px / diag * 100.0,
        kept,
        source: found.source,
        quality: format!("{:?}", found.quality),
        f_measure,
        bw_bytes,
        detect_ms,
    })
}

fn is_success(s: &Sample) -> bool {
    if s.category == SynthCategory::TightFrame {
        s.kept >= TIGHT_MIN_KEPT
    } else {
        s.source != QuadSource::Fallback && s.error_percent <= SUCCESS_FRACTION * 100.0
    }
}

fn percentile(sorted: &[f32], q: f32) -> f32 {
    if sorted.is_empty() {
        return f32::NAN;
    }
    sorted[((sorted.len() - 1) as f32 * q).round() as usize]
}

fn summarize(samples: &[&Sample]) -> serde_json::Value {
    let mut pct: Vec<f32> = samples.iter().map(|s| s.error_percent).collect();
    pct.sort_by(f32::total_cmp);
    let mut px: Vec<f32> = samples.iter().map(|s| s.error_px).collect();
    px.sort_by(f32::total_cmp);
    let n = samples.len();
    let success = samples.iter().filter(|s| is_success(s)).count();
    let kept_min = samples.iter().map(|s| s.kept).fold(f32::INFINITY, f32::min);
    let mut sources: BTreeMap<String, usize> = BTreeMap::new();
    let mut qualities: BTreeMap<String, usize> = BTreeMap::new();
    for s in samples {
        *sources.entry(format!("{:?}", s.source)).or_default() += 1;
        *qualities.entry(s.quality.clone()).or_default() += 1;
    }
    let fs: Vec<f64> = samples.iter().filter_map(|s| s.f_measure).collect();
    let f_mean = if fs.is_empty() {
        None
    } else {
        Some(fs.iter().sum::<f64>() / fs.len() as f64)
    };
    let f_min = fs.iter().cloned().reduce(f64::min);
    let bytes = samples.iter().map(|s| s.bw_bytes).sum::<u64>() as f64 / n.max(1) as f64;
    let mut ms: Vec<f32> = samples.iter().map(|s| s.detect_ms).collect();
    ms.sort_by(f32::total_cmp);
    serde_json::json!({
        "count": n,
        "success_rate": success as f64 / n.max(1) as f64,
        "corner_error_percent": {
            "median": percentile(&pct, 0.5),
            "p95": percentile(&pct, 0.95),
            "max": pct.last().copied().unwrap_or(f32::NAN),
        },
        "corner_error_px": {
            "median": percentile(&px, 0.5),
            "p95": percentile(&px, 0.95),
            "max": px.last().copied().unwrap_or(f32::NAN),
        },
        "kept_min": kept_min,
        "sources": sources,
        "qualities": qualities,
        "bw_f_measure": { "count": fs.len(), "mean": f_mean, "min": f_min },
        "bw_bytes_per_page": bytes,
        "detect_ms_median": percentile(&ms, 0.5),
    })
}

fn row(name: &str, v: &serde_json::Value) -> String {
    let get = |path: &[&str]| {
        let mut x = v;
        for p in path {
            x = &x[*p];
        }
        x.as_f64().unwrap_or(f64::NAN)
    };
    format!(
        "{name:<12} {:>4} {:>7.1}% {:>7.1}% {:>7.2}% {:>7.2}% {:>8.2}% {:>7.1} {:>7.1} {:>6} {:>6.3} {:>6.3} {:>8.0} {:>7.0}",
        v["count"],
        get(&["success_rate"]) * 100.0,
        get(&["kept_min"]) * 100.0,
        get(&["corner_error_percent", "median"]),
        get(&["corner_error_percent", "p95"]),
        get(&["corner_error_percent", "max"]),
        get(&["corner_error_px", "median"]),
        get(&["corner_error_px", "p95"]),
        v["sources"]
            .get("Fallback")
            .and_then(|x| x.as_u64())
            .unwrap_or(0),
        get(&["bw_f_measure", "mean"]),
        get(&["bw_f_measure", "min"]),
        get(&["bw_bytes_per_page"]),
        get(&["detect_ms_median"]),
    )
}

fn main() -> ExitCode {
    let args = match parse_args() {
        Ok(a) => a,
        Err(e) => {
            eprintln!(
                "{e}\nusage: scan_eval --count N --seed S --out DIR [--tight N] [--write-jpegs DIR] [--assert-targets]"
            );
            return ExitCode::from(2);
        }
    };
    let work = args.out.join("work");
    if let Err(e) = std::fs::create_dir_all(&work) {
        eprintln!("cannot create {}: {e}", work.display());
        return ExitCode::from(2);
    }
    if let Some(dir) = &args.jpegs {
        if let Err(e) = std::fs::create_dir_all(dir) {
            eprintln!("cannot create {}: {e}", dir.display());
            return ExitCode::from(2);
        }
    }
    let mut samples = Vec::new();
    let mut per_seed = Vec::new();
    let tight = args.tight.unwrap_or(args.count.div_ceil(8));
    let runs = (args.seed..args.seed + args.count)
        .map(|seed| (seed, SynthCategory::of_seed(seed)))
        .chain((args.seed..args.seed + tight).map(|seed| (seed, SynthCategory::TightFrame)));
    for (seed, category) in runs {
        let (w, h) = category.phone_dims();
        let photo = if category == SynthCategory::TightFrame {
            synth_scan_photo_as(category, seed, w, h)
        } else {
            synth_scan_photo(seed, w, h)
        };
        let name = format!("synth-{seed:04}-{}.jpg", category.name());
        let path = args.jpegs.as_ref().unwrap_or(&work).join(&name);
        if let Err(e) = photo.rgb.save_with_format(&path, image::ImageFormat::Jpeg) {
            eprintln!("cannot write {}: {e}", path.display());
            return ExitCode::from(2);
        }
        let input = path.to_string_lossy().into_owned();
        let work_name = format!("{seed}-{}", category.name());
        match evaluate(&work_name, &photo, &input, &work) {
            Ok(s) => {
                per_seed.push(serde_json::json!({
                    "seed": seed,
                    "category": category.name(),
                    "error_px": s.error_px,
                    "error_percent": s.error_percent,
                    "kept": s.kept,
                    "source": format!("{:?}", s.source),
                    "quality": s.quality,
                    "bw_f_measure": s.f_measure,
                    "bw_bytes": s.bw_bytes,
                    "truth_quad": s.truth,
                    "found_quad": s.found,
                }));
                samples.push(s);
            }
            Err(e) => {
                eprintln!("seed {seed} {}: {e}", category.name());
                return ExitCode::from(1);
            }
        }
        if args.jpegs.is_none() {
            let _ = std::fs::remove_file(&path);
        }
    }
    let _ = std::fs::remove_dir(&work);

    // Corner error is defined only where the page outline is in the photo.
    let rotation: Vec<&Sample> = samples
        .iter()
        .filter(|s| s.category != SynthCategory::TightFrame)
        .collect();
    let overall = summarize(&rotation);
    let tight_samples: Vec<&Sample> = samples
        .iter()
        .filter(|s| s.category == SynthCategory::TightFrame)
        .collect();
    let mut categories = serde_json::Map::new();
    println!(
        "{:<12} {:>4} {:>8} {:>8} {:>8} {:>8} {:>9} {:>7} {:>7} {:>6} {:>6} {:>6} {:>8} {:>7}",
        "category",
        "n",
        "success",
        "kept min",
        "med%",
        "p95%",
        "max%",
        "med px",
        "p95 px",
        "fallbk",
        "F mean",
        "F min",
        "B&W B",
        "det ms"
    );
    for category in SynthCategory::ALL {
        let subset: Vec<&Sample> = samples.iter().filter(|s| s.category == category).collect();
        if subset.is_empty() {
            continue;
        }
        let v = summarize(&subset);
        println!("{}", row(category.name(), &v));
        categories.insert(category.name().to_string(), v);
    }
    println!("{}", row("all rotation", &overall));

    let report = serde_json::json!({
        "seed": args.seed,
        "count": args.count,
        "tight": tight,
        "success_threshold_percent": SUCCESS_FRACTION * 100.0,
        "tight_min_kept": TIGHT_MIN_KEPT,
        "overall": overall,
        "categories": categories,
        "samples": per_seed,
    });
    let report_path = args.out.join("report.json");
    if let Err(e) = std::fs::write(
        &report_path,
        serde_json::to_string_pretty(&report).unwrap_or_default(),
    ) {
        eprintln!("cannot write {}: {e}", report_path.display());
        return ExitCode::from(2);
    }
    println!("report: {}", report_path.display());

    if args.assert_targets {
        let median = overall["corner_error_percent"]["median"]
            .as_f64()
            .unwrap_or(f64::NAN) as f32;
        let p95 = overall["corner_error_percent"]["p95"]
            .as_f64()
            .unwrap_or(f64::NAN) as f32;
        let fallbacks = rotation
            .iter()
            .filter(|s| s.source == QuadSource::Fallback)
            .count();
        let fallback_share = fallbacks as f32 / rotation.len().max(1) as f32;
        let tight_kept = tight_samples.iter().map(|s| s.kept).fold(1.0f32, f32::min);
        let ok = median <= TARGET_MEDIAN_PERCENT
            && p95 <= TARGET_P95_PERCENT
            && fallback_share <= TARGET_FALLBACK_SHARE
            && tight_kept >= TIGHT_MIN_KEPT;
        if !ok {
            eprintln!(
                "targets missed: median {median:.2}% (≤ {TARGET_MEDIAN_PERCENT}), p95 {p95:.2}% (≤ {TARGET_P95_PERCENT}), fallback share {:.1}% (≤ {:.0}%), page-filling photos keep {:.1}% (≥ {:.0}%)",
                fallback_share * 100.0,
                TARGET_FALLBACK_SHARE * 100.0,
                tight_kept * 100.0,
                TIGHT_MIN_KEPT * 100.0
            );
            return ExitCode::from(1);
        }
        println!("targets met");
    }
    ExitCode::SUCCESS
}
