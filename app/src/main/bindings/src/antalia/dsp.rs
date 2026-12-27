//! The numeric glue between the four Antalia-2 Mini graphs, as the release computes it:
//! torch-identical noise, durations, the frame-to-symbol index, the inverse STFT, the cut of
//! the spoken prefix and suffix, and the output chain (EQ, de-esser, make-up gain, limiter).
//!
//! Transcribed from the release's browser glue (`js/tts.js` of the Space
//! `cloud0day3/antalia-mini`, revision b85000d2), which reproduces `antalia_mini.api`.

use std::f64::consts::PI;

pub(crate) const SAMPLE_RATE: u32 = 48_000;
pub(crate) const N_FFT: usize = 2048;
pub(crate) const HOP: usize = 512;
/// Mel frames per generator token.
pub(crate) const STACK: usize = 2;
const MAX_DUR: f32 = 60.0;

/// `torch.Generator().manual_seed(seed)` followed by `torch.randn(n, 256, generator=g)` calls
/// on the CPU: mt19937, a float in [0, 1) from the low 24 bits of each draw, Box-Muller over
/// blocks of 16 in float32.
pub(crate) struct TorchRandn {
    state: [u32; 624],
    index: usize,
}

impl TorchRandn {
    pub(crate) fn new(seed: u32) -> Self {
        let mut state = [0u32; 624];
        state[0] = seed;
        for i in 1..624 {
            let prev = state[i - 1];
            state[i] = 1_812_433_253u32
                .wrapping_mul(prev ^ (prev >> 30))
                .wrapping_add(i as u32);
        }
        Self { state, index: 624 }
    }

    fn next_u32(&mut self) -> u32 {
        if self.index >= 624 {
            for k in 0..624 {
                let y = (self.state[k] & 0x8000_0000) | (self.state[(k + 1) % 624] & 0x7fff_ffff);
                let mag = if y & 1 == 1 { 0x9908_b0df } else { 0 };
                self.state[k] = self.state[(k + 397) % 624] ^ (y >> 1) ^ mag;
            }
            self.index = 0;
        }
        let mut y = self.state[self.index];
        self.index += 1;
        y ^= y >> 11;
        y ^= (y << 7) & 0x9d2c_5680;
        y ^= (y << 15) & 0xefc6_0000;
        y ^= y >> 18;
        y
    }

    /// `n` standard normal floats times `scale`; `n` is a multiple of 16.
    pub(crate) fn randn(&mut self, n: usize, scale: f32) -> Vec<f32> {
        debug_assert_eq!(n % 16, 0);
        let mut out = vec![0f32; n];
        let mut u = [0f32; 16];
        for b in (0..n).step_by(16) {
            for v in u.iter_mut() {
                *v = ((self.next_u32() & 0x00ff_ffff) as f64 * 5.960_464_477_539_063e-8) as f32;
            }
            for j in 0..8 {
                let one_minus = (1.0 - u[j] as f64) as f32;
                let log = (one_minus as f64).ln() as f32;
                let r = ((-2.0 * log as f64) as f32 as f64).sqrt() as f32;
                let theta = (2.0 * PI * u[j + 8] as f64) as f32;
                let c = (theta as f64).cos() as f32;
                let s = (theta as f64).sin() as f32;
                out[b + j] = ((r * c) as f64 * scale as f64) as f32;
                out[b + j + 8] = ((r * s) as f64 * scale as f64) as f32;
            }
        }
        out
    }
}

fn round_half_even(x: f32) -> f32 {
    let f = x.floor();
    let d = x - f;
    if d > 0.5 {
        f + 1.0
    } else if d < 0.5 || f % 2.0 == 0.0 {
        f
    } else {
        f + 1.0
    }
}

