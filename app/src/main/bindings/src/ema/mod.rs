//! EMA Lightning (canberkkkkkk/ema-lightning, Apache-2.0), a Turkish voice that reads letters: a
//! text encoder with per-letter durations, a windowed aligner that gives every 25 Hz frame one
//! condition, a DiT that makes 64-dimensional latents in four distilled steps, and a HiFi-GAN style
//! decoder to 48 kHz. The graphs are this project's ONNX export of the release weights converted
//! to MNN; see `tools/tts/ema/`.
//!
//! The synthesis follows `ema_lightning.EMA.say` of release 1.3.0 with seed 0: the same pieces,
//! frame timeline, noise and pauses, so the same text and speed always give the same audio.
//!
//! Everything runs on the device; errors carry kinds only, never text or file names.

pub(crate) mod text;

use std::num::NonZeroUsize;
use std::path::Path;
use std::sync::{Arc, Mutex, PoisonError};

use mnn_sys::{InferenceConfig, ModuleEngine, NamedInput, PowerMode, TensorData};

use crate::antalia::dsp::TorchRandn;
use text::{alphabet, chunk, encode, words};

pub const TEXT_GRAPH: &str = "text.mnn";
pub const ALIGN_GRAPH: &str = "align.mnn";
pub const STEP_GRAPH: &str = "step.mnn";
pub const DECODER_GRAPH: &str = "decoder.mnn";

const SAMPLE_RATE: u32 = 48_000;
/// Audio samples per latent frame.
const HOP: usize = 1920;
const LATENT: usize = 64;
/// The distilled sampling times (`ema.pt` cfg "distilled.times").
const TIMES: [f32; 4] = [0.0, 0.25, 0.5, 0.75];
const MAX_WORD_FRAMES: f32 = 250.0;
const MAX_FRAMES: usize = 3000;
const SEED: u64 = 0;
/// Inference threads: two big cores on the target tablets.
const THREADS: usize = 2;

/// Synthesised speech: mono 16-bit little-endian samples at [`EmaSpeech::sample_rate`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct EmaSpeech {
    pub sample_rate: u32,
    pub pcm_le: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum EmaError {
    #[error("the voice files could not be loaded")]
    CannotLoad,
    #[error("speech synthesis failed")]
    Failed,
}

struct Graphs {
    text: ModuleEngine,
    align: ModuleEngine,
    step: ModuleEngine,
    decoder: ModuleEngine,
}

static ENGINE: Mutex<Option<(String, Arc<Mutex<Graphs>>)>> = Mutex::new(None);

fn load(dir: &Path) -> Result<Graphs, EmaError> {
    let threads = NonZeroUsize::new(THREADS).unwrap_or(NonZeroUsize::MIN);
    let open = |file: &str, inputs: &[&str], outputs: &[&str]| {
        let config = InferenceConfig::new(threads).with_power(PowerMode::High);
        ModuleEngine::from_file(dir.join(file), inputs, outputs, config)
            .map_err(|_| EmaError::CannotLoad)
    };
    Ok(Graphs {
        text: open(TEXT_GRAPH, &["ids"], &["h", "dur"])?,
        align: open(ALIGN_GRAPH, &["h", "cw", "cg", "fw", "fg"], &["cond"])?,
        step: open(STEP_GRAPH, &["x", "cond", "t"], &["x1"])?,
        decoder: open(DECODER_GRAPH, &["z"], &["audio"])?,
    })
}

fn engine(dir: &str) -> Result<Arc<Mutex<Graphs>>, EmaError> {
    let mut cache = ENGINE.lock().unwrap_or_else(PoisonError::into_inner);
    if let Some((cached, graphs)) = cache.as_ref() {
        if cached == dir {
            return Ok(graphs.clone());
        }
    }
    *cache = None;
    let graphs = Arc::new(Mutex::new(load(Path::new(dir))?));
    *cache = Some((dir.to_string(), graphs.clone()));
    Ok(graphs)
}

fn failed<E>(_: E) -> EmaError {
    EmaError::Failed
}

/// The frame timeline of one piece: the word of every frame, its position inside the word, and
/// the aligner's letter and frame positions (`Acoustic.sound_stage` with `Aligner.letter_pos`).
#[derive(Debug, PartialEq)]
pub(crate) struct Timeline {
    pub fw: Vec<i32>,
    pub cg: Vec<f32>,
    pub fg: Vec<f32>,
}

fn round_half_even(x: f32) -> f32 {
    let f = x.floor();
    let d = x - f;
    if d > 0.5 || (d == 0.5 && f % 2.0 != 0.0) {
        f + 1.0
    } else {
        f
    }
}

