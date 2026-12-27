//! Antalia-2 Mini (cloud0day3/antalia-mini 1.0.1, Apache-2.0), a Turkish voice that reads
//! characters: a text encoder with a duration predictor, a frame-condition network, a
//! flow-matching mel generator run for 8 guided steps, and a Vocos-style vocoder whose STFT is
//! inverted here. The four graphs are the release's ONNX export (Space `cloud0day3/antalia-mini`,
//! revision b85000d2) converted to MNN; see `tools/tts/antalia/convert.sh`.
//!
//! The synthesis follows `antalia_mini.api.Antalia.say` with the release defaults (8 steps,
//! guidance 2.0, temperature 0.6, double-sound stretch 1.3, the spoken "ee, " prefix before a
//! chunk that starts with ö or ı and the " ee." suffix, both cut away again, the output EQ) and a
//! fixed seed, so the same text and speed always give the same audio.
//!
//! Everything runs on the device; errors carry kinds only, never text or file names.

pub(crate) mod dsp;
pub(crate) mod text;

use std::num::NonZeroUsize;
use std::path::Path;
use std::sync::{Arc, Mutex, PoisonError};

use mnn_sys::{InferenceConfig, ModuleEngine, NamedInput, PowerMode, TensorData};

use dsp::{
    HOP, Istft, OutputChain, SAMPLE_RATE, STACK, TorchRandn, cut, durations, frame_index,
    pause_after,
};
use text::{SPACE, encode, model_text, split_model_text};

/// The graphs of an installed pack, by file name inside its folder.
pub const TEXT_GRAPH: &str = "text.mnn";
pub const COND_GRAPH: &str = "cond.mnn";
pub const FLOW_GRAPH: &str = "flow.mnn";
pub const VOCODER_GRAPH: &str = "vocoder.mnn";

/// The release's speed (`defaults.speed`): the voice's own pace slowed a little. The app's
/// speed multiplies it.
const RELEASE_SPEED: f32 = 0.95;
const STEPS: usize = 8;
const GUIDANCE: f32 = 2.0;
const TEMPERATURE: f32 = 0.6;
const GEM_STRETCH: f32 = 1.3;
const PREFIX: &str = "ee, ";
const PREFIX_INITIALS: [char; 2] = ['ö', 'ı'];
const SUFFIX: &str = " ee.";
const FADE_SAMPLES: usize = 240;
const SEED: u32 = 0;
const N_MELS: usize = 128;
/// Inference threads: two big cores on the target tablets.
const THREADS: usize = 2;

/// Synthesised speech: mono 16-bit samples at [`AntaliaSpeech::sample_rate`], little-endian
/// bytes, so they cross to Kotlin as one byte array rather than one object per sample.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AntaliaSpeech {
    pub sample_rate: u32,
    pub pcm_le: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum AntaliaError {
    #[error("the voice files could not be loaded")]
    CannotLoad,
    #[error("speech synthesis failed")]
    Failed,
}

struct Graphs {
    text: ModuleEngine,
    cond: ModuleEngine,
    flow: ModuleEngine,
    vocoder: ModuleEngine,
    istft: Istft,
}

static ENGINE: Mutex<Option<(String, Arc<Mutex<Graphs>>)>> = Mutex::new(None);

fn config() -> InferenceConfig {
    let threads = NonZeroUsize::new(THREADS).unwrap_or(NonZeroUsize::MIN);
    InferenceConfig::new(threads).with_power(PowerMode::High)
}

fn load(dir: &Path) -> Result<Graphs, AntaliaError> {
    let open = |file: &str, inputs: &[&str], outputs: &[&str]| {
        ModuleEngine::from_file(dir.join(file), inputs, outputs, config())
            .map_err(|_| AntaliaError::CannotLoad)
    };
    Ok(Graphs {
        text: open(TEXT_GRAPH, &["ids"], &["h", "logd"])?,
        cond: open(COND_GRAPH, &["h", "idx"], &["ctok", "cnull"])?,
        flow: open(
            FLOW_GRAPH,
            &["x", "ctok", "cnull", "t", "dt", "cfg"],
            &["x_next"],
        )?,
        vocoder: open(VOCODER_GRAPH, &["z"], &["re", "im"])?,
        istft: Istft::new(),
    })
}

