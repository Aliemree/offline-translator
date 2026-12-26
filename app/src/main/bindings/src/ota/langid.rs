//! Character n-gram language model (`langid.bin`) for Arabic-script text
//! the rules leave undecided: Ottoman Turkish, Persian, Arabic and Urdu.
//!
//! File layout (all integers little-endian):
//! ```text
//! magic "OTAI" (4 B) · u16 major · u16 minor · u8 class count (4)
//! f32 prior log probability per class, in [`CLASSES`] order
//! i8 quantized log probability per bucket and class, bucket-major:
//!     byte 25 + bucket * 4 + class
//! ```
//! A bucket's log probability is its `i8` value times the scale the pack
//! manifest lists (`langid.scale`). N-grams of 1–4 characters of each word,
//! padded with one space on each side, are hashed with 32-bit FNV-1a over
//! their UTF-8 bytes and folded to one of 2^16 buckets. The scorer is naive
//! Bayes: a class's score is its prior plus the sum over the text's n-grams.

use super::detect::OtaLabel;
use super::lexicon::{LANGID, MANIFEST, OtaError};
use std::io::Read as _;
use std::path::Path;

pub const MAGIC: &[u8; 4] = b"OTAI";
/// Major format version this reader understands.
pub const FORMAT_MAJOR: u16 = 1;
/// Minor format version this writer produces. A later minor version may
/// append fields after the weights; this reader ignores them.
pub const FORMAT_MINOR: u16 = 0;
/// Classes in file order.
pub const CLASSES: [OtaLabel; 4] = [
    OtaLabel::Ottoman,
    OtaLabel::Persian,
    OtaLabel::Arabic,
    OtaLabel::Urdu,
];
pub const BUCKETS: usize = 1 << 16;
/// Longest n-gram in characters, word padding included.
pub const MAX_ORDER: usize = 4;
const CLASS_COUNT: usize = CLASSES.len();
const HEADER_BYTES: usize = 4 + 2 + 2 + 1;
const WEIGHTS_AT: usize = HEADER_BYTES + 4 * CLASS_COUNT;
/// Size of a minor-version-0 file: 262 169 bytes.
pub const FILE_BYTES: usize = WEIGHTS_AT + BUCKETS * CLASS_COUNT;
/// Most bytes read from a `langid.bin` of a later minor version.
const MAX_FILE_BYTES: u64 = FILE_BYTES as u64 + 64 * 1024;
/// Largest scale a manifest may give: a bucket weight of -127 then means
/// a probability of e^-2032, far below any smoothed estimate.
const MAX_SCALE: f32 = 16.0;
/// Most bytes of `manifest.json` read to find the scale.
const MAX_MANIFEST_BYTES: u64 = 1024 * 1024;
/// Largest weight magnitude of the quantized table.
const MAX_WEIGHT: f64 = 127.0;

const ZWNJ: char = '\u{200C}';

/// An open language model.
#[derive(Debug, Clone, PartialEq)]
pub struct LangId {
    priors: [f32; CLASS_COUNT],
    /// `weights[bucket * 4 + class]`.
    weights: Vec<i8>,
    scale: f32,
}

impl LangId {
    /// Opens `path` and takes its scale and SHA-256 from the `manifest.json`
    /// beside it (`files["langid.bin"]`, `langid.scale`). The file is read
    /// once; the digest and the parse use those same bytes, so a file
    /// changed after the pack was checked is refused, never trusted.
    pub fn open(path: &Path) -> Result<LangId, OtaError> {
        let dir = path.parent().unwrap_or(Path::new("."));
        let manifest_bytes = read_limited(&dir.join(MANIFEST), MAX_MANIFEST_BYTES)?;
        let manifest: serde_json::Value = serde_json::from_slice(&manifest_bytes)
            .map_err(|_| corrupt("manifest.json is not JSON"))?;
        let digest = manifest
            .get("files")
            .and_then(|f| f.get(LANGID))
            .and_then(|e| e.get("sha256"))
            .and_then(serde_json::Value::as_str)
            .ok_or_else(|| corrupt("manifest.json does not list langid.bin"))?
            .to_ascii_lowercase();
        let bytes = read_limited(path, MAX_FILE_BYTES)?;
        if super::lexicon::sha256_hex(&bytes) != digest {
            return Err(corrupt("langid.bin does not match manifest.json"));
        }
        // The version decides how the manifest is read. The argument
        // `manifest_scale` below runs before `from_bytes` reads the header,
        // so a file of another major version is checked here first.
        header_minor(&bytes)?;
        LangId::from_bytes(&bytes, manifest_scale(&manifest)?)
    }

