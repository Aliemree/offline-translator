//! Speaks each line of a text file with an extra voice and writes one 16-bit WAV per line.
//!
//! Usage: voice_say <antalia|ema|supertonic:VOICE> <model dir> <lines file> <output prefix> [speed]
//! Writes `<output prefix>-<n>.wav` and prints the audio length and the synthesis time.

use std::io::Write;
use std::time::Instant;

use bindings::antalia::antalia_synthesize;
use bindings::ema::ema_synthesize;
use bindings::supertonic::supertonic_synthesize;

fn write_wav(path: &str, rate: u32, pcm_le: &[u8]) -> std::io::Result<()> {
    let mut f = std::io::BufWriter::new(std::fs::File::create(path)?);
    let data = pcm_le.len() as u32;
    f.write_all(b"RIFF")?;
    f.write_all(&(36 + data).to_le_bytes())?;
    f.write_all(b"WAVEfmt ")?;
    f.write_all(&16u32.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&1u16.to_le_bytes())?;
    f.write_all(&rate.to_le_bytes())?;
    f.write_all(&(rate * 2).to_le_bytes())?;
    f.write_all(&2u16.to_le_bytes())?;
    f.write_all(&16u16.to_le_bytes())?;
    f.write_all(b"data")?;
    f.write_all(&data.to_le_bytes())?;
    f.write_all(pcm_le)?;
    Ok(())
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let supertonic = args.get(1).and_then(|a| a.strip_prefix("supertonic:"));
    if args.len() < 5 || !(matches!(args[1].as_str(), "antalia" | "ema") || supertonic.is_some()) {
        eprintln!(
            "usage: voice_say <antalia|ema|supertonic:VOICE> <model dir> <lines file> <output prefix> [speed]"
        );
        std::process::exit(2);
    }
    let speed = args.get(5).and_then(|s| s.parse().ok()).unwrap_or(1.0);
    let text = std::fs::read_to_string(&args[3]).expect("lines file");
    for (n, line) in text.lines().filter(|l| !l.trim().is_empty()).enumerate() {
        let started = Instant::now();
        let (rate, pcm) = if let Some(voice) = supertonic {
            let s =
                supertonic_synthesize(args[2].clone(), voice.to_string(), line.to_string(), speed)
                    .expect("synthesis");
            (s.sample_rate, s.pcm_le)
        } else if args[1] == "antalia" {
            let s =
                antalia_synthesize(args[2].clone(), line.to_string(), speed).expect("synthesis");
            (s.sample_rate, s.pcm_le)
        } else {
            let s = ema_synthesize(args[2].clone(), line.to_string(), speed).expect("synthesis");
            (s.sample_rate, s.pcm_le)
        };
        let ms = started.elapsed().as_millis();
        let secs = pcm.len() as f64 / 2.0 / rate as f64;
        write_wav(&format!("{}-{}.wav", args[4], n + 1), rate, &pcm).expect("wav");
        println!(
            "{}: {secs:.2} s audio in {ms} ms (RTF {:.3})",
            n + 1,
            ms as f64 / 1000.0 / secs
        );
    }
}