fn engine(dir: &str) -> Result<Arc<Mutex<Graphs>>, AntaliaError> {
    let mut cache = ENGINE.lock().unwrap_or_else(PoisonError::into_inner);
    if let Some((cached, graphs)) = cache.as_ref() {
        if cached == dir {
            return Ok(graphs.clone());
        }
    }
    // The previous voice leaves memory before the next one loads.
    *cache = None;
    let graphs = Arc::new(Mutex::new(load(Path::new(dir))?));
    *cache = Some((dir.to_string(), graphs.clone()));
    Ok(graphs)
}

fn failed<E>(_: E) -> AntaliaError {
    AntaliaError::Failed
}

impl Graphs {
    /// One chunk of model text to 48 kHz audio with the spoken prefix and suffix cut away,
    /// before the output chain.
    fn chunk(
        &self,
        chunk: &str,
        rng: &mut TorchRandn,
        speed: f32,
    ) -> Result<Vec<f32>, AntaliaError> {
        let prefix = if chunk.starts_with(PREFIX_INITIALS) {
            PREFIX
        } else {
            ""
        };
        let n_prefix = if prefix.is_empty() {
            0
        } else {
            encode(prefix).len() - 2
        };
        let n_suffix = encode(SUFFIX).len() - 2;
        let ids = encode(&format!("{prefix}{chunk}{SUFFIX}"));
        let len = ids.len();
        // The converted graphs take int32: an int64 input crashes MNN's integer kernels.
        let ids32: Vec<i32> = ids.iter().map(|&v| v as i32).collect();

        let out = self
            .text
            .run_named_dynamic(
                &[NamedInput {
                    name: "ids",
                    data: TensorData::I32(&ids32),
                    shape: &[1, len],
                }],
                &["h", "logd"],
            )
            .map_err(failed)?;
        let (h, logd) = (&out[0], &out[1]);
        if logd.data.len() != len {
            return Err(AntaliaError::Failed);
        }
        let dur = durations(&logd.data, &ids, SPACE, speed, GEM_STRETCH);
        let idx: Vec<i32> = frame_index(&dur).into_iter().map(|v| v as i32).collect();
        let frames = idx.len();
        let tokens = frames / STACK;

        let cond = self
            .cond
            .run_named_dynamic(
                &[
                    NamedInput {
                        name: "h",
                        data: TensorData::F32(&h.data),
                        shape: &h.shape,
                    },
                    NamedInput {
                        name: "idx",
                        data: TensorData::I32(&idx),
                        shape: &[1, frames],
                    },
                ],
                &["ctok", "cnull"],
            )
            .map_err(failed)?;
        let (ctok, cnull) = (&cond[0], &cond[1]);

        let width = N_MELS * STACK;
        let mut x = rng.randn(tokens * width, TEMPERATURE);
        let dt = 1.0 / STEPS as f32;
        for step in 0..STEPS {
            let t = [step as f32 * dt];
            let next = self
                .flow
                .run_named_dynamic(
                    &[
                        NamedInput {
                            name: "x",
                            data: TensorData::F32(&x),
                            shape: &[1, tokens, width],
                        },
                        NamedInput {
                            name: "ctok",
                            data: TensorData::F32(&ctok.data),
                            shape: &ctok.shape,
                        },
                        NamedInput {
                            name: "cnull",
                            data: TensorData::F32(&cnull.data),
                            shape: &cnull.shape,
                        },
                        NamedInput {
                            name: "t",
                            data: TensorData::F32(&t),
                            shape: &[1],
                        },
                        NamedInput {
                            name: "dt",
                            data: TensorData::F32(&[dt]),
                            shape: &[1],
                        },
                        NamedInput {
                            name: "cfg",
                            data: TensorData::F32(&[GUIDANCE]),
                            shape: &[1],
                        },
                    ],
                    &["x_next"],
                )
                .map_err(failed)?;
            x = next.into_iter().next().ok_or(AntaliaError::Failed)?.data;
            if x.len() != tokens * width {
                return Err(AntaliaError::Failed);
            }
        }

        let spec = self
            .vocoder
            .run_named_dynamic(
                &[NamedInput {
                    name: "z",
                    data: TensorData::F32(&x),
                    shape: &[1, tokens, width],
                }],
                &["re", "im"],
            )
            .map_err(failed)?;
        let (re, im) = (&spec[0].data, &spec[1].data);
        if re.len() != im.len() || re.len() % frames != 0 {
            return Err(AntaliaError::Failed);
        }
        let audio = self.istft.run(re, im, frames);

        // The chunk's own frames: after BOS and the prefix, before the suffix and EOS.
        let mut cum = 0usize;
        let (mut start, mut end) = (0usize, 0usize);
        for (j, d) in dur.iter().enumerate() {
            cum += *d as usize;
            if j == n_prefix {
                start = cum;
            }
            if j == len - 2 - n_suffix {
                end = cum;
            }
        }
        let start = if prefix.is_empty() { 0 } else { start * HOP };
        Ok(cut(
            &audio,
            start,
            end * HOP,
            !prefix.is_empty(),
            true,
            FADE_SAMPLES,
        ))
    }
}