    /// Parses a whole `langid.bin` with the manifest's `scale`. Every length
    /// is checked against the buffer before it is read.
    /// The version is read before the scale: a file of another major
    /// version is `PackVersion` whatever scale its manifest gives.
    pub fn from_bytes(bytes: &[u8], scale: f32) -> Result<LangId, OtaError> {
        let minor = header_minor(bytes)?;
        if !(scale.is_finite() && scale > 0.0 && scale <= MAX_SCALE) {
            return Err(corrupt("langid scale is out of range"));
        }
        if usize::from(bytes[8]) != CLASS_COUNT {
            return Err(corrupt("langid.bin does not hold four classes"));
        }
        // Minor version 0 is exactly the weights; a later minor version
        // appends fields after them.
        let size_ok = if minor > FORMAT_MINOR {
            bytes.len() >= FILE_BYTES
        } else {
            bytes.len() == FILE_BYTES
        };
        if !size_ok {
            return Err(corrupt("langid.bin has the wrong size"));
        }
        let mut priors = [0f32; CLASS_COUNT];
        for (c, prior) in priors.iter_mut().enumerate() {
            let at = HEADER_BYTES + 4 * c;
            let p = f32::from_le_bytes([bytes[at], bytes[at + 1], bytes[at + 2], bytes[at + 3]]);
            if !(p.is_finite() && p <= 0.0) {
                return Err(corrupt("langid.bin has an invalid prior"));
            }
            *prior = p;
        }
        let weights = bytes[WEIGHTS_AT..FILE_BYTES]
            .iter()
            .map(|&b| b as i8)
            .collect();
        Ok(LangId {
            priors,
            weights,
            scale,
        })
    }

    /// The file bytes of this model (minor version [`FORMAT_MINOR`]).
    pub fn to_bytes(&self) -> Vec<u8> {
        let mut out = Vec::with_capacity(FILE_BYTES);
        out.extend_from_slice(MAGIC);
        out.extend_from_slice(&FORMAT_MAJOR.to_le_bytes());
        out.extend_from_slice(&FORMAT_MINOR.to_le_bytes());
        out.push(CLASS_COUNT as u8);
        for p in self.priors {
            out.extend_from_slice(&p.to_le_bytes());
        }
        out.extend(self.weights.iter().map(|&w| w as u8));
        out
    }

    /// The scale the manifest must list for this model.
    pub fn scale(&self) -> f32 {
        self.scale
    }

    /// Heap held by this value.
    pub fn memory_bytes(&self) -> usize {
        self.weights.capacity()
    }

    /// Most likely class of `text` and its margin: the score lead of that
    /// class over the next one, in nats per n-gram, so texts of different
    /// lengths compare. Text without Arabic-script letters is `Undecided`
    /// with margin 0.
    pub fn classify(&self, text: &str) -> (OtaLabel, f32) {
        let (scores, grams) = self.scores(text);
        if grams == 0 {
            return (OtaLabel::Undecided, 0.0);
        }
        let mut order = [0usize, 1, 2, 3];
        order.sort_by(|&a, &b| scores[b].total_cmp(&scores[a]));
        let lead = (scores[order[0]] - scores[order[1]]) / grams as f64;
        (CLASSES[order[0]], lead as f32)
    }

