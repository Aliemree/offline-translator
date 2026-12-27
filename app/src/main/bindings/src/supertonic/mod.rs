//! Supertonic 3 (Supertone Inc., BigScience OpenRAIL-M), a multilingual flow-matching voice that
//! reads Unicode characters: a duration predictor that gives the length of the whole utterance, a
//! text encoder, a vector field estimator run for a fixed number of Euler steps over a latent
//! sequence of that length, and a vocoder to 44.1 kHz. One set of graphs serves every preset voice;
//! a voice is a style file (`M1.json`, `F1.json`) of two small tensors. The graphs are the official
//! ONNX release (`Supertone/supertonic-3`) converted to MNN; see `tools/tts/supertonic/`.
//!
//! The synthesis follows `TextToSpeech.__call__` of the official `py/helper.py` with Turkish text:
//! the same text preprocessing and `<tr>` tags, the utterance length from the duration predictor
//! divided by the speed, 8 steps, and chunks of at most 300 characters. The prosody is the
//! model's own: speed changes only the predicted length, never the audio afterwards. The starting
//! noise is seeded, so the same text, voice and speed always give the same audio.
//!
//! Everything runs on the device; errors carry kinds only, never text or file names.

pub(crate) mod text;

use std::collections::HashMap;
use std::num::NonZeroUsize;
use std::path::Path;
use std::sync::{Arc, Mutex, PoisonError};

use mnn_sys::{InferenceConfig, MemoryMode, ModuleEngine, NamedInput, PowerMode, TensorData};
use serde::Deserialize;

use crate::antalia::dsp::TorchRandn;
use text::{Piece, ids, pieces};

/// The files of an installed pack, by name inside its folder.
pub const DURATION_GRAPH: &str = "duration_predictor.mnn";
pub const TEXT_GRAPH: &str = "text_encoder.mnn";
pub const VECTOR_GRAPH: &str = "vector_estimator.mnn";
pub const VOCODER_GRAPH: &str = "vocoder.mnn";
pub const CONFIG: &str = "tts.json";
pub const INDEXER: &str = "unicode_indexer.json";

/// Denoising steps: the official example's default.
const STEPS: usize = 8;
/// Shortest utterance the helper lets the latent have, in seconds.
const MIN_SECONDS: f32 = 0.05;
/// Longest piece, in seconds of audio: about twice the longest 300-character piece at speed 0.5.
const MAX_SECONDS: f32 = 60.0;
const SEED: u32 = 0;
/// Inference threads: two big cores on the target tablets.
const THREADS: usize = 2;