/// Log durations per symbol to mel frames per symbol: double sounds lengthened by
/// `gem_stretch` (the second of a pair inside a word, the gap between a pair across a word
/// boundary), divided by `speed`, rounded half to even, clamped to 1..=60.
pub(crate) fn durations(
    logd: &[f32],
    ids: &[i64],
    space: i64,
    speed: f32,
    gem_stretch: f32,
) -> Vec<u32> {
    let mut ld = logd.to_vec();
    let len = ids.len();
    if gem_stretch != 1.0 && len >= 3 {
        let g = gem_stretch.ln();
        for j in 2..len - 1 {
            if ids[j] == ids[j - 1] && ids[j] != space {
                ld[j] += g;
            } else if ids[j - 1] == space && ids[j] == ids[j - 2] {
                ld[j - 1] += g;
            }
        }
    }
    ld.iter()
        .map(|&v| round_half_even(v.exp() / speed).clamp(1.0, MAX_DUR) as u32)
        .collect()
}

/// For every mel frame, the symbol it belongs to; the frame count is rounded up to a multiple
/// of [`STACK`], and the extra frames belong to the last symbol.
pub(crate) fn frame_index(dur: &[u32]) -> Vec<i64> {
    let total: u32 = dur.iter().sum();
    let frames = (total as usize).div_ceil(STACK) * STACK;
    let mut idx = Vec::with_capacity(frames);
    let mut cum = 0u32;
    let mut j = 0usize;
    let mut ends = Vec::with_capacity(dur.len());
    for d in dur {
        cum += d;
        ends.push(cum);
    }
    for f in 0..frames as u32 {
        while j < dur.len() && ends[j] <= f {
            j += 1;
        }
        idx.push(j.min(dur.len() - 1) as i64);
    }
    idx
}

/// Inverse real FFT tables for size [`N_FFT`], computed as a complex inverse FFT of half size.
pub(crate) struct Istft {
    window: Vec<f64>,
    bitrev: Vec<usize>,
    cos_m: Vec<f64>,
    sin_m: Vec<f64>,
    cos_n: Vec<f64>,
    sin_n: Vec<f64>,
}

const M: usize = N_FFT / 2;

impl Istft {
    pub(crate) fn new() -> Self {
        let window = (0..N_FFT)
            .map(|i| 0.5 - 0.5 * (2.0 * PI * i as f64 / N_FFT as f64).cos())
            .collect();
        let bits = M.trailing_zeros();
        let bitrev = (0..M)
            .map(|i| (0..bits).fold(0, |r, b| r | (((i >> b) & 1) << (bits - 1 - b))))
            .collect();
        let cos_m = (0..M / 2)
            .map(|i| (2.0 * PI * i as f64 / M as f64).cos())
            .collect();
        let sin_m = (0..M / 2)
            .map(|i| (2.0 * PI * i as f64 / M as f64).sin())
            .collect();
        let cos_n = (0..M)
            .map(|i| (2.0 * PI * i as f64 / N_FFT as f64).cos())
            .collect();
        let sin_n = (0..M)
            .map(|i| (2.0 * PI * i as f64 / N_FFT as f64).sin())
            .collect();
        Self {
            window,
            bitrev,
            cos_m,
            sin_m,
            cos_n,
            sin_n,
        }
    }

    fn inverse_fft(&self, xr: &mut [f64], xi: &mut [f64]) {
        for i in 0..M {
            let j = self.bitrev[i];
            if j > i {
                xr.swap(i, j);
                xi.swap(i, j);
            }
        }
        let mut size = 2;
        while size <= M {
            let half = size / 2;
            let step = M / size;
            for start in (0..M).step_by(size) {
                for k in 0..half {
                    let (wr, wi) = (self.cos_m[k * step], self.sin_m[k * step]);
                    let (a, b) = (start + k, start + k + half);
                    let tr = xr[b] * wr - xi[b] * wi;
                    let ti = xr[b] * wi + xi[b] * wr;
                    xr[b] = xr[a] - tr;
                    xi[b] = xi[a] - ti;
                    xr[a] += tr;
                    xi[a] += ti;
                }
            }
            size <<= 1;
        }
    }