/// Speaks `text` (already spelled out by the app's Turkish normaliser) with the Antalia voice
/// whose graphs are in `model_dir`, at `speed` times the release's pace (clamped to 0.5–2.0).
/// Text with nothing to speak gives no samples.
#[uniffi::export]
pub fn antalia_synthesize(
    model_dir: String,
    text: String,
    speed: f32,
) -> Result<AntaliaSpeech, AntaliaError> {
    let chunks = split_model_text(&model_text(&text));
    if chunks.is_empty() {
        return Ok(AntaliaSpeech {
            sample_rate: SAMPLE_RATE,
            pcm_le: Vec::new(),
        });
    }
    let speed = RELEASE_SPEED * speed.clamp(0.5, 2.0);
    let graphs = engine(&model_dir)?;
    let graphs = graphs.lock().unwrap_or_else(PoisonError::into_inner);
    let mut rng = TorchRandn::new(SEED);
    let mut chain = OutputChain::new();
    let mut pcm_le = Vec::new();
    for (k, chunk) in chunks.iter().enumerate() {
        let mut audio = graphs.chunk(chunk, &mut rng, speed)?;
        if k + 1 < chunks.len() {
            audio.resize(audio.len() + pause_after(chunk), 0.0);
        }
        for v in chain.process(&audio) {
            pcm_le.extend_from_slice(
                &((v.clamp(-1.0, 1.0) * i16::MAX as f32).round() as i16).to_le_bytes(),
            );
        }
    }
    Ok(AntaliaSpeech {
        sample_rate: SAMPLE_RATE,
        pcm_le,
    })
}

/// Whether the Antalia graphs are in memory.
#[uniffi::export]
pub fn antalia_engine_loaded() -> bool {
    ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .is_some()
}

/// Drops the Antalia graphs; the next synthesis loads them again.
#[uniffi::export]
pub fn antalia_release_engine() {
    *ENGINE.lock().unwrap_or_else(PoisonError::into_inner) = None;
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Runs only with `ANTALIA_DIR` set to a folder holding the four graphs.
    #[test]
    #[ignore]
    fn speaks_a_sentence_with_the_installed_graphs() {
        let Ok(dir) = std::env::var("ANTALIA_DIR") else {
            return;
        };
        let speech = antalia_synthesize(dir.clone(), "Merhaba, nasılsınız?".into(), 1.0).unwrap();
        let secs = speech.pcm_le.len() as f32 / 2.0 / speech.sample_rate as f32;
        assert!((0.8..3.0).contains(&secs), "{secs} s");
        assert!(antalia_engine_loaded());
        let again = antalia_synthesize(dir, "Merhaba, nasılsınız?".into(), 1.0).unwrap();
        assert_eq!(speech, again, "the same text gives the same audio");
        antalia_release_engine();
        assert!(!antalia_engine_loaded());
    }
}