/// Synthesised speech: mono 16-bit little-endian samples at [`SupertonicSpeech::sample_rate`].
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct SupertonicSpeech {
    pub sample_rate: u32,
    pub pcm_le: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum SupertonicError {
    #[error("the voice files could not be loaded")]
    CannotLoad,
    #[error("the voice is not in the pack")]
    UnknownVoice,
    #[error("speech synthesis failed")]
    Failed,
}

#[derive(Debug, Deserialize)]
struct Config {
    ae: AeConfig,
    ttl: TtlConfig,
}

#[derive(Debug, Deserialize)]
struct AeConfig {
    sample_rate: u32,
    base_chunk_size: usize,
}

#[derive(Debug, Deserialize)]
struct TtlConfig {
    latent_dim: usize,
    chunk_compress_factor: usize,
}

#[derive(Debug, Deserialize)]
struct StyleFile {
    style_ttl: StyleTensor,
    style_dp: StyleTensor,
}

#[derive(Debug, Deserialize)]
struct StyleTensor {
    data: Vec<Vec<Vec<f32>>>,
    dims: Vec<usize>,
}

/// A preset voice: the style of the text encoder and vector estimator, and of the duration
/// predictor, each with its shape.
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Style {
    ttl: Vec<f32>,
    ttl_shape: Vec<usize>,
    dp: Vec<f32>,
    dp_shape: Vec<usize>,
}

impl StyleTensor {
    fn flat(&self) -> Option<Vec<f32>> {
        let flat: Vec<f32> = self.data.iter().flatten().flatten().copied().collect();
        let ok = self.dims.len() == 3
            && self.dims[0] == 1
            && flat.len() == self.dims.iter().product::<usize>();
        ok.then_some(flat)
    }
}

pub(crate) fn parse_style(json: &str) -> Option<Style> {
    let file: StyleFile = serde_json::from_str(json).ok()?;
    Some(Style {
        ttl: file.style_ttl.flat()?,
        ttl_shape: file.style_ttl.dims,
        dp: file.style_dp.flat()?,
        dp_shape: file.style_dp.dims,
    })
}

/// A voice name is a style file in the pack: letters and digits only, so it never leaves the
/// pack's folder.
fn valid_voice(voice: &str) -> bool {
    !voice.is_empty() && voice.len() <= 16 && voice.chars().all(|c| c.is_ascii_alphanumeric())
}

struct Graphs {
    duration: ModuleEngine,
    text: ModuleEngine,
    vector: ModuleEngine,
    vocoder: ModuleEngine,
    sample_rate: u32,
    /// Audio samples per latent frame.
    chunk: usize,
    /// Channels of a latent frame.
    latent: usize,
    indexer: Vec<i64>,
    styles: HashMap<String, Style>,
}

static ENGINE: Mutex<Option<(String, Arc<Mutex<Graphs>>)>> = Mutex::new(None);

fn load(dir: &Path) -> Result<Graphs, SupertonicError> {
    let threads = NonZeroUsize::new(THREADS).unwrap_or(NonZeroUsize::MIN);
    // Low memory keeps the int8 weights of the vector estimator packed instead of expanding them
    // to float when the graph loads; on the Mac it also lowered the peak from 668 to 532 MB.
    let open = |file: &str, inputs: &[&str], outputs: &[&str]| {
        let config = InferenceConfig::new(threads)
            .with_power(PowerMode::High)
            .with_memory(MemoryMode::Low);
        ModuleEngine::from_file(dir.join(file), inputs, outputs, config)
            .map_err(|_| SupertonicError::CannotLoad)
    };
    let read = |file: &str| {
        std::fs::read_to_string(dir.join(file)).map_err(|_| SupertonicError::CannotLoad)
    };
    let config: Config =
        serde_json::from_str(&read(CONFIG)?).map_err(|_| SupertonicError::CannotLoad)?;
    let indexer: Vec<i64> =
        serde_json::from_str(&read(INDEXER)?).map_err(|_| SupertonicError::CannotLoad)?;
    let chunk = config.ae.base_chunk_size * config.ttl.chunk_compress_factor;
    let latent = config.ttl.latent_dim * config.ttl.chunk_compress_factor;
    // TorchRandn draws in blocks of 16; every latent frame must fill whole blocks.
    if chunk == 0 || latent == 0 || latent % 16 != 0 || config.ae.sample_rate == 0 {
        return Err(SupertonicError::CannotLoad);
    }
    Ok(Graphs {
        duration: open(
            DURATION_GRAPH,
            &["text_ids", "style_dp", "text_mask"],
            &["duration"],
        )?,
        text: open(
            TEXT_GRAPH,
            &["text_ids", "style_ttl", "text_mask"],
            &["text_emb"],
        )?,
        vector: open(
            VECTOR_GRAPH,
            &[
                "noisy_latent",
                "text_emb",
                "style_ttl",
                "latent_mask",
                "text_mask",
                "current_step",
                "total_step",
            ],
            &["denoised_latent"],
        )?,
        vocoder: open(VOCODER_GRAPH, &["latent"], &["wav_tts"])?,
        sample_rate: config.ae.sample_rate,
        chunk,
        latent,
        indexer,
        styles: HashMap::new(),
    })
}

fn engine(dir: &str) -> Result<Arc<Mutex<Graphs>>, SupertonicError> {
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

fn failed<E>(_: E) -> SupertonicError {
    SupertonicError::Failed
}

/// Latent frames for `seconds` of audio: the helper's `ceil(seconds * rate / chunk)`, at least one.
pub(crate) fn latent_frames(seconds: f32, sample_rate: u32, chunk: usize) -> usize {
    let samples = (seconds * sample_rate as f32) as usize;
    samples.div_ceil(chunk).max(1)
}

impl Graphs {
    fn style(&mut self, dir: &str, voice: &str) -> Result<Style, SupertonicError> {
        if let Some(style) = self.styles.get(voice) {
            return Ok(style.clone());
        }
        let json = std::fs::read_to_string(Path::new(dir).join(format!("{voice}.json")))
            .map_err(|_| SupertonicError::UnknownVoice)?;
        let style = parse_style(&json).ok_or(SupertonicError::CannotLoad)?;
        self.styles.insert(voice.to_string(), style.clone());
        Ok(style)
    }

    /// One piece of text to audio at the model's sample rate.
    fn piece(
        &self,
        text: &str,
        style: &Style,
        speed: f32,
        seed: u32,
    ) -> Result<Vec<f32>, SupertonicError> {
        let ids = ids(&self.indexer, text);
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let len = ids.len();
        let mask = vec![1f32; len];
        let ids_shape = [1, len];
        let mask_shape = [1, 1, len];
        let ids_in = NamedInput {
            name: "text_ids",
            data: TensorData::I32(&ids),
            shape: &ids_shape,
        };
        let mask_in = NamedInput {
            name: "text_mask",
            data: TensorData::F32(&mask),
            shape: &mask_shape,
        };
        let style_ttl = NamedInput {
            name: "style_ttl",
            data: TensorData::F32(&style.ttl),
            shape: &style.ttl_shape,
        };
        let duration = self
            .duration
            .run_named_dynamic(
                &[
                    ids_in,
                    NamedInput {
                        name: "style_dp",
                        data: TensorData::F32(&style.dp),
                        shape: &style.dp_shape,
                    },
                    mask_in,
                ],
                &["duration"],
            )
            .map_err(failed)?
            .into_iter()
            .next()
            .and_then(|t| t.data.first().copied())
            .ok_or(SupertonicError::Failed)?;
        if !duration.is_finite() {
            return Err(SupertonicError::Failed);
        }
        let seconds = (duration / speed).clamp(MIN_SECONDS, MAX_SECONDS);
        let emb = self
            .text
            .run_named_dynamic(&[ids_in, style_ttl, mask_in], &["text_emb"])
            .map_err(failed)?
            .into_iter()
            .next()
            .ok_or(SupertonicError::Failed)?;
        let frames = latent_frames(seconds, self.sample_rate, self.chunk);
        let size = self.latent * frames;
        let latent_shape = [1, self.latent, frames];
        let frame_mask = vec![1f32; frames];
        let frame_mask_shape = [1, 1, frames];
        let total = [STEPS as f32];
        let mut x = TorchRandn::new(seed).randn(size, 1.0);
        for step in 0..STEPS {
            let current = [step as f32];
            x = self
                .vector
                .run_named_dynamic(
                    &[
                        NamedInput {
                            name: "noisy_latent",
                            data: TensorData::F32(&x),
                            shape: &latent_shape,
                        },
                        NamedInput {
                            name: "text_emb",
                            data: TensorData::F32(&emb.data),
                            shape: &emb.shape,
                        },
                        style_ttl,
                        NamedInput {
                            name: "latent_mask",
                            data: TensorData::F32(&frame_mask),
                            shape: &frame_mask_shape,
                        },
                        mask_in,
                        NamedInput {
                            name: "current_step",
                            data: TensorData::F32(&current),
                            shape: &[1],
                        },
                        NamedInput {
                            name: "total_step",
                            data: TensorData::F32(&total),
                            shape: &[1],
                        },
                    ],
                    &["denoised_latent"],
                )
                .map_err(failed)?
                .into_iter()
                .next()
                .ok_or(SupertonicError::Failed)?
                .data;
            if x.len() != size {
                return Err(SupertonicError::Failed);
            }
        }
        let mut audio = self
            .vocoder
            .run_named_dynamic(
                &[NamedInput {
                    name: "latent",
                    data: TensorData::F32(&x),
                    shape: &latent_shape,
                }],
                &["wav_tts"],
            )
            .map_err(failed)?
            .into_iter()
            .next()
            .ok_or(SupertonicError::Failed)?
            .data;
        audio.truncate((seconds * self.sample_rate as f32) as usize);
        Ok(audio)
    }
}

fn push_pcm(pcm_le: &mut Vec<u8>, audio: &[f32]) {
    for v in audio {
        pcm_le.extend_from_slice(&((v.clamp(-1.0, 1.0) * 32767.0).round() as i16).to_le_bytes());
    }
}

/// Speaks `text` (already spelled out by the app's Turkish normaliser) with the Supertonic 3
/// preset `voice` (a style file of the pack, such as `M1`) whose graphs are in `model_dir`, at
/// `speed` (clamped to 0.5–2.0). Text with nothing to speak gives no samples.
#[uniffi::export]
pub fn supertonic_synthesize(
    model_dir: String,
    voice: String,
    text: String,
    speed: f32,
) -> Result<SupertonicSpeech, SupertonicError> {
    if !valid_voice(&voice) {
        return Err(SupertonicError::UnknownVoice);
    }
    let speed = speed.clamp(0.5, 2.0);
    let pieces = pieces(&text);
    if pieces.is_empty() {
        return Ok(SupertonicSpeech {
            sample_rate: 44_100,
            pcm_le: Vec::new(),
        });
    }
    let graphs = engine(&model_dir)?;
    let mut graphs = graphs.lock().unwrap_or_else(PoisonError::into_inner);
    let style = graphs.style(&model_dir, &voice)?;
    let rate = graphs.sample_rate;
    let mut pcm_le = Vec::new();
    for (i, Piece { text, pause }) in pieces.iter().enumerate() {
        let audio = graphs.piece(text, &style, speed, SEED.wrapping_add(i as u32))?;
        push_pcm(&mut pcm_le, &audio);
        let silence = (pause * rate as f32).round() as usize;
        pcm_le.resize(pcm_le.len() + 2 * silence, 0);
    }
    Ok(SupertonicSpeech {
        sample_rate: rate,
        pcm_le,
    })
}

/// Whether the Supertonic graphs are in memory.
#[uniffi::export]
pub fn supertonic_engine_loaded() -> bool {
    ENGINE
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
        .is_some()
}

/// Drops the Supertonic graphs; the next synthesis loads them again.
#[uniffi::export]
pub fn supertonic_release_engine() {
    *ENGINE.lock().unwrap_or_else(PoisonError::into_inner) = None;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn latent_frames_round_up_to_whole_frames() {
        // 44.1 kHz with 3072 samples a frame.
        assert_eq!(latent_frames(1.0, 44_100, 3072), 15);
        assert_eq!(latent_frames(3072.0 / 44_100.0, 44_100, 3072), 1);
        assert_eq!(latent_frames(0.0, 44_100, 3072), 1);
    }

    #[test]
    fn style_needs_one_voice_of_the_stated_shape() {
        let ok = r#"{"style_ttl":{"data":[[[1,2],[3,4]]],"dims":[1,2,2],"type":"float32"},
                     "style_dp":{"data":[[[5,6]]],"dims":[1,1,2],"type":"float32"},"metadata":{}}"#;
        let style = parse_style(ok).unwrap();
        assert_eq!(style.ttl, vec![1.0, 2.0, 3.0, 4.0]);
        assert_eq!(style.dp_shape, vec![1, 1, 2]);
        let short = ok.replace("[1,2,2]", "[1,2,3]");
        assert!(parse_style(&short).is_none());
        assert!(parse_style("{}").is_none());
    }

    #[test]
    fn voice_names_stay_inside_the_pack() {
        assert!(valid_voice("M1"));
        assert!(valid_voice("F1"));
        assert!(!valid_voice("../M1"));
        assert!(!valid_voice("M1.json"));
        assert!(!valid_voice(""));
        assert_eq!(
            supertonic_synthesize("/nowhere".into(), "../x".into(), "Merhaba.".into(), 1.0),
            Err(SupertonicError::UnknownVoice)
        );
    }

    #[test]
    fn nothing_to_speak_gives_no_samples_without_loading() {
        let speech =
            supertonic_synthesize("/nowhere".into(), "M1".into(), "  ".into(), 1.0).unwrap();
        assert!(speech.pcm_le.is_empty());
    }

    /// Runs only with `SUPERTONIC_DIR` set to a folder holding the pack's files.
    #[test]
    #[ignore]
    fn speaks_a_sentence_with_the_installed_graphs() {
        let Ok(dir) = std::env::var("SUPERTONIC_DIR") else {
            return;
        };
        for voice in ["M1", "F1"] {
            let speech = supertonic_synthesize(
                dir.clone(),
                voice.into(),
                "Merhaba, nasılsınız?".into(),
                1.0,
            )
            .unwrap();
            let secs = speech.pcm_le.len() as f32 / 2.0 / speech.sample_rate as f32;
            assert!((0.8..4.0).contains(&secs), "{voice}: {secs} s");
            let again = supertonic_synthesize(
                dir.clone(),
                voice.into(),
                "Merhaba, nasılsınız?".into(),
                1.0,
            )
            .unwrap();
            assert_eq!(speech, again, "the same text gives the same audio");
        }
        supertonic_release_engine();
        assert!(!supertonic_engine_loaded());
    }
}