    /// `re`, `im`: (1025 × frames) row-major. Returns `frames × HOP` samples, as
    /// `torch.istft(center=True)` padded by one hop.
    pub(crate) fn run(&self, re: &[f32], im: &[f32], frames: usize) -> Vec<f32> {
        if frames == 0 {
            return Vec::new();
        }
        let n = N_FFT + HOP * (frames - 1);
        let mut y = vec![0f64; n];
        let mut env = vec![0f64; n];
        let (mut zr, mut zi) = (vec![0f64; M], vec![0f64; M]);
        for t in 0..frames {
            let bin = |k: usize| (re[k * frames + t] as f64, im[k * frames + t] as f64);
            for k in 0..M {
                let (ar, ai_raw) = bin(k);
                let ai = if k == 0 { 0.0 } else { ai_raw };
                let (br, bi_raw) = bin(M - k);
                let bi = if k == 0 { 0.0 } else { -bi_raw };
                let (er, ei, dr, di) = (ar + br, ai + bi, ar - br, ai - bi);
                let or = dr * self.cos_n[k] - di * self.sin_n[k];
                let oi = dr * self.sin_n[k] + di * self.cos_n[k];
                zr[k] = er - oi;
                zi[k] = ei + or;
            }
            self.inverse_fft(&mut zr, &mut zi);
            let off = t * HOP;
            for m in 0..M {
                let i = 2 * m;
                let (w0, w1) = (self.window[i], self.window[i + 1]);
                y[off + i] += zr[m] / N_FFT as f64 * w0;
                y[off + i + 1] += zi[m] / N_FFT as f64 * w1;
                env[off + i] += w0 * w0;
                env[off + i + 1] += w1 * w1;
            }
        }
        let a = N_FFT / 2;
        let mut out = vec![0f32; frames * HOP];
        for i in 0..n - N_FFT {
            let e = env[a + i];
            out[i] = (y[a + i] / if e > 1e-11 { e } else { 1.0 }) as f32;
        }
        out
    }
}

/// `np.linspace(0, 1, n, dtype=float32)[i]` and its reverse: the 5 ms fades at a cut.
fn fade_in(i: usize, n: usize) -> f32 {
    if i == n - 1 {
        1.0
    } else {
        i as f32 * (1.0 / (n - 1) as f32)
    }
}

fn fade_out(i: usize, n: usize) -> f32 {
    if i == n - 1 {
        0.0
    } else {
        i as f32 * (-1.0 / (n - 1) as f32) + 1.0
    }
}

/// Keeps `audio[start..end]` and fades in its first and out its last `fade` samples where a
/// side was cut (`fade_start`, `fade_end`).
pub(crate) fn cut(
    audio: &[f32],
    start: usize,
    end: usize,
    fade_start: bool,
    fade_end: bool,
    fade: usize,
) -> Vec<f32> {
    let end = end.min(audio.len());
    let start = start.min(end);
    let mut out = audio[start..end].to_vec();
    if fade > 1 && out.len() > 2 * fade {
        if fade_start {
            for (i, v) in out.iter_mut().take(fade).enumerate() {
                *v *= fade_in(i, fade);
            }
        }
        if fade_end {
            let off = out.len() - fade;
            for i in 0..fade {
                out[off + i] *= fade_out(i, fade);
            }
        }
    }
    out
}

type Biquad = [f64; 5];

fn normalized(b: [f64; 3], a: [f64; 3]) -> Biquad {
    [
        b[0] / a[0],
        b[1] / a[0],
        b[2] / a[0],
        a[1] / a[0],
        a[2] / a[0],
    ]
}

fn highpass(f0: f64, q: f64) -> Biquad {
    let w0 = 2.0 * PI * f0 / SAMPLE_RATE as f64;
    let (alpha, c) = (w0.sin() / (2.0 * q), w0.cos());
    normalized(
        [(1.0 + c) / 2.0, -(1.0 + c), (1.0 + c) / 2.0],
        [1.0 + alpha, -2.0 * c, 1.0 - alpha],
    )
}

fn shelf(f0: f64, gain_db: f64, high: bool, q: f64) -> Biquad {
    let a = 10f64.powf(gain_db / 40.0);
    let w0 = 2.0 * PI * f0 / SAMPLE_RATE as f64;
    let (alpha, c) = (w0.sin() / (2.0 * q), w0.cos());
    let s = 2.0 * a.sqrt() * alpha;
    if high {
        normalized(
            [
                a * (a + 1.0 + (a - 1.0) * c + s),
                -2.0 * a * (a - 1.0 + (a + 1.0) * c),
                a * (a + 1.0 + (a - 1.0) * c - s),
            ],
            [
                a + 1.0 - (a - 1.0) * c + s,
                2.0 * (a - 1.0 - (a + 1.0) * c),
                a + 1.0 - (a - 1.0) * c - s,
            ],
        )
    } else {
        normalized(
            [
                a * (a + 1.0 - (a - 1.0) * c + s),
                2.0 * a * (a - 1.0 - (a + 1.0) * c),
                a * (a + 1.0 - (a - 1.0) * c - s),
            ],
            [
                a + 1.0 + (a - 1.0) * c + s,
                -2.0 * (a - 1.0 + (a + 1.0) * c),
                a + 1.0 + (a - 1.0) * c - s,
            ],
        )
    }
}