/// Frames per word from the letters' durations (in frames at speed 1) divided by `speed`, rounded
/// half to even and clamped to 1..=250, laid out as the package's `Engine.plan` and
/// `Acoustic.sound_stage` lay them out.
pub(crate) fn timeline(dur: &[f32], cw: &[i32], ws: &[i32], speed: f32) -> Timeline {
    let letters = dur.len();
    let n_words = cw.last().map_or(0, |w| *w as usize + 1);
    let dur: Vec<f32> = dur.iter().map(|d| d / speed).collect();
    let mut per_word = vec![0f32; n_words];
    for (d, w) in dur.iter().zip(cw) {
        per_word[*w as usize] += d;
    }
    let counts: Vec<usize> = per_word
        .iter()
        .map(|s| round_half_even(*s).clamp(1.0, MAX_WORD_FRAMES) as usize)
        .collect();
    let frames = counts.iter().sum::<usize>().min(MAX_FRAMES);
    let mut fw = Vec::with_capacity(frames);
    let mut fp = Vec::with_capacity(frames);
    'words: for (w, n) in counts.iter().enumerate() {
        for k in 0..*n {
            if fw.len() == frames {
                break 'words;
            }
            fw.push(w as i32);
            fp.push((k as f64 / *n as f64) as f32);
        }
    }
    // In-word position of every letter: the middle of its duration over the word's total.
    let c: Vec<f32> = dur.iter().map(|d| d.max(1e-4)).collect();
    let mut done = Vec::with_capacity(letters);
    let mut acc = 0f32;
    for v in &c {
        acc += v;
        done.push(acc);
    }
    let before: Vec<f32> = done.iter().zip(&c).map(|(d, v)| d - v).collect();
    let mut total = vec![0f32; n_words];
    for (v, w) in c.iter().zip(cw) {
        total[*w as usize] += v;
    }
    let cp: Vec<f32> = (0..letters)
        .map(|i| {
            let t = total[cw[i] as usize].max(1e-8);
            ((done[i] - before[ws[i] as usize] - 0.5 * c[i]) / t).clamp(0.0, 1.0)
        })
        .collect();
    // Letter positions on one axis: each word starts after the letters of the words before it.
    let mut wlen = vec![0f32; letters.max(n_words)];
    for w in cw {
        wlen[*w as usize] += 1.0;
    }
    for v in wlen.iter_mut() {
        *v = v.max(1.0);
    }
    let mut woff = Vec::with_capacity(wlen.len());
    let mut sum = 0f32;
    for v in &wlen {
        sum += v;
        woff.push(sum - v);
    }
    let cg = (0..letters)
        .map(|i| {
            let w = cw[i] as usize;
            woff[w] + cp[i] * wlen[w]
        })
        .collect();
    let fg = fw
        .iter()
        .zip(&fp)
        .map(|(w, p)| woff[*w as usize] + p * wlen[*w as usize])
        .collect();
    Timeline { fw, cg, fg }
}

impl Graphs {
    /// One piece of model text to 48 kHz audio.
    fn piece(&self, piece: &str, seed: u64, speed: f32) -> Result<Vec<f32>, EmaError> {
        let ids = encode(piece);
        let (cw, ws) = words(piece);
        let letters = ids.len();
        let out = self
            .text
            .run_named_dynamic(
                &[NamedInput {
                    name: "ids",
                    data: TensorData::I32(&ids),
                    shape: &[1, letters],
                }],
                &["h", "dur"],
            )
            .map_err(failed)?;
        let (h, dur) = (&out[0], &out[1]);
        if dur.data.len() != letters {
            return Err(EmaError::Failed);
        }
        let line = timeline(&dur.data, &cw, &ws, speed);
        let frames = line.fw.len();
        let cond = self
            .align
            .run_named_dynamic(
                &[
                    NamedInput {
                        name: "h",
                        data: TensorData::F32(&h.data),
                        shape: &h.shape,
                    },
                    NamedInput {
                        name: "cw",
                        data: TensorData::I32(&cw),
                        shape: &[1, letters],
                    },
                    NamedInput {
                        name: "cg",
                        data: TensorData::F32(&line.cg),
                        shape: &[1, letters],
                    },
                    NamedInput {
                        name: "fw",
                        data: TensorData::I32(&line.fw),
                        shape: &[1, frames],
                    },
                    NamedInput {
                        name: "fg",
                        data: TensorData::F32(&line.fg),
                        shape: &[1, frames],
                    },
                ],
                &["cond"],
            )
            .map_err(failed)?
            .into_iter()
            .next()
            .ok_or(EmaError::Failed)?;
        // torch.Generator().manual_seed(seed) keeps the seed's low 32 bits.
        let noise = TorchRandn::new(seed as u32).randn(TIMES.len() * frames * LATENT, 1.0);
        let step_len = frames * LATENT;
        let mut x = noise[..step_len].to_vec();
        let mut x1 = Vec::new();
        for (k, t) in TIMES.iter().enumerate() {
            x1 = self
                .step
                .run_named_dynamic(
                    &[
                        NamedInput {
                            name: "x",
                            data: TensorData::F32(&x),
                            shape: &[1, frames, LATENT],
                        },
                        NamedInput {
                            name: "cond",
                            data: TensorData::F32(&cond.data),
                            shape: &cond.shape,
                        },
                        NamedInput {
                            name: "t",
                            data: TensorData::F32(&[*t]),
                            shape: &[1],
                        },
                    ],
                    &["x1"],
                )
                .map_err(failed)?
                .into_iter()
                .next()
                .ok_or(EmaError::Failed)?
                .data;
            if x1.len() != step_len {
                return Err(EmaError::Failed);
            }
            if let Some(next) = TIMES.get(k + 1) {
                let fresh = &noise[(k + 1) * step_len..(k + 2) * step_len];
                x = fresh
                    .iter()
                    .zip(&x1)
                    .map(|(n, v)| (1.0 - next) * n + next * v)
                    .collect();
            }
        }
        let mut audio = self
            .decoder
            .run_named_dynamic(
                &[NamedInput {
                    name: "z",
                    data: TensorData::F32(&x1),
                    shape: &[1, frames, LATENT],
                }],
                &["audio"],
            )
            .map_err(failed)?
            .into_iter()
            .next()
            .ok_or(EmaError::Failed)?
            .data;
        audio.truncate(frames * HOP);
        Ok(audio)
    }
}