    /// Log score of each class and the number of n-grams of `text`.
    fn scores(&self, text: &str) -> ([f64; CLASS_COUNT], usize) {
        let mut sums = [0i64; CLASS_COUNT];
        let mut grams = 0usize;
        for_each_bucket(text, |bucket| {
            grams += 1;
            let row = &self.weights[bucket * CLASS_COUNT..(bucket + 1) * CLASS_COUNT];
            for (sum, &w) in sums.iter_mut().zip(row) {
                *sum += i64::from(w);
            }
        });
        let mut scores = [0f64; CLASS_COUNT];
        for c in 0..CLASS_COUNT {
            scores[c] = f64::from(self.priors[c]) + f64::from(self.scale) * sums[c] as f64;
        }
        (scores, grams)
    }
}

/// N-gram counts of training text per class.
pub struct LangIdTrainer {
    counts: Vec<u64>,
    totals: [u64; CLASS_COUNT],
}

impl Default for LangIdTrainer {
    fn default() -> Self {
        Self::new()
    }
}

impl LangIdTrainer {
    pub fn new() -> Self {
        LangIdTrainer {
            counts: vec![0; BUCKETS * CLASS_COUNT],
            totals: [0; CLASS_COUNT],
        }
    }

    /// Adds the n-grams of `text` to `label`'s counts. `label` must be one
    /// of [`CLASSES`]; other labels are ignored.
    pub fn add(&mut self, label: OtaLabel, text: &str) {
        let Some(c) = CLASSES.iter().position(|&l| l == label) else {
            return;
        };
        let counts = &mut self.counts;
        let mut added = 0u64;
        for_each_bucket(text, |bucket| {
            counts[bucket * CLASS_COUNT + c] += 1;
            added += 1;
        });
        self.totals[c] += added;
    }

    /// N-grams counted per class, in [`CLASSES`] order.
    pub fn totals(&self) -> [u64; CLASS_COUNT] {
        self.totals
    }

    /// Builds the model: each bucket's probability per class is its count
    /// plus `smoothing` over the class total plus `smoothing` per bucket;
    /// priors are equal (the training text sizes say nothing about which
    /// language a reader opens). The scale maps the smallest log
    /// probability to -127. `None` when a class has no n-gram or
    /// `smoothing` is not positive.
    pub fn build(&self, smoothing: f64) -> Option<LangId> {
        if !(smoothing.is_finite() && smoothing > 0.0) || self.totals.contains(&0) {
            return None;
        }
        let mut logs = vec![0f64; BUCKETS * CLASS_COUNT];
        let mut lowest = 0f64;
        for c in 0..CLASS_COUNT {
            let denom = self.totals[c] as f64 + smoothing * BUCKETS as f64;
            for b in 0..BUCKETS {
                let i = b * CLASS_COUNT + c;
                let lp = ((self.counts[i] as f64 + smoothing) / denom).ln();
                logs[i] = lp;
                lowest = lowest.min(lp);
            }
        }
        let scale = (-lowest / MAX_WEIGHT) as f32;
        if !(scale.is_finite() && scale > 0.0 && scale <= MAX_SCALE) {
            return None;
        }
        let weights = logs
            .iter()
            .map(|&lp| (lp / f64::from(scale)).round().clamp(-MAX_WEIGHT, 0.0) as i8)
            .collect();
        let prior = (1.0 / CLASS_COUNT as f32).ln();
        Some(LangId {
            priors: [prior; CLASS_COUNT],
            weights,
            scale,
        })
    }
}