fn peaking(f0: f64, gain_db: f64, q: f64) -> Biquad {
    let a = 10f64.powf(gain_db / 40.0);
    let w0 = 2.0 * PI * f0 / SAMPLE_RATE as f64;
    let (alpha, c) = (w0.sin() / (2.0 * q), w0.cos());
    normalized(
        [1.0 + alpha * a, -2.0 * c, 1.0 - alpha * a],
        [1.0 + alpha / a, -2.0 * c, 1.0 - alpha / a],
    )
}

/// The release's output EQ (`options.curve` of release 1.0.1): 80 Hz high-pass, −4 dB low shelf
/// at 200 Hz, −2.5 dB at 350 Hz, +3 dB at 3.2 kHz, +2 dB high shelf at 8 kHz.
fn release_curve() -> Vec<Biquad> {
    vec![
        highpass(80.0, 0.707),
        shelf(200.0, -4.0, false, 0.707),
        peaking(350.0, -2.5, 1.2),
        peaking(3200.0, 3.0, 0.9),
        shelf(8000.0, 2.0, true, 0.707),
    ]
}

/// Split-band de-esser at 48 kHz: the band above `f0` (a 127-tap linear-phase FIR) is turned
/// down while its level, followed in 2 ms blocks, is above the threshold. The output lags the
/// input by 63 samples. State carries across chunks.
struct DeEsser {
    h: Vec<f64>,
    delay: usize,
    hist: Vec<f64>,
    thr: f64,
    power: f64,
    block: usize,
    att: f64,
    rel: f64,
    env: f64,
    gain: f64,
}

impl DeEsser {
    fn new(f0: f64, threshold_db: f64, ratio: f64) -> Self {
        let (attack_ms, release_ms) = (1.5, 60.0);
        let taps = 127usize;
        let fc = 2.0 * f0 / SAMPLE_RATE as f64;
        let delay = (taps - 1) / 2;
        let mut h: Vec<f64> = (0..taps)
            .map(|i| {
                let x = fc * (i as f64 - delay as f64);
                let sinc = if x == 0.0 {
                    1.0
                } else {
                    (PI * x).sin() / (PI * x)
                };
                fc * sinc
                    * (0.5
                        + 0.5
                            * (PI * (2 * i + 1) as f64 / (taps - 1) as f64
                                - PI * taps as f64 / (taps - 1) as f64)
                                .cos())
            })
            .collect();
        let sum: f64 = h.iter().sum();
        for v in h.iter_mut() {
            *v = -*v / sum;
        }
        h[delay] += 1.0;
        let sr = SAMPLE_RATE as f64;
        let block = ((0.002 * sr) as usize).max(1);
        Self {
            h,
            delay,
            hist: vec![0.0; taps - 1],
            thr: 10f64.powf(threshold_db / 20.0),
            power: 1.0 - 1.0 / ratio,
            block,
            att: (-(block as f64) / (attack_ms * 1e-3 * sr)).exp(),
            rel: (-(block as f64) / (release_ms * 1e-3 * sr)).exp(),
            env: 0.0,
            gain: 1.0,
        }
    }