/// Speaks `text` (already spelled out by the app's Turkish normaliser) with the EMA Lightning voice
/// whose graphs are in `model_dir`, at `speed` (clamped to 0.5–2.0). Text with nothing to speak
/// gives no samples.
#[uniffi::export]
pub fn ema_synthesize(model_dir: String, text: String, speed: f32) -> Result<EmaSpeech, EmaError> {
    let speed = speed.clamp(0.5, 2.0);
    let pieces = chunk(&alphabet(&text), speed);
    if pieces.is_empty() {
        return Ok(EmaSpeech {
            sample_rate: SAMPLE_RATE,
            pcm_le: Vec::new(),
        });
    }
    let graphs = engine(&model_dir)?;
    let graphs = graphs.lock().unwrap_or_else(PoisonError::into_inner);
    let mut pcm_le = Vec::new();
    for (i, (piece, pause)) in pieces.iter().enumerate() {
        let seed = SEED.wrapping_mul(1_000_003).wrapping_add(i as u64) % (1 << 63);
        for v in graphs.piece(piece, seed, speed)? {
            pcm_le
                .extend_from_slice(&((v.clamp(-1.0, 1.0) * 32767.0).round() as i16).to_le_bytes());
        }
        let silence = (pause * SAMPLE_RATE as f32).round() as usize;
        pcm_le.resize(pcm_le.len() + 2 * silence, 0);
    }
    Ok(EmaSpeech {
        sample_rate: SAMPLE_RATE,
        pcm_le,
    })
}

/// Whether the EMA Lightning graphs are in memory.
#[uniffi::export]
pub fn ema_engine_loaded() -> bool {
    ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .is_some()
}

/// Drops the EMA Lightning graphs; the next synthesis loads them again.
#[uniffi::export]
pub fn ema_release_engine() {
    *ENGINE.lock().unwrap_or_else(PoisonError::into_inner) = None;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timeline_rounds_words_and_places_frames_inside_them() {
        // "ab c": word 0 is "ab " (3 letters), word 1 is "c".
        let (cw, ws) = words("ab c");
        let line = timeline(&[1.0, 1.5, 0.5, 2.5], &cw, &ws, 1.0);
        // 3.0 frames, then 2.5 rounded half to even.
        assert_eq!(line.fw, vec![0, 0, 0, 1, 1]);
        // Frame positions: word offset (0, then 3 letters) plus position times word length.
        assert_eq!(line.fg, vec![0.0, 1.0, 2.0, 3.0, 3.5]);
        // Letter positions: the middle of each letter's share of its word.
        let want = [
            1.0 / 6.0 * 3.0,
            (1.0 + 0.75) / 3.0 * 3.0,
            (2.5 + 0.25) / 3.0 * 3.0,
            3.0 + 0.5,
        ];
        for (got, want) in line.cg.iter().zip(want) {
            assert!((got - want).abs() < 1e-6, "{got} vs {want}");
        }
    }

    #[test]
    fn speed_shortens_words_and_never_below_one_frame() {
        let (cw, ws) = words("a b");
        assert_eq!(
            timeline(&[4.0, 0.1, 4.0], &cw, &ws, 2.0).fw,
            vec![0, 0, 1, 1]
        );
        assert_eq!(timeline(&[0.1, 0.1, 0.1], &cw, &ws, 1.0).fw, vec![0, 1]);
    }

    /// Runs only with `EMA_DIR` set to a folder holding the four graphs.
    #[test]
    #[ignore]
    fn speaks_a_sentence_with_the_installed_graphs() {
        let Ok(dir) = std::env::var("EMA_DIR") else {
            return;
        };
        let speech = ema_synthesize(dir.clone(), "Merhaba, nasılsınız?".into(), 1.0).unwrap();
        let secs = speech.pcm_le.len() as f32 / 2.0 / speech.sample_rate as f32;
        assert!((0.8..3.0).contains(&secs), "{secs} s");
        let again = ema_synthesize(dir, "Merhaba, nasılsınız?".into(), 1.0).unwrap();
        assert_eq!(speech, again, "the same text gives the same audio");
        ema_release_engine();
        assert!(!ema_engine_loaded());
    }
}