/// The minor version of a `langid.bin` of this reader's major version;
/// `PackVersion` for any other major version, `PackCorrupt` without an
/// OTAI header.
fn header_minor(bytes: &[u8]) -> Result<u16, OtaError> {
    if bytes.len() < HEADER_BYTES || &bytes[..4] != MAGIC {
        return Err(corrupt("langid.bin has no OTAI header"));
    }
    let major = u16::from_le_bytes([bytes[4], bytes[5]]);
    let minor = u16::from_le_bytes([bytes[6], bytes[7]]);
    if major != FORMAT_MAJOR {
        return Err(OtaError::PackVersion {
            found: format!("langid {major}.{minor}"),
        });
    }
    Ok(minor)
}

/// `bytes` start with an OTAI header of a major version other than
/// [`FORMAT_MAJOR`], 0 included: a format this reader does not know, whose
/// manifest fields it must not judge.
pub fn is_other_major(bytes: &[u8]) -> bool {
    matches!(header_minor(bytes), Err(OtaError::PackVersion { .. }))
}

/// The scale listed as `langid.scale` in a parsed manifest.
pub fn manifest_scale(manifest: &serde_json::Value) -> Result<f32, OtaError> {
    let scale = manifest
        .get("langid")
        .and_then(|l| l.get("scale"))
        .and_then(serde_json::Value::as_f64)
        .ok_or_else(|| corrupt("manifest.json has no langid scale"))?;
    Ok(scale as f32)
}

/// Words of `text` as the model sees them: runs of Arabic-script letters
/// with marks, tatweel and ZWJ dropped, kaf and ye variants unified
/// (`ك` → `ک`, `ي`/`ى` → `ی`) so the spelling habits of a corpus do not
/// stand for its language. ZWNJ, digits, punctuation, spaces and letters of
/// other scripts end a word, so Persian written with and without ZWNJ
/// shares most n-grams.
fn model_words(text: &str) -> Vec<String> {
    let text = super::normalize::fold_presentation_forms(text);
    let mut words = Vec::new();
    let mut word = String::new();
    for ch in text.chars() {
        let ch = match ch {
            '\u{0643}' => '\u{06A9}',
            '\u{064A}' | '\u{0649}' => '\u{06CC}',
            c => c,
        };
        if is_dropped(ch) {
            continue;
        }
        if ch != ZWNJ && ch.is_alphabetic() && is_arabic_block(ch) {
            word.push(ch);
        } else if !word.is_empty() {
            words.push(std::mem::take(&mut word));
        }
    }
    if !word.is_empty() {
        words.push(word);
    }
    words
}

fn is_dropped(c: char) -> bool {
    matches!(c,
        '\u{0610}'..='\u{061A}' | '\u{064B}'..='\u{065F}' | '\u{0670}' | '\u{06D6}'..='\u{06ED}'
        | '\u{0640}' | '\u{200D}')
}

fn is_arabic_block(c: char) -> bool {
    matches!(c,
        '\u{0600}'..='\u{06FF}' | '\u{0750}'..='\u{077F}' | '\u{08A0}'..='\u{08FF}'
        | '\u{FB50}'..='\u{FDFF}' | '\u{FE70}'..='\u{FEFF}')
}

/// Calls `f` with the bucket of every n-gram of `text`.
fn for_each_bucket(text: &str, mut f: impl FnMut(usize)) {
    let mut padded: Vec<char> = Vec::new();
    let mut gram = String::new();
    for word in model_words(text) {
        padded.clear();
        padded.push(' ');
        padded.extend(word.chars());
        padded.push(' ');
        for start in 0..padded.len() {
            for len in 1..=MAX_ORDER.min(padded.len() - start) {
                if len == 1 && padded[start] == ' ' {
                    continue;
                }
                gram.clear();
                gram.extend(&padded[start..start + len]);
                f(bucket(&gram));
            }
        }
    }
}

/// 32-bit FNV-1a of the n-gram's UTF-8 bytes, folded to 16 bits.
fn bucket(gram: &str) -> usize {
    let mut h: u32 = 0x811C_9DC5;
    for &b in gram.as_bytes() {
        h ^= u32::from(b);
        h = h.wrapping_mul(0x0100_0193);
    }
    ((h >> 16) ^ (h & 0xFFFF)) as usize
}