    fn process(&mut self, y: &[f64]) -> Vec<f64> {
        let n = y.len();
        if n == 0 {
            return Vec::new();
        }
        let taps = self.h.len();
        let mut ext = Vec::with_capacity(taps - 1 + n);
        ext.extend_from_slice(&self.hist);
        ext.extend_from_slice(y);
        let band: Vec<f64> = (0..n)
            .map(|i| (0..taps).map(|k| self.h[k] * ext[i + taps - 1 - k]).sum())
            .collect();
        let mut out = vec![0f64; n];
        let mut i = 0;
        while i < n {
            let m = self.block.min(n - i);
            let e: f64 = band[i..i + m].iter().map(|v| v * v).sum();
            let level = (e / m as f64).sqrt();
            let k = if level > self.env { self.att } else { self.rel };
            self.env = k * self.env + (1.0 - k) * level;
            let target = if self.env <= self.thr {
                1.0
            } else {
                (self.thr / self.env).powf(self.power)
            };
            let (g0, step) = if m > 1 {
                (self.gain, (target - self.gain) / m as f64)
            } else {
                (target, 0.0)
            };
            for j in 0..m {
                out[i + j] = ext[i + j + self.delay] + (g0 + j as f64 * step - 1.0) * band[i + j];
            }
            self.gain = target;
            i += m;
        }
        self.hist = ext[n..].to_vec();
        out
    }
}

/// The release's output chain at 48 kHz: EQ biquads, de-esser (5.5 kHz, −34 dB, 3:1), +1.6 dB
/// make-up gain and a soft limiter (knee from −1 dBFS, ceiling −0.1 dBFS). State carries across
/// the chunks of one utterance.
pub(crate) struct OutputChain {
    sections: Vec<Biquad>,
    state: Vec<[f64; 4]>,
    deess: DeEsser,
    gain: f64,
}

impl OutputChain {
    pub(crate) fn new() -> Self {
        let sections = release_curve();
        let state = vec![[0.0; 4]; sections.len()];
        Self {
            sections,
            state,
            deess: DeEsser::new(5500.0, -34.0, 3.0),
            gain: 10f64.powf(1.6 / 20.0),
        }
    }

    pub(crate) fn process(&mut self, x: &[f32]) -> Vec<f32> {
        let mut y: Vec<f64> = x.iter().map(|&v| v as f64).collect();
        for (k, &[b0, b1, b2, a1, a2]) in self.sections.iter().enumerate() {
            let [mut x1, mut x2, mut y1, mut y2] = self.state[k];
            for v in y.iter_mut() {
                let o = b0 * *v + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
                x2 = x1;
                x1 = *v;
                y2 = y1;
                y1 = o;
                *v = o;
            }
            self.state[k] = [x1, x2, y1, y2];
        }
        let y = self.deess.process(&y);
        let threshold = 10f64.powf(-1.0 / 20.0);
        let ceiling = 10f64.powf(-0.1 / 20.0);
        let room = ceiling - threshold;
        y.iter()
            .map(|&v| {
                let v = v * self.gain;
                let a = v.abs();
                (if a > threshold {
                    v.signum() * (threshold + room * ((a - threshold) / room).tanh())
                } else {
                    v
                }) as f32
            })
            .collect()
    }
}

/// Silence after a chunk that is not the last: 0.12 s after a sentence, 0.06 s after a clause.
pub(crate) fn pause_after(chunk: &str) -> usize {
    let sentence = chunk.trim_end().ends_with(['.', '?', '!']);
    (if sentence { 0.12 } else { 0.06 } * SAMPLE_RATE as f64) as usize
}

#[cfg(test)]
mod tests {
    use super::*;

    fn vectors() -> serde_json::Value {
        let path = concat!(env!("CARGO_MANIFEST_DIR"), "/testdata/antalia/vectors.json");
        serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap()
    }

    fn floats(v: &serde_json::Value) -> Vec<f32> {
        v.as_array()
            .unwrap()
            .iter()
            .map(|x| x.as_f64().unwrap() as f32)
            .collect()
    }

    #[test]
    fn noise_equals_torch_randn() {
        let v = vectors();
        let mut rng = TorchRandn::new(0);
        let first = rng.randn(4 * 256, 0.6);
        let want = floats(&v["randn_seed0_4x256_x0_6"]);
        let worst = first
            .iter()
            .zip(&want)
            .map(|(a, b)| (a - b).abs())
            .fold(0f32, f32::max);
        assert!(worst < 1e-6, "max diff {worst}");
        // The generator continues across calls, as one utterance's chunks share it.
        let next = rng.randn(3 * 256, 0.6);
        let want = floats(&v["randn_next_3x256_first16"]);
        let worst = next
            .iter()
            .zip(&want)
            .map(|(a, b)| (a - b).abs())
            .fold(0f32, f32::max);
        assert!(worst < 1e-6, "max diff {worst}");
    }