fn read_limited(path: &Path, limit: u64) -> Result<Vec<u8>, OtaError> {
    let file = std::fs::File::open(path).map_err(|e| OtaError::Io {
        reason: e.to_string(),
    })?;
    let mut bytes = Vec::new();
    file.take(limit + 1)
        .read_to_end(&mut bytes)
        .map_err(|e| OtaError::Io {
            reason: e.to_string(),
        })?;
    if bytes.len() as u64 > limit {
        return Err(corrupt("a langid file is larger than its limit"));
    }
    Ok(bytes)
}

fn corrupt(reason: &str) -> OtaError {
    OtaError::PackCorrupt {
        reason: reason.to_string(),
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A tiny model: a few cue words per class, repeated. Enough to tell
    /// the four classes apart on text made of those words.
    pub(crate) fn tiny_model() -> LangId {
        let mut t = LangIdTrainer::new();
        t.add(
            OtaLabel::Ottoman,
            &"اولدی ایدی ایچون اولان اولوب کتابلری ایله کلدیلر ".repeat(20),
        );
        t.add(
            OtaLabel::Persian,
            &"است می‌کند را نیست خواهد بود شده‌اند ".repeat(20),
        );
        t.add(
            OtaLabel::Arabic,
            &"الذي التي في على كانت الدولة المدينة ".repeat(20),
        );
        t.add(OtaLabel::Urdu, &"ہے کے کی میں ہیں نہیں ہوئے ".repeat(20));
        t.build(0.5).unwrap()
    }

    #[test]
    fn langid_round_trip() {
        let m = tiny_model();
        let bytes = m.to_bytes();
        assert_eq!(bytes.len(), FILE_BYTES);
        assert_eq!(&bytes[..4], MAGIC);
        let back = LangId::from_bytes(&bytes, m.scale()).unwrap();
        assert_eq!(back, m);
        assert_eq!(back.classify("است می‌کند را").0, OtaLabel::Persian);
        assert_eq!(back.classify("الذي التي في").0, OtaLabel::Arabic);
        assert_eq!(back.classify("ہے کے کی میں").0, OtaLabel::Urdu);
        assert_eq!(back.classify("اولدی ایدی ایچون").0, OtaLabel::Ottoman);
        assert_eq!(back.classify("1234 abc"), (OtaLabel::Undecided, 0.0));
        let (_, margin) = back.classify("الذي التي في");
        assert!(margin > 0.0, "{margin}");
    }

    #[test]
    fn langid_open_checks_manifest_digest_and_scale() {
        let dir = std::env::temp_dir().join(format!("ota_langid_open_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let m = tiny_model();
        let bytes = m.to_bytes();
        let path = dir.join(LANGID);
        std::fs::write(&path, &bytes).unwrap();
        let manifest = |sha: &str| {
            serde_json::json!({
                "files": { LANGID: { "sha256": sha, "size": bytes.len() } },
                "langid": { "scale": m.scale() },
            })
            .to_string()
        };
        let sha = super::super::lexicon::sha256_hex(&bytes);
        std::fs::write(dir.join(MANIFEST), manifest(&sha)).unwrap();
        assert_eq!(LangId::open(&path).unwrap(), m);

        std::fs::write(dir.join(MANIFEST), manifest(&"00".repeat(32))).unwrap();
        assert!(matches!(
            LangId::open(&path),
            Err(OtaError::PackCorrupt { .. })
        ));
        std::fs::write(
            dir.join(MANIFEST),
            serde_json::json!({ "files": { LANGID: { "sha256": sha } } }).to_string(),
        )
        .unwrap();
        assert!(matches!(
            LangId::open(&path),
            Err(OtaError::PackCorrupt { .. })
        ));
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn langid_rejects_bad_magic() {
        let m = tiny_model();
        let mut bytes = m.to_bytes();
        bytes[0] = b'X';
        assert!(matches!(
            LangId::from_bytes(&bytes, m.scale()),
            Err(OtaError::PackCorrupt { .. })
        ));
        let mut bytes = m.to_bytes();
        bytes[4] = 2;
        assert!(matches!(
            LangId::from_bytes(&bytes, m.scale()),
            Err(OtaError::PackVersion { .. })
        ));
        // The version is read before the scale, which a later major
        // version may define otherwise.
        assert!(matches!(
            LangId::from_bytes(&bytes, 100.0),
            Err(OtaError::PackVersion { .. })
        ));
        let mut bytes = m.to_bytes();
        bytes[8] = 3;
        assert!(LangId::from_bytes(&bytes, m.scale()).is_err());
        let bytes = m.to_bytes();
        assert!(LangId::from_bytes(&bytes[..FILE_BYTES - 1], m.scale()).is_err());
        let mut longer = bytes.clone();
        longer.push(0);
        assert!(LangId::from_bytes(&longer, m.scale()).is_err());
        // A later minor version may append fields.
        longer[6] = 1;
        assert!(LangId::from_bytes(&longer, m.scale()).is_ok());
        for scale in [0.0, -1.0, f32::NAN, f32::INFINITY, 100.0] {
            assert!(LangId::from_bytes(&bytes, scale).is_err(), "{scale}");
        }
        let mut bad_prior = bytes.clone();
        bad_prior[HEADER_BYTES..HEADER_BYTES + 4].copy_from_slice(&f32::NAN.to_le_bytes());
        assert!(LangId::from_bytes(&bad_prior, m.scale()).is_err());
    }

    #[test]
    fn fuzz_langid_never_panics() {
        let m = tiny_model();
        let good = m.to_bytes();
        let mut seed: u64 = 0x2545_F491_4F6C_DD1D;
        let mut next = move || {
            seed ^= seed << 13;
            seed ^= seed >> 7;
            seed ^= seed << 17;
            seed
        };
        for _ in 0..300 {
            let mut bytes = good.clone();
            let cut = (next() as usize) % (good.len() + 2);
            bytes.truncate(cut);
            for _ in 0..(next() % 8) {
                if bytes.is_empty() {
                    break;
                }
                let i = (next() as usize) % bytes.len();
                bytes[i] = next() as u8;
            }
            if let Ok(model) = LangId::from_bytes(&bytes, m.scale()) {
                let _ = model.classify("بر کتاب است الذي ہے");
            }
            let noise: Vec<u8> = (0..(next() % 64)).map(|_| next() as u8).collect();
            let _ = LangId::from_bytes(&noise, 0.1);
        }
        let alphabet: Vec<char> =
            "ابپتثجچحخدذرزژسشصضطظعغفقکگلمنوهیةءآأؤئۀكيىےںہ \u{200C}\u{064E}ـ1٢a.\u{FEFF}"
                .chars()
                .collect();
        for _ in 0..500 {
            let len = (next() % 40) as usize;
            let s: String = (0..len)
                .map(|_| alphabet[(next() as usize) % alphabet.len()])
                .collect();
            let (_, margin) = m.classify(&s);
            assert!(margin.is_finite() && margin >= 0.0, "{s:?}");
        }
    }

    #[test]
    fn words_unify_variants_and_split_at_zwnj() {
        assert_eq!(model_words("كتابي"), vec!["کتابی"]);
        assert_eq!(model_words("می‌کند"), vec!["می", "کند"]);
        assert_eq!(model_words("كِتَابـــه 12 abc"), vec!["کتابه"]);
        assert!(model_words("hello 123").is_empty());
    }

    #[test]
    fn trainer_refuses_an_empty_class() {
        let mut t = LangIdTrainer::new();
        t.add(OtaLabel::Ottoman, "اولدی");
        assert!(t.build(0.5).is_none());
        t.add(OtaLabel::Undecided, "است");
        assert_eq!(t.totals()[1], 0);
    }
}