    #[test]
    fn istft_equals_torch() {
        let v = vectors();
        let frames = 5;
        let bins = N_FFT / 2 + 1;
        let mut re = vec![0f32; bins * frames];
        let mut im = vec![0f32; bins * frames];
        for k in 0..bins {
            for t in 0..frames {
                let decay = (-(k as f64) / 400.0).exp();
                re[k * frames + t] = ((0.37 * k as f64 + 1.3 * t as f64).sin() * decay) as f32;
                im[k * frames + t] =
                    ((0.11 * k as f64 - 0.7 * t as f64).cos() * 0.5 * decay) as f32;
            }
        }
        let out = Istft::new().run(&re, &im, frames);
        assert_eq!(out.len() as u64, v["istft_len"].as_u64().unwrap());
        let want = floats(&v["istft_every_37"]);
        for (i, w) in want.iter().enumerate() {
            assert!(
                (out[i * 37] - w).abs() < 1e-5,
                "sample {}: {} vs {}",
                i * 37,
                out[i * 37],
                w
            );
        }
    }

    #[test]
    fn output_chain_matches_the_release_across_chunks() {
        let v = vectors();
        let n = SAMPLE_RATE as usize / 4;
        let mut x: Vec<f32> = (0..n)
            .map(|i| {
                let t = i as f64 / SAMPLE_RATE as f64;
                (0.3 * (2.0 * PI * 150.0 * t).sin() + 0.2 * (2.0 * PI * 7000.0 * t).sin()) as f32
            })
            .collect();
        for s in &mut x[n / 2..n / 2 + 2000] {
            *s *= 3.0;
        }
        let mut chain = OutputChain::new();
        let mut y = chain.process(&x[..n / 3]);
        y.extend(chain.process(&x[n / 3..]));
        assert_eq!(y.len() as u64, v["chain_len"].as_u64().unwrap());
        let want = floats(&v["chain_every_53"]);
        let worst = want
            .iter()
            .enumerate()
            .map(|(i, w)| (y[i * 53] - w).abs())
            .fold(0f32, f32::max);
        // The release runs the EQ as a truncated FIR of the same biquads.
        assert!(worst < 1e-4, "max diff {worst}");
    }

    #[test]
    fn durations_stretch_double_sounds_and_round_half_to_even() {
        let space = 3;
        // bos, r, r, space, m, space, m, eos
        let ids = [1, 33, 33, 3, 27, 3, 27, 2];
        let logd = [0.0f32, 1.0, 1.0, 0.5, 1.0, 0.7, 1.0, 0.0];
        let plain = durations(&logd, &ids, space, 1.0, 1.0);
        assert_eq!(plain, vec![1, 3, 3, 2, 3, 2, 3, 1]);
        let stretched = durations(&logd, &ids, space, 1.0, 1.3);
        // the second r, and the gap between the two m's
        assert_eq!(stretched, vec![1, 3, 4, 2, 3, 3, 3, 1]);
        assert_eq!(round_half_even(2.5), 2.0);
        assert_eq!(round_half_even(3.5), 4.0);
        assert_eq!(durations(&[10.0], &[12], space, 1.0, 1.0), vec![60]);
    }

    #[test]
    fn frame_index_rounds_frames_up_to_whole_tokens() {
        assert_eq!(frame_index(&[1, 2]), vec![0, 1, 1, 1]);
        assert_eq!(frame_index(&[2, 1, 1]), vec![0, 0, 1, 2]);
    }

    #[test]
    fn cut_fades_only_the_cut_sides() {
        let audio = vec![1.0f32; 100];
        let out = cut(&audio, 10, 90, true, false, 5);
        assert_eq!(out.len(), 80);
        assert_eq!(out[0], 0.0);
        assert_eq!(out[4], 1.0);
        assert_eq!(out[79], 1.0);
    }

    #[test]
    fn pause_is_longer_after_a_sentence() {
        assert_eq!(pause_after("evet."), 5760);
        assert_eq!(pause_after("evet,"), 2880);
    }
}
